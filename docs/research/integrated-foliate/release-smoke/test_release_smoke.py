"""Self-checks of release_smoke.py: python3 -m unittest discover -s docs/research/integrated-foliate/release-smoke"""

import argparse
import hashlib
import json
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import release_smoke as smoke  # noqa: E402

PACKAGE = smoke.PACKAGE

LIBRARY_XML = """<?xml version="1.0" encoding="UTF-8"?>
<hierarchy rotation="0">
  <node text="Library" package="{p}" class="android.widget.TextView" content-desc="" clickable="false" bounds="[0,100][1080,200]" />
  <node text="No books yet" package="{p}" class="android.widget.TextView" content-desc="" clickable="false" bounds="[0,300][1080,400]" />
  <node text="Open a book" package="{p}" class="android.widget.Button" content-desc="" clickable="true" bounds="[100,800][900,900]" />
</hierarchy>""".format(p=PACKAGE)

PICKER_INITIAL_XML = """<?xml version="1.0" encoding="UTF-8"?>
<hierarchy rotation="0">
  <node text="Recent" package="com.google.android.documentsui" class="android.widget.TextView" content-desc="" clickable="false" bounds="[0,100][1080,200]" />
  <node text="" package="com.google.android.documentsui" class="android.widget.ImageButton" content-desc="Show roots" clickable="true" bounds="[0,0][120,120]" />
</hierarchy>"""

PICKER_ROOTS_XML = """<?xml version="1.0" encoding="UTF-8"?>
<hierarchy rotation="0">
  <node text="Show roots" package="com.google.android.documentsui" class="android.widget.ImageButton" content-desc="Show roots" clickable="true" bounds="[0,0][120,120]" />
  <node text="Downloads" package="com.google.android.documentsui" class="android.widget.TextView" content-desc="" clickable="true" bounds="[0,200][500,300]" />
</hierarchy>"""

PICKER_FILE_XML = """<?xml version="1.0" encoding="UTF-8"?>
<hierarchy rotation="0">
  <node text="Downloads" package="com.google.android.documentsui" class="android.widget.TextView" content-desc="" clickable="false" bounds="[0,100][1080,200]" />
  <node text="trial.epub" package="com.google.android.documentsui" class="android.widget.TextView" content-desc="" clickable="true" bounds="[0,400][700,500]" />
</hierarchy>"""

READER_XML = """<?xml version="1.0" encoding="UTF-8"?>
<hierarchy rotation="0">
  <node text="" package="{p}" class="android.webkit.WebView" content-desc="" clickable="true" bounds="[0,0][1080,2400]" />
</hierarchy>""".format(p=PACKAGE)

MENU_XML = """<?xml version="1.0" encoding="UTF-8"?>
<hierarchy rotation="0">
  <node text="" package="{p}" class="android.webkit.WebView" content-desc="" clickable="true" bounds="[0,0][1080,2400]" />
  <node text="Perigee Trial Fixture" package="{p}" class="android.widget.TextView" content-desc="" clickable="false" bounds="[100,80][900,160]" />
  <node text="1 of 1" package="{p}" class="android.widget.TextView" content-desc="" clickable="false" bounds="[100,2200][900,2300]" />
  <node text="" package="{p}" class="android.widget.Button" content-desc="Search" clickable="true" bounds="[800,80][900,160]" />
  <node text="" package="{p}" class="android.widget.Button" content-desc="Contents" clickable="true" bounds="[900,80][1000,160]" />
  <node text="" package="{p}" class="android.widget.Button" content-desc="Settings" clickable="true" bounds="[1000,80][1080,160]" />
  <node text="" package="{p}" class="android.widget.Button" content-desc="Back" clickable="true" bounds="[0,80][100,160]" />
</hierarchy>""".format(p=PACKAGE)

BADGING = """package: name='org.evsyukov.perigee.foliatetrial' versionCode='36' versionName='0.8.0-rc6-foliate-r8-abcdef1'
application-label:'Perigee Foliate Trial'
launchable-activity: name='org.evsyukov.perigee.MainActivity'  label='' icon=''
native-code: 'x86_64'
"""

MANIFEST = """<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="org.evsyukov.perigee.foliatetrial">
  <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
  <application android:label="Perigee Foliate Trial" android:usesCleartextTraffic="false">
    <provider android:name="androidx.core.content.FileProvider" android:authorities="org.evsyukov.perigee.foliatetrial.quote-files" android:exported="false" />
    <activity android:name="org.evsyukov.perigee.MainActivity" android:exported="true">
      <intent-filter>
        <action android:name="android.intent.action.MAIN" />
        <category android:name="android.intent.category.LAUNCHER" />
      </intent-filter>
    </activity>
    <activity android:name="org.evsyukov.perigee.library.ShareActivity" android:exported="true">
      <intent-filter>
        <action android:name="android.intent.action.VIEW" />
        <category android:name="android.intent.category.DEFAULT" />
        <data android:mimeType="application/epub+zip" />
      </intent-filter>
    </activity>
  </application>
</manifest>"""

