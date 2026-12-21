# Integrated Foliate stage 2 — reading features

Issue [#337](https://github.com/juev/perigee/issues/337), stage 2 ("Reading
features").  Desktop-only experiment on top of `c130504`; no production switch,
no account writes, no private books.

## Scope and files

New files in this stage:

- `app/src/foliate/assets/features.js` — `installFeatures(view, go)`.
- `tools/foliate/test_features.py` — Playwright feature test on the public fixtures.
- `docs/research/integrated-foliate/features.md` — this report.

`reader.js` imports `features.js` right after
`await view.open('/book.epub')`, calls `installFeatures(view, go)` before
`view.init()`, exposes the returned object as `window.trial.features`, and merges
`features.state()` into `window.trial.state()`.

Pinned upstream: foliate-js
`78914aef4466eb960965702401634c2cb348e9b1`, tarball SHA-256
`4878cd5f04073af5046ea543da73a963a7f9e1a4b30ddc63ac86cea5adf02f38`.
`tools/foliate/fetch.py` now also pins `search.js` SHA-256
`31e846bdc095a645de0e94f7baa2c9e136561a363a2f774d4032e72cfa1fb0ef`; features
uses its `search()` matcher on detached section documents.  `tts.js` is not
vendored and was not edited; `speechText()` is implemented locally from the
visible page range so the host can hand text to Android TTS without importing
`view.initTTS()`.  `fixed-layout.js`, `search.js` through `view.search()` and
other optional upstream modules are not required by these features.

## Features contract

`installFeatures(view, go)` returns an object whose `state()` has exactly these
keys:

```js
{
  selection: null | { start, end, text }, // collapsed CFI endpoints + exact text
  canGoBack: boolean,                     // internal-link return history
  external: string | null,                // http(s) URL awaiting host handoff
  results: [{ cfi, text }],               // latest search excerpts
  searching: boolean,
}
```

Methods:

- `search(query)` — asynchronous, returns the result array; sets `searching`
  synchronously before the first await.  Empty/whitespace query clears results.
  Query is trimmed and capped at 128 characters; results are capped at 100.
  Searches detached `section.createDocument()` documents with the pinned
  `search.js` matcher (case/accent base, locale from the section document),
  builds 50-character context excerpts around each match (including across text
  nodes), and returns `epubcfi(...)` ranges from `view.getCFI()`.  A newer search
  supersedes an older one; stale results are discarded.  The rendered book DOM
  is never touched.  Cumulative traversal is bounded across the whole search:
  at most 256 unique spine sections, 100 000 text nodes and 2 000 000 UTF-16
  characters are examined; a repeated spine entry with the same `section.id`
  is searched once, so its matches/CFIs are not duplicated.  Text inside EPUB
  marked notes (`epub:type` `footnote`/`note`/`endnote`/`rearnote` or `role`
  `doc-footnote`/`doc-endnote`) is explicitly excluded from search results in
  both compact and popup modes, so a hidden compact note can never surface as
  an unviewable CFI; note text remains reachable through its citation/popup or
  authored end matter.
- `back()` — pops one internal-link origin CFI and awaits `go(cfi)`.  Returns
  `false` when the stack is empty or navigation fails.  Does not record itself.
- `clearSelection()` — removes the selection from loaded section documents and
  clears `selection`; returns `null`.
- `clearExternal()` — clears `external`; returns `null`.
- `speechText()` — synchronous, returns whitespace-normalized authored body
  text of `view.lastLocation.range` (the visible page range), excluding hidden
  compact note text and note overlay/measure nodes, or `''` before layout.
- `state()` — returns the snapshot above; refreshes `selection` from the loaded
  documents so a call immediately after a programmatic selection is current.

### Behavior and safety

- **Selection quotation.**  A non-collapsed selection is converted to two
  collapsed CFI point ranges (`range.cloneRange()` collapsed to start and end)
  and the exact `range.toString()` text.  Both endpoint CFIs were resolved back
  to the document and reconstructed to the same selected text, including a
  selection crossing two adjacent text nodes (`span#target` plus its following
  text node).  Selection state also updates from each section document's
  `selectionchange` event.  Selections are only accepted when both endpoints are
  inside the authored `<body>` and the filtered authored-body text equals
  `range.toString()`.  A selection inside a compact note overlay slot
  (`[data-notes-slot]`/`[data-notes-measure]`, temporary nodes outside `<body>`)
  or one crossing/covering a hidden compact note (`[data-notes-hidden]`) is
  rejected (`selection` stays `null`), so no temporary overlay CFI and no hidden
  note text can enter a quote.  Visible authored selections still work and
  resolve exactly.
- **Internal link return history.**  A `link` event for a non-external,
  resolvable href records the current `view.lastLocation.cfi` before foliate
  navigates.  `back()` restores that CFI through the parent `go(cfi)` and returns
  to the original page fraction and visible text.  External and unresolvable
  links do not enter the stack.
- **External handoff only on explicit gesture.**  `external-link` is always
  cancelled with `preventDefault()`, so foliate's `globalThis.open()` branch is
  never reached.  A capture-phase `click` listener records a link only when
  `event.isTrusted` is true; the external handler consumes that gesture within
  1500 ms and stores only a parsed `http:` or `https:` URL.  Synthetic
  `.click()` calls, directly dispatched `external-link` events, and
  `javascript:`, `data:` and `file:` hrefs leave `external` null and never call
  `window.open`.  `clearExternal()` is the explicit host acknowledgement/clear.
- **TTS visible page text.**  `speechText()` uses the paginator's visible range
  (`view.lastLocation.range`) rather than the whole chapter; whitespace is
  collapsed to single spaces.  Because the paginator's range endpoints can span
  a hidden compact note in DOM order even when it is off-screen, `speechText()`
  walks the range's text nodes inside `<body>` and skips
  `[data-notes-hidden]`, overlay/measure nodes, scripts/styles/noscript.  A
  hidden note between two visible paragraphs therefore does not leak into
  speech text while both visible paragraphs remain.  On the public fixture the
  first page contains the opening prose but not the final paragraph marker
  `(70)` or `Chapter Three`; moving to chapter 2's target returns `The evening
  came down quietly…`.
- **Accessibility.**  The host `foliate-view` gets `role="region"` and
  `aria-label` set to the book title (if not already present); each book iframe
  gets `title` and `aria-label` from its chapter heading (e.g. `Chapter One`,
  `Chapter Two`); the document language remains the book's (`en` in the
  fixture).  These are attributes on the host view/frame elements, not edits to
  the book document.  Chromium's accessibility tree exposes the frame title and
  the book text in the child frame.
- **Standard document DOM kept intact.**  Search parses detached section
  documents; selection, link history, external handoff, speech text and
  accessibility do not rewrite, wrap, remove or reorder book nodes.  Tests
  compare `doc.body.innerHTML` before/after search, selection clearing and
  endpoint navigation.  No privileged JavaScript bridge is added.
- **Explicit hidden-note search exclusion (tradeoff).**  Rather than mapping a
  hidden-note match to a visible citation or popup, search omits all EPUB marked
  note elements in every mode, including authored end matter that happens to be
  visible.  This guarantees no result CFI points into hidden/overlay-only text;
  note text is still available via compact slots, popup, or ordinary end-matter
  navigation.  The traversal caps likewise mean very large books past the
  section/node/character budget are not fully searched; these are deliberate
  experiment tradeoffs backed by the tests above.

## Reproducible commands

From the repository root:

```sh
python3 tools/foliate/fetch.py
python3 tools/foliate/fetch.py --check
CHROME=/path/to/chromium uv run --with playwright==1.66.0 python tools/foliate/test_features.py
CHROME=/path/to/chromium uv run --with playwright==1.66.0 python tools/foliate/test_reader.py
```

Fixtures are generated deterministically by `tools/foliate/make_fixtures.py`
from public synthetic text: `trial.epub` (nested TOC, fragment target, internal
and external links, paginated prose) and `hostile.epub` (active/network
attempts).  `tools/foliate/test_features.py` additionally builds two public
synthetic feature fixtures in its temporary directory: `repeat.epub` (one
chapter file repeated in the spine) and `midnote.epub` (a marked compact note
between two visible paragraphs, for hidden-text filtering); it also builds
`notes.epub` with `tools/foliate/make_notes_fixtures.py` to exercise real
compact/popup notes and overlay slots.  No private book, capture, credential or
device identifier is used.

## Evidence — desktop Chromium, not Android

Environment: Linux Chromium `158.0.8127.88` via Playwright `1.66.0`, headless
desktop browser, 400×800 viewport.  This is not Android WebView, Java,
process-death, physical TalkBack or hardware TTS.

`tools/foliate/test_features.py` passed on the public fixtures:

```text
search: 100 results/excerpts, CFI navigation, cancellation OK
search: rendered book DOM untouched OK
search: cumulative traversal bounds and repeated spine OK
selection: exact text, both endpoint CFIs, round trip, clear OK
hidden notes: quotes/speech/overlay CFIs and search exclusion OK
links: internal return history, external handoff on gesture only OK
external: javascript/data/file rejected, http/https only OK
speech: visible page text synchronous; accessibility attributes/tree OK
Foliate trial features: desktop browser test passed
```

Observed assertions:

- Search `PIER` finds the public passage excerpt around `came out on the pier`
  with `The lamp` context and `…` truncation; `TWILIGHT` finds the chapter 2
  paragraph and its CFI navigates to `The evening came down quietly…`; a
  superseded `the` search does not replace the newer `harbour` results.
- Traversal bounds: on `repeat.epub` (spine `c1, c1, c2`) `search()` returns
  exactly one `REPEATED_SPINE_TOKEN` result and each distinct section document
  is created once.  With 400 synthetic sections, `LAST_FAKE_SECTION_TOKEN` in
  section 400 is not returned and at most 256 section documents are created.
  With three 700 000-character sections, the token at the start of section 3
  is found while the token after 2 000 000 characters is not, showing the
  cumulative character budget; the earlier repeated-spine run without dedupe
  returned the same match twice (test-first RED).
- Selection of `twilight. The sun set behind` across two adjacent text nodes
  returns exact text plus distinct start/end `epubcfi(...)`; resolving both
  endpoints reproduces the selected text; `go(start)` and `go(end)` bring the
  corresponding passage into view; `clearSelection()` empties the document
  selection and state.
- Hidden/overlay note boundaries: on `midnote.epub` compact mode hides `fn1`
  (`data-notes-hidden`); the paginator's `lastLocation.range.toString()` still
  contains `HIDDEN_NOTE_TOKEN` between the two visible paragraphs, but
  `speechText()` contains `BEFORE_HIDDEN_TOKEN` and `AFTER_HIDDEN_TOKEN` and no
  hidden token.  Selecting across the hidden note or inside it yields
  `selection = null`; selecting the visible second paragraph yields exact text
  and resolvable endpoints.  On `notes.epub` compact mode, selecting an overlay
  `[data-notes-slot]` note clone yields `selection = null` (before the fix it
  produced an `epubcfi(/6/6!...)` pointing at the temporary `html` child
  slot).  Searching `NOTE_` on `notes.epub` returns `[]` in both compact and
  popup modes (explicit exclusion of marked notes), while a visible body
  phrase still returns results.  The pre-fix implementation walked marked
  note text and overlay nodes, so explicit exclusion is what keeps hidden note
  matches out of results.
- A trusted mouse click on `#external-link` sets
  `external = https://example.invalid/external` without changing `location.href`,
  requests or `window.open`; synthetic click/direct event does nothing;
  `javascript:alert(1)`, `data:text/html,unsafe` and `file:///etc/passwd` are
  rejected; `http://example.invalid/http` is accepted.  `clearExternal()` clears.
- A trusted click on `#to-target` increases the fraction by more than 0.2,
  sets `canGoBack`, and `back()` restores the exact original CFI, fraction and
  visible chapter text; a second `back()` returns `false`.
- `speechText()` is synchronous and returns normalized visible text, excluding
  off-page fixture text; `next()` changes it; the chapter 2 target returns its
  passage.  Accessibility attributes and the Chromium AX tree were checked.

`tools/foliate/test_reader.py` also passed with features installed (stage 1
regular/restore/touch/hostile checks), showing the new module does not regress
the prior desktop reader.  The final runs used the real `notes.js` in the
integrated worktree (an earlier isolated run while `notes.js` was pending used a
scratch route for that module only; it is not part of the test).  No Gradle
build was run by this task.

## Verdict and open gates

- **Verdict (desktop assets):** stage 2 JS features are implemented and verified
  in desktop Chromium on the public fixtures with the integrated `reader.js` and
  `notes.js`; the host contract is ready for Android WebView testing.
- **Remaining gates:** actual Android WebView behavior, phone gestures, system
  TTS reading `speechText()`, TalkBack/hardware accessibility, process death and
  Android TTS/selection behavior remain unverified here.  These desktop results
  are not a phone or release result.
- **Next action:** run the Android checklist on the signed debug
  build; keep the desktop scripts in the PR as repeatable evidence.
