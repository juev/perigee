# Narrow-column justification with bundled Literata (#337)

Desktop, synthetic Playwright experiment. This is research evidence, not a
production change, and not an Android WebView or phone measurement. It uses
no private text.

Script: [`justification_probe.py`](justification_probe.py)

```sh
CHROME=/path/to/chromium \
  uv run --with playwright==1.66.0 python \
  docs/research/integrated-foliate/justification/justification_probe.py
```

`--json` prints the full per-paragraph measurements. The run recorded here
used Playwright 1.66.0 and Chromium `158.0.8127.88`.

## Setup

- Font: the actual bundled `engine/src/main/assets/crengine/fonts/Literata-Variable.ttf`
  (regular variable face), SHA-256
  `b41138c9373112f32abb589cc22e8674b06ed4048b0c513be922bdd26f274440`.
  It is loaded through `@font-face`; `document.fonts` reported it `loaded`,
  `document.fonts.check(..., "Проверка кириллицы")` was true, and the first
  Cyrillic glyph measured 12.27 px wide.
- Text: nine original synthetic Russian paragraphs, `lang="ru"`: three short
  blocks and six normal multi-line paragraphs. No private text.
- Widths: 240, 300 and 360 CSS px of **content** width. At the trial's default
  18 px font size these approximate narrow columns on small/typical phones
  with the 8 px narrow margin (320 px viewport → 304 px content; 360 → 344;
  412 → 396) and a typical 360 px viewport with the 34 px wide margin (292 px
  content). Margins are otherwise isolated out of this probe.
- Type: bundled Literata at 18 px, line-height 1.5, paragraph indent
  1.2 em, `word-break: normal`, `overflow-wrap: normal`. The trial defaults
  are `text-align: justify`, `hyphens: auto` (`-webkit-hyphens: auto`).
  The left control changes only `text-align` to `left`; it keeps the same
  wrapping and hyphenation settings.

The synthetic corpus deliberately includes ordinary Russian long words such as
`достопримечательностями`, `сельскохозяйственный` and
`высококвалифицированный`, but no URLs or other unbreakable tokens.

## Metrics

- **Inter-word gap**: for each line, the next word box's left edge minus the
  previous word box's right edge, divided by `font-size`, in em. This is the
  rendered word-box gap (the CSS space plus adjacent side bearings), not a
  screenshot ink scan. In the left control the natural gap is
  p50/p95/p99/max 0.199/0.200/0.200/0.200 em at every width.
- **Gap outliers**: shares/counts of gaps above 0.75 em, 1.0 em and 1.5 em.
  0.75 em is the crengine loose-line repair threshold, not a CSS property;
  it is used here only as a comparison threshold. `lines >1 em` counts lines
  whose widest gap exceeds 1.0 em.
- **Tails**: distance from the paragraph's right content edge to the last
  word-box right edge, in em. Reported as the average and maximum of each
  paragraph's final line ("last tail"), and the maximum on any non-final line.
  On justified non-final lines this is normally zero; a one-word-fragment
  line cannot be stretched to the edge and shows a non-final tail.
- **Line counts and hyphenation**: total lines across the nine paragraphs,
  and the number of words split across lines.
- **Text integrity**: for every variant and paragraph, the script checks
  `innerHTML`/`textContent` are unchanged, a DOM selection over the paragraph
  equals the source text, every visible non-whitespace character appears once
  in line order, and word fragments appear in monotonic reading order with
  every token present. All 216 paragraph×variant×width runs passed, with no
  page errors.

Chromium reported `CSS.supports` true for `text-wrap: pretty`,
`text-wrap: balance`, `hyphenate-limit-chars: 4 2 2` / `6 3 3`,
`text-justify: inter-word` and `hyphens: auto`. Computed styles confirmed the
tested values were applied (for example `text-wrap=pretty/balance` and
`hyphenate-limit-chars=6 3 3`). `text-wrap: balance` only changed paragraphs
that fit within Chromium's balance line limit: at 240 px every paragraph was
7–24 lines and balance was identical to the baseline; at 300 px the two
6-line short paragraphs changed; at 360 px the three 5–6-line short
paragraphs changed. Long paragraphs were unchanged.

## Results

Rows for `justify-inter-word` were identical to `justify` at every width and
are omitted from the tables; `justify-hyph4` was also identical to `justify`
at every width. The full rows, including those variants, are in the script
output.

### 240 px content width

