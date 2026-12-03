# Reader: engine API and reading settings

This document specifies what the `:engine` module gives the rest of the app and which reading settings Perigee has. The reading screen (`:app`) is built on top of it.

The model for settings and page appearance is ReadEra. The reference section at the end records what ReadEra shows, as observed on a phone on 2026-10-12.

## Engine module

### Threads

crengine is not thread-safe and keeps process-wide state. Every call into it, for every open book, runs on one thread owned by the module (`Engine.thread`).

- `BookReader` is the API for the app. All its methods are `suspend` and safe to call from any thread.
- `EngineDocument` is the synchronous layer underneath. Its caller must already be on the engine thread; `BookReader.read { }` gives access to it there.
- `Engine.fontFaces` and `Engine.registerFonts` also run on the engine thread.

### Positions

A position is a crengine xpointer, the form KOReader exchanges with bookOrbit. Two xpointer strings may differ and still name one place (`/body[1]/…` and `/body/…`), so positions are never compared as strings: resolve both with `pageOf` or go to them.

A text range is a pair of xpointers. The end names the first character that is not part of the range.

Pages are numbered from zero. Page numbers change with every layout change and are never stored.

### Pages

- `BookReader.open` lays the book out for a page size, settings and screen density, and goes to a saved xpointer when one is given and still resolves. A file the engine cannot read gives `IllegalArgumentException`.
- `current`, `turn`, `goToPage`, `goTo` return a `Page`: the bitmap, the page number, the page count, the xpointer of the top of the page and the progress through the book from 0 to 1.
- `turn` moves by screens and stops at either end of the book. With two pages side by side a screen is two pages and the left page is always even.
- `goTo` with an xpointer that does not resolve returns `null` and leaves the reader in place.
- `apply` and `resize` re-lay the book out and keep the reading position: the text that was at the top of the page is on the page shown afterwards.
- The pages one screen before and after the one shown are drawn ahead of time, each as a separate task on the engine thread, so a call from the screen is served between them. A layout change, a size change or new highlights discard what was drawn.

### Contents, search, selection, links

All of these are methods of `EngineDocument`.

- `toc()` lists the table of contents in reading order: title, xpointer, depth (1 is the top level) and page.
- `search(pattern, caseInsensitive, maxHits)` finds a phrase in the whole book, in reading order. A match is found across inline markup, with typographic spaces and apostrophes, and with soft hyphens inside words. Each hit carries its range, its text, a few words before and after it within the paragraph, and its page. Regular expressions are not supported: the engine is built without SRELL.
- `select(x0, y0, x1, y1)` returns the whole words between two points of the page shown, in reading order whichever point comes first. One point selects the word under it. A selection has no white space at its ends.
- `rects(start, end)` returns where a range lies on the page shown, one rectangle per text line. A range on another page gives an empty list.
- `linkAt(x, y)` returns the link under a point: its href, the xpointer of the link and, for a link inside the book, the xpointer of its target.
- `pageOf(xpointer)` and `xpointerOfPage(page)` convert between the two.

Points and rectangles are in pixels of the bitmap the page is drawn into. The app converts from screen coordinates when it shows the bitmap shifted or cropped.

### Read aloud

**Read aloud** in the reader menu starts at the current saved reading position. Select text and choose **Read from here** to start at the selection instead. Speech follows the main text of the book in order, independently of pagination. Detached, marked footnotes and endnotes are skipped; their inline references remain part of the text. Long paragraphs are divided into bounded utterances. **Next** skips the current utterance; **Previous paragraph** takes you to the start of the current paragraph from inside it, or to the preceding paragraph from its start.

Use the reader menu to pause, resume, skip, change speed or stop. Pausing or changing speed can replay the current utterance from its start. Android media controls are available during the session; speech continues with the screen off, but interruptions and headset disconnection pause it until explicitly resumed. The visible page and stored position follow the speech position. Turning to the next or previous page or spread by hand moves the same session to the new page's readable text at the chosen speed. A paused session stays paused at the new position, an idle reader does not start speaking, and a turn blocked by the end of the book does not restart speech. Other jumps, putting the book back, or removing the app's task stop reading aloud. Reopening or restoring the process never starts speech automatically. Reflow and rotation are not page-based seeks.

**Highlight spoken text** is a separate, saved option in the active Read aloud controls, off by default. If the voice reports usable timing offsets for the current utterance, the reader tints the visible part of the sentence containing that offset. Otherwise it tints the visible part of the submitted chunk; there is no estimated word timing. The mark is cleared when an utterance finishes or is interrupted, including on pause, stop or a page turn that retargets playback. A timing update cannot move the reader. Toggling the option does not restart speech or replace saved quotes, selection or search marks. The reader uses the existing layout's rectangles and paints a transient overlay without repagination. Repeated offsets in one sentence do not repeat the geometry lookup.

The app uses installed offline voices offered by the Android text-to-speech engine for the book's declared language, or the engine's installed default if the book does not declare one. There is no Perigee speech server. The installed Android engine receives the current utterance for synthesis; install a suitable offline voice in Android settings if none is available.

**Read aloud** in the reading settings sheet opens a dedicated speech settings sheet. **Read aloud engine** there offers **Device (Android TTS)**, as above, or **External TTS (OpenAI format)**. The external engine speaks through an OpenAI-format speech server; the reader configures nothing but the server's address and, optionally, an API key sent as `Authorization: Bearer`. The endpoint path (`/v1/audio/speech`, then `/audio/speech`), the model (`GET /v1/models`, the first id containing "tts", else `tts-1`), the voice (an optional `GET /v1/audio/voices`, else `alloy`) and the shape of the answer (raw audio, or JSON with base64 in `audio`, `data` or `b64_json`) are learned by probe requests the first time the engine speaks, and what was found is kept in the reader's preferences for that address, until the address changes, an endpoint answers 404, or the reader stops Read aloud by hand — a manual stop clears it, so the next run probes the server anew. An address that has moved, answered 404 or never been probed is probed again at the next synthesis; a wrong key is reported and asked to be checked. The request body is `{"model", "input", "voice", "response_format", "speed"}`; a server that ignores `speed` speaks at 1×, as there is no reliable way to tell that it did. Speed is asked of the server, never applied to the player on top of it.

With the external engine a span is spoken sentence by sentence, so the highlight of spoken text is a sentence, and one sentence is fetched while the last one plays. The server's voice list, when it reports one, becomes a picker under the engine choice — asked from the settings themselves, so no session has to run first; "Auto" speaks with the server's first voice, a picked voice is spoken while the server still lists it, and a list the server no longer keeps falls back to its first. Changing the engine or the voice restarts an active session at once, from where it stands; a change of address or key takes effect from the next session. Audio focus, wake lock and media controls are the service's, as with the device engine. The API key is stored in the reader's preferences as the reader typed it, at the same trust as the sync account's credentials; an address without `https` asks before it is kept.

### Highlights

`renderPage(bitmap, highlights)` and `BookReader.setHighlights` tint ranges on the page. On a light page the colour is multiplied in, like a marker on paper: the page takes the colour and the text stays as dark as it was. On a dark page the colour is laid over at partial opacity, because multiplying would leave nothing to see.

### Fonts

The font picker offers Literata and PT Serif from the APK, and Roboto and Noto Serif when Android supplies them. The engine also uses Android's script and monospace fonts for rendering. The default face is Roboto, or Literata on devices that lack Roboto.