DEX_SMALL = """C d 7\t7\t952\torg.evsyukov.perigee.MainActivity
C d 2\t2\t956\torg.evsyukov.perigee.library.ShareActivity
C d 18\t18\t3441\torg.evsyukov.perigee.reader.ReadAloudService
C d 2\t2\t204\torg.evsyukov.perigee.server.SignInRedirectActivity
C d 7\t7\t887\torg.evsyukov.perigee.data.ReadingDatabase_Impl
C d 3\t3\t167\torg.evsyukov.perigee.data.ReadingDatabase
C d 2\t2\t440\torg.evsyukov.perigee.library.ScanWorker
C d 2\t2\t326\torg.evsyukov.perigee.server.SyncWorker
C d 44\t44\t906\torg.evsyukov.perigee.engine.NativeEngine
C d 5\t5\t100\tandroidx.compose.ui.Something
"""

DEX_DEBUG = "".join(
    f"C d 5\t5\t100\torg.evsyukov.perigee.reader.Synthetic{i}\n" for i in range(101)
) + "C d 230\t230\t39246\torg.evsyukov.perigee.reader.TrialReaderKt\n"

INSTALLED_DUMP = """\
Packages:
  Package [org.evsyukov.perigee.foliatetrial] (a1b2c3):
    userId=10123
    pkg=Package{4d5e6f org.evsyukov.perigee.foliatetrial}
    codePath=/data/app/~~x/org.evsyukov.perigee.foliatetrial-y/base.apk
    versionCode=36 minSdk=30 targetSdk=36
    versionName=0.8.0-rc6-foliate-r8-abcdef1
    flags=[ HAS_CODE ALLOW_CLEAR_USER_DATA ALLOW_BACKUP ]
    requested permissions:
      android.permission.ACCESS_NETWORK_STATE
      android.permission.FOREGROUND_SERVICE
"""

PROPS = {
    "ro.build.version.sdk": "36",
    "ro.build.version.release": "16",
    "ro.product.cpu.abi": "x86_64",
    "ro.product.cpu.abilist": "x86_64",
    "ro.kernel.qemu": "1",
    "ro.boot.qemu": "1",
    "ro.hardware": "ranchu",
}


def make_epub(path, title="Perigee Trial Fixture"):
    files = {
        "META-INF/container.xml": (
            '<?xml version="1.0"?><container xmlns="urn:oasis:names:tc:opendocument:xmlns:container">'
            '<rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>'
            "</rootfiles></container>"
        ).encode(),
        "OEBPS/content.opf": (
            '<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf">'
            '<metadata xmlns:dc="http://purl.org/dc/elements/1.1/">'
            f'<dc:title>{title}</dc:title>'
            "</metadata></package>"
        ).encode(),
    }
    with zipfile.ZipFile(path, "w") as archive:
        info = zipfile.ZipInfo("mimetype", (2020, 1, 1, 0, 0, 0))
        info.compress_type = zipfile.ZIP_STORED
        archive.writestr(info, b"application/epub+zip")
        for name, data in files.items():
            archive.writestr(name, data)
    return path


def default_assets():
    data = {entry: f"content {entry}".encode() for entry in smoke.REQUIRED_APK_ASSETS}
    manifest = {"revision": "78914aef4466eb960965702401634c2cb348e9b1", "files": {}}
    for entry in smoke.REQUIRED_APK_ASSETS:
        if entry == "assets/UPSTREAM.json":
            continue
        relative = entry[len("assets/"):]
        if relative in smoke.REQUIRED_MANIFEST_FILES:
            manifest["files"][relative] = {"sha256": hashlib.sha256(data[entry]).hexdigest()}
    data["assets/UPSTREAM.json"] = json.dumps(manifest).encode()
    return data


def write_apk(path, data, extra_entries=("AndroidManifest.xml", "classes.dex")):
    with zipfile.ZipFile(path, "w") as archive:
        for entry in extra_entries:
            archive.writestr(entry, b"binary" if entry == "AndroidManifest.xml" else b"dex")
        for entry, content in sorted(data.items()):
            archive.writestr(entry, content)
    return path


def make_apk(path, entries=None, extra_entries=()):
    if entries is None:
        names = set(default_assets()) | {"AndroidManifest.xml", "classes.dex", *extra_entries}
        data = default_assets()
        for entry in extra_entries:
            data[entry] = b"x"
        return write_apk(path, data, tuple(name for name in ("AndroidManifest.xml", "classes.dex") if name in names))
    with zipfile.ZipFile(path, "w") as archive:
        archive.writestr("AndroidManifest.xml", b"binary")
        for entry in entries:
            archive.writestr(entry, b"x")
    return path


class FakeToolRun:
    def __init__(self, badging=BADGING, manifest=MANIFEST, dex=DEX_SMALL, sign_code=0):
        self.badging, self.manifest, self.dex, self.sign_code = badging, manifest, dex, sign_code
        self.commands = []

    def __call__(self, command, **kwargs):
        self.commands.append(command)
        name = Path(command[0]).name
        if name == "aapt2":
            return subprocess.CompletedProcess(command, 0, self.badging, "")
        if name == "apkanalyzer" and "manifest" in command:
            return subprocess.CompletedProcess(command, 0, self.manifest, "")
        if name == "apkanalyzer" and "dex" in command:
            return subprocess.CompletedProcess(command, 0, self.dex, "")
        if name == "apksigner":
            return subprocess.CompletedProcess(command, self.sign_code, "certs" if self.sign_code == 0 else "", "bad signature")
        raise AssertionError(command)


