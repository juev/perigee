"""Tests of benchmark.py and the comparison workflow."""

from __future__ import annotations

import hashlib
import json
import os
import re
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[3]
sys.path.insert(0, str(HERE))
import benchmark  # noqa: E402


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


class CoreTest(unittest.TestCase):
    def test_abi_list_is_parsed_and_rejects_duplicates(self):
        self.assertEqual(benchmark.parse_abis("arm64-v8a,x86_64"), ["arm64-v8a", "x86_64"])
        self.assertEqual(benchmark.parse_abis(["arm64-v8a", "x86_64"]), ["arm64-v8a", "x86_64"])
        with self.assertRaises(ValueError):
            benchmark.parse_abis("arm64-v8a,arm64-v8a")
        with self.assertRaises(ValueError):
            benchmark.parse_abis("")

    def test_schedule_alternates_order_each_repeat(self):
        self.assertEqual(
            benchmark.schedule(3),
            [("control", "trial"), ("trial", "control"), ("control", "trial")],
        )
        with self.assertRaises(ValueError):
            benchmark.schedule(0)

    def test_gradle_commands_match_except_trial_property(self):
        control = benchmark.gradle_command("./gradlew", ["arm64-v8a", "x86_64"], "control", offline=True)
        trial = benchmark.gradle_command("./gradlew", ["arm64-v8a", "x86_64"], "trial", offline=True)
        self.assertIn("--offline", control)
        self.assertIn("--no-build-cache", control)
        self.assertIn("--no-configuration-cache", control)
        self.assertIn("--no-daemon", control)
        self.assertIn(":app:assembleFdroidDebug", control)
        self.assertIn("-PperigeeAbis=arm64-v8a,x86_64", control)
        self.assertNotIn("-PperigeeFoliate=true", control)
        self.assertEqual(trial, control + ["-PperigeeFoliate=true"])
        prewarm = benchmark.gradle_command("./gradlew", ["arm64-v8a", "x86_64"], "control", offline=False)
        self.assertNotIn("--offline", prewarm)
        self.assertEqual(prewarm, [arg for arg in control if arg != "--offline"])

    def test_production_signing_environment_is_refused(self):
        benchmark.assert_debug_only_environment({"PATH": "/bin"})
        for key in benchmark.PRODUCTION_KEY_VARIABLES:
            with self.assertRaises(benchmark.BenchmarkError) as error:
                benchmark.assert_debug_only_environment({key: "set"})
            self.assertIn(key, str(error.exception))
        child = benchmark.gradle_environment(
            {
                "PATH": "/bin",
                "ORG_GRADLE_PROJECT_perigeeFoliate": "true",
                "ORG_GRADLE_PROJECT_perigeeAbis": "x86_64",
            }
        )
        self.assertNotIn("ORG_GRADLE_PROJECT_perigeeFoliate", child)
        self.assertNotIn("ORG_GRADLE_PROJECT_perigeeAbis", child)

    def test_clean_rejects_symlinked_module_parent_before_removing_anything(self):
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            root = base / "repo"
            outside = base / "outside"
            (outside / "build").mkdir(parents=True)
            (outside / "build/sentinel").write_text("keep")
            (root / ".gradle").mkdir(parents=True)
            (root / ".gradle/existing").write_text("keep")
            (root / "engine/build").mkdir(parents=True)
            (root / "engine/build/existing").write_text("keep")
            try:
                (root / "app").symlink_to(outside, target_is_directory=True)
            except OSError:
                self.skipTest("symlinks unavailable")
            with self.assertRaises(benchmark.BenchmarkError):
                benchmark.clean_outputs(root)
            self.assertTrue((outside / "build/sentinel").is_file())
            self.assertTrue((root / ".gradle/existing").is_file())
            self.assertTrue((root / "engine/build/existing").is_file())

    def test_clean_removes_outputs_and_native_caches_but_keeps_deps_and_assets(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for relative in (
                "app/build/out.apk",
                "engine/build/cache",
                "engine/.cxx/abi/build.ninja",
                ".gradle/file",
                ".kotlin/file",
                "app/.cxx/x",
                "engine/.deps/source.tar.gz",
                "app/src/foliate/assets/UPSTREAM.json",
                "app/src/main/kotlin/keep.kt",
            ):
                path = root / relative
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text("x")
            removed = benchmark.clean_outputs(root)
            self.assertIn("app/build", removed)
            self.assertIn("engine/build", removed)
            self.assertIn("engine/.cxx", removed)
            self.assertIn(".gradle", removed)
            self.assertFalse((root / "app/build").exists())
            self.assertFalse((root / "engine/.cxx").exists())
            self.assertFalse((root / "engine/build").exists())
            self.assertTrue((root / "engine/.deps/source.tar.gz").is_file())
            self.assertTrue((root / "app/src/foliate/assets/UPSTREAM.json").is_file())
            self.assertTrue((root / "app/src/main/kotlin/keep.kt").is_file())
            benchmark.assert_clean(root)

    def test_probe_edit_is_identical_and_restorable(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            relative = Path("app/src/main/kotlin/org/evsyukov/perigee/PlainHttp.kt")
            path = root / relative
            path.parent.mkdir(parents=True)
            original = b'fun x() = "plain-http-send"\n'
            path.write_bytes(original)
            saved = benchmark.apply_probe_edit(root, relative)
            self.assertEqual(saved, original)
            self.assertIn(benchmark.PROBE_NEW.encode(), path.read_bytes())
            self.assertNotEqual(digest(path.read_bytes()), digest(original))
            benchmark.restore_probe_edit(root, saved, relative)
            self.assertEqual(path.read_bytes(), original)

    def test_probe_edit_requires_one_unique_target(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            relative = Path("PlainHttp.kt")
            path = root / relative
            path.write_text("nothing here")
            with self.assertRaises(benchmark.BenchmarkError):
                benchmark.apply_probe_edit(root, relative)
            path.write_text('"plain-http-send" and "plain-http-send"')
            with self.assertRaises(benchmark.BenchmarkError):
                benchmark.apply_probe_edit(root, relative)
            path.write_text('"plain-http-send-comparison-probe"')
            with self.assertRaises(benchmark.BenchmarkError):
                benchmark.apply_probe_edit(root, relative)

    def test_pinned_assets_are_verified_by_hash(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            assets = root / "app/src/foliate/assets"
            assets.mkdir(parents=True)
            (assets / "index.html").write_text("<html>")
            manifest = {
                "revision": benchmark.PINNED_ASSETS_REVISION,
                "files": {"index.html": {"sha256": digest(b"<html>")}},
            }
            (assets / "UPSTREAM.json").write_text(json.dumps(manifest))
            result = benchmark.check_assets(root)
            self.assertTrue(result["verified"])
            self.assertEqual(result["revision"], benchmark.PINNED_ASSETS_REVISION)
            self.assertEqual(result["files"], 1)

            manifest["revision"] = "0" * 40
            (assets / "UPSTREAM.json").write_text(json.dumps(manifest))
            with self.assertRaises(benchmark.BenchmarkError):
                benchmark.check_assets(root)

            manifest["revision"] = benchmark.PINNED_ASSETS_REVISION
            manifest["files"]["index.html"]["sha256"] = "0" * 64
            (assets / "UPSTREAM.json").write_text(json.dumps(manifest))
            with self.assertRaises(benchmark.BenchmarkError):
                benchmark.check_assets(root)

    def test_parse_tasks_and_native_evidence(self):
        log = (
            "> Task :engine:configureCMakeDebug[arm64-v8a]\n"
            "> Task :engine:buildCMakeDebug[arm64-v8a]\n"
            "> Task :engine:configureCMakeDebug[x86_64] UP-TO-DATE\n"
            "> Task :app:compileFdroidDebugKotlin\n"
            "> Task :app:packageFdroidDebug FROM-CACHE\n"
        )
        tasks = benchmark.parse_tasks(log)
        summary = benchmark.task_summary(tasks)
        self.assertEqual(
            summary["native_executed"],
            [":engine:configureCMakeDebug[arm64-v8a]", ":engine:buildCMakeDebug[arm64-v8a]"],
        )
        self.assertEqual(summary["native_up_to_date"], [":engine:configureCMakeDebug[x86_64]"])
        self.assertEqual(
            summary["native_configure_executed"],
            [":engine:configureCMakeDebug[arm64-v8a]"],
        )
        self.assertEqual(
            summary["native_configure_up_to_date"],
            [":engine:configureCMakeDebug[x86_64]"],
        )
        self.assertEqual(
            summary["native_build_executed"],
            [":engine:buildCMakeDebug[arm64-v8a]"],
        )
        self.assertEqual(summary["native_build_executed_abis"], ["arm64-v8a"])
        self.assertTrue(benchmark.compile_kotlin_executed(tasks))

    def test_parse_tasks_deduplicates_and_separates_configure_from_build(self):
        log = (
            "> Task :engine:configureCMakeDebug[arm64-v8a]\n"
            "> Task :engine:buildCMakeDebug[arm64-v8a]\n"
            "C/C++: warning\n"
            "> Task :engine:buildCMakeDebug[arm64-v8a]\n"
            "> Task :engine:configureCMakeDebug[x86_64] UP-TO-DATE\n"
            "> Task :engine:buildCMakeDebug[x86_64]\n"
            "> Task :engine:buildCMakeDebug[x86_64]\n"
            "> Task :app:compileFdroidDebugKotlin\n"
        )
        tasks = benchmark.parse_tasks(log)
        self.assertEqual(
            [(task["task"], task["state"]) for task in tasks],
            [
                (":engine:configureCMakeDebug[arm64-v8a]", "EXECUTED"),
                (":engine:buildCMakeDebug[arm64-v8a]", "EXECUTED"),
                (":engine:configureCMakeDebug[x86_64]", "UP-TO-DATE"),
                (":engine:buildCMakeDebug[x86_64]", "EXECUTED"),
                (":app:compileFdroidDebugKotlin", "EXECUTED"),
            ],
        )
        summary = benchmark.task_summary(tasks)
        self.assertEqual(
            summary["native_configure_executed"],
            [":engine:configureCMakeDebug[arm64-v8a]"],
        )
        self.assertEqual(
            summary["native_configure_up_to_date"],
            [":engine:configureCMakeDebug[x86_64]"],
        )
        self.assertEqual(
            summary["native_build_executed"],
            [
                ":engine:buildCMakeDebug[arm64-v8a]",
                ":engine:buildCMakeDebug[x86_64]",
            ],
        )
        self.assertEqual(summary["native_build_executed_abis"], ["arm64-v8a", "x86_64"])
        self.assertEqual(summary["native_build_up_to_date"], [])


class ComparisonRunTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.base = Path(self.tmp.name)
        self.root = self.base / "repo"
        self.out = self.base / "comparison"
        self.gradle_home = self.base / "gradle-home"
        self.make_repo()

    def make_repo(self):
        source = self.root / benchmark.PROBE_FILE
        source.parent.mkdir(parents=True)
        source.write_text(
            'package org.evsyukov.perigee\n'
            'internal fun isPlainHttp(address: String): Boolean =\n'
            '    address.trim().startsWith("http://", ignoreCase = true)\n'
            'internal const val TAG = "plain-http-send"\n'
        )
        assets = self.root / "app/src/foliate/assets"
        assets.mkdir(parents=True)
        (assets / "index.html").write_text("<html></html>")
        manifest = {
            "revision": benchmark.PINNED_ASSETS_REVISION,
            "files": {"index.html": {"sha256": digest(b"<html></html>")}},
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
        entries = [
            {
                "path": f"lib/{abi}/libperigee_engine.so",
                "abi": abi,
                "uncompressed_bytes": 100,
                "compressed_bytes": 80,
                "sha256": "a" * 64,
            }
            for abi in abis
        ]
        spec = benchmark.VARIANTS[variant]
        return {
            "apk": Path(apk_path).name,
            "bytes": len(data),
            "sha256": sha,
            "size": {"bytes": len(data), "sha256": sha, "breakdown": {"Total": len(data)}},
            "application_id": spec["application_id"],
            "label": spec["label"],
            "debuggable": True,
            "signed": True,
            "debug_signed": True,
            "signer_dn": "CN=Android Debug, O=Android, C=US",
            "abis": sorted(abis),
            "expected_abis": list(abis),
            "native_present": True,
            "native_engine_entries": entries,
            "native_libraries": {entry["abi"]: entry for entry in entries},
        }

    def make_runner(self, calls):
        def runner(command, cwd, env, log_path):
            variant = "trial" if "-PperigeeFoliate=true" in command else "control"
            source_path = Path(cwd) / benchmark.PROBE_FILE
            source = source_path.read_text()
            if benchmark.PROBE_NEW in source:
                phase = "incremental"
            elif "--offline" in command:
                phase = "cold"
            else:
                phase = "prewarm"
            calls.append((phase, variant, list(command)))
            if phase in ("prewarm", "cold"):
                native_tasks = (
                    "> Task :engine:configureCMakeDebug[arm64-v8a]\n"
                    "> Task :engine:buildCMakeDebug[arm64-v8a]\n"
                    "> Task :engine:configureCMakeDebug[x86_64]\n"
                    "> Task :engine:buildCMakeDebug[x86_64]\n"
                )
            else:
                native_tasks = (
                    "> Task :engine:configureCMakeDebug[arm64-v8a] UP-TO-DATE\n"
                    "> Task :engine:configureCMakeDebug[x86_64] UP-TO-DATE\n"
                )
            log_path.write_text(
                "$ " + " ".join(command) + "\n"
                + native_tasks
                + "> Task :app:compileFdroidDebugKotlin\n"
                + "> Task :app:packageFdroidDebug\n"
            )
            apk = Path(cwd) / benchmark.DEFAULT_APK
            apk.parent.mkdir(parents=True, exist_ok=True)
            apk.write_text(f"{variant}:{source}")
            if phase in ("prewarm", "cold"):
                for abi in ("arm64-v8a", "x86_64"):
                    native = Path(cwd) / f"engine/build/{abi}/libperigee_engine.so"
                    native.parent.mkdir(parents=True, exist_ok=True)
                    native.write_bytes(b"elf")
            seconds = {"prewarm": 9.0, "cold": 10.0 if variant == "control" else 12.0, "incremental": 2.0}.get(phase, 1.0)
            if phase == "incremental" and variant == "trial":
                seconds = 2.5
            return {"returncode": 0, "seconds": seconds}

        return runner

    def phase_for(self, command, cwd):
        source = (Path(cwd) / benchmark.PROBE_FILE).read_text()
        if benchmark.PROBE_NEW in source:
            return "incremental"
        return "cold" if "--offline" in command else "prewarm"

    def run_runner(self, runner, env=None):
        return benchmark.run_comparison(
            self.root,
            self.out,
            gradlew="./gradlew",
            abis=["arm64-v8a", "x86_64"],
            repeats=2,
            runner=runner,
            measure_fn=self.fake_measure,
            env=env or {"GRADLE_USER_HOME": str(self.gradle_home)},
            prewarm=True,
        )

    def test_preserves_existing_output(self):
        saved = self.out / "apks" / "existing.apk"
        saved.parent.mkdir(parents=True, exist_ok=True)
        saved.write_bytes(b"keep")
        with self.assertRaises(benchmark.BenchmarkError):
            benchmark.run_comparison(self.root, self.out, gradlew="./gradlew",
                abis=["arm64-v8a", "x86_64"], repeats=2, runner=self.make_runner([]),
                measure_fn=self.fake_measure, env={"GRADLE_USER_HOME": str(self.gradle_home)})
        self.assertEqual(saved.read_bytes(), b"keep")

    def test_full_matched_matrix_alternates_and_restores_source(self):
        calls = []
        env = {"GRADLE_USER_HOME": str(self.gradle_home)}
        results = benchmark.run_comparison(
            self.root,
            self.out,
            gradlew="./gradlew",
            abis=["arm64-v8a", "x86_64"],
            repeats=2,
            runner=self.make_runner(calls),
            measure_fn=self.fake_measure,
            env=env,
            prewarm=True,
        )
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
        self.assertEqual(phases[:4], [(1, "control", "cold"), (1, "control", "incremental"), (1, "trial", "cold"), (1, "trial", "incremental")])
        self.assertEqual(phases[4:], [(2, "trial", "cold"), (2, "trial", "incremental"), (2, "control", "cold"), (2, "control", "incremental")])
        self.assertEqual(results["config"]["order"], [["control", "trial"], ["trial", "control"]])

        original = (self.root / benchmark.PROBE_FILE).read_text()
        self.assertNotIn(benchmark.PROBE_NEW, original)
        self.assertIn(benchmark.PROBE_OLD, original)
        for phase, variant, command in calls:
            self.assertIn("-PperigeeAbis=arm64-v8a,x86_64", command)
            if phase == "prewarm":
                self.assertNotIn("--offline", command)
            else:
                self.assertIn("--offline", command)
                self.assertIn("--no-build-cache", command)
                self.assertIn("--no-configuration-cache", command)
            if variant == "trial":
                self.assertIn("-PperigeeFoliate=true", command)
            else:
                self.assertNotIn("-PperigeeFoliate=true", command)
        control_cold = next(
            command for phase, variant, command in calls if phase == "cold" and variant == "control"
        )
        trial_cold = next(
            command for phase, variant, command in calls if phase == "cold" and variant == "trial"
        )
        self.assertEqual(trial_cold, control_cold + ["-PperigeeFoliate=true"])

        self.assertTrue(results["assets"]["verified"])
        self.assertEqual(len(results["warm_dependencies"]["engine_deps"]["files"]), 1)
        self.assertEqual(results["prewarm"]["cleaned_after"], sorted(results["prewarm"]["cleaned_after"]))
        self.assertTrue((self.root / "engine/.deps/zstd-1.5.7.tar.gz").is_file())
        for run in results["runs"]:
            self.assertEqual(run["log"].split("/")[0], "logs")
            self.assertTrue((self.out / "measurements" / run["log"]).is_file())
        self.assertTrue(all(run["measurement"]["native_present"] for run in results["runs"]))
        incremental = [run for run in results["runs"] if run["phase"] == "incremental"]
        self.assertTrue(all(run["compile_kotlin_executed"] for run in incremental))
        self.assertTrue(all(run["apk_changed_from_cold"] for run in incremental))
        self.assertTrue(all(run["probe_edit"]["restored"] for run in incremental))
        self.assertTrue(all(run.get("native_cold_compilation") is False for run in incremental))
        self.assertTrue(all(run["tasks"]["native_build_executed"] == [] for run in incremental))
        self.assertTrue(all(run["probe_edit"]["sha256_before"] != run["probe_edit"]["sha256_after"] for run in incremental))
        self.assertTrue(all(run["probe_edit"]["restored_sha256"] == run["probe_edit"]["sha256_before"] for run in incremental))
        cold = [run for run in results["runs"] if run["phase"] == "cold"]
        self.assertTrue(all(run["warm_dependencies_intact"] for run in cold))
        self.assertTrue(all(run["native_cold_compilation"] for run in cold))
        self.assertTrue(all(run["native_build_files"] for run in cold))
        self.assertTrue(
            all(
                run["native_cold_evidence"]["fresh_native_outputs_by_abi"][abi]
                for run in cold
                for abi in ("arm64-v8a", "x86_64")
            )
        )

        apks = self.out / "apks"
        control_apk = apks / "control-debug-NOT-FOR-INSTALL.apk"
        trial_apk = apks / "trial-debug.apk"
        self.assertTrue(control_apk.is_file())
        self.assertTrue(trial_apk.is_file())
        self.assertIn("NOT FOR INSTALL", (apks / "control-debug-NOT-FOR-INSTALL.txt").read_text())
        self.assertIn("NOT FOR INSTALL", (apks / "README.txt").read_text())
        self.assertEqual(
            (apks / "control-debug-NOT-FOR-INSTALL.apk.sha256").read_text(),
            f"{digest(control_apk.read_bytes())}  control-debug-NOT-FOR-INSTALL.apk\n",
        )
        self.assertEqual(
            (apks / "trial-debug.apk.sha256").read_text(),
            f"{digest(trial_apk.read_bytes())}  trial-debug.apk\n",
        )
        self.assertEqual(results["apk_artifacts"]["control"]["install_note"], "CONTROL — NOT FOR INSTALL")

        saved = json.loads((self.out / "measurements/results.json").read_text())
        self.assertEqual(saved["config"]["abis"], ["arm64-v8a", "x86_64"])
        summary = (self.out / "measurements/summary.md").read_text()
        self.assertIn("Matched Foliate build comparison", summary)
        self.assertIn("Native code still built in every clean build: **yes**", summary)
        self.assertIn("CMake configure tasks executed in clean builds", summary)
        self.assertIn("CMake build tasks executed in clean builds", summary)
        self.assertIn("per-ABI `buildCMake`", summary)
        self.assertIn("not a cold native build", summary)
        self.assertIn("CONTROL, NOT FOR INSTALL", summary)
        self.assertIn("warm", summary.lower())

    def test_incremental_report_uses_actual_native_and_restoration_evidence(self):
        def runner(command, cwd, env, log_path):
            phase = self.phase_for(command, cwd)
            result = self.make_runner([])(command, cwd, env, log_path)
            if phase == "incremental":
                text = log_path.read_text()
                text = text.replace(
                    "> Task :engine:configureCMakeDebug[x86_64] UP-TO-DATE\n",
                    "> Task :engine:configureCMakeDebug[x86_64] UP-TO-DATE\n"
                    "> Task :engine:buildCMakeDebug[x86_64]\n",
                )
                log_path.write_text(text)
            return result

        results = benchmark.run_comparison(
            self.root,
            self.out,
            gradlew="./gradlew",
            abis=["arm64-v8a", "x86_64"],
            repeats=1,
            runner=runner,
            measure_fn=self.fake_measure,
            env={"GRADLE_USER_HOME": str(self.gradle_home)},
            prewarm=True,
        )
        incremental = [run for run in results["runs"] if run["phase"] == "incremental"]
        self.assertEqual(len(incremental), 2)
        for run in incremental:
            self.assertEqual(
                run["tasks"]["native_build_executed"],
                [":engine:buildCMakeDebug[x86_64]"],
            )
            self.assertIs(run["native_cold_compilation"], False)
        summary = (self.out / "measurements/summary.md").read_text()
        self.assertIn("native `buildCMake` executed ABIs: x86_64", summary)
        self.assertIn("probe edit restored: yes", summary)
        self.assertIn("not a cold native build", summary)

    def test_production_key_stops_before_any_build(self):
        calls = []
        with self.assertRaises(benchmark.BenchmarkError):
            benchmark.run_comparison(
                self.root,
                self.out,
                gradlew="./gradlew",
                abis=["arm64-v8a", "x86_64"],
                repeats=2,
                runner=self.make_runner(calls),
                measure_fn=self.fake_measure,
                env={"PERIGEE_RELEASE_KEYSTORE": "/secret"},
                prewarm=True,
            )
        self.assertEqual(calls, [])
        self.assertFalse(self.out.exists())

    def test_rejects_symlinked_output_and_symlinked_output_parent(self):
        for name, make_out in (
            ("output-itself", lambda link, target: link),
            ("output-parent", lambda link, target: link / "comparison"),
        ):
            with self.subTest(name):
                target = self.base / f"target-{name}"
                target.mkdir()
                link = self.base / f"link-{name}"
                try:
                    link.symlink_to(target, target_is_directory=True)
                except OSError:
                    self.skipTest("symlinks unavailable")
                if self.out.exists():
                    import shutil

                    shutil.rmtree(self.out)
                calls = []
                with self.assertRaises(benchmark.BenchmarkError):
                    benchmark.run_comparison(
                        self.root,
                        make_out(link, target),
                        gradlew="./gradlew",
                        abis=["arm64-v8a", "x86_64"],
                        repeats=2,
                        runner=self.make_runner(calls),
                        measure_fn=self.fake_measure,
                        env={"GRADLE_USER_HOME": str(self.gradle_home)},
                        prewarm=True,
                    )
                self.assertEqual(calls, [])
                self.assertEqual(list(target.iterdir()), [])

    def test_cold_requires_build_cmake_executed_for_every_abi(self):
        def runner(command, cwd, env, log_path):
            phase = self.phase_for(command, cwd)
            result = self.make_runner([])(command, cwd, env, log_path)
            if phase == "cold":
                text = log_path.read_text()
                log_path.write_text(text.replace("> Task :engine:buildCMakeDebug[x86_64]\n", ""))
            return result

        with self.assertRaises(benchmark.BenchmarkError) as error:
            self.run_runner(runner)
        self.assertIn("buildCMake", str(error.exception))
        self.assertIn("x86_64", str(error.exception))
        saved = json.loads((self.out / "measurements/results.json").read_text())
        self.assertIn("x86_64", saved["error"])

    def test_cold_rejects_missing_native_output_for_an_abi(self):
        def runner(command, cwd, env, log_path):
            phase = self.phase_for(command, cwd)
            result = self.make_runner([])(command, cwd, env, log_path)
            if phase == "cold":
                (Path(cwd) / "engine/build/x86_64/libperigee_engine.so").unlink()
            return result

        with self.assertRaises(benchmark.BenchmarkError) as error:
            self.run_runner(runner)
        self.assertIn("fresh", str(error.exception))
        self.assertIn("x86_64", str(error.exception))

    def test_cold_rejects_stale_native_outputs(self):
        def runner(command, cwd, env, log_path):
            phase = self.phase_for(command, cwd)
            result = self.make_runner([])(command, cwd, env, log_path)
            if phase == "cold":
                for abi in ("arm64-v8a", "x86_64"):
                    path = Path(cwd) / f"engine/build/{abi}/libperigee_engine.so"
                    os.utime(path, (1000, 1000))
            return result

        with self.assertRaises(benchmark.BenchmarkError) as error:
            self.run_runner(runner)
        self.assertIn("fresh", str(error.exception))


class WorkflowTest(unittest.TestCase):
    def setUp(self):
        self.workflow_path = REPO / ".github/workflows/foliate-comparison.yml"
        self.text = self.workflow_path.read_text(encoding="utf-8")

    def test_triggers_on_branch_with_comparison_paths_filter(self):
        self.assertIn("branches: [hermes/337]", self.text)
        self.assertIn("- .github/workflows/foliate-comparison.yml", self.text)
        self.assertIn("- docs/research/integrated-foliate/comparison/**", self.text)
        self.assertRegex(self.text, r"on:\s*\n\s+push:")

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

    def test_pinned_assets_self_tests_and_debug_abis(self):
        self.assertIn("python3 tools/foliate/fetch.py --check", self.text)
        self.assertNotIn("python3 tools/foliate/fetch.py &&", self.text)
        self.assertNotIn("tools/foliate/fetch.py\n", self.text)
        self.assertIn(
            "python3 -m unittest discover -s docs/research/integrated-foliate/comparison -p 'test_*.py'",
            self.text,
        )
        self.assertIn("ABIS: arm64-v8a,x86_64", self.text)
        self.assertIn("REPEATS: \"2\"", self.text)
        self.assertIn("benchmark.py", self.text)
        self.assertIn("--repeats \"$REPEATS\"", self.text)

    def test_uploads_measurements_and_both_apks_only(self):
        self.assertIn("name: foliate-comparison-measurements", self.text)
        self.assertIn("path: ${{ runner.temp }}/comparison/measurements", self.text)
        self.assertIn("name: foliate-comparison-apks", self.text)
        self.assertIn("path: ${{ runner.temp }}/comparison/apks", self.text)
        self.assertIn("if-no-files-found: warn", self.text)
        self.assertIn("if-no-files-found: error", self.text)


if __name__ == "__main__":
    unittest.main()
