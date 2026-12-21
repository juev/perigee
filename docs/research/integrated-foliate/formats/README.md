# Formats and import safety — Foliate trial (#337, stage 3)

## Fixed-layout and reflowable EPUB check (S1)

### Current contract

The trial pins and commits foliate's `fixed-layout.js` alongside the reflowable
modules ([`tools/foliate/fetch.py`](../../../../tools/foliate/fetch.py),
`app/src/foliate/assets/UPSTREAM.json` and
[`verify.py`](../verify.py) check the exact packaged hashes). Both
`paginator.js` and `fixed-layout.js` patch the book iframe sandbox to
`allow-same-origin` without `allow-scripts`, so reflowable and fixed-layout
books keep the same script-free isolation. `reader.js` routes pre-paginated
EPUBs to `fixed-layout.js`, preserves their authored viewport and page boxes
(including spaced `width = 640, height = 800`, comma/whitespace SVG `viewBox`,
SVG exponent/sign numeric forms such as `1.6e3`, and finite fallbacks for
malformed or nonpositive dimensions), skips reflow styling and note overlays,
maps tap coordinates from the CSS-scaled fixed iframe back to the reader window
(a centre tap opens the menu instead of turning the page), keeps the target
leaf and CFI across same-spread links, rotation, restart and internal-link
ordering, keeps consecutive and mixed `page-spread-center`/left/right items
reachable, and serializes internal links with reader actions through one FIFO
queue; frames are committed atomically after loading and never
detached/reloaded at commit. `epub.js` now keeps spine layout overrides
(`rendition:layout-reflowable` / `rendition:layout-pre-paginated`) and
per-itemref `rendition:spread-*` values, resolves repeated spine CFIs by
itemref occurrence rather than the first matching `idref`, decodes
percent-encoded path segments once so valid OPF names such as `b%2Bc.xhtml`
resolve the ZIP entry `b+c.xhtml` (while malformed `100%.xhtml` entries stay
literal and an already-resolved exact manifest path in `resolveHref` avoids a
second decode, keeping literal `b%2Bc.xhtml` and `b+c.xhtml` entries distinct),
keys resource cache entries and transform events by layout so shared stylesheets
keep both fixed authored CSS and reflow transformations, preserves local
resource fragments on SVG image `href`/`xlink:href` references while keeping
anchors relative and fragment-only references local, so `view.js` and
`reader.js` route links through the same controlled path in both rendering
paths. `view.js` resolves percent-encoded ZIP resource names against decoded or
literal entry names with exact-match priority and treats malformed percent
escapes literally. Fixed-layout grouping and
rendering honor itemref spread overrides both ways (`spread-none` isolates even
under book `both`; `spread-both` pairs even under book `none`) while inherited
auto/none/both behavior stays intact. A missing required page now fails without
publishing the target index, replacing the visible document, pushing history or
changing the saved CFI in either rendering mode (including after resize and
reopen), and is distinct from an intentionally blank spread half. `view.js`
adds the `foliate-mixed` coordinator for fixed EPUBs with explicitly reflowable
spine items: each item keeps its authored mode, both fixed leaves lay out
side-by-side in landscape, the full reflowable content is paginated and
reachable, navigation crosses between modes in both directions (including real
touch swipes and snap boundaries), slow pending renderer loads stay hidden so
the committed visible page and CFI remain coherent across transitions, failures
and cancellation, and a saved mixed-book CFI restores the correct occurrence
and mode. Touch boundary snapping uses the whole gesture's net displacement and
dominant axis, so a final reverse correction cannot reverse a boundary turn and
a mostly vertical swipe cannot turn a page. Fixed-layout touch page turns also
require horizontal dominance, so vertical/near-vertical touches do not turn,
while a deliberate horizontal swipe with a final reverse correction turns once;
ordinary reflowable touch pagination is unchanged. The reader clears its
restored passage override on direct touch/paginator relocations, cross-section
moves and before `go()` settles; a delayed local-font `configure()` keeps a
newer visible target/CFI if a touch crosses layouts while settings are pending
and does not restore the stale pre-settings CFI afterwards. Rotation/restart
cannot reopen a stale chapter while within-section anchors still survive
rotation and restore. Closing before the first document or while the first
fixed↔flow load is pending completes teardown, clears the location and history,
and ignores late renderer or navigation updates in both directions. Closing
before `View.open()` completes (including during the book fetch or TOC progress
initialisation) cannot mount a late renderer, location or history, and closing
after an iframe `src` is assigned but before its load settles pending `goTo`
as false and releases fixed/reflowable/mixed frame state. Internal-link return
history commits the origin CFI only after a confirmed successful internal
link, so failure or cancellation leaves document, CFI, Android Back state and
prepopulated history unchanged while Back still returns the exact origin. The
reader keeps fixed-layout pointer events alive during swipes so real touches
turn fixed pages as well as reflowable ones. Pure fixed and pure reflowable
books keep their original single renderer. `fetch.py --check`
and `verify.py` require the host entry points (`index.html`, `reader.js`,
`features.js`, `notes.js`) in both the checkout and the APK while preserving
standalone `fetch.py --out` vendor bundles. Reflowable EPUBs keep the
paginator, reader settings, notes and tap zones. No build downloads Foliate.

The release smoke
([`release_smoke.py`](../release-smoke/release_smoke.py)) accepts x86_64 and
arm64-v8a API 36 emulators, verifies the complete pinned asset package inside
the signed release APK, refuses an already-installed trial and never uninstalls
or clears it. With `--fixed-epub` and `--reflowable-epub` (and optionally
`--offline`) it imports each book and checks the initial `Harbour chapter`, the
explicit `Visit the hill` link, `Permanent hill marker.`, landscape/portrait
rotation and force-stop/restart restoration for both paths.

### Verification in this checkout

Local repair-round checks on this working tree (macOS `27.0.1` arm64,
OpenJDK `21.0.13.1`, Python `3.15.3`, Android SDK 36):

