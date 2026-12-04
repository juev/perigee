# Optional reading fonts: Cyrillic, weights and spacing

This report records the original catalog decision in #266, not today's inventory. At that revision Perigee offered OpenDyslexic and Andika as on-demand downloads. Both have distinct glyph designs and native regular, italic, bold and bold italic cuts. See the [notice at the measured revision](https://github.com/juev/perigee/blob/48886f35f5d89e8e05c3d58293384b2ae846b305/NOTICE) for the exact sources and license texts.

| Files examined | Russian letters | Regular weight | Regular space | Latin x-height | Catalog decision |
| --- | ---: | ---: | ---: | ---: | --- |
| OpenDyslexic (0.990 upright, 0.940 italic, 0.950 bold italic) | 66/66 in all four cuts | 400 | 0.847 em | 0.560 em | Add the exact OFL files |
| Andika 6.200 | 66/66 in all four cuts | 400 | 0.269 em | 0.508 em | Add as a Cyrillic literacy-oriented alternative |
| Atkinson Hyperlegible Next 2.001 | 0/66 in sampled Regular | Variable default 400 | 0.280 em | 0.496 em | Not a Russian alternative |
| Lexend 1.007 | 0/66 in sampled Regular | Variable default 400 | 0.280 em | 0.525 em | Not a Russian alternative |

Coverage counts include both cases and Ё/ё. Space is the U+0020 advance from `hmtx`, not the visible gap between words on a justified line. X-height is the Latin `x` metric in `OS/2`, not the height of every glyph. OpenDyslexic intentionally includes heavier bottoms and wider spacing.[1] Let those proportions stand: use **Font default** (the original Regular at 400), with no forced boldness, tracking or alignment. Explicit reader choices and book emphasis still apply. The font's ink does not need to be made thicker just because its weight class is 400. The larger spaces under justification are a separate layout problem ([#261](https://github.com/juev/perigee/issues/261)); if the reader wants less stretching now, left alignment is available without changing any default.

The OpenDyslexic source project moved to Forgejo.[2] This catalog deliberately pins a directly reachable set from the author's archived GitHub repository, not a claim about the latest Forgejo build. The newer 0.950 plain italic declares an italic style name but FreeType 2.14.3 reports it as upright. The pinned 0.940 italic from the same author reports a real italic flag and carries the same OFL text. SIL designs Andika to distinguish letters and supports Cyrillic.[3] The four individually downloadable files exactly match SIL's official 6.200 release archive. SIL publishes a newer 7.000 release in a package; this change does not add an archive downloader.[4] Atkinson Hyperlegible Next targets low vision and Lexend targets reading fluency; neither description establishes a reading benefit or makes its tested files suitable for Russian.[6][7]

Wery and Diliberto found no improvement in speed or accuracy with OpenDyslexic in their elementary-school letter-naming, word and pseudoword tasks.[5] This is neither evidence of improved Russian book reading with any candidate nor a reason to deny people a font they prefer. The catalog describes options, not treatments or performance rankings.

## Engine comparison

At 36 px em, crengine resolved both requested families with the actual downloaded files. A separate `getFontFileNameAndFaceIndex` probe resolved each of the four style requests to its own original file for both families. The rendered page at **Font default** matched manual **400** byte for byte for both fonts, while **700** changed the page. At the same em and a 680 px text measure, OpenDyslexic's x-height was 20 px against Andika's 18 px. The reported font heights were 66 and 58 px respectively; that is a font metric, not the paragraph baseline pitch. In the sample, OpenDyslexic's own shapes carry visible emphasis at 400, without forcing Bold.

![Identical text in OpenDyslexic at its default and at manual 700, and in Andika at its default.](optional-reading-fonts.png)

Removing word emphasis left the first page pixels and paginated text unchanged in a desktop PT Serif control with ordinary text, `::first-line` styling and `::first-letter` plus `::first-line`. The remaining Android tests cover reading position, word/range geometry and the language-filtered picker separately.

## Reproduce

Use a checkout of `48886f35f5d89e8e05c3d58293384b2ae846b305`, whose catalog still contains both families. Build the patched desktop `gaps` tool, then run the report from that repository root with a new output directory. It downloads the actual catalog bytes, checks weights and coverage, and renders the same mixed-script fixture and its book-applied italic and bold in both fonts.

```sh
BUILD=/path/to/build engine/tools/desktop/build.sh
uv run --with fonttools==4.59.0 engine/tools/desktop/reading-fonts.py \
  /path/to/build/cmake/gaps /path/to/new-results
```

The renderer is the patched desktop crengine, not Android. The comparison verifies the pixels and resolved family under these test conditions; it does not assess decoding speed, reading preferences or all page sizes and styles.

## Sources

[1] [OpenDyslexic: About](https://opendyslexic.org/about)

[2] [OpenDyslexic upstream](https://forge.hackers.town/antijingoist/opendyslexic)

[3] [SIL: Andika](https://software.sil.org/andika)

[4] [SIL: Andika downloads](https://software.sil.org/andika/download)

[5] [Wery and Diliberto, Annals of Dyslexia (2017), abstract at ERIC](https://eric.ed.gov/?id=EJ1156546)

[6] [Lexend project](https://github.com/googlefonts/lexend)

[7] [Braille Institute: Atkinson Hyperlegible Next](https://www.brailleinstitute.org/about-us/news/braille-institute-launches-enhanced-atkinson-hyperlegible-font-to-make-reading-easier)
