# Does earlier rebreaking tighten justified Andika?

**No change recommended.** Lowering the local repair trigger from 0.75 em to 0.65 or 0.60 em changed a few breaks but did not reduce Andika's worst gaps or the number of wide-gap lines at either tested width. This was a desktop experiment for [#269](https://github.com/juev/perigee/issues/269), not a product change.

## Phone observation

On one matched `0.6.0-rc4` page using Andika, switching between full and left alignment kept the same 27 lines, breaks, and final fragment. In the two 940 × 2048 JPEGs, five justified lines had an ink gap of at least 30 px and no left-aligned line did. The widest matched gap was 46 vs 20 px (two other examples were 42 vs 20 and 41 vs 19 px). These are dark runs between painted glyph outlines, not font advances or a readability threshold. Counting the lines and wide-gap rows was stable across three brightness cutoffs. The book and its screenshots are not published here.

## Controlled experiment

Perigee `c7b584aac04e5c9c2676197d147dc435983ad711` (`v0.6.0-rc4`), crengine `ab1981c22e4e67cf9d98be3c301736941d2d271c`, patched desktop `gaps`. Russian corpus: 77 paragraphs from Chekhov's *The Lady with the Dog*, using the same [public-domain fixture as #261](word-space-scaling.md#reproduce). Catalog Andika Regular and bundled PT Serif Regular, both 43 px em, widths 900 and 1300 px (approximately 21 and 30 em), height 1900 px, render DPI 336, 120% line spacing, 75% space-condensation floor, `ru-US` hyphenation on. Justification and the local repair are on throughout. Ordinary space scale stays at 100%, and no cap, tracking change or alignment fallback is used. This differs from [#261](word-space-scaling.md), which changes OpenDyslexic's natural word space.

Three runs per cell in rotated order. The CSV, statistics and page counts matched across repeats; the listed times are medians of `Render()`, excluding drawing. An omitted trigger and explicit 0.75 produced identical CSV, extracted page text and page 4 pixels in an Andika 900 px control. The script checks the resolved face, the nominal advance, lack of capped rows and ordered non-whitespace source coverage; coverage allows repeated page-boundary text and is not proof against duplicated drawing.

| Font | Width | Trigger (em) | p90 / p99 (em) | Max (em) | Lines >0.75 em | Hyphen ends | Pages | Render median |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Andika | 900 px | 0.75 | 0.566 / 0.735 | 0.919 | 5 / 669 | 35.7% | 34 | 17 ms |
| Andika | 900 px | 0.65 | 0.558 / 0.735 | 0.919 | 5 / 669 | 35.7% | 34 | 19 ms |
| Andika | 900 px | 0.60 | 0.558 / 0.735 | 0.919 | 5 / 669 | 35.4% | 34 | 18 ms |
| Andika | 1300 px | 0.75 / 0.65 / 0.60 | 0.466 / 0.605 | 0.707 | 0 / 446 | 26.9% | 24 | 15 / 16 / 16 ms |
| PT Serif | 900 px | 0.75 | 0.543 / 0.738 | 0.802 | 5 / 642 | 35.8% | 27 | 17 ms |
| PT Serif | 900 px | 0.65 | 0.531 / 0.716 | 0.802 | 3 / 642 | 35.0% | 27 | 16 ms |
| PT Serif | 900 px | 0.60 | 0.531 / 0.716 | 0.802 | 3 / 642 | 34.6% | 27 | 17 ms |
| PT Serif | 1300 px | 0.75 / 0.65 / 0.60 | 0.416 / 0.548 | 0.668 | 0 / 427 | 34.2% | 19 | 15 / 15 / 15 ms |

[All cells and timing repeats](andika-justification/summary.csv). Gap statistics estimate the **mean expandable gap per justified line** (`space_px + extra_px / gaps`), not the widest gap between the glyph outlines. Hyphenated percentages use the same denominator. Paragraph-final lines are excluded; the sample had no reported exactly-one-gap lines and no mean gap over 1 em. The 14–29 ms timings are not a phone performance estimate.

