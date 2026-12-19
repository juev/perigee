# Russian book layout: three alternatives to crengine

**Keep crengine as the baseline.** StaticLayout matched its six pages of PT Serif with fewer hyphenated lines, but needed a paginator and did not parse a book. KitePDF read both EPUB and FB2, but did not put the note on the citing page. Rito left the widest gaps and rejected the variable Literata face in pinned mode. These are desktop experiments for #335, not an Android migration decision. See also the [web engine study](../web-trial/selection.md).

## First pass: where do lines break?

The last three paragraphs of the [Russian sample](../opendyslexic-webview/sample.txt) contain 396 characters excluding paragraph separators. We used PT Serif at 24 px with a 32 px line step, zero margins, left alignment and no hyphenation. KitePDF and Rito opened an EPUB; StaticLayout received the same plain text. The two panels show cropped desktop renders, not phone screenshots.

**360 × 900.** All three produced 15 lines. KitePDF and StaticLayout agreed on every break. Rito differed on lines 6–9. No text was lost.

![PT Serif at 360 px: compare the start of paragraph two](comparison-360.png)

**640 × 900.** All nine lines matched across the three layouts. Matching text does not imply identical pixels.

![PT Serif at 640 px: the same nine lines in each column](comparison-640.png)

## Second pass: full pages and Russian hyphenation

We added a paragraph with long words and repeated the four paragraphs five times (2,765 characters). Each image below shows the first page, 360 × 640 px, justified, no margins, Russian language and automatic hyphenation requested. Font size and line step were 24/36 px unless otherwise noted. Measurements cover the full sample, not just the first page.

| Renderer | What ran |
|---|---|
| KitePDF 0.15.0 | JVM, AWT canvas, Russian hyphenation set registered. Base setting 16 mapped the embedded CSS to the target pixels. |
| Rito 4.3.0 | `@ritojs/core` WASM in headless Chromium with pinned fonts, not native Android FFI. No automatic hyphens observed. |
| StaticLayout | Robolectric 4.18.1, SDK 35 native graphics, `ru-RU`, high-quality breaks, normal hyphenation, inter-word justification. A test paginator sliced the layout at whole lines. |
| crengine | Perigee `92e3a8f`, desktop build with patches on `ab1981c`, Russian patterns, 96 dpi and 100% line spacing to preserve CSS pixels. |

An early fixture referenced a literal `url(FONT)`. KitePDF used fallback glyphs. We fixed the URLs, checked the archive entries and reran the EPUB trials. Only corrected results appear here. PT Serif and Literata came from the engine assets; OpenDyslexic Regular matched the [font catalogue](../../../app/src/main/assets/font-catalog.tsv).

### PT Serif

![Justified PT Serif: KitePDF, Rito, StaticLayout and crengine](pt-panel.png)

### Literata Variable

Rito reported `the pinned font policy does not support variable font faces`. We left its column out rather than substitute another font.

![Literata: KitePDF, StaticLayout and crengine](lit-panel.png)

### OpenDyslexic

StaticLayout reported a natural height of 43 px. The test applied −7 px of extra spacing to keep the same 36 px step. This is not a recommendation for reader defaults.

![OpenDyslexic: compare the width of the gaps between words](dys-panel.png)

### PT Serif at 40/60 px

![Large PT Serif: compare the first few lines and line endings](large-panel.png)

### Measurements

Hyphenated line endings counted in the layout outputs:

| Sample | KitePDF | Rito | StaticLayout | crengine |
|---|---:|---:|---:|---:|
| pt | 40 | 0 | 20 | 35 |
| lit | 50 | unavailable | 25 | 65 |
| dys | 35 | 0 | 35 | 45 |
| large | 65 | 0 | 45 | 75 |

The table below uses ink, not font advances. We treated grayscale values below 185 as ink and grouped rows separated by at most four blank rows into bands. For bands starting at x ≤ 6 and ending at x ≥ 354 (exclusive right edge), we measured the longest internal run of blank columns. **Typical** and **Max** are the median and maximum of those runs, including two-word lines. **Bottom** is the median blank space below the last ink on each page except the last. All distances are pixels. Fewer pages or tighter spacing alone do not establish readability.

