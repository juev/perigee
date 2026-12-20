# Footnotes in the integrated Foliate trial (#337, stage 2)

Worktree based on stage 1 `c130504`. This work is not a
production switch or a general footnote engine. It adds an experiment module
and public fixture replay for the two Perigee footnote modes in the integrated
reader. No account, private book or sync path is involved.

## What is implemented

Implementation and replay:

- `app/src/foliate/assets/notes.js` exports
  `installNotes(view, getSettings)` and returns `{ refresh(), closePopup,
  popupOpen, mode }`. The reader wires it once after `view.open()` and calls
  `refresh()` after initial load and configure; the parent wiring also runs
  `features.js` in the same reader.
- `tools/foliate/make_notes_fixtures.py` generates the deterministic public
  `notes.epub` fixture (6,279 bytes, SHA-256
  `6836d5115b2f1b200802a9928ed4d72140567a0e3eeb601e0e9c3dd7275eab09`).
- `tools/foliate/test_notes.py` replays the integrated reader in desktop
  Chromium with `notes.epub`.  `tools/foliate/test_notes_edges.py` uses a
  separate `notes-edges.epub` built by `build_edges_epub()` in
  `make_notes_fixtures.py`, so the stage-2 fixture and `test_notes.py` stay
  unchanged.  Its fourth chapter covers legacy unmarked note paragraphs
  targeted by `epub:type="noteref"` and `role="doc-noteref"` with their own
  backlinks, plus negative plain HTML `type`, bare div, wrapper with extra
  prose, self-reference, shared enclosing block id, plain type marked
  paragraph, second unmatched link, ordinary numeric, missing-backlink and
  over-long targets.  Its fifth chapter holds six individually fitting legacy
  targets cited from one line to exercise stack overflow fallback.
- Section indexing is bounded on first refresh: at most 256 unique section
  documents, with a 200,000-element work estimate for the main index and an
  independent 200,000-unit allowance for optional legacy scans, candidate
  nodes, raw text and estimated serialization. These are work proxies, not
  heap or time limits. Each document is discarded after extracting
  note ids, descendant-id mappings, sanitized note markup/text and anchor
  hrefs; no parsed section document or book element is retained in the index.
  Legacy candidates are looked up through per-section maps of candidate ids
  only, never descendant ids. Both endpoint ids must be unique. Sections
  beyond either bound stay unindexed and keep ordinary authored links.

Compact mode (`settings.footnotes === true`):

- Notes marked with EPUB `epub:type` `footnote`/`note`/`endnote`/`rearnote`
  or `role` `doc-footnote`/`doc-endnote` are found in detached section
  documents. Links resolving to those notes are citations; a link to any
  descendant id inside a marked note resolves to the enclosing note root, and
  `data-notes-for` always carries that root id. Cross-file links load the
  target note metadata from its indexed section record.
- Legacy unmarked notes are recognized only after both sides verify.  The
  citation must be an exact explicit `epub:type="noteref"` token or ARIA
  `role="doc-noteref"` anchor with its own `id`; plain HTML `type` is ignored.
  The target must resolve to a short unmarked block: a simple `p`/`li`, or a
  `div`/`section`/`aside`/`blockquote` wrapper containing exactly one direct
  `p` with only whitespace or comments around it (no other prose).  Target
  text is at most 1,000 normalized characters, contains no marked note, and
  carries a backlink resolving to that citing anchor's own `id` (a shared
  enclosing block id does not count).  A target that contains the citing
  noteref or points to itself is rejected.  Only the matched explicit anchor
  cites a legacy target; a second explicit link to the same target without its
  own matching backlink keeps ordinary navigation.  Original legacy targets
  are never hidden: the authored element stays visible and searchable in the
  end matter, and a fitting compact clone repeats its text in the overlay on
  the citing leaf.  Only marked note roots use `data-notes-hidden`.
- A fitting note is cloned into an absolutely positioned slot outside
  `<body>`, aligned to the citing leaf in the book's horizontal page strip.
  Multiple different notes on one leaf stack in citation order; multiple
  citations of the same target on one leaf share a single wrapper. Note text
  uses 80 % of the main-text size and line height (observed 14.4 px / 21.6 px
  from 18 px / 27 px, and 20.8 px after configuring 26 px). Internal links in
  a cloned note, including backlinks, are rebased from the source section to
  the destination section (for example `#c2-citation` in a chapter 2 note
  cloned onto chapter 1 becomes `c2.xhtml#c2-citation`).
