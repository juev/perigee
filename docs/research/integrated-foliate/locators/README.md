# Offline xpointer ↔ Foliate CFI locator replay (#337, stage 3)

Research experiment only. Public synthetic EPUB copies, no production migration,
account, live sync, private book or device data. Scope owned by this stage:
`docs/research/integrated-foliate/locators/` and the new Android instrumentation
class `org.evsyukov.perigee.reader.TrialLocatorTest`.

## What this tests

Stage 3 asks for local xpointer ↔ web locator round trips for progress,
bookmarks and both quote endpoints, with exact text and identity after reflow,
offline use and rollback, reporting unresolved mappings and preserving
originals:

- **Native side:** real crengine through `EngineDocument` supplies xpointers
  from `pageOf`/`xpointer()` page tops, `search()` quote ranges and
  `textBetween()` exact text. No native xpointer strings are synthesized by the
  Android test.
- **Web side:** the real packaged `foliate-view` in the trial WebView (Android)
  or the same pinned assets in Chromium (desktop). `view.getCFI()` serializes a
  DOM Range; `view.resolveCFI().anchor(doc)` resolves a CFI back to a Range.
- **Mapping:** the test-only JS adapter parses crengine's xpointer grammar
  (`/body[1]/DocFragment[N]/body[1]` + same-tag element indices + 1-based
  direct text-node index + character offset), finds the node in the Foliate
  section document for spine item `N - 1`, creates a Range and asks Foliate for
  its CFI. The reverse resolves the CFI and serializes the same grammar.
  `DocFragment[N]` maps to spine section `N - 1`; the fixture is pure XHTML.
  Parsing and canonicalization explicitly reject non-`1` outer or inner `body`
  indices, non-positive or non-canonical indices/offsets, and element offsets;
  an index that is syntactically valid but absent from the book stays an
  unresolved mapping.
- **Store separation (test-only):** originals keep their raw xpointer strings.
  Trial CFIs live in a separate map keyed by original locator. A conflict leaves
  the first trial mapping and the original untouched; unresolved mappings add
  no trial entry; rollback clears only the trial map.

## Files and synthetic fixture

- `make_fixture.py OUTPUT_DIR` builds the deterministic public fixture
  `locators.epub` (2,241 bytes, SHA-256
  `9d859c95b29afa570c1bd788d060ce29ee3ffa29828ed2a08cd7b19eefe9ab18`).
  Three XHTML chapters inside `div.chapter`, inline `em`/`span`/`b` markup in
  chapter 1, the sentence `Repeated passage appears in two chapters.` in
  chapters 1 and 2, and enough prose to paginate. No third-party text. Both
  Python and Kotlin set the fixed ZIP DOS timestamp `2026-01-01 00:00:00`
  (not epoch `0`) for the stored mimetype and entries.
  `TrialLocatorTest.kt` builds the same recipe in Kotlin, so no generated file
  needs to exist on the device; its two copies are checked byte-identical.
- `replay.py` is the desktop Chromium half. It serves only `trial.invalid` local
  assets and the generated copy, blocks all other routes, and exercises the same
  helper embedded in the Android test. It creates a second byte-identical copy
  before opening.
- `TrialLocatorTest.kt` runs against the real native engine and the real
  packaged WebView on an Android emulator. Test methods:
  - `nativeAndWebLocatorsRoundTripAcrossReflowAndRollback`
  - `conflictsAndUnresolvedMappingsPreserveOriginals`

## Reproduce

Desktop Chromium (from repository root, pinned assets already fetched by
`tools/foliate/fetch.py`):

```sh
python3 docs/research/integrated-foliate/locators/make_fixture.py /tmp/locators-fixture
CHROME=/path/to/chrome \
  uv run --with playwright==1.66.0 python \
  docs/research/integrated-foliate/locators/replay.py
```

Android instrumentation (the workflow includes this class in the
existing comma-separated instrument argument in `.github/workflows/foliate.yml`):

```sh
./gradlew :app:connectedFdroidDebugAndroidTest \
  -PperigeeFoliate=true -PperigeeAbis=arm64-v8a,x86_64 \
  -Pandroid.testInstrumentationRunnerArguments.class=org.evsyukov.perigee.reader.TrialLocatorTest
```

Full workflow class list after adding this experiment:
`org.evsyukov.perigee.library.TrialImportTest`,
`org.evsyukov.perigee.reader.TrialReaderScreenTest`,
`org.evsyukov.perigee.reader.TrialPackagedFeaturesTest`,
`org.evsyukov.perigee.reader.TrialLocatorTest`.

## Results observed here

### Desktop Chromium — passed

Pinned foliate-js `78914aef4466eb960965702401634c2cb348e9b1`, Chromium
158.0.8127.88, Playwright 1.66.0. Command output:

```text
fixture 2241 bytes sha256 9d859c95b29afa570c1bd788d060ce29ee3ffa29828ed2a08cd7b19eefe9ab18 (copy identical)
Chromium 158.0.8127.88
points: 5 progress/bookmark locators round-tripped
quotes: multi-node and single-node endpoints exact
web progress CFI: range -> xpointers -> range/text OK
reflow: 400x800 -> 800x400, 7 locators identical
offline: post-load mapping OK, zero rejected requests
conflicts/unresolved: refused, originals and first mapping kept
rollback: trial locators dropped, originals exact and usable
Locator replay: desktop Chromium OK
```

