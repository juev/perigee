# Line height and `linePercent` in the Foliate reader trial (#337)

[`spacing_probe.py`](spacing_probe.py) measures the CSS pitch of the bundled
fonts on synthetic text. `tools/foliate/test_reader.py` now carries the
desktop RED test for the new optional JS input `linePercent`.

## Baseline contract

`reader.js` accepts only `line`, a CSS `line-height` multiplier. The Android
host (`TrialReader.kt:lineMultiplier`) sends compact as `1.3` and a percentage as
`percent / 100`. Thus on a 26 px font:

| Input | Old CSS | Literata pitch | PT Serif pitch |
|---|---|---:|---:|
| Natural 100% | `line-height: 1` | 26 px | 26 px |
| Compact | `line-height: 1.3` | 33.8 px | 33.8 px |

100% is wrong: it is tighter than Compact, and it uses the em instead of the
font's natural line height. Literata's natural line is 39 px at 26 px, so 100%
must be taller than the 33.8 px compact cap.

## Natural metric of the bundled faces

The files in `engine/src/main/assets/crengine/fonts/` have:

| Face | hhea ascent / descent / lineGap | Natural ratio | 26 px product | Rounded metric |
|---|---:|---:|---:|---:|
| Literata Variable | 1177 / -308 / 0 | 1.485 em | 38.61 px | 39 px |
| PT Serif Regular | 1039 / -286 / 0 | 1.325 em | 34.45 px | 34 px |

Both faces set `OS/2` typo metrics equal to `hhea` (Literata sets
`USE_TYPO_METRICS`). crengine's `LVFont::getHeight()` uses FreeType's
`face->size->metrics.height`, rounded by `FONT_METRIC_TO_PX`, giving 39 px and
34 px. Desktop Chromium's `line-height: normal` gives the same whole-pixel
pitches, 39 px and 34 px.

Patch `0015-compact-line-spacing.patch` caps Compact at
`min(font->getHeight(), font->getSize() * 13 / 10)`. At 26 px CSS, `1.3 em` is
33.8 px, so both faces are capped (Literata by 5.2 px, PT Serif by only 0.2 px).
crengine's integer arithmetic floors its own cap to 33 px at this size; the JS
contract keeps CSS `1.3em`, which measures 33.8 px (`33.796875` in Chromium's
layout units), matching the existing compact multiplier.

`spacing_probe.py` reproduces the desktop measurements at 26 px:

```
font | 100% natural | 110% | 80% | compact
|---|---:|---:|---:|---:|
literata | 39.000px (9 lines) | 42.906px (9 lines) | 31.203px (9 lines) | 33.797px (9 lines)
ptserif | 34.000px (8 lines) | 37.406px (8 lines) | 27.203px (8 lines) | 33.797px (8 lines)
```

## New JS input

Add an optional settings key `linePercent`:

- `linePercent: 0` — Compact: `min(natural line height, 1.3 em)`; 33.8 px for
  both faces at 26 px.
- `linePercent: 100` — natural line height from `line-height: normal`: 39 px
  for Literata, 34 px for PT Serif at 26 px.
- `linePercent: 110`, `80`, … — percentages of that natural height:
  Literata 42.9 / 31.2 px, PT Serif 37.4 / 27.2 px.
- When `linePercent` is present it takes precedence over `line`. When it is
  absent, `line` keeps its old meaning (CSS multiplier of `font-size`) and
  existing callers/configure calls do not change.

## RED test and expectations

Command (desktop Chromium via Playwright, no Android build or Gradle):

```sh
CHROME=/path/to/chromium \
  uv run --with playwright==1.66.0 python tools/foliate/test_reader.py
```

`test_natural_line_percent` writes a one-paragraph synthetic EPUB and opens it
at 26 px, 500 × 1000 viewport, 16 px margin, left aligned, no hyphenation, for
`/fonts/literata` and `/fonts/ptserif` (served from the bundled TTF files). It
reads `getComputedStyle(p).lineHeight` and the consecutive line tops from
`Range.getClientRects()` over the paragraph, then asserts:

1. With no `linePercent`, legacy `line: 1.4` gives 36.4 px and a partial
   `configure({line: 1.6})` gives 41.6 px.
2. With `linePercent` (and a conflicting legacy `line: 1.6`) the computed and
   measured consecutive pitches are:
   - literata: 100 → 39.0, 110 → 42.9, 80 → 31.2, 0 compact → 33.8 px
   - ptserif: 100 → 34.0, 110 → 37.4, 80 → 27.2, 0 compact → 33.8 px
3. Each pitch is steady across every consecutive line pair, matches the
   computed `lineHeight` when it is numeric, and `lineHeight: normal` is
   accepted only for 100%.
4. The expected font is actually requested and loaded (`PerigeeTrialFont`),
   and no host request is rejected or page error emitted.

Initial RED result: Chromium 158.0.8127.88 passes the two existing reader
tests, then fails at `literata linePercent=100`:

```
AssertionError: ('literata linePercent=100', 39.0,
  {'computedLineHeight': '41.6px', 'fontSize': '26px',
   'fontFamily': 'PerigeeTrialFont, serif', 'fontReady': True, 'lines': 8,
   'pitches': [41.59375, ...]})
```

The old reader ignores `linePercent` and still applies `line: 1.6` (41.6 px).
After the change, the same desktop test passed both faces at all four settings
and both legacy multipliers. The host now sends the original preference as
`linePercent`. A hidden probe in the host uses the selected font bytes and
normal line height without adding nodes to the book. The crengine figures
above are source-based expectations, not a paired phone measurement.

Review exposed a second regression: a font that failed WebView decoding
aborted opening the book. The browser test reproduced the failed open with
invalid bytes. Measuring the serif fallback instead restored rendering;
opening, switching to Literata and returning to the rejected file passed.