| variant | lines | hyph | gaps | p50 em | p95 em | p99 em | max em | >0.75 em | >1.0 em | >1.5 em | lines >1 em | last tail avg em | last tail max em | non-final tail max em |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| left | 153 | 62 | 360 | 0.199 | 0.200 | 0.200 | 0.200 | 0 (0.0%) | 0 (0.0%) | 0 (0.0%) | 0 | 7.08 | 9.31 | 5.07 |
| justify | 153 | 62 | 360 | 0.521 | 1.390 | 2.332 | 2.893 | 103 (28.6%) | 53 (14.7%) | 15 (4.2%) | 27 | 7.08 | 9.31 | 0.94 |
| justify-pretty | 153 | 60 | 358 | 0.522 | 1.485 | 2.732 | 3.671 | 107 (29.9%) | 57 (15.9%) | 16 (4.5%) | 29 | 6.76 | 8.75 | 0.94 |
| justify-balance | 153 | 62 | 360 | 0.521 | 1.390 | 2.332 | 2.893 | 103 (28.6%) | 53 (14.7%) | 15 (4.2%) | 27 | 7.08 | 9.31 | 0.94 |
| justify-hyph6 | 155 | 47 | 343 | 0.576 | 1.820 | 3.553 | 4.319 | 122 (35.6%) | 65 (19.0%) | 28 (8.2%) | 38 | 7.04 | 9.63 | 2.20 |
| justify-no-hyphens | 164 | 0 | 287 | 0.923 | 4.324 | 6.206 | 6.797 | 169 (58.9%) | 125 (43.6%) | 84 (29.3%) | 85 | 6.04 | 10.10 | 10.20 |

### 300 px content width

| variant | lines | hyph | gaps | p50 em | p95 em | p99 em | max em | >0.75 em | >1.0 em | >1.5 em | lines >1 em | last tail avg em | last tail max em | non-final tail max em |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| left | 122 | 51 | 380 | 0.199 | 0.200 | 0.200 | 0.200 | 0 (0.0%) | 0 (0.0%) | 0 (0.0%) | 0 | 9.96 | 12.98 | 4.11 |
| justify | 122 | 51 | 380 | 0.461 | 1.102 | 2.181 | 2.364 | 59 (15.5%) | 29 (7.6%) | 4 (1.1%) | 13 | 9.96 | 12.98 | 0.00 |
| justify-pretty | 122 | 46 | 375 | 0.466 | 1.464 | 2.287 | 2.572 | 94 (25.1%) | 61 (16.3%) | 15 (4.0%) | 25 | 7.04 | 10.24 | 0.00 |
| justify-balance | 122 | 49 | 378 | 0.461 | 1.301 | 1.893 | 4.465 | 67 (17.7%) | 39 (10.3%) | 8 (2.1%) | 16 | 8.88 | 12.98 | 0.00 |
| justify-hyph6 | 122 | 35 | 364 | 0.557 | 1.457 | 2.181 | 2.364 | 97 (26.6%) | 60 (16.5%) | 18 (4.9%) | 26 | 7.41 | 12.98 | 0.00 |
| justify-no-hyphens | 129 | 0 | 322 | 0.754 | 2.426 | 6.441 | 8.133 | 162 (50.3%) | 113 (35.1%) | 55 (17.1%) | 53 | 9.15 | 13.44 | 4.27 |

### 360 px content width

| variant | lines | hyph | gaps | p50 em | p95 em | p99 em | max em | >0.75 em | >1.0 em | >1.5 em | lines >1 em | last tail avg em | last tail max em | non-final tail max em |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| left | 99 | 46 | 398 | 0.199 | 0.200 | 0.200 | 0.200 | 0 (0.0%) | 0 (0.0%) | 0 (0.0%) | 0 | 6.52 | 15.98 | 4.13 |
| justify | 99 | 46 | 398 | 0.391 | 0.776 | 1.470 | 2.263 | 33 (8.3%) | 9 (2.3%) | 3 (0.8%) | 4 | 6.52 | 15.98 | 0.00 |
| justify-pretty | 99 | 42 | 394 | 0.398 | 0.992 | 1.487 | 2.263 | 49 (12.4%) | 19 (4.8%) | 3 (0.8%) | 7 | 5.55 | 13.14 | 0.00 |
| justify-balance | 99 | 40 | 392 | 0.407 | 1.334 | 2.049 | 5.955 | 54 (13.8%) | 30 (7.7%) | 16 (4.1%) | 12 | 3.83 | 9.78 | 0.00 |
| justify-hyph6 | 100 | 38 | 389 | 0.436 | 1.134 | 1.470 | 2.263 | 63 (16.2%) | 29 (7.5%) | 3 (0.8%) | 10 | 7.00 | 15.98 | 0.00 |
| justify-no-hyphens | 106 | 0 | 345 | 0.765 | 2.077 | 2.770 | 11.466 | 176 (51.0%) | 114 (33.0%) | 43 (12.5%) | 41 | 9.10 | 17.20 | 0.00 |

