#!/usr/bin/env python3
"""Matched same-runner release build comparison: ordinary Perigee vs Foliate trial.

Both variants are built as signed, non-debuggable, R8-minified and
resource-shrunk F-Droid release APKs with the same tasks, exact same ABIs and
the same pinned reader assets.  The ordinary APK is only a matched control: its
artifact name and sidecar say that it is NOT FOR INSTALL.

Dependencies are warmed explicitly (Gradle cache and engine/.deps), timed builds
run offline, and before every cold build project outputs and native caches are
removed.  Repeats alternate control/trial order.  Each incremental build applies
and restores the same real source edit to a production Kotlin file.

The release-only Gradle flags are explicit: `-PperigeeMeasureRelease=true` on
both variants and `-PperigeeFoliateRelease=true` on the trial only.  APK signing
uses the Android debug key through `signingConfigs.debug` for those measurement
builds only; production signing variables are refused.
"""

from __future__ import annotations

import argparse
import json
import os
import platform
import re
import shutil
import statistics
import subprocess
import sys
import time
import zipfile
from datetime import datetime, timezone
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[3]
sys.path.insert(0, str(HERE))
import benchmark  # noqa: E402
import measure  # noqa: E402

DEFAULT_APK = Path("app/build/outputs/apk/fdroid/release/app-fdroid-release.apk")
MEASURE_FLAG = "-PperigeeMeasureRelease=true"
FOLIATE_FLAG = "-PperigeeFoliateRelease=true"
TASK = ":app:assembleFdroidRelease"
COMPILE_TASK = ":app:compileFdroidReleaseKotlin"
R8_TASK = ":app:minifyFdroidReleaseWithR8"
SHRINK_TASK = ":app:convertShrunkResourcesToBinaryFdroidRelease"

EXPECTED_FONTS = (
    "Literata-Italic-Variable.ttf",
    "Literata-Variable.ttf",
    "PTSerif-Bold.ttf",
    "PTSerif-BoldItalic.ttf",
    "PTSerif-Italic.ttf",
    "PTSerif-Regular.ttf",
)
FONT_PREFIX = "assets/crengine/fonts/"

# The local host files plus the pinned upstream files fetched by tools/foliate/fetch.py.
REQUIRED_TRIAL_ASSETS = tuple(
    "assets/" + name
    for name in (
        "LICENSE",
        "LICENSE.zip.js",
        "UPSTREAM.json",
        "epub.js",
        "epubcfi.js",
        "features.js",
        "fixed-layout.js",
        "index.html",
        "notes.js",
        "overlayer.js",
        "paginator.js",
        "progress.js",
        "reader.js",
        "search.js",
        "text-walker.js",
        "vendor/zip.js",
        "view.js",
    )
)

RELEASE_GRADLE_PROPERTY_ENVIRONMENT = benchmark.GRADLE_PROPERTY_ENVIRONMENT + (
    "ORG_GRADLE_PROJECT_perigeeMeasureRelease",
    "ORG_GRADLE_PROJECT_perigeeFoliateRelease",
)

VARIANTS = {
    "control": {
        "properties": (MEASURE_FLAG,),
        "application_id": "org.evsyukov.perigee",
        "label": "Perigee",
        "artifact": "control-release-NOT-FOR-INSTALL.apk",
        "install_note": "CONTROL — NOT FOR INSTALL",
        "require_engine": True,
    },
    "trial": {
        "properties": (MEASURE_FLAG, FOLIATE_FLAG),
        "application_id": "org.evsyukov.perigee.foliatetrial",
        "label": "Perigee Foliate Trial",
        "artifact": "trial-release.apk",
        "install_note": "matched trial release measurement build (debug-signed)",
        "require_engine": False,
    },
}


class ReleaseError(Exception):
    """A release build or check did not match the comparison protocol."""


def parse_abis(value: str | list[str]) -> list[str]:
    return benchmark.parse_abis(value)


def assert_release_environment(env: dict[str, str]) -> None:
    """Refuse production signing variables before any build starts."""
    benchmark.assert_debug_only_environment(env)


def release_environment(env: dict[str, str]) -> dict[str, str]:
    """A child environment whose Gradle properties come only from explicit flags."""
    child = benchmark.gradle_environment(env)
    for name in RELEASE_GRADLE_PROPERTY_ENVIRONMENT:
        child.pop(name, None)
    return child


def schedule(repeats: int) -> list[tuple[str, str]]:
    return benchmark.schedule(repeats)


def gradle_command(gradlew: str, abis: list[str], variant: str, *, offline: bool) -> list[str]:
    command = [
        str(gradlew),
        "--console=plain",
        "--no-daemon",
        "--no-build-cache",
        "--no-configuration-cache",
    ]
    if offline:
        command.append("--offline")
    command.extend([TASK, f"-PperigeeAbis={','.join(abis)}", MEASURE_FLAG])
    if VARIANTS[variant]["require_engine"] is False:
        command.append(FOLIATE_FLAG)
    return command


def clean_targets() -> list[str]:
    return benchmark.clean_targets()


def clean_outputs(root: Path) -> list[str]:
    return benchmark.clean_outputs(root)


def assert_clean(root: Path) -> None:
    benchmark.assert_clean(root)


def dependency_snapshot(root: Path, env: dict[str, str]) -> dict:
    return benchmark.dependency_snapshot(root, env)


def warm_dependencies_intact(root: Path, env: dict[str, str], snapshot: dict) -> bool:
    return benchmark.warm_dependencies_intact(root, env, snapshot)


def check_assets(root: Path) -> dict:
    return benchmark.check_assets(root)


