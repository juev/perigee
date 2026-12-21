# Release smoke test — trial APK launcher, public EPUB import and opening

Focused smoke test for the **real installed, non-debuggable, minified** Foliate
trial APK on a fresh disposable emulator. It does not build the APK, run Gradle,
connect an account, use a private book or take screenshots. The parent workflow
supplies the built APK and runs this script inside the emulator job.

## Inputs and CLI

```sh
python3 tools/foliate/make_fixtures.py "$RUNNER_TEMP/fixtures"
python3 docs/research/integrated-foliate/formats/make_fixtures.py \
  "$RUNNER_TEMP/fidelity" --fidelity
python3 docs/research/integrated-foliate/release-smoke/release_smoke.py \
  --apk path/to/perigee-trial-release.apk \
  --epub "$RUNNER_TEMP/fixtures/trial.epub" \
  --fixed-epub "$RUNNER_TEMP/fidelity/fixed.epub" \
  --reflowable-epub "$RUNNER_TEMP/fidelity/reflowable.epub" \
  --offline \
  --out "$RUNNER_TEMP/release-smoke"
```

- `--apk`: signed release trial APK. Expected package
  `org.evsyukov.perigee.foliatetrial`, label `Perigee Foliate Trial`, launcher
  `org.evsyukov.perigee.MainActivity`, non-debuggable, minified/shrunk, Foliate
  trial manifest and assets. The current release trial build
  (`-PperigeeMeasureRelease=true -PperigeeFoliateRelease=true`) is engine-free
  and carries `-foliate-r8-<sha>` in its version name. Every required Foliate
  asset, including the host entry points `index.html`, `reader.js`,
  `features.js`, `notes.js` and `fixed-layout.js`, must be present;
  `UPSTREAM.json` must be readable and every listed module must match its
  SHA-256. If an APK contains
  native libraries, every library must also have a copy for the emulator's CPU
  ABI; otherwise the script fails early asking the parent to build a separate
  APK for that ABI.
- `--epub`: the deterministic public synthetic fixture `trial.epub` generated
  by `tools/foliate/make_fixtures.py` (title `Perigee Trial Fixture`). This
  keeps the existing reflowable smoke. The script reads the title from the OPF
  and expects the same title in the reader menu. No private book is accepted or
  inspected.
- `--fixed-epub`, `--reflowable-epub`: optional pair from the formats generator
  `--fidelity` (titles `The Paper Atlas (fixed)` and `The Paper Atlas
  (reflowable)`). Both must be supplied together. They exercise fixed-layout
  and reflowable EPUB rendering in one install.
- `--offline`: enable airplane mode and disable Wi-Fi and mobile data on the
  disposable emulator, then require `airplane_mode_on=1`. This is meant only for
  a disposable test emulator.
- `--out`: optional evidence directory. It receives `evidence.json`, key
  UIAutomator XML dumps and `failure.txt` on error. No images or screenshots are
  written.
- Optional: `--timeout SECONDS` (per UI wait, default 120), `--expect-title`,
  `--adb PATH`, `--serial SERIAL`.

Exit codes: `0` passed, `1` smoke check failed, `2` missing input/tool/usage.

## What is checked

1. **APK preflight (before touching the device)**
   - `zipfile`: all tracked Foliate assets are present, including
     `fixed-layout.js`, `search.js`, `paginator.js`, `vendor/zip.js`, licenses
     and `UPSTREAM.json`; every manifest module matches its recorded SHA-256;
     no native library exists without a copy for the emulator ABI. Engine-free
     APK is valid.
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
     API 36 with `x86_64` or `arm64-v8a` as the active CPU ABI.
   - Refuses an already-installed `org.evsyukov.perigee.foliatetrial`. The
     script never uninstalls, never clears app data and never uses `adb root`,
     `su` or `run-as`. With `--offline` it changes only network state on the
     disposable emulator; the fidelity flow changes system rotation and
     force-stops the trial package for the restart check.
3. **Install and launcher**
   - `adb install -r` the supplied APK; verify via `pm path` and
     `dumpsys package` that it is installed, has no `DEBUGGABLE` flag and does
     not request `android.permission.INTERNET`.
   - Resolve the launcher with
     `cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p org.evsyukov.perigee.foliatetrial`
     and start it with `am start -W` using the launcher intent.
