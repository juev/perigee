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