class FakeAdb:
    """A disposable emulator: UIAutomator screens advance as the script taps their nodes."""

    def __init__(self, installed=False):
        self.installed = installed
        self.state = "none"
        self.commands = []

    def run(self, *args, check=True, timeout=90):
        command = [str(a) for a in args]
        self.commands.append(command)
        if command[0] == "install":
            self.installed = True
            return subprocess.CompletedProcess(command, 0, "Performing Streamed Install\nSuccess\n", "")
        if command[0] == "push":
            return subprocess.CompletedProcess(command, 0, "1 file pushed\n", "")
        if command[0] == "exec-out":
            return subprocess.CompletedProcess(command, 0, self.screen_xml(), "")
        if command[:3] == ["shell", "uiautomator", "dump"]:
            return subprocess.CompletedProcess(command, 0, f"UI hierchary dumped to: {command[3]}\n", "")
        if command[:2] == ["shell", "getprop"]:
            return subprocess.CompletedProcess(command, 0, PROPS.get(command[2], "") + "\n", "")
        if command[:4] == ["shell", "settings", "get", "global"] and command[4:5] == ["airplane_mode_on"]:
            return subprocess.CompletedProcess(command, 0, "1\n", "")
        if command[:3] == ["shell", "pm", "path"]:
            if self.installed:
                return subprocess.CompletedProcess(command, 0, "package:/data/app/base.apk\n", "")
            return subprocess.CompletedProcess(command, 0, "", "")
        if command[:3] == ["shell", "dumpsys", "package"]:
            return subprocess.CompletedProcess(command, 0, INSTALLED_DUMP, "")
        if command[:3] == ["shell", "cmd", "package"]:
            return subprocess.CompletedProcess(command, 0, f"priority=0\n{PACKAGE}/org.evsyukov.perigee.MainActivity\n", "")
        if command[:3] == ["shell", "am", "start"]:
            self.state = "library"
            return subprocess.CompletedProcess(command, 0, "Status: ok\nActivity: org.evsyukov.perigee/.MainActivity\n", "")
        if command[:2] == ["shell", "input"] and command[2:4] == ["tap", str(540)] and command[4:5] == ["1200"]:
            if self.state == "reader":
                self.state = "reader_menu"
            return subprocess.CompletedProcess(command, 0, "", "")
        if command[:3] == ["shell", "input", "tap"]:
            x, y = command[3], command[4]
            if (x, y) == ("500", "850"):
                self.state = "picker_initial"
            elif (x, y) == ("60", "60"):
                self.state = "picker_roots"
            elif (x, y) == ("250", "250"):
                self.state = "picker_file"
            elif (x, y) == ("350", "450"):
                self.state = "immersive"
            elif self.state == "immersive" and (x, y) == ("420", "340"):
                self.state = "reader"
            return subprocess.CompletedProcess(command, 0, "", "")
        return subprocess.CompletedProcess(command, 0, "", "")

    def shell(self, *args, check=True, timeout=90):
        return self.run("shell", *args, check=check, timeout=timeout)

    def screen_xml(self):
        return {
            "library": LIBRARY_XML,
            "picker_initial": PICKER_INITIAL_XML,
            "picker_roots": PICKER_ROOTS_XML,
            "picker_file": PICKER_FILE_XML,
            "immersive": """<?xml version="1.0" encoding="UTF-8"?><hierarchy>
              <node package="com.android.systemui" text="Viewing full screen" />
              <node package="com.android.systemui" text="To exit, swipe down from the top of your screen" />
              <node package="com.android.systemui" text="Got it" bounds="[400,320][440,360]" />
            </hierarchy>""",
            "reader": READER_XML,
            "reader_menu": MENU_XML,
        }[self.state]