4. **Public import and opening (existing reflowable smoke)**
   - Push `trial.epub` to `/sdcard/Download/trial.epub` (disposable emulator
     only), wake/unlock, wait for the empty library's `Open a book` button.
   - Tap it to open the app's real `ActivityResultContracts.OpenDocument()`
     picker (system DocumentsUI). Navigate the roots drawer to `Downloads` and
     tap `trial.epub`.
   - Wait for the trial package's `android.webkit.WebView`, then tap the page
     centre to open the existing reader menu. Require the menu controls
     `Search`, `Contents`, `Settings`, the title parsed from the EPUB
     (`Perigee Trial Fixture`) and a `N of N` position.
   - Any known import/reader error text fails immediately.
5. **Fidelity pair (fixed-layout and reflowable)**
   - For each optional fidelity EPUB: push it, open the library's `Open a book`
     or `More -> Open a book` control, pick the file in DocumentsUI, wait for
     the reader WebView and verify the reader menu title.
   - Close the menu, require `Harbour chapter` and the `Visit the hill`
     accessibility node, tap the internal link and require `Permanent hill
     marker.`.
   - Rotate the disposable emulator to landscape and back to portrait; require
     `Permanent hill marker.` at each orientation. The reader locks its own
     orientation while a book is open, so the harness enables WindowManager's
     user rotation (`fixed-to-user-rotation enabled`,
     `set-ignore-orientation-request true`, `wm user-rotation lock 1/0`) only
     on the disposable emulator before checking the display rotation attribute.
   - Force-stop the trial package, relaunch the launcher and require the same
     marker after the app restores its last book and saved CFI.
   - These checks are text and accessibility-tree checks, not pixel rendering
     or a physical-phone measurement.

## Local ARM emulator run (this checkout)

The release smoke was also run locally on a fresh disposable API 36
`google_apis` arm64-v8a emulator (`foliate_smoke_r7_final` in a temporary
`ANDROID_AVD_HOME`; not an existing AVD or the connected phone), with the
signed engine-free ARM release APK 6,671,217 bytes, SHA-256
`dfbd28053c0e4bae9fb4641778c262e295067916476cd03e45bfef3417e70b2c`
(version `0.8.0-rc6-foliate-r8-local`, 9 kept app classes, native
`arm64-v8a,armeabi-v7a`). It used
`--epub trial.epub --fixed-epub fidelity/fixed.epub --reflowable-epub
fidelity/reflowable.epub --offline --serial emulator-5564`, with Android 16
and `airplane_mode_on=1`. The existing trial smoke passed, and both fidelity
books passed import, first open (`Harbour chapter`), `Visit the hill` ->
`Permanent hill marker.`, landscape/portrait rotation and force-stop/restart
restoration. The evidence had 32 UI dumps and `evidence.json` at
`/private/var/folders/4d/_yw9m1pj45b5mgyd9sz522pr0000gp/T/foliate-smoke-r7-final/evidence`;
the task-owned emulator was stopped afterwards (`adb devices` empty, no
`qemu-system` process).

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
UI dump names. With `--offline` it records `airplane_mode_on`, Wi-Fi and mobile
data state. With the fidelity pair it adds per-book `initial`, `link`,
`rotation` (landscape/portrait) and `restart` text evidence. UI dumps contain
only the public fixtures and fresh emulator UI. On failure `failure.txt`
records the failing check; no screenshot is taken.

## Self-checks

```sh
python3 -m unittest discover -s docs/research/integrated-foliate/release-smoke -v
```

The suite uses Python stdlib only: pure parsing/checks, synthetic APK/EPUB
fixtures, fake SDK tool runner and fake UIAutomator `adb` emulators for the
trial flow, offline mode and the fixed/reflowable fidelity pair. It also
asserts no `run-as`/`uninstall`/`pm clear`/root command is issued and that an
existing trial package is refused rather than modified.

## Assumptions and limits

- Fresh GitHub Actions `google_apis` API 36 x86_64 emulator (or a disposable
  arm64 emulator on an ARM host), English DocumentsUI labels (`Recent`,
  `Show roots`, `Downloads`, `Open a book`).
- Fresh emulator has empty trial library and no installed trial package.
- Offline mode and rotation are only for the disposable emulator and are not a
  phone or production-device procedure.
- Fidelity checks depend on WebView exposing book text and links in the
  accessibility tree; they verify import, first open, internal link, rotation
  and process restart, not pixel fidelity, sustained reading, fonts, pagination
  or physical device behavior.
- If DocumentsUI differs, the failure includes the last UI labels and XML dumps
  for the parent to adjust the navigation or use a minimal test helper.