**Choose font folder** in the picker grants read access to one folder. Perigee scans it and its subfolders for TTF, OTF and TTC files, copies readable fonts into app storage, and lists the registered families. **Refresh fonts** picks up additions, replacements and removals. **Remove folder** removes its fonts from the picker. The folder and its grant belong to the device. When a saved family is unavailable, the picker reports it and reading uses the default until the family returns or the reader picks a different one.

Alice, Comfortaa, Droid Serif, Merriweather, Noto Sans JP, KR, Mongolian, SC and TC, and PT Sans can be downloaded from the picker. Each family installs after all its files match the sizes and SHA-256 digests in the catalog. Existing downloads of Roboto Condensed, Roboto Mono and Roboto Slab still work offline. The Noto downloads are optional alternatives to the device's fonts and do not enable vertical layout. See `NOTICE` and `licenses/` for the upstream sources and licenses, and [font downloads for individual scripts](../research/vertical-writing.md#font-downloads) for direct links.

The font picker defaults to the phone's primary system language, even when Perigee's interface uses another language. It offers families whose regular face covers the language's CLDR alphabet, including upper- and lower-case letters such as Ё and ё for Russian. Installed and imported fonts are checked against the engine's actual font files; downloadable fonts use character maps from the pinned catalog files. **Show all fonts** reveals filtered-out choices for the current sheet without changing the system language or the selected face. If none qualify, the picker already shows all fonts and explains why. Changing the system language filters the picker without replacing the active font or removing its files. The tables can be rebuilt with `uv run --with fonttools==4.59.0 engine/tools/font-coverage.py`.

The face the reader picks decides the text of every book, including a book that sets a font of its own: a `font-family` in the book's CSS, or in its inline styles, is overridden by an `!important` rule the app appends last to the format stylesheet (`* { font-family: … !important }`, `EngineSettings.extraCss`). Without it the choice reached only the document's root style, and an element that named a font asked the engine for that name first, so for such a book the setting did nothing at all — the face stayed the book's whatever was picked. `code`, `pre`, `tt`, `samp` and `kbd` are the exception and keep the format stylesheet's own monospace list (`fb2.css`). `FaceOverBookCssTest` holds this: a book that names a face, in a list ending in a generic and on its own, is drawn differently in two faces, and so is one whose face is changed while it is open.

The switch "Use my font over the one the book sets" (`ReaderPrefs.overrideBookFont`, on by default) turns the rule off: a book that names a face then keeps it, and the reader's choice covers only the elements the book leaves to the app. Off, the same test draws one page for two faces.

**Book formatting**, under Reading settings, groups the existing font-family switch with independent overrides for the book's font size, line height, margins and indents (including padding), alignment, text color and background, letter spacing, and hyphenation. Each of these additional overrides is off by default. Turning one on skips only its properties from the book's stylesheets and inline `style=` attributes; the reader's own CSS still has priority. The book can still use bold and italic in CSS and keeps structural rules such as `display`, image dimensions and table layout. **Custom CSS** opens the editor from the same sheet. The overrides apply to reading generally and are independent of appearance profiles; the existing font-family switch still follows profiles.

With only **Ignore the book’s line spacing** on, a CSS-only heading keeps its size, alignment and margins. If the book did not set a line height, the switch has nothing to replace: the chosen font and the line-spacing setting already determine the gap. A previously enabled combined override migrates to the individual switches.