- The original note stays in place in the body with only a
  `data-notes-hidden` attribute. It is moved off-screen by CSS, not removed or
  reparented. The citing page's citation and its compact slot share one leaf.
- Space is reserved by `padding-bottom` on the root element, which shortens
  the multicol content box and re-runs the existing paginator. The reserve is
  the largest note stack on any leaf of the current section (capped to keep a
  minimum main-text height); it is **document-wide**, not per-leaf.
- A note taller than the usable text leaf, or a stack that does not fit, is
  not hidden and keeps the authored end matter and ordinary link/backlink
  navigation. The tested huge note falls back this way; its text appears once.
  An overflowing cross-file stack drops its trailing notes to the same
  fallback; the dropped target's authored endnote stays visible in its own
  section instead of staying hidden, so its citation link and authored
  backlink remain usable. This was tested with two individually fitting
  cross-file notes whose combined stack overflows one leaf.

Popup mode (`settings.footnotes === false`):

- Tapping a citation to a marked note opens a scrollable modal dialog in the
  host page using only `textContent`, never importing book markup into the host.
  Opening it leaves the page, CFI and history unchanged. Close button,
  backdrop click and Escape were exercised. Notes from another chapter file
  open the same way. Ordinary internal and external links keep the normal
  reader path.

Both modes capture note-reference clicks in the document capture phase before
the reader's normal link handler. `load`, `relocate` and `resize` are listened
to; resize uses a 220 ms debounce and captures the pre-resize range anchor so
note reflow does not adopt the reader's interim columnization.

No book script is executed or copied. Cloned note markup strips scripts,
styles, frames, objects, images' sources and duplicate ids. The test checks
zero script elements, zero rejected requests and zero page errors.

## Selector and DOM semantics

`data-notes-*` attributes are owned by `notes.js`; book CSS and `features.js`
must not reuse them.

- Note detection: a marked note root matches exact EPUB `epub:type` tokens
  `footnote`, `note`, `endnote`, `rearnote` or `role` tokens `doc-footnote`,
  `doc-endnote` (script/style/link/meta/a elements are excluded); plain HTML
  `type` is not treated as either a marked note or a noteref.  An unmarked
  short dedicated legacy target is added only when an explicit noteref anchor
  with its own id and that target's own backlink to the same id verify each
  other (see above); only that matched anchor is a legacy citation.  A
  citation is an `a[href]` resolving to a marked note root or to any descendant
  `id` inside one; the descendant resolves to the enclosing root.
- `[data-notes-hidden]` is placed only on an authored marked note root in the
  book `<body>`, never on a legacy target.  It hides the node off-screen
  without removing or reparenting it; the authored note keeps its children and
  CFI position.
- `[data-notes-slot]` is a direct child of the book `<html>` element outside
  `<body>`, one per citing leaf that has compact notes, carrying
  `data-notes-leaf="<decimal leaf index>"`. Slots are removed and recreated
  on each compact refresh.
- `[data-notes-note]` is a wrapper inside a slot. Its `data-notes-for` is the
  resolved root authored note id (never a descendant citation id). The cloned
  note inside has every `id` and `data-notes-*` attribute removed, scripts,
  styles, frames, objects, embeds and meta removed, and image `src`/`srcset`
  removed. Internal anchors, including backlinks, are rebased from the note's
  source section to the slot's destination section.
- `[data-notes-measure]` is a temporary off-screen measurement container, a
  direct child of `<html>`, removed after each refresh. `data-notes-style` is
  the injected style element in the book `<head>`.
- Popup mode is host-only: `[data-notes-popup]` (role `dialog`,
  `aria-modal="true"`), `[data-notes-popup-panel]`, `[data-notes-popup-close]`
  and `[data-notes-popup-body]` contain only `textContent`, never book markup.
- Citation click handling is captured on the book document. When the clicked
  citation's own leaf has a compact wrapper for the resolved target, default
  navigation and propagation are cancelled. Otherwise the ordinary link path
  runs, which is the accessible fallback for non-fitting or overflowed notes.

## Replay command and observations

From the repository root with the fetched vendored files present:

```sh
python3 tools/foliate/make_notes_fixtures.py OUTPUT_DIR
CHROME=/path/to/chromium uv run --with playwright==1.66.0 python tools/foliate/test_notes.py
CHROME=/path/to/chromium uv run --with playwright==1.66.0 python tools/foliate/test_notes_edges.py
```

