# Foliate in Perigee — [#337](https://github.com/juev/perigee/issues/337)

Research branch only. Baseline `801acdccaa00a556fc865fb5c20a84bc867e5a0a`;
crengine `ab1981c22e4e67cf9d98be3c301736941d2d271c`. No migration, production
account or private book is part of the experiment.

## Prior evidence, not results from this APK

- [Engine choice](../web-trial/selection.md) and [position replay](../web-trial/README.md):
  resolving a historical server CFI was not offline xpointer conversion. Two ranges
  selecting the same text did not behave alike. [Desktop alternatives](../layout-trial/README.md)
  tested different format and layout boundaries.
- [Standalone phone observations and scripts](https://github.com/juev/perigee/tree/f481b452a7db1c12839fe4fb74ca12ad9e85f906/docs/research/page-notes):
  the reader preferred the WebView sample. The first Foliate build showed a link,
  not a footer. Both later short-note examples showed the note in portrait.
  Vivliostyle theme and indent had no reported visible effect; reload interception
  was a hypothesis. The chapter button targeted paragraph five, not the heading.
  The desktop replay caught missing XHTML CSS and skipping the final page on reverse
  navigation. Neither those fixes nor the preference are evidence for this build.
- [Reservation probe](https://github.com/juev/perigee/tree/f481b452a7db1c12839fe4fb74ca12ad9e85f906/docs/research/foliate-probe):
  moving one known note and rewriting the chapter changes anchors. Rejected for
  general EPUBs. Do not use those probes to import books.

## 1. Everyday reading

`-PperigeeFoliate=true` selects the debug-only trial. Expected package
`org.evsyukov.perigee.foliatetrial`, label **Perigee Foliate Trial**. The manifest
overlay removes INTERNET and the sign-in callback. An ordinary build is not a
fallback installer. Debug keys can differ across runners; do not uninstall the
ordinary reader or erase a trial containing unsaved observations.

The picker and Share use `BookImport`; folder scans also go through `readBook`.
Limit a copy to 32 MiB. Validate a snapshot before indexing it. Use its SHA-256
for trial identity, not a production progress key. Recheck folder bytes on first
copy. The library shows filenames rather than native metadata and covers. Reject
non-EPUB inputs before native description. Keep network features out of the test.

Local preflight: no attached ADB target, no KVM. The local Gradle invocation
was denied by policy before execution. The inspected Builder probe checks SDK
resources, not an APK build. These are not test passes.

Negative control: `python3 docs/research/integrated-foliate/verify.py <ordinary-rc3.apk>`
exited 1 for the signed 0.8.0-rc3 release APK: ordinary package, ordinary label,
not debuggable, missing x86_64. A tool failure would not count as this result. All 15 tests in
`python3 -m unittest discover -s .github/scripts -p test_apk_identity.py` passed.

### Desktop replay

[Assets and fixture recipe](../../../tools/foliate/README.md). From the repository root:

```sh
python3 tools/foliate/fetch.py
python3 tools/foliate/fetch.py --check
uv run --with playwright==1.66.0 python tools/foliate/test_reader.py
```

Pinned foliate-js `78914aef4466eb960965702401634c2cb348e9b1` with the book frame's
`allow-scripts` removed. Chromium 158.0.8127.88 passed state, DOM, typography,
gesture, navigation, spread, CFI restore, invalid-CFI fallback, partial configuration
and touch checks. The hostile fixture exercised the browser layer directly:
script, network, navigation, frame, form and bridge checks passed. Android rejects
active archives earlier. The desktop pass does not verify that Android gate.

### Standalone JVM (not Builder or Android)

Compiled `TrialArchive.kt`, `TrialArchiveTest.kt` and shared `TestBook.kt` with
Kotlin 2.2.20, JDK 21 and the API 36 stub jar. JUnitCore 4.13.2 ran all 13
`org.evsyukov.perigee.reader.TrialArchiveTest` cases successfully. Calling
`TrialArchive.validate(file)` on the generated `trial.epub` and the prior
Foliate probe fixture accepted both. `hostile.epub` failed on the active iframe
in `OEBPS/c1.xhtml`. Replay the same suite with the project dependencies via
`./gradlew -PperigeeFoliate=true :app:testFdroidDebugUnitTest --tests '*TrialArchiveTest'`.

### Rejected variants and fixes before APK assembly

- The archive walk accepted an ambiguous two-rootfile container. The new test
  failed (1 of 13); requiring exactly one rootfile in the container namespace
  with the required media type brought the suite back to 13/13. The null-root
  warning from review was not reproduced: the guard precedes the access.
- The first fragment fixture placed the target next to its chapter heading.
  Moving it 14 paragraphs down exposed a real reflow failure: the page-start
  CFI preserved a different passage after the size change. Keep an explicit
  fragment CFI until the next turn or seek. Assert the passage, not the same
  page prefix; a different line break is expected. The test initially measured
  the union of a paragraph across columns; it now measures the visible fragment.
  The rerun passed, including last paragraph (70) on the reverse crossing,
  forward crossing, separate heading and target, and a 13 px paragraph gap at
  26 px. Exact paths take precedence over ambiguous short names.
- Review found a missing six-byte skip in the SFNT directory, stale font maps
  and a shared session across incoming books. Corrected these, moved full ZIP
  validation off the main thread, and added close/stop position capture. The
  trial hides backup/restore (production backup IDs are not SHA-256), catalogs
  and account entry points. No production backup format change.

### Phone protocol

Only after signed manifest and sandbox checks pass, import the public trial EPUB
from the picker. Try a side tap and swipe, cross a chapter boundary both ways,
compare the chapter heading with its fragment link, then change font, size, theme,
indent, spacing, margin, alignment and hyphenation. Compare the actual paragraph,
not the settings display. Rotate to a spread and back, close and reopen, then kill
the background process and resume. Record first and last words, blanks and repeats.
Use copies only. Do not connect an account. A single session is not sustained reading.

### Why the first APK was larger (not a matched benchmark)

`python3 docs/research/integrated-foliate/apk_size.py perigee-0.8.0-rc6.apk perigee-foliate.apk`
compares the [release control](https://github.com/juev/perigee/releases/tag/v0.8.0-rc6)
(SHA-256 `8370b55eb387181984b5a7386978f2a206a8c8b464c6cd48c1b4066d8e845662`)
with the signed stage 1 artifact below. Both published checksums passed.

| APK bytes | RC6 release | Trial debug |
|---|---:|---:|
| DEX | 3,858,924 | 37,984,332 |
| Native reader | 11,346,900 | 15,470,400 |
| Fonts | 1,719,551 | 1,826,770 |
| Web assets including notices | 0 | 69,670 |
| Other entries | 2,212,033 | 2,756,936 |
| Packaging | 101,907 | 94,007 |
| Total | 19,239,315 | 58,202,115 |

DEX accounts for 87.58% of the difference. Shrinking is enabled for release,
not debug. Both include crengine, with arm64 plus ARMv7 in RC6 versus arm64
plus x86_64 for the trial emulator. All six TTF payloads compared byte-identical
after extraction. This breakdown is not the incremental cost of Foliate: compare
matching variants, ABIs and build settings in stage 4.

### Stage 1 verdict — usable for fixture testing, not a migration

[Source c130504](https://github.com/juev/perigee/tree/c130504a63eddb643618233af56033b2ff6233ef) · [Actions run](https://github.com/juev/perigee/actions/runs/50554630753) · [APK artifact](https://github.com/juev/perigee/actions/runs/50554630753/artifacts/17336955444) · [XML reports](https://github.com/juev/perigee/actions/runs/50554630753/artifacts/17337240470).

`perigee-foliate.apk`: 58,202,115 bytes, SHA-256
`2a853e08b670f7496ed01fb15eb47d724ae209ff2ee391212f26d6b17e6df149`.
Debug certificate SHA-256 `02734e207926a3d312622eba76c3e4cfdff288433e064f98129760d3488bf9ce`.
The downloaded APK passed `verify.py`, `sha256sum -c` and v2 signature verification.
Package, label and all three provider prefixes matched; no INTERNET or OIDC callback.
Both arm64-v8a and x86_64 include the native library. The packaged HTML, reader,
paginator, view, EPUB loader and ZIP module matched the prepared source bytes.

The retained XML shows 13 archive and 9 WebView JVM tests and 8 API 36 emulator
tests without skips or failures. One test used the packaged WebView, turned a
page, waited for persistence and recreated the Compose subtree. The other screen
contract tests did not independently render every setting on Android. The import
test used injected streams, not a third-party provider. Recreate the phone sample
with `python3 tools/foliate/make_fixtures.py OUTPUT_DIR` at that source revision;
`trial.epub` SHA-256 `090cb32c8da55184198037332f07ba32a5a375484ff4c367fce4e16fbee0892a`.

[Ordinary PR CI](https://github.com/juev/perigee/actions/runs/50554666321) passed
build/lint/JVM, app, modules with bookOrbit 3.3.0 and the latest-server probe.
The ordinary app XML contained 219 cases, five skipped (three diagnostic and
two trial-only). No failed-attempt artifact was listed. This is control coverage,
not proof that a web locator syncs to a second client.

No physical device was attached. Real-book coverage, process death, page fill,
actual phone typography and sustained comfort remain open. Next: exercise reading
features against the same isolated host; keep the phone evidence separate.

## 2. Reading features

[Footnotes and coverage](notes.md) · [Search, selection, links, speech and accessibility](features.md).
The same desktop run loaded both modules. The public `notes.epub` also passed
the standalone Kotlin archive validator. The initial Chromium replay reported 56 pages, switched modes and checked
rotation. Review invalidated its no-loss claim: the test counted main-text
markers in whole chapter documents, not the text drawn on each leaf, and
could stop early on a repeated page. Do not treat this count as coverage.

The corrected Chromium replay (`tools/foliate/test_notes.py`, 400 × 800)
reached the terminal leaf after 56 contiguous pages. Concatenated visible ranges
matched the fixture in order, ignoring whitespace, including the full long note.
Separate overlay checks passed. Mutating the collected records to skip or repeat
a leaf, stop early or truncate a sentence failed as intended. These are range
checks, not pixel or phone evidence.

The first indexing test used distinct IDs only. Repeating each href twice in
`tools/foliate/test_notes_edges.py` exposed 256 parses for just 128 resources.
Deduplicating on the pinned reader's section ID yielded 256 unique parses from
600 entries, unchanged on refresh, zero surviving document weak references in
this run. Only the first occurrence is indexed; later copies need ordinary
navigation. Marked notes are excluded from search, even in popup mode. A second
pass used text only for the host popup to keep publisher markup inside sandboxed
frames. The Android host requests popup dismissal on Back and disables volume
turns while it is open. External handoff requires confirmation.

The trial stores both quote endpoints but does not paint persistent quote
highlights. Bookmarks match exact CFIs. Page numbers are not computed for search
results; the sheet now omits the label rather than claiming page 1. The
navigation tests compare JSON-quoted CFIs rather than assuming literal slashes.

An isolated Kotlin replay of the speech callbacks failed with an eight-unit
limit: the old loader returned the whole input. With linked UTF-16 offsets,
limits of 2, 8, 18 and 2000 passed round-trip reconstruction and previous/next
checks on `Visible page text🌍` repeated 350 times without splitting surrogate
pairs. The Android regression in `TrialReaderScreenTest` requests a shorter
first span and checks navigation. This is not an audio playback measurement.
Speech is limited to visible text or a selection; the Android speech
request disables the external provider. A request or a browser accessibility tree
is not proof of audible playback, accurate timing or TalkBack behavior. Compact
footnotes reserve space across a section, even on unaffected pages. A long note
falls back to authored end matter; this does not match native splitting.

### Stage 2 verdict — usable on fixtures, not feature parity

[Source](https://github.com/juev/perigee/tree/69b0723150dd377e219046d1f3b76d6dde579d27) · [Actions](https://github.com/juev/perigee/actions/runs/50559587725) · [APK](https://github.com/juev/perigee/actions/runs/50559587725/artifacts/17338273549) · [XML](https://github.com/juev/perigee/actions/runs/50559587725/artifacts/17338807672) · [Report](https://github.com/juev/perigee/tree/69b0723150dd377e219046d1f3b76d6dde579d27/docs/research/integrated-foliate).

APK 58,322,566 bytes, SHA-256 `e949be16389d66b05bd8be22b07b5c12d2fafda7448dd5edfcccd91c81b327d1`.
Verified checksum, signature, isolated manifest and packaged reader, notes, search and feature JS.
The debug signer differs from stage 1. Do not uninstall the old trial unless its local data can be discarded.

Actions XML: 13 archive and 9 WebView JVM tests, 21 API 36 emulator tests, no skips or failures. Five real packaged WebView tests exercised CSS, footnote modes, selection endpoints, search and accessibility exposure. Desktop range replay reached all 56 fixture pages and rejected skipped, repeated and truncated records. The separate [PR build](https://github.com/juev/perigee/actions/runs/50559591451/job/156006880163) failed Compose lint on resource lookup; the follow-up resolves the copy and translate labels with stringResource before semantics. No Builder or physical-device result. Remaining: phone playback, TalkBack, long reading and layout limitations in the report. Next: compatibility and rollback on copies only.

The [selection label fix](https://github.com/juev/perigee/actions/runs/50561377474)
(`8ad8e87`) passed the same 43 trial cases without skips. The downloaded APK
passed offline manifest, signature and digest checks (SHA-256
`e987faf0bf247d4d133f1ddc8f616f1e463b227dab7c486e798ad5e4855be0b9`).
Its debug signer differs again. This is a regression check, not a required
reinstall or a result for the separate lint job.

[Ordinary CI on the fix](https://github.com/juev/perigee/actions/runs/50561381492)
passed lint and both server jobs. The app suite passed **on retry**: the first
attempt crashed in Compose `SlotWriter.moveSlotGapTo` with an array index error
during `correctedDetailsAreSearchableAndCanBeResetWithoutChangingTheFileValues`.
The same method passed in the final XML. No cause or fix is established here.

## 3. Compatibility and rollback

- [Formats and offline import](formats/README.md): the inventory found 15
  extensions. Only EPUB enters this experiment. The independent JVM run passed
  13 archive tests and 41 fixture expectations including the optional large
  input. The archive parser accepted that valid EPUB; this does **not** prove
  that the importer enforces its separate 32 MiB limit.
- [Local locators](locators/README.md): desktop Chromium resolved five points
  and two quote ranges before and after reflow. The test retained original data
  on conflicts and rollback. Desktop xpointers are constructed, not emitted by
  crengine. The Android test exercises both engines on fixture copies.
- [Isolated bookOrbit](sync/README.md): the offline probe matched the same
  passage in both fixtures. It did not contact a server. Server behavior must
  be read from the separate contract jobs, not from the offline reader APK.

### Corrections after the first stage 3 review

The initial sync probe read the same hard-coded slice twice. Its matching
phrase does not establish locator identity; it is excluded from the verdict.
The first format probe checked accept/reject only, not the rejection category.

A standalone Kotlin replay with the archive validator accepted a different,
valid EPUB at the same path. The reader now checks the SHA-256 of indexed trial
files before reopening the saved row. The same replay refused `changed.epub`
and accepted `valid.epub` with the original ID. `TrialFormatsTest` exercises
this comparison separately from the first copy and from later changes in the
source folder. This checks identity on open, not concurrent file replacement.
The duplicate-import tests now reopen the existing imported row rather than
creating a second partial-MD5 identity. Cache checks compare snapshots to avoid
counting other tests' files.

On the corrected replay, all 41 outcomes, categories, reason substrings and
hashes matched. Six formats still have signature-only coverage. The independent
CFI and xpointer parsers resolved chapter 4, paragraph 16, text node 4, offsets
45–56. Deliberately wrong chapter, paragraph and offset inputs were distinguished
for both grammars. The server tests use a separate synthetic title and restrict
provisioning to the disposable test origin. This is not production sync.

[Stage 3 Android attempt 1](https://github.com/juev/perigee/actions/runs/50563084506/attempts/1)
(`173f624`): assembly and binary checks succeeded. XML contained 13 archive and
9 WebView JVM passes. No Android test result: Maven Central returned HTTP 429
for JUnit Platform engine and launcher 1.13.3 before instrumentation. Retried
only the affected job on unchanged sources.

### Stage 3 verdict — keep the original records; no automatic migration

Both attempts restored the same Gradle dependencies cache in read-only mode
and hit the native dependency cache. The first failure was resolution of POMs
for `:app:unified-test-platform-gradle-work-action`, not a Robolectric SDK
fetch. Restoring a cache did not make this configuration offline-complete.

[Attempt 2](https://github.com/juev/perigee/actions/runs/50563084506/attempts/2)
on `173f624` passed [55 tests](https://github.com/juev/perigee/actions/runs/50563084506/artifacts/17340816692):
22 JVM and 33 emulator, including 9 format and 2 native/WebView locator cases.
The [offline APK](https://github.com/juev/perigee/actions/runs/50563084506/artifacts/17339899858)
is 58,322,566 bytes, SHA-256 `4c4cab208064b4a0fe05ae3e76fb7f966ff00683dcb9a30270080b8c889947c6`.
Signature and manifest verified; debug signer differs from stage 2.

[PR CI](https://github.com/juev/perigee/actions/runs/50563090250) passed all four jobs.
The ordinary app XML recorded 244 cases, including 22 expected diagnostic
or trial skips and no failures; the separate trial run above exercised the
experimental build.
Five Foliate contract cases passed on each disposable server leg
([3.3.0](https://github.com/juev/perigee/actions/runs/50563090250/artifacts/17340328366),
[latest](https://github.com/juev/perigee/actions/runs/50563090250/artifacts/17340501965)).
These include negative results: a local CFI bookmark was rejected, device
progress and server CFI were distinct, and the web quote endpoint did not
supply CFI. Passing these assertions does not mean interchangeable locators.
Proceed to matched comparison, not migration.

### Phone review — open findings before the matched comparison

Owner observations on an earlier trial APK (exact build not established).
These are not emulator results or fixes in `173f624`.

- **Excessive whitespace under justification.** Two owner captures have the
  same line breaks in the sampled region. On the three-word line near the
  bottom, visible horizontal gaps increased from 19 and 16 to 179 and 177
  screenshot pixels. In the following line the three major gaps remained
  18 pixels each. Method: grayscale, scan rows [2270,2345) and [2353,2428)
  respectively; count interior runs of columns with all pixels below 128,
  excluding runs shorter than 14 px. These are ink gaps, not CSS space widths.
  The trial delegates justification to CSS; hyphenation alone did not prevent
  the observed outlier. Compare on synthetic narrow Cyrillic columns, keeping
  justified alignment, reading order, selection and CFI stable. Neither image
  establishes the crengine control or a particular WebView version.
- **Reader unresponsive after switching apps and returning.** Blocking phone
  report. Test touch before backgrounding, stop/resume, focus, unchanged CFI,
  a second turn and the Compose menu. An activity lifecycle test is not an
  actual task switch or a process-death test. No cause established yet.
- **Literata at 100% is too tight.** Owner-selected family; actual glyph source
  not verified. Median row pitch was 63 screenshot pixels: count pixels above
  gray 160 per row excluding 20 px sides, 110 top, 90 bottom; take start deltas
  of runs longer than 18 rows with over 50 bright pixels per row. Thresholds
  80 and 100 gave the same median. Trial maps 100% to 1 em, but compact to
  1.3 em. For normal line height crengine uses the font height (`lvrend.cpp`),
  not necessarily 1 em. No paired phone control yet; do not infer a scaling
  factor from a single capture.
- **Missing page footnote.** A phone capture shows a linked superscript [2]
  but no note below the text. It also confirms that status icons overlap the
  first line. The exact build, placement preference, note length and target
  markup are unknown. Stage 1 had no page-note module. For stage 2 or later,
  compare a short marked note in `notes.epub` with a legacy numeric link and
  inspect tap behavior. Do not treat ordinary numeric links as notes solely
  by appearance. Recheck in dark mode with the page-note setting enabled.
- **System bars remain visible while reading.** The trial does not call the
  ordinary `ReaderSystemBars` controller. Check reading, menu, dismissal,
  status-bar preference and exit back to the library.
- **Margins not respected.** Check the visible first and last lines against
  status/navigation bars and cutouts, both margin settings and orientations.
  CSS column measurements alone do not cover Android window insets.
- **Fonts do not load.** Distinguish bundled faces, local folder fonts and
  downloads. The offline package lacks INTERNET but still offers a download
  action. Do not grant network access. Verify actual font load and rendered
  text change after switching and reopening, not just TTF presence in the APK.

Retest on the final phone build before accepting any of these findings as fixed.

### Android regression baseline

[Trial `68a755b`](https://github.com/juev/perigee/actions/runs/50565676643)
failed three of 37 Android cases. Despite the disabled status preference,
both bars remained visible. The cutout inset was 128 px; the first line was
at 165.76 px, below the required clearance of 128 + 89.18 px. The trial now
uses the same bars and cutout padding as the native reader. A separate
selection check observed one DOM range after clearing. The test could accept
the same visible passage for both asynchronous jumps; it now waits for each
specific CFI before clearing and still requires zero ranges.

Both bundled font switches passed on the emulator. The offline picker now
excludes unavailable files and remote downloads. A stop/resume cycle also
passed, including touch and menu input. This did not reproduce the reported
freeze. Add a task-background/foreground cycle before drawing conclusions.
[Ordinary CI on this baseline](https://github.com/juev/perigee/actions/runs/50565681533)
passed all four jobs. This does not clear the three trial failures.
[Trial `1d46b0a`](https://github.com/juev/perigee/actions/runs/50567634760)
passed on attempt 1: XML shows 37 Android and 22 JVM tests without skips or
failures. Bars, visible margins, selection endpoints, bundled font changes and
touch/menu after task backgrounding all passed. The phone freeze remains
unexplained. This [interim APK](https://github.com/juev/perigee/actions/runs/50567634760/artifacts/17342162087)
precedes legacy note changes. Verified package, offline manifest, v2 debug
signature, both ABIs and 58,323,038 bytes; SHA-256
`ccba94e40b7a304086c3f13b36cf7e1345a9d7fa80ebe08b569a9619c6d60f00`.
The signer differs from each earlier trial; uninstalling a prior trial erases
its own local data. Never uninstall the normal reader for this experiment.

[Ordinary PR CI on `1d46b0a`](https://github.com/juev/perigee/actions/runs/50567638641)
passed all four jobs (build/lint/unit, app, modules with bookOrbit 3.3.0,
and latest bookOrbit), independently of the trial. Neither run includes the
subsequent legacy note changes.

## 4. Matched comparison and decision

[Justification experiment](justification/README.md): 216 desktop paragraph
variants passed text and font checks. On the 240 px column, 14.7% of default
justified gaps exceeded 1 em. Neither `pretty` nor `balance` fixed this;
disabling hyphenation made it worse. Retain the chosen alignment rather than
silently switching to left alignment. This remains a migration blocker.

[Legacy note cases](notes.md): test an explicit note reference pointing to an
unmarked short target with a backlink. This synthetic case does not identify
the markup of the reported phone book. On desktop Chromium the new compact
and popup cases passed, ordinary numeric links retained navigation, and the
56-page terminal text walk, CFI/reflow, search, selection and speech-text
regressions passed. Review nevertheless rejected that first implementation:
it could hide ordinary prose, apply a verified link to a different citation,
and leave search pointing at hidden text. Repeated scans could also exceed
the intended work budget. The first green run therefore does not establish
safe legacy-note support. A second iteration failed on inner fragments,
ambiguous IDs, repeated mapping of descendants and marked-note starvation.
With exact unique root/anchor pairs, visible legacy originals and a separate
work allowance, all four Chromium suites passed again, including the 56-page
walk, fallback navigation, invalid font recovery and hostile-book checks.
Independent synthetic Node review compared the rejected `6cea00f` tree with
`360a62a`: 2,000 citations to a common target required 6,000 rather than
4,010,000 map membership checks; all 2,000 remained recognized. An explicit
cross-file marked note still worked after 220 paragraphs of 920 characters.
These are operation counts, not timings. This is not a retest of the private
book on Android.

[Line-height experiment](spacing.md): the Chromium regression now passes
for both bundled faces. Android and paired phone measurements are separate.

The first APK measurement script rejected the verified stage 3 artifact:
`apksigner` printed `V2 Signer: certificate DN:` rather than the assumed
`Signer #1 certificate DN:`. After correcting the parser, the same signed APK
passed (58,322,566 bytes, both native ABIs). A separate negative test exposed
removal of existing output; the harness now refuses non-empty destinations.
After the initial 25 checks, negative cases exposed unsafe symlink parents,
duplicate Gradle task headers and insufficient native-build evidence. The
revised harness checks every path before cleanup and requires both per-ABI
build execution and fresh libraries. All 32 comparison self-checks passed
locally. These are not build timings.

### Packaged retest after legacy-note changes

[Trial `f3addcc`, attempt 1](https://github.com/juev/perigee/actions/runs/50569405594/job/156037572041)
failed two of 37 emulator tests; all 22 JVM tests passed. The separate
[XML and per-test logcats](https://github.com/juev/perigee/actions/runs/50569405594/artifacts/17343086990)
show different boundaries:

- `accessibilityExposesRegionFrameLabelAndBookText` passed its DOM checks but
  found neither the expected paragraph nor the title description in a visible
  Android accessibility node within 20 s. Total case time 27.363 s vs 5.260 s
  on `1d46b0a`. This is not a TalkBack result.
- `pageTurnsAndMenuStillRespondAfterStopAndResume` turned the first page and
  reached STOPPED, RESTARTED, STARTED and RESUMED on the same activity, then
  timed out waiting 10 s for window focus at line 800 (15.437 s vs 8.445 s
  total). No subsequent page turn, real task return or menu check ran in that
  case. Logcat did not establish the focus owner. This neither demonstrates
  nor rules out the phone freeze.

The [binary](https://github.com/juev/perigee/actions/runs/50569405594/artifacts/17342608449)
passed offline manifest and signature verification and matched the four host
assets, but is not an accepted run. Preserve the deadlines and assertions;
record window state, input owner and last accessibility root/WebView counts
on failure. The new scenario-resume poll reads focus directly on the UI
thread instead of waiting for Compose idle first, as the real task-return
poll already did. No application code changed. A later pass alone cannot
explain either timeout.

[Ordinary CI on `f3addcc`](https://github.com/juev/perigee/actions/runs/50569409370)
passed all four jobs on attempt 1. The ordinary app XML contained 248 cases,
26 skipped and no failures or errors. Five trial sync contracts passed on
each bookOrbit leg. A temporary HTTP 502 interrupted status observation,
not the CI jobs. This does not supersede the failed trial above.

[Diagnostic trial `778d78e`, attempt 1](https://github.com/juev/perigee/actions/runs/50573773456/attempts/1)
passed 22 JVM cases but the instrumentation process crashed during activity
teardown in `bookmarksToggleThroughTheExistingMenuAndLibrary`. Logcat shows
`ArrayIndexOutOfBoundsException` (length 640, index 643) in Compose
`SlotTableKt.groupSize` via `CompositionImpl.dispose`. The two target
checks did not complete; this is neither evidence of bookmark data loss nor
an explanation of the previous timeouts. [Ordinary CI](https://github.com/juev/perigee/actions/runs/50573776644)
passed all four jobs independently. The trial was retried without source changes.

### Stage 4 phone handoff — `778d78e`, attempt 2

[Run](https://github.com/juev/perigee/actions/runs/50573773456/job/156093644927) ·
[Isolated APK](https://github.com/juev/perigee/actions/runs/50573773456/artifacts/17350686365) ·
[Test reports](https://github.com/juev/perigee/actions/runs/50573773456/artifacts/17349978718).
All 37 emulator and 22 JVM cases passed with no skips, including bookmarks,
Android accessibility text and task return with touch and menu input. The
retry does not explain the teardown crash, prior timeouts or phone freeze.
The new legacy edge cases were exercised in desktop Chromium, not on hardware.

Verified the APK against its checksum, v2 debug signature, isolated offline
manifest, both ABIs and the four host HTML/JS assets from the tested tree.
`perigee-foliate.apk` is 58,326,270 bytes, SHA-256
`9ba4497e316d56a76ec40c7bc343f2e7ae95d58e27c2e5cea09bf6e5866aff33`.
Use this artifact, not the failed first attempt or either benchmark APK.
The trial signer changed; removing an old trial deletes its private data.
Leave the regular app installed. The standalone archive validator accepted
`trial.epub`, `notes.epub` and `notes-edges.epub`. For the latter use chapter
four for reciprocal links and chapter five for overflow. Next: run the physical
protocol below. No acceptance on a physical device is inferred from CI.

### Phone follow-up: theme and face changes do not reach the chapter

The owner reported no visible change after selecting another theme and font.
The upper strip was beige, but the page remained white with black sans-serif
text. This is one observation, not evidence of the book's markup, exact build
or provider version. The earlier font probe measured a body-level sample;
it could pass while nested text ignored the settings.

`tools/foliate/test_reader.py` now opens a synthetic EPUB with inline
`!important` paper, ink and face declarations. Before the fix Chromium 158
returned white body and paragraph, black ink and `sans-serif` after a dark
switch. Inline important declarations outranked the reader's layered CSS.
Demoting those three properties on chapter load leaves them as fallbacks
and preserves italic emphasis. No book file or text node is rewritten.
The same live dark/light switches passed with transparent paragraph paper,
matching text and body colors, and italic Cyrillic text widths of 217.58 px
(Literata) and 192.55 px (PT Serif) at 18 px. All four desktop suites passed, including the 56-page text walk,
legacy note fallback, search, selection, CFI round trips and speech text.

A second regression, exposed by review after the inline fix, produced the
same white page and black sans-serif text for a chapter with no `head`.
`configure()` returned true but the pinned paginator never created its style
slots. The host now supplies a fallback stylesheet only in this case, appending
a head after the body in the live document so its element index stays fixed.
Both chapters passed both theme and font switches. CFIs generated from the
original detached chapters resolved to the same italic text after each switch.
A later run failed during the pitch test and another during the styled test.
Capturing the full error stack traced a resize to `paginator.js:430` →
`render` → `columnize` → `setStylesImportant(doc.body, …)` with a null body.
The regression detaches and restores the synthetic body synchronously while
calling the same render entry point. It reproduced the error. The trial now
skips only body-less renders; upstream still performs its own initial layout
on load. A 24-iteration alternating Chromium replay passed after the guard.
This is not proof of the cause on the phone. The Android probe now reads the
actual italic range instead of a temporary body sample. Its JavaScript in
Chromium measured 253.89 → 234.36 → 253.89 px for Literata → PT Serif →
Literata. This is not Android evidence. Pinned asset verification and all four
Chromium suites passed together after the resize guard.

Rebuild the public probes from the repository root with Playwright installed:

```sh
PYTHONPATH=tools/foliate python3 - <<'PY'
from pathlib import Path
from test_reader import make_spacing_fixture
out = Path('theme-fixtures')
out.mkdir()
for missing in (False, True):
    make_spacing_fixture(out, styled=True, headless=missing)
PY
```

`styled.epub` SHA-256 `aa1dd18f5eb46786700fabaa0ab7bf380f09fe381191136d35c0f4981945b84e`
and `no-head.epub` SHA-256 `9035f51e719a5f9ea391d310413df21cebf9be4b4709c7ff6366e317defabfa6`
passed the standalone archive validator. On hardware compare both probes and
the plain fixture before retesting the affected book. The cause on that book
remains unverified. Explicit reader custom CSS can still override the theme.

### Theme and font retest — `7fa6903`

[Trial APK](https://github.com/juev/perigee/actions/runs/50593952609/artifacts/17353136974) · [Test XML](https://github.com/juev/perigee/actions/runs/50593952609/artifacts/17352779678) · [Reproduction](https://github.com/juev/perigee/blob/7fa69030d1d7e1c32ef0dcbee39e53a2bba7df55/docs/research/integrated-foliate/README.md#phone-follow-up-theme-and-face-changes-do-not-reach-the-chapter).

37 emulator and 22 JVM cases passed on attempt 1. The packaged WebView test switched Day to Night and Literata to PT Serif and back on nested italic text with inline overrides in a chapter without a head. Verified offline manifest, v2 signature, both ABIs, host assets and SHA-256 `61d3143bd565d4f0ac96d1de0a56081c6e371fbf82d00b227ee8d3a835b659bf` (58,326,826 bytes). The signer differs from the prior trial; uninstalling that trial erases its local data. This supersedes the earlier phone APK.

[Ordinary CI](https://github.com/juev/perigee/actions/runs/50593955723) also passed all four jobs on the first attempt, including both bookOrbit legs.

Physical retest is owner-operated, without a direct device connection. The original book remains unverified. No private material has been included in the fixtures.

### Phone follow-up: appearance changes take effect only on reopen

The owner reports that closing and reopening the book applies the selected
settings. The visible mismatch is therefore not explained by persistent book
styles alone. Opening sends the current settings directly to `trial.open`.
In an existing session the host records `lastSettings` immediately after
dispatching `configure`, without checking completion. The JS handler can
roll back on error, and Android hides such errors when the reader is ready.
This is a confirmed gap in error handling, not yet proof of what happened
on the phone. The previous packaged test wrote preferences directly rather
than using the settings panel. Test the menu path on the same WebView and
verify the displayed text before reopening. No direct phone connection needed.

[Android baseline `c66c65d`](https://github.com/juev/perigee/actions/runs/50597908234/artifacts/17354787934):
60 of 61 cases passed. The real menu → Night → Fonts → PT Serif → dismiss
path passed on the same WebView. With the first configure Promise deliberately
returning false, the second test failed: paper was still white, text black,
width 194.80 px, one loaded face. This reproduced missing recovery, **not**
the cause of the owner's first rejection or delay. The proposed change waits
for readiness, observes Promise completion by revision, coalesces changes
and retries a rejected update once. An unanswered update must not flood the queue.

[Android `9d3bde4`](https://github.com/juev/perigee/actions/runs/50599707952/artifacts/17355742275):
61/62 passed. The packaged one-time rejection recovered on the same WebView;
the simulated late rejection, bounded second attempt and manual retry passed.
The sheet test timed out **before** changing any settings: one centre tap did
not expose the reader menu within ten seconds. At timeout the activity was
resumed and focused and the WebView was visible and focused. This does not
establish input focus at tap time. No cause inferred; do not count this as
an end-to-end pass or a verified fix on the owner's book.

### Optimized engine-free experiment

Use `foliate-release.yml` for two alternating matched cold and incremental
F-Droid release pairs on one runner (arm64-v8a and armeabi-v7a, warm dependencies,
no build cache). The measurement flag restricts the application to fdroidRelease
and uses a disposable Android test signing key, not production credentials.
Only the trial uses `-PperigeeFoliateRelease=true`; skip CMake, native keep
rules and generated CSS/hyphenation data at source. Keep the six font assets
and Kotlin types used by the shared UI. Keep the existing bounded trial EPUB
import and filename-based library title. The reader gets its title from Foliate.
No native glyph-coverage filtering in this variant. Never install the control.

A separate `foliate-release-smoke.yml` job builds x86_64 without the crengine
submodule to check launcher, DocumentsUI import and reading on an API 36
emulator. This is not the timed ARM binary or a physical phone measurement.
The old debug numbers below cannot answer the release-size question.

[Ordinary CI on `9d3bde4`](https://github.com/juev/perigee/actions/runs/50599711915)
passed all four jobs on attempt 1. This does not replace the two trial checks.
`096e4de` changes only the DocumentsUI smoke harness, its tests and notes;
the application sources match the measured release.

[Trial rerun `096e4de`](https://github.com/juev/perigee/actions/runs/50603324788/artifacts/17356559456)
ended early during `searchUsesTrialFeatureAndResultsGoToCfi`: Compose
`SlotTable.clear` → `CompositionImpl.dispose` threw an index error while
tearing down the activity. The packaged sheet test did not run. Explicitly
wait for sheet removal and Compose idle after search navigation, and for window
focus and Compose readiness before the single centre tap in the settings test.
These are test synchronization changes, not a diagnosis of the Compose crash.
See the [separate release smoke log](release-smoke/README.md#documentsui-regression).

[Release smoke `50a5e82`](https://github.com/juev/perigee/actions/runs/50604830605/job/156147740066)
passed on attempt 1 in 7m13s. The [evidence and UI dumps](https://github.com/juev/perigee/actions/runs/50604830605/artifacts/17357139952)
confirm that an x86_64 R8 trial built without the crengine checkout launched,
imported the public `trial.epub` through DocumentsUI and opened a WebView.
The menu showed “Perigee Trial Fixture”, Search, Contents, Settings and “1 of 1”.
The position is a UI indicator, not evidence of a correct page count. The app
sources match `9d3bde4`; this is not an execution of the ARM binary.

[Integrated debug `50a5e82`, attempt 1](https://github.com/juev/perigee/actions/runs/50604830631/artifacts/17357592822):
61/62 passed, including the real settings sheet, one-time rejection recovery,
late rejection/manual retry and search navigation. The accessibility probe
timed out after 20 seconds with one application root and two visible WebView
nodes but no matching paragraph text or title description. Window focus and
visibility alone do not guarantee Android access to the book. This does not
establish TalkBack support or identify the cause of the intermittent failure.

[Attempt 2](https://github.com/juev/perigee/actions/runs/50604830631/attempts/2)
failed before instrumented tests: Maven Central returned HTTP 429 resolving
JUnit Platform 1.13.3 for the test runner. It neither confirmed nor disproved
the accessibility timeout. [Ordinary CI](https://github.com/juev/perigee/actions/runs/50604833943)
passed all four jobs. These results predate the format expansion.

### Matched ARM releases — `9d3bde4`

[Run](https://github.com/juev/perigee/actions/runs/50599708044/job/156131614909) · [Measurements and build logs](https://github.com/juev/perigee/actions/runs/50599708044/artifacts/17356340977) · [APKs](https://github.com/juev/perigee/actions/runs/50599708044/artifacts/17356385647) — install **only `trial-release.apk`**, never the ordinary comparison control.

| Metric | crengine | Foliate without crengine | Reduction |
|---|---:|---:|---:|
| Signed APK, bytes | 19,239,667 | 6,561,085 | 12,678,582 (65.9%) |
| Median clean build, seconds | 254.251 | 147.3605 | 106.8905 (42.0%) |
| Median incremental build, seconds | 105.594 | 100.781 | 4.813 (4.6%) |

Same runner, `:app:assembleFdroidRelease`, arm64-v8a + armeabi-v7a, R8 and resource shrinking, disposable test key, warmed dependencies and offline timed builds. The cold pair order was control/trial (259.583/150.688 s), then trial/control (144.033/248.919 s). Incremental runs used the same temporary `PlainHttp.kt` edit after each cold build (control/trial 109.805/99.715 s, then trial/control 101.847/101.383 s). The second incremental pair went the other way. Two repeats do not establish a reliable incremental speedup. The task time excludes runner setup and prewarming.

Both cold builds of each variant matched the corresponding downloaded APK SHA-256. Verified both signatures, the offline trial manifest, host assets and all six identical TTFs. No trial engine build or `libperigee_engine.so`; other AndroidX/DataStore libraries remain. Native engine entries account for 11,346,900 bytes removed, generated engine data another 1,240,938 bytes. Web assets add 80,928 bytes. The smaller APK is an EPUB-only experiment with fewer capabilities. This does not measure installed size, WebView memory, reading speed or battery life and does not reverse the migration decision.

- Trial `0.8.0-rc6-foliate-r8-9d3bde4`: `8258ed66f01fbc1b47cc76e5329adf4ef8ce74fa712e01b101609eac1b81ce91`
- Control (not for installation): `9196b836a09040245b3419307f86f04c89a9f3376cd91b10ed967f5372fc7105`

The test signer changed. Removing the earlier trial deletes its local data. The ARM binary has not been tested on a physical phone; a separate x86_64 smoke run is not equivalent.

### Debug cross-check on the release experiment source

[Measurements](https://github.com/juev/perigee/actions/runs/50599707968/artifacts/17355014308)
for `9d3bde4`: eight timed builds, two alternating pairs, medians in seconds,
arm64-v8a and x86_64. Both debug APKs still contain the engine and both
cold builds of each variant verified fresh native outputs. Do not compare
timings across runners or interpret these as engine-free release sizes.

| Debug | Cold | Incremental | Cold APK bytes |
|---|---:|---:|---:|
| control | 167.443 | 15.0475 | 58,230,339 |
| trial | 169.4855 | 15.304 | 58,326,826 |

### Matched result — no demonstrated speedup

[All eight timed builds, methods, signed hashes and artifacts](matched-builds.md)
from `1d46b0a`: the control and trial both rebuilt crengine for both ABIs.
Cold medians were 249.322 vs 249.997 s and incremental medians 22.363 vs
22.956 s. The trial added 92,699 bytes to the signed debug APK. The cold
difference changed sign across repeats. Do not extrapolate to a build that
removes the native engine, or to reading performance.

### Decision: retain crengine

Even a faster debug build would not justify switching. The trial can only
open EPUB. It still needs native code, and the locator bridge has evidence
only for controlled documents. Search, selection, accessible speech and
page notes would need maintenance across the pinned JS code, changing system
WebView providers and the Compose host. Keeping two readers permanently
would also require two position and annotation contracts. Neither a second
paginator nor a faster build resolves the format and data risks. Do not
migrate saved work or enable this path by default.

Keep the [existing licence notices](../../../NOTICE) for the native engine
(GPL; see the [project's upstream qualification](../../../README.md)) and
bundled faces (OFL 1.1). The trial adds [pinned sources and notices](../../../tools/foliate/README.md)
for foliate-js (MIT) and zip.js (BSD-3-Clause); it does not remove native
redistribution obligations. Recheck notices and patch provenance before
any distribution decision.

### Remaining physical comparison — not measured

Use only an already installed ordinary reader and the isolated trial,
not the benchmark control APK. Start with the public fixtures. Match the
book bytes, passage, face file, measured glyph size, margins, light level,
orientation, refresh rate and power mode. Record Android and WebView version,
app revisions, thermal state and deviations, not device IDs. Disable sync;
use only disposable local copies. Stop if content is missing or input freezes.

1. Alternate order AB/BA for five pairs. Separate cold process start from warm
   reopen. On an external high-frame-rate recording, count from tap to the
   first stable readable page and from turn gesture release to settled text
   for 20 turns per run. Report median, range, p95 for turns and frame period.
2. Sample process PSS after load and after those turns with `adb shell dumpsys
   meminfo <package>`; record WebView renderer PSS separately when attributable.
   Do not count a shared renderer twice or compare host-only PSS as total RAM.
3. Compare equal-duration unplugged reading blocks, same starting charge band
   and brightness, repeated in reverse order. Record elapsed time, charge
   counter deltas if supported, otherwise percentage-point resolution. A change
   below that resolution is inconclusive. Do not reset device-wide statistics.
4. Compare breaks, bottom gaps, note placement, justification and line pitch
   at the same passage. Check touch and menu after switching apps, rotation,
   cold reopen and background process death. Verify TalkBack and actual speech.
   Keep nightly comfort notes over several evenings separate from timing data.

No connected ADB device was available here. Earlier owner reports do not
supply these paired measurements. Next: retest on the identified APK; keep
the migration decision closed to production unless separately authorized.