- `python3 tools/foliate/fetch.py --check` — **OK**: pinned foliate-js
  `78914aef4466eb960965702401634c2cb348e9b1`, 11 pinned upstream files
  including `LICENSE` plus `LICENSE.zip.js`, exact `UPSTREAM.json` verified,
  and the 4 required host entry points (`index.html`, `reader.js`,
  `features.js`, `notes.js`). The deterministic `fetch.py` patch recipe
  reproduces patched `fixed-layout.js` SHA-256
  `63b06bce988b000e52a44d22ec46d2e283d0c6d7273c2f46ae60922bf6fd2184` from the
  pinned upstream `7aee1d15d8e0479b8a6c59a20304b250dafc4c7dc158147a2b2c6bed9e180b4c`,
  patched `paginator.js` `e12fca867ff6001fdec9b6e2967e25b7993405b9df5da1c7074db5d0a34ee200`,
  patched `epub.js` `00448d6e0f1d59c65ef13247a81fe50ecbffd71bd2b46343e1c88ee814482b0f`
  and patched `view.js` `e75c29ed70b259392f72f4b9bbba49ba5c0495dfacf910969b73b423b9d8e789`.
  Reversing the ordered `PATCHES` entries in memory reconstructs every pinned
  upstream SHA-256, and applying them forward reproduces the committed bytes
  exactly.
- `python3 -m unittest discover -s tools/foliate -p 'test_reader.py'` —
  **4 tests passed**: committed package, missing/changed/extra modules, host
  entry points missing from source and APK, missing only from the APK, an
  intact pack, and standalone `fetch.py --out` vendor bundles without host
  files.
- `CHROME="/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"
  TMPDIR=/private/var/folders/4d/_yw9m1pj45b5mgyd9sz522pr0000gp/T
  uv run --offline --with playwright==1.66.0 python tools/foliate/test_reader.py`
  — **passed** on Chromium `159.0.8154.108`, Playwright `1.66.0`, offline. The
  existing reflowable and hostile smoke and fidelity pair passed; fixed-layout
  checks passed same-spread portrait link in both leaf directions,
  rotation/restart/cross-spread, FIFO internal-link queue with
  slow-first/fast-second and fast-first/slow-second overlapping requests,
  repeated requests, queued `next()`/`configure()` live actions, coherent
  relocate traces, spaced/comma/semicolon viewport and SVG `viewBox` sizing
  including exponent/sign numeric forms, and malformed/nonpositive metadata
  fallbacks with no `NaNpx`. Repair-round checks also passed consecutive and
  mixed `page-spread-center`/left/right spreads, SVG `xlink:href` navigation
  in fixed and reflowable paths without an extra menu tap or CFI drift,
  repeated spine `A→B→A` third/first CFI restore and navigation, and a mixed
  fixed/reflowable EPUB that paginated and crossed all authored content in
  both directions and restored a reflowable CFI, with no rejected requests or
  page errors. Repair round 5 additionally passed mixed landscape fixed-spread
  geometry compared with a pure fixed control plus a reflowable neighbor,
  shared-stylesheet `80vw` isolation (`512px` fixed, `720px` reflow, distinct
  cached blobs in both load orders), coherent forward/backward slow transitions
  with failure and close-during-load cancellation, real touch swipes on fixed
  pages and mixed reflow→fixed/ fixed→reflow snap boundaries with exactly one
  interior reflow page turn, fixed SVG image `href`/`xlink:href` resource plus
  `#full` fragment rendering (canvas pixel checked) versus relative anchors and
  benign plain/fragment controls, and itemref `rendition:spread-both` rendering
  both portrait leaves next to normal single-leaf defaults. The six regression
  tests also fail against the pre-repair baseline with the reported geometry,
  `720px` fixed CSS, stale transition, touch timeout, relative image fragment
  and missing portrait leaf respectively. Repair round 6 additionally passed
  percent-encoded OPF `b%2Bc.xhtml` lookup against ZIP `b+c.xhtml` and literal
  `b%2Bc.xhtml` in reflowable and fixed modes (full path, controlled link and
  fixed page), missing required page failure preserving visible document,
  index, CFI, history across resize and reopen in both modes, an intentional
  blank spread half still rendering, restored mixed CFI touch boundaries both
  ways with immediate CFI/visible coherence and rotation/restart preservation,
  `go()` settle-window samples reporting the target fixed CFI over the visible
  fixed page, exact within-section anchor rotation/restore, single-page mixed
  flow boundary gestures (full swipe plus 8 px reverse correction both ways,
  120 px vertical with 2 px sideways drift, and ordinary interior one-page
  turns), itemref `spread-both` under global `none`, `spread-none` under global
  `both`, inherited global `both` portrait/landscape spreads and inherited auto
  portrait single/landscape spread, and close before the first document or
  during pending fixed→flow/flow→fixed loads with teardown completing, late
  navigation returning false, no late location/history/renderer and fresh pure
  reflowable/fixed views closing safely before and during first load. Repair
  round 7 additionally passed malformed-percent OPF `100%25.xhtml` -> literal
  ZIP `100%.xhtml` plus the literal `100%25.xhtml` alias neighbor and missing
  required-page failure vs blank spread half, dual literal `b%2Bc.xhtml` /
  `b+c.xhtml` link navigation from `b%252Bc.xhtml` and `b%2Bc.xhtml` with target
  text and CFI in both modes, failed/cancelled link history in reflow and fixed
  (empty and prepopulated history, exact Back origin, rotate/reopen), delayed
  local-font configure with touch crossing flow->fixed both ways preserving the
  newer target/CFI during and after settings, fixed vertical/near-vertical touch
  rejection plus horizontal-with-final-correction single turn and preserved
  reflow touch, close before `View.open()` completes with no late renderer or
  history, and close between iframe `src` assignment and load settling `goTo`
  and releasing fixed/pure-reflowable/mixed state.
- `python3 -m unittest discover -s docs/research/integrated-foliate/release-smoke`
  — **21 tests passed** with the fake SDK/ADB emulator, including the
  fixed/reflowable fidelity flow and offline mode. The comparison script suite
  passed (**57 tests**) with `TMPDIR` under `/private/var`; `.github/scripts`
  also passed (**66 tests**).