def expected_trial_assets(root: Path) -> dict[str, str]:
    """Every source file under app/src/foliate/assets, keyed by its APK path."""
    assets_dir = Path(root) / "app/src/foliate/assets"
    if not assets_dir.is_dir():
        raise ReleaseError(f"Trial assets directory missing: {assets_dir}")
    mapping: dict[str, str] = {}
    for path in sorted(assets_dir.rglob("*")):
        if not path.is_file() or path.name == ".gitignore":
            continue
        member = "assets/" + path.relative_to(assets_dir).as_posix()
        mapping[member] = measure.sha256_file(path)
    missing = [name for name in REQUIRED_TRIAL_ASSETS if name not in mapping]
    if missing:
        raise ReleaseError("Trial assets missing from source tree: " + ", ".join(missing))
    return mapping


def apply_probe_edit(
    root: Path,
    relative: Path = benchmark.PROBE_FILE,
    old: str = benchmark.PROBE_OLD,
    new: str = benchmark.PROBE_NEW,
) -> bytes:
    return benchmark.apply_probe_edit(root, relative, old, new)


def restore_probe_edit(root: Path, original: bytes, relative: Path = benchmark.PROBE_FILE) -> None:
    benchmark.restore_probe_edit(root, original, relative)


def parse_tasks(log_text: str) -> list[dict]:
    return benchmark.parse_tasks(log_text)


def task_executed(tasks: list[dict], name: str) -> bool:
    return any(task["task"] == name and task["state"] == "EXECUTED" for task in tasks)


def compile_release_kotlin_executed(tasks: list[dict]) -> bool:
    return task_executed(tasks, COMPILE_TASK)


def validate_release_tasks(label: str, tasks: list[dict], *, phase: str) -> dict:
    """Require R8 on every release build and shrink on clean cold builds."""
    r8 = task_executed(tasks, R8_TASK)
    shrink = task_executed(tasks, SHRINK_TASK)
    if not r8:
        raise ReleaseError(f"{label}: {R8_TASK} did not execute")
    if phase == "cold" and not shrink:
        raise ReleaseError(f"{label}: {SHRINK_TASK} did not execute in a clean release build")
    return {"r8_executed": r8, "shrink_resources_executed": shrink}


def validate_trial_no_native_build(
    label: str,
    tasks: list[dict],
    *,
    root: Path | None = None,
    started_wall: float | None = None,
) -> dict:
    """Require a trial release not to build CMake/native code or emit engine outputs."""
    build_tasks = [
        task["task"]
        for task in tasks
        if task["state"] == "EXECUTED" and benchmark.native_task_kind(task["task"]) == "build"
    ]
    if build_tasks:
        raise ReleaseError(
            f"{label}: trial release executed native build task(s): " + ", ".join(build_tasks)
        )
    fresh: list[str] = []
    if root is not None:
        newer_than = (
            started_wall - benchmark.FRESHNESS_TOLERANCE_SECONDS
            if started_wall is not None
            else None
        )
        fresh = benchmark.find_built_native(root, newer_than=newer_than)
        if fresh:
            raise ReleaseError(
                f"{label}: trial release produced native engine output(s): " + ", ".join(fresh)
            )
    return {
        "native_build_executed": build_tasks,
        "fresh_native_outputs": fresh,
        "verified": True,
    }


def validate_native_cold_evidence(
    label: str,
    root: Path,
    tasks: list[dict],
    abis: list[str],
    started_wall: float,
) -> dict:
    try:
        return benchmark.validate_native_cold_evidence(label, root, tasks, abis, started_wall)
    except benchmark.BenchmarkError as error:
        raise ReleaseError(str(error)) from error


