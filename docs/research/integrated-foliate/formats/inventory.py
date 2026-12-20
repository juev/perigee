#!/usr/bin/env python3
"""Check the recorded format and trial-routing inventory against source.

This is a source-level drift check, not a runtime test. Run from the repository
root:

    python3 docs/research/integrated-foliate/formats/inventory.py

It reads the real Library.FORMATS list, the share/open MIME filter in the main
manifest, the Foliate manifest overlay, and the trial-only guards in BookImport,
BookFile and MainActivity. Exit code 1 means one of the expected boundaries
changed or disappeared.
"""

from __future__ import annotations

import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[4]
LIBRARY = ROOT / "data/src/main/kotlin/org/evsyukov/perigee/data/Library.kt"
MANIFEST = ROOT / "app/src/main/AndroidManifest.xml"
OVERLAY = ROOT / "app/src/foliate/AndroidManifest.xml"
BOOK_IMPORT = ROOT / "app/src/main/kotlin/org/evsyukov/perigee/library/BookImport.kt"
BOOK_FILE = ROOT / "app/src/main/kotlin/org/evsyukov/perigee/library/BookFile.kt"
MAIN = ROOT / "app/src/main/kotlin/org/evsyukov/perigee/MainActivity.kt"
GRADLE = ROOT / "app/build.gradle.kts"

EXPECTED_FORMATS = [
    "fb2.zip", "epub", "fb2", "fb3", "mobi", "prc", "pdb", "txt", "rtf",
    "doc", "docx", "odt", "html", "htm", "chm",
]
EXPECTED_SHARE_MIMES = {
    "application/epub+zip",
    "application/x-fictionbook+xml",
    "application/x-fictionbook",
    "application/x-zip-compressed-fb2",
    "application/x-mobipocket-ebook",
    "application/rtf",
    "application/msword",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "application/vnd.oasis.opendocument.text",
    "application/vnd.ms-htmlhelp",
    "application/x-chm",
    "application/zip",
    "application/octet-stream",
}
ANDROID = "{http://schemas.android.com/apk/res/android}"


def fail(message: str) -> None:
    print(f"FAIL: {message}")
    raise SystemExit(1)


def read(path: Path) -> str:
    if not path.is_file():
        fail(f"missing {path.relative_to(ROOT)}")
    return path.read_text()


NS = {"android": "http://schemas.android.com/apk/res/android", "tools": "http://schemas.android.com/tools"}


def formats() -> list[str]:
    text = read(LIBRARY)
    match = re.search(r"val FORMATS = listOf\((.*?)\)", text, re.S)
    if match is None:
        fail("Library.FORMATS not found")
        raise AssertionError
    return re.findall(r'"([^"]+)"', match.group(1))


def share_mimes() -> set[str]:
    manifest = ET.fromstring(read(MANIFEST))
    activity = manifest.find(".//activity[@android:name='.library.ShareActivity']", NS)
    if activity is None:
        fail("ShareActivity missing")
        raise AssertionError
    mimes = set()
    for data in activity.findall("./intent-filter/data", NS):
        value = data.attrib.get(ANDROID + "mimeType")
        if value:
            mimes.add(value)
    return mimes


def check_offline_overlay() -> None:
    root = ET.fromstring(read(OVERLAY))
    internet = root.find("./uses-permission[@android:name='android.permission.INTERNET']", NS)
    if internet is None or internet.attrib.get("{http://schemas.android.com/tools}node") != "remove":
        fail("foliate overlay does not remove INTERNET")
    app = root.find("./application", NS)
    if app is None or app.attrib.get("{http://schemas.android.com/tools}replace") != "android:usesCleartextTraffic":
        fail("foliate overlay does not force cleartext off")
    redirect = root.find(".//activity[@android:name='.server.SignInRedirectActivity']", NS)
    if redirect is None or redirect.attrib.get("{http://schemas.android.com/tools}node") != "remove":
        fail("foliate overlay does not remove the sign-in callback")
    gradle = read(GRADLE)
    if 'buildConfigField("boolean", "FOLIATE_TRIAL", "false")' not in gradle:
        fail("ordinary FOLIATE_TRIAL default is missing")
    if 'buildConfigField("boolean", "FOLIATE_TRIAL", "true")' not in gradle or "applicationIdSuffix = \".foliatetrial\"" not in gradle:
        fail("trial variant isolation is missing")


def check_routes() -> None:
    import_text = read(BOOK_IMPORT)
    if 'BuildConfig.FOLIATE_TRIAL && format != "epub"' not in import_text:
        fail("BookImport trial format guard is missing")
    if "total > TRIAL_COPY_LIMIT" not in import_text:
        fail("BookImport trial copy limit is missing")
    file_text = read(BOOK_FILE)
    for needle in [
        "TRIAL_COPY_LIMIT = 32L * 1024 * 1024",
        "if (BuildConfig.FOLIATE_TRIAL) {",
        "if (format != \"epub\") return null",
        "TrialArchive.validate(file)",
    ]:
        if needle not in file_text:
            fail(f"BookFile trial guard missing: {needle}")
    if "!trialBookMatches(partial, book.id)" not in file_text and "trialIdentity(partial) != book.id" not in file_text:
        fail("BookFile changed-copy identity guard is missing")
    main = read(MAIN)
    if "BuildConfig.FOLIATE_TRIAL && isTrialEpub(opened)" not in main:
        fail("MainActivity trial routing guard is missing")
    if "ActivityResultContracts.OpenDocument()" not in main:
        fail("picker route is missing")
    if "sharedFiles(intent)" not in read(ROOT / "app/src/main/kotlin/org/evsyukov/perigee/library/ShareActivity.kt"):
        fail("share intent route is missing")
    if "TreeSource(app.contentResolver" not in read(ROOT / "app/src/main/kotlin/org/evsyukov/perigee/library/LibraryScan.kt"):
        fail("tree scan route is missing")


def main() -> int:
    found_formats = formats()
    if found_formats != EXPECTED_FORMATS:
        fail(f"Library.FORMATS changed: {found_formats}")
    mimes = share_mimes()
    if mimes != EXPECTED_SHARE_MIMES:
        fail(f"Share MIME filters changed: missing={EXPECTED_SHARE_MIMES - mimes} extra={mimes - EXPECTED_SHARE_MIMES}")
    check_offline_overlay()
    check_routes()
    print(f"formats={len(found_formats)}: {', '.join(found_formats)}")
    print(f"trial_allowed=epub; rejected_extensions={len(found_formats) - 1}")
    print(f"share_mimes={len(mimes)}; picker=any OpenDocument; tree=LibraryScanner; offline_overlay=ok")
    print("INVENTORY PASS")
    return 0


if __name__ == "__main__":
    sys.exit(main())
