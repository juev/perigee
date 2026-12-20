#!/usr/bin/env python3
"""Fetch and pin the foliate-js assets used by the Perigee trial reader.

Usage:
    python3 tools/foliate/fetch.py
    python3 tools/foliate/fetch.py --check
    python3 tools/foliate/fetch.py --out /tmp/foliate-assets
    python3 tools/foliate/fetch.py --archive /path/to/source.tar.gz --license /path/to/zip-license.txt

The fetched files are not committed. This script downloads the exact upstream
tarball, checks its SHA-256, extracts only the modules an EPUB reflowable
reader needs into the same layout as the earlier standalone probe (the JS
modules at the asset root, `vendor/zip.js` in `vendor/`), checks every
extracted file, applies the small local sandbox patch to paginator.js, and
writes a manifest with the resulting hashes.
No third-party JavaScript is modified except the documented paginator sandbox
line, which removes `allow-scripts` from the book iframe. Combined with the
CSP in index.html, book documents cannot execute script.
"""

from __future__ import annotations

import argparse
import hashlib
import io
import json
import sys
import tarfile
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DEFAULT_OUT = ROOT / "app/src/foliate/assets"

UPSTREAM_REPO = "https://github.com/johnfactotum/foliate-js"
REVISION = "78914aef4466eb960965702401634c2cb348e9b1"
TARBALL_URL = f"https://codeload.github.com/johnfactotum/foliate-js/tar.gz/{REVISION}"
TARBALL_SHA256 = "4878cd5f04073af5046ea543da73a963a7f9e1a4b30ddc63ac86cea5adf02f38"

# foliate/vendor/zip.js bundles @zip.js/zip.js 2.8.22 (BSD-3-Clause), see
# foliate-js/package-lock.json.  This is the license file pinned by the #333/#334
# standalone probes and by this trial.
ZIP_LICENSE_URL = (
    "https://raw.githubusercontent.com/gildas-lormeau/zip.js/"
    "63b6a4ec87f97cd2c20d2998556fdcfef7131879/LICENSE"
)
ZIP_LICENSE_SHA256 = "1b7ebc8d7889ed25491484ab2b102370742ca6c0b26650a0c62cc2269b579b84"
ZIP_LICENSE_NAME = "LICENSE.zip.js"

# Files required by view.js for a reflowable EPUB:
#   view.js -> epubcfi.js, progress.js, overlayer.js, text-walker.js,
#              dynamic epub.js, paginator.js, vendor/zip.js
#   epub.js -> epubcfi.js
#   paginator.js has no imports.
# fflate.js is only used by the MOBI path and is therefore omitted.
UPSTREAM_FILES = {
    "LICENSE": "b621ffc351fe263bc9b09dd0bc1c9332fda9c462a3904c1e4f0b4d3236b9c28c",
    "view.js": "e0093af921feb03bb58fb51aeedc321fa108a4158d215f6913ecf7925415c945",
    "epub.js": "dfe347495039e9b5991478986ec6b7713cf9efbcd8f475a77ef7b967c5176298",
    "epubcfi.js": "e1a688ad5c84bf31f33cef467f92c7a6d060a0f17ec37c1d3c048e9c7b1cf645",
    "progress.js": "544f5e90babc0cb31c5caf971a5f06dd6249ec06600cb62f672fa7179811fde1",
    "overlayer.js": "d3d3396e3083277ccbd4f17c407621159b22a407107e43ce75ca3014578094fb",
    "search.js": "31e846bdc095a645de0e94f7baa2c9e136561a363a2f774d4032e72cfa1fb0ef",
    "text-walker.js": "4ad740ab6142b5be428700ef4d270253cef6649cf6e047ae7d2698a7aec65e92",
    "paginator.js": "51cec81572d5d182e231fe68ce9c3b5489a0976b36172060516336ba893565ea",
    "vendor/zip.js": "2a0d43157e4a447c6e43351225758795b75a33e8dfec10c6767248df2182949a",
}

PATCHES = {
    "paginator.js": [
        (
            "        // `allow-scripts` is needed for events because of WebKit bug\n"
            "        // https://bugs.webkit.org/show_bug.cgi?id=218086\n"
            "        this.#iframe.setAttribute('sandbox', 'allow-same-origin allow-scripts')",
            "        // Perigee trial: book content is untrusted; block all book scripts.\n"
            "        // Chromium WebView does not need `allow-scripts` for parent listeners.\n"
            "        this.#iframe.setAttribute('sandbox', 'allow-same-origin')",
        )
    ]
}

PATCHED_HASHES = {
    "paginator.js": "21406bef95466f614c7e48ec979bc8151130ce406d7f4125f2e774f6070e0079",
}

# Expected hashes after applying PATCHES; unchanged files keep their upstream hash.
FINAL_HASHES = {**UPSTREAM_FILES, **PATCHED_HASHES}


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def download(url: str, limit: int = 16 * 1024 * 1024) -> bytes:
    request = urllib.request.Request(url, headers={"User-Agent": "perigee-foliate-fetch/1"})
    with urllib.request.urlopen(request, timeout=60) as response:
        chunks = []
        total = 0
        while True:
            chunk = response.read(1024 * 1024)
            if not chunk:
                break
            total += len(chunk)
            if total > limit:
                raise ValueError(f"download exceeds {limit} bytes: {url}")
            chunks.append(chunk)
        return b"".join(chunks)