Observed on Chromium 158.0.8127.88 with Playwright 1.66.0, viewport 400×800,
800×400 and 400×640. This is desktop Chromium, not Android WebView or Java.

| Check | Result |
|---|---|
| Popup: short note, two notes, cross-file note, huge note, close button/backdrop/Escape, ordinary links | Passed; CFI/page unchanged while open; huge dialog scrollable; no rejected requests |
| Compact: two notes on one line | Passed; both slots on the citing leaf in citation order, non-overlapping, note font 80 % |
| Compact: boundary note | Passed on the fixture page; citation bottom 517.19 px against a 528.14 px text limit, same leaf as its note |
| Compact: cross-file note | Passed; shown on the chapter 1 citing leaf, original hidden in chapter 2, cross-file overlay backlink returns to the chapter 1 reference |
| Compact: huge note fallback | Passed; no overlay, authored end matter visible, citation link reaches the note and backlink returns |
| Compact: long fitting note (chapter 3) | Passed; whole note shown with the citing leaf |
| Text coverage | Passed across 56 pages and three chapters: every per-chapter paragraph token appears once and every note token/full note text appears once; no rejected requests or page errors |
| Reflow and modes | Passed: configure to 26 px/32 px margins/owner CSS (note 20.8 px, reserve recomputed), landscape 2-column spread, rotate back, direct viewport resize, compact → popup → compact. Captured passage anchors remained visible and slots stayed aligned to citing leaves |
| DOM and CFI anchors | Passed: body child tag/id sequence unchanged, original note parents/children unchanged, test paragraph CFI before and after compact mode identical, overlay slots are direct children of `<html>` outside `<body>`, zero `.note-page` wrappers |
| Edge fixture (`test_notes_edges.py`) | Passed: descendant citation ids (compact and popup), same-leaf duplicate targets render once and stay inert, cross-file backlink rebased, overflowing cross-file stack keeps authored target visible and its backlink working, legacy `epub:type="noteref"` and `role="doc-noteref"` targets compact/popup with CFI and body content preserved while plain HTML `type`, bare div, extra-prose wrapper, self-reference, shared enclosing id, plain type marked paragraph, ordinary numeric, missing-backlink, over-long and second unmatched links stay ordinary and navigate; legacy originals stay visible (not hidden), non-null resolvable CFIs for citation, target and following before/after stay identical in compact mode; six-note legacy stack overflow keeps authored targets visible and fallback link/backlink working; bounded unique indexing (256 sections) with parsed docs collected (0 alive), cumulative work budget stops at 40/100 sections |
| Stage 1/2 regression commands | `test_reader.py` and `test_features.py` passed with `notes.js` loaded; `trial.epub` has no marked notes, so notes stay inert there |

`reader.js` imports both
`features.js` and `notes.js`, calls `installNotes(view, () => settings)`, and
calls `notes.refresh()` after init and configure. The replay exercised both
modules together.

## Rejected variants and fixes

- The first hidden-note rule used `display: none`. That removed the note from
  the column flow but left zero-sized rects at the document origin; the pinned
  paginator's `getVisibleRange` accepted those hidden text nodes on page 1, so
  `lastLocation.range` and the generated CFI spanned hidden note text and the
  whole chapter. The hidden rule now uses an off-screen 1 px clipped absolute
  box with `visibility: hidden`; visible range and CFI became page-local again.
- Recomputing the reserve from the current leaf layout oscillated when a page
  break moved three notes between leaves. The pass now only increases the
  reserve within one refresh and keeps the largest value reached. This can
  retain more bottom space than the final leaf stack needs (for example a
  239.86 px reserve when the final first leaf holds only one short note).
- Capturing the anchor after the reader's own resize reflow picked up the
  interim columnization and lost the previous paragraph anchor. The resize
  listener now captures the range synchronously and delays note refresh.
- The first fixture put its boundary citation too high after shortening the
  multiple-note line. The partial filler paragraph was tuned to place the
  citation 10.95 px above the text limit in the default compact layout.
- Review of the first legacy implementation found that it could hide original
  legacy targets and ordinary prose, promote a target via a shared enclosing id
  or for a second unmatched explicit link, and charge repeated full-document
  scans only once. The module now never hides legacy targets, ignores plain
  HTML `type`, requires the citing anchor's own id to match the target's own
  backlink, rejects self-references and wrappers with extra prose, and charges
  full scans, candidate nodes/text and serialization before doing the work.
  Candidate lookup uses per-section maps instead of scanning all candidates
  for every noteref.