Using the largest mean gap per paragraph and a 0.05 em tolerance, each lower trigger improved one Andika paragraph at 900 px and five PT Serif paragraphs. None worsened beyond that tolerance or newly crossed 0.75 em. A separate trace recorded 15, 26, and 32 repair searches (pass 3) during layout at 900 px with Andika; the worst paragraph (node 1024) was already searched at 0.75 em and had the same candidate and edge counts in all three runs. Its selected breaks did not change. Lowering the trigger decides **when to look**, not what counts as a better break when the same candidates are already considered.

## Matched raster

![Andika at the current and earlier trigger, plus the unchanged worst row](andika-justification/compare.png)

The first two crops are the same Chekhov passage on page 4 at native scale. Moving `ей` to the next line cut that line's widest ink gap from 36 to 23 px, while the preceding line grew from 21 to 29 px. The rightmost ink of the two affected lines remained at x=896–898 px. This is a small local redistribution, not removal of the tail. The last crop is the worst metric line on page 28: the whole page is byte-identical in all three runs, and the row still has a 45 px visible gap. At 900 px the 0.65 variant changed one of 34 page rasters; 0.60 changed four. No page count changed in any cell.

## Replay

Fetch the pinned [Chekhov and Austen inputs](word-space-scaling.md#reproduce) (`chekhov.html`, `austen.txt`) into an existing scratch directory `$D`. Austen is only needed by the shared fixture builder; only its Russian output is measured here. Fetch the actual catalog regular face and run from the repository root with the pinned submodule initialized:

```sh
curl -fL 'https://raw.githubusercontent.com/silnrsi/font-andika/6944336aca1d4763179c50e1dcb3028fe8ef60db/references/v6200/Andika-Regular.ttf' -o "$D/Andika-Regular.ttf"
BUILD="$D/build" bash engine/tools/desktop/build.sh
python3 engine/tools/desktop/repair-trigger-sweep.py --gaps "$D/build/cmake/gaps" \
  --andika "$D/Andika-Regular.ttf" --chekhov-html "$D/chekhov.html" \
  --austen-text "$D/austen.txt" --out "$D/results"
```

`results` must be new. The runner validates the downloaded font and generated Russian FB2 hashes, retains each log, CSV and text extraction, and writes all 900 px Andika rasters in the first run. For the pictured strips, use zero-based half-open y ranges `[97,241)` on `ru-p4-Andika-capnone-repair.pgm` and `[988,1086)` on page 28; no scaling. The screenshot metric and raster ink metrics are separate from the CSV gap metric.

For the repair-search count, run the narrow Andika case again with `--paragraph-log` and count records with `pass=3` before `#draw`:

```sh
for t in 0.75 0.65 0.60; do
  PERIGEE_GAPS_REPAIR_TRIGGER="$t" "$D/build/cmake/gaps" \
    --book "$D/results/ru.fb2" --font "Andika=$D/Andika-Regular.ttf" --face Andika \
    --size-px 43 --width-px 900 --height-px 1900 --render-dpi 336 --weight 0 \
    --hyphenation on --lang ru-US --repair on --user-css "$D/results/reader.css" \
    --out "$D/diag-$t.csv" --text "$D/diag-$t.txt" --paragraph-log "$D/diag-$t-plan.csv"
  cmp "$D/diag-$t.csv" "$D/results/Andika-900-$t-1/gaps.csv" || break
done
```

**Verdict:** Keep the shipping trigger. If recurring large gaps justify a further experiment, first identify the actual break opportunities on a reproducible Android passage and compare the repair window or break-ranking cost for that same passage, with the same right-edge and hyphenation checks. We did not vary those knobs, reproduce the supplied book in the engine, or run an Android build for this experiment.
