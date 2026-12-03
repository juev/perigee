# Reader typography on the phone

In Perigee `0.6.0-rc2`, crossing the loose-line repair's width cutoff changed word spacing and line breaks when the user adjusted line spacing. This happened in a narrow justified column on the phone. The standalone control word kept the same letter shapes and spacing. An ordinary portrait column and a narrow left-aligned column did not show the coupling.

The contour comparison is less conclusive. Perigee's settled Day frame matched its native bitmap pixel for pixel in the tested region, so Compose did not blur those samples. The same static Literata file still produced different word widths in Perigee and FBReader at nearly the same visible height. That difference is already present before display in Perigee; it does not identify which rasterizer, hinting mode, or positioning decision accounts for the difference between apps.

## Setup

Tested on December 3, 2026, on a OnePlus 15 (CPH2747, Android 17), in portrait at 1272 × 2772 px and density 560. Perigee was `0.6.0-rc2`, source `f15b15e`, with crengine `ab1981c`. A separately installed diagnostic APK wrote a lossless copy of the page bitmap received by Compose. The shipping reader code was not changed. The other apps were FBReader `3.8.31` and ReadEra Premium `26.11.06+2360`.

All three opened the same synthetic EPUB in Russian. It had plain paragraphs, no embedded fonts, and no stylesheet. A second EPUB used the same text and added just `p { margin-left: 35.6%; margin-right: 35.6%; }` in a linked stylesheet. With Perigee's narrow page margins, this left about 350 px of nominal paragraph width. The first page in each variant begins with these paragraphs, repeated four times:

> Полночь.
>
> Полночь. Полночь. Полночь.
>
> На берегу реки потемнели камни. Ветер качнул фонарь, и на мокрых досках появилось длинное отражение. Путешественники остановились посреди набережной, прислушались к дождю и продолжили разговор.
>
> Над крышей стоял туман. У пристани виднелось небольшое двухэтажное здание с неосвещёнными окнами. Возле двери лежали пронумерованные деревянные ящики.
>
> Съешь ещё этих мягких французских булок, да выпей чаю. «Ёж» — № 17.

Measurements use settled `adb exec-out screencap -p` frames, without resizing. Line pitch comes from successive matching text rows in the same paragraph. For word width and ink gaps, the horizontal bounds use red-channel values below 128 in the detected text row. These gaps include side bearings and differ from the layout advance of a space. Perigee used Day, with no warm filter or dim overlay in the measured region. Its layout control used bundled PT Serif Regular at 18 dp (63 px), weight 400, automatic hinting, antialiasing and hyphenation on, and no added emphasis on word starts.

## Line spacing, justification, and margins

| Reader and setting | What changed | What happened |
|---|---|---|
| Perigee, ordinary width, PT Serif 18 dp | Line spacing 100% → 120% → 150% | Paragraph line pitch was 83 → 99 → 124 px. Within each alignment, the first 12 sampled lines had the same horizontal bounds and pixel contents after vertical alignment. Left and justified each went from 3 to 4 pages at 150%. Returning to 100% while left-aligned reproduced the initial bitmap PNG byte for byte. |
| Perigee, about 350 px, PT Serif 18 dp, justified | Line spacing 100% → 150% → 200% | The first prose line changed from `На бе-` to `На бере-` at 150% and stayed there at 200%. Its visible gap changed from **129 to 61 px**. The first standalone `Полночь.` had the same glyph pixels and horizontal position in all three frames. |
| Perigee, same narrow EPUB, PT Serif 18 dp, left-aligned | Line spacing 100% → 150% | The first nine sampled line crops retained the same bounds and pixels after vertical alignment. The first prose line ended at `бере-` in both frames. |
| FBReader, justified, Literata 12pt, size 61 | Line interval 1.1 → 1.5 | Sampled body line pitch changed from 82 to 106 px. Line breaks in the first prose paragraph stayed the same. The standalone word stayed 255 × 32 px at the measured threshold; edge pixels were not identical on the textured background. |
| ReadEra, original alignment with hyphenation, Merriweather, size 56 | Line spacing 130% → 150% | Sampled body line pitch changed from 87 to 105 px. The standalone word and sampled lines in the first paragraph had identical pixel crops once aligned vertically. |

The narrow justified case at 100% (left) and 150% (right), at native pixel scale:

![The first line changes from На бе- to На бере-, with a smaller word gap at 150%](reader-typography-narrow.png)

Changing the **side margins** caused rewrapping in all three readers. In Perigee at Literata 17 dp and 120%, the page-margin switch increased the configured inset from 28 to 119 px on each side. The standalone word moved horizontally by 91 px and kept the same 274 × 31 px crop. The prose rewrapped when the column lost 182 px. In FBReader, changing only the left margin from 50 to 160 moved the word by 110 px without changing its measured size; ReadEra's margin switch moved it by 90 px without changing its pixels. The surrounding prose rewrapped in both apps.

### Why the narrow case changed in 0.6.0-rc2