def check_release_apk(
    apk: Path,
    expected_application_id: str,
    expected_label: str,
    abis: list[str],
    *,
    require_engine: bool,
    run=subprocess.run,
    analyzer: str | None = None,
    aapt2: str | None = None,
    apksigner: str | None = None,
) -> dict:
    """Read a signed release APK and verify identity, signature, ABIs, native and assets."""
    apk = Path(apk)
    if not apk.is_file():
        raise ReleaseError(f"No APK at {apk}")
    analyzer = analyzer or measure.apk_identity.default_analyzer()
    aapt2 = aapt2 or measure.apk_identity.default_aapt2()
    apksigner = apksigner or str(Path(aapt2).with_name("apksigner"))

    try:
        actual_id = measure.apk_identity.application_id(apk, analyzer, run)
        actual_label, debuggable = measure.apk_identity.badging(apk, aapt2, run)
    except measure.apk_identity.AnalyzerError as error:
        raise ReleaseError(f"Could not read {apk}: {error}") from error

    zip_data = measure.zip_measurement(apk)
    fonts: dict[str, dict] = {}
    asset_digests: dict[str, dict] = {}
    generated_assets: list[str] = []
    other_native: list[dict] = []
    try:
        with zipfile.ZipFile(apk) as archive:
            for info in archive.infolist():
                if info.is_dir():
                    continue
                name = info.filename
                if name.startswith("lib/"):
                    parts = name.split("/")
                    if not name.endswith("/" + measure.ENGINE_LIBRARY):
                        other_native.append(
                            {
                                "path": name,
                                "abi": parts[1] if len(parts) >= 3 else "",
                                "uncompressed_bytes": info.file_size,
                                "compressed_bytes": info.compress_size,
                            }
                        )
                elif name.startswith(FONT_PREFIX):
                    data = archive.read(info)
                    fonts[name[len(FONT_PREFIX):]] = {
                        "path": name,
                        "bytes": info.file_size,
                        "sha256": measure.sha256_bytes(data),
                    }
                elif name.startswith("assets/"):
                    data = archive.read(info)
                    asset_digests[name] = {
                        "bytes": info.file_size,
                        "sha256": measure.sha256_bytes(data),
                    }
                    if name.startswith("assets/crengine/"):
                        generated_assets.append(name)
    except (zipfile.BadZipFile, OSError) as error:
        raise ReleaseError(f"Could not read the entries of {apk}: {error}") from error

    problems: list[str] = []
    if actual_id != expected_application_id:
        problems.append(f"application id: expected {expected_application_id}, actual {actual_id}")
    if actual_label != expected_label:
        problems.append(f"label: expected {expected_label}, actual {actual_label}")
    if debuggable:
        problems.append("debuggable: expected no, actual yes")

    expected_abis = sorted(abis)
    actual_abis = zip_data["abi_entries"]
    if require_engine:
        if actual_abis != expected_abis:
            problems.append(f"ABIs: expected {expected_abis}, actual {actual_abis}")
    elif actual_abis and actual_abis != expected_abis:
        problems.append(f"ABIs: unexpected native ABI set {actual_abis}, expected {expected_abis}")

    present = {entry["abi"]: entry for entry in zip_data["native_engine_entries"]}
    if require_engine:
        for abi in expected_abis:
            if abi not in present:
                problems.append(f"{abi}: no lib/{abi}/{measure.ENGINE_LIBRARY} in the APK")
    elif zip_data["native_engine_entries"]:
        problems.append(
            "trial contains engine native library: "
            + ", ".join(entry["path"] for entry in zip_data["native_engine_entries"])
        )
    if not require_engine and generated_assets:
        problems.append("trial contains generated crengine asset(s): " + ", ".join(sorted(generated_assets)))

    font_names = set(fonts)
    expected_font_names = set(EXPECTED_FONTS)
    if font_names != expected_font_names:
        missing_fonts = sorted(expected_font_names - font_names)
        extra_fonts = sorted(font_names - expected_font_names)
        if missing_fonts:
            problems.append("missing fonts: " + ", ".join(missing_fonts))
        if extra_fonts:
            problems.append("unexpected fonts: " + ", ".join(extra_fonts))

    dn = ""
    signed = True
    try:
        dn = measure.signer_dn(apk, apksigner, run)
    except measure.MeasureError as error:
        problems.append(str(error))
        signed = False
    if dn and "CN=Android Debug" not in dn:
        problems.append(f"signer: expected debug certificate (CN=Android Debug), actual {dn}")

    if problems:
        raise ReleaseError(f"Wrong release APK {apk}: " + "; ".join(problems))

    other_native.sort(key=lambda entry: entry["path"])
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
        "signed": signed,
        "debug_signed": bool(dn and "CN=Android Debug" in dn),
        "signer_dn": dn,
        "release_build": not debuggable,
        "abis": actual_abis,
        "expected_abis": expected_abis,
        "native_present": bool(present),
        "native_engine_entries": zip_data["native_engine_entries"],
        "other_native_entries": other_native,
        "fonts": fonts,
        "generated_assets": sorted(generated_assets),
        "asset_digests": asset_digests,
    }


def validate_trial_assets(measurement: dict, expected_assets: dict[str, str]) -> dict:
    digests = measurement.get("asset_digests") or {}
    problems: list[str] = []
    for path, expected in sorted(expected_assets.items()):
        actual = digests.get(path)
        if actual is None:
            problems.append(f"missing {path}")
        elif actual.get("sha256") != expected:
            problems.append(f"changed {path}")
    if problems:
        raise ReleaseError("Trial assets do not match the prepared sources: " + "; ".join(problems))
    return {
        "verified": True,
        "files": len(expected_assets),
        "assets": {path: expected for path, expected in sorted(expected_assets.items())},
    }


def validate_release_measurement(
    measurement: dict,
    variant: str,
    abis: list[str],
    *,
    expected_trial_assets_map: dict[str, str] | None = None,
) -> None:
    spec = VARIANTS[variant]
    if measurement.get("application_id") != spec["application_id"]:
        raise ReleaseError(
            f"{variant}: expected package {spec['application_id']}, "
            f"measured {measurement.get('application_id')}"
        )
    if measurement.get("label") != spec["label"]:
        raise ReleaseError(
            f"{variant}: expected label {spec['label']!r}, measured {measurement.get('label')!r}"
        )
    if measurement.get("debuggable") is not False:
        raise ReleaseError(f"{variant}: release APK must not be debuggable")
    if not measurement.get("signed") or not measurement.get("debug_signed"):
        raise ReleaseError(f"{variant}: APK is not signed with the Android debug key")
    size = measurement.get("size") or {}
    if not isinstance(size.get("bytes"), int) or size["bytes"] <= 0:
        raise ReleaseError(f"{variant}: APK size is missing")
    if not isinstance(size.get("sha256"), str) or not re.fullmatch(r"[0-9a-f]{64}", size["sha256"]):
        raise ReleaseError(f"{variant}: APK SHA-256 is missing")
    if set((measurement.get("fonts") or {}).keys()) != set(EXPECTED_FONTS):
        raise ReleaseError(f"{variant}: expected exactly six bundled fonts")
    if spec["require_engine"]:
        if not measurement.get("native_present"):
            raise ReleaseError(f"{variant}: native reader library is missing from the APK")
        if measurement.get("abis") != sorted(abis):
            raise ReleaseError(
                f"{variant}: expected ABIs {sorted(abis)}, measured {measurement.get('abis')}"
            )
        present = {entry["abi"] for entry in measurement.get("native_engine_entries", [])}
        missing = [abi for abi in abis if abi not in present]
        if missing:
            raise ReleaseError(f"{variant}: missing engine native library for {', '.join(missing)}")
    else:
        if measurement.get("native_present") or measurement.get("native_engine_entries"):
            raise ReleaseError(f"{variant}: trial must not contain libperigee_engine.so")
        if measurement.get("generated_assets"):
            raise ReleaseError(
                f"{variant}: trial must not contain generated assets: "
                + ", ".join(measurement["generated_assets"])
            )
        if expected_trial_assets_map is not None:
            validate_trial_assets(measurement, expected_trial_assets_map)