- Success/failure/close formal verification: Lean `4.36.0` compiled the
  reproducible round-7 transition model outside the repo at
  `/private/var/folders/4d/_yw9m1pj45b5mgyd9sz522pr0000gp/T/foliate-async-round7/Round7Transitions.lean`
  (SHA-256
  `6769ee8b1cc0a813661871b2427f808eddcfa8763ee187ff3ab77dea1cebd8e5`)
  with exit code 0. It models open-pending/closed/mounted state, visible and
  reported index, last location, link-origin history, pending link/navigation
  and pending frame counts. Theorems `link_commit_only_on_success`,
  `linkSuccess_commits_origin`, `linkFail_keeps_location_history`,
  `late_success_after_fail`, `back_after_success_returns_origin`,
  `back_then_failure_keeps_popped_history`, `close_clears_everything`,
  `close_idempotent`, `finishOpen_after_close_noop`,
  `close_before_open_no_late_mount`, `close_settles_pending_false`,
  `late_nav_after_close_noop`, `lateFrameLoad_preserves`,
  `request_after_close_noop`, and `step_preserves`/`reaches_preserve` prove
  link origin history commits only on success, failure preserves prior
  location/history, Back restores the exact popped origin, close before open
  completion and close between src/load settle with no late mount/location/
  history and no pending frames. Examples `failed_link_preserves_prepopulated`,
  `good_link_back_exact`, `early_open_close_no_late_mount` and
  `close_after_src_settles_false_releases` map the reported cases. The round-6
  proof at
  `/private/var/folders/4d/_yw9m1pj45b5mgyd9sz522pr0000gp/T/foliate-async-round6/Round6Transitions.lean`
  (SHA-256
  `41d8e4ae792db0acbe13f147d425f9afbc77be08d6ad75ff7a2ef3e978e43b84`)
  plus the mixed-coordinator proof at
  `.../T/foliate-async-round5/MixedLayoutAsync.lean`
  (SHA-256 `65221202c3d89b27bc089eb88c92cd546a71fd1f50aa1711c05048b3f339a871`)
  and FIFO proof at `.../foliate-async-proof/FoliateOrdering.lean` remain
  valid. Scope gap: the Lean model abstracts DOM/iframe loading, outer queue
  timing and real touch gestures; Chromium slow-delay, relocation-sample, touch
  and close tests check the concrete renderer and reader paths.
- Pre-repair baseline regression check (read-only snapshot of the pre-round-6
  assets plus the unmodified prior `reader.js`, never used for the build): all
  five round-6 Chromium regression tests failed, with the old behavior measured
  by focused probes: encoded/missing reflow `go()` returned true and published
  target index/CFI over the old visible document, fixed returned true with an
  empty blank frame set; restored mixed passage left `state.cfi` resolving
  reflow index 1 while fixed outro was visible, rotation reopened reflow, and
  the `go()` relocation sample reported index 1 over visible fixed outro; the
  single-flow left swipe with 8 px correction opened fixed intro index 0 and
  the 120 px vertical swipe with 2 px drift also opened index 0; global `none`
  with itemref `spread-both` rendered only `[(1, Left leaf)]`, global `both`
  with itemref `spread-none` rendered both `[(1, None leaf), (2, Right leaf)]`;
  closing during pending fixed→flow threw `TypeError` in `destroy`, retained
  the connected renderer/location/2 contents and resolved late `go()` true,
  while the reverse pending promise did not resolve false. The repaired assets
  pass all five tests. The round-7 Chromium regression suite also ran against
  the read-only pre-round-7 snapshot (`foliate-baseline-r7`, never used for the
  build): all six tests failed with the reported old behavior (malformed-percent
  open failure; failed link set `canGoBack: true`; delayed-font flow→fixed state
  CFI stayed on flow/stale; fixed vertical touch turned; close before
  `View.open()` completed late-mounted a connected renderer; close after
  iframe `src` timed out `goTo` and retained 1 fixed frame), and all six pass on
  the repaired assets.
- ARM release APK built from the checked-in assets without downloading
  Foliate:
  `./gradlew :app:assembleFdroidRelease -PperigeeMeasureRelease=true
  -PperigeeFoliateRelease=true -PperigeeAbis=arm64-v8a,armeabi-v7a --offline
  --rerun-tasks` — **passed**. `app/build/outputs/apk/fdroid/release/app-fdroid-release.apk`
  is 6,671,217 bytes, SHA-256
  `dfbd28053c0e4bae9fb4641778c262e295067916476cd03e45bfef3417e70b2c`
  (debug-signed disposable measurement key, version
  `0.8.0-rc6-foliate-r8-local`, native `arm64-v8a` and `armeabi-v7a`).
  `python3 docs/research/integrated-foliate/verify.py <apk> --release` with
  `ANDROID_HOME` set passed: exact trial package/label, non-debuggable,
  isolated offline manifest, required host entry points present, all tracked
  assets byte-identical to the checkout including patched `fixed-layout.js`,
  `paginator.js` (`e12fca86…`), `epub.js` and `view.js`, and no engine library
  or generated crengine assets. APK identity: package
  `org.evsyukov.perigee.foliatetrial`, label `Perigee Foliate Trial`, signer
  Android Debug (disposable measurement key), authorities
  `org.evsyukov.perigee.foliatetrial.quote-files` /
  `.diagnostics` / `.androidx-startup`.
- Packaged Android smoke on a fresh disposable offline API 36 arm64-v8a
  emulator (`foliate_smoke_r7_final` in a temporary `ANDROID_AVD_HOME`, not an
  existing AVD or the connected phone; Android 16, `airplane_mode_on=1`, Wi-Fi
  and mobile data disabled, `--offline`, 9 kept app classes, native
  `arm64-v8a,armeabi-v7a`) — **passed**, producing `evidence.json` and 32 UI
  dumps at
  `/private/var/folders/4d/_yw9m1pj45b5mgyd9sz522pr0000gp/T/foliate-smoke-r7-final/evidence`:
  - existing reflowable `trial.epub` (7606 bytes, `Perigee Trial Fixture`):
    DocumentsUI import, menu title `Perigee Trial Fixture`, controls `Search`,
    `Contents`, `Settings` and `1 of 1`;
  - `fixed.epub` (`0bfeafc0…`, `The Paper Atlas (fixed)`) and
    `reflowable.epub` (`fa08d123…`, `The Paper Atlas (reflowable)`): import,
    first open (`Harbour chapter`), explicit `Visit the hill` link
    (`Permanent hill marker.`), landscape then portrait rotation
    (`1 -> 0`) retaining the marker, and force-stop/relaunch restoring the
    marker for both paths. No uninstall, `pm clear`, root or `run-as` was used.
    The task-owned emulator was stopped after the run (`adb devices` empty, no
    `qemu-system` process).

### Comparison with the 0.8.0 / `5d8f6a1` baseline

The baseline in the historical section below could import `fixed.epub` but
failed its first open and reopen with a missing `/fixed-layout.js`; its
reflowable book opened, followed an internal link and restored after a
force-stop. In this checkout the same public files now complete import, first
open, link, rotation and process restart in the signed ARM APK for both
rendering paths with WebView `133.0.6943.137`, while the existing reflowable
`trial.epub` smoke remains in place. FB2 and the other converted formats were
not re-compared here; the historical loss of structure in the section below is
unchanged prior evidence, not a new pass.

### Gaps left open

