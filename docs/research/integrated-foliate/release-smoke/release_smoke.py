#!/usr/bin/env python3
"""Smoke-test the installed, non-debuggable, minified Foliate trial APK on the CI emulator.

    python3 docs/research/integrated-foliate/release-smoke/release_smoke.py \
        --apk app-fdroid-release.apk --epub trial.epub [--out evidence-dir] \
        [--fixed-epub fidelity/fixed.epub --reflowable-epub fidelity/reflowable.epub] [--offline]

The APK must be the signed, minified release trial package
org.evsyukov.perigee.foliatetrial (label Perigee Foliate Trial). The EPUB must
be the public synthetic trial.epub from tools/foliate/make_fixtures.py; the
optional fidelity pair comes from the formats generator with `--fidelity`.
No private book, account or sync server is used.

The script refuses a non-emulator, an API level other than 36, an unsupported
CPU ABI and an already-installed trial package. It uses plain adb shell and
exec-out only: no root, no run-as, no uninstall and no data clearing. With
`--offline` it enables airplane mode and disables Wi-Fi and mobile data on the
disposable emulator. It pushes the public EPUBs to /sdcard/Download and drives
the app's own picker (DocumentsUI) through UIAutomator XML dumps. No
screenshots are taken. Rotation forces the disposable emulator display through
WindowManager user rotation while the reader is open.

For the fidelity pair it checks import, first open, the internal link,
logical position after portrait/landscape rotation and after force-stop and
relaunch, for both fixed-layout and reflowable EPUBs.

Exit codes: 0 passed, 1 smoke check failed, 2 missing input/tool/usage.
"""

from __future__ import annotations

import argparse
import hashlib
import itertools
import json
import os
import re
import shutil
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
import zipfile
from collections import namedtuple
from pathlib import Path

PACKAGE = "org.evsyukov.perigee.foliatetrial"
LABEL = "Perigee Foliate Trial"
LAUNCHER = "org.evsyukov.perigee.MainActivity"
REMOTE_DIR = "/sdcard/Download"
REMOTE_EPUB = REMOTE_DIR + "/trial.epub"
ANDROID = "{http://schemas.android.com/apk/res/android}"
SUPPORTED_ABIS = ("x86_64", "arm64-v8a")
REQUIRED_APK_ASSETS = (
    "assets/index.html",
    "assets/reader.js",
    "assets/features.js",
    "assets/notes.js",
    "assets/LICENSE",
    "assets/LICENSE.zip.js",
    "assets/UPSTREAM.json",
    "assets/view.js",
    "assets/epub.js",
    "assets/epubcfi.js",
    "assets/fixed-layout.js",
    "assets/progress.js",
    "assets/overlayer.js",
    "assets/search.js",
    "assets/text-walker.js",
    "assets/paginator.js",
    "assets/vendor/zip.js",
)
REQUIRED_MANIFEST_FILES = (
    "LICENSE",
    "LICENSE.zip.js",
    "view.js",
    "epub.js",
    "epubcfi.js",
    "fixed-layout.js",
    "progress.js",
    "overlayer.js",
    "search.js",
    "text-walker.js",
    "paginator.js",
    "vendor/zip.js",
)
FIDELITY_TEXT = ("Harbour chapter", "Visit the hill", "Permanent hill marker.")
MAX_EPUB_BYTES = 32 * 1024 * 1024
MAX_DEFINED_APP_CLASSES = 100
MENU_CONTROLS = ("Search", "Contents", "Settings")
ERROR_TEXTS = (
    "This file cannot be opened.",
    "Not a book Perigee reads",
    "The book could not be read",
    "The file could not be copied into the app",
    "The file could not be opened",
    "Nothing was added",
)
Screen = namedtuple("Screen", "nodes xml")
Tools = namedtuple("Tools", "aapt2 apksigner analyzer")
_UI_DUMPS = itertools.count(1)


class SmokeFailure(Exception):
    """An artifact, device or UI check did not pass."""


class ToolError(Exception):
    """An input, SDK tool or adb invocation could not be used."""


# --------------------------------------------------------------------------- SDK tools


def _version_key(path: Path):
    return [int(part) if part.isdigit() else 0 for part in re.split(r"[.-]", path.name)]


def sdk_tools() -> Tools:
    home = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not home:
        raise ToolError("ANDROID_HOME or ANDROID_SDK_ROOT is not set")
    root = Path(home)
    build_tools = root / "build-tools"
    versions = sorted((p for p in build_tools.iterdir() if p.is_dir()), key=_version_key) if build_tools.is_dir() else []
    if not versions:
        raise ToolError(f"no build-tools under {build_tools}")
    latest = versions[-1]
    analyzer = root / "cmdline-tools/latest/bin/apkanalyzer"
    if not analyzer.is_file():
        found = shutil.which("apkanalyzer")
        if not found:
            raise ToolError(f"apkanalyzer not found at {analyzer} or on PATH")
        analyzer = Path(found)
    tools = Tools(str(latest / "aapt2"), str(latest / "apksigner"), str(analyzer))
    for name, path in (("aapt2", tools.aapt2), ("apksigner", tools.apksigner), ("apkanalyzer", tools.analyzer)):
        if not Path(path).is_file():
            raise ToolError(f"{name} not found at {path}")
    return tools


def _run_tool(command, run=subprocess.run, fail_on_exit=True):
    try:
        result = run(command, capture_output=True, text=True, encoding="utf-8", errors="replace")
    except OSError as error:
        raise ToolError(f"cannot run {command[0]}: {error}") from error
    if fail_on_exit and result.returncode != 0:
        message = (result.stderr or result.stdout or "").strip()
        raise ToolError(f"{Path(command[0]).name} exited {result.returncode}: {message}")
    return result


# --------------------------------------------------------------------------- pure checks