## Limitations and untested cases

- The reserve is shared by the whole section; other leaves show the same
  bottom space even when they have no note. CSS multicol without rewriting the
  chapter DOM cannot vary column height per leaf. A spread therefore also gets
  one document-wide reserve, though each slot still targets its citing leaf.
- Hidden original notes remain in DOM order to preserve CFI and quote anchors.
  If a visible block after a hidden note shares a page with a block before it,
  the paginator's `Range.toString()` can still include the hidden sibling's
  text between the range endpoints even though it is not drawn. The fixture
  places the huge fallback note before hidden notes; general books may hit this
  paginator range limitation.
- Compact notes are outside `<body>` and outside the book's semantics tree;
  search, selection quotes, TTS, TalkBack and focus order with overlay notes
  were not tested. Popup links are replaced by spans, Android Back is not wired
  in this module, and the popup's focus/accessibility is only basic dialog
  attributes.
- Leaf mapping assumes horizontal left-to-right writing. Vertical writing and
  RTL page strips were not tested. Cross-file note clones come from sanitized
  note markup strings extracted from detached section documents, so relative
  images/resources inside such a note are not Loader-rewritten; text, book CSS
  classes and authored cross-file backlinks were tested.
- Section indexing is bounded on first refresh to 256 unique sections and a
  200,000-unit section budget; a separate allowance limits optional legacy
  inference without starving marked notes. A book with more indexed content
  leaves later sections with ordinary authored link behaviour and no compact
  notes. The index retains only ids, hrefs, note text and sanitized note
  markup strings, not parsed documents. Cost on large real books was not
  measured beyond synthetic probes. Shared charging stopped at 8/100
  sections and could suppress later marked notes after 220 ordinary 920-character
  paragraphs. The independent budget restores 40/100 and the next chapter is
  parsed even if legacy detection stops. Review also found repeated indexing of
  descendant IDs per citation. Exact root lookup eliminates that loop. Chromium
  reproduced erroneous interception of an inner span before the change; the
  span and duplicate reference ID now retain authored navigation.
- Legacy detection intentionally covers only an explicit anchor with its own
  id (`epub:type="noteref"` or ARIA `role="doc-noteref"`), a backlink to that
  exact id, and a short (up to 1,000 normalized characters) unmarked `p`/`li`
  or single-`p` wrapper with no other prose. Plain HTML `type`, shared
  enclosing reference ids, self-references, bare divs, wrappers with extra
  prose, omitted backlinks, long endnote blocks and unspecified numeric links
  keep ordinary navigation rather than guessed notes. Because original legacy
  targets are never hidden, a compact legacy note repeats its text in the
  authored end matter and in the overlay; search and ordinary/mixed navigation
  keep using the visible original. Targets whose id is only on an inner anchor
  or that use multiple paragraphs are not guessed.
- Cross-file marked-note stack overflow is tested. If the same target is still
  shown compact on another leaf or section while one citing leaf overflows,
  its authored endnote is left visible as fallback too, so its text can appear
  in both the overlay and authored end matter. The new fifth fixture chapter
  exercises same-file legacy stack overflow with six notes; marked same-file
  overflow relies on the same drop/unhide loop but was not separately observed
  with a dedicated marked-note fixture.
- One earlier repeated run produced a transient paginator
  `setStylesImportant` null-element pageerror during the reflow test. A
  current-document guard was added in `relayout()`; subsequent full runs
  passed. The root cause was not isolated.
- No Android WebView, APK, Java, process death, hardware accessibility or phone
  reading evidence was produced. No Gradle build was run.

## Verdict

The stage-2 footnote experiment works for the public fixture in desktop
Chromium in both modes, with anchored compact pagination, boundary, multiple,
cross-file, long/fallback, links/backlinks, text coverage, reflow and unchanged
body anchors/CFI. Legacy support is limited to the strict explicit-noteref,
own-id backlink, short single-paragraph model above; originals stay visible, so
repeated endmatter is expected rather than a hidden-note fallback. It is still
an experiment with the limitations above, not a production footnote engine.
Next gates are Android/WebView and phone checks, accessibility/search/TTS
integration, per-leaf reserve or a DOM-preserving alternative, and the stage 3
compatibility/rollback work.