def read_input(path: str | None, url: str, expected: str, label: str) -> bytes:
    if path:
        data = Path(path).read_bytes()
    else:
        data = download(url)
    actual = sha256(data)
    if actual != expected:
        raise ValueError(
            f"{label}: SHA-256 mismatch\nexpected {expected}\nactual   {actual}"
        )
    return data


def extract(tarball: bytes, member: str) -> bytes:
    prefix = f"foliate-js-{REVISION}/"
    target = prefix + member
    with tarfile.open(fileobj=io.BytesIO(tarball), mode="r:gz") as tar:
        try:
            info = tar.getmember(target)
        except KeyError as error:
            raise ValueError(f"missing upstream file: {member}") from error
        if not info.isfile():
            raise ValueError(f"not a regular file: {member}")
        file = tar.extractfile(info)
        if file is None:
            raise ValueError(f"cannot read {member}")
        data = file.read()
    expected = UPSTREAM_FILES[member]
    if sha256(data) != expected:
        raise ValueError(f"{member}: upstream SHA-256 mismatch")
    return data


def apply_patches(member: str, data: bytes) -> bytes:
    text = data.decode("utf-8")
    for old, new in PATCHES.get(member, []):
        if old not in text:
            raise ValueError(f"{member}: patch context not found")
        text = text.replace(old, new, 1)
    patched = text.encode("utf-8")
    expected = FINAL_HASHES[member]
    if sha256(patched) != expected:
        raise ValueError(f"{member}: patched SHA-256 mismatch")
    return patched


def build(out: Path, tarball: bytes, license_data: bytes) -> None:
    out.mkdir(parents=True, exist_ok=True)
    manifest = {
        "upstream": UPSTREAM_REPO,
        "revision": REVISION,
        "tarball": TARBALL_URL,
        "tarballSha256": TARBALL_SHA256,
        "zipJsLicense": {
            "url": ZIP_LICENSE_URL,
            "sha256": ZIP_LICENSE_SHA256,
            "bundledVersion": "2.8.22",
        },
        "files": {},
    }
    for member, upstream_hash in UPSTREAM_FILES.items():
        data = extract(tarball, member)
        final = apply_patches(member, data)
        destination = out / member
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_bytes(final)
        manifest["files"][member] = {
            "sha256": sha256(final),
            "upstreamSha256": upstream_hash,
            "patched": member in PATCHES,
        }
    license_path = out / ZIP_LICENSE_NAME
    license_path.write_bytes(license_data)
    manifest["files"][ZIP_LICENSE_NAME] = {
        "sha256": sha256(license_data),
        "upstreamSha256": ZIP_LICENSE_SHA256,
        "patched": False,
    }
    (out / "UPSTREAM.json").write_text(
        json.dumps(manifest, indent=2, sort_keys=True) + "\n", encoding="utf-8"
    )


def check(out: Path) -> None:
    missing = []
    wrong = []
    for member, expected in FINAL_HASHES.items():
        path = out / member
        if not path.is_file():
            missing.append(member)
        elif sha256(path.read_bytes()) != expected:
            wrong.append(member)
    license_path = out / ZIP_LICENSE_NAME
    if not license_path.is_file():
        missing.append(ZIP_LICENSE_NAME)
    elif sha256(license_path.read_bytes()) != ZIP_LICENSE_SHA256:
        wrong.append(ZIP_LICENSE_NAME)
    manifest_path = out / "UPSTREAM.json"
    if not manifest_path.is_file():
        missing.append("UPSTREAM.json")
    else:
        try:
            manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
            if manifest.get("revision") != REVISION:
                wrong.append("UPSTREAM.json")
        except (ValueError, OSError):
            wrong.append("UPSTREAM.json")
    if missing or wrong:
        details = []
        if missing:
            details.append("missing: " + ", ".join(missing))
        if wrong:
            details.append("wrong hash: " + ", ".join(wrong))
        raise SystemExit(f"{out}: " + "; ".join(details))
    print(f"{out}: pinned foliate-js {REVISION} OK")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, default=DEFAULT_OUT)
    parser.add_argument("--archive", help="use an already downloaded tarball")
    parser.add_argument("--license", help="use an already downloaded zip.js LICENSE")
    parser.add_argument("--check", action="store_true", help="verify existing output only")
    args = parser.parse_args()
    if args.check:
        check(args.out)
        return 0
    tarball = read_input(args.archive, TARBALL_URL, TARBALL_SHA256, "foliate-js tarball")
    license_data = read_input(args.license, ZIP_LICENSE_URL, ZIP_LICENSE_SHA256, "zip.js license")
    build(args.out, tarball, license_data)
    check(args.out)
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (ValueError, OSError, urllib.error.URLError) as error:
        print(f"fetch failed: {error}", file=sys.stderr)
        sys.exit(1)