def validate_shared_fonts(runs: list[dict]) -> dict:
    maps = [run.get("measurement", {}).get("fonts") or {} for run in runs]
    if not maps:
        return {"verified": False, "names": list(EXPECTED_FONTS), "sha256": {}}
    baseline = maps[0]
    if set(baseline) != set(EXPECTED_FONTS):
        raise ReleaseError("The APK does not contain the expected six fonts")
    for fonts in maps[1:]:
        if set(fonts) != set(baseline):
            raise ReleaseError("Control and trial APK font sets differ")
        for name in EXPECTED_FONTS:
            if fonts[name].get("sha256") != baseline[name].get("sha256"):
                raise ReleaseError(f"Font bytes differ between APKs: {name}")
    return {
        "verified": True,
        "names": list(EXPECTED_FONTS),
        "sha256": {name: baseline[name]["sha256"] for name in EXPECTED_FONTS},
        "same_for_all_runs": True,
    }


def default_measure(apk_path: Path, variant: str, abis: list[str]) -> dict:
    spec = VARIANTS[variant]
    return check_release_apk(
        apk_path,
        spec["application_id"],
        spec["label"],
        abis,
        require_engine=spec["require_engine"],
    )


def execute_release_build(
    label: str,
    command: list[str],
    root: Path,
    env: dict[str, str],
    logs_dir: Path,
    runner,
) -> tuple[dict, list[dict]]:
    record, tasks = benchmark.execute_build(label, command, root, env, logs_dir, runner)
    record["compile_kotlin_executed"] = compile_release_kotlin_executed(tasks)
    return record, tasks


def _apk_files_text() -> str:
    return (
        "Matched release build-comparison artifacts (#337).\n\n"
        "Both APKs are signed with the CI runner's Android debug key through\n"
        "signingConfigs.debug for explicit release-measurement flags only.\n"
        "They are non-debuggable release builds, not production releases.\n\n"
        "control-release-NOT-FOR-INSTALL.apk\n"
        "  Ordinary Perigee F-Droid release build used only as the matched control.\n"
        "  CONTROL — NOT FOR INSTALL. Do not install it on a phone.\n\n"
        "trial-release.apk\n"
        "  Isolated Foliate trial F-Droid release build with the same tasks,\n"
        "  ABIs and pinned assets. It omits the native engine and its generated\n"
        "  crengine assets while keeping the six bundled fonts and trial JS.\n"
    )


def _control_label_text() -> str:
    return (
        "CONTROL RELEASE APK — NOT FOR INSTALL\n\n"
        "File: control-release-NOT-FOR-INSTALL.apk\n"
        "This is the ordinary Perigee F-Droid release build used only as the\n"
        "same-runner matched build control. It is signed with the runner's\n"
        "debug key, is not a production release, and is not for installation\n"
        "on a phone.\n"
    )


def _median(values: list[float]) -> float | None:
    return round(statistics.median(values), 3) if values else None


def _delta(trial: float | None, control: float | None) -> float | None:
    if trial is None or control is None:
        return None
    return round(trial - control, 3)


