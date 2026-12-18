# How close can OpenDyslexic lines sit? [#305](https://github.com/juev/perigee/issues/305)

On the [test page](line-spacing/page.fb2) the 80% setting gives OpenDyslexic 28 lines instead of 22. At an explicit `line-height: 1.3` it fits 31. Both leave the letters clear of each other. The first contact occurs at 62 px, where the left foot of Д in «Дру́г» meets a dot of Ё below. This limit applies to one passage. Reading comfort needs separate testing.

## Same text, same size setting

Each cell gives **baseline distance in pixels / lines on the first page**. Links in the data columns show the first seven lines at native resolution. Percentages scale the font's natural height here. Unitless CSS values multiply the [adjusted em](optical-size.md) with reader spacing at 100%.

| Setting | OpenDyslexic (59 px em) | Literata (66 px em) | PT Serif (67 px em) |
|---|---:|---:|---:|
| Natural, 100% | [107 / 22](line-spacing/open-100pct.png) | [98 / 24](line-spacing/literata-100pct.png) | [89 / 26](line-spacing/pt-serif-100pct.png) |
| [90%](line-spacing/measurements.csv) | 96 / 25 | 88 / 27 | 80 / 30 |
| 80% | [85 / 28](line-spacing/open-80pct.png) | [78 / 30](line-spacing/literata-80pct.png) | [71 / 33](line-spacing/pt-serif-80pct.png) |
| CSS 1.50 | 88 / 27 | 99 / 24 | 100 / 24 |
| CSS 1.40 | 82 / 29 | 92 / 26 | 93 / 25 |
| CSS 1.30 | [76 / 31](line-spacing/open-1.3.png) | [85 / 28](line-spacing/literata-1.3.png) | [87 / 27](line-spacing/pt-serif-1.3.png) |
| CSS 1.20 | 70 / 34 | 79 / 30 | 80 / 30 |

With narrow margins, none of these rows clipped ink or produced contact. A fixed 1.40 would **increase** PT Serif's pitch from 89 to 93 px. The [spacing multiplier](../specs/reader.md#fonts) also affects books with explicit spacing: 80% of a book's 1.2 em requests 0.96 em before engine limits and rounding.

## Contact and clipping

| OpenDyslexic CSS | Pitch | Lines | Adjacent pairs touching or overlapping | Shared pixels | Pixels clipped without margins |
|---|---:|---:|---:|---:|---:|
| 1.12 | 66 | 36 | 0 | 0 | 0 |
| 1.11 | 65 | 36 | 0 | 0 | 9 |
| 1.07 | 63 | 38 | 0 | 0 | 18 |
| [1.06](line-spacing/open-1.06.png) | 62 | 38 | 4 | 0 | 18 |
| 1.05 | 61 | 39 | 5 | 20 | 28 |

At 63 px the closest strokes still have a blank pixel between them. At 62 px they occupy neighboring pixels. At 61 px they share pixels. The two control faces never touched in the [sweep](line-spacing/measurements.csv). Their smallest observed pitches were 66 and 67 px even as requested line height fell to 0.80.

With margins, no reference ink was lost at any tested setting. Removing the margins while keeping the text area fixed exposed a separate risk: OpenDyslexic lost pixels from the first Ё at 65 px. At 80 px pitch, exactly 30 lines filled the page and the bottom edge cut off 137 pixels in Literata and 13 in PT Serif. A shorter pitch can leave more space below the last line, so clipping need not increase at every step.

## What to offer

[#246](https://github.com/juev/perigee/issues/246) kept natural line metrics and publisher spacing. [#271](https://github.com/juev/perigee/issues/271) set the default multiplier to 100%. [#301](optical-size.md) changed the em used to draw the text. The [reader](../specs/reader.md#fonts) still scales the resulting natural or book-provided line height.

The [reader settings](../specs/reader.md#fonts) default to **Compact** when no spacing is saved. The cap of 1.30 em leaves shorter natural lines alone. Existing profiles keep their saved percentages.

Use the compact mode or the percentage control one at a time. Multiplying 1.30 by 80% requests 1.04 em, inside the [collision range](line-spacing/measurements.csv) here.

## Measurement

- Desktop `gaps` at `5c57463`, crengine `ab1981c`, with a temporary probe. Use `readingEm` after applying render DPI: 18 dp at 560 dpi requests 63 px, with 336 render dpi and weight 0. Use Light shaping, hinting 2, fractional positioning 3, no hyphenation, black on white.
- [FB2 input](line-spacing/page.fb2): eight short Russian paragraphs repeated eight times. The fourth uses emphasis. The fifth and sixth include combining acute accents. The sixth includes Armenian. Fixed lines keep each pair aligned across settings. Counts measure vertical capacity; freely wrapped prose will break differently.
- [OpenDyslexic Regular 0.990](opendyslexic-webview/README.md) with synthetic italic, bundled Literata and PT Serif with their italic files. Register [Noto Sans Armenian 2.008](https://github.com/google/fonts/tree/main/ofl/notosansarmenian) as the sole fallback (`0870908d8318435a5daf1cd280ae15063f990cd9ad60f3e94c734ce9e1ffef71`, SHA-256). The probe confirmed fallback glyph lookup for Հ. Android may supply a different fallback.
- Render 1272 × 2512 px with 28 px side margins, 42 px above and 70 px below. Repeat at 1216 × 2400 px without margins. Set `body, section, p` to left alignment, zero padding, margins and indent. The [settings sweep](line-spacing/measurements.csv) uses `line-height: normal` at 100%, 90% and 80%, then unitless 1.50 through 0.80 in steps of 0.01 at 100%.
- Record each baseline as `y0 + font->getBaseline()` at `DrawTextString` in `lvtextfm.cpp`. Count distinct baselines on page one. For each face and canvas, isolate the eight line masks from a separate `line-height: 3` render. Ink means grey below 128 on a scale of 0–255. Align masks at the measured baselines. Count adjacent pairs with ink within one pixel horizontally and vertically, and count exact overlaps separately. Check for reference pixels outside the canvas and missing inside the rendered page. These measurements omit faint antialiasing and do not establish safe spacing for other texts, sizes or devices.