| Sample | Engine | Pages | Bands | Typical | Max | Bottom |
|---|---|---:|---:|---:|---:|---:|
| pt | KitePDF | 7 | 105 | 13 | 43 | 32 |
| pt | Rito | 7 | 115 | 19 | 144 | 32 |
| pt | StaticLayout | 6 | 100 | 11.5 | 42 | 34 |
| pt | crengine | 6 | 100 | 12.5 | 42 | 32 |
| lit | KitePDF | 8 | 120 | 13 | 63 | 31 |
| lit | StaticLayout | 8 | 120 | 16.5 | 51 | 30 |
| lit | crengine | 7 | 115 | 10 | 24 | 31 |
| dys | KitePDF | 10 | 155 | 41 | 87 | 31 |
| dys | Rito | 10 | 170 | 51 | 248 | 31 |
| dys | StaticLayout | 10 | 155 | 42 | 85 | 28 |
| dys | crengine | 10 | 155 | 41 | 126 | 31 |
| large | KitePDF | 19 | 180 | 27 | 96 | 47 |
| large | Rito | 20 | 190 | 29 | 201 | 54 |
| large | StaticLayout | 18 | 180 | 31 | 104 | 50 |
| large | crengine | 18 | 175 | 22.5 | 116 | 49 |

Run `python3 replay.py` here to recompute this table from [164 page measurements](pages.csv). The script aggregates the saved measurements; it does not run the engines. [Fixture generator](fixtures.py): in an empty scratch directory, place `sample.txt` from the link above and the three font files as `pt.ttf`, `lit.ttf` and `dys.otf`, then run the script with Python 3. It writes the second-pass books and plain text in the current directory.

## Notes, style and selection

The red word *ветер* tests a publisher style, not a reader override. A link points to an `aside` with `role="doc-footnote"` at the end of the chapter. StaticLayout did not receive markup and is omitted.

![The red word and note reference on page one; only crengine shows the note at the bottom](note-panel.png)

- crengine placed the note at the bottom of page one **and repeated it** in the flow on page two. Search found the in-flow copy.
- KitePDF classified both ends of the note link but kept the text on page two. Its inclusive character range 12–16 returned *ветер*.
- Rito resolved the anchor on page two as an ordinary link, not a footnote. The selected word resolved back to its source range.
- StaticLayout passed offset hit tests, though some highlight paths extended beyond the bounds. These tests do not establish compatibility with saved XPointers or synced selections.

## FB2

![The same FB2 paragraphs with KitePDF converter defaults and a styled crengine page](fb2-panel.png)

Both readers recovered the text. KitePDF used converter defaults (16 px margins, 40 px indent, 22.4 px line step, left aligned, no hyphens). crengine used a test stylesheet at 24/36 px without indentation. The resulting three and six pages are **not** a like-for-like density comparison.

## Longer input: different operations, not a speed ranking

One chapter repeated the four paragraphs 200 times (110,600 characters). This does not model a multi-chapter library book. Memory includes the host runtime; Chromium PSS is not process RSS.

| Host | Pages | Timed operation | Memory |
|---|---:|---|---|
| crengine | 236 | Median of five: render 15 ms; drawing separately 74 ms | Peak RSS 19,412 KiB |
| StaticLayout | 236 | Build from text 322 ms; scan separately 332 ms | JVM peak RSS 356,840 KiB |
| Rito | 275 | Reader creation and book commit 491 ms | Chromium tree peak PSS 437.3 MiB |
| KitePDF | 250 | JVM EPUB layout 1,608 ms | JVM peak RSS 238,572 KiB |

Only crengine has repeated timings here. Before considering a switch, compare the same operations on one physical device, including first visible page, page turns, memory, reader CSS overrides and offline restoration of existing positions and quote endpoints.