class FakeFidelityAdb:
    """Disposable emulator for the trial smoke and fidelity pair flows."""

    def __init__(self):
        self.installed = False
        self.state = "none"
        self.pushed = []
        self.library = []
        self.current = None
        self.last_book = None
        self.rotation = "0"
        self.commands = []
        self.picked_for = []

    def run(self, *args, check=True, timeout=90):
        command = [str(a) for a in args]
        self.commands.append(command)
        if command[0] == "install":
            self.installed = True
            return subprocess.CompletedProcess(command, 0, "Performing Streamed Install\nSuccess\n", "")
        if command[0] == "push":
            name = Path(command[2]).name
            if name not in self.pushed:
                self.pushed.append(name)
            return subprocess.CompletedProcess(command, 0, "1 file pushed\n", "")
        if command[0] == "exec-out":
            return subprocess.CompletedProcess(command, 0, self.screen_xml(), "")
        if command[:3] == ["shell", "uiautomator", "dump"]:
            return subprocess.CompletedProcess(command, 0, f"UI hierchary dumped to: {command[3]}\n", "")
        if command[:2] == ["shell", "getprop"]:
            return subprocess.CompletedProcess(command, 0, PROPS.get(command[2], "") + "\n", "")
        if command[:4] == ["shell", "settings", "get", "global"] and command[4:5] == ["airplane_mode_on"]:
            return subprocess.CompletedProcess(command, 0, "1\n", "")
        if command[:4] == ["shell", "wm", "user-rotation", "lock"]:
            self.rotation = command[4]
            return subprocess.CompletedProcess(command, 0, "", "")
        if command[:3] == ["shell", "pm", "path"]:
            if self.installed:
                return subprocess.CompletedProcess(command, 0, "package:/data/app/base.apk\n", "")
            return subprocess.CompletedProcess(command, 0, "", "")
        if command[:3] == ["shell", "dumpsys", "package"]:
            return subprocess.CompletedProcess(command, 0, INSTALLED_DUMP, "")
        if command[:3] == ["shell", "cmd", "package"]:
            return subprocess.CompletedProcess(command, 0, f"priority=0\n{PACKAGE}/org.evsyukov.perigee.MainActivity\n", "")
        if command[:3] == ["shell", "am", "force-stop"]:
            self.state = "none"
            return subprocess.CompletedProcess(command, 0, "", "")
        if command[:3] == ["shell", "am", "start"]:
            if self.state == "none" and self.last_book:
                self.current = self.last_book
                self.state = "reader_restart"
            else:
                self.state = "library"
            return subprocess.CompletedProcess(command, 0, "Status: ok\nActivity: org.evsyukov.perigee/.MainActivity\n", "")
        if command[:2] == ["shell", "input"] and command[2:3] == ["keyevent"] and command[3:4] in (["4"], ["KEYCODE_BACK"]):
            if self.state in ("reader_menu", "library_more"):
                self.state = "reader" if self.state == "reader_menu" else "library"
            elif self.state in ("reader", "reader_restart", "reader_hill", "immersive"):
                self.state = "library"
            return subprocess.CompletedProcess(command, 0, "", "")
        if command[:3] == ["shell", "input", "tap"]:
            self.tap(int(command[3]), int(command[4]))
            return subprocess.CompletedProcess(command, 0, "", "")
        return subprocess.CompletedProcess(command, 0, "", "")

    def shell(self, *args, check=True, timeout=90):
        return self.run("shell", *args, check=check, timeout=timeout)

    def tap(self, x, y):
        if self.state == "picker_initial":
            self.state = "picker_roots"
        elif self.state == "picker_roots":
            self.state = "picker_file"
        elif self.state == "picker_file":
            for book in self.pushed:
                if book not in self.picked_for and self.find_bounds(book, x, y):
                    self.current = book
                    self.last_book = book
                    self.picked_for.append(book)
                    if book not in self.library:
                        self.library.append(book)
                    self.state = "immersive"
                    return
        elif self.state == "immersive":
            self.state = "reader"
        elif self.state == "library_more":
            if self.find_bounds("Open a book", x, y):
                self.state = "picker_initial"
        elif self.state == "library":
            if self.library and self.find_bounds("More", x, y):
                self.state = "library_more"
            elif self.find_bounds("Open a book", x, y):
                self.state = "picker_initial"
        elif self.state in ("reader",):
            if self.current and self.find_bounds("Visit the hill", x, y):
                self.state = "reader_hill"
            elif 500 <= x <= 700 and 800 <= y <= 1500:
                self.state = "reader_menu"
        elif self.state == "reader_menu":
            if 500 <= x <= 700 and 800 <= y <= 1500:
                self.state = "reader"
        elif self.state in ("reader_hill", "reader_restart"):
            if self.current and self.find_bounds("Visit the hill", x, y):
                self.state = "reader_hill"

    def find_bounds(self, label, x, y):
        text = self.screen_xml()
        import xml.etree.ElementTree as ET
        root = ET.fromstring(text)
        needle = label.casefold()
        for node in root.iter("node"):
            values = [(node.get("text") or "").casefold(), (node.get("content-desc") or "").casefold()]
            if not any(needle in value for value in values):
                continue
            bounds = smoke.parse_bounds(node.get("bounds"))
            if bounds and bounds[0] <= x <= bounds[2] and bounds[1] <= y <= bounds[3]:
                return True
        return False

    def screen_xml(self):
        if self.state == "none":
            return '<?xml version="1.0"?><hierarchy rotation="0"></hierarchy>'
        if self.state == "picker_initial":
            return PICKER_INITIAL_XML
        if self.state == "picker_roots":
            return PICKER_ROOTS_XML
        if self.state == "picker_file":
            nodes = []
            for index, book in enumerate(self.pushed):
                if book in self.picked_for:
                    continue
                y = 400 + index * 120
                nodes.append(
                    f'<node text="{book}" package="com.google.android.documentsui" class="android.widget.TextView" '
                    f'content-desc="" clickable="true" bounds="[0,{y}][700,{y + 100}]" />'
                )
            return (
                '<?xml version="1.0"?><hierarchy rotation="0">'
                '<node text="Downloads" package="com.google.android.documentsui" class="android.widget.TextView" '
                'content-desc="" clickable="false" bounds="[0,100][1080,200]" />'
                + "".join(nodes) + "</hierarchy>"
            )
        if self.state == "immersive":
            return """<?xml version="1.0" encoding="UTF-8"?><hierarchy rotation="0">
              <node package="com.android.systemui" text="Viewing full screen" />
              <node package="com.android.systemui" text="To exit, swipe down from the top of your screen" />
              <node package="com.android.systemui" text="Got it" bounds="[400,320][440,360]" />
            </hierarchy>"""
        if self.state == "library":
            more = (
                f'<node text="" package="{PACKAGE}" class="android.widget.ImageButton" content-desc="More" '
                'clickable="true" bounds="[900,80][1000,160]" />' if self.library else ""
            )
            button = (
                f'<node text="Open a book" package="{PACKAGE}" class="android.widget.Button" content-desc="" '
                'clickable="true" bounds="[100,800][900,900]" />' if not self.library else ""
            )
            rows = "".join(
                f'<node text="{book}" package="{PACKAGE}" class="android.widget.TextView" content-desc="" '
                f'clickable="true" bounds="[0,{300 + i * 130}][1080,{420 + i * 130}]" />'
                for i, book in enumerate(self.library)
            )
            return (
                '<?xml version="1.0"?><hierarchy rotation="0">'
                f'<node text="Library" package="{PACKAGE}" class="android.widget.TextView" content-desc="" '
                'clickable="false" bounds="[0,80][400,160]" />'
                + more + button + rows + "</hierarchy>"
            )
        if self.state == "library_more":
            return (
                '<?xml version="1.0"?><hierarchy rotation="0">'
                f'<node text="Library" package="{PACKAGE}" class="android.widget.TextView" content-desc="" '
                'clickable="false" bounds="[0,80][400,160]" />'
                f'<node text="Open a book" package="{PACKAGE}" class="android.widget.TextView" content-desc="" '
                'clickable="true" bounds="[600,200][1000,280]" />'
                "</hierarchy>"
            )
        title = {
            "trial.epub": "Perigee Trial Fixture",
            "fixed.epub": "The Paper Atlas (fixed)",
            "reflowable.epub": "The Paper Atlas (reflowable)",
        }.get(self.current, "Perigee Trial Fixture")
        webview = (
            f'<node text="" package="{PACKAGE}" class="android.webkit.WebView" content-desc="" '
            'clickable="true" bounds="[0,0][1080,2400]" />'
        )
        if self.state == "reader_menu":
            return (
                f'<?xml version="1.0"?><hierarchy rotation="{self.rotation}">' + webview +
                f'<node text="{title}" package="{PACKAGE}" class="android.widget.TextView" content-desc="" '
                'clickable="false" bounds="[100,80][900,160]" />'
                f'<node text="1 of 1" package="{PACKAGE}" class="android.widget.TextView" content-desc="" '
                'clickable="false" bounds="[100,2200][900,2300]" />'
                f'<node text="" package="{PACKAGE}" class="android.widget.Button" content-desc="Search" '
                'clickable="true" bounds="[800,80][900,160]" />'
                f'<node text="" package="{PACKAGE}" class="android.widget.Button" content-desc="Contents" '
                'clickable="true" bounds="[900,80][1000,160]" />'
                f'<node text="" package="{PACKAGE}" class="android.widget.Button" content-desc="Settings" '
                'clickable="true" bounds="[1000,80][1080,160]" />'
                f'<node text="" package="{PACKAGE}" class="android.widget.Button" content-desc="Back" '
                'clickable="true" bounds="[0,80][100,160]" />'
                "</hierarchy>"
            )
        if self.current == "trial.epub":
            return f'<?xml version="1.0"?><hierarchy rotation="{self.rotation}">{webview}</hierarchy>'
        if self.state in ("reader_hill", "reader_restart"):
            content = (
                f'<node text="Permanent hill marker." package="{PACKAGE}" class="android.view.View" '
                'content-desc="" clickable="false" bounds="[100,1000][900,1100]" />'
            )
        else:
            content = (
                f'<node text="Harbour chapter" package="{PACKAGE}" class="android.view.View" '
                'content-desc="" clickable="false" bounds="[100,300][900,380]" />'
                f'<node text="Visit the hill" package="{PACKAGE}" class="android.view.View" '
                'content-desc="" clickable="true" bounds="[100,500][700,580]" />'
            )
        return f'<?xml version="1.0"?><hierarchy rotation="{self.rotation}">{webview}{content}</hierarchy>'


