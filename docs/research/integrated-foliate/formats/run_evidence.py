#!/usr/bin/env python3
"""Run the local, non-Gradle evidence for formats and import safety.

Usage (from the repository root):

    python3 docs/research/integrated-foliate/formats/run_evidence.py WORK_DIR [--large]

What it actually runs:
  1. inventory.py against the repository source.
  2. make_fixtures.py into WORK_DIR/fixtures, which also writes
     expectations.tsv with the expected outcome, reason category, message
     substring and SHA-256 for every fixture.
  3. A standard-library check that the valid representative book fixtures
     (EPUB, FB2, FB2-in-zip, TXT, HTML/HTM, RTF, DOCX, ODT) are well formed.
     Signature-only probes for FB3/MOBI/PRC/PDB/DOC/CHM are reported as
     untested formats, not as valid books.
  4. Kotlin compiler (2.2.20 from the local Gradle cache by default)
     compiling the real TrialArchive.kt, TrialArchiveTest.kt, shared TestBook.kt
     and the standalone TrialFormatProbe.kt.
  5. JUnitCore on org.evsyukov.perigee.reader.TrialArchiveTest.
  6. TrialFormatProbe on the generated fixtures using the real validator,
     asserting outcome, rejection category, reason substring and file hash.

This is not Android, Robolectric, Builder or an APK build. It does not run
BookImport/BookFile/WebView. Those are exercised by the instrumentation tests
in TrialFormatsTest and TrialImportTest on the Android test runner.
"""

from __future__ import annotations

