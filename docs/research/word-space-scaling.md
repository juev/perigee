# Narrower word spaces without losing justification

Experiment for [#261](https://github.com/juev/perigee/issues/261). **A 60% nominal-space scale is worth a device trial for the measured OpenDyslexic face; it is not a general default.** This adds a desktop measurement only. Neither Android rendering defaults nor the font files change.

The [tested OpenDyslexic Regular 0.990](https://github.com/antijingoist/opendyslexic/blob/1824da5c0e41dc3e13ffc7f3a636dcaf695d61b7/compiled/OpenDyslexic-Regular.otf) has a natural space of 0.847 em (PT Serif: 0.243 em). The [existing repair](../specs/reader.md) starts at a full justified gap of 0.75 em. The upstream engine's `PROP_FORMAT_SPACE_WIDTH_SCALE_PERCENT` scales nominal spaces before it decides which words fit. It does not scale letters. On an unchanged fully justified line, the saved width can go right back into the gaps; a better break, not the nominal scale itself, reduces the final gaps.

## Results

Patched host crengine, Perigee base `4b151e4094f5c3861a2982f28be8aef1ce4603a0`, crengine `ab1981c22e4e67cf9d98be3c301736941d2d271c`, native 43 px em, 900/1300 px text measures (about 21/30 em), 1900 px height, 336 render DPI, font-default weight, 120% line spacing; justification, 75% condensation floor, existing repair and hyphenation on. Russian: 77 paragraphs of Chekhov; English: 110 of Austen. The narrow geometry approximates the reported screenshot; these are not measurements of its book or device.

| OpenDyslexic | Width (px) | Scale (%) | Lines | p50 / p90 / p99 (em) | Max (em) | >0.75 em | >1 em | Hyphen ends | Pages |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Russian | 900 | 100 | 984 | 0.92 / 1.34 / 1.91 | 2.47 | 79.3% | 38.1% | 47.7% | 54 |
| Russian | 900 | 60 | 927 | 0.66 / 0.98 / 1.37 | 1.66 | 34.4% | 9.4% | 47.1% | 51 |
| Russian | 1300 | 100 | 654 | 0.83 / 1.08 / 1.42 | 1.74 | 70.8% | 18.0% | 43.9% | 37 |
| Russian | 1300 | 60 | 613 | 0.57 / 0.79 / 1.00 | 1.40 | 12.6% | 1.0% | 37.8% | 35 |
| English | 900 | 100 | 1315 | 1.06 / 1.56 / 2.09 | 2.88 | 86.2% | 57.0% | 21.4% | 72 |
| English | 900 | 60 | 1241 | 0.75 / 1.20 / 1.72 | 2.31 | 49.8% | 22.2% | 22.8% | 68 |
| English | 1300 | 100 | 869 | 0.88 / 1.18 / 1.46 | 1.62 | 76.1% | 29.6% | 22.3% | 49 |
| English | 1300 | 60 | 824 | 0.61 / 0.88 / 1.21 | 1.62 | 22.9% | 3.5% | 19.2% | 47 |

[All 32 runs](word-space-scaling/summary.csv) include 75% and 50%, both PT Serif controls, counts and a single layout timing per row. Each gap statistic measures the **estimated per-line mean of expandable spaces** (`space_px + extra_px / gaps`), not the worst individual gap in the pixels. The denominator excludes zero-gap lines and the ordinary unexpanded paragraph-final lines; neither sampled corpus produced a logged line with exactly one expandable gap. There is no one-gap evidence here. For timing, [six alternating repeats](word-space-scaling/timings.csv) on the narrow Russian case gave layout medians 110.5 and 102 ms (100% and 60%), but individual measurements ranged from 38 to 500 ms on a shared host. Do not infer a speedup or Android cost.

75% improves the distribution, but leaves the maximum unchanged at 900 px in both languages. 50% further reduces the wide-gap share in all four OpenDyslexic cases, but also tightens unexpanded spaces further (the synthetic final-line ink gap falls from 45 to 27 px, vs 30 px at 60%). Wider English still has a 1.62 em outlier even at 50%. At 60%, PT Serif's base space shrinks from 10 to 6 px; its median drops from 0.34 to 0.24 em for narrow Russian, where only 5 of 642 lines exceeded 0.75 em to start with. Its hyphen-end rate rises from 35.8% to 39.7%. That is a reason not to apply one global scale, not proof of a readability threshold.

## Matched raster

![Same Chekhov passage justified at 100% and 60%, plus an unexpanded control line](word-space-scaling/before-after.png)

The passage begins with the narrow Russian baseline's worst logged line, on page 10: “Вечером, когда немного…”. The 60% rendering fits part of the next word. The widest first-line **ink gap** falls from 121 to 36 px; over the first four lines of the paragraph the right ink edge lies at x=896–897 before and x=892–896 after, in a 900 px column. Those are outline edges and include glyph side bearings. The separate synthetic final line has the same two words, “слово колоколом”, at both scales; its ink gap falls from 45 to 30 px without any rebreak. Raster evidence for these samples is not a claim that every layout or every gap behaves the same way.

## Reproduce

From this checkout, with the pinned submodule initialized and `D` an existing scratch directory (use a fresh `results` path):

```sh
curl -fL 'https://raw.githubusercontent.com/antijingoist/opendyslexic/1824da5c0e41dc3e13ffc7f3a636dcaf695d61b7/compiled/OpenDyslexic-Regular.otf' -o "$D/OpenDyslexic-Regular.otf"
curl -fL 'https://ru.wikisource.org/w/index.php?oldid=5736015' -o "$D/chekhov.html"
curl -fL 'https://raw.githubusercontent.com/GITenberg/Pride-and-Prejudice_1342/127ef90fd76284155dbcf94e2753a774e7e467d3/1342-0.txt' -o "$D/austen.txt"
BUILD="$D/build" bash engine/tools/desktop/build.sh
python3 engine/tools/desktop/word-space-sweep.py --gaps "$D/build/cmake/gaps" \
  --opendyslexic "$D/OpenDyslexic-Regular.otf" --chekhov-html "$D/chekhov.html" \
  --austen-text "$D/austen.txt" --out "$D/results"
```

Expected input SHA-256 values: OpenDyslexic `32f5840fb2bf844bdabafe372591ddfb9286e98117f5b21950aaf54ea856919a`; generated `ru.fb2` `095f952550303d4e8ffae780449e53e987d14d551f666b6b2c02cadd28f13d4a`; generated `en.fb2` `ad58152b161e6ff6ec04fa165c54a319b9a9e2c7e7217977c3b2ccf301fc36df`. The script prints these, checks effective advances and ordered non-whitespace source coverage in concatenated page text, and preserves per-run CSV and logs. The coverage check permits page-boundary repeats, which the engine's text extraction is known to produce. It is not proof against duplication in rendering.

To draw the example page from the generated Russian FB2, use both scales:

```sh
for scale in 100 60; do
  out="$D/panels-$scale"
  mkdir -p "$out"
  "$D/build/cmake/gaps" --book "$D/results/ru.fb2" \
    --font "OpenDyslexic=$D/OpenDyslexic-Regular.otf" --face OpenDyslexic \
    --size-px 43 --width-px 900 --height-px 1900 --render-dpi 336 --weight 0 \
    --hyphenation on --lang ru-US --repair on --user-css "$D/results/reader.css" \
    --space-width-scale "$scale" --out "$out/gaps.csv" --text "$out/text.txt" \
    --png "$out" --pages 10
done
```

Two complete sweeps matched on all non-timing fields. Omitting the flag and explicitly setting 100% gave byte-identical CSV and PGM on the synthetic control; the PGM also matched the earlier unmodified baseline. Both values outside the engine's bounds (9 and 501) were refused before output.

**Before an app change:** compare 60% and 50% on the actual imported file and device. If adding a reader control, keep it opt-in and tied to the resolved face; do not infer suitability from the family name. Check fallback and mixed fonts, preserved whitespace, repagination and saved position before making it a setting. The desktop run exercised none of those Android paths.