class ParsingTest(unittest.TestCase):
    def test_bounds_and_center(self):
        self.assertEqual((0, 0, 1080, 2400), smoke.parse_bounds("[0,0][1080,2400]"))
        self.assertIsNone(smoke.parse_bounds("bad"))
        self.assertEqual((540, 1200), smoke.node_center({"bounds": "[0,0][1080,2400]"}))
        with self.assertRaises(smoke.SmokeFailure):
            smoke.node_center({"bounds": "[10,10][10,20]"})

    def test_finds_clickable_text_and_content_description(self):
        nodes = smoke.parse_ui(LIBRARY_XML)
        self.assertIn(PACKAGE, smoke.node_packages(nodes))
        self.assertEqual("Open a book", smoke.find_node(nodes, "Open a book", PACKAGE)["text"])
        nodes = [
            {"text": "Downloads", "content-desc": "", "clickable": "false", "bounds": "[0,100][300,200]", "package": "x"},
            {"text": "Downloads", "content-desc": "", "clickable": "true", "bounds": "[0,300][300,400]", "package": "x"},
        ]
        self.assertEqual("[0,300][300,400]", smoke.find_node(nodes, "Downloads", clickable_first=True)["bounds"])

    def test_epub_file_matches_name_or_stem(self):
        nodes = smoke.parse_ui(PICKER_FILE_XML)
        self.assertIsNotNone(smoke.find_epub_node(nodes, "trial.epub"))
        nodes = [{"text": "trial", "content-desc": "EPUB document", "clickable": "true"}]
        self.assertIsNotNone(smoke.find_epub_node(nodes, "trial.epub"))

    def test_documentsui_selects_the_filename_not_the_preview_action(self):
        preview = {"content-desc": "Preview the file trial.epub", "clickable": "true"}
        title = {"text": "trial.epub", "clickable": "false"}
        self.assertIs(smoke.find_epub_node([preview, title], "trial.epub"), title)
        self.assertIsNone(smoke.find_epub_node([preview], "trial.epub"))

    def test_never_acknowledge_unrelated_prompts(self):
        nodes = [{"package": "com.android.systemui", "text": "Got it"}]
        self.assertIsNone(smoke.immersive_button(nodes))
        nodes.append({"package": "com.android.systemui", "text": "Viewing full screen"})
        self.assertIsNone(smoke.immersive_button(nodes))
        nodes.append({"package": "com.android.systemui", "text": "To exit, swipe down from the top of your screen"})
        self.assertIs(smoke.immersive_button(nodes), nodes[0])
        nodes[0]["package"] = "other"
        self.assertIsNone(smoke.immersive_button(nodes))

    def test_webview_must_belong_to_trial_package(self):
        nodes = smoke.parse_ui(READER_XML)
        self.assertIsNotNone(smoke.find_webview(nodes))
        nodes[0]["package"] = "org.evsyukov.perigee"
        self.assertIsNone(smoke.find_webview(nodes))