def format_summary(results: dict) -> str:
    lines: list[str] = []
    lines.append("# Matched Foliate release build comparison (#337)")
    lines.append("")
    lines.append(
        "Release-only signed builds: same runner, same tasks, same ABIs, "
        "non-debuggable, R8-minified and resource-shrunk."
    )
    lines.append("")
    config = results.get("config", {})
    lines.append("## Configuration")
    lines.append("")
    lines.append(f"- Source SHA: `{results.get('source', {}).get('sha') or 'unknown'}`")
    lines.append(f"- Workflow run: `{results.get('source', {}).get('workflow_run_id') or 'unknown'}`")
    lines.append(f"- ABIs: `{', '.join(config.get('abis', []))}`")
    lines.append(f"- Tasks: `{', '.join(config.get('tasks', []))}`")
    lines.append(f"- Repeats: {config.get('repeats')}")
    if config.get("order"):
        orders = " → ".join("/".join(order) for order in config["order"])
        lines.append(f"- Alternating order: {orders}")
    assets = results.get("assets", {})
    lines.append(
        "- Pinned assets: "
        f"`{assets.get('revision')}` ({assets.get('files')} files, manifest "
        f"`{assets.get('manifest_sha256')}`)"
    )
    lines.append(
        "- Signing: Android debug key via `signingConfigs.debug` only for "
        "`-PperigeeMeasureRelease=true` builds; production signing variables refused."
    )
    lines.append("")
    lines.append("## Cache and clean policy")
    lines.append("")
    lines.append("- Dependencies are warmed explicitly before timed builds: Gradle cache and")
    lines.append("  `engine/.deps` are kept; timed builds run with `--offline`.")
    lines.append("- Build cache and configuration cache are disabled.")
    lines.append("- Before every cold build, project `build/` outputs, `.gradle`, `.kotlin`")
    lines.append("  and native `.cxx` caches are removed; pinned assets and `engine/.deps` stay.")
    deps = results.get("warm_dependencies", {})
    engine_deps = deps.get("engine_deps", {})
    lines.append(
        f"- Warm engine archives: {len(engine_deps.get('files', []))} files in `engine/.deps`."
    )
    prewarm = results.get("prewarm") or {}
    if prewarm:
        lines.append(
            f"- Untimed prewarm control build: {prewarm.get('seconds')} s "
            f"(`{prewarm.get('log')}`)."
        )
    lines.append("")

    runs = results.get("runs", [])
    cold = [run for run in runs if run.get("phase") == "cold"]
    incremental = [run for run in runs if run.get("phase") == "incremental"]

    lines.append("## Cold builds (clean outputs, native caches reset)")
    lines.append("")
    lines.append(
        "| Repeat | Order | Variant | Seconds | APK bytes | Engine libs | R8 | Shrink | "
        "Build ABIs | Fresh native | SHA-256 |"
    )
    lines.append("|---:|---|---|---:|---:|---|---|---|---|---|---|")
    for run in cold:
        measurement = run.get("measurement", {})
        size = measurement.get("size", {})
        tasks = run.get("tasks", {})
        engine_libs = (
            ", ".join(measurement.get("expected_abis", []))
            if measurement.get("native_present")
            else "none"
        )
        lines.append(
            "| {repeat} | {order} | {variant} | {seconds} | {bytes} | {engine} | "
            "{r8} | {shrink} | {build_abis} | {fresh} | `{sha}` |".format(
                repeat=run.get("repeat"),
                order=" → ".join(run.get("order", [])),
                variant=run.get("variant"),
                seconds=run.get("seconds"),
                bytes=size.get("bytes"),
                engine=engine_libs,
                r8="yes" if run.get("r8_executed") else "no",
                shrink="yes" if run.get("shrink_resources_executed") else "no",
                build_abis=", ".join(tasks.get("native_build_executed_abis", [])) or "none",
                fresh="yes" if run.get("native_cold_compilation") else "no",
                sha=(size.get("sha256") or "")[:12],
            )
        )
    lines.append("")

    lines.append("## Incremental builds (same real source edit, then restored)")
    lines.append("")
    lines.append(
        "| Repeat | Order | Variant | Seconds | APK bytes | Compile task | R8 | "
        "Native build ABIs | APK SHA differs | Probe restored | SHA-256 |"
    )
    lines.append("|---:|---|---|---:|---:|---|---|---|---|---|---|")
    for run in incremental:
        measurement = run.get("measurement", {})
        size = measurement.get("size", {})
        tasks = run.get("tasks", {})
        edit = run.get("probe_edit", {})
        lines.append(
            "| {repeat} | {order} | {variant} | {seconds} | {bytes} | {compile} | "
            "{r8} | {build_abis} | {changed} | {restored} | `{sha}` |".format(
                repeat=run.get("repeat"),
                order=" → ".join(run.get("order", [])),
                variant=run.get("variant"),
                seconds=run.get("seconds"),
                bytes=size.get("bytes"),
                compile="yes" if run.get("compile_kotlin_executed") else "no",
                r8="yes" if run.get("r8_executed") else "no",
                build_abis=", ".join(tasks.get("native_build_executed_abis", [])) or "none",
                changed="yes" if run.get("apk_changed_from_cold") else "no",
                restored="yes" if edit.get("restored") else "no",
                sha=(size.get("sha256") or "")[:12],
            )
        )
    lines.append("")

    lines.append("## Summary")
    lines.append("")
    lines.append("| Metric | Control | Trial | Trial − Control |")
    lines.append("|---|---:|---:|---:|")
    for phase, label in (("cold", "Cold median seconds"), ("incremental", "Incremental median seconds")):
        phase_runs = cold if phase == "cold" else incremental
        control = _median([run["seconds"] for run in phase_runs if run.get("variant") == "control"])
        trial = _median([run["seconds"] for run in phase_runs if run.get("variant") == "trial"])
        lines.append(f"| {label} | {control} | {trial} | {_delta(trial, control)} |")
    control_size = None
    trial_size = None
    for variant in ("control", "trial"):
        sizes = [
            run.get("measurement", {}).get("size", {}).get("bytes")
            for run in cold
            if run.get("variant") == variant
        ]
        sizes = [size for size in sizes if isinstance(size, int)]
        median_size = int(statistics.median(sizes)) if sizes else None
        if variant == "control":
            control_size = median_size
        else:
            trial_size = median_size
    lines.append(
        f"| Cold APK median bytes | {control_size} | {trial_size} | {_delta(trial_size, control_size)} |"
    )
    lines.append("")

    lines.append("## Release checks")
    lines.append("")
    if runs:
        measurements = [run.get("measurement", {}) for run in runs]
        all_non_debuggable = all(m.get("debuggable") is False for m in measurements)
        all_debug_signed = all(m.get("debug_signed") for m in measurements)
        all_r8 = all(run.get("r8_executed") for run in runs)
        cold_shrink = all(run.get("shrink_resources_executed") for run in cold) if cold else False
        lines.append(
            f"- Both APKs non-debuggable release builds: **{'yes' if all_non_debuggable else 'no'}**."
        )
        lines.append(
            f"- Both APKs signed with the Android debug certificate: **{'yes' if all_debug_signed else 'no'}**."
        )
        lines.append(
            f"- R8 minify executed on every build: **{'yes' if all_r8 else 'no'}**; "
            f"resource shrink executed in every clean cold build: **{'yes' if cold_shrink else 'no'}**."
        )
        control_cold = [run for run in cold if run.get("variant") == "control"]
        if control_cold:
            verified = all(
                run.get("native_cold_compilation")
                and run.get("native_cold_evidence", {}).get("verified")
                for run in control_cold
            )
            lines.append(
                f"- Control native code rebuilt per ABI in every clean build: "
                f"**{'yes' if verified else 'no'}** "
                "(per-ABI `buildCMake` executed and fresh `libperigee_engine.so` outputs verified)."
            )
            measurement = control_cold[-1].get("measurement", {})
            detail = ", ".join(
                f"{entry.get('abi')}: {entry.get('uncompressed_bytes')} bytes"
                for entry in measurement.get("native_engine_entries", [])
            )
            lines.append(f"- Control `libperigee_engine.so`: {detail or 'none'}.")
            other = measurement.get("other_native_entries", [])
            if other:
                lines.append(
                    "- Other native libraries in control APK (allowed): "
                    + ", ".join(entry["path"] for entry in other)
                    + "."
                )
        trial_runs = [run for run in runs if run.get("variant") == "trial"]
        if trial_runs:
            no_engine = all(
                not run.get("measurement", {}).get("native_engine_entries") for run in trial_runs
            )
            no_build_cmake = all(
                not run.get("tasks", {}).get("native_build_executed") for run in trial_runs
            )
            no_generated = all(
                not run.get("measurement", {}).get("generated_assets") for run in trial_runs
            )
            lines.append(
                f"- Trial has no `libperigee_engine.so`: **{'yes' if no_engine else 'no'}**; "
                f"no `buildCMake` executed: **{'yes' if no_build_cmake else 'no'}**; "
                f"no generated crengine assets: **{'yes' if no_generated else 'no'}**."
            )
            other = trial_runs[-1].get("measurement", {}).get("other_native_entries", [])
            if other:
                lines.append(
                    "- Other native libraries in trial APK (allowed): "
                    + ", ".join(entry["path"] for entry in other)
                    + "."
                )
        shared_fonts = results.get("shared_fonts") or {}
        if shared_fonts.get("verified"):
            lines.append(
                "- Six bundled fonts byte-identical across control and trial APKs: **yes** "
                f"({', '.join(shared_fonts.get('names', []))})."
            )
        else:
            lines.append("- Six bundled fonts byte-identical across control and trial APKs: **no**.")
        trial_assets = results.get("trial_assets") or {}
        if trial_assets:
            lines.append(
                f"- Trial JS assets present and matched to prepared sources: "
                f"**{'yes' if trial_assets.get('verified') else 'no'}** "
                f"({trial_assets.get('files')} files)."
            )
    else:
        lines.append("- No completed release builds.")
    lines.append("")

    lines.append("## Artifacts")
    lines.append("")
    lines.append(
        "- `control-release-NOT-FOR-INSTALL.apk` — **CONTROL, NOT FOR INSTALL**. "
        "Ordinary Perigee release control saved for size and native checks only."
    )
    lines.append(
        "- `trial-release.apk` — isolated Foliate trial release measurement build with "
        "the same tasks and ABIs."
    )
    lines.append("- `*.apk.sha256` — checksums; `measurements/results.json`, "
                 "`measurements/summary.md` and `measurements/logs/` — measurements and logs.")
    lines.append("")
    if results.get("error"):
        lines.append("## Error")
        lines.append("")
        lines.append(f"- {results['error']}")
        lines.append("")
    return "\n".join(lines)


