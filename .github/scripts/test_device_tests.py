"""Tests of device_tests.py: python3 -m unittest discover -s .github/scripts"""

import io
import json
import os
import sys
import tempfile
import textwrap
import unittest
import xml.etree.ElementTree as ElementTree
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
import device_tests  # noqa: E402

# Stands in for Gradle: on each run takes the next of the given outcomes, writes
# its results where the Android Gradle plugin would and exits as Gradle would.
FAKE_GRADLE = textwrap.dedent(
    """
    import json, sys
    from pathlib import Path
    root = Path(sys.argv[1])
    runs = root / "runs"
    n = int(runs.read_text()) if runs.exists() else 0
    runs.write_text(str(n + 1))
    outcomes = json.loads(sys.argv[2])
    failed = outcomes[min(n, len(outcomes) - 1)]
    if failed is None:
        sys.exit(1)  # the build itself failed: no results
    results = root / "app/build/outputs/androidTest-results/connected"
    results.mkdir(parents=True, exist_ok=True)
    cases = "".join(
        f'<testcase name="{t.split(".")[1]}" classname="org.example.{t.split(".")[0]}">'
        + ("<failure>it failed</failure>" if t in failed else "") + "</testcase>"
        for t in ["ReaderScreenTest.menu", "ReaderScreenTest.pages", "OpdsScreenTest.password"]
    )
    (results / "TEST-device.xml").write_text(f"<testsuites><testsuite>{cases}</testsuite></testsuites>")
    sys.exit(1 if failed else 0)
    """
)

ANR_FOCUS = "mCurrentFocus=Window{f981ea7 u0 Application Not Responding: com.google.android.apps.nexuslauncher}"
RECOVERED_FOCUS = (
    "mCurrentFocus=Window{7c3d5e u0 "
    "com.google.android.apps.nexuslauncher/com.android.launcher3.uioverrides.QuickstepLauncher}"
)
FORCE_STOP = [
    "-s",
    "emulator-5554",
    "shell",
    "am",
    "force-stop",
    "--user",
    "current",
    "com.google.android.apps.nexuslauncher",
]

# Stands in for adb on the emulator: reports the launcher ANR holding the input
# focus until `am force-stop` is called for it, then a distinct healthy focus.
FAKE_ADB = textwrap.dedent(
    """
    import json, os, sys
    from pathlib import Path
    root = Path(os.environ["PERIGEE_FAKE_ROOT"])
    args = sys.argv[1:]
    with (root / "adb-calls.jsonl").open("a", encoding="utf-8") as log:
        log.write(json.dumps(args) + "\\n")
    state_path = root / "adb-state.json"
    state = json.loads(state_path.read_text()) if state_path.exists() else {
        "focus": "mCurrentFocus=Window{f981ea7 u0 Application Not Responding: com.google.android.apps.nexuslauncher}",
        "queries": [],
        "forced": 0,
    }
    if args == [
        "-s", "emulator-5554", "shell", "am", "force-stop", "--user", "current",
        "com.google.android.apps.nexuslauncher",
    ]:
        state["focus_before_recovery"] = state["focus"]
        state["focus"] = (
            "mCurrentFocus=Window{7c3d5e u0 "
            "com.google.android.apps.nexuslauncher/com.android.launcher3.uioverrides.QuickstepLauncher}"
        )
        state["forced"] += 1
        state_path.write_text(json.dumps(state), encoding="utf-8")
        (root / "launcher-recovered").write_text("yes", encoding="utf-8")
        sys.exit(0)
    if args[:2] == ["-s", "emulator-5554"] and "dumpsys" in args:
        state["queries"].append(state["focus"])
        state_path.write_text(json.dumps(state), encoding="utf-8")
        print(state["focus"])
        sys.exit(0)
    print(f"unexpected adb call: {args!r}", file=sys.stderr)
    sys.exit(2)
    """
)

# Stands in for Gradle: the first run writes a synthetic Back assertion failure
# and exits with a full failure code; later runs pass only once adb force-stopped
# the launcher.
FAKE_GRADLE_ANR = textwrap.dedent(
    """
    import os, sys
    from pathlib import Path
    root = Path(os.environ["PERIGEE_FAKE_ROOT"])
    runs = root / "gradle-runs"
    n = int(runs.read_text()) if runs.exists() else 0
    runs.write_text(str(n + 1))
    if n > 0 and (root / "launcher-recovered").exists():
        sys.exit(0)
    results = root / "app/build/outputs/androidTest-results/connected"
    results.mkdir(parents=True, exist_ok=True)
    cases = (
        '<testcase name="back" classname="org.example.SharedBooksTest">'
        "<failure>java.lang.AssertionError: synthetic Back assertion</failure></testcase>"
    )
    (results / "TEST-device.xml").write_text(f"<testsuites><testsuite>{cases}</testsuite></testsuites>")
    sys.exit(23)
    """
)


class DeviceTestsTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp())
        self.summary = self.root / "summary.md"
        self.enterContext(mock.patch.dict(os.environ, {
            "GITHUB_STEP_SUMMARY": str(self.summary),
            "PERIGEE_CI_EMULATOR_SERIAL": "",
            "ANDROID_SERIAL": "",
        }))

    def run_with(self, outcomes, attempts=3):
        out = io.StringIO()
        command = [sys.executable, "-c", FAKE_GRADLE, str(self.root), json.dumps(outcomes)]
        code = device_tests.run(command, attempts, self.root, out)
        runs = int((self.root / "runs").read_text())
        return code, runs, out.getvalue()

    def failed_in(self, report):
        fails = ElementTree.parse(report).iter("testcase")
        return {f"{c.get('classname').rsplit('.', 1)[-1]}.{c.get('name')}" for c in fails if c.find("failure") is not None}

    def test_passing_run_is_run_once_and_says_nothing(self):
        code, runs, out = self.run_with([[]])
        self.assertEqual((0, 1, ""), (code, runs, out))
        self.assertFalse(self.summary.exists())

    def test_test_that_fails_and_then_passes_is_named_and_the_run_passes(self):
        code, runs, out = self.run_with([["ReaderScreenTest.menu"], ["OpdsScreenTest.password"], []])
        self.assertEqual((0, 3), (code, runs))
        self.assertIn("::warning title=Flaky test::ReaderScreenTest.menu", out)
        self.assertIn("::warning title=Flaky test::OpdsScreenTest.password", out)
        text = self.summary.read_text()
        self.assertIn("failed and then passed", text)
        self.assertIn("`ReaderScreenTest.menu`", text)
        self.assertIn("`OpdsScreenTest.password`", text)

    def test_each_attempt_with_failed_tests_is_kept_and_a_passing_one_is_not(self):
        self.run_with([["ReaderScreenTest.menu"], ["OpdsScreenTest.password"], []])
        kept = self.root / device_tests.KEPT
        self.assertEqual(["attempt-1", "attempt-2"], sorted(p.name for p in kept.iterdir()))
        results = "app/build/outputs/androidTest-results/connected/TEST-device.xml"
        self.assertEqual({"ReaderScreenTest.menu"}, self.failed_in(kept / "attempt-1" / results))
        self.assertEqual({"OpdsScreenTest.password"}, self.failed_in(kept / "attempt-2" / results))

    def test_passing_run_keeps_nothing(self):
        self.run_with([[]])
        self.assertFalse((self.root / device_tests.KEPT).exists())

    def test_test_that_fails_every_time_fails_the_run_after_the_last_attempt(self):
        code, runs, out = self.run_with([["ReaderScreenTest.menu", "ReaderScreenTest.pages"], ["ReaderScreenTest.menu"]])
        self.assertEqual((1, 3), (code, runs))
        self.assertNotIn("::warning", out)
        text = self.summary.read_text()
        self.assertIn("failed on every attempt (3)", text)
        self.assertIn("`ReaderScreenTest.menu`", text.split("every attempt")[1])
        self.assertIn("`ReaderScreenTest.pages`", text.split("every attempt")[0])

    def test_failure_without_failed_tests_is_not_run_again(self):
        # Results an earlier run left behind are not taken for this one's.
        stale = self.root / "app/build/outputs/androidTest-results/connected/TEST-old.xml"
        stale.parent.mkdir(parents=True)
        stale.write_text('<testsuite><testcase name="old" classname="Old"><failure/></testcase></testsuite>')
        code, runs, out = self.run_with([None])
        self.assertEqual((1, 1, ""), (code, runs, out))

    def test_one_attempt_is_as_without_the_script(self):
        code, runs, _ = self.run_with([["ReaderScreenTest.menu"], []], attempts=1)
        self.assertEqual((1, 1), (code, runs))
        self.assertIn("### Tests that failed\n", self.summary.read_text())

    def test_launcher_anr_on_emulator_is_recovered_before_retrying(self):
        bin_dir = self.root / "bin"
        bin_dir.mkdir()
        adb = bin_dir / "adb"
        adb.write_text(f"#!{sys.executable}\n" + FAKE_ADB)
        adb.chmod(0o755)
        env = {
            "PATH": f"{bin_dir}{os.pathsep}{os.environ['PATH']}",
            "PERIGEE_CI_EMULATOR_SERIAL": "emulator-5554",
            "ANDROID_SERIAL": "emulator-5554",
            "PERIGEE_FAKE_ROOT": str(self.root),
        }
        out = io.StringIO()
        with mock.patch.dict(os.environ, env):
            code = device_tests.run([sys.executable, "-c", FAKE_GRADLE_ANR], 3, self.root, out)
        runs = int((self.root / "gradle-runs").read_text())
        calls = []
        if (self.root / "adb-calls.jsonl").exists():
            calls = [json.loads(line) for line in (self.root / "adb-calls.jsonl").read_text().splitlines()]
        force_stops = [call for call in calls if call == FORCE_STOP]
        kept = []
        if (self.root / device_tests.KEPT).exists():
            kept = sorted(p.name for p in (self.root / device_tests.KEPT).glob("attempt-*"))
        self.assertEqual(
            0,
            code,
            f"Gradle exit {code} after {runs} run(s); adb force-stops {len(force_stops)}; kept {kept}",
        )
        self.assertEqual(2, runs)
        self.assertEqual([FORCE_STOP], force_stops)
        state = json.loads((self.root / "adb-state.json").read_text())
        self.assertEqual([ANR_FOCUS, RECOVERED_FOCUS], state["queries"])
        self.assertEqual(ANR_FOCUS, state["focus_before_recovery"])
        self.assertEqual(RECOVERED_FOCUS, state["focus"])
        self.assertNotEqual(ANR_FOCUS, state["focus"])
        self.assertTrue(state["focus"].strip())
        results = "app/build/outputs/androidTest-results/connected/TEST-device.xml"
        kept_report = self.root / device_tests.KEPT / "attempt-1" / results
        self.assertEqual({"SharedBooksTest.back"}, self.failed_in(kept_report))
        self.assertIn("::warning title=Flaky test::SharedBooksTest.back", out.getvalue())
        self.assertIn("failed and then passed", self.summary.read_text())


    def test_malformed_focus_after_force_stop_is_not_recovery(self):
        with (mock.patch.dict(os.environ, {"PERIGEE_CI_EMULATOR_SERIAL": "emulator-5554", "ANDROID_SERIAL": "emulator-5554"}),
              mock.patch.object(device_tests, "emulator_shell", side_effect=[ANR_FOCUS, "", *["mCurrentFocus=Window{garbage}"] * 5]),
              mock.patch.object(device_tests.time, "sleep")):
            code, runs, out = self.run_with([["ReaderScreenTest.menu"], []])
        self.assertEqual((1, 1), (code, runs))
        self.assertIn("stopping retries", out)

    def test_unrelated_window_title_ending_in_launcher_anr_does_not_match(self):
        title = ANR_FOCUS.replace("u0 Application", "u0 Unrelated Application")
        with mock.patch.object(device_tests, "emulator_shell", side_effect=[title, "", RECOVERED_FOCUS]) as shell:
            self.assertEqual((True, False), device_tests.prepare_launcher_retry("emulator-5554", False, io.StringIO()))
        shell.assert_called_once_with("emulator-5554", "dumpsys", "window", "displays")

    def test_launcher_recovery_never_touches_a_different_emulator(self):
        with (mock.patch.dict(os.environ, {"PERIGEE_CI_EMULATOR_SERIAL": "emulator-5554", "ANDROID_SERIAL": "emulator-5556"}),
              mock.patch.object(device_tests, "emulator_shell", return_value=RECOVERED_FOCUS) as shell):
            code, runs, _ = self.run_with([["ReaderScreenTest.menu"], []])
        self.assertEqual((0, 2), (code, runs))
        shell.assert_not_called()

    def test_invalid_adb_bytes_do_not_replace_the_suite_exit_status(self):
        malformed = UnicodeDecodeError("utf-8", b"\xff", 0, 1, "invalid input")
        with (mock.patch.dict(os.environ, {"PERIGEE_CI_EMULATOR_SERIAL": "emulator-5554", "ANDROID_SERIAL": "emulator-5554"}),
              mock.patch.object(device_tests, "emulator_shell", side_effect=[ANR_FOCUS, malformed])):
            code, runs, out = self.run_with([["ReaderScreenTest.menu"], []])
        self.assertEqual((1, 1), (code, runs))
        self.assertIn("stopping retries", out)

    def test_unresolved_launcher_anr_keeps_failure_without_another_suite_attempt(self):
        with (mock.patch.dict(os.environ, {"PERIGEE_CI_EMULATOR_SERIAL": "emulator-5554", "ANDROID_SERIAL": "emulator-5554"}),
              mock.patch.object(device_tests, "emulator_shell", return_value=ANR_FOCUS) as shell,
              mock.patch.object(device_tests.time, "sleep")):
            code, runs, out = self.run_with([["ReaderScreenTest.menu"], []])
        self.assertEqual((1, 1), (code, runs))
        self.assertIn("stopping retries", out)
        self.assertIn(mock.call(*FORCE_STOP[1:2], *FORCE_STOP[3:]), shell.call_args_list)

    def test_anr_for_another_package_does_not_force_stop_any_app(self):
        other_focus = ANR_FOCUS.replace("com.google.android.apps.nexuslauncher", "org.evsyukov.perigee")
        with (mock.patch.dict(os.environ, {"PERIGEE_CI_EMULATOR_SERIAL": "emulator-5554", "ANDROID_SERIAL": "emulator-5554"}),
              mock.patch.object(device_tests, "emulator_shell", return_value=other_focus) as shell):
            code, runs, _ = self.run_with([["ReaderScreenTest.menu"], []])
        self.assertEqual((0, 2), (code, runs))
        shell.assert_called_once_with("emulator-5554", "dumpsys", "window", "displays")


if __name__ == "__main__":
    unittest.main()