class MenuTest(unittest.TestCase):
    def test_menu_proves_title_ready_controls_and_position(self):
        evidence = smoke.menu_evidence(smoke.parse_ui(MENU_XML), "Perigee Trial Fixture")
        self.assertEqual("Perigee Trial Fixture", evidence["title"])
        self.assertEqual("1 of 1", evidence["position"])
        self.assertEqual(["Search", "Contents", "Settings"], evidence["controls"])

    def test_menu_without_position_or_control_or_title_is_not_ready(self):
        xml = MENU_XML
        self.assertIsNone(smoke.menu_evidence(smoke.parse_ui(xml.replace('text="1 of 1"', 'text=""')), "Perigee Trial Fixture"))
        self.assertIsNone(smoke.menu_evidence(smoke.parse_ui(xml.replace('content-desc="Search"', 'content-desc=""')), "Perigee Trial Fixture"))
        self.assertIsNone(smoke.menu_evidence(smoke.parse_ui(xml), "Another Book"))

    def test_error_text_fails_instead_of_waiting(self):
        nodes = [{"text": "This file cannot be opened.", "content-desc": "", "package": PACKAGE}]
        with self.assertRaisesRegex(smoke.SmokeFailure, "cannot be opened"):
            smoke.menu_evidence(nodes, "Perigee Trial Fixture")


class ApkChecksTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)

    def test_badging_accepts_only_release_trial_launcher(self):
        info = smoke.parse_badging(BADGING)
        smoke.check_badging(info)
        self.assertFalse(info["debuggable"])
        bad = smoke.parse_badging(BADGING.replace("application-label:'Perigee Foliate Trial'", "application-label:'Perigee'")
                                  .replace("application-label:'Perigee'", "application-label:'Perigee'"))
        with self.assertRaisesRegex(smoke.SmokeFailure, "label"):
            smoke.check_badging(bad)
        with self.assertRaisesRegex(smoke.SmokeFailure, "debuggable"):
            smoke.check_badging(smoke.parse_badging(BADGING + "application-debuggable\n"))
        with self.assertRaisesRegex(smoke.SmokeFailure, "launcher"):
            smoke.check_badging(smoke.parse_badging(BADGING.replace("org.evsyukov.perigee.MainActivity", "org.evsyukov.perigee.ReaderScreen")))

    def test_manifest_isolated_and_launcher_checked(self):
        info = smoke.check_manifest(MANIFEST)
        self.assertIn(f"{PACKAGE}.quote-files", info["authorities"])
        for bad, word in [
            (MANIFEST.replace("</manifest>", '<uses-permission android:name="android.permission.INTERNET" /></manifest>'), "INTERNET"),
            (MANIFEST.replace("</application>", '<activity android:name=".server.SignInRedirectActivity" /></application>'), "sign-in"),
            (MANIFEST.replace(f"{PACKAGE}.quote-files", "org.evsyukov.perigee.quote-files"), "authorities"),
            (MANIFEST.replace("<application ", '<application android:debuggable="true" '), "debuggable"),
            (MANIFEST.replace('android:exported="true"', 'android:exported="false"'), "MAIN/LAUNCHER"),
        ]:
            with self.assertRaisesRegex(smoke.SmokeFailure, word):
                smoke.check_manifest(bad)

    def test_minified_requires_few_defined_app_classes_and_no_reader_name(self):
        self.assertLessEqual(len(smoke.parse_app_classes(DEX_SMALL)), smoke.MAX_DEFINED_APP_CLASSES)
        smoke.check_minified(DEX_SMALL)
        with self.assertRaisesRegex(smoke.SmokeFailure, "unminified"):
            smoke.check_minified(DEX_DEBUG)
        with self.assertRaisesRegex(smoke.SmokeFailure, "TrialReaderKt"):
            smoke.check_minified("C d 1\t1\t1\torg.evsyukov.perigee.reader.TrialReaderKt\n")

    def test_native_libraries_must_include_the_device_abi_for_every_library(self):
        self.assertEqual([], smoke.check_native_libs(["assets/index.html"]))
        with self.assertRaisesRegex(smoke.SmokeFailure, "build an APK for the x86_64 emulator"):
            smoke.check_native_libs(["lib/arm64-v8a/libperigee_engine.so"])
        self.assertEqual(["arm64-v8a", "x86_64"], smoke.check_native_libs([
            "lib/arm64-v8a/libperigee_engine.so", "lib/x86_64/libperigee_engine.so",
        ]))
        self.assertEqual(["arm64-v8a"], smoke.check_native_libs(
            ["lib/arm64-v8a/libperigee_engine.so"], device_abi="arm64-v8a"
        ))
        with self.assertRaisesRegex(smoke.SmokeFailure, "lib/arm64-v8a/libother.so"):
            smoke.check_native_libs(["lib/arm64-v8a/libother.so", "lib/x86_64/libperigee_engine.so"])

    def test_epub_title_and_structure_are_read(self):
        path = make_epub(Path(self.dir.name, "trial.epub"))
        info = smoke.inspect_epub(path)
        self.assertEqual("Perigee Trial Fixture", info["title"])
        self.assertEqual(path.stat().st_size, info["bytes"])
        with zipfile.ZipFile(path, "w") as archive:
            info = zipfile.ZipInfo("mimetype")
            info.compress_type = zipfile.ZIP_STORED
            archive.writestr(info, b"application/pdf")
        with self.assertRaisesRegex(smoke.ToolError, "mimetype"):
            smoke.inspect_epub(path)

    def test_device_and_installed_runtime_flags(self):
        smoke.check_device_props(PROPS)
        arm = dict(PROPS)
        arm["ro.product.cpu.abi"] = "arm64-v8a"
        arm["ro.product.cpu.abilist"] = "arm64-v8a,armeabi-v7a"
        smoke.check_device_props(arm)
        for key, value, word in [
            ("ro.build.version.sdk", "35", "API level"),
            ("ro.product.cpu.abi", "armeabi-v7a", "ABI"),
            ("ro.kernel.qemu", "0", "not an emulator"),
        ]:
            props = dict(PROPS)
            props[key] = value
            if key == "ro.product.cpu.abilist":
                props[key] = value
            if key == "ro.kernel.qemu":
                props["ro.boot.qemu"] = "0"
                props["ro.hardware"] = "generic"
            with self.assertRaisesRegex(smoke.SmokeFailure, word):
                smoke.check_device_props(props)
        info = smoke.check_installed_dump(INSTALLED_DUMP)
        self.assertEqual("0.8.0-rc6-foliate-r8-abcdef1", info["versionName"])
        self.assertFalse(info["debuggable"])
        with self.assertRaisesRegex(smoke.SmokeFailure, "DEBUGGABLE"):
            smoke.check_installed_dump(INSTALLED_DUMP.replace("HAS_CODE", "DEBUGGABLE HAS_CODE"))
        with self.assertRaisesRegex(smoke.SmokeFailure, "INTERNET"):
            smoke.check_installed_dump(INSTALLED_DUMP.replace("ACCESS_NETWORK_STATE", "INTERNET"))
        with self.assertRaisesRegex(smoke.SmokeFailure, "no installed package"):
            smoke.check_installed_dump("")

    def test_preflight_combines_all_checks(self):
        apk = make_apk(Path(self.dir.name, "app.apk"), extra_entries=("lib/x86_64/libx.so",))
        tools = smoke.Tools("/sdk/aapt2", "/sdk/apksigner", "/sdk/apkanalyzer")
        runner = FakeToolRun()
        info = smoke.preflight_apk(apk, tools, run=runner)
        self.assertEqual("org.evsyukov.perigee.foliatetrial", info["package"])
        self.assertFalse(info["debuggable"])
        self.assertEqual(len(smoke.parse_app_classes(DEX_SMALL)), info["defined_app_classes"])
        self.assertIn("x86_64", info["native_libraries"])
        with self.assertRaisesRegex(smoke.SmokeFailure, "assets/index.html"):
            smoke.preflight_apk(make_apk(Path(self.dir.name, "noassets.apk"), ("assets/reader.js",)), tools, run=runner)
        with self.assertRaisesRegex(smoke.SmokeFailure, "signature"):
            smoke.preflight_apk(apk, tools, run=FakeToolRun(sign_code=1))

    def test_apk_asset_package_must_be_complete_and_match_manifest(self):
        path = Path(self.dir.name, "valid.apk")
        data = default_assets()
        write_apk(path, data)
        info = smoke.inspect_apk_zip(path)
        self.assertEqual("engine-free", info["native_libraries"])
        missing = default_assets()
        del missing["assets/fixed-layout.js"]
        missing_path = Path(self.dir.name, "missing-fixed.apk")
        write_apk(missing_path, missing)
        with self.assertRaisesRegex(smoke.SmokeFailure, "fixed-layout.js"):
            smoke.inspect_apk_zip(missing_path)
        changed = default_assets()
        changed["assets/fixed-layout.js"] = b"changed"
        changed_path = Path(self.dir.name, "changed-fixed.apk")
        write_apk(changed_path, changed)
        with self.assertRaisesRegex(smoke.SmokeFailure, "differs from UPSTREAM.json"):
            smoke.inspect_apk_zip(changed_path)
        manifest_without = default_assets()
        parsed = json.loads(manifest_without["assets/UPSTREAM.json"])
        parsed["files"].pop("fixed-layout.js")
        manifest_without["assets/UPSTREAM.json"] = json.dumps(parsed).encode()
        omitted_path = Path(self.dir.name, "omitted-fixed.apk")
        write_apk(omitted_path, manifest_without)
        with self.assertRaisesRegex(smoke.SmokeFailure, "omits: fixed-layout.js"):
            smoke.inspect_apk_zip(omitted_path)


class FlowTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        self.root = Path(self.dir.name)
        self.apk = make_apk(self.root / "app.apk")
        self.epub = make_epub(self.root / "trial.epub")
        self.out = self.root / "evidence"
        self.tools = smoke.Tools("/sdk/aapt2", "/sdk/apksigner", "/sdk/apkanalyzer")

    def args(self):
        return argparse.Namespace(apk=self.apk, epub=self.epub, out=self.out, timeout=1.0,
                                  expect_title=None, adb="adb", serial=None,
                                  fixed_epub=None, reflowable_epub=None, offline=False)

    def test_full_picker_flow_records_evidence_and_avoids_forbidden_commands(self):
        self.out.mkdir()
        adb = FakeAdb()
        evidence, path = smoke.run_smoke(self.args(), adb, self.tools, self.out, run=FakeToolRun())
        self.assertEqual(path, self.out / "evidence.json")
        stored = json.loads(path.read_text(encoding="utf-8"))
        self.assertEqual("Perigee Trial Fixture", stored["epub"]["expected_title"])
        self.assertEqual("Perigee Trial Fixture", stored["reader"]["title"])
        self.assertEqual("1 of 1", stored["reader"]["position"])
        self.assertEqual("seen", stored["reader"]["webview"])
        self.assertEqual(["com.google.android.documentsui"], stored["picker"]["picker_packages"])
        for name in ("library.xml", "picker-initial.xml", "picker-roots.xml", "picker-file.xml", "reader.xml", "reader-menu.xml"):
            self.assertTrue((self.out / name).is_file(), name)
        flat = " ".join(" ".join(command) for command in adb.commands)
        for forbidden in ("run-as", "uninstall", "pm clear", "su ", " root"):
            self.assertNotIn(forbidden, flat)

    def test_offline_mode_puts_the_disposable_emulator_in_airplane_mode(self):
        self.out.mkdir()
        adb = FakeAdb()
        args = self.args()
        args.offline = True
        evidence, _ = smoke.run_smoke(args, adb, self.tools, self.out, run=FakeToolRun())
        self.assertEqual(evidence["offline"]["airplane_mode_on"], "1")
        flat = " ".join(" ".join(command) for command in adb.commands)
        self.assertIn("airplane-mode enable", flat)
        self.assertIn("wifi disable", flat)

    def test_fidelity_pair_import_link_rotation_and_restart_offline(self):
        self.out.mkdir()
        fixed = make_epub(self.root / "fixed.epub", "The Paper Atlas (fixed)")
        reflowable = make_epub(self.root / "reflowable.epub", "The Paper Atlas (reflowable)")
        adb = FakeFidelityAdb()
        args = self.args()
        args.fixed_epub = fixed
        args.reflowable_epub = reflowable
        args.offline = True
        args.timeout = 5.0
        evidence, path = smoke.run_smoke(args, adb, self.tools, self.out, run=FakeToolRun())
        stored = json.loads(path.read_text(encoding="utf-8"))
        self.assertEqual(stored["offline"]["airplane_mode_on"], "1")
        fidelity = stored["fidelity"]
        self.assertEqual(fidelity["fixed"]["epub"]["expected_title"], "The Paper Atlas (fixed)")
        self.assertEqual(fidelity["reflowable"]["epub"]["expected_title"], "The Paper Atlas (reflowable)")
        for mode, data in fidelity.items():
            self.assertEqual(data["initial"]["expected"], "Harbour chapter", mode)
            self.assertEqual(data["link"]["result"]["expected"], "Permanent hill marker.", mode)
            self.assertEqual(data["rotation"]["landscape"]["rotation"], "1", mode)
            self.assertEqual(data["rotation"]["portrait"]["rotation"], "0", mode)
            self.assertEqual(data["restart"]["visible"]["expected"], "Permanent hill marker.", mode)
        flat = " ".join(" ".join(command) for command in adb.commands)
        self.assertIn("am force-stop", flat)
        self.assertIn("wm user-rotation lock 1", flat)
        self.assertIn("wm user-rotation lock 0", flat)
        self.assertIn("set-ignore-orientation-request true", flat)
        for forbidden in ("run-as", "uninstall", "pm clear", "su ", " root"):
            self.assertNotIn(forbidden, flat)

    def test_existing_trial_package_is_not_uninstalled_or_cleared(self):
        self.out.mkdir()
        adb = FakeAdb(installed=True)
        with self.assertRaisesRegex(smoke.SmokeFailure, "already installed"):
            smoke.run_smoke(self.args(), adb, self.tools, self.out, run=FakeToolRun())
        flat = " ".join(" ".join(command) for command in adb.commands)
        self.assertNotIn("install", flat)
        self.assertNotIn("uninstall", flat)
        self.assertNotIn("pm clear", flat)


if __name__ == "__main__":
    unittest.main()