- Not run here: FB2/FB2.zip/FB3/MOBI/PRC/PDB/TXT/RTF/DOC/DOCX/ODT/HTML/HTM/CHM
  conversions or a fresh 0.8.0 comparison; their baseline results below remain
  prior evidence.
- Not run here: any real fixed-layout book corpus, encrypted/DRM EPUB, RTL,
  forms, media, fixed-layout search/selection/read-aloud or pixel comparison
  against crengine. Synthetic spread, SVG sizing, SVG `xlink:href`, repeated
  spine, mixed fixed/reflowable and malformed-metadata regressions are covered
  in desktop Chromium; the packaged Android smoke still uses the standard
  reflowable/fixed fidelity pair. Fixed-layout notes are intentionally
  disabled.
- Not run here: physical phone installation or performance, sustained reading,
  TalkBack, or the updated CI workflows themselves; the ARM emulator run above
  is a disposable emulator, not a phone.
- The public fidelity fixture is a single synthetic pair; additional in-test
  synthetic spread/SVG/sizing/mixed-layout fixtures cover targeted regressions
  but not complete fixed-layout feature coverage.

### Historical 0.8.0 comparison

The public Perigee 0.8.0 release APK (`v0.8.0`, `5299106`) and the older
engine-free build from `5d8f6a1` ran on the same disposable arm64 API 36
emulator (WebView `133.0.6943.137`, airplane mode, Wi-Fi off). The release APK
matched the published `SHA256SUMS`. The old build used pinned Foliate assets and
contained `assets/view.js` but no `assets/fixed-layout.js` or `libcrengine`. It
used the separate `org.evsyukov.perigee.foliatetrial` package. The APK manifest,
offline permissions and signature passed [`verify.py`](../verify.py) with
`--release`. No app or user data on the connected phone was used.

Generate the public samples in an empty directory, copy them to the emulator's
Downloads directory, and use **Open a book** in each application. Select the same
file in both. Close the reader and tap its library row to test reopening.

```sh
fixtures=$(mktemp -d)
python3 docs/research/integrated-foliate/formats/make_fixtures.py "$fixtures" --fidelity
```

- **Fixed-layout EPUB:** `fixed.epub` declares `rendition:layout=pre-paginated`
  and a `640 × 800` viewport (SHA-256
  `0bfeafc00c8f16ebd3ed1dce7414a22b9c0416c3c85a2552bc226ce7cffc9814`).
  On 0.8.0, the file opened with mixed-script text,
  emphasis, the two-colour image, table cells in two columns, and note text.
  Tapping **Visit the hill** opened the second chapter. This establishes
  readability, not exact fixed-layout rendering in crengine. The old Foliate
  build listed `fixed` (`0% · EPUB`) after import but showed
  `Failed to fetch dynamically imported module: https://trial.invalid/fixed-layout.js`
  on first open and on reopening from the library.
- **Reflowable EPUB:** `reflowable.epub` uses the same content without the
  fixed-layout declaration. The old Foliate APK exposed the styled words, image
  alternative text, table heading and internal link in the Android accessibility
  tree. The link opened the second chapter; relaunching after a force-stop
  restored the visible `Permanent hill marker.` This did not check every
  TOC, note or metadata interaction.
- **FB2:** 0.8.0 showed the embedded image, bold and italic text, two-column
  table, chapter entries in **Contents**, and the footnote at the bottom of the
  harbour page. The reader menu used the book title `The Paper Atlas` and author
  `Ada Page`. Foliate opened the same UTF-8 bytes but showed `reference` with
  no author, plain headings and emphasis, the two table rows as text, and the
  note inline below the chapters. The image was absent and **Contents**
  said `This book has no table of contents.` The link label was plain text.
  This is loss of content and structure, not a different page count.

The old fixed-layout failure occurred after `TrialArchive` validation. Foliate's
`view.js` selects `fixed-layout.js`, but the earlier pinned asset list in
[`tools/foliate/fetch.py`](../../../../tools/foliate/fetch.py) omitted it.
Import could not restore the missing renderer, and stripping the layout
declaration would change how the book is laid out. The current checkout pins
the module, applies the same sandbox patch to it, and exercises fixed-layout
and reflowable EPUBs through Android import, reading, link navigation, rotation
and reopening as described above and in the release-smoke report.

### Broader format coverage

To build the engine-free APK from a disposable source checkout, use JDK 21
and Android SDK 36:

```sh
python3 tools/foliate/fetch.py --check
./gradlew :app:assembleFdroidRelease \
  -PperigeeMeasureRelease=true -PperigeeFoliateRelease=true -PperigeeAbis=arm64-v8a
```

From the repository root, JDK 21 and Android SDK 36:

```sh
./gradlew :app:testFdroidDebugUnitTest \
  --tests '*ReadingCopyTest' --tests '*InputTest' --tests '*TrialArchiveTest' \
  -PperigeeFoliate=true -PperigeeAbis=arm64-v8a
```

91 JVM tests passed, including generated passages for all 14 conversion routes,
archive validation and input bounds. The table separates sample evidence
from format support. Except where noted, no fresh comparison with the 0.8.0
APK was made; previous Android text-smoke results are recorded below.

| Extension | Current evidence and remaining gap |
|---|---|
| `epub` | Fixed-layout and reflowable paths share the pinned modules and sandboxed iframes; desktop Chromium checks authored fixed layout, tap zones, internal links, rotation and CFI restore. Packaged Android smoke checks import, initial chapter, explicit link, rotation and process restart for both modes. Other fixed-layout features and encrypted/DRM EPUB remain unverified. |
| `fb2` | Matched UTF-8 Android import exposed loss of images, navigation, layout and metadata. JVM also checks Windows-1251 decoding. |
| `fb2.zip` | JVM reads a ZIP with one FB2 and rejects other member sets. Same fidelity limit as plain FB2. No fresh APK comparison. |
| `fb3` | JVM locates the packaged FB3 body and extracts text; package relationships are not reproduced as reader navigation or resources. |
| `mobi` | JVM extracts CP1252 and UTF-8 text across records. No layout or image preservation; KF8 and DRM not established. |
| `prc` | JVM covers the MOBI/Zlib and PalmDOC variants, not every PRC family. No resource or layout preservation. |
| `pdb` | JVM covers plain and compressed PalmDOC and eReader text records. Other PDB types and original structure not established. |
| `txt` | JVM covers BOM encodings, Windows-1251 fallback and line endings. Reopening across encodings and preformatted layout not compared. |
| `rtf` | JVM covers code-page, hex and Unicode controls and nested groups. Original typography, pictures and metadata are not emitted. |
| `doc` | JVM covers Word 97–2003 OLE2, including regular and mini streams and compressed and Unicode pieces. No formatting, images or links preserved. |
| `docx` | JVM covers the main document and extracts run/table text. The emitted document has no table structure or original formatting. |
| `odt` | JVM extracts text from headings, lists, tables and links; the generated reading copy has none of their structure. |
| `html` | JVM covers declared legacy encoding, entities and unclosed markup. Styles, links and resource layout are not kept. |
| `htm` | JVM exercises the same parser as HTML. No separate real-book corpus comparison. |
| `chm` | JVM covers uncompressed and LZX topics and ordering by `.hhc` or path. The reading copy has no navigable TOC or original resources. |