The fonts a book carries, declared with `@font-face` in its CSS, are always there for that CSS to pick; no setting turns them off (issue #149). Such a font is registered for the book alone and is not offered among the reader's faces. The override decides as for any face the book names: off, the book's text is drawn in the font it carries; on, in the reader's face, with code keeping its monospace list. A `false` that an earlier version stored for the removed switch "The book's own fonts" (`embedded_fonts`) is not read, so an installation that had it off opens books as a new one does. `FaceOverBookCssTest` holds this on an EPUB that carries PT Serif as "Book Serif" from a linked stylesheet: with the override off the engine draws "Book Serif" itself, not a fallback, and a copy of the book without the file falls back to another face; the override turned on and off again on the open book keeps the place and draws what a book opened afresh at that place draws.

The font size is the nominal em of the face the book's text is drawn in. The app passes the reader's number to the engine unchanged (`EngineSettings.fontSize`), and each face keeps its own x-height, letter widths and natural line height. The same setting can therefore show smaller or larger letters and fit more or fewer lines in another face; that is the face's design rather than a mismatch to correct. Normalising every face to Roboto's x-height and line height was removed in [#246](https://github.com/juev/perigee/issues/246).

- With the override off, a book that names or carries a face keeps it, and changing the reader's face does not redraw a page drawn in the book's face. `drawnFace` still reports that face for diagnostics and tests.
- With `line-height: normal`, the face's own vertical metrics set the line height. A book that sets a line height keeps it unless the line-height override is on. The reader's line-spacing percentage scales whichever height applies.
- Characters per line stay the face's own: wider letters take more room, so the same book at the same setting still has about 17 % more pages in Comfortaa than in PT Sans.
- A face with an optical size axis is still measured at the optical size of the em it is drawn at; the reader's raster settings still decide smoothing, hinting, shaping and placement.

`FaceMetricsTest` checks that the requested em reaches the engine unchanged in every shipped face, that faces keep different letter and line metrics, and that a book's line height is kept.

The engine limits a font to 72 px by default, which a 560 dpi phone reaches at 20 dp. `create` raises the limit to 256 px (`font_metrics.h`), since the sizes the settings offer are far above it. The settings offer 10 to 48 dp (issue #154). At 48 dp every shipped face, a face a book names and a face a book carries stayed below the limit when measured at 640 dpi: the largest em asked for was 203 px. A book's face with smaller letters, or a denser screen, can reach the limit, and its letters are then drawn smaller than asked. The size of any one element, as of a heading, has a limit of its own in the engine, 340 px: a heading stops growing there; the measured synthetic headings remained fully drawn. 48 dp is a conservative initial maximum with more measured headroom than 56 dp, not a clinical limit; the measurements are in `docs/spikes/large-text.md`.

A character the chosen font lacks is looked up first in Android's Noto Serif if present, then in the system fallback fonts and Literata (`Engine.FALLBACK_FACE`).

## Settings

`EngineSettings` has the same knobs as ReadEra's reading settings. Sizes are in device pixels.

| Setting | Field | Notes |
|---|---|---|
| Colour scheme | `colors` | Text and page colour. Presets: `Day`, `Night`, `Oled`, `Sepia`. Night is `#C8C8C8` on dark grey `#1E1E1E`, not on black. OLED is `#FFFFFF` on pure black, so the black pixels of an OLED screen stay off; its colours are those of ReadEra's "Night contrast", measured on the reader's phone on 2026-10-29 (ReadEra's "Night" is `#A1A1A1` and its "Console" `#008000`, both on black). Sepia is `#644D32` on `#F0DEC7`, measured from ReadEra. |
| Font | `fontFace` | A face from `Engine.fontFaces`. |
| Override the book's face | `overrideBookFont` | On by default: the chosen face is drawn over a `font-family` the book sets, see Fonts. Off, the book's own face is kept. |
| Font size | `fontSize` | The nominal em of the selected face: each face keeps its own x-height, widths and natural line height, see Fonts. |
| Font boldness | `fontWeight` | **Font default** uses the face's own weight for ordinary text: the default coordinate of `wght` for a variable face, or the real weight of the matched regular static face. Explicit numeric weights and bold text from the book keep their CSS weights in this mode. Moving the slider sets a manual weight, keeping the previous behavior of shifting the book's weights with it. **Reset** returns to the font default. Existing stored numeric choices, including 400, stay manual. |
| Smoothing | `antialiasing` | On by default, the engine's antialiasing mode 2, as the app always drew: grey edges on every stroke. Off is mode 0: each pixel of a letter is black or the page. Monochrome letters have other widths, so the book is laid out again, see How the letters are drawn. |
| Hinting | `hinting` | How stems are snapped to the pixel grid: `Auto`, the engine's autohinter (mode 2, the default and what the app always did), `Native`, the font's own instructions (1), or `Off` (0). The book is laid out again. |
| Ligatures | `ligatures` | Off by default. On, every book is shaped in full (kerning mode 3) and gets the fi, fl and ffi ligatures its face has; off, light shaping (mode 2) as before. A book in a script that needs full shaping gets it either way. |
| Sub-pixel placement | `fractionalPositioning` | 0 to 3, 0 by default: glyphs on whole pixels, as before. 1 to 3 place them on halves, quarters or eighths of a pixel. The engine reads it in full shaping only, so it does nothing with ligatures off. |
| Code font size | `monospaceSizePercent` | Code and preformatted text in percent of the size the engine gives them, 60 to 140 by 10, 100 by default. |
| Line spacing | `lineSpacingPercent` | 100 is the face's natural line height, or the line height the book sets, see Fonts. |
| Align text | `textAlign` | Justify, left, centre, right. |
| Hyphenation | `hyphenation` | By the dictionary of the book's language. |
| Paragraph spacing | `paragraphSpacingPercent` | In percent of the font size; `null` leaves it to the book. |
| Paragraph indent | `paragraphIndent` | On or off; `null` leaves it to the book. |
| Page margins | `marginHorizontal`, `marginTop`, `marginBottom` | |
| Footnotes | `footnotes` | Notes at the bottom of the page that cites them. |
| Footnote size | `fullSizeFootnotes` | Off by default: notes compact, at 80 %. On, note text at the reader's font size, see Footnotes. |
| Two pages | `twoPages` | Side by side; the screen decides when to use it. |
| Visible side margin | `visibleMarginHorizontal` | Not a setting: how much of `marginHorizontal` the screen shows, given with two pages only, null otherwise. See Two pages. |
| Own styles | `userCss` | CSS the owner wrote, as written; see The owner's CSS. |

Smoothing, Hinting, Ligatures and Sub-pixel placement are hidden in 0.1.0 (#167): switching smoothing on can end the app (#147). While `ReaderViewModel.GLYPH_DRAWING_CHOSEN` is false, the sheet does not show them and the engine gets their defaults whatever is stored. The diagnostic build keeps them, since tracing #147 means switching smoothing. The stored choices are kept, so the controls return by turning the switch on.

Always on, without a setting: hanging punctuation, kerning and shaping through HarfBuzz (with ligatures by the Ligatures setting), and a floor of 75 % on how far a justified line may shrink its spaces. Below that floor the engine hyphenates or stretches instead; its own default of 50 % lets words run together. A justified line with a gap wider than 0.75 em is repaired: the lines around it, four before and two after, are broken again together, with hyphenation, so that the leftover spreads over them, and the rest of the paragraph stays as the engine broke it. A gap up to 0.5 em counts as fine. Paragraphs without such a line are not touched, and neither the document nor the positions change; only pages move. This is `engine/src/main/cpp/patches/0002-repair-loose-lines.patch`; a gap with no way out, as before a long URL, stays. A Russian book uses the dictionary with Latin patterns, so Latin words in it are hyphenated, names too. The measurements are in `docs/spikes/word-gaps-preview.md`.

### How the letters are drawn

The page is drawn by the engine's own FreeType and HarfBuzz into a buffer of its own, so the system's text rendering and its developer options never reach it: smoothing, hinting, shaping and placement come only from the five settings above. Their defaults are what the app did before they existed, so a reader who changes nothing keeps the same pages. Smoothing, hinting, kerning, placement and the code size are kept by the engine's font manager, one for all books; every change goes through `EngineDocument.apply`, which lays the book out again and returns to the place. Measured with `engine/tools/desktop` (`docs/spikes/font-drawing.md`):

- Smoothing off leaves two grey levels on a page, black and white, against 255 with it on, in each of the eight faces. It re-breaks lines: the Russian test book goes from 158 to 159 pages at 28 px and from 801 to 806 at 63 px; of the eight faces only Literata keeps its page count.
- Hinting 0 or 1 changes the width of about one line in fifteen (461 of 6686 at 28 px) and moved no line on the test books; another book may re-break.
- Ligatures, that is full shaping, lay the two test books out 9 % to 19 % slower.
- Sub-pixel placement changes nothing under light shaping: the pages are byte-identical to those without it. Under full shaping it re-breaks lines (801 to 804 pages at 63 px, strength 2) and slows drawing, 3.6 times at strength 3 and 28 px.

The engine leaves smoothing and hinting out of the hash it keeps a layout by, so while either is off its default a rule that matches nothing is added to the stylesheet, as for bold word starts: the book is laid out afresh, and its cached layout is kept apart for each state.

### Footnotes

A block is treated as a footnote when the book marks it:

- FB2: sections of `<body name="notes">` and `<body name="comments">`.
- EPUB: elements with `epub:type` of `footnote`, `note`, `endnote`, `rearnote`, or `role` of `doc-footnote`, `doc-endnote`.

Such a note is shown under a rule at the bottom of the page whose text links to it. A book that marks its notes in neither way keeps them where the author put them; the screen can still follow the link with `linkAt`.

By default notes are compact: set at 80 % of the size they would have, with line height to match, so that a note of a few lines fits on the page that cites it; a longer one goes on to the next page. The paragraph spacing setting does not reach note paragraphs. The FB2 reference in the text keeps its own size from `fb2.css`. The size is the same with footnotes off, where notes stay at the end of the chapter or the book.

The switch "Footnotes as large as the text" (`ReaderPrefs.fullSizeFootnotes`, off by default) sets note text at the reader's font size instead. It is an option, not a new default: a fresh install and an installation from before the switch, which has no stored value for it, keep compact notes until the reader turns it on, and the choice is kept across restarts. On, the note and every block inside it, its paragraphs and titles, take `1urem`, the engine's unit for the size of the document's default font, which is the reader's size; the rule is `!important` and comes after the book's CSS, so neither a smaller ancestor, nor the book's rules for the note or its paragraphs, nor an inline style makes the note smaller. `rem` is not used: it follows the root of the book's own CSS, which a book may scale (`html { font-size: 62.5% }`, with the body set back to `1.6rem`); crengine matches `html` to the root of each EPUB file. Text inside a note's blocks that the book sizes, such as `sup` or `small`, keeps its size relative to them, and the reference in the text keeps its own. The paragraph spacing rule and the line height work as for compact notes. A book that shrinks all its text, root and body alike, gets notes larger than its text: they follow the reader's size, not the book's.

The cost is room on the page. A note at the size of the text takes more lines, so it leaves less of the page for the text that cites it, and a long note goes on to the following pages; a book with many notes takes more pages. How much more has not been measured on real books. Nothing of a note is dropped or shrunk again to fit. Rules of the owner's CSS are appended after the app's, as for every other setting. A change of the switch lays the book out again and keeps the place, as other layout settings do. The engine's cache entry for a book is found by its file name, CRC and flags, not by the stylesheet: on opening, the engine compares the stylesheet and rendering settings kept with the entry with the current ones and lays the book out again when they differ, so a layout made with the other note size is not reused.

### The owner's CSS

The owner writes ordinary CSS with only the properties to change, without `!important` (issue #150). A property one of its rules sets on an element wins on that element over the reading settings, the app's own rules, the book's CSS and its inline styles, whatever their `!important` and however specific their selectors; what the engine does to every element after all stylesheets, as the internal MathML styles and the properties a `::first-letter` may take, still applies: a plain `p { text-indent: 0; }` beats the app's `p { text-indent: 1.2em !important; }`, and a plain `p { margin-bottom: 0.6em; }` beats the more specific rule of the app that takes the spacing off note paragraphs. Everything else stays as it was: a property no rule of the owner's sets on an element, and an element no rule of the owner's selects, keep the values the app and the book give them. Among the owner's rules the usual cascade holds: specificity, then order, and an `!important` of the owner's over an ordinary rule of the owner's however specific. Inheritance is the usual one too: a rule for `body` reaches the text only where nothing sets that property on the element itself, and the app's face rule sets the family on every element, so a face for paragraphs is written `p { font-family: … }`, not on `body`. `inherit`, `initial` and `unset`, `@media` and `@supports` blocks, `@font-face` (with `src: local()` naming a face the app has) and pseudo-elements (`::before`, `::after`, `::first-letter`, `::first-line`) work as in any other sheet, and a pseudo-element the book hides with `display: none !important` is shown again by the owner's `display`. Priority does not make a property the engine lacks work, and the editor checks only that braces, strings and comments are balanced.

The text is kept, shown in the editor and stored in its history as the owner wrote it; the app adds no `!important` and rewrites nothing. The engine gets it apart from the app's rules (`EngineSettings.ownerCss`, an argument of its own to `NativeEngine.applySettings`), and `engine_jni.cpp` puts it last in the stylesheet, after the format stylesheet and the app's rules, behind a marker comment (`owner_css.h`). `engine/src/main/cpp/patches/0003-owner-css-layer.patch` splits the text there: what comes before is the user-agent sheet, what follows is a sheet of the document's own, and the engine applies it to every element after the book's styles and `style=`, with the importance marks those left put aside while it applies. A rule that selects no element (`:not(*)`) carries that sheet's hash, its `@font-face` rules included, into the user-agent sheet, so a change of the owner's CSS, even of an `@font-face` descriptor alone, restyles an open book and keeps a cached layout apart. The faces the owner's `@font-face` rules register belong to that sheet: they stay out of the document's font list, which the cache saves, leave the entries of the book's and the app's faces there as they were, and go when the sheet goes, so the owner's CSS taken out leaves the book drawn as a fresh opening draws it, open, from the cache and after a restart. The engine's cache format version is raised with it: a cached layout from before, which lists the owner's faces among the book's, is refused and the book parsed again, once. Blank owner's CSS gives the stylesheet of before, without the marker, and no such sheet. The sheet goes with the document: replaced with each stylesheet and freed when the document is. The scope is the same as before: one overlay for every book. A pseudo-element the owner's CSS made stays in the document, hidden, once the CSS changes or is reset, in an open book and in its cached layout: crengine does not take nodes out of a document, and the page is drawn as a fresh opening draws it. The measurements and the other limits are in `docs/spikes/owner-css-priority.md`.

If opening the cached document fails, the engine restores the owner's `@font-face` registrations before parsing the book. A `local()` alias resolves the same way when opening a book and when editing its CSS while reading.

**Export CSS** in the editor menu saves the current stylesheet as a UTF-8 `.css` file for editing or sharing. **Import CSS** opens a file up to 1 MiB from the Android picker and applies it to the open book at the saved reading position. A UTF-8 BOM is accepted and line endings are preserved. The same balance check runs as for a typed edit. An unreadable or invalid file leaves the active style in place. The previous style remains in the editor's history after a successful import.

### Two pages

With two pages side by side the engine leaves a gap between them as wide as one side margin, which reads as too tight. `ReaderViewModel.laidOut` therefore lays the book out on a canvas wider than the screen by one side margin on each side, with the side margins doubled, and the screen shows the canvas centred: the gap is doubled and the outer margins stay as chosen.

Hanging punctuation and the hyphen of a word broken at the end of a line are set partly into the side margin, by at most 80 % of it in the engine. With the doubled margin the engine allowed twice what the screen shows, and at large sizes the hyphens at the ends of right-hand lines reached past the screen's edge and lost their ends: from 40 dp in Russian books, from 48 dp in English ones as well (measured on synthetic books, issue #154). `EngineSettings.visibleMarginHorizontal`, the side margin as the screen shows it, is given with two pages only; `engine/src/main/cpp/patches/0004-overhang-limit.patch` makes the engine keep what hangs into a margin within it, as the property `perigee.overhang.limit` of each open book, which `applySettings` sets on every call. Each open book keeps its own, the spare copy for the other orientation included. The engine leaves the limit out of the hash it keeps a layout by, so the stylesheet has a rule that matches nothing while a limit is set, `.perigee-overhang-<px>`: a change of the limit lays the book out again, and a cached layout made with another limit is not used. One page, portrait and the 18 dp default lay out as before: the hyphens there do not reach the limit, and every screen of the test books is the same to the pixel with and without it.

## Reading screen

`ReaderScreen` in `:app` shows one book on the whole screen. `ReaderViewModel` owns the open book and outlives rotations; the screen only tells it the size of the page area.

### State that is kept

- Per book, in `:data` (`Library`, Room): the reading position, bookmarks, quotes and the last ten places jumped from, so that Back returns after the app is started again. A book is identified by a fingerprint of its file (`FileHash`, the scheme KOReader uses), so the same file in another folder is the same book.
- For all books, in `ReaderPreferences` (DataStore): the reading settings and the control options below.
- The app starts on the book that was open last, if its file is still there.

The position stored is `BookReader.position`: the top of the page the reader last went to. A layout change shows the page that position falls on without moving it, so turning the screen and back returns to the very same page.

### Opening and laying out

Laying a novel out takes seconds on a phone, so the screen does it as rarely as it can:

- The page area settles over a few frames, as the cutout inset arrives or a rotation finishes. The screen waits for the last size before it asks for a layout.
- While a book is being opened or laid out again a progress ring is shown and touches are dropped. At most two page turns wait for the engine; a third touch in the meantime is dropped. Touches never pile up to fire all at once.
- When the app goes to the background the engine writes the parsed and laid out book to its cache. The next opening with the same settings reads it back instead of doing the work again.

### Touches

A touch is sorted out in this order:

1. With a selection or a quote's actions open, it closes them.
2. On a link: inside the book it jumps to the target and remembers where the reader came from; outside the book it is handed to the system.
3. On a quote, it opens the quote's actions.
4. With the menu open, it closes the menu.
5. Otherwise by zone (`zoneOf`): the top left corner switches between the light scheme and the dark scheme (Night or OLED) chosen last, the top right corner sets or clears a bookmark (both can be switched off), the middle of the page opens the menu, and the rest turns pages by the scheme chosen — right forward and left back, bottom forward and top back, anywhere forward, or not at all.

Turning forward while the last page or spread is already on screen opens a sheet. The reader can mark the book as read, open the next book available in the local series, or stay on the page. Only choosing **Mark as read** changes the current book's status. An already read book keeps its finish date. Reaching the last page or letting Read aloud finish leaves the page as it is.

Swipes turn pages along the direction chosen in "Turn pages": sideways or up and down. A swipe that starts at the bottom edge (the system's gesture area, at least 32 dp) is left to the system: it turns no page and changes no brightness; a tap there is an ordinary tap. Volume keys turn pages. Sliding along the left edge changes brightness when that is switched on. With "Darker without flicker" on as well (`ReaderPrefs.dimBelowFlicker`, off by default), the slide lowers the backlight only down to 30 % of its range; further down the backlight stays there and the app darkens the page itself, up to 80 % at the bottom of the slide (`Dimming`). Many OLED screens flicker at low backlight, and readers differ widely in how much that bothers them; keeping the backlight up and darkening the page is community practice, not research. The menus and sheets are not darkened.

Holding a word selects it; dragging on without lifting the finger stretches the selection by whole words, across lines, and does not turn the page. Handles hang under both ends of the selection: dragging one moves that end, and the other stays. The selection offers four highlight colours, a note, copy, share, the system's text-processing apps (translators, dictionaries) and a web search. A quote's actions are the same, with a star and deleting in place of the web search. Not done: stretching a selection onto the next page.

### Menu

The middle of the page shows two bars and with them the system's status bar, with the clock, and, on systems that have one, the navigation bar; the page stays where it was, and both system bars hide again with the menu. The system's scrim under the clock and the buttons is off while a book is open, so the system bars take the colour of the menu under them, and their icons are dark on a light menu and light on a dark one. Top: back, title, author, chapter, search, contents, settings. Bottom: a button that returns to where the last jump was made from, "N of M", the bookmark toggle and a position slider. Back also returns from a jump before it closes the book.

Contents, bookmarks and quotes are three tabs of one sheet; each entry jumps to its place. A quote with a star shows it in the list. Search lists every match with the words around it.

On the **Quotes** tab, **Export quotes** saves a UTF-8 Markdown file with the system document picker. **Share** hands the same file to Android's share sheet. The file name comes from the book title. YAML front matter records the title, authors, series, format and current reading progress. An export uses the details shown in the local library, including the reader's corrections. Quotes follow document order under chapter headings, with their dates, a `✱` for starred quotes and notes in italics. Bookmarks have their own heading. If a position no longer resolves, its entry follows the entries that could be placed. A failed write is reported on the Quotes tab.

A thin line at the bottom edge of the page shows the position in the book, with a dot where each top-level chapter starts. A small sync icon above the trailing edge of the track (the right edge in left-to-right layouts) shows that this book has changes waiting to reach bookOrbit. It stays in the existing bottom margin as the track width changes and leaves the page and its touch zones in place. The menu shows the same status by the page count, with a label that says whether the changes are waiting or the reader needs to sign in again.

### Android accessibility

An active reading page exposes its visible main-flow text as separate nodes in document order, with headings marked. Text and bounds come from the same engine layout as the bitmap; this does not use OCR or depend on built-in read-aloud. For a spread, main-flow fragments are assigned to their own leaf and split at the page boundary.

The page-number node offers the previous and next page actions where another screen exists. On the last page, **End of the book** opens the same sheet as an explicit forward turn. Its primary action opens the reading controls without a coordinate tap. The page text is absent from the accessibility tree while the menu is open; Android Back closes the menu and returns to the current reading position. A footnote drawn at the bottom of a leaf is exposed after that leaf's main text, at its displayed bounds; a continuation exposes the fragment drawn on that leaf rather than the whole note. Inline link actions are not yet exposed. This projection does not change the visual layout or what Read aloud speaks. Android node tests and a check with the TalkBack service are separate.

### Settings sheet

Reading settings starts with the colour scheme and the direct typography controls. The navigation rows follow them: **Book formatting**, **Screen and controls**, **Read aloud**, **Appearance profiles**, **Reading setup**, and the font trial. The first two open sheets over the current page. Back returns to the list at the same scroll position, and closing the CSS editor returns to Book formatting.

**Book formatting** puts **Code font size** and **Footnotes as large as the text** below the book-style overrides and above **Custom CSS**. Set page margins in **Reading setup** or apply an appearance profile with the desired margins.

**Screen and controls** contains the page-turn direction, landscape layout, tap zones, volume buttons, corner shortcuts, brightness gestures, automatic day and night, the warm filter, screen timeout, progress line width, and the reading ruler.

The progress line at the bottom of the page defaults to its full width with the usual 8 dp inset on each side. Choose 90%, 80% or 70% to shorten the track, fill and chapter marks together while keeping them centered. This leaves space around rounded screen corners. The position slider in the reader menu keeps its width.

**Reading setup** is optional and opens from Reading settings, next to Appearance profiles. The real book remains visible above the controls. The guide uses existing text size, margins and landscape page layout, line spacing, and page colors, then lets the reader review the choices and name a profile. Its Back button revisits a step; Skip moves on without making a further change. There is no testing, score or suggested winner. The preview overlays only edited fields in memory. Cancel, Android Back or dismissal restores the latest saved appearance without writing the preview or undoing newer settings. Closing the book or restarting the process discards uncommitted choices; a configuration change with the same reader model can keep them. Apply and save commits the edited fields and a new ordinary appearance profile in one transaction, retaining the logical reading position and unrelated preferences. A conflicting newer edit, duplicate name or full catalog leaves both saved settings and profiles unchanged. The previous appearance can be restored using the existing profile Undo.

**Reading ruler** is an experimental, off-by-default aid in Screen and controls. It draws a translucent horizontal band over the visible page area, across both leaves on a spread. The labelled buttons move the band (0–100% of its vertical travel) and resize it (5–30% of the viewport height) in five-point steps. Outside dimming is a separate option, off by default, and never obscures the rest of the page. Switching the ruler off removes both effects. The options persist independently of appearance profiles; a change of viewport recomputes the band from the same percentages. The band has no touch or accessibility target of its own and does not move the book, repaginate it, or change selection, quotes or page-turn gestures. No tracking or benefit is implied.

**Appearance profiles** saves up to 20 local named snapshots of the current appearance (names up to 60 characters). Profiles include the page palette, selected face and override, text size and weight, glyph drawing settings, code and footnote sizes, alignment, spacing, indentation, hyphenation, margins and the landscape page layout. They do not capture owner CSS, automatic light switching, screen brightness, speech, navigation, accounts or sync settings. Glyph settings still follow the build’s existing availability rules. A profile is applied only on request, using the same live reflow and reading position as ordinary changes. Applying captures the previous appearance for one **Undo**; rename, update and deletion do not apply a profile. An unavailable saved face is reported and the current choice is kept, without changing the saved face. The version-1 bounded catalog and pre-apply snapshot are stored in the reader's preferences. Invalid or unsupported catalogs cannot be edited by this version.

In **Screen and controls**, "Two pages in landscape" (`ReaderPrefs.twoPagesInLandscape`, on by default) shows two pages side by side when on and one full-width page when off. The layout follows this choice regardless of text size.

Font sizes are stored in dp. While ligatures are on, a line under the switch says that the book is laid out again and that a long one takes noticeably longer; while they are off, the line under sub-pixel placement says that the step does nothing until they are on. While text is justified and hyphenation is off, a note under the hyphenation switch says that the gaps between words will be wide; the reader's choice stays as it is. Below the paragraph controls, Reading settings shows about how many characters a line holds (`EngineDocument.charsPerLine`): the width between the side margins of one page over the average width of a character, measured in the regular font, size and weight on up to 1000 characters of the book's own text from the page shown on, so the letters are those of the book's language. It is counted when the book is opened and laid out again, and left out when the pages there have too little text, as pictures and title pages do. Readers prefer lines of about 55 characters, and Butterick recommends 45 to 90 (https://practicaltypography.com/line-length.html).

Differences from ReadEra, all open to change: the schemes are Day, Night, OLED and Sepia only; margins are a switch between wide (34 dp at the sides, 16 dp at the top, 23 dp at the bottom) and narrow (8 dp, 12 dp and 20 dp), narrow by default; the strip the page leaves clear under a camera cutout counts as top margin, so the text starts right under it. The widths are ReadEra's, measured on screenshots of both apps on the same 560 dpi phone on 2026-10-13: ReadEra's sides go from 30 px to 120 px with the switch, its top from 156 px to 160 px, counted to the nearest letter; its last line ended 75 to 161 px from the bottom edge over seven pages. At ReadEra's font size 62 and Perigee's 18 dp, both Roboto, the letters are the same: x-height 33 px, stroke about 7 px. Lines are 86 px apart in ReadEra at its 120 % and 81 px in Perigee at 110 %, which is the same spacing per 100 %; line spacing is 120 % by default since, as in the reader's ReadEra; font size is in dp, not ReadEra's units.

The minus and plus buttons in the settings sheet expose the setting name and the direction as their accessible names (for example, “Font size: decrease” and “Font size: increase”). The visible controls and the stored values do not change.

### Colour schemes

Day is the scheme a new reader starts with, and it stays so (`ColorSchemeTest`). Dark text on a light page gives better proofreading and acuity than light text on a dark one, mostly through a smaller pupil, and the effect is strongest at small sizes; evidence that a dark scheme reduces fatigue is thin and mixed (https://cogsci.nl/blog/is-bright-text-on-a-dark-background-a-good-idea). Night and the other dark or warm schemes are offered for taste and for dark rooms. Neither the app nor the store texts present them as better for the eyes or for sleep.

### Warm filter

"Warm page by the clock" (`ReaderPrefs.warmFilter`, off by default) tints the page warm between two hours the reader chooses, 22:00 to 07:00 by default, the hours may run over midnight (`Warmth`). The page and the page-coloured strips around it are multiplied by a warm colour: red stays, green and more of blue go, by five steps of strength, the strongest being `#FFB266`; the menus and sheets keep their colours. It is offered for comfort only. Cochrane 2023 found that blue-light filtering lenses probably do not reduce eye strain, and a randomised study of iOS Night Shift found no effect on sleep, so neither the app nor the store texts claim either.

### Font trial

At the end of Reading settings, "Which font do I read fastest?" starts a rough trial (`FontTrial`). Each available font, in random order, shows one passage of about 120 words of the open book from the page shown on (or from its start when too little text follows), joined from short paragraphs or cut at the end of a sentence; the passage is laid out by the engine as a page with the reader's settings in that font. The reader taps Next when done, the words per minute are counted, and at the end the speeds are listed with a button to take the fastest font. The result is marked as rough: one passage per font and no check of understanding. Wallace et al. 2022 found one reader's speed differed by about 35 % between their fastest and slowest font, and their stated preference did not predict it (https://jeffhuang.com/papers/Readability_TOCHI22.pdf).

### Automatic day and night

**Day and night** selects one mode. **Manual** is the default. **By ambient light** is offered on devices with a light sensor and remains active for readers who enabled it before this setting was added. Below 10 lux the page goes dark and above 40 lux it goes light. A level must hold for 5 seconds to switch (`LightSensorSwitch`).

**On a schedule** uses local time and defaults to 22:00–07:00. It picks the saved dark scheme from the start hour up to the end hour and the saved light scheme outside that interval. The interval may cross midnight. Equal hours keep the light scheme. The warm filter keeps its own schedule.

A scheme chosen by hand selects **Manual** and is stored, so the mode shown in the settings is the mode in force. It holds on the next book and after a restart until the reader chooses **By ambient light** or **On a schedule** again. An appearance profile with a scheme also selects Manual. A schedule change repaints the page in place.

### Bold word starts

"Bold word starts" (`ReaderPrefs.boldWordStarts`, off by default) sets the first third of the letters of each word of five letters or more in the 600 weight of its font, and the rest of the word in the 300 weight: a word of 5 or 6 letters has two bold letters, 7 to 9 have three, and so on, a third rounded up. Words shorter than five letters are left as they are. On a variable font the 300 is a real light face; on a static family the engine synthesises a thinner face with FreeType's emboldening. It is offered as a matter of taste: Readwise measured 1916 readers at 325 and 328 words per minute with and without such emphasis, no significant difference (https://blog.readwise.io/bionic-reading-results/), and neither the app nor the store texts claim faster reading.

The document is not changed. The engine hands each text node to the line formatter in parts, bold, thin and regular, each with the offsets of its part of the node, so xpointers, selections, highlights, bookmarks, search hits and the positions exchanged with the server point at the same text with the option on and off. This is a change to crengine that the app carries as `engine/src/main/cpp/patches/0001-bold-word-starts.patch`: CMake copies the files a patch touches into the build tree, applies it there with `git apply` and compiles the copies, and the submodule stays upstream. A patch may change source files only, not headers, so every file of the engine sees the same declarations. Besides that, the patch makes `ldomXPointer::getRect` take the part of a node that holds an offset rather than its first or last part, and makes the formatter find where a paragraph with a styled first line (`::first-line`) goes on after that line by the offset in the node, not in the part, so the first line is not laid out twice.

Words are runs of letters with their marks and digits, an apostrophe between letters included. Only letters of scripts written in separate letters with spaces between words take part: Latin, Greek, Cyrillic, Armenian, Georgian and Hebrew. A part in another font would break the shaping of joined scripts such as Arabic and those of India, and scripts without word spaces such as Chinese and Thai have no words to find, so their text is left as it is. So are text already bold, headings, `pre` and code. The 600 part is wider and the 300 part narrower than the regular text, so turning the option on lays the book out again, as a new font size does; the place read is kept. A rule that matches nothing is added to the stylesheet while the option is on, so the layout the engine caches for a book is kept apart for each state.

Measured on the emulator (`shareding_api36`) on a 500-paragraph generated Russian FB2 at 720×1280 and 320 dpi: the look takes 334 pages in Roboto against 334 plain, 422 in Literata against 448 (5.8% fewer), and 358 in PT Serif against 358. The earlier half-word rule took 932 pages against 776 on a 5.9 MB book; this rule has not been measured on that book, and its layout time has not been re-measured.

### Screen on

While a book is on screen the reader keeps the screen on (`FLAG_KEEP_SCREEN_ON`) for the time chosen in "Keep the screen on": as the system sets, 2, 5, 10 or 20 minutes, or while the book is open; 10 minutes by default, as ReadEra keeps it ten minutes longer than the system does. Every touch and every new page, volume keys included, start the time again (`keepScreenOn`). When it runs out the flag is cleared and the system timeout takes over, so the screen goes off that much later. Leaving the book or the app clears the flag.

## Diagnostic build

A separate build for finding out why the app closes on a device (#147). It is not a fix and changes nothing in other builds.

### Building it

```sh
./gradlew :app:assembleFdroidDebug -PperigeeDiagnostics=true -PperigeeAbis=arm64-v8a,x86_64
```

The APK is `app/build/outputs/apk/fdroid/debug/app-fdroid-debug.apk`. The workflow `Diagnostic APK` (`.github/workflows/diagnostic.yml`) builds it on demand only (run by hand, `workflow_dispatch`), checks it, runs `DiagnosticTraceTest` on the JVM and `DiagnosticBuildTest` on an emulator, and uploads `diagnostic-apk` (the APK as `perigee-diagnostic.apk`, its package, label, source commit and `apksigner`'s full output in `perigee-diagnostic.txt`, its SHA-256) and, when found, `diagnostic-symbols` (the unstripped arm64-v8a `libperigee_engine.so` with the same build ID as the one in the APK). The tests' results are kept as `diagnostic-test-reports` whether they pass or fail.

The property changes the debug build only; release builds and builds without it stay as they are. With it, the debug build:

- is `org.evsyukov.perigee.diagnostic`, version name with `-diagnostic`, labelled "Perigee Diagnostics", debuggable and signed with the usual debug key. It installs beside the usual app and has a library, settings and files of its own; nothing of the usual app is read, copied or deleted;
- has the sign-in address activity (`bookorbit://oauth2-callback`) turned off, so that the usual app keeps the sign-in. Books are opened from files;
- starts a trace with its process (`DiagnosticsStartup`, a provider the manifest enables in this build only), whatever starts the process: the launcher, a share, a sync or the system after a crash;
- shows, in About, what to do and a "Save diagnostics" action.

### Trace

Kept in `noBackupFilesDir/diagnostics` and mirrored to the system log under the tag `PerigeeDiag`. A process run is a session; the last four are kept, so a crash, the service the system starts again and the activity opened after it are all there. A session keeps its latest 256 KiB in two parts of 128 KiB, each starting with the session's header; all sessions together stay within 1 MiB. An event is one line of printable ASCII of at most 512 bytes: sequence number, monotonic nanoseconds, thread id and name, event, `key=value` fields. Each line is written straight to the file, so it outlives a process that aborts right after. The writing takes time of its own: the timing it records is not the timing without it. A file that cannot be written stops the trace for the rest of the run, the report says so, and nothing is thrown into the app.

The header names the process (PID, start time), the build (package, version, source commit) and the device (maker, model, Android version, SDK, OS build, ABI). The events:

| Event | Where |
|---|---|
| `process.start`, `activity.create`, `activity.destroy` | process and main activity |
| `prefs.request` | a setting changed: smoothing and hinting before and after, font family and size |
| `reader.open`, `reader.relayout`, `reader.relayout.shown`, `page.shown` | the reader's model |
| `book.apply` (branch `laid_out`, `painted` or `copy_shown`), `book.applied`, `book.spare`, `bitmap.alloc`, `page.drawn` | `BookReader` |
| `doc.open`, `doc.apply`, `doc.applied` (the engine's hinting), `doc.repaint`, `doc.render`, `doc.rendered`, `doc.close` | `EngineDocument` |
| `native.apply.begin`, `.props` (the font manager's smoothing and hinting modes), `.laid_out`, `.end` | `applySettings` in the native library |
| `native.render.locked` (bitmap size), `.laid_out`, `.drawn`, `.unlocked` | `renderPage` in the native library |
| `compose.bind`, `compose.dispose` | the page's bitmap enters or leaves the composition |

A bitmap is named by its identity hash in all of them. `compose.bind` means the bitmap is in the composition, not that a frame with it reached the screen. The native stages reach the trace through `NativeEngine.stage`, called only while tracing is on; an exception it raises is cleared and one pending before is left alone. Fields are numbers, modes and names the app makes; the font family, device and version are cut to letters, digits and `._-:`. The trace holds no book text, title or path, no xpointer, no settings as a whole, no CSS, no account or address, and no exception messages. Nothing is sent anywhere.

### Saving

About → Save diagnostics opens the system's picker for a new text file and writes the report there off the main thread: the trace's state, the app's last eight process exits as `ActivityManager` recorded them (PID, reason, status, importance, time, process name; no description or trace of the exit), and the sessions kept. A place that cannot be written says so, and the action can be tried again.

### Using it

1. Install the diagnostic APK beside the usual app.
2. In the reading settings, pick the font and font size the usual app has.
3. Open the same book from a file.
4. Turn smoothing off, then on.
5. If the app closes, open it once more, then About → Save diagnostics, and send the file.

No other logs of the phone are needed.

## Tests

The engine is covered by instrumented tests in `engine/src/androidTest`, run with `./gradlew :engine:connectedDebugAndroidTest`:

- `EngineDocumentTest`, `EngineFeaturesTest` — one or more tests per method and per setting, on books generated by the tests.
- `GlyphDrawingTest` — smoothing off draws a page in exactly two colours and on in more, the reading position survives a change of each of the five drawing settings, the engine holds the hinting chosen, and ligatures give an English book full shaping through its loading. `:app`, `GlyphSettingsTest` pins the defaults to what the engine did before.
- `BookReaderTest` — page turning, drawing ahead, layout changes, calls from many threads, closing one book while another opens.
- Footnote size — `EngineFeaturesTest` measures the word "zebras" in the text and in a note of generated FB2 and EPUB books, one plain and one that sizes its notes down (a linked stylesheet with a smaller ancestor, rules for the note and its paragraphs, an inline style and a scaled root in EPUB; nested note sections and an embedded stylesheet in FB2): compact notes are smaller, notes at the size of the text are as wide and their lines as high as the text, with footnotes on and kept in the flow; every line of a long note is found on a page, and its last line is as high as a line of the text. These are positions and sizes in the flow of the book: how the footnote area at the bottom of a page continues a long note is not checked. Changing the size on the open book draws what a fresh opening draws, both ways; with a cache entry for the book on disk, reopening after each change of size draws what a copy of the book outside the cache draws (the test does not see whether a reopening was read from the entry); the FB2 reference and the paragraph spacing of notes are the same at both sizes. `BookReaderTest` changes the size on an open book at a place read, both ways, and compares the page with a fresh opening at that place without the cache, and turns the screen with notes at the size of the text. `:data`, `ReaderPreferencesTest` covers the default, an older installation and the choice across restarts; `:app`, `FootnoteSizeTest` the settings mapping, and `ReaderScreenTest` the switch, the stored value and the page drawn again.
- `:app`, `ReaderScreenTest` — the screen as the reader uses it: opening, turning by touch and swipe, reopening at the saved place, rotation, a changing screen size, menu, contents, bookmarks, search, settings, quotes, notes and stars, a quote made on the server appearing in the open book. `ZoneTest` covers the touch zones, `ScreenOnTest` the time the screen stays on. `:data`, `LibraryTest` covers what is stored.
- `ShippedFontsTest` — bundled families appear in the picker and render distinct pages. Android's Noto Serif is the first fallback on devices that supply it.
- `UserFontFilesTest` — adding and removing a local font updates the picker and the open book while keeping the reading position.
- `FaceOverBookCssTest` — the face the reader picks is drawn over a book that names fonts of its own, and over a book that is open when the face is changed; a font a book carries is the face drawn with the override off, the reader's face is drawn over it with the override on, and switching the override on and off on the open book keeps the place and draws what a fresh opening at that place draws.
- `EngineFeaturesTest`, the owner's CSS — a plain rule beats the indent, face, alignment and paragraph spacing settings; changed and reset on the open book it keeps the place and shows what a fresh opening shows; a cached layout follows it. The precedence itself is checked on the engine's resolved styles by `engine/tools/desktop/owner-css.sh` on the desktop (see its README); `:app`, `StylesScreenTest` and `UserCssPreferenceTest` keep the owner's text as written.
- `FaceMetricsTest` — the requested em reaches the engine unchanged in every shipped face; faces keep their own letter and line metrics; line spacing scales each face; a book's line height is kept; the largest sizes are drawn and a face change keeps the place.
- `BookFaceTest` — with the override off, a book that names a face draws the same page whatever face is picked; a book that carries its face draws one page for two picks, in the face it carries; a face changed on the open book changes no pixel.
- `OverhangLimitTest` — two pages at the largest size, laid out as the app lays them out: without the limit some hyphen is cut off at the screen's edge, with it nothing on any screen of a Russian and an English book; at 18 dp every screen is the same with and without it. The limit set, changed and taken away on an open book draws what a fresh opening draws; two books open at once keep their own; a reopening after the layout was cached with another limit draws what a fresh opening draws (whether the cache was read is checked by the native measurements, not here); the reader keeps its place through the largest size, one page and back, and does not show a spare copy laid out without the limit. `:app`, `LargeTextTest` — the sizes and the visible margin from `laidOut`; `ReaderScreenTest` — the size grows step by step from 40 to 48 dp and no further, and the switch for one page sits next to the size and is kept across a restart; `:data`, `ReaderPreferencesTest` — 48 dp and one page outlive a restart.
- `ControlPagesTest` — control pages compared with accepted pictures in `engine/src/androidTest/assets/golden`. The pages are set in PT Serif from the test assets, so they do not depend on the fonts of the device. The class comment says how to accept a new look.

## Rotation

While a book is open the screen keeps the orientation it has, as in ReadEra: the activity is locked (`SCREEN_ORIENTATION_LOCKED`). When the device is held another way for a moment, a button in the bottom corner offers to turn the screen, for four seconds; pressed, it lets the system turn the screen the way the device is held, and the new orientation is locked in turn. The activity is not made anew on a rotation (`configChanges`): Compose lays the screen out again in it. The button asks for the very orientation it showed, not for whatever the sensor says when it is pressed; a turn that does not come within two seconds leaves the screen locked again. Upside down is not offered. A rotation to the area the screen settled at before in that orientation is laid out at once; any other new size waits 100 ms for the screen to settle. Touches count again as soon as the new page is shown; the contents' page numbers are counted after it. The reader logs page areas, layouts and the second copy with their times under the tag `Perigee.Reader`.

A second copy of the book is kept laid out for the screen turned the other way (`BookReader.prepareSpare`); a rotation to that page size swaps the copies and shows the book at once, and the copy shown before waits for the way back. The copy is opened without the engine's cache, which belongs to the first. It is laid out 0.3 s after the book was laid out — opened, turned, set anew — and three seconds after the reader last turned a page, as it holds the engine for as long as a rotation would. On the reader's phone, with the delay at three seconds after every layout, a reader turning the screen every three seconds never got the copy: every rotation was laid out anew in 0.4 to 0.5 s, the system's turning of the screen taking under 0.1 s of that. The page area of the other orientation has to be the very one the screen gives: it is learnt from the screen the first time the book is shown in that orientation and kept across starts (`KnownViewports`), so the first rotation after the app is installed is the slow one. Settings changed since the copy was laid out make it miss, and it is laid out again after the next pause. On the emulator, after a pause, the text was on screen 0.5 to 0.8 s after the button was pressed, the system's turning of the screen included. Meanwhile the screen is the colour of the page with the busy mark, not the old page cut to the new shape.

A new page size and new settings are laid out in one go, at the new size (`EngineDocument.apply` with a width and height), and the stylesheet is given to the engine again only when it changed: before, a rotation laid the book out twice and styled it afresh. Text is shaped by HarfBuzz without ligatures (the engine's kerning mode 2), and in full (mode 3) with the Ligatures setting on, or for books in scripts whose letters join or reorder: Arabic, Persian, Urdu, Hebrew, Yiddish, the scripts of India and Sri Lanka, Thai, Lao, Khmer, Burmese, Tibetan and a few more, by the book's language. Measured on the reader's phone on a 2.8 MB FB2 of 1620 pages, a rotation lays the book out in 4.0 s with full shaping, 0.8 s with light shaping, 0.75 s with FreeType kerning or none; hyphenation does not count. On the desktop, on two other books, full shaping cost only 9 % to 19 % more (`docs/spikes/font-drawing.md`); the phone's figure has not been measured again. A Russian page comes out the same to the pixel either way; an English one loses the fi, fl and ffi ligatures and keeps its kerning pairs. A Russian book with Arabic passages in it gets light shaping, and the Arabic is drawn wrong.

## Reference: ReadEra

Observed in ReadEra Premium on a OnePlus phone, 2026-10-12. This is what the reading screen of Perigee is modelled on.

### Reading settings panel

Opened from the gear in the top bar, titled "Settings for EPUB, FB2, MOBI, DOC, DOCX, RTF, TXT and CHM":

- Page turning: horizontal, vertical.
- Colour scheme: Day, Night, Night contrast, Sepia, Sepia contrast, Twilight, Console, and a "switching" entry.
- Font: Comfortaa, Droid Serif, Literata, Merriweather, Noto Serif, PT Sans, PT Serif, Roboto, and a gear for managing fonts.
- Font size: a number with minus and plus buttons.
- Font boldness: a slider.
- Line spacing: a percentage with minus and plus buttons; 120 % on the phone observed.
- Align text: justify, left, centre, right, with a "Hyphenation" switch on top and a "Paragraph" submenu below.
- Paragraph: paragraph spacing as a percentage with minus and plus (20 % on the phone observed) and a "Paragraph indent" switch.
- Page margins: a switch.
- A button to the general settings.

### Reading screen

- Top bar: back, text-to-speech, search, contents, settings, menu; under it the title, author and chapter.
- Bottom: "586 of 853", a progress line with chapter marks, buttons for the page grid, rotation lock and pin.
- The page: text nearly to the screen edges with margins off, hyphens hanging in the right margin, a thin progress line with chapter dots at the bottom.

### General settings that concern reading

- Full-screen mode.
- Page turning and page pointer: turn animation; volume keys turn pages; the page pointer is a line with the current position, or hidden; tap schemes, separately for horizontal and vertical turning — (1) right part forward, left part back, (2) bottom part forward, top part back, (3) any part forward, or off.
- Text-to-speech; translator, dictionary, web search.
- Brightness by sliding along the left edge of the screen.
- Day and night switched by touching the top left corner.
- Bookmark by touching the top right corner.
- Keep the screen on ten minutes longer than the system does.
- Continue the last book on start.