import argparse
import os
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[4]
HERE = Path(__file__).resolve().parent
CACHE = Path(os.environ.get("GRADLE_HOME_CACHE", Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle")) / "caches/modules-2/files-2.1"))
SDK = Path(os.environ.get("ANDROID_HOME", Path.home() / "Android/Sdk"))
JAVA = Path(os.environ.get("JAVA", shutil.which("java") or "java"))
KOTLIN_VERSION = os.environ.get("KOTLIN_VERSION", "2.2.20")
FB2_NS = "{http://www.gribuser.ru/xml/fictionbook/2.0}"
ODT_MIMETYPE = "application/vnd.oasis.opendocument.text"


def one(pattern: str) -> Path:
    matches = sorted(CACHE.glob(pattern))
    if not matches:
        raise SystemExit(f"missing local dependency: {pattern}")
    return matches[-1]


def check_fb2(path: Path) -> None:
    root = ET.fromstring(path.read_bytes())
    if root.tag != f"{FB2_NS}FictionBook" or root.find(f"{FB2_NS}body") is None:
        raise SystemExit(f"not a FictionBook fixture: {path.name}")


def check_rtf(path: Path) -> None:
    text = path.read_text(encoding="ascii")
    if not text.startswith("{\\rtf1"):
        raise SystemExit(f"not an RTF fixture: {path.name}")
    depth = 0
    index = 0
    while index < len(text):
        char = text[index]
        if char == "\\":
            index += 2
            continue
        if char == "{":
            depth += 1
        elif char == "}":
            depth -= 1
            if depth < 0:
                raise SystemExit(f"unbalanced RTF braces: {path.name}")
        index += 1
    if depth != 0:
        raise SystemExit(f"unbalanced RTF braces: {path.name}")


def check_representative(root: Path) -> None:
    directory = root / "representative"
    for name in ("valid.epub", "nested.epub"):
        path = directory / name
        with zipfile.ZipFile(path) as archive:
            if archive.testzip() is not None:
                raise SystemExit(f"corrupt EPUB fixture: {name}")
            names = set(archive.namelist())
            if "META-INF/container.xml" not in names or "mimetype" not in names:
                raise SystemExit(f"incomplete EPUB fixture: {name}")
            ET.fromstring(archive.read("META-INF/container.xml"))
            opf_names = [entry for entry in names if entry.endswith(".opf")]
            if len(opf_names) != 1:
                raise SystemExit(f"EPUB fixture has no single OPF: {name}")
            ET.fromstring(archive.read(opf_names[0]))
            if name == "valid.epub":
                ET.fromstring(archive.read("OEBPS/Text/chapter.xhtml"))

    check_fb2(directory / "valid.fb2")
    with zipfile.ZipFile(directory / "valid.fb2.zip") as archive:
        if archive.testzip() is not None or archive.namelist() != ["format-fixture.fb2"]:
            raise SystemExit("bad FB2 zip fixture")
        fb2_root = ET.fromstring(archive.read("format-fixture.fb2"))
        if fb2_root.tag != f"{FB2_NS}FictionBook":
            raise SystemExit("bad FB2 inside valid.fb2.zip")

    text = (directory / "valid.txt").read_text(encoding="utf-8")
    if not text.strip() or "Fixture plain text." not in text:
        raise SystemExit("bad TXT fixture")
    for name in ("valid.html", "valid.htm"):
        root_element = ET.fromstring((directory / name).read_bytes())
        if root_element.tag != "html" or root_element.find(".//p") is None:
            raise SystemExit(f"bad HTML fixture: {name}")
    check_rtf(directory / "valid.rtf")

    with zipfile.ZipFile(directory / "valid.docx") as archive:
        if archive.testzip() is not None:
            raise SystemExit("corrupt DOCX fixture")
        for name in ("[Content_Types].xml", "_rels/.rels", "word/document.xml"):
            if name not in archive.namelist():
                raise SystemExit(f"incomplete DOCX fixture: missing {name}")
            ET.fromstring(archive.read(name))

    with zipfile.ZipFile(directory / "valid.odt") as archive:
        if archive.testzip() is not None:
            raise SystemExit("corrupt ODT fixture")
        entries = archive.infolist()
        if not entries or entries[0].filename != "mimetype" or entries[0].compress_type != zipfile.ZIP_STORED:
            raise SystemExit("ODT fixture mimetype is not stored first")
        if archive.read("mimetype").decode() != ODT_MIMETYPE:
            raise SystemExit("ODT fixture mimetype content is wrong")
        for name in ("META-INF/manifest.xml", "content.xml", "styles.xml", "meta.xml"):
            if name not in archive.namelist():
                raise SystemExit(f"incomplete ODT fixture: missing {name}")
            ET.fromstring(archive.read(name))

    for name in ("signature.fb3", "signature.mobi", "signature.prc", "signature.pdb", "signature.doc", "signature.chm"):
        if not (directory / name).is_file():
            raise SystemExit(f"missing signature-only fixture: {name}")
    print("fixture check OK: valid EPUB/FB2/FB2.zip/TXT/HTML/HTM/RTF/DOCX/ODT; "
          "signature-only probes (not valid books, untested formats): FB3 MOBI PRC PDB DOC CHM")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("work", type=Path)
    parser.add_argument("--large", action="store_true", help="also build and validate the >32 MiB archive")
    args = parser.parse_args()
    work: Path = args.work.resolve()
    fixtures = work / "fixtures"
    out = work / "classes"
    out.mkdir(parents=True, exist_ok=True)

    compiler = one(f"org.jetbrains.kotlin/kotlin-compiler-embeddable/{KOTLIN_VERSION}/*/*.jar")
    stdlib = one(f"org.jetbrains.kotlin/kotlin-stdlib/{KOTLIN_VERSION}/*/*.jar")
    script = one(f"org.jetbrains.kotlin/kotlin-script-runtime/{KOTLIN_VERSION}/*/*.jar")
    reflect_candidates = sorted(CACHE.glob(f"org.jetbrains.kotlin/kotlin-reflect/{KOTLIN_VERSION}/*/*.jar"))
    if not reflect_candidates:
        reflect_candidates = sorted(CACHE.glob("org.jetbrains.kotlin/kotlin-reflect/2.2.*/*/*.jar"))
    if not reflect_candidates:
        raise SystemExit("missing local kotlin-reflect 2.2.x")
    reflect = reflect_candidates[-1]
    annotations = one("org.jetbrains/annotations/*/*/annotations-*.jar")
    coroutines = one("org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/1.11.0/*/*.jar")
    junit = one("junit/junit/4.13.2/*/*.jar")
    hamcrest = one("org.hamcrest/hamcrest-core/1.3/*/*.jar")
    android_jar = SDK / "platforms/android-36/android.jar"
    if not android_jar.is_file():
        raise SystemExit(f"missing android.jar: {android_jar}")
    if not JAVA.is_file():
        raise SystemExit(f"missing java: {JAVA}")

    steps = [
        [sys.executable, str(HERE / "inventory.py")],
        [sys.executable, str(HERE / "make_fixtures.py"), str(fixtures)]
        + (["--large"] if args.large else []),
    ]
    sources = [
        ROOT / "app/src/main/kotlin/org/evsyukov/perigee/reader/TrialArchive.kt",
        ROOT / "app/src/test/kotlin/org/evsyukov/perigee/reader/TrialArchiveTest.kt",
        ROOT / "app/src/sharedTest/kotlin/org/evsyukov/perigee/reader/TestBook.kt",
        HERE / "TrialFormatProbe.kt",
    ]
    compiler_cp = os.pathsep.join(str(p) for p in [compiler, stdlib, script, reflect, annotations, coroutines])
    compile_command = [
        str(JAVA), "-cp", compiler_cp,
        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
        "-no-stdlib", "-no-reflect",
        "-cp", os.pathsep.join(str(p) for p in [stdlib, android_jar, junit, hamcrest]),
        "-d", str(out),
        *[str(path) for path in sources],
    ]
    steps.append(compile_command)

    runtime_cp = os.pathsep.join(str(p) for p in [out, stdlib, android_jar, junit, hamcrest])
    steps.append([str(JAVA), "-cp", runtime_cp, "org.junit.runner.JUnitCore",
                  "org.evsyukov.perigee.reader.TrialArchiveTest"])
    steps.append([str(JAVA), "-cp", runtime_cp, "org.evsyukov.perigee.reader.TrialFormatProbe",
                  str(fixtures)])

    for index, command in enumerate(steps):
        print("+", " ".join(command), flush=True)
        result = subprocess.run(command)
        if result.returncode != 0:
            return result.returncode
        if index == 1:
            check_representative(fixtures)
    return 0


if __name__ == "__main__":
    sys.exit(main())