The broader Android variant matrix, import retry and marks checks on this
build, and stable addresses for the missing content remain open. No import
state transition changed in this check. Earlier text-smoke runs cannot cover
layout, navigation or content omitted by conversion.

## Engine-free phone follow-up

The new target is every entry in `Library.FORMATS`, not the EPUB-only baseline
below. No native reader fallback. The picker, incoming file importer, and folder
scanner keep the original bytes in the original format. The app hashes those
bytes with a format prefix for non-EPUB books, so the same bytes interpreted
as plain text and HTML cannot silently share positions. Existing EPUB hashes
stay unchanged. Reopening verifies the private copy before restoring a position.
The reader converts non-EPUB text into a temporary archive in the private cache,
validates it and discards it after closing. It does not load input HTML in a
WebView. This is reading text, **not** preserving complex layout, linked notes,
media, embedded fonts or hyperlinks. An extension alone does not guarantee
that its particular dialect, encoding or compression is supported.

`python3 docs/research/integrated-foliate/formats/inventory.py` first failed
on the EPUB-only guard. After routing changes it reports one direct and 14
converted extensions. This is a source check, not a parser test. The generated
archive test failed validation on unwrapped text, then passed with escaped
markup, a 300,000-character paragraph and the final passage intact. Using
`ReadingProbe.java` with the compiled `ReadingCopy.kt` and Kotlin stdlib on the
classpath, write a temporary EPUB (first argument), then run `replay_copy.py`
with its path and the same Chromium/Playwright setup as the main report. The
200-paragraph synthetic Cyrillic sample showed the marker, advanced to a
different CFI, and restored the same visible passage in a fresh browser context.
This checks the common reading copy only; it bypasses Android import.

Review identified four edge cases before the first all-format build. The
scanner must not migrate archive positions or unpack private FB2 archives
when a provider reuses a URI; its fast path must also compare the format.
Reimport now checks an existing private snapshot and can restore the verified
original at its app-owned path. Import and opening both build and validate the
reading copy, so an over-budget paragraph count cannot first fail after
registration. Added Android regression cases for all four. Source guard checks
are not device evidence.

### Combined verification

- [Fiction](fiction.md), [Office](office.md), [Palm](palm.md), [CHM](chm.md),
  [markup and text](markup.md). Individual notes describe standalone checks
  before integration. For current sources run the combined selection in
  `.github/workflows/foliate.yml`, including `ReadingCopyTest` and `*InputTest`.
- The first combined standalone Kotlin/JVM run passed 56 tests. After review
  the expanded suite passed 78/78, including bounds, overflow and corruption
  tests; the parsers also compiled against Android API 36 with `-no-jdk`. The 14 generated
  non-EPUB files each produced an archive accepted by `TrialArchive` with all
  200 marker paragraphs in order. With `PERIGEE_PUBLIC_FIXTURES` set to an
  empty output directory, run the tests, then `python3 replay_copy.py "$PERIGEE_PUBLIC_FIXTURES"/*.epub`
  from this directory using Playwright and `CHROME`. All 14 showed a distinct
  first marker, paged forward, then restored the same visible text from a CFI
  in a new Chromium context. This checks the generated samples, not arbitrary
  documents. A CHM exceeding the output cap previously returned partial text;
  the new rejection test failed before the fix and passed after it.
- Android instrumented input fixtures are copied only into the test APK.
  File sharing remains subject to the existing MIME filters; the picker uses
  the filename. Encrypted documents and DRM are not supported.

### Engine-free phone candidate `e105c8e`