Perigee sends the line-spacing percentage as `PROP_INTERLINE_SPACE`. crengine applies it to line height and passes that height to the formatter as `strut_height`, the minimum height of a line box. [Perigee's loose-line patch](../../engine/src/main/cpp/patches/0002-repair-loose-lines.patch#L136) only considers justified paragraphs whose available line width exceeds `3 × strut_height`. At 63 px PT Serif the line boxes in this test were about 83 px at 100% and 124 px at 150%. A 350 px column lies between the resulting 249 px and 372 px cutoffs. The same text can go from the repair's choice of breaks to the greedy formatter's choice just by increasing the leading. Justification then redistributes the remaining width on the new lines. Ordinary-width prose stays clear of the cutoff. The additional letter spacing that crengine can use for justification is disabled by default.

The [desktop harness](../../engine/tools/desktop/README.md) provides an independent control. With the plain EPUB, PT Serif at 63 px, render DPI 336, hyphenation on, and width 350 px, the justified-row signatures (`node`, `chars`, `hyphen`, `extra_px`) differed between 100% and 200% with `--repair on`. The first logged row of the first prose paragraph contained 5 characters and 89 px of extra width at 100%, versus 7 characters and 21 px at 200%. Omitting `--repair on` made the complete horizontal signature identical between those settings; the line y values still changed. At 1216 px, switching 100% → 200% did not change the signature even with repair enabled. The harness stages its own configurable repair hook; the Android comparison above exercised the shipped patch through the reader controls.

Two other mechanisms have to stay distinct. Floats can legitimately change the horizontal space available at the new vertical positions, and CSS lengths such as `lh` can explicitly tie horizontal dimensions to line height. Page breaks also have to move when fewer lines fit. JNI saves an xpointer before applying settings and returns to it after layout; that still allows the first visible line or page number to change because the page containing that position is now different.

## Glyph contours and the bitmap path

- **Perigee draws the settled page 1:1 in this test.** The 1272 × 2631 source bitmap matched the first 950 rows of the page on screen at offset `(0, 141)`. That is 1,208,400 exact RGBA pixel matches per checked frame. The comparison covered PT Serif at multiple line heights, bundled Literata, and imported Literata 12pt. It did not cover animation, landscape/two-up, or other devices and palettes.
- **The on-device Literata comparison used one static file as the input.** FBReader listed `Literata 12pt` and its configured Fonts folder contained `Literata12pt-Regular.ttf` (SHA-256 `413c73a945b736f4607cb8f93d38acfee90f6e71412d633bcd3a8f5a3cc58dcf`). Perigee imported those same bytes under the same family. FBReader at size 61 drew `Полночь.` at about **255 × 32 px**; Perigee at 17 and 18 dp drew it at **274 × 31 px** and **294 × 33 px**, respectively. The static face takes `opsz` out of this comparison. The pickers establish the selected face and source file; FBReader's resolved ppem, glyph advances, and font-load flags were not observable. Its Day background was textured and tinted, so the PNGs do not establish which app has a sharper edge under matched compositing conditions. ReadEra offered Merriweather in the tested configuration and is a layout comparison, not a same-file contour control.
- **A JNI color-table change alone cannot fix Day.** crengine first blends glyph coverage into the black-on-white draw buffer. The JNI [plain Day path](../../engine/src/main/cpp/jni/engine_jni.cpp#L1037-L1048) directly converts BGRA to RGBA and skips the color lookup table used for other palettes. A Day experiment must reach the native coverage blend, or use a controlled intermediate that genuinely preserves the original coverage. Reinterpreting already composited luminance as coverage on arbitrary pages can change illustrations, colored text, and overlapping marks.

## Layout fix for [#249](https://github.com/juev/perigee/issues/249)

The [fix](../../engine/src/main/cpp/patches/0007-stable-justification-cutoff.patch) runs the repair only above six em of the first text run. Em measures font size and stays fixed when leading changes. At 63 px, the new cutoff is 378 px. Using three times the unscaled font height instead would have kept the repair active at 350 px, retaining the first line with the 129 px gap. The six-em cutoff keeps the greedy result there and still permits repair in wider columns. The exclusions for floats, inline objects and complex layouts stay in place. The formatting version changes so that existing cached page layouts are recalculated.

The Android regression failed before the fix at 350 px when changing to 150%. It passed on the same phone after the fix, covering a return to 100%, left-aligned text, ordinary-width justification, and a separate check that reopening matches a live change at the saved reading position. In the desktop harness, line signatures now agree at 100%, 120%, 150% and 200% at widths of 350, 405 and 1216 px. The 350 px result matches the previous greedy layout; at 405 px the repair still changes lines, and the 405 and 1216 px results match their previous 100% layouts. The width sweep used this fixture, so it does not rank layout quality across books.

## Follow-up experiments

- **Measure persistent wide gaps.** On the [existing word-gap corpus](word-gaps-preview.md), compare gap percentiles, maximum gaps, hyphen counts and line counts before changing repair penalties or adding a ceiling. For persistent outliers, compare a stronger penalty for wide gaps in narrow columns or a left-aligned mode.
- **Isolate width, outline, and color before changing glyph defaults.** On the phone, render the same static file on plain white in Perigee and Android Canvas at controlled ppem. Record actual face, effective size, hinting, shaping, and horizontal advances. Repeat the FBReader comparison with a plain background if possible. Compare positions and advances first. With matching positions, compare straight and curved contours at a few sizes with Auto, Native and Off in a disposable diagnostic build. If the remaining difference tracks coverage-to-color, A/B a linear-light blend where coverage is still available. Hold glyph positions, coverage, and line breaks fixed, and check Day and OLED independently.

Font-picker filtering is tracked separately in [#248](https://github.com/juev/perigee/issues/248). No font was added to the app or the download catalogue.
