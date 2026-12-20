#!/usr/bin/env python3
"""Measure and check a signed debug APK for the matched Foliate comparison.

This module reads the APK itself: package id, label and debuggability through
the SDK tools, the debug certificate through apksigner, and the native
library entries and sizes through zipfile.  It never inspects Gradle's intent.
"""

from __future__ import annotations

import argparse
import collections
import hashlib
import json
import re
import subprocess
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[4]
sys.path.insert(0, str(ROOT / ".github" / "scripts"))
import apk_identity  # noqa: E402

ENGINE_LIBRARY = "libperigee_engine.so"
SIGNER_DN = re.compile(r"^(?:Signer #1 |V\d+(?:\.\d+)? Signer: )?certificate DN:\s*(.+)$")


class MeasureError(Exception):
    """The APK is missing, wrong or cannot be read."""


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with Path(path).open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def _group_for(name: str) -> str:
    if name.endswith(".dex"):
        return "DEX"
    if name.startswith("lib/"):
        return "Native"
    if name.startswith("assets/crengine/fonts/"):
        return "Fonts"
    if (
        name in ("assets/index.html", "assets/LICENSE", "assets/LICENSE.zip.js", "assets/UPSTREAM.json")
        or name.startswith("assets/vendor/")
        or (name.startswith("assets/") and name.endswith(".js"))
    ):
        return "Web"
    return "Other entries"


def zip_measurement(apk: Path) -> dict:
    """Signed APK size, compressed entry breakdown and native library entries."""
    apk = Path(apk)
    if not apk.is_file():
        raise MeasureError(f"No APK at {apk}")
    total_bytes = apk.stat().st_size
    groups: collections.Counter[str] = collections.Counter()
    native_entries: list[dict] = []
    abis: set[str] = set()
    try:
        with zipfile.ZipFile(apk) as archive:
            for info in archive.infolist():
                name = info.filename
                if info.is_dir():
                    continue
                groups[_group_for(name)] += info.compress_size
                if name.startswith("lib/"):
                    parts = name.split("/")
                    if len(parts) >= 3:
                        abis.add(parts[1])
                    if name.endswith("/" + ENGINE_LIBRARY):
                        data = archive.read(info)
                        native_entries.append(
                            {
                                "path": name,
                                "abi": parts[1] if len(parts) >= 3 else "",
                                "uncompressed_bytes": info.file_size,
                                "compressed_bytes": info.compress_size,
                                "sha256": sha256_bytes(data),
                            }
                        )
    except (zipfile.BadZipFile, OSError) as error:
        raise MeasureError(f"Could not read the entries of {apk}: {error}") from error

    grouped = sum(groups.values())
    breakdown = {key: groups[key] for key in ("DEX", "Native", "Fonts", "Web", "Other entries")}
    breakdown["Packaging"] = total_bytes - grouped
    breakdown["Total"] = total_bytes
    native_entries.sort(key=lambda entry: entry["path"])
    return {
        "bytes": total_bytes,
        "sha256": sha256_file(apk),
        "breakdown": breakdown,
        "abi_entries": sorted(abis),
        "native_engine_entries": native_entries,
    }


def _run_output(command: list[str], run) -> tuple[int, str, str]:
    try:
        result = run(command, capture_output=True, text=True)
    except OSError as error:
        raise MeasureError(f"Could not run {Path(command[0]).name}: {error}") from error
    return result.returncode, result.stdout, result.stderr


def signer_dn(apk: Path, apksigner: str, run=subprocess.run) -> str:
    """Verify the signature and return the certificate DN of signer #1."""
    code, stdout, stderr = _run_output(
        [apksigner, "verify", "--verbose", "--print-certs", str(apk)], run
    )
    if code != 0:
        detail = (stderr or stdout).strip()
        raise MeasureError(f"apksigner verify failed for {apk}: {detail}")
    for line in stdout.splitlines():
        match = SIGNER_DN.match(line.strip())
        if match:
            return match.group(1).strip()
    raise MeasureError(f"apksigner printed no signer certificate DN for {apk}")


def check_apk(
    apk: Path,
    expected_application_id: str,
    expected_label: str,
    abis: list[str],
    *,
    run=subprocess.run,
    analyzer: str | None = None,
    aapt2: str | None = None,
    apksigner: str | None = None,
    require_debug_signer: bool = True,
) -> dict:
    """Check identity, signature, exact ABIs and native presence of one APK."""
    apk = Path(apk)
    if not apk.is_file():
        raise MeasureError(f"No APK at {apk}")
    analyzer = analyzer or apk_identity.default_analyzer()
    aapt2 = aapt2 or apk_identity.default_aapt2()
    apksigner = apksigner or str(Path(aapt2).with_name("apksigner"))

    try:
        actual_id = apk_identity.application_id(apk, analyzer, run)
        actual_label, debuggable = apk_identity.badging(apk, aapt2, run)
    except apk_identity.AnalyzerError as error:
        raise MeasureError(f"Could not read {apk}: {error}") from error

    zip_data = zip_measurement(apk)
    problems: list[str] = []
    if actual_id != expected_application_id:
        problems.append(f"application id: expected {expected_application_id}, actual {actual_id}")
    if actual_label != expected_label:
        problems.append(f"label: expected {expected_label}, actual {actual_label}")
    if not debuggable:
        problems.append("debuggable: expected yes, actual no")

    expected_abis = list(abis)
    actual_abis = zip_data["abi_entries"]
    if actual_abis != sorted(expected_abis):
        problems.append(f"ABIs: expected {sorted(expected_abis)}, actual {actual_abis}")
    present = {entry["abi"]: entry for entry in zip_data["native_engine_entries"]}
    for abi in expected_abis:
        if abi not in present:
            problems.append(f"{abi}: no lib/{abi}/{ENGINE_LIBRARY} in the APK")

    try:
        dn = signer_dn(apk, apksigner, run)
    except MeasureError as error:
        problems.append(str(error))
        dn = ""
    if dn and require_debug_signer and "CN=Android Debug" not in dn:
        problems.append(f"signer: expected debug certificate (CN=Android Debug), actual {dn}")

    if problems:
        raise MeasureError(f"Wrong APK {apk}: " + "; ".join(problems))

    return {
        "apk": apk.name,
        "bytes": zip_data["bytes"],
        "sha256": zip_data["sha256"],
        "size": {
            "bytes": zip_data["bytes"],
            "sha256": zip_data["sha256"],
            "breakdown": zip_data["breakdown"],
        },
        "application_id": actual_id,
        "label": actual_label,
        "debuggable": debuggable,
        "signed": True,
        "debug_signed": bool(dn and "CN=Android Debug" in dn),
        "signer_dn": dn,
        "abis": actual_abis,
        "expected_abis": expected_abis,
        "native_present": all(abi in present for abi in expected_abis),
        "native_engine_entries": zip_data["native_engine_entries"],
        "native_libraries": {abi: present[abi] for abi in sorted(present)},
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--application-id", required=True)
    parser.add_argument("--label", required=True)
    parser.add_argument("--abi", action="append", required=True)
    args = parser.parse_args(argv)
    try:
        result = check_apk(args.apk, args.application_id, args.label, args.abi)
    except MeasureError as error:
        print(f"::error::{error}", file=sys.stderr)
        return 1
    print(json.dumps(result, indent=2, sort_keys=True))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
