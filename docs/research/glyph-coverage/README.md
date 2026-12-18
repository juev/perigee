# Theme changes and glyph edges ([#316](https://github.com/juev/perigee/issues/316))

Restore the original Sepia (`#644D32` on `#F0DEC7`, 6.03:1). The [lighter palette trial](https://github.com/juev/perigee/pull/318) raised solid contrast to 15.47:1 but did not address edge rendering. Neither palette changes glyph metrics. This experiment does not enable any new rendering in the app.

## Nine captures, three independent comparisons

The owner identified 1–3 as Perigee and 4–6 as ReadEra. The third reader is unconfirmed. Fonts differ between groups. Capture numbers describe input order, **not** named presets: for example the paper in #1 is around `#EFB67F`, not stock Sepia. The images do not establish where the tint came from.

| Reader | Lighter reference → target | Mask IoU | Coverage area change | Midpoint shift (pp) | Held-out edge error, identity → fitted (pp) |
|---|---|---:|---:|---:|---:|
| Perigee | 2 → 1 warm | 99.855% | +0.622% | +0.391 | 0.506 → 0.374 |
| Perigee | 2 → 3 dark | 99.939% | +0.362% | −0.114 | 0.344 → 0.311 |
| ReadEra | 6 → 5 warm | 99.969% | +0.291% | +0.833 | 0.767 → 0.285 |
| ReadEra | 6 → 4 dark | 97.654% | +1.546% | +6.521 | 4.959 → 0.583 |
| Third | 9 → 8 warm | 99.953% | −0.018% | −0.026 | 0.281 → 0.280 |
| Third | 9 → 7 dark | 94.531% | +4.059% | +14.398 | 11.793 → 0.280 |

One curve per pair fitted to upright text predicts much of the dark-theme difference in italic and bold on the same page. Perigee is already close to identity. The light-to-warm comparisons show no comparable shift. JPEG quantization, clipping and compositing limit interpretation, especially below one percentage point. These are normalized output values, not direct glyph alpha, evidence of intent, or a readability score.

## Replay

With NumPy and Pillow, run `python replay.py` here using [pairs.csv](pairs.csv). No private inputs required. Columns: unchanged, ReadEra dark transfer, third dark transfer. Rows: Alegreya, Literata, OpenDyslexic, PT Serif, Roboto, Source Serif 4. The six [phone strips](../opendyslexic-webview/phone/README.md) are fixed; each 256-entry monotone mapping preserves both endpoints. For these lossless PNGs we sum all coverage, without the 5% noise cutoff used for JPEGs. The two simulated curves increase covered area by 1.38–2.21% and 2.82–4.35% respectively. These night curves on original Sepia are stress tests, **not** a recommendation for light themes.

![Original Sepia and two edge simulations](sepia.png)

To regenerate the CSV, `python measure.py 1.jpg 2.jpg 3.jpg 4.jpg 5.jpg 6.jpg 7.jpg 8.jpg 9.jpg` requires the original private 1272 × 2772 JPEGs. Exclude UI and check occupied rows before comparing aligned pixels. Normalize Pillow L between the paper and median solid 5×5 interiors. IoU uses coverage above 50%; area sums values above 5%. Midpoint is median target minus reference over 45–55% reference coverage. Fit median differences within ±1.8 pp of each decile on regular text only, interpolate linearly with fixed endpoints, then measure mean absolute error on italic and bold edges (10–90%). This is a style holdout, not an independent device or font validation.

## Diagnostic branch: size sweep

From the repository root run `python docs/research/glyph-coverage/sizes.py` with NumPy and Pillow. [Raw results](sizes.csv) use the default axes of the seven checked-in font files including styles. This is a Pillow mask probe, not crengine or a phone test. At 24 px the area gains range from 3.47–5.70% (B) and 6.32–11.00% (C); at 98 px they drop to 0.81–1.40% and 1.60–2.72%. A single curve need not feel equally strong at every size.

The isolated diagnostic build compares A (identity), B (sample 4) and C (sample 7). Use the same page, size, face and brightness, compare A → B → C → A in Sepia and Night separately, and check fine strokes, counters, colored links and illustrations. The profiles are not presets for shipping.

## Next experiment

[Skia's mask gamma implementation](https://skia.googlesource.com/skia/+/c6e63919c318/src/core/SkMaskGamma.cpp) builds a correction table using source intensity and an estimated destination. This does not identify the renderer in any capture. In pinned crengine `ab1981c`, `lvfntman.cpp:1210–1212` separates color glyphs from ordinary masks. Test a per-draw-buffer mapping for the ordinary path (`lvdrawbuf.cpp:2047`) before the [page palette pass](../../../engine/src/main/cpp/jni/engine_jni.cpp#L1089), not a filter on the finished bitmap or a mutation of cached glyphs.

Compare against unmodified Android WebView at matched font bytes and size. Keep identity as the control. Test palette-dependent curves across sizes before adding font-specific tuning. In an isolated diagnostic build check live switching, position, breaks, illustrations, links, selection, highlights, footnotes, timings and preference at fixed brightness. No phone preference or speed result yet.