Assertions cover: five point positions across chapters 1–3 (including inline
`span`, `text()[3]` and chapter tails), two quote ranges (multi-node across
`em` → text → `span`, and single-node `marked phrase`), exact DOM text slices,
canonical xpointer identity, structural CFI equality after `size:26`/landscape/
`size:22` reflow, offline mapping with zero rejected requests, explicitly
invalid syntax (non-`1` outer and inner `body` indices, zero `DocFragment`/
element/text indices, element offsets) refused by both `xpointerToCfi` and
`canonicalXPointer`, out-of-range/unknown xpointers and malformed CFIs,
ambiguous text-only lookup (`Repeated passage…` has two matches and is refused),
conflict keeping the first CFI, and rollback keeping original records map-equal
while they still map to the same CFIs/text.

### Standalone Kotlin compile check — passed (not Android runtime)

Compiled `TrialLocatorTest.kt` with engine `:engine` main Kotlin sources (8
files), small local stubs for `BuildConfig` and the trial `TrialArchive`/
`parseTrialState`/`trialWebView` helpers, Kotlin compiler 2.4.10, JVM target
17, Android API 36 `android.jar`, JUnit 4.13.2 and the project's AndroidX test
jars (ext-junit 1.2.1, test core 1.6.1, activity 1.11.0). Zero compiler errors,
including after the review fixes and the fixed ZIP timestamp. This catches
Kotlin syntax/type errors only; it does not execute Android code or replace
Gradle.

### Android instrumentation — local evidence boundary

`TrialLocatorTest` was **not executed locally**. The trial workflow adds
`org.evsyukov.perigee.reader.TrialLocatorTest` to the emulator script; its XML
evidence belongs in that run, separately from the desktop result above.

## Conflicts, unresolved mappings and rollback semantics

- **Valid round trip:** `xpointerToCfi` -> `cfiToDetails` returns the same
  canonical xpointer endpoints and exact DOM text; engine `goToXPointer` and
  `textBetween` confirm the same place/words; quote CFIs stay non-collapsed
  ranges with both endpoints exact.
- **Reflow:** engine `EngineSettings(fontSize = 40, marginHorizontal = 36)`
  enlarged layout is verified to increase `pageCount` over the initial default
  layout, and all points/quotes are verified while enlarged; restoring
  `EngineSettings()` returns to the initial `pageCount`, after which all
  points/quotes are verified again. WebView `configure()` changes size, margins,
  indent, line height and spread. The CFI is structural: resolving it still
  produces the same canonical endpoints/text; `xpointerToCfi` reproduces the
  identical CFI.
- **Offline:** WebView settings are read and asserted on the UI thread via
  `ActivityScenario.onActivity`: `blockNetworkLoads = true`, `allowFileAccess =
  false`, `allowContentAccess = false`; desktop asserts no rejected request
  after post-load mapping with the context offline. No network is used.
- **Conflict:** saving a different CFI under an already mapped original returns
  `conflict`, keeps the first CFI and leaves the original record unchanged.
- **Unresolved:** malformed/out-of-range xpointers and malformed/out-of-range
  CFIs return `ok:false` with a reason and store nothing. A text-only lookup of
  the repeated sentence returns `ambiguous text` with two matches and is
  refused; the two occurrences still map structurally to distinct CFIs.
- **Rollback:** dropping trial CFIs leaves the originals map-equal. Android
  reopens a second byte-identical copy with the real engine; all original
  progress/bookmark xpointers resolve to the same text slices and quote
  endpoints select the same words via `textBetween`. Both copy hashes stay
  unchanged.

## Limits and untested cases

- Desktop replay uses crengine-grammar xpointers written into the fixture, not
  the native engine. Only the Android instrumentation test exercises real
  crengine; that run is pending the emulator workflow.
- Android-only results (real engine/WebView, reflow, rollback copy) are not
  observed yet; no physical phone, process death, rotation configuration or
  WebView-version comparison was run.
- The fixture is simple ASCII XHTML with one nested `div`; entity/whitespace
  normalization, typographic spaces, soft hyphens, SVG/non-XHTML spine items,
  `@media` display changes, tables, ruby, deep nesting and FB2/MOBI/KF8/other
  formats were not exercised. The mapping relies on crengine's same-tag element
  index and 1-based direct text-node index matching the browser DOM; the
  contract examples support this, but general publisher markup may differ.
- Quote ranges are same-section only; a cross-section range returns unresolved.
  Element-boundary point serialization is best-effort; the asserted quote
  endpoints are text offsets. Desktop web progress range starts at an element
  for its first page and was checked for round-trip text, not engine element
  offset identity.
- Store/rollback logic is test-only; no production `:data`/Library migration,
  no bookOrbit server CFI conversion, no cross-client sync writes (a sibling
  contract experiment covers that separately).
- No APK was built or installed here; no measurement or performance claim.

## Verdict

The mapping approach and CFI/xpointer round trips pass on the synthetic public
fixture in desktop Chromium, including reflow, offline routing, conflicts,
unresolved mappings and rollback. The Android test compiles standalone but its
real-native result is still open: run `TrialLocatorTest` in the trial emulator
workflow and record that XML separately before considering a cutover. This is
not approval to switch Perigee production to Foliate.
