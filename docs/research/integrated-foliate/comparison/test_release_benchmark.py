"""Tests of release_benchmark.py and the release comparison workflow."""

from __future__ import annotations

import contextlib
import hashlib
import io
import json
import re
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[3]
sys.path.insert(0, str(HERE))
import release_benchmark  # noqa: E402

CONTROL_ID = "org.evsyukov.perigee"
CONTROL_LABEL = "Perigee"
TRIAL_ID = "org.evsyukov.perigee.foliatetrial"
TRIAL_LABEL = "Perigee Foliate Trial"
ABIS = ["arm64-v8a", "armeabi-v7a"]


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def font_bytes(name: str) -> bytes:
    return ("font-" + name).encode()


def make_apk(
    path: Path,
    *,
    abis=("arm64-v8a", "armeabi-v7a"),
    engine_abis=("arm64-v8a", "armeabi-v7a"),
    fonts=True,
    generated=True,
    other_libs=(),
    assets=None,
) -> Path:
    with zipfile.ZipFile(path, "w") as apk:
        apk.writestr("AndroidManifest.xml", b"binary-manifest")
        apk.writestr("classes.dex", b"dex" * 100)
        apk.writestr("assets/legal/NOTICE", b"notice")
        if generated:
            apk.writestr("assets/crengine/main.css", b"css" * 20)
            apk.writestr("assets/crengine/hyph/en.pattern", b"hyph" * 20)
        if fonts:
            for name in release_benchmark.EXPECTED_FONTS:
                apk.writestr(f"assets/crengine/fonts/{name}", font_bytes(name))
        for name, data in sorted((assets or {}).items()):
            apk.writestr(name, data)
        for abi in abis:
            apk.writestr(f"lib/{abi}/libdependency.so", b"dependency")
        for abi in other_libs:
            apk.writestr(f"lib/{abi}/libother.so", b"other")
        for abi in engine_abis:
            apk.writestr(f"lib/{abi}/libperigee_engine.so", ("elf-" + abi).encode())
    return path


class FakeSdk:
    def __init__(
        self,
        application_id=CONTROL_ID,
        label=CONTROL_LABEL,
        debuggable=False,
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
                + "native-code: 'arm64-v8a' 'armeabi-v7a'\n"
            )
            return subprocess.CompletedProcess(command, 0, badging, "")
        if command[0].endswith("apksigner"):
            output = ""
            if self.verify_code == 0:
                output = (
                    "Verifies\n"
                    "Verified using v2 scheme (APK Signature Scheme v2): true\n"
                    f"V2 Signer: certificate DN: {self.signer}\n"
                )
            return subprocess.CompletedProcess(command, self.verify_code, output, self.verify_stderr)
        raise AssertionError(f"unexpected command: {command}")


def check(apk, sdk, *, require_engine=True, expected_id=CONTROL_ID, expected_label=CONTROL_LABEL):
    return release_benchmark.check_release_apk(
        apk,
        expected_id,
        expected_label,
        ABIS,
        require_engine=require_engine,
        run=sdk,
        analyzer="/sdk/apkanalyzer",
        aapt2="/sdk/aapt2",
        apksigner="/sdk/apksigner",
    )


