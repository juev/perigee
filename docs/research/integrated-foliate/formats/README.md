# Formats and import safety — Foliate trial (#337, stage 3)

## Release candidate check (S1)

**Blocked.** The engine-free build imports a valid fixed-layout EPUB and lists it in the
library, but cannot open it. This is separate from the known loss of structure in the
non-EPUB converters below. Do not treat successful import as successful reading.

### Matched Android check

The public Perigee 0.8.0 release APK (`v0.8.0`, `5299106`) and the engine-free
build from `5d8f6a1` ran on the same disposable arm64 API 36 emulator (WebView
`133.0.6943.137`, airplane mode, Wi-Fi off). The release APK matched the
published `SHA256SUMS`. The build used pinned Foliate assets and contained
`assets/view.js` but no `assets/fixed-layout.js` or `libcrengine`. It used the
separate `org.evsyukov.perigee.foliatetrial` package. The APK manifest, offline
permissions and signature passed [`verify.py`](../verify.py) with `--release`.
No app or user data on the connected phone was used.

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
  readability, not exact fixed-layout rendering in crengine. Foliate listed
  `fixed` (`0% · EPUB`) after import but showed
  `Failed to fetch dynamically imported module: https://trial.invalid/fixed-layout.js`
  on first open and on reopening from the library.
- **Reflowable EPUB:** `reflowable.epub` uses the same content without the
  fixed-layout declaration. The Foliate APK exposed the styled words, image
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

The fixed-layout failure occurs after `TrialArchive` validation. Foliate's
`view.js` selects `fixed-layout.js`, but the pinned asset list in
[`tools/foliate/fetch.py`](../../../../tools/foliate/fetch.py) omits it.
Import cannot restore the missing renderer, and stripping the layout declaration
would change how the book is laid out. To continue, approve the asset and
renderer scope: pin the fixed-layout module and any dependencies, enforce the
same book iframe isolation as reflowable EPUB, and exercise this file through
Android import, reading and reopening. The alternative requires an explicit
product decision to exclude fixed-layout EPUB and refuse it before indexing.

### Coverage at the blocker

To build the engine-free APK from a disposable source checkout, use JDK 21
and Android SDK 36:

```sh
python3 tools/foliate/fetch.py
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
| `epub` | Matched fixed-layout Android failure; direct reflowable import, internal link and process reopen checked on Foliate. Other EPUB variants and feature parity not established. |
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