## Findings

- **The baseline reproduces the problem class.** CSS default `justify` with
  bundled Literata and `hyphens: auto` produced gaps up to 2.893 em at 240 px,
  2.364 em at 300 px and 2.263 em at 360 px. At 240 px, 14.7% of inter-word
  gaps exceeded 1.0 em and 27 lines had at least one such gap. The phone
  report's 179 px gap is an ink measurement on a different setup; this
  desktop probe shows that CSS justification itself, not a missing font, can
  create multi-em outliers.
- **`text-wrap: pretty` is not a fix.** It reduced last-line tails (for
  example 300 px average 9.96 → 7.04 em; 360 px 6.52 → 5.55 em) but worsened
  the gap distribution everywhere: at 240 px max 2.893 → 3.671 em and
  >1.0 em 53 → 57; at 300 px >1.0 em 29 → 61; at 360 px >1.0 em 9 → 19.
  It also reduced hyphenated words slightly (51 → 46 at 300 px). Moving words
  to shorten the last line can make earlier justified lines looser.
- **`text-wrap: balance` is not a fix and can be much worse.** It only
  affected short blocks (≤6 lines in Chromium 158); at 240 px it was
  metrics identical to baseline because every paragraph was 7+ lines.
  Where it applied, it made a short paragraph much looser: 300 px max
  2.364 → 4.465 em (>1.0 em 29 → 39), 360 px max 2.263 → 5.955 em
  (>1.0 em 9 → 30). It shortened last-line tails (360 px average 6.52 →
  3.83 em) by creating large interior gaps. Long paragraphs were unchanged.
- **Tuning `hyphenate-limit-chars` did not help.** A more permissive
  `4 2 2` was identical to `auto` at all widths. Stricter `6 3 3` reduced
  hyphenated words (for example 51 → 35 at 300 px) and worsened outliers:
  240 px max 4.319 em and 65 gaps over 1.0 em; at 360 px 29 gaps over
  1.0 em versus 9 for baseline.
- **`text-justify: inter-word` had no observable effect** for this Russian
  text in Chromium 158: every metric and line count matched baseline.
- **Hyphenation is useful but insufficient.** Turning it off increased line
  counts (164/129/106 versus 153/122/99) and produced extreme gaps (max
  6.797/8.133/11.466 em; 43.6%/35.1%/33.0% of gaps over 1.0 em).
- **The left control proves the trade-off.** It had no stretch outliers
  (every gap 0.199–0.200 em) and the same line counts as baseline, but its
  right edge was ragged at every width: final-line tail averages
  7.08/9.96/6.52 em and non-final maximum tails 5.07/4.11/4.13 em. A
  justified line with a single word fragment can also have a non-final tail
  (0.94 em baseline at 240 px; 0 at 300/360 px), because there is no second
  gap to stretch.
- **Text integrity and line counts stayed stable.** All variants preserved
  the DOM, text content, selection text and visible character order. Total
  lines were 153/122/99 for baseline, pretty, balance and hyph4; 155/122/100
  for hyph6; 164/129/106 without hyphenation.

## Recommendation

Do not change production or trial CSS on this evidence. In desktop Chromium
158, none of the tested standards-based CSS-only options reduces the
inter-word outliers while preserving justified alignment: `pretty` and
`balance` trade last-line tails for worse interior gaps, `hyphenate-limit-chars`
either does nothing or worsens gaps, and `text-justify: inter-word` is a
no-op here. Keep CSS default justification with hyphenation, and keep the
existing left-alignment option as the only tested way to remove stretch
outliers.

A real ceiling on word spacing or paragraph-wide line breaking is not
available as a standard CSS property in this setup; that requires a layout
engine feature (the existing crengine ceiling/paragraph breaker described in
`docs/specs/reader.md`) or a different text-layout implementation. Such a
change is outside this synthetic CSS probe and needs actual WebView/phone
validation. Also verify `text-wrap: pretty/balance` behavior on the target
WebView version before relying on any negative result there.

## Limits

Desktop Chromium `158.0.8127.88` only, not Android WebView or a phone. One
regular bundled Literata face, 18 px, 9 synthetic paragraphs, 3 widths, no
spreads, margins, fallback fonts, italics/bold, or unbreakable URLs. Gap and
tail values are DOM range geometry in em, not screenshot ink measurements;
line-height/vertical spacing is not measured. The corpus is small and
deliberately contains long Russian words, so percentages are evidence of the
mechanism, not population estimates.