class CoreTest(unittest.TestCase):
    def test_release_gradle_commands_match_except_trial_flag(self):
        control = release_benchmark.gradle_command(
            "./gradlew", ABIS, "control", offline=True
        )
        trial = release_benchmark.gradle_command(
            "./gradlew", ABIS, "trial", offline=True
        )
        self.assertIn("--offline", control)
        self.assertIn("--no-build-cache", control)
        self.assertIn("--no-configuration-cache", control)
        self.assertIn("--no-daemon", control)
        self.assertIn(":app:assembleFdroidRelease", control)
        self.assertIn("-PperigeeAbis=arm64-v8a,armeabi-v7a", control)
        self.assertIn("-PperigeeMeasureRelease=true", control)
        self.assertNotIn("-PperigeeFoliateRelease=true", control)
        self.assertEqual(trial, control + ["-PperigeeFoliateRelease=true"])
        prewarm = release_benchmark.gradle_command(
            "./gradlew", ABIS, "control", offline=False
        )
        self.assertNotIn("--offline", prewarm)
        self.assertEqual(prewarm, [arg for arg in control if arg != "--offline"])

    def test_schedule_alternates_order_each_repeat(self):
        self.assertEqual(
            release_benchmark.schedule(2),
            [("control", "trial"), ("trial", "control")],
        )
        with self.assertRaises(ValueError):
            release_benchmark.schedule(0)

    def test_production_signing_environment_is_refused(self):
        release_benchmark.assert_release_environment({"PATH": "/bin"})
        for key in release_benchmark.benchmark.PRODUCTION_KEY_VARIABLES:
            with self.assertRaises(release_benchmark.benchmark.BenchmarkError) as error:
                release_benchmark.assert_release_environment({key: "set"})
            self.assertIn(key, str(error.exception))
        child = release_benchmark.release_environment(
            {
                "PATH": "/bin",
                "ORG_GRADLE_PROJECT_perigeeAbis": "arm64-v8a",
                "ORG_GRADLE_PROJECT_perigeeMeasureRelease": "true",
                "ORG_GRADLE_PROJECT_perigeeFoliateRelease": "true",
                "ORG_GRADLE_PROJECT_perigeeFoliate": "true",
            }
        )
        self.assertNotIn("ORG_GRADLE_PROJECT_perigeeAbis", child)
        self.assertNotIn("ORG_GRADLE_PROJECT_perigeeMeasureRelease", child)
        self.assertNotIn("ORG_GRADLE_PROJECT_perigeeFoliateRelease", child)
        self.assertNotIn("ORG_GRADLE_PROJECT_perigeeFoliate", child)

    def test_cli_defaults_and_validation(self):
        args = release_benchmark.parse_args(["--out", "out"])
        self.assertEqual(args.abis, ["arm64-v8a", "armeabi-v7a"])
        self.assertEqual(args.repeats, 2)
        self.assertEqual(args.gradlew, "./gradlew")
        self.assertEqual(args.root, release_benchmark.ROOT)
        custom = release_benchmark.parse_args(
            ["--out", "out", "--abis", "arm64-v8a", "--repeats", "3"]
        )
        self.assertEqual(custom.abis, ["arm64-v8a"])
        self.assertEqual(custom.repeats, 3)
        for argv, text in (
            (["--out", "out", "--repeats", "1"], "at least 2"),
            (["--out", "out", "--abis", "arm64-v8a,arm64-v8a"], "non-empty unique"),
            (["--out", "out", "--abis", ""], "non-empty unique"),
        ):
            with self.subTest(argv=argv):
                with contextlib.redirect_stderr(io.StringIO()) as stderr:
                    with self.assertRaises(SystemExit) as error:
                        release_benchmark.parse_args(argv)
                self.assertEqual(error.exception.code, 2)
                self.assertIn(text, stderr.getvalue())
        with contextlib.redirect_stderr(io.StringIO()):
            with self.assertRaises(SystemExit) as error:
                release_benchmark.parse_args([])
        self.assertEqual(error.exception.code, 2)


class ReleaseApkTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.dir = Path(self.tmp.name)

    def test_control_release_passes_with_sizes_native_and_allowed_other_libraries(self):
        apk = make_apk(self.dir / "control.apk", other_libs=ABIS)
        sdk = FakeSdk()
        result = check(apk, sdk)
        self.assertEqual(result["application_id"], CONTROL_ID)
        self.assertEqual(result["label"], CONTROL_LABEL)
        self.assertFalse(result["debuggable"])
        self.assertTrue(result["release_build"])
        self.assertTrue(result["signed"])
        self.assertTrue(result["debug_signed"])
        self.assertIn("CN=Android Debug", result["signer_dn"])
        self.assertEqual(result["abis"], ABIS)
        self.assertTrue(result["native_present"])
        self.assertEqual(len(result["native_engine_entries"]), 2)
        self.assertEqual(
            sorted(entry["path"] for entry in result["other_native_entries"]),
            [
                "lib/arm64-v8a/libdependency.so",
                "lib/arm64-v8a/libother.so",
                "lib/armeabi-v7a/libdependency.so",
                "lib/armeabi-v7a/libother.so",
            ],
        )
        self.assertEqual(set(result["fonts"]), set(release_benchmark.EXPECTED_FONTS))
        self.assertEqual(result["size"]["bytes"], apk.stat().st_size)
        self.assertEqual(result["size"]["sha256"], digest(apk.read_bytes()))
        self.assertIn("assets/crengine/main.css", result["generated_assets"])
        self.assertEqual(
            sdk.commands[0], ["/sdk/apkanalyzer", "manifest", "application-id", str(apk)]
        )
        self.assertEqual(sdk.commands[1], ["/sdk/aapt2", "dump", "badging", str(apk)])

    def test_trial_release_passes_without_engine_generated_assets_and_other_native_allowed(self):
        assets = {
            name: f"content {name}".encode()
            for name in release_benchmark.REQUIRED_TRIAL_ASSETS
        }
        apk = make_apk(
            self.dir / "trial.apk",
            engine_abis=(),
            generated=False,
            other_libs=("arm64-v8a",),
            assets=assets,
        )
        sdk = FakeSdk(application_id=TRIAL_ID, label=TRIAL_LABEL)
        result = check(
            apk,
            sdk,
            require_engine=False,
            expected_id=TRIAL_ID,
            expected_label=TRIAL_LABEL,
        )
        self.assertFalse(result["debuggable"])
        self.assertFalse(result["native_present"])
        self.assertEqual(result["native_engine_entries"], [])
        self.assertEqual(result["generated_assets"], [])
        self.assertIn(
            "lib/arm64-v8a/libother.so",
            [entry["path"] for entry in result["other_native_entries"]],
        )
        self.assertEqual(set(result["fonts"]), set(release_benchmark.EXPECTED_FONTS))
        self.assertEqual(result["abis"], ABIS)
        expected = {name: digest(data) for name, data in assets.items()}
        validated = release_benchmark.validate_trial_assets(result, expected)
        self.assertTrue(validated["verified"])
        self.assertEqual(validated["files"], len(release_benchmark.REQUIRED_TRIAL_ASSETS))

    def test_wrong_package_label_debuggable_or_production_signer_is_rejected(self):
        apk = make_apk(self.dir / "app.apk")
        with self.assertRaises(release_benchmark.ReleaseError) as error:
            check(apk, FakeSdk(application_id=TRIAL_ID))
        self.assertIn("application id", str(error.exception))

        with self.assertRaises(release_benchmark.ReleaseError) as error:
            check(apk, FakeSdk(label=TRIAL_LABEL))
        self.assertIn("label", str(error.exception))

        with self.assertRaises(release_benchmark.ReleaseError) as error:
            check(apk, FakeSdk(debuggable=True))
        self.assertIn("debuggable: expected no", str(error.exception))

        with self.assertRaises(release_benchmark.ReleaseError) as error:
            check(apk, FakeSdk(signer="CN=Perigee Release, O=Perigee"))
        self.assertIn("debug certificate", str(error.exception))

        with self.assertRaises(release_benchmark.ReleaseError) as error:
            check(apk, FakeSdk(verify_code=1, verify_stderr="DOES NOT VERIFY"))
        self.assertIn("apksigner verify failed", str(error.exception))

    def test_tool_failure_is_not_taken_for_a_wrong_package(self):
        apk = make_apk(self.dir / "app.apk")
        with self.assertRaises(release_benchmark.ReleaseError) as error:
            check(apk, FakeSdk(analyzer_code=1, analyzer_stderr="zip error"))
        self.assertIn("Could not read", str(error.exception))
        self.assertNotIn("application id", str(error.exception))
        with self.assertRaises(release_benchmark.ReleaseError) as error:
            check(self.dir / "missing.apk", FakeSdk())
        self.assertIn("No APK", str(error.exception))

    def test_control_requires_exact_abis_and_engine_per_abi(self):
        extra = make_apk(
            self.dir / "extra.apk",
            abis=("arm64-v8a", "armeabi-v7a", "x86_64"),
            engine_abis=("arm64-v8a", "armeabi-v7a", "x86_64"),
        )
        with self.assertRaises(release_benchmark.ReleaseError) as error:
            check(extra, FakeSdk())
        self.assertIn("ABIs", str(error.exception))
        missing_engine = make_apk(
            self.dir / "missing-engine.apk", engine_abis=("arm64-v8a",)
        )
        with self.assertRaises(release_benchmark.ReleaseError) as error:
            check(missing_engine, FakeSdk())
        self.assertIn("lib/armeabi-v7a/libperigee_engine.so", str(error.exception))

    def test_trial_rejects_engine_generated_assets_and_unexpected_abi(self):
        engine = make_apk(self.dir / "trial-engine.apk")
        with self.assertRaises(release_benchmark.ReleaseError) as error:
            check(
                engine,
                FakeSdk(application_id=TRIAL_ID, label=TRIAL_LABEL),
                require_engine=False,
                expected_id=TRIAL_ID,
                expected_label=TRIAL_LABEL,
            )
        self.assertIn("engine native library", str(error.exception))

        generated = make_apk(self.dir / "trial-generated.apk", engine_abis=(), generated=True)
        with self.assertRaises(release_benchmark.ReleaseError) as error:
            check(
                generated,
                FakeSdk(application_id=TRIAL_ID, label=TRIAL_LABEL),
                require_engine=False,
                expected_id=TRIAL_ID,
                expected_label=TRIAL_LABEL,
            )
        self.assertIn("generated crengine asset", str(error.exception))

        unexpected = make_apk(
            self.dir / "trial-unexpected.apk",
            abis=("arm64-v8a", "armeabi-v7a", "x86_64"),
            engine_abis=(),
            generated=False,
        )
        with self.assertRaises(release_benchmark.ReleaseError) as error:
            check(
                unexpected,
                FakeSdk(application_id=TRIAL_ID, label=TRIAL_LABEL),
                require_engine=False,
                expected_id=TRIAL_ID,
                expected_label=TRIAL_LABEL,
            )
        self.assertIn("unexpected native ABI", str(error.exception))

    def test_trial_missing_one_arm_abi_is_not_comparable(self):
        apk = make_apk(self.dir / "partial.apk", abis=("arm64-v8a",), engine_abis=(), generated=False)
        with self.assertRaisesRegex(release_benchmark.ReleaseError, "ABI"):
            check(apk, FakeSdk(application_id=TRIAL_ID, label=TRIAL_LABEL),
                  require_engine=False, expected_id=TRIAL_ID, expected_label=TRIAL_LABEL)

    def test_fonts_must_be_exactly_six_and_identical_between_apks(self):
        apk = make_apk(self.dir / "missing-font.apk")
        # Remove one font by rebuilding the zip without it.
        with zipfile.ZipFile(apk, "r") as source, zipfile.ZipFile(
            self.dir / "without-font.apk", "w"
        ) as target:
            for item in source.infolist():
                if item.filename.endswith("PTSerif-Bold.ttf"):
                    continue
                target.writestr(item.filename, source.read(item.filename))
        with self.assertRaises(release_benchmark.ReleaseError) as error:
            check(self.dir / "without-font.apk", FakeSdk())
        self.assertIn("missing fonts", str(error.exception))

        def measurement(font_sha):
            return {
                "fonts": {
                    name: {"sha256": font_sha}
                    for name in release_benchmark.EXPECTED_FONTS
                }
            }

        summary = release_benchmark.validate_shared_fonts(
            [{"measurement": measurement("a" * 64)}, {"measurement": measurement("a" * 64)}]
        )
        self.assertTrue(summary["verified"])
        self.assertTrue(summary["same_for_all_runs"])
        with self.assertRaises(release_benchmark.ReleaseError) as error:
            release_benchmark.validate_shared_fonts(
                [{"measurement": measurement("a" * 64)}, {"measurement": measurement("b" * 64)}]
            )
        self.assertIn("Font bytes differ", str(error.exception))

    def test_trial_js_assets_must_be_present_and_unchanged(self):
        assets = {
            name: f"content {name}".encode()
            for name in release_benchmark.REQUIRED_TRIAL_ASSETS
        }
        expected = {name: digest(data) for name, data in assets.items()}
        without_index = dict(assets)
        without_index.pop("assets/index.html")
        apk = make_apk(self.dir / "trial.apk", engine_abis=(), generated=False, assets=without_index)
        result = check(
            apk,
            FakeSdk(application_id=TRIAL_ID, label=TRIAL_LABEL),
            require_engine=False,
            expected_id=TRIAL_ID,
            expected_label=TRIAL_LABEL,
        )
        with self.assertRaises(release_benchmark.ReleaseError) as error:
            release_benchmark.validate_trial_assets(result, expected)
        self.assertIn("missing assets/index.html", str(error.exception))

        without_fixed = dict(assets)
        without_fixed.pop("assets/fixed-layout.js")
        fixed_apk = make_apk(self.dir / "trial-no-fixed.apk", engine_abis=(), generated=False, assets=without_fixed)
        fixed_result = check(
            fixed_apk,
            FakeSdk(application_id=TRIAL_ID, label=TRIAL_LABEL),
            require_engine=False,
            expected_id=TRIAL_ID,
            expected_label=TRIAL_LABEL,
        )
        with self.assertRaises(release_benchmark.ReleaseError) as error:
            release_benchmark.validate_trial_assets(fixed_result, expected)
        self.assertIn("missing assets/fixed-layout.js", str(error.exception))

        changed = dict(expected)
        changed["assets/reader.js"] = "0" * 64
        with self.assertRaises(release_benchmark.ReleaseError) as error:
            release_benchmark.validate_trial_assets(result, changed)
        # index.html is missing first; check a complete APK reports the changed asset.
        assets["assets/reader.js"] = b"changed"
        apk2 = make_apk(self.dir / "trial2.apk", engine_abis=(), generated=False, assets=assets)
        result2 = check(
            apk2,
            FakeSdk(application_id=TRIAL_ID, label=TRIAL_LABEL),
            require_engine=False,
            expected_id=TRIAL_ID,
            expected_label=TRIAL_LABEL,
        )
        with self.assertRaises(release_benchmark.ReleaseError) as error:
            release_benchmark.validate_trial_assets(result2, expected)
        self.assertIn("changed assets/reader.js", str(error.exception))


