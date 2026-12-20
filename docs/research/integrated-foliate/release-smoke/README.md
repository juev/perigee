# Release smoke test — trial APK launcher, public EPUB import and opening

Focused smoke test for the **real installed, non-debuggable, minified** Foliate
trial APK on a fresh GitHub Actions API 36 x86_64 emulator. It does not build
the APK, run Gradle, connect an account, use a private book or take screenshots.
The parent workflow supplies the built APK and runs this script inside the
emulator job.

## Inputs and CLI

```sh
python3 tools/foliate/make_fixtures.py "$RUNNER_TEMP/fixtures"
python3 docs/research/integrated-foliate/release-smoke/release_smoke.py \
  --apk path/to/perigee-trial-release.apk \
  --epub "$RUNNER_TEMP/fixtures/trial.epub" \
  --out "$RUNNER_TEMP/release-smoke"
```

- `--apk`: signed release trial APK. Expected package
  `org.evsyukov.perigee.foliatetrial`, label `Perigee Foliate Trial`, launcher
  `org.evsyukov.perigee.MainActivity`, non-debuggable, minified/shrunk, Foliate
  trial manifest and assets. The current release trial build
  (`-PperigeeMeasureRelease=true -PperigeeFoliateRelease=true`) is engine-free
  and carries `-foliate-r8-<sha>` in its version name. If an APK contains native
  libraries, every library must also have an x86_64 copy; otherwise the script
  fails early asking the parent to build a separate x86_64 APK.
- `--epub`: the deterministic public synthetic fixture `trial.epub` generated
  by `tools/foliate/make_fixtures.py` (title `Perigee Trial Fixture`). The
  script reads the title from the OPF and expects the same title in the reader
  menu. No private book is accepted or inspected.
- `--out`: optional evidence directory. It receives `evidence.json`, key
  UIAutomator XML dumps and `failure.txt` on error. No images or screenshots are
  written.
- Optional: `--timeout SECONDS` (per UI wait, default 120), `--expect-title`,
  `--adb PATH`, `--serial SERIAL`.

Exit codes: `0` passed, `1` smoke check failed, `2` missing input/tool/usage.

## What is checked

1. **APK preflight (before touching the device)**
   - `zipfile`: `assets/index.html` and `assets/reader.js` present; no native
     library exists only for an ABI other than x86_64. Engine-free APK is valid.
   - `aapt2 dump badging`: exact package, label, launcher, not
     `application-debuggable`, version name is a Foliate build.
   - `apkanalyzer manifest print`: trial overlay really applied — no
     `INTERNET`, no `SignInRedirectActivity` / `oauth2-callback`, exported
     `MAIN`/`LAUNCHER` activity, provider authorities all under the trial
     package, `${package}.quote-files` present, application not debuggable.
   - `apkanalyzer dex packages --defined-only`: minification heuristic — at most
     100 defined `org.evsyukov.perigee.*` classes and no source-named
     `org.evsyukov.perigee.reader.TrialReaderKt`. (A release R8 build keeps only
     manifest components; the debug trial APK exposes thousands of app classes.)
   - `apksigner verify --print-certs`: signature verifies.
2. **Device preflight**
   - Refuses anything other than an **emulator** (QEMU/ranchu/goldfish) running
     API 36 with x86_64 CPU ABI.
   - Refuses an already-installed `org.evsyukov.perigee.foliatetrial`. The
     script never uninstalls, never clears app data and never uses `adb root`,
     `su` or `run-as`.
3. **Install and launcher**
   - `adb install -r` the supplied APK; verify via `pm path` and
     `dumpsys package` that it is installed, has no `DEBUGGABLE` flag and does
     not request `android.permission.INTERNET`.
   - Resolve the launcher with
     `cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p org.evsyukov.perigee.foliatetrial`
     and start it with `am start -W` using the launcher intent.
4. **Public import and opening**
   - Push `trial.epub` to `/sdcard/Download/trial.epub` (disposable emulator
     only), wake/unlock, wait for the empty library's `Open a book` button.
   - Tap it to open the app's real `ActivityResultContracts.OpenDocument()`
     picker (system DocumentsUI). Navigate the roots drawer to `Downloads` and
     tap `trial.epub`.
   - Wait for the trial package's `android.webkit.WebView`, then tap the page
     centre to open the existing reader menu. Require the menu controls
     `Search`, `Contents`, `Settings`, the title parsed from the EPUB
     (`Perigee Trial Fixture`) and a `N of N` position. The title comes from the
     foliate-js `window.trial.state()` via the Compose menu, proving the EPUB
     was validated, imported and opened by the trial reader rather than just
     copied.
   - Any known import/reader error text fails immediately.

## DocumentsUI regression

[First run](https://github.com/juev/perigee/actions/runs/50599708092): the
x86_64 R8 build without a crengine checkout, installation and launch succeeded.
The 120-second reader wait expired in Downloads. Replaying the archived
`picker-file.xml` showed that substring matching selected the clickable
`Preview the file trial.epub` icon over the non-clickable filename inside
the clickable tile. This was not an observed reader crash. Match the whole
filename or stem instead. A regression failed on the old selector; the new
one selected `android:id/title` on that dump and all 17 harness tests passed.
A fresh emulator run is required to establish opening.

[Second run](https://github.com/juev/perigee/actions/runs/50603324785):
Downloads was no longer the final screen. The 120 s timeout captured Android
SystemUI's first-use “Viewing full screen” notice. The harness now acknowledges
only the exact SystemUI title, explanatory text and “Got it” button, before
checking the WebView or its menu. Never reuse stale touch coordinates on a
foreign window. All 18 local checks passed, including the simulated first-use
flow and negative checks for unrelated prompts. This is not a device pass.

## Evidence

`evidence.json` records: APK path/sha256/bytes/version/launcher/kept-class
count/native ABIs/manifest authorities and permissions; EPUB
path/sha256/bytes/title; device API/release/ABI/QEMU; installed version and
flags; resolved launcher; picker package and file; reader title/position/controls;
UI dump names. UI dumps saved: `library.xml`, `picker-initial.xml`,
`picker-roots.xml`, `picker-downloads.xml`, `picker-file.xml`, `reader.xml`,
`reader-menu.xml`. They contain only the public fixture and fresh emulator UI.
On failure `failure.txt` records the failing check; no screenshot is taken.

## Self-checks

```sh
python3 -m unittest discover -s docs/research/integrated-foliate/release-smoke -v
```

The suite uses Python stdlib only: pure parsing/checks, synthetic APK/EPUB
fixtures, fake SDK tool runner and a fake UIAutomator `adb` emulator that walks
library -> DocumentsUI roots/downloads -> file -> WebView -> reader menu. It
also asserts no `run-as`/`uninstall`/`pm clear`/root command is issued and that
an existing trial package is refused rather than modified.

Local inspection on this branch (no emulator attached, no APK built here):
the 16 self-checks pass; `preflight_apk` rejects the earlier debug trial APK
for `application-debuggable` and the ordinary rc3 release APK for missing
Foliate assets. The real emulator run belongs to the parent workflow.

## Assumptions and limits

- Fresh GitHub Actions `google_apis` API 36 x86_64 emulator, English
  DocumentsUI labels (`Recent`, `Show roots`, `Downloads`, `Open a book`).
- Fresh emulator has empty trial library and no installed trial package.
- Verifies installation, launcher, import and that the reader opened the first
  page; it does not measure sustained reading, fonts, pagination or physical
  device behavior.
- If DocumentsUI differs, the failure includes the last UI labels and XML dumps
  for the parent to adjust the navigation or use a minimal test helper.
