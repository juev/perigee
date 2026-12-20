"""Tests of measure.py: python3 -m unittest discover -s docs/research/integrated-foliate/comparison"""

from __future__ import annotations

import hashlib
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import measure  # noqa: E402

CONTROL_ID = "org.evsyukov.perigee"
CONTROL_LABEL = "Perigee"
TRIAL_ID = "org.evsyukov.perigee.foliatetrial"
TRIAL_LABEL = "Perigee Foliate Trial"
ABIS = ["arm64-v8a", "x86_64"]


def make_apk(path: Path, abis=("arm64-v8a", "x86_64"), engine_abis=("arm64-v8a", "x86_64")) -> Path:
    with zipfile.ZipFile(path, "w") as apk:
        apk.writestr("AndroidManifest.xml", b"binary-manifest")
        apk.writestr("classes.dex", b"dex" * 100)
        apk.writestr("assets/index.html", b"<html>")
        apk.writestr("assets/reader.js", b"js" * 50)
        apk.writestr("assets/crengine/fonts/read.ttf", b"font" * 20)
        apk.writestr("res/raw/notice.txt", b"notice")
        for abi in abis:
            apk.writestr(f"lib/{abi}/other.so", b"other")
        for abi in engine_abis:
            apk.writestr(f"lib/{abi}/libperigee_engine.so", ("elf-" + abi).encode())
    return path


class FakeSdk:
    def __init__(
        self,
        application_id=CONTROL_ID,
        label=CONTROL_LABEL,
        debuggable=True,
        signer="CN=Android Debug, O=Android, C=US",
        verify_code=0,
        verify_stderr="",
        analyzer_code=0,
        analyzer_stderr="",
    ):
        self.application_id = application_id
        self.label = label
        self.debuggable = debuggable
        self.signer = signer
        self.verify_code = verify_code
        self.verify_stderr = verify_stderr
        self.analyzer_code = analyzer_code
        self.analyzer_stderr = analyzer_stderr
        self.commands = []

    def __call__(self, command, **kwargs):
        self.commands.append(command)
        if command[0].endswith("apkanalyzer"):
            if self.analyzer_code:
                return subprocess.CompletedProcess(
                    command, self.analyzer_code, "", self.analyzer_stderr
                )
            return subprocess.CompletedProcess(command, 0, self.application_id + "\n", "")
        if command[1:3] == ["dump", "badging"]:
            badging = (
                f"package: name='{self.application_id}' versionCode='36'\n"
                f"application-label:'{self.label}'\n"
                + ("application-debuggable\n" if self.debuggable else "")
                + "native-code: 'arm64-v8a' 'x86_64'\n"
            )
            return subprocess.CompletedProcess(command, 0, badging, "")
        if command[0].endswith("apksigner"):
            output = ""
            if self.verify_code == 0:
                output = (
                    "Verifies\n"
                    "Verified using v2 scheme (APK Signature Scheme v2): true\n"
                    f"V2 Signer: certificate DN: {self.signer}\n"
                    "Signer #1 certificate SHA-256 digest: 00\n"
                )
            return subprocess.CompletedProcess(
                command, self.verify_code, output, self.verify_stderr
            )
        raise AssertionError(f"unexpected command: {command}")


def check(apk, sdk, *, expected_id=CONTROL_ID, expected_label=CONTROL_LABEL, abis=ABIS):
    return measure.check_apk(
        apk,
        expected_id,
        expected_label,
        abis,
        run=sdk,
        analyzer="/sdk/apkanalyzer",
        aapt2="/sdk/aapt2",
        apksigner="/sdk/apksigner",
    )


class MeasureTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.dir = Path(self.tmp.name)

    def test_control_apk_passes_with_sizes_and_native_entries(self):
        apk = make_apk(self.dir / "control.apk")
        sdk = FakeSdk()
        result = check(apk, sdk)
        self.assertEqual(result["application_id"], CONTROL_ID)
        self.assertEqual(result["label"], CONTROL_LABEL)
        self.assertTrue(result["debuggable"])
        self.assertTrue(result["signed"])
        self.assertTrue(result["debug_signed"])
        self.assertIn("CN=Android Debug", result["signer_dn"])
        self.assertEqual(result["abis"], ABIS)
        self.assertTrue(result["native_present"])
        self.assertEqual(sorted(result["native_libraries"]), sorted(ABIS))
        self.assertEqual(result["size"]["bytes"], apk.stat().st_size)
        self.assertEqual(result["size"]["sha256"], hashlib.sha256(apk.read_bytes()).hexdigest())
        self.assertEqual(result["size"]["breakdown"]["Total"], apk.stat().st_size)
        self.assertEqual(len(result["native_engine_entries"]), 2)
        self.assertEqual(
            sdk.commands[0], ["/sdk/apkanalyzer", "manifest", "application-id", str(apk)]
        )
        self.assertEqual(sdk.commands[1], ["/sdk/aapt2", "dump", "badging", str(apk)])
        self.assertEqual(
            sdk.commands[2],
            ["/sdk/apksigner", "verify", "--verbose", "--print-certs", str(apk)],
        )

    def test_trial_apk_passes_with_its_package_and_label(self):
        apk = make_apk(self.dir / "trial.apk")
        sdk = FakeSdk(application_id=TRIAL_ID, label=TRIAL_LABEL)
        result = check(
            apk,
            sdk,
            expected_id=TRIAL_ID,
            expected_label=TRIAL_LABEL,
        )
        self.assertEqual(result["application_id"], TRIAL_ID)
        self.assertEqual(result["label"], TRIAL_LABEL)

    def test_wrong_package_or_label_or_non_debuggable_is_named(self):
        apk = make_apk(self.dir / "app.apk")
        with self.assertRaises(measure.MeasureError) as error:
            check(apk, FakeSdk(application_id="org.evsyukov.perigee.foliatetrial"))
        self.assertIn("application id", str(error.exception))

        with self.assertRaises(measure.MeasureError) as error:
            check(apk, FakeSdk(label="Perigee Foliate Trial"))
        self.assertIn("label", str(error.exception))

        with self.assertRaises(measure.MeasureError) as error:
            check(apk, FakeSdk(debuggable=False))
        self.assertIn("debuggable", str(error.exception))

    def test_exact_abi_set_is_required(self):
        apk = make_apk(self.dir / "arm-only.apk", abis=("arm64-v8a", "x86_64"), engine_abis=("arm64-v8a", "x86_64"))
        with self.assertRaises(measure.MeasureError) as error:
            check(apk, FakeSdk(label="Perigee"), abis=["arm64-v8a"])
        self.assertIn("ABIs", str(error.exception))

        missing_engine = make_apk(
            self.dir / "missing-engine.apk",
            abis=("arm64-v8a", "x86_64"),
            engine_abis=("arm64-v8a",),
        )
        with self.assertRaises(measure.MeasureError) as error:
            check(missing_engine, FakeSdk())
        self.assertIn("lib/x86_64/libperigee_engine.so", str(error.exception))

        extra = make_apk(
            self.dir / "extra-abis.apk",
            abis=("arm64-v8a", "x86_64", "armeabi-v7a"),
            engine_abis=("arm64-v8a", "x86_64", "armeabi-v7a"),
        )
        with self.assertRaises(measure.MeasureError) as error:
            check(extra, FakeSdk())
        self.assertIn("ABIs", str(error.exception))

    def test_production_signer_is_rejected(self):
        apk = make_apk(self.dir / "app.apk")
        with self.assertRaises(measure.MeasureError) as error:
            check(apk, FakeSdk(signer="CN=Perigee Release, O=Perigee"))
        self.assertIn("debug certificate", str(error.exception))

    def test_failed_signature_verification_is_reported(self):
        apk = make_apk(self.dir / "app.apk")
        with self.assertRaises(measure.MeasureError) as error:
            check(apk, FakeSdk(verify_code=1, verify_stderr="DOES NOT VERIFY"))
        self.assertIn("apksigner verify failed", str(error.exception))

    def test_tool_failure_is_not_taken_for_a_wrong_package(self):
        apk = make_apk(self.dir / "app.apk")
        with self.assertRaises(measure.MeasureError) as error:
            check(apk, FakeSdk(analyzer_code=1, analyzer_stderr="zip error"))
        self.assertIn("Could not read", str(error.exception))
        self.assertNotIn("application id", str(error.exception))

        missing = self.dir / "missing.apk"
        with self.assertRaises(measure.MeasureError) as error:
            check(missing, FakeSdk())
        self.assertIn("No APK", str(error.exception))

    def test_zip_breakdown_groups_sizes(self):
        apk = make_apk(self.dir / "app.apk")
        data = measure.zip_measurement(apk)
        self.assertEqual(data["bytes"], apk.stat().st_size)
        self.assertEqual(data["abi_entries"], ABIS)
        self.assertEqual(data["breakdown"]["Total"], apk.stat().st_size)
        self.assertGreater(data["breakdown"]["Native"], 0)
        self.assertGreater(data["breakdown"]["DEX"], 0)
        self.assertGreater(data["breakdown"]["Web"], 0)
        self.assertGreater(data["breakdown"]["Fonts"], 0)
        self.assertIn("Packaging", data["breakdown"])


if __name__ == "__main__":
    unittest.main()