class ReleaseTaskTest(unittest.TestCase):
    def test_r8_and_cold_shrink_tasks_are_required(self):
        tasks = release_benchmark.parse_tasks(
            "> Task :app:minifyFdroidReleaseWithR8\n"
            "> Task :app:convertShrunkResourcesToBinaryFdroidRelease\n"
        )
        self.assertEqual(
            release_benchmark.validate_release_tasks("cold", tasks, phase="cold"),
            {"r8_executed": True, "shrink_resources_executed": True},
        )
        with self.assertRaises(release_benchmark.ReleaseError) as error:
            release_benchmark.validate_release_tasks(
                "inc",
                release_benchmark.parse_tasks("> Task :app:convertShrunkResourcesToBinaryFdroidRelease\n"),
                phase="incremental",
            )
        self.assertIn("minifyFdroidReleaseWithR8", str(error.exception))
        # Incremental builds do not require the resource-shrink task to run again.
        self.assertEqual(
            release_benchmark.validate_release_tasks(
                "inc", release_benchmark.parse_tasks("> Task :app:minifyFdroidReleaseWithR8\n"),
                phase="incremental",
            ),
            {"r8_executed": True, "shrink_resources_executed": False},
        )
        with self.assertRaises(release_benchmark.ReleaseError) as error:
            release_benchmark.validate_release_tasks(
                "cold",
                release_benchmark.parse_tasks("> Task :app:convertShrunkResourcesToBinaryFdroidRelease\n"),
                phase="cold",
            )
        self.assertIn("minifyFdroidReleaseWithR8", str(error.exception))
        with self.assertRaises(release_benchmark.ReleaseError) as error:
            release_benchmark.validate_release_tasks(
                "cold", release_benchmark.parse_tasks("> Task :app:minifyFdroidReleaseWithR8\n"),
                phase="cold",
            )
        self.assertIn("convertShrunkResourcesToBinaryFdroidRelease", str(error.exception))

    def test_trial_rejects_build_cmake_and_fresh_engine_output(self):
        tasks = release_benchmark.parse_tasks(
            "> Task :engine:configureCMakeRelease[arm64-v8a]\n"
            "> Task :engine:buildCMakeRelease[arm64-v8a]\n"
        )
        with self.assertRaises(release_benchmark.ReleaseError) as error:
            release_benchmark.validate_trial_no_native_build("trial", tasks)
        self.assertIn("buildCMakeRelease", str(error.exception))

        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            native = root / "engine/build/arm64-v8a/libperigee_engine.so"
            native.parent.mkdir(parents=True)
            native.write_bytes(b"elf")
            no_tasks = release_benchmark.parse_tasks("> Task :app:assembleFdroidRelease\n")
            with self.assertRaises(release_benchmark.ReleaseError) as error:
                release_benchmark.validate_trial_no_native_build(
                    "trial", no_tasks, root=root
                )
            self.assertIn("produced native engine output", str(error.exception))


class ReleaseRunTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.base = Path(self.tmp.name)
        self.root = self.base / "repo"
        self.out = self.base / "release-comparison"
        self.gradle_home = self.base / "gradle-home"
        self.make_repo()
        self.expected_assets = release_benchmark.expected_trial_assets(self.root)

    def make_repo(self):
        source = self.root / release_benchmark.benchmark.PROBE_FILE
        source.parent.mkdir(parents=True)
        source.write_text(
            "package org.evsyukov.perigee\n"
            "internal fun isPlainHttp(address: String): Boolean =\n"
            '    address.trim().startsWith("http://", ignoreCase = true)\n'
            'internal const val TAG = "plain-http-send"\n'
        )
        assets = self.root / "app/src/foliate/assets"
        assets.mkdir(parents=True)
        for member in release_benchmark.REQUIRED_TRIAL_ASSETS:
            relative = Path(member).relative_to("assets")
            path = assets / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(f"asset {member}".encode())
        manifest = {
            "revision": release_benchmark.benchmark.PINNED_ASSETS_REVISION,
            "files": {
                Path(member).relative_to("assets").as_posix(): {
                    "sha256": digest(f"asset {member}".encode())
                }
                for member in release_benchmark.REQUIRED_TRIAL_ASSETS
                if not member.endswith("UPSTREAM.json")
            },
        }
        (assets / "UPSTREAM.json").write_text(json.dumps(manifest))
        deps = self.root / "engine/.deps"
        deps.mkdir(parents=True)
        (deps / "zstd-1.5.7.tar.gz").write_bytes(b"archive")
        (self.root / "gradlew").write_text("#!/bin/sh\n")
        (self.gradle_home / "caches/modules-2/files-2.1/example").mkdir(parents=True)
        (self.gradle_home / "caches/modules-2/files-2.1/example/a.pom").write_text("pom")
        (self.gradle_home / "wrapper/dists/gradle").mkdir(parents=True)
        (self.gradle_home / "wrapper/dists/gradle/marker").write_text("x")

    def fake_measure(self, apk_path: Path, variant: str, abis: list[str]) -> dict:
        data = Path(apk_path).read_bytes()
        sha = digest(data)
        spec = release_benchmark.VARIANTS[variant]
        fonts = {
            name: {
                "path": f"assets/crengine/fonts/{name}",
                "bytes": len(font_bytes(name)),
                "sha256": digest(font_bytes(name)),
            }
            for name in release_benchmark.EXPECTED_FONTS
        }
        engine_entries = (
            [
                {
                    "path": f"lib/{abi}/libperigee_engine.so",
                    "abi": abi,
                    "uncompressed_bytes": 100,
                    "compressed_bytes": 80,
                    "sha256": "a" * 64,
                }
                for abi in abis
            ]
            if spec["require_engine"]
            else []
        )
        asset_digests = {
            path: {"bytes": max(0, (self.root / "app/src/foliate/assets" / Path(path).relative_to("assets")).stat().st_size), "sha256": sha}
            for path, sha in self.expected_assets.items()
        }
        return {
            "apk": Path(apk_path).name,
            "bytes": len(data),
            "sha256": sha,
            "size": {"bytes": len(data), "sha256": sha, "breakdown": {"Total": len(data)}},
            "application_id": spec["application_id"],
            "label": spec["label"],
            "debuggable": False,
            "signed": True,
            "debug_signed": True,
            "signer_dn": "CN=Android Debug, O=Android, C=US",
            "release_build": True,
            "abis": sorted(abis) if spec["require_engine"] else [],
            "expected_abis": list(abis),
            "native_present": bool(engine_entries),
            "native_engine_entries": engine_entries,
            "other_native_entries": (
                [] if spec["require_engine"] else [
                    {
                        "path": "lib/arm64-v8a/libother.so",
                        "abi": "arm64-v8a",
                        "uncompressed_bytes": 10,
                        "compressed_bytes": 8,
                    }
                ]
            ),
            "fonts": fonts,
            "generated_assets": [] if variant == "trial" else ["assets/crengine/main.css"],
            "asset_digests": asset_digests,
        }

    def make_runner(
        self,
        calls,
        *,
        trial_native=False,
        omit_r8=False,
        omit_incremental_compile=False,
    ):
        def runner(command, cwd, env, log_path):
            variant = "trial" if release_benchmark.FOLIATE_FLAG in command else "control"
            source_path = Path(cwd) / release_benchmark.benchmark.PROBE_FILE
            source = source_path.read_text()
            if release_benchmark.benchmark.PROBE_NEW in source:
                phase = "incremental"
            elif "--offline" in command:
                phase = "cold"
            else:
                phase = "prewarm"
            calls.append((phase, variant, list(command)))
            lines = ["$ " + " ".join(command)]
            if variant == "control" and phase in ("prewarm", "cold"):
                for abi in ABIS:
                    lines.append(f"> Task :engine:configureCMakeRelease[{abi}]")
                    lines.append(f"> Task :engine:buildCMakeRelease[{abi}]")
            if variant == "trial" and trial_native and phase == "cold":
                for abi in ABIS:
                    lines.append(f"> Task :engine:buildCMakeRelease[{abi}]")
            if not omit_r8:
                lines.append("> Task :app:minifyFdroidReleaseWithR8")
            if phase in ("prewarm", "cold"):
                lines.append("> Task :app:convertShrunkResourcesToBinaryFdroidRelease")
            if not (omit_incremental_compile and phase == "incremental"):
                lines.append("> Task :app:compileFdroidReleaseKotlin")
            lines.append("> Task :app:packageFdroidRelease")
            log_path.write_text("\n".join(lines) + "\n")
            apk = Path(cwd) / release_benchmark.DEFAULT_APK
            apk.parent.mkdir(parents=True, exist_ok=True)
            apk.write_text(f"{variant}:{source}")
            if variant == "control" and phase in ("prewarm", "cold"):
                for abi in ABIS:
                    native = Path(cwd) / f"engine/build/{abi}/libperigee_engine.so"
                    native.parent.mkdir(parents=True, exist_ok=True)
                    native.write_bytes(b"elf")
            if variant == "trial" and trial_native and phase == "cold":
                for abi in ABIS:
                    native = Path(cwd) / f"engine/build/{abi}/libperigee_engine.so"
                    native.parent.mkdir(parents=True, exist_ok=True)
                    native.write_bytes(b"elf")
            seconds = {
                "prewarm": 9.0,
                "cold": 10.0 if variant == "control" else 12.0,
                "incremental": 2.0 if variant == "control" else 2.5,
            }[phase]
            return {"returncode": 0, "seconds": seconds}

        return runner

    def run_runner(self, runner, env=None):
        return release_benchmark.run_release_comparison(
            self.root,
            self.out,
            gradlew="./gradlew",
            abis=ABIS,
            repeats=2,
            runner=runner,
            measure_fn=self.fake_measure,
            env=env or {"GRADLE_USER_HOME": str(self.gradle_home)},
            prewarm=True,
        )

    def test_full_matched_release_matrix_alternates_and_restores_source(self):
        calls = []
        results = self.run_runner(self.make_runner(calls))
        self.assertEqual(
            [(phase, variant) for phase, variant, _ in calls],
            [
                ("prewarm", "control"),
                ("cold", "control"),
                ("incremental", "control"),
                ("cold", "trial"),
                ("incremental", "trial"),
                ("cold", "trial"),
                ("incremental", "trial"),
                ("cold", "control"),
                ("incremental", "control"),
            ],
        )
        self.assertEqual(len(results["runs"]), 8)
        phases = [(run["repeat"], run["variant"], run["phase"]) for run in results["runs"]]
        self.assertEqual(
            phases[:4],
            [
                (1, "control", "cold"),
                (1, "control", "incremental"),
                (1, "trial", "cold"),
                (1, "trial", "incremental"),
            ],
        )
        self.assertEqual(
            phases[4:],
            [
                (2, "trial", "cold"),
                (2, "trial", "incremental"),
                (2, "control", "cold"),
                (2, "control", "incremental"),
            ],
        )
        control_cold = next(
            command for phase, variant, command in calls if phase == "cold" and variant == "control"
        )
        trial_cold = next(
            command for phase, variant, command in calls if phase == "cold" and variant == "trial"
        )
        self.assertEqual(trial_cold, control_cold + ["-PperigeeFoliateRelease=true"])
        for phase, variant, command in calls:
            self.assertIn("-PperigeeAbis=arm64-v8a,armeabi-v7a", command)
            self.assertIn(":app:assembleFdroidRelease", command)
            self.assertIn("-PperigeeMeasureRelease=true", command)
            self.assertIn("--no-build-cache", command)
            self.assertIn("--no-configuration-cache", command)
            if phase == "prewarm":
                self.assertNotIn("--offline", command)
            else:
                self.assertIn("--offline", command)
            if variant == "trial":
                self.assertIn("-PperigeeFoliateRelease=true", command)
            else:
                self.assertNotIn("-PperigeeFoliateRelease=true", command)

        original = (self.root / release_benchmark.benchmark.PROBE_FILE).read_text()
        self.assertNotIn(release_benchmark.benchmark.PROBE_NEW, original)
        self.assertIn(release_benchmark.benchmark.PROBE_OLD, original)
        for run in results["runs"]:
            self.assertTrue(run["r8_executed"])
            self.assertEqual(run["compile_kotlin_executed"], run["phase"] == "incremental" or run["phase"] == "cold")
            self.assertFalse(run["measurement"]["debuggable"])
            self.assertTrue(run["measurement"]["debug_signed"])
        cold = [run for run in results["runs"] if run["phase"] == "cold"]
        incremental = [run for run in results["runs"] if run["phase"] == "incremental"]
        self.assertTrue(all(run["shrink_resources_executed"] for run in cold))
        self.assertTrue(all(run["compile_kotlin_executed"] for run in incremental))
        self.assertTrue(all(run["apk_changed_from_cold"] for run in incremental))
        self.assertTrue(all(run["probe_edit"]["restored"] for run in incremental))
        control_cold_runs = [run for run in cold if run["variant"] == "control"]
        trial_runs = [run for run in results["runs"] if run["variant"] == "trial"]
        self.assertTrue(all(run["native_cold_compilation"] for run in control_cold_runs))
        self.assertTrue(
            all(
                run["native_cold_evidence"]["fresh_native_outputs_by_abi"][abi]
                for run in control_cold_runs
                for abi in ABIS
            )
        )
        self.assertTrue(
            all(not run["measurement"]["native_engine_entries"] for run in trial_runs)
        )
        self.assertTrue(
            all(not run["tasks"]["native_build_executed"] for run in trial_runs)
        )
        self.assertTrue(
            all(not run["measurement"]["generated_assets"] for run in trial_runs)
        )
        self.assertTrue(results["shared_fonts"]["verified"])
        self.assertEqual(results["shared_fonts"]["names"], list(release_benchmark.EXPECTED_FONTS))
        self.assertTrue(results["trial_assets"]["verified"])

        apks = self.out / "apks"
        control_apk = apks / "control-release-NOT-FOR-INSTALL.apk"
        trial_apk = apks / "trial-release.apk"
        self.assertTrue(control_apk.is_file())
        self.assertTrue(trial_apk.is_file())
        self.assertIn("NOT FOR INSTALL", (apks / "control-release-NOT-FOR-INSTALL.txt").read_text())
        self.assertIn("NOT FOR INSTALL", (apks / "README.txt").read_text())
        self.assertEqual(
            (apks / "control-release-NOT-FOR-INSTALL.apk.sha256").read_text(),
            f"{digest(control_apk.read_bytes())}  control-release-NOT-FOR-INSTALL.apk\n",
        )
        self.assertEqual(
            (apks / "trial-release.apk.sha256").read_text(),
            f"{digest(trial_apk.read_bytes())}  trial-release.apk\n",
        )
        self.assertEqual(results["apk_artifacts"]["control"]["install_note"], "CONTROL — NOT FOR INSTALL")

        saved = json.loads((self.out / "measurements/results.json").read_text())
        self.assertEqual(saved["scope"], "release-only")
        self.assertEqual(saved["config"]["tasks"], [":app:assembleFdroidRelease"])
        self.assertEqual(saved["config"]["abis"], ABIS)
        summary = (self.out / "measurements/summary.md").read_text()
        self.assertIn("Matched Foliate release build comparison", summary)
        self.assertIn("Both APKs non-debuggable release builds: **yes**", summary)
        self.assertIn("R8 minify executed on every build: **yes**", summary)
        self.assertIn("Trial has no `libperigee_engine.so`: **yes**", summary)
        self.assertIn("no `buildCMake` executed: **yes**", summary)
        self.assertIn("no generated crengine assets: **yes**", summary)
        self.assertIn("Six bundled fonts byte-identical", summary)
        self.assertIn("Trial JS assets present", summary)
        self.assertIn("CONTROL, NOT FOR INSTALL", summary)

    def test_trial_build_cmake_or_missing_r8_fails_the_run(self):
        with self.assertRaises(release_benchmark.ReleaseError) as error:
            self.run_runner(self.make_runner([], trial_native=True))
        self.assertIn("buildCMakeRelease", str(error.exception))
        saved = json.loads((self.out / "measurements/results.json").read_text())
        self.assertIn("buildCMakeRelease", saved["error"])

        import shutil

        shutil.rmtree(self.out)
        with self.assertRaises(release_benchmark.ReleaseError) as error:
            self.run_runner(self.make_runner([], omit_r8=True))
        self.assertIn("minifyFdroidReleaseWithR8", str(error.exception))

    def test_missing_incremental_compile_task_fails(self):
        with self.assertRaises(release_benchmark.ReleaseError) as error:
            self.run_runner(self.make_runner([], omit_incremental_compile=True))
        self.assertIn("compileFdroidReleaseKotlin", str(error.exception))

    def test_production_key_stops_before_any_build(self):
        calls = []
        with self.assertRaises(release_benchmark.benchmark.BenchmarkError):
            self.run_runner(
                self.make_runner(calls), env={"PERIGEE_RELEASE_KEYSTORE": "/secret"}
            )
        self.assertEqual(calls, [])
        self.assertFalse(self.out.exists())

    def test_preserves_existing_output(self):
        saved = self.out / "apks" / "existing.apk"
        saved.parent.mkdir(parents=True)
        saved.write_bytes(b"keep")
        with self.assertRaises(release_benchmark.ReleaseError):
            self.run_runner(self.make_runner([]))
        self.assertEqual(saved.read_bytes(), b"keep")