def parse_bounds(value):
    match = re.fullmatch(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", value or "")
    if not match:
        return None
    x1, y1, x2, y2 = map(int, match.groups())
    return x1, y1, x2, y2


def node_center(node):
    bounds = parse_bounds(node.get("bounds"))
    if not bounds or bounds[2] <= bounds[0] or bounds[3] <= bounds[1]:
        raise SmokeFailure(f"UI node has no usable bounds: {node.get('text') or node.get('content-desc') or node!r}")
    x1, y1, x2, y2 = bounds
    return (x1 + x2) // 2, (y1 + y2) // 2


def parse_ui(xml_text):
    root = ET.fromstring(xml_text)
    nodes = []
    for node in root.iter("node"):
        nodes.append(dict(node.attrib))
    return nodes


def node_packages(nodes):
    return {n.get("package", "") for n in nodes if n.get("package")}


def _labels(node):
    return [value.strip() for value in (node.get("text", ""), node.get("content-desc", "")) if value and value.strip()]


def find_nodes(nodes, label, package=None, exact=True):
    found = []
    needle = label.casefold()
    for node in nodes:
        if package is not None and node.get("package") != package:
            continue
        if any((value == label) if exact else (needle in value.casefold()) for value in _labels(node)):
            found.append(node)
    return found


def find_node(nodes, label, package=None, exact=True, clickable_first=False):
    found = find_nodes(nodes, label, package=package, exact=exact)
    if clickable_first:
        for node in found:
            if node.get("clickable") == "true":
                return node
    return found[0] if found else None


def find_epub_node(nodes, filename):
    stem = filename.rsplit(".", 1)[0].casefold()
    needle = filename.casefold()
    found = []
    for node in nodes:
        if any(value.casefold() in (needle, stem) for value in _labels(node)):
            found.append(node)
    for node in found:
        if node.get("clickable") == "true":
            return node
    return found[0] if found else None


def find_webview(nodes):
    for node in nodes:
        if node.get("package") == PACKAGE and "WebView" in (node.get("class") or ""):
            return node
    return None


def first_error(nodes):
    for node in nodes:
        for value in _labels(node):
            for error in ERROR_TEXTS:
                if error.casefold() in value.casefold():
                    return value
            if value.casefold() in {e.casefold() for e in ERROR_TEXTS}:
                return value
    return None


def summarize(nodes):
    labels = []
    for node in nodes:
        for value in _labels(node):
            if value not in labels:
                labels.append(value)
    preview = "; ".join(labels[:12])
    if len(labels) > 12:
        preview += "; ..."
    packages = ", ".join(sorted(node_packages(nodes)))
    return f"packages [{packages}]: {preview}"


def menu_evidence(nodes, expected_title):
    error = first_error(nodes)
    if error:
        raise SmokeFailure(f"reader error on screen: {error}")
    if PACKAGE not in node_packages(nodes):
        return None
    descriptions = {(n.get("content-desc") or "").strip() for n in nodes}
    if not all(control in descriptions for control in MENU_CONTROLS):
        return None
    if not any(expected_title in _labels(n) for n in nodes):
        return None
    positions = [v for n in nodes for v in _labels(n) if re.fullmatch(r"\d+ of \d+", v)]
    if not positions:
        return None
    return {"title": expected_title, "position": positions[0], "controls": list(MENU_CONTROLS)}


def parse_badging(text):
    info = {"package": None, "versionCode": None, "versionName": None, "label": None,
            "debuggable": False, "launcher": None}
    for raw in text.splitlines():
        line = raw.strip()
        if line.startswith("package:"):
            match = re.search(r"name='([^']*)'", line)
            if match:
                info["package"] = match.group(1)
            for key in ("versionCode", "versionName"):
                match = re.search(rf"{key}='([^']*)'", line)
                if match:
                    info[key] = match.group(1)
        elif line.startswith("application-label:'"):
            match = re.fullmatch(r"application-label:'(.*)'", line)
            if match:
                info["label"] = match.group(1)
        elif line == "application-debuggable":
            info["debuggable"] = True
        elif line.startswith("launchable-activity:"):
            match = re.search(r"name='([^']*)'", line)
            if match:
                info["launcher"] = match.group(1)
    if not info["package"] or not info["label"] or not info["launcher"]:
        raise ToolError("aapt2 badging did not give package, label and launcher")
    return info


def check_badging(info):
    wrong = []
    if info["package"] != PACKAGE:
        wrong.append(f"package {info['package']} (expected {PACKAGE})")
    if info["label"] != LABEL:
        wrong.append(f"label {info['label']} (expected {LABEL})")
    if info["debuggable"]:
        wrong.append("application-debuggable is set")
    if info["launcher"] != LAUNCHER:
        wrong.append(f"launcher {info['launcher']} (expected {LAUNCHER})")
    if "foliate" not in (info.get("versionName") or "").lower():
        wrong.append(f"versionName {info.get('versionName')} is not a Foliate trial build")
    if wrong:
        raise SmokeFailure("APK badging is wrong: " + "; ".join(wrong))


def check_manifest(manifest_xml, package=PACKAGE):
    try:
        root = ET.fromstring(manifest_xml)
    except ET.ParseError as error:
        raise ToolError(f"unreadable binary manifest: {error}") from error
    wrong = []
    if root.get("package") != package:
        wrong.append(f"manifest package {root.get('package')} (expected {package})")
    permissions = {node.get(ANDROID + "name") for node in root.findall("uses-permission")}
    if "android.permission.INTERNET" in permissions:
        wrong.append("INTERNET permission is present")
    if "SignInRedirectActivity" in manifest_xml or "oauth2-callback" in manifest_xml:
        wrong.append("sign-in redirect activity is present")
    application = root.find("application")
    if application is None:
        raise ToolError("manifest has no application element")
    if (application.get(ANDROID + "debuggable") or "").lower() == "true":
        wrong.append("manifest application is debuggable")
    authorities = []
    for provider in application.findall("provider"):
        authorities.extend((provider.get(ANDROID + "authorities") or "").split(";"))
    authorities = [a for a in authorities if a]
    if f"{package}.quote-files" not in authorities:
        wrong.append(f"missing provider {package}.quote-files")
    if any(not authority.startswith(package + ".") or ";" in authority for authority in authorities):
        wrong.append(f"provider authorities not isolated: {authorities}")
    launcher = False
    for activity in application.findall("activity"):
        name = activity.get(ANDROID + "name") or ""
        if name not in (LAUNCHER, ".MainActivity") or activity.get(ANDROID + "exported") != "true":
            continue
        actions = {a.get(ANDROID + "name") for f in activity.findall("intent-filter") for a in f.findall("action")}
        categories = {c.get(ANDROID + "name") for f in activity.findall("intent-filter") for c in f.findall("category")}
        if "android.intent.action.MAIN" in actions and "android.intent.category.LAUNCHER" in categories:
            launcher = True
    if not launcher:
        wrong.append("exported MAIN/LAUNCHER activity is missing")
    if wrong:
        raise SmokeFailure("APK manifest is not the isolated trial: " + "; ".join(wrong))
    return {"permissions": sorted(p for p in permissions if p), "authorities": sorted(set(authorities))}


def parse_app_classes(dex_output):
    classes = []
    for line in dex_output.splitlines():
        if not line.startswith("C "):
            continue
        parts = line.split("\t")
        name = parts[3] if len(parts) >= 4 else line.split()[-1]
        if name.startswith("org.evsyukov.perigee."):
            classes.append(name)
    return sorted(set(classes))


def check_minified(dex_output):
    app_classes = parse_app_classes(dex_output)
    if len(app_classes) > MAX_DEFINED_APP_CLASSES:
        raise SmokeFailure(
            f"APK looks unminified: {len(app_classes)} defined org.evsyukov.perigee classes "
            f"(limit {MAX_DEFINED_APP_CLASSES}; a release R8 build keeps manifest components only)"
        )
    if "org.evsyukov.perigee.reader.TrialReaderKt" in app_classes:
        raise SmokeFailure("APK looks unminified: TrialReaderKt keeps its source name")
    return app_classes


def check_native_libs(entries, device_abi="x86_64"):
    libs = {}
    for entry in entries:
        parts = entry.split("/")
        if len(parts) == 3 and parts[0] == "lib" and parts[1] and parts[2]:
            libs.setdefault(parts[1], set()).add(parts[2])
    if not libs:
        return []
    target = libs.get(device_abi, set())
    missing = []
    for abi, names in libs.items():
        for name in sorted(names):
            if name not in target:
                missing.append(f"lib/{abi}/{name}")
    if missing:
        raise SmokeFailure(
            f"APK has native libraries without {device_abi} equivalents: " + ", ".join(missing[:6])
            + ("..." if len(missing) > 6 else "")
            + f"; build an APK for the {device_abi} emulator"
        )
    return sorted(libs)


def inspect_apk_zip(apk, device_abi="x86_64"):
    try:
        with zipfile.ZipFile(apk) as archive:
            entries = archive.namelist()
            names = set(entries)
            missing = [required for required in REQUIRED_APK_ASSETS if required not in names]
            if missing:
                raise SmokeFailure("APK lacks Foliate asset(s): " + ", ".join(missing))
            try:
                manifest = json.loads(archive.read("assets/UPSTREAM.json").decode("utf-8"))
            except (OSError, ValueError, UnicodeDecodeError) as error:
                raise SmokeFailure(f"APK UPSTREAM.json is unreadable: {error}") from error
            files = manifest.get("files")
            revision = manifest.get("revision")
            if not isinstance(revision, str) or not revision or not isinstance(files, dict) or not files:
                raise SmokeFailure("APK UPSTREAM.json has no revision or file list")
            omitted = [name for name in REQUIRED_MANIFEST_FILES if name not in files]
            if omitted:
                raise SmokeFailure("APK UPSTREAM.json omits: " + ", ".join(omitted))
            for member, metadata in sorted(files.items()):
                member_path = Path(member)
                if member_path.is_absolute() or ".." in member_path.parts or not member:
                    raise SmokeFailure(f"APK UPSTREAM.json has unsafe path {member!r}")
                expected = metadata.get("sha256") if isinstance(metadata, dict) else None
                if not isinstance(expected, str) or not re.fullmatch(r"[0-9a-f]{64}", expected):
                    raise SmokeFailure(f"APK UPSTREAM.json has no SHA-256 for {member!r}")
                entry = "assets/" + member_path.as_posix()
                if entry not in names:
                    raise SmokeFailure(f"APK lacks manifest asset {entry}")
                actual = hashlib.sha256(archive.read(entry)).hexdigest()
                if actual != expected:
                    raise SmokeFailure(f"APK asset {entry} differs from UPSTREAM.json")
    except zipfile.BadZipFile as error:
        raise ToolError(f"cannot read APK {apk}: {error}") from error
    except OSError as error:
        raise ToolError(f"cannot read APK {apk}: {error}") from error
    abis = check_native_libs(entries, device_abi=device_abi)
    digest = hashlib.sha256()
    size = 0
    with open(apk, "rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
            size += len(chunk)
    return {"sha256": digest.hexdigest(), "bytes": size, "native_abis": abis,
            "native_libraries": "engine-free" if not abis else ",".join(abis)}


def inspect_epub(epub):
    try:
        size = epub.stat().st_size
    except OSError as error:
        raise ToolError(f"cannot read EPUB {epub}: {error}") from error
    if size <= 0 or size > MAX_EPUB_BYTES:
        raise ToolError(f"EPUB size {size} is outside the trial's 0..{MAX_EPUB_BYTES} byte limit")
    try:
        with zipfile.ZipFile(epub) as archive:
            infos = archive.infolist()
            if not infos or infos[0].filename != "mimetype" or infos[0].compress_type != zipfile.ZIP_STORED:
                raise ToolError("EPUB mimetype is not the first stored entry")
            if archive.read("mimetype") != b"application/epub+zip":
                raise ToolError("EPUB mimetype content is not application/epub+zip")
            container = ET.fromstring(archive.read("META-INF/container.xml"))
            rootfiles = [n for n in container.iter() if n.tag.rsplit("}", 1)[-1] == "rootfile"]
            full_path = rootfiles[0].get("full-path") if len(rootfiles) == 1 else None
            if not full_path:
                raise ToolError("EPUB container does not name one package document")
            package = ET.fromstring(archive.read(full_path))
            title = None
            for element in package.iter():
                if element.tag.rsplit("}", 1)[-1] == "title" and element.text and element.text.strip():
                    title = element.text.strip()
                    break
            if not title:
                raise ToolError("EPUB package has no dc:title")
    except (OSError, KeyError, ET.ParseError, zipfile.BadZipFile) as error:
        raise ToolError(f"not a readable public EPUB {epub}: {error}") from error
    digest = hashlib.sha256()
    with open(epub, "rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return {"sha256": digest.hexdigest(), "bytes": size, "title": title}


def check_device_props(props):
    wrong = []
    if props.get("ro.build.version.sdk") != "36":
        wrong.append(f"API level {props.get('ro.build.version.sdk')} (expected 36)")
    abi = props.get("ro.product.cpu.abi", "")
    abilist = props.get("ro.product.cpu.abilist", "")
    if abi not in SUPPORTED_ABIS or abi not in abilist.split(","):
        wrong.append(f"ABI {abi} / {abilist} (expected one of {', '.join(SUPPORTED_ABIS)})")
    emulator = (
        props.get("ro.kernel.qemu") == "1"
        or props.get("ro.boot.qemu") == "1"
        or props.get("ro.hardware", "").lower() in {"ranchu", "goldfish", "cutf_cvm"}
    )
    if not emulator:
        wrong.append(f"not an emulator (ro.kernel.qemu={props.get('ro.kernel.qemu')}, ro.hardware={props.get('ro.hardware')})")
    if wrong:
        raise SmokeFailure("refusing this device: " + "; ".join(wrong))
    return {"sdk": props.get("ro.build.version.sdk"), "release": props.get("ro.build.version.release"),
            "abi": abi, "abilist": abilist, "qemu": props.get("ro.kernel.qemu"),
            "hardware": props.get("ro.hardware")}


def check_installed_dump(dump):
    if not dump.strip():
        raise SmokeFailure("dumpsys package gave no installed package")
    flag_tokens = set()
    for match in re.finditer(r"\b[A-Za-z]*[Ff]lags=\[([^\]]*)\]", dump):
        flag_tokens.update(match.group(1).split())
    if "DEBUGGABLE" in flag_tokens:
        raise SmokeFailure("installed package has the DEBUGGABLE flag")
    if "android.permission.INTERNET" in dump:
        raise SmokeFailure("installed package requests android.permission.INTERNET")
    version = re.search(r"\bversionName=(\S+)", dump)
    if not version:
        raise SmokeFailure("installed package has no versionName")
    code = re.search(r"\bversionCode=(\d+)", dump)
    return {"versionName": version.group(1), "versionCode": code.group(1) if code else None,
            "debuggable": False, "flags": sorted(flag_tokens)}


# --------------------------------------------------------------------------- adb and UI


class Adb:
    def __init__(self, binary="adb", serial=None):
        self.prefix = [binary] + (["-s", serial] if serial else [])

    def run(self, *args, check=True, timeout=90):
        command = self.prefix + [str(arg) for arg in args]
        try:
            result = subprocess.run(command, capture_output=True, text=True, encoding="utf-8",
                                    errors="replace", timeout=timeout)
        except OSError as error:
            raise ToolError(f"cannot run {' '.join(command)}: {error}") from error
        except subprocess.TimeoutExpired as error:
            raise SmokeFailure(f"timed out after {timeout}s: {' '.join(command)}") from error
        if check and result.returncode != 0:
            message = (result.stderr or result.stdout or "").strip()
            raise SmokeFailure(f"{' '.join(command)} exited {result.returncode}: {message}")
        return result

    def shell(self, *args, check=True, timeout=90):
        return self.run("shell", *args, check=check, timeout=timeout)


def dump_ui(adb, timeout=25):
    remote = f"/data/local/tmp/perigee-release-smoke-{next(_UI_DUMPS)}.xml"
    result = adb.run("shell", "uiautomator", "dump", remote, check=False, timeout=timeout)
    output = ((result.stdout or "") + (result.stderr or "")).strip()
    if result.returncode != 0 or "ERROR:" in output:
        raise SmokeFailure(f"uiautomator dump failed: {output}")
    cat = adb.run("exec-out", "cat", remote, check=False, timeout=timeout)
    xml_text = (cat.stdout or "").lstrip()
    if cat.returncode != 0 or not xml_text.startswith("<?xml"):
        raise SmokeFailure(f"uiautomator dump had no XML: {output}")
    try:
        return Screen(parse_ui(xml_text), xml_text)
    except ET.ParseError as error:
        raise SmokeFailure(f"unreadable UI dump: {error}") from error


def wait_ui(adb, what, predicate, timeout):
    deadline = time.monotonic() + timeout
    last = "nothing seen"
    while time.monotonic() < deadline:
        try:
            screen = dump_ui(adb)
        except SmokeFailure as error:
            last = str(error)
            time.sleep(0.5)
            continue
        value = predicate(screen.nodes)
        if value:
            return screen, value
        last = summarize(screen.nodes)
        time.sleep(0.5)
    raise SmokeFailure(f"timed out after {timeout:g}s waiting for {what}; last UI: {last}")


def tap_node(adb, node):
    x, y = node_center(node)
    adb.shell("input", "tap", str(x), str(y))


def save(out, name, text):
    if out is not None:
        path = out / name
        path.write_text(text, encoding="utf-8")
        return path.name
    return None


def wake(adb):
    adb.shell("input", "keyevent", "KEYCODE_WAKEUP", check=False)
    adb.shell("wm", "dismiss-keyguard", check=False)
    adb.shell("input", "keyevent", "82", check=False)


def device_props(adb):
    props = {}
    for key in ("ro.build.version.sdk", "ro.build.version.release", "ro.product.cpu.abi",
                "ro.product.cpu.abilist", "ro.kernel.qemu", "ro.boot.qemu", "ro.hardware"):
        props[key] = adb.shell("getprop", key).stdout.strip()
    return props


def package_installed(adb):
    result = adb.shell("pm", "path", PACKAGE, check=False)
    return result.returncode == 0 and "package:" in (result.stdout or "")


def install_apk(adb, apk):
    result = adb.run("install", "-r", str(apk), check=False, timeout=180)
    output = ((result.stdout or "") + (result.stderr or "")).strip()
    if result.returncode != 0 or not any(line.strip() == "Success" for line in output.splitlines()):
        raise SmokeFailure(f"adb install failed: {output}")
    return output


def verify_installed(adb):
    path = adb.shell("pm", "path", PACKAGE, check=False)
    if path.returncode != 0 or "package:" not in (path.stdout or ""):
        raise SmokeFailure(f"installed package {PACKAGE} was not found: {(path.stdout or path.stderr).strip()}")
    dump = adb.shell("dumpsys", "package", PACKAGE).stdout
    info = check_installed_dump(dump)
    info["path"] = [line.strip() for line in path.stdout.splitlines() if line.strip().startswith("package:")][-1]
    return info


def push_epub(adb, epub):
    remote = f"{REMOTE_DIR}/{Path(epub).name}"
    adb.shell("mkdir", "-p", REMOTE_DIR)
    result = adb.run("push", str(epub), remote, check=False, timeout=60)
    if result.returncode != 0:
        raise SmokeFailure(f"adb push failed: {((result.stdout or '') + (result.stderr or '')).strip()}")
    return remote


def go_offline(adb):
    adb.shell("svc", "wifi", "disable", check=False)
    adb.shell("svc", "data", "disable", check=False)
    adb.shell("cmd", "connectivity", "airplane-mode", "enable", check=False)
    time.sleep(0.5)
    value = adb.shell("settings", "get", "global", "airplane_mode_on", check=False).stdout.strip()
    if value != "1":
        raise SmokeFailure(f"could not make the disposable emulator offline (airplane_mode_on={value!r})")
    return {"airplane_mode_on": value, "wifi": "disabled", "mobile_data": "disabled"}


def set_rotation(adb, rotation):
    # On API 36 a bare settings write does not change the display rotation;
    # WindowManager's user-rotation lock applies it once the display is told
    # to follow the user rotation instead of the app's orientation request.
    adb.shell("cmd", "window", "fixed-to-user-rotation", "enabled", check=False)
    adb.shell("cmd", "window", "set-ignore-orientation-request", "true", check=False)
    adb.shell("settings", "put", "system", "accelerometer_rotation", "0", check=False)
    adb.shell("wm", "user-rotation", "lock", str(rotation), check=False)
    time.sleep(0.9)


def resolve_launcher(adb):
    result = adb.shell("cmd", "package", "resolve-activity", "--brief", "-a", "android.intent.action.MAIN",
                       "-c", "android.intent.category.LAUNCHER", "-p", PACKAGE)
    lines = [line.strip() for line in result.stdout.splitlines() if "/" in line]
    if not lines:
        raise SmokeFailure(f"no launcher activity resolved for {PACKAGE}: {result.stdout.strip()}")
    component = lines[-1]
    pkg, _, activity = component.partition("/")
    if pkg != PACKAGE or activity not in (LAUNCHER, ".MainActivity"):
        raise SmokeFailure(f"resolved launcher is {component}, expected {PACKAGE}/{LAUNCHER}")
    return f"{pkg}/{LAUNCHER}"


def start_launcher(adb, component):
    result = adb.shell("am", "start", "-W", "-a", "android.intent.action.MAIN",
                       "-c", "android.intent.category.LAUNCHER", "-n", component)
    output = result.stdout
    if "Status: ok" not in output and "Activity:" not in output:
        raise SmokeFailure(f"launcher did not start: {output.strip()}")


def wait_library(adb, timeout):
    def predicate(nodes):
        error = first_error(nodes)
        if error:
            raise SmokeFailure(f"error on library screen: {error}")
        if PACKAGE not in node_packages(nodes):
            return None
        return "Open a book" if find_node(nodes, "Open a book", PACKAGE) else None
    return wait_ui(adb, "library screen with 'Open a book'", predicate, timeout)


def pick_epub(adb, filename, timeout, out=None, prefix="picker"):
    def picker_ready(nodes):
        packages = node_packages(nodes)
        if not packages or packages == {PACKAGE}:
            return None
        if (find_node(nodes, "Show roots", exact=False)
                or find_node(nodes, "Downloads", exact=False)
                or find_node(nodes, "Recent", exact=False)
                or find_node(nodes, "Files", exact=False)):
            return sorted(packages)
        return None

    screen, picker_packages = wait_ui(adb, "system file picker", picker_ready, timeout)
    saved = [save(out, f"{prefix}-initial.xml", screen.xml)]
    file_node = find_epub_node(screen.nodes, filename)
    if file_node is None:
        roots = find_node(screen.nodes, "Show roots", exact=False, clickable_first=True) \
            or find_node(screen.nodes, "Open navigation drawer", exact=False, clickable_first=True)
        if roots is not None:
            tap_node(adb, roots)
            time.sleep(0.8)
            try:
                screen = dump_ui(adb)
                saved.append(save(out, f"{prefix}-roots.xml", screen.xml))
            except SmokeFailure:
                pass
        downloads = None
        try:
            download_screen, downloads = wait_ui(
                adb, "Downloads root in file picker",
                lambda nodes: find_node(nodes, "Downloads", exact=True, clickable_first=True)
                or find_node(nodes, "Downloads", exact=False, clickable_first=True),
                min(timeout, 15),
            )
            saved.append(save(out, f"{prefix}-downloads.xml", download_screen.xml))
        except SmokeFailure:
            downloads = find_node(screen.nodes, "Downloads", exact=False, clickable_first=True)
        if downloads is not None:
            tap_node(adb, downloads)
            time.sleep(0.8)
        screen, file_node = wait_ui(adb, f"{filename} in file picker",
                                    lambda nodes: find_epub_node(nodes, filename), timeout)
        saved.append(save(out, f"{prefix}-file.xml", screen.xml))
    tap_node(adb, file_node)
    return {"picker_packages": picker_packages, "file": filename,
            "ui_dumps": [name for name in saved if name]}


def immersive_button(nodes):
    package = "com.android.systemui"
    if (find_node(nodes, "Viewing full screen", package)
            and find_node(nodes, "To exit, swipe down from the top of your screen", package)):
        return find_node(nodes, "Got it", package)
    return None


def wait_reader(adb, timeout):
    def predicate(nodes):
        button = immersive_button(nodes)
        if button:
            tap_node(adb, button)
            return None
        error = first_error(nodes)
        if error:
            raise SmokeFailure(f"import/open failed: {error}")
        if PACKAGE not in node_packages(nodes):
            return None
        return find_webview(nodes)
    return wait_ui(adb, "trial reader WebView after import", predicate, timeout)


def wait_reader_menu(adb, expected_title, timeout, out=None, name="reader-menu.xml"):
    deadline = time.monotonic() + timeout
    last = "nothing seen"
    screen = None
    while time.monotonic() < deadline:
        try:
            screen = dump_ui(adb)
        except SmokeFailure as error:
            last = str(error)
            time.sleep(0.5)
            continue
        evidence = menu_evidence(screen.nodes, expected_title)
        if evidence:
            dump_name = save(out, name, screen.xml)
            if dump_name:
                evidence["ui_dump"] = dump_name
            return screen, evidence
        # The first-use notice can appear just after the WebView becomes visible.
        node = immersive_button(screen.nodes) or find_webview(screen.nodes)
        if not node:
            last = summarize(screen.nodes)
            time.sleep(0.5)
            continue
        try:
            tap_node(adb, node)
        except SmokeFailure as error:
            last = str(error)
        last = summarize(screen.nodes)
        time.sleep(0.9)
    raise SmokeFailure(f"timed out after {timeout:g}s opening the trial reader menu; last UI: {last}")


def ui_rotation(xml_text):
    try:
        return ET.fromstring(xml_text).get("rotation")
    except ET.ParseError:
        return None


def wait_text(adb, label, timeout, out=None, name=None, rotations=None):
    deadline = time.monotonic() + timeout
    last = "nothing seen"
    while time.monotonic() < deadline:
        try:
            screen = dump_ui(adb)
        except SmokeFailure as error:
            last = str(error)
            time.sleep(0.5)
            continue
        error = first_error(screen.nodes)
        if error:
            raise SmokeFailure(f"reader error while waiting for {label!r}: {error}")
        rotation = ui_rotation(screen.xml)
        node = find_node(screen.nodes, label, PACKAGE, exact=False) if PACKAGE in node_packages(screen.nodes) else None
        if node and (rotations is None or rotation in rotations):
            dump_name = save(out, name, screen.xml) if name else None
            return {
                "text": node.get("text") or node.get("content-desc") or label,
                "expected": label,
                "rotation": rotation,
                "ui_dump": dump_name,
            }
        last = summarize(screen.nodes)
        time.sleep(0.5)
    raise SmokeFailure(f"timed out after {timeout:g}s waiting for text {label!r}; last UI: {last}")


def is_library_screen(nodes):
    if PACKAGE not in node_packages(nodes) or find_webview(nodes):
        return False
    return bool(
        find_node(nodes, "Library", PACKAGE, exact=False)
        or find_node(nodes, "Open a book", PACKAGE, exact=False)
        or find_node(nodes, "More", PACKAGE, exact=False)
    )


def wait_library_screen(adb, timeout, out=None, name=None):
    def predicate(nodes):
        error = first_error(nodes)
        if error:
            raise SmokeFailure(f"error on library screen: {error}")
        return "library" if is_library_screen(nodes) else None

    screen, _ = wait_ui(adb, "library screen", predicate, timeout)
    dump_name = save(out, name, screen.xml) if name else None
    return screen, dump_name


def leave_reader_to_library(adb, timeout, out=None, name=None):
    deadline = time.monotonic() + timeout
    last = "nothing seen"
    while time.monotonic() < deadline:
        try:
            screen = dump_ui(adb)
        except SmokeFailure as error:
            last = str(error)
            time.sleep(0.5)
            continue
        error = first_error(screen.nodes)
        if error:
            raise SmokeFailure(f"error while leaving reader: {error}")
        if is_library_screen(screen.nodes):
            dump_name = save(out, name, screen.xml) if name else None
            return {"ui_dump": dump_name, "screen": screen}
        button = immersive_button(screen.nodes)
        if button:
            tap_node(adb, button)
            time.sleep(0.5)
            continue
        last = summarize(screen.nodes)
        adb.shell("input", "keyevent", "4", check=False)
        time.sleep(0.8)
    raise SmokeFailure(f"timed out after {timeout:g}s returning to the library; last UI: {last}")


def open_picker_from_library(adb, timeout):
    screen = dump_ui(adb)
    button = find_node(screen.nodes, "Open a book", PACKAGE, exact=True, clickable_first=True)
    if button is not None:
        tap_node(adb, button)
        return "Open a book button"
    more = (find_node(screen.nodes, "More", PACKAGE, exact=True, clickable_first=True)
            or find_node(screen.nodes, "More", PACKAGE, exact=False, clickable_first=True))
    if more is None:
        raise SmokeFailure(f"library screen has no Open a book button or More menu: {summarize(screen.nodes)}")
    tap_node(adb, more)
    time.sleep(0.7)
    _, item = wait_ui(
        adb, "Open a book menu item",
        lambda nodes: find_node(nodes, "Open a book", PACKAGE, exact=True, clickable_first=True)
        or find_node(nodes, "Open a book", PACKAGE, exact=False, clickable_first=True),
        timeout,
    )
    tap_node(adb, item)
    return "More -> Open a book"


def verify_fidelity_book(adb, epub, out_dir, timeout, prefix, component):
    fixture = inspect_epub(epub)
    title = fixture["title"]
    pushed = push_epub(adb, epub)
    _, library_dump = wait_library_screen(adb, timeout, out_dir, f"{prefix}-library.xml")
    picker_control = open_picker_from_library(adb, timeout)
    picker = pick_epub(adb, epub.name, timeout, out_dir, prefix=f"{prefix}-picker")
    reader_screen, _ = wait_reader(adb, timeout)
    reader_dump = save(out_dir, f"{prefix}-reader.xml", reader_screen.xml)
    _, menu = wait_reader_menu(adb, title, timeout, out_dir, name=f"{prefix}-reader-menu.xml")
    # Close the reader menu so the page and its internal link are tappable.
    adb.shell("input", "keyevent", "4", check=False)
    time.sleep(0.8)
    initial = wait_text(adb, FIDELITY_TEXT[0], timeout, out_dir, f"{prefix}-initial.xml")
    before_link = wait_text(adb, FIDELITY_TEXT[1], timeout, out_dir, f"{prefix}-before-link.xml")
    screen = dump_ui(adb)
    link = find_node(screen.nodes, FIDELITY_TEXT[1], PACKAGE, exact=False)
    if link is None:
        raise SmokeFailure(f"{prefix}: internal link {FIDELITY_TEXT[1]!r} is not in the accessibility tree")
    tap_node(adb, link)
    hill = wait_text(adb, FIDELITY_TEXT[2], timeout, out_dir, f"{prefix}-hill.xml")
    set_rotation(adb, 1)
    landscape = wait_text(adb, FIDELITY_TEXT[2], timeout, out_dir, f"{prefix}-landscape.xml",
                          rotations=("1", "3"))
    set_rotation(adb, 0)
    portrait = wait_text(adb, FIDELITY_TEXT[2], timeout, out_dir, f"{prefix}-portrait.xml",
                         rotations=("0",))
    adb.shell("am", "force-stop", PACKAGE, check=False)
    time.sleep(1.0)
    start_launcher(adb, component)
    restarted_reader, _ = wait_reader(adb, timeout)
    restarted_dump = save(out_dir, f"{prefix}-restart-reader.xml", restarted_reader.xml)
    restarted = wait_text(adb, FIDELITY_TEXT[2], timeout, out_dir, f"{prefix}-restart.xml")
    after = leave_reader_to_library(adb, timeout, out_dir, f"{prefix}-library-after.xml")
    return {
        "epub": {**fixture, "path": str(epub), "expected_title": title, "pushed_to": pushed},
        "library_ui_dump": library_dump,
        "picker_control": picker_control,
        "picker": picker,
        "reader": {**menu, "webview": "seen", "ui_dump": reader_dump},
        "initial": initial,
        "link": {"before": before_link, "result": hill},
        "rotation": {"landscape": landscape, "portrait": portrait},
        "restart": {"reader": "seen", "ui_dump": restarted_dump, "visible": restarted},
        "library_after": {"ui_dump": after["ui_dump"]},
    }


# --------------------------------------------------------------------------- orchestration


def preflight_apk(apk, tools, run=subprocess.run, device_abi="x86_64"):
    if not apk.is_file():
        raise ToolError(f"no APK at {apk}")
    info = inspect_apk_zip(apk, device_abi=device_abi)
    badging = parse_badging(_run_tool([tools.aapt2, "dump", "badging", str(apk)], run).stdout)
    check_badging(badging)
    manifest = check_manifest(_run_tool([tools.analyzer, "manifest", "print", str(apk)], run).stdout)
    classes = check_minified(_run_tool([tools.analyzer, "dex", "packages", "--defined-only", str(apk)], run).stdout)
    verify = _run_tool([tools.apksigner, "verify", "--print-certs", str(apk)], run, fail_on_exit=False)
    if verify.returncode != 0:
        raise SmokeFailure(f"APK signature did not verify: {((verify.stderr or verify.stdout or '').strip())}")
    return {**info, "package": badging["package"], "versionName": badging["versionName"],
            "versionCode": badging["versionCode"], "label": badging["label"],
            "launcher": badging["launcher"], "debuggable": False,
            "defined_app_classes": len(classes), "manifest": manifest}


def run_smoke(args, adb, tools, out_dir, run=subprocess.run):
    fixture = inspect_epub(args.epub)
    expected_title = args.expect_title or fixture["title"]
    fixed_epub = getattr(args, "fixed_epub", None)
    reflowable_epub = getattr(args, "reflowable_epub", None)
    if bool(fixed_epub) != bool(reflowable_epub):
        raise SmokeFailure("--fixed-epub and --reflowable-epub must be given together")
    props = device_props(adb)
    device = check_device_props(props)
    apk_info = preflight_apk(args.apk, tools, run=run, device_abi=device["abi"])
    if package_installed(adb):
        raise SmokeFailure(
            f"{PACKAGE} is already installed; this smoke test needs a fresh emulator and never uninstalls or clears the trial"
        )
    offline = go_offline(adb) if getattr(args, "offline", False) else None
    wake(adb)
    install_apk(adb, args.apk)
    installed = verify_installed(adb)
    pushed = push_epub(adb, args.epub)
    component = resolve_launcher(adb)
    start_launcher(adb, component)
    library, _ = wait_library(adb, args.timeout)
    library_dump = save(out_dir, "library.xml", library.xml)
    button = find_node(library.nodes, "Open a book", PACKAGE, clickable_first=True)
    if button is None:
        raise SmokeFailure("library screen has no 'Open a book' button")
    tap_node(adb, button)
    picker = pick_epub(adb, args.epub.name, args.timeout, out_dir)
    reader, _ = wait_reader(adb, args.timeout)
    reader_dump = save(out_dir, "reader.xml", reader.xml)
    _, menu = wait_reader_menu(adb, expected_title, args.timeout, out_dir)
    evidence = {
        "package": PACKAGE,
        "apk": {**apk_info, "path": str(args.apk)},
        "epub": {**fixture, "path": str(args.epub), "expected_title": expected_title, "pushed_to": pushed},
        "device": device,
        "offline": offline,
        "installed": installed,
        "launcher": component,
        "library": {"button": "Open a book", "ui_dump": library_dump},
        "picker": picker,
        "reader": {**menu, "webview": "seen", "ui_dump": reader_dump},
        "ui_dumps": [name for name in (library_dump, *picker["ui_dumps"], reader_dump, menu.get("ui_dump")) if name],
    }
    if fixed_epub or reflowable_epub:
        leave_reader_to_library(adb, args.timeout, out_dir, "library-before-fidelity.xml")
        fixed = verify_fidelity_book(adb, fixed_epub, out_dir, args.timeout, "fixed", component)
        reflowable = verify_fidelity_book(adb, reflowable_epub, out_dir, args.timeout, "reflowable", component)
        evidence["fidelity"] = {"fixed": fixed, "reflowable": reflowable}
        added = ["library-before-fidelity.xml"]
        for mode in (fixed, reflowable):
            added.extend([
                mode["library_ui_dump"], mode["reader"]["ui_dump"], mode["initial"]["ui_dump"],
                mode["link"]["before"]["ui_dump"], mode["link"]["result"]["ui_dump"],
                mode["rotation"]["landscape"]["ui_dump"], mode["rotation"]["portrait"]["ui_dump"],
                mode["restart"]["ui_dump"], mode["restart"]["visible"]["ui_dump"],
                mode["library_after"]["ui_dump"],
            ])
            added.extend(mode["picker"]["ui_dumps"])
        evidence["ui_dumps"].extend(name for name in added if name)
    evidence_path = out_dir / "evidence.json" if out_dir is not None else None
    if evidence_path is not None:
        evidence_path.write_text(json.dumps(evidence, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    return evidence, evidence_path


def main(argv=None, run=subprocess.run, adb=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--apk", type=Path, required=True, help="signed non-debuggable minified trial release APK")
    parser.add_argument("--epub", type=Path, required=True, help="public trial.epub (tools/foliate/make_fixtures.py)")
    parser.add_argument("--out", type=Path, help="evidence directory (written UI XML and evidence.json, no screenshots)")
    parser.add_argument("--timeout", type=float, default=120, help="seconds to wait for each UI step (default 120)")
    parser.add_argument("--expect-title", help="title the reader menu must show (default: dc:title of --epub)")
    parser.add_argument("--fixed-epub", type=Path, help="public fidelity fixed.epub")
    parser.add_argument("--reflowable-epub", type=Path, help="public fidelity reflowable.epub")
    parser.add_argument("--offline", action="store_true",
                        help="enable airplane mode and disable Wi-Fi/data on the disposable emulator")
    parser.add_argument("--adb", default="adb", help="adb executable (default adb)")
    parser.add_argument("--serial", help="adb serial of the disposable emulator")
    args = parser.parse_args(argv)
    if bool(args.fixed_epub) != bool(args.reflowable_epub):
        parser.error("--fixed-epub and --reflowable-epub must be given together")
    out_dir = args.out
    if out_dir is not None:
        out_dir.mkdir(parents=True, exist_ok=True)
    try:
        if adb is None:
            adb = Adb(args.adb, args.serial)
        tools = sdk_tools()
        evidence, evidence_path = run_smoke(args, adb, tools, out_dir, run=run)
    except ToolError as error:
        print(f"::error::{error}", file=sys.stderr)
        if out_dir is not None:
            save(out_dir, "failure.txt", f"{error}\n")
        return 2
    except SmokeFailure as error:
        print(f"::error::{error}", file=sys.stderr)
        if out_dir is not None:
            save(out_dir, "failure.txt", f"{error}\n")
        return 1
    apk = evidence["apk"]
    print(f"APK OK: {apk['package']} {apk['versionName']} | label {apk['label']} | non-debuggable | minified "
          f"({apk['defined_app_classes']} kept app classes) | native {apk['native_libraries']}")
    print(f"Fixture OK: {evidence['epub']['path']} ({evidence['epub']['bytes']} bytes, title {evidence['epub']['expected_title']})")
    print(f"Device OK: API {evidence['device']['sdk']} {evidence['device']['abi']} emulator")
    print(f"Installed OK: launcher {evidence['launcher']}; picker via {', '.join(evidence['picker']['picker_packages'])}; "
          f"reader opened {evidence['reader']['title']} ({evidence['reader']['position']})")
    if evidence.get("offline"):
        print(f"Offline OK: airplane_mode_on={evidence['offline']['airplane_mode_on']}")
    for mode, data in (evidence.get("fidelity") or {}).items():
        print(f"Fidelity {mode} OK: {data['epub']['expected_title']}; link -> {data['link']['result']['expected']}; "
              f"rotation {data['rotation']['landscape']['rotation']}->{data['rotation']['portrait']['rotation']}; "
              f"restart -> {data['restart']['visible']['expected']}")
    print(f"Evidence: {evidence_path}")
    print("Release smoke passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())