[ARM APK](https://github.com/juev/perigee/actions/runs/50612379818/artifacts/17360726653)
`0.8.0-rc6-foliate-r8-e105c8e`, 6,661,905 bytes, SHA-256
`bf9a1315e00934b101263e963766f8b6cd946010bdb4c2e44cf161318ce49f21`.
The signed file grew by 100,820 bytes versus the EPUB-only trial. Verified
v2 signature, isolated offline manifest, arm64-v8a and armeabi-v7a, six TTFs,
host assets, no native engine or generated crengine data. The temporary key
changed. Removing an earlier trial deletes its local library and annotations;
leave ordinary Perigee installed.

[Release smoke](https://github.com/juev/perigee/actions/runs/50612379818/artifacts/17359949124)
passed on a separate API 36 x86_64 emulator build without a crengine checkout.
The public EPUB opened in the WebView, with the expected title and menu.
This is not an ARM execution or an Android pass for every converted format.
The [format report](https://github.com/juev/perigee/tree/e105c8e/docs/research/integrated-foliate/formats)
records 78 JVM checks and desktop paging and CFI reopen for 14 converted
samples. Conversion is offline text extraction, not layout preservation.
On the phone, unpack the outer sample ZIP only. Import `sample.fb2.zip` intact,
turn pages and reopen at the same passage. Compare live theme and font changes
before closing. Repeat with the other samples; record failures by extension.

[Integrated trial evidence](https://github.com/juev/perigee/actions/runs/50612379831/artifacts/17360922007)
for `e105c8e`, first attempt: 144 distinct passing cases (100 JVM, 44 Android
API 36), no skips. The debug emulator imported and reimported each of the 14
non-EPUB samples with the same identity and checked the first and last markers.
EPUB import passed separately. The packaged WebView displayed the TXT marker
as text without running its markup. The real settings sheet, Android
accessibility text probe, changed-copy recovery, stable-URI replacement and
oversized paragraph rejection passed. This is not proof of complete format
fidelity, TalkBack operation, or physical phone performance. The Android tests
did not page through every converted document; the desktop replay did.

[Ordinary CI](https://github.com/juev/perigee/actions/runs/50612383138)
passed all four jobs on the same source revision: build/lint/unit tests,
app device tests, modules with bookOrbit 3.3.0, and bookOrbit latest.
Together with both trial workflows, all six PR checks passed on `e105c8e`.
The candidate is ready for manual phone tests, not a production migration.

## Historical EPUB-only stage 3 baseline

Research branch only; no production cutover, account write, migration or private
book. This report is the stage 3 compatibility and rollback evidence for the
isolated Perigee Foliate trial. The ordinary Perigee build and its crengine
reader are unchanged.

## Scope and files

Owned in this stage:

- `app/src/main/kotlin/org/evsyukov/perigee/library/BookFile.kt` — targeted
  trial-only snapshot/title hardening (see [Fixes](#fixes)).
- `app/src/androidTest/kotlin/org/evsyukov/perigee/library/TrialImportTest.kt` —
  import contract and provider-failure coverage.
- `app/src/androidTest/kotlin/org/evsyukov/perigee/library/TrialFormatsTest.kt` —
  new format/routing/hostile/offline instrumentation tests.
- `docs/research/integrated-foliate/formats/` — this report and reproducible
  scripts.

No local Gradle, APK build, emulator or phone was used for the evidence below.
The Android instrumentation tests are added for the trial workflow; their
execution belongs to the emulator instrumentation step. Standalone JVM and
Python checks are kept separate from Android results.

## Supported formats and trial routing

`Library.FORMATS` is the single extension list used by the picker, share
importer and folder scanner (`data/src/main/kotlin/org/evsyukov/perigee/data/Library.kt`).
The trial accepts only `epub`. Every other format keeps the ordinary crengine
control; there is no in-app fallback inside the trial APK.

| Extension | Ordinary Perigee (control) | Isolated trial | Fallback cost / note |
|---|---|---|---|
| `epub` | crengine | Supported: bounded `TrialArchive` validation, 32 MiB copy cap, SHA-256 identity, filename title, no native metadata/cover | Valid reflowable EPUB only. Fixed-layout, encrypted/DRM and unusual EPUB features remain unverified. |
| `fb2.zip` | crengine; one FB2 inside is unwrapped | Rejected `NotABook` before opening; never copied | Trial cannot read zipped or plain FB2; ordinary build remains the only path. |
| `fb2` | crengine | Rejected `NotABook` before opening | Same as above. |
| `fb3` | crengine | Rejected `NotABook` before opening | No fallback in trial. |
| `mobi` | crengine | Rejected `NotABook` before opening | Share sheet still advertises the trial app for this MIME type. |
| `prc` | crengine | Rejected `NotABook` before opening | No fallback in trial. |
| `pdb` | crengine | Rejected `NotABook` before opening | No fallback in trial. |
| `txt` | crengine | Rejected `NotABook` before opening | Picker/tree can select it by name; share menu does not advertise text. |
| `rtf` | crengine | Rejected `NotABook` before opening | Share sheet still advertises the trial app for this MIME type. |
| `doc` | crengine | Rejected `NotABook` before opening | No fallback in trial. |
| `docx` | crengine | Rejected `NotABook` before opening | Share sheet advertises the OOXML MIME type. |
| `odt` | crengine | Rejected `NotABook` before opening | Share sheet advertises the ODT MIME type. |
| `html` | crengine | Rejected `NotABook` before opening | Picker/tree only; share menu excludes text/html. |
| `htm` | crengine | Rejected `NotABook` before opening | Picker/tree only; share menu excludes text/html. |
| `chm` | crengine | Rejected `NotABook` before opening | Share sheet advertises CHM MIME types. |

Non-books (`pdf`, images) have no format from `Library.formatOf` and fail
`NotABook` before opening in both builds. `fb2.zip` precedes `fb2` in the
longest-first list, so the archive name is classified as `fb2.zip`.

Representative fixtures are actual synthetic books for EPUB (`valid.epub`,
`nested.epub`), FB2 and zipped FB2 (`valid.fb2`, `valid.fb2.zip`), plain text
(`valid.txt`), HTML (`valid.html`, `valid.htm`), RTF (`valid.rtf`) and the
zipped containers DOCX/ODT (`valid.docx`, `valid.odt`). `run_evidence.py`
checks those files with the Python standard library (zip CRCs and entry
presence, XML parsing, FB2/HTML structure, RTF brace balance, UTF-8 text)
before the Kotlin probe rejects every non-EPUB one as unsupported by the
trial. **Untested formats:** real representative books for FB3, MOBI, PRC,
PDB, DOC and CHM are not included. `signature.fb3`, `signature.mobi`,
`signature.prc`, `signature.pdb`, `signature.doc` and `signature.chm` are
signature/header probes only, not valid books; they prove extension routing
and the trial's non-archive rejection path, not format rendering.

### Import paths

- **Picker** — `MainActivity` launches `OpenDocument` with `*/*` and sends the
  URI to `ImportViewModel`/`takeIn`/`BookImport.take`. In the trial,
  `BookImport` checks `format != "epub"` before calling `open(uri)`, copies at
  most 32 MiB, validates a bounded snapshot with `TrialArchive`, hashes it with
  SHA-256, and only then puts the file under `<id>.epub`. A duplicate with the
  same bytes reuses the existing copy and library row.
- **Share / Open with** — `sharedFiles(intent)` extracts the single `data` URI
  for `ACTION_VIEW`, or `EXTRA_STREAM`/clip URIs for `ACTION_SEND` and
  `ACTION_SEND_MULTIPLE`, de-duplicated in order. `ShareActivity` feeds the same
  `BookImport`/`takeIn` path. The manifest still advertises 13 book/zip/binary
  MIME types in the trial APK, so the system share sheet offers the trial for
  non-EPUB formats; they then fail as `NotABook`. Narrowing the trial manifest
  was outside the format probe.
- **Folder tree** — `TreeSource` lists files; `LibraryScanner.scan` passes every
  `Library.formatOf`-recognised name to `readBook`. In the trial, non-EPUB
  returns `null` before any snapshot/copy (the descriptor is opened by the
  scanner, then rejected) and is counted as `unreadable` on every scan. A valid
  EPUB is validated and indexed with an empty local path; first open goes
  through `localCopy`, which copies with the 32 MiB cap, re-validates the
  snapshot and requires its SHA-256 to equal the indexed book id. Changed bytes
  fail the first copy, leave no partial or target, and return `null`. Once a
  local copy exists, it is returned as the app's snapshot.
- **Reopening / kept files** — `TrialReaderScreen` validates the archive before
  opening and finds the existing library row by path, calling `library.reopen`
  rather than creating a second partial-MD5 row. Re-importing the same bytes
  keeps the id, path, position, bookmarks and quotes. `describeKeptFile` and
  `Arrivals.keep` share `readBook`; the trial guard rejects non-EPUB and returns
  `null` for an oversized/unreadable kept file instead of propagating the
  snapshot `IOException`. Downloads/catalogs are hidden from the trial library
  menu, but the trial guard also covers those entry points. Legacy
  `unpackKept`/FB2 archive migration is not reachable from a fresh trial
  install and was not exercised.
- **Offline isolation** — the `foliate` manifest overlay removes `INTERNET`,
  forces cleartext off and removes `SignInRedirectActivity`. The trial WebView
  (covered by existing `TrialWebViewTest`) disables file/content access, blocks
  network loads, exposes no JavaScript bridge and serves only bundled assets,
  the validated book and mapped fonts. `TrialArchive` rejects scripts, frames,
  event handlers, active URLs/CSS, XML entities, remote manifest resources,
  traversal and archive bombs before any book reaches the WebView. All four
  import routes above share `TrialArchive`/`BookImport`.

## Bounds and hostile-file coverage

| Control | Limit / behaviour |
|---|---|
| Import/local copy | 32 MiB (`TRIAL_COPY_LIMIT`), streaming cap; over-limit picker/share copy → `NotCopied`; folder/kept copy → `null`/unreadable; no partial left. |
| `TrialArchive` archive | 64 MiB archive, 128 MiB total uncompressed, 32 MiB per entry, 4,096 entries, 512-byte names, 4 MiB XML, 200:1 compression ratio; exact stored-first `mimetype`; duplicate entries and unsafe names rejected. |
| Active content | Script/scripted manifest or file extension, `iframe`/`frame`/`object`/`embed`/`applet`/`base`/`handler`, `on*` attributes, `javascript:`/`vbscript:`/`data:text/html` URLs, active CSS, meta refresh, XML entity declarations, remote manifest resources/properties. |
| XML/archive handling | No entry extraction; DOM parsed with external entities/DTD loading disabled plus entity pre-scan; every entry is CRC/size checked under bounds before acceptance. |

Hostile fixtures generated by `make_fixtures.py` and rejected by the actual
`TrialArchive` (see local evidence below): inline and uppercase scripts,
`iframe`, `object`/`embed`, event handler, obfuscated `javascript:` URL, XML
entity/XXE, remote manifest item, `remote-resources` and `scripted` properties,
script manifest/stray `.js`, active CSS, meta refresh, traversal entry,
duplicate entry, wrong mimetype, bad mimetype order, two rootfiles, missing
spine resource and compression-ratio bomb.

`make_fixtures.py` also writes `expectations.tsv` for every fixture: expected
outcome (`accept`/`reject`), rejection category, required message substring and
SHA-256. `TrialFormatProbe` asserts all four, so a fixture cannot pass merely by
being rejected for an unrelated reason. The categories are `unreadable-archive`,
`archive-bounds`, `archive-integrity`, `unsafe-path`, `mimetype`,
`package-structure`, `manifest`, `xml`, `script` and `active-content`.

## Real local evidence

Run from the repository root (`GRADLE_USER_HOME` or `GRADLE_HOME_CACHE`
pointing at the Gradle `caches/modules-2/files-2.1` tree, `ANDROID_HOME` and
`JAVA` pointing at the Android SDK and JDK 21 executable):

```sh
python3 docs/research/integrated-foliate/formats/inventory.py
python3 docs/research/integrated-foliate/formats/make_fixtures.py /tmp/formats-fixtures
python3 docs/research/integrated-foliate/formats/run_evidence.py /tmp/formats-work
python3 docs/research/integrated-foliate/formats/run_evidence.py /tmp/formats-large-work --large
```

At this revision (`8ad8e87` plus the stage 3 working tree):

- `inventory.py` — **INVENTORY PASS**: 15 `Library.FORMATS`, trial allowed
  `epub` (14 rejected extensions), 13 share MIME filters, picker any-type,
  tree `LibraryScanner`, offline overlay present.
- `make_fixtures.py` — 40 deterministic fixtures without `--large` in
  `representative/` (18 files: two valid EPUBs, valid FB2/FB2.zip/TXT/HTML/HTM/
  RTF/DOCX/ODT books, six signature-only probes, `scan.pdf`, `cover.jpg`),
  `hostile/` (21), `changed/` (1), plus `manifest.json` and
  `expectations.tsv` with byte counts, SHA-256 values, expected outcomes,
  categories and reason substrings. `--large` adds
  `size/over-copy-limit.epub` (35,653,179 bytes, SHA-256
  `542784ea3fd53172d469ba052f1af9249fbcffc97b1a93382db625f17b3dcd4b`).
- Standard-library fixture check — **fixture check OK**: EPUB archives pass CRC
  and XML checks, FB2/FB2.zip parse as FictionBook, TXT is non-empty UTF-8,
  HTML/HTM parse, RTF braces balance, DOCX/ODT packages contain their required
  entries and parse as XML, and ODT stores its mimetype first. Signature-only
  FB3/MOBI/PRC/PDB/DOC/CHM probes are explicitly reported as untested formats,
  not valid books.
- Standalone Kotlin/JDK 21 probe compiled the real
  `TrialArchive.kt`, `TrialArchiveTest.kt`, shared `TestBook.kt` and
  `TrialFormatProbe.kt` with Kotlin 2.2.20 and API 36 `android.jar`.
  `org.junit.runner.JUnitCore org.evsyukov.perigee.reader.TrialArchiveTest`:
  **OK (13 tests)**. `TrialFormatProbe` over all 41 expectations: **PROBE PASS
  (41 expectations)**; both real EPUBs (`valid.epub` and percent-encoded
  `nested.epub`) accepted, all valid non-EPUB representative books, six
  signature probes, PDF/JPG and all 21 hostile EPUBs rejected with the expected
  category, reason substring and SHA-256 (plain formats as
  `unreadable-archive`; zipped FB2/DOCX/ODT as `mimetype`); `changed.epub`
  accepted with a distinct SHA-256.
- The `--large` run additionally accepted `over-copy-limit.epub` in
  `TrialArchive` (under 64 MiB archive/32 MiB per-entry caps), confirming that
  the 32 MiB copy cap is the earlier import-layer policy; the instrumentation
  test exercises the `TRIAL_COPY_LIMIT + 1` refusal on the copy path.
- **Not run locally:** no Gradle, no APK assembly, no Android instrumentation,
  no emulator, no phone, no Builder/Actions result for this stage. The new
  `TrialFormatsTest`/`TrialImportTest` changes are therefore unexecuted on a
  device here and must be read as pending instrumentation coverage, not passes.

## Fixes

- `BookFile.kt` — trial-only snapshot hardening and title derivation:
  - `readBook` trial branch now traps `IOException`/`IllegalArgumentException`
    around temp snapshot creation, bounded copy and validation, and deletes the
    snapshot in `finally`. Previously an oversized kept/folder file or snapshot
    I/O error could escape `readBook` (for example through `describeKeptFile`
    or `Arrivals.keep`); it now returns `null`, leaving no file or temp copy.
    The picker/share pre-copy still reports over-limit input as `NotCopied`
    and hostile validation as `Unreadable`.
  - `trialTitle(name)` removes the last extension only when present instead of
    blindly dropping five characters (`name.dropLast(5)`). A download/OPDS
    caller may pass `format = "epub"` for a file named `download.fb2`; the old
    code produced a truncated title. The new test asserts `download` for that
    case.
- `BookImport.kt` — no source change required after audit: the existing trial
  format guard runs before `open(uri)`, the streaming cap runs before writing
  beyond the limit, partial files are deleted in `finally`, and duplicate
  SHA-256 ids reuse the existing copy/library row. The new tests pin these
  behaviours.

## Tests and commands

New/updated instrumentation classes:

- `org.evsyukov.perigee.library.TrialFormatsTest` (new; 9 tests): all 14
  non-EPUB formats rejected before open; picker/share valid EPUB identity and
  preservation of position/bookmarks/quotes on re-import and `library.reopen`;
  share intent extraction (single/multiple/clip/view/text/unsupported);
  hostile EPUB batch through `BookImport` with no copy/temp left; tree scan
  formats/unreadable counts and repeat scan; oversized tree scan; changed
  folder bytes refused before first copy and existing snapshot kept afterwards;
  >32 MiB picker stream and kept-file failure plus title handling; trial APK
  has no `INTERNET` permission or sign-in callback.
- `org.evsyukov.perigee.library.TrialImportTest` (extended; 2 tests): original
  validated-copy/format/duplicate test now also checks position and bookmark
  preservation on duplicate import; new provider-failure test covers no
  stream/file-not-found/security exception/truncated stream/runtime failure/
  unnamed URI and empty leftovers.

Local checks:

```sh
python3 docs/research/integrated-foliate/formats/run_evidence.py /tmp/formats-work
# or with --large for the 35,653,179-byte archive
```

Unit tests (existing, trial build; `TrialArchiveTest` is also the standalone
suite above):

```sh
./gradlew :app:testFdroidDebugUnitTest \
  --tests '*TrialArchiveTest' --tests '*TrialWebViewTest' \
  -PperigeeFoliate=true -PperigeeAbis=arm64-v8a,x86_64
```

Instrumentation (the trial workflow includes
`org.evsyukov.perigee.library.TrialFormatsTest` in the class list):

```sh
./gradlew :app:connectedFdroidDebugAndroidTest \
  -PperigeeFoliate=true -PperigeeAbis=arm64-v8a,x86_64 \
  -Pandroid.testInstrumentationRunnerArguments.class=org.evsyukov.perigee.library.TrialImportTest,org.evsyukov.perigee.library.TrialFormatsTest,org.evsyukov.perigee.reader.TrialReaderScreenTest,org.evsyukov.perigee.reader.TrialPackagedFeaturesTest
```

## Negative cases, unresolved mappings and fallback cost

- 14 of 15 supported ordinary formats are unavailable in the trial. A reader
  who needs FB2/FB2.zip/FB3/MOBI/RTF/DOC/DOCX/ODT/HTML/CHM must keep using the
  ordinary crengine build; the trial has no fallback engine and no migration.
  The isolated trial package cannot replace the ordinary app.
- The trial share sheet still advertises all book MIME types; non-EPUB shares
  fail after selection with `NotABook`. This is a UX/cost issue, not a safety
  hole; the trial rejects unsupported inputs at import.
- Folder scans report every supported non-EPUB file and every hostile EPUB as
  `unreadable` on every scan; they are not added, copied or hidden. With many
  non-EPUB files this repeats descriptor opens and scan counts; no persistent
  skip record is written.
- An EPUB over 32 MiB (but under `TrialArchive`'s 64 MiB cap) is refused by the
  trial copy layer everywhere. The archive validator alone accepts it; this
  mismatch is intentional defence in depth, but costs access to large books.
- Changed input: changed folder bytes are refused on first copy with no target
  or partial; after a local copy exists, that copy is treated as the snapshot
  and returned even if the folder file changes again (folder scanning itself
  re-identifies changed content). `TrialArchive` checks structure, not identity:
  a changed private/local file that is still a structurally valid EPUB is not
  rejected by the format validator. `TrialReaderScreen` separately invokes
  `trialBookMatches` for indexed SHA-256 rows before applying progress. The
  helper was tested independently; the validator alone cannot detect this. Corrupt/non-EPUB local
  files are rejected by `TrialArchive` before the reader opens them; a direct
  `TrialReaderScreen`-on-corrupt-file instrumentation case remains outside this
  test class.
- Untested/unknown cases: real representative books for FB3, MOBI, PRC, PDB,
  DOC and CHM (only signature/header probes exist here), encrypted/DRM EPUB,
  fixed-layout EPUB, EPUB features outside `TrialArchive`'s structural checks,
  ZIP64/large-entry boundary, malformed image/font payloads, and actual
  crengine rendering of the representative non-EPUB books (`valid.fb2`,
  `valid.fb2.zip`, `valid.txt`, `valid.html`/`valid.htm`, `valid.rtf`,
  `valid.docx`, `valid.odt`) or of the signature probes. The fixture check
  proves the representative books are well formed and the trial validator
  rejects them for EPUB-only structural reasons; it does not prove crengine
  rendering or add books for the six untested formats.
- Stage 1/2 limits still apply to the trial: no native metadata/cover (title
  is the filename stem), no production backup format, no account/sync writes,
  and no physical phone evidence.

## Verdict

**Usable for controlled EPUB fixture testing; not a format migration.** The
trial import boundary is consistent across picker, share, folder tree and
reopening on source review and standalone validator evidence, and the new
Android instrumentation class is ready for the trial workflow to execute.
All 14 non-EPUB formats must remain on crengine. Remaining gates before any
production decision: run the new instrumentation class and existing trial
tests on the trial APK, verify the built APK manifest/signature, complete
stage 3 locator/rollback and bookOrbit copy work, add real representative
books for the six signature-only formats, then the stage 4 matched
comparison and phone reading evidence. Next: inspect the emulator XML for both import classes.