class ReleaseWorkflowTest(unittest.TestCase):
    def setUp(self):
        self.path = REPO / ".github/workflows/foliate-release.yml"
        self.text = self.path.read_text(encoding="utf-8")

    def test_triggers_on_branch_with_limited_release_paths(self):
        self.assertIn("branches: [hermes/337]", self.text)
        self.assertRegex(self.text, r"on:\s*\n\s+push:")
        paths = re.findall(r"^\s{6}- (\S+)$", self.text, re.MULTILINE)
        self.assertEqual(
            paths,
            [
                ".github/workflows/foliate-release.yml",
                "docs/research/integrated-foliate/comparison/release_benchmark.py",
                "app/build.gradle.kts",
                "engine/build.gradle.kts",
            ],
        )
        self.assertNotIn("comparison/**", self.text)

    def test_actions_are_pinned_like_existing_workflows(self):
        uses = re.findall(r"uses:\s*(\S+)", self.text)
        self.assertTrue(uses)
        for action in uses:
            self.assertRegex(action, r"^[A-Za-z0-9_.-]+/[A-Za-z0-9_./-]+@[0-9a-f]{40}$")
        self.assertIn("actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1", uses)
        self.assertIn("actions/setup-java@de7274f081f381c8f8158605e0321c36c376e2e6", uses)
        self.assertIn("actions/cache@55cc8345863c7cc4c66a329aec7e433d2d1c52a9", uses)
        self.assertIn("gradle/actions/setup-gradle@3f5f9adaf7d9fecd50b5935e54106014257a94e6", uses)
        self.assertIn("actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9", uses)

    def test_no_secrets_or_production_signing_keys(self):
        self.assertNotIn("secrets.", self.text)
        self.assertNotIn("PERIGEE_", self.text)
        self.assertIn("permissions:\n  contents: read", self.text)
        self.assertNotIn("contents: write", self.text)

    def test_release_abis_assets_tests_and_invocation(self):
        self.assertIn("python3 tools/foliate/fetch.py --check", self.text)
        self.assertNotIn("python3 tools/foliate/fetch.py &&", self.text)
        self.assertNotIn("tools/foliate/fetch.py\n", self.text)
        self.assertIn(
            "python3 -m unittest discover -s docs/research/integrated-foliate/comparison -p 'test_*.py'",
            self.text,
        )
        self.assertIn("ABIS: arm64-v8a,armeabi-v7a", self.text)
        self.assertIn('REPEATS: "2"', self.text)
        self.assertIn("release_benchmark.py", self.text)
        self.assertIn('--repeats "$REPEATS"', self.text)
        self.assertIn('--abis "$ABIS"', self.text)

    def test_uploads_measurements_and_release_apks_only(self):
        self.assertIn("name: foliate-release-measurements", self.text)
        self.assertIn("path: ${{ runner.temp }}/release-comparison/measurements", self.text)
        self.assertIn("name: foliate-release-apks", self.text)
        self.assertIn("path: ${{ runner.temp }}/release-comparison/apks", self.text)
        self.assertIn("if-no-files-found: warn", self.text)
        self.assertIn("if-no-files-found: error", self.text)
        self.assertNotIn("android-emulator", self.text)


if __name__ == "__main__":
    unittest.main()