def write_outputs(out: Path, results: dict) -> None:
    out = Path(out)
    benchmark._reject_symlink_components(out, "output")
    measurements = out / "measurements"
    benchmark._reject_symlink_components(measurements, "output")
    measurements.mkdir(parents=True, exist_ok=True)
    (measurements / "results.json").write_text(
        json.dumps(results, indent=2, sort_keys=True) + "\n", encoding="utf-8"
    )
    (measurements / "summary.md").write_text(format_summary(results), encoding="utf-8")


def run_release_comparison(
    root: Path,
    out: Path,
    *,
    gradlew: str,
    abis: list[str],
    repeats: int,
    runner=benchmark.streaming_runner,
    measure_fn=None,
    clean_fn=clean_outputs,
    env: dict[str, str] | None = None,
    prewarm: bool = True,
) -> dict:
    benchmark._reject_symlink_components(Path(out), "output")
    root = Path(root).resolve()
    out = Path(out).resolve()
    abis = parse_abis(abis)
    orders = schedule(repeats)
    base_env = dict(os.environ if env is None else env)
    assert_release_environment(base_env)
    child_env = release_environment(base_env)
    measure_fn = measure_fn or default_measure

    measurements_dir = out / "measurements"
    logs_dir = measurements_dir / "logs"
    apks_dir = out / "apks"
    if out.exists() and (not out.is_dir() or any(out.iterdir())):
        raise ReleaseError("Choose a fresh output directory; existing results are never deleted")
    for directory in (measurements_dir, logs_dir, apks_dir):
        benchmark._reject_symlink_components(directory, "output")
        directory.mkdir(parents=True, exist_ok=True)

    assets = check_assets(root)
    trial_asset_expectations = expected_trial_assets(root)
    shutil.copyfile(root / "app/src/foliate/assets/UPSTREAM.json", measurements_dir / "UPSTREAM.json")
    (apks_dir / "README.txt").write_text(_apk_files_text(), encoding="utf-8")
    (apks_dir / "control-release-NOT-FOR-INSTALL.txt").write_text(
        _control_label_text(), encoding="utf-8"
    )

    results: dict = {
        "issue": 337,
        "stage": 5,
        "scope": "release-only",
        "experiment": "matched integrated Foliate release build comparison",
        "generated_utc": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "source": {
            "sha": base_env.get("GITHUB_SHA"),
            "workflow_run_id": base_env.get("GITHUB_RUN_ID"),
        },
        "runner": {
            "platform": platform.platform(),
            "machine": platform.machine(),
            "cpu_count": os.cpu_count(),
            "python": platform.python_version(),
        },
        "toolchain": {
            "ndk": base_env.get("NDK_VERSION"),
            "cmake": base_env.get("CMAKE_VERSION"),
        },
        "config": {
            "variants": {
                name: {
                    "properties": list(spec["properties"]),
                    "application_id": spec["application_id"],
                    "label": spec["label"],
                    "artifact": spec["artifact"],
                    "install_note": spec["install_note"],
                    "release_only": True,
                    "debuggable": False,
                    "require_engine": spec["require_engine"],
                }
                for name, spec in VARIANTS.items()
            },
            "tasks": [TASK],
            "abis": abis,
            "repeats": repeats,
            "order": [list(order) for order in orders],
            "gradle_flags": [
                "--console=plain",
                "--no-daemon",
                "--no-build-cache",
                "--no-configuration-cache",
                "--offline",
            ],
            "signing": "Android debug key via signingConfigs.debug for explicit measurement flags only; production signing variables refused",
            "release_checks": {
                "non_debuggable": True,
                "r8": True,
                "shrink_resources": True,
                "trial_no_engine_native_library": True,
                "trial_no_build_cmake": True,
                "trial_no_generated_assets": True,
                "six_same_fonts": True,
                "trial_js_present": True,
                "allow_other_native_libraries": True,
            },
            "probe_edit": {
                "file": benchmark.PROBE_FILE.as_posix(),
                "old": benchmark.PROBE_OLD,
                "new": benchmark.PROBE_NEW,
                "identical_for_both_variants": True,
            },
            "offline_timed_builds": True,
        },
        "assets": assets,
        "shared_fonts": None,
        "trial_assets": None,
        "warm_dependencies": {},
        "prewarm": None,
        "runs": [],
        "apk_artifacts": {},
    }
    write_outputs(out, results)

    try:
        if prewarm:
            clean_before = clean_fn(root)
            command = gradle_command(gradlew, abis, "control", offline=False)
            build_record, _ = execute_release_build(
                "prewarm-control", command, root, child_env, logs_dir, runner
            )
            clean_after = clean_fn(root)
            assert_clean(root)
            snapshot = dependency_snapshot(root, child_env)
            if not snapshot["engine_deps"]["files"]:
                raise ReleaseError("Warm engine dependency archives are missing after prewarm")
            results["warm_dependencies"] = snapshot
            results["prewarm"] = {
                "variant": "control",
                "offline": False,
                **build_record,
                "cleaned_before": clean_before,
                "cleaned_after": clean_after,
            }
        else:
            results["warm_dependencies"] = dependency_snapshot(root, child_env)
        results["cache_policy"] = {
            "warm_dependencies_explicit": True,
            "timed_builds_offline": True,
            "build_cache": False,
            "configuration_cache": False,
            "clean_before_each_cold": clean_targets(),
            "preserved": ["engine/.deps", "Gradle dependency cache", "pinned reader assets"],
        }
        write_outputs(out, results)

        for repeat, order in enumerate(orders, start=1):
            for position, variant in enumerate(order, start=1):
                assert_release_environment(base_env)
                clean_fn(root)
                assert_clean(root)
                if not warm_dependencies_intact(root, child_env, results["warm_dependencies"]):
                    raise ReleaseError(
                        f"Warm dependency caches were not intact before repeat {repeat} {variant}"
                    )
                spec = VARIANTS[variant]

                cold_label = f"cold-r{repeat}-p{position}-{variant}"
                cold_cmd = gradle_command(gradlew, abis, variant, offline=True)
                cold_started = time.time()
                cold_record, cold_tasks = execute_release_build(
                    cold_label, cold_cmd, root, child_env, logs_dir, runner
                )
                cold_task_checks = validate_release_tasks(cold_label, cold_tasks, phase="cold")
                if spec["require_engine"]:
                    cold_native = validate_native_cold_evidence(
                        cold_label, root, cold_tasks, abis, cold_started
                    )
                    cold_native_compilation = True
                else:
                    cold_native = validate_trial_no_native_build(
                        cold_label, cold_tasks, root=root, started_wall=cold_started
                    )
                    cold_native_compilation = False
                apk_path = root / DEFAULT_APK
                if not apk_path.is_file():
                    raise ReleaseError(f"{cold_label}: no APK at {DEFAULT_APK}")
                cold_measurement = measure_fn(apk_path, variant, list(abis))
                validate_release_measurement(
                    cold_measurement,
                    variant,
                    abis,
                    expected_trial_assets_map=(
                        None if spec["require_engine"] else trial_asset_expectations
                    ),
                )
                cold_run = {
                    "repeat": repeat,
                    "position": position,
                    "order": list(order),
                    "variant": variant,
                    "phase": "cold",
                    **cold_record,
                    **cold_task_checks,
                    "measurement": cold_measurement,
                    "native_cold_compilation": cold_native_compilation,
                    "native_cold_evidence": cold_native,
                    "native_build_files": cold_native.get("fresh_native_outputs", []),
                    "warm_dependencies_intact": True,
                }
                results["runs"].append(cold_run)

                artifact_name = spec["artifact"]
                artifact_path = apks_dir / artifact_name
                shutil.copyfile(apk_path, artifact_path)
                artifact_sha = measure.sha256_file(artifact_path)
                if artifact_sha != cold_measurement["size"]["sha256"]:
                    raise ReleaseError(f"{cold_label}: saved APK hash differs from measurement")
                results["apk_artifacts"][variant] = {
                    "file": artifact_name,
                    "bytes": artifact_path.stat().st_size,
                    "sha256": artifact_sha,
                    "label": spec["label"],
                    "install_note": spec["install_note"],
                    "phase_saved": "cold",
                    "repeat_saved": repeat,
                }
                write_outputs(out, results)

                original = apply_probe_edit(root)
                edit_info = {
                    "file": benchmark.PROBE_FILE.as_posix(),
                    "old": benchmark.PROBE_OLD,
                    "new": benchmark.PROBE_NEW,
                    "sha256_before": measure.sha256_bytes(original),
                    "sha256_after": measure.sha256_file(root / benchmark.PROBE_FILE),
                }
                try:
                    incremental_label = f"incremental-r{repeat}-p{position}-{variant}"
                    incremental_cmd = gradle_command(gradlew, abis, variant, offline=True)
                    incremental_started = time.time()
                    incremental_record, incremental_tasks = execute_release_build(
                        incremental_label, incremental_cmd, root, child_env, logs_dir, runner
                    )
                    incremental_task_checks = validate_release_tasks(
                        incremental_label, incremental_tasks, phase="incremental"
                    )
                    if not compile_release_kotlin_executed(incremental_tasks):
                        raise ReleaseError(
                            f"{incremental_label}: {COMPILE_TASK} did not execute for the real source edit"
                        )
                    if spec["require_engine"]:
                        incremental_trial_native = None
                    else:
                        incremental_trial_native = validate_trial_no_native_build(
                            incremental_label,
                            incremental_tasks,
                            root=root,
                            started_wall=incremental_started,
                        )
                    if not apk_path.is_file():
                        raise ReleaseError(f"{incremental_label}: no APK at {DEFAULT_APK}")
                    incremental_measurement = measure_fn(apk_path, variant, list(abis))
                    validate_release_measurement(
                        incremental_measurement,
                        variant,
                        abis,
                        expected_trial_assets_map=(
                            None if spec["require_engine"] else trial_asset_expectations
                        ),
                    )
                    apk_changed = (
                        incremental_measurement["size"]["sha256"]
                        != cold_measurement["size"]["sha256"]
                    )
                    if not apk_changed:
                        raise ReleaseError(
                            f"{incremental_label}: APK did not change after the source edit"
                        )
                    incremental_run = {
                        "repeat": repeat,
                        "position": position,
                        "order": list(order),
                        "variant": variant,
                        "phase": "incremental",
                        **incremental_record,
                        **incremental_task_checks,
                        "measurement": incremental_measurement,
                        "probe_edit": edit_info,
                        "apk_changed_from_cold": apk_changed,
                        "native_cold_compilation": False,
                        "native_build_executed_abis": benchmark.native_build_executed_abis(
                            incremental_tasks
                        ),
                    }
                    if incremental_trial_native is not None:
                        incremental_run["native_cold_evidence"] = incremental_trial_native
                        incremental_run["native_build_files"] = incremental_trial_native[
                            "fresh_native_outputs"
                        ]
                    results["runs"].append(incremental_run)
                finally:
                    restore_probe_edit(root, original)
                    edit_info["restored_sha256"] = measure.sha256_file(root / benchmark.PROBE_FILE)
                    edit_info["restored"] = (
                        edit_info["restored_sha256"] == edit_info["sha256_before"]
                    )
                write_outputs(out, results)

        results["shared_fonts"] = validate_shared_fonts(results["runs"])
        results["trial_assets"] = validate_trial_assets(
            next(
                run["measurement"]
                for run in results["runs"]
                if run["variant"] == "trial"
            ),
            trial_asset_expectations,
        )
        for variant, spec in VARIANTS.items():
            artifact_path = apks_dir / spec["artifact"]
            if not artifact_path.is_file():
                raise ReleaseError(f"Missing final artifact {artifact_path.name}")
            digest = measure.sha256_file(artifact_path)
            (apks_dir / f"{spec['artifact']}.sha256").write_text(
                f"{digest}  {spec['artifact']}\n", encoding="utf-8"
            )
        write_outputs(out, results)
        return results
    except Exception as error:
        results["error"] = str(error)
        write_outputs(out, results)
        raise


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, required=True, help="output directory")
    parser.add_argument("--root", type=Path, default=ROOT, help="repository root")
    parser.add_argument("--gradlew", default="./gradlew", help="Gradle wrapper path")
    parser.add_argument("--abis", default="arm64-v8a,armeabi-v7a")
    parser.add_argument("--repeats", type=int, default=2)
    return parser


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = build_parser()
    args = parser.parse_args(argv)
    try:
        args.abis = parse_abis(args.abis)
    except ValueError as error:
        parser.error(str(error))
    if args.repeats < 2:
        parser.error("--repeats must be at least 2 for alternating matched repeats")
    return args


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)
    try:
        results = run_release_comparison(
            args.root,
            args.out,
            gradlew=args.gradlew,
            abis=args.abis,
            repeats=args.repeats,
        )
    except (ReleaseError, benchmark.BenchmarkError, measure.MeasureError) as error:
        print(f"::error::{error}", file=sys.stderr)
        return 1
    except ValueError as error:
        print(f"::error::{error}", file=sys.stderr)
        return 1
    print(f"Wrote {Path(args.out) / 'measurements' / 'results.json'}")
    print(f"Wrote {Path(args.out) / 'measurements' / 'summary.md'}")
    if results.get("error"):
        print(f"::error::{results['error']}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
