# Switching typefaces at 18 dp (#301)

The [#246](https://github.com/juev/perigee/issues/246) baseline gave a median Russian lowercase height of 34 px for **Literata at 18 dp**, **Alegreya at 21 dp** and **OpenDyslexic at 17 dp** in this desktop experiment. They still fit different amounts of text on a line.

The [reader now targets 52.8%](../specs/reader.md#fonts) of the requested size and keeps natural line spacing. The middle strips below illustrate the approach using Roboto as a reference. They used 560 render dpi. On a 560 dpi screen `EngineDocument.open` passes 336 render dpi to crengine, which affects the optical axis of fonts such as Literata.

## What changes on the page

Each image shows the first three lines of the same [Russian passage](opendyslexic-webview/sample.txt#L7) at native resolution. The top strip uses 18 dp. The middle strip matches Roboto's x-height and lets the chosen face set the line height. The bottom strip also applies Roboto's line height, as in [#107](https://github.com/juev/perigee/issues/107).

| Face and sample | Sizing | em (px) | Lowercase (px) | Characters per line | Baseline pitch (px) | Pages |
|---|---|---:|---:|---:|---:|---:|
| [Literata](optical-size/Literata.png) | Nominal | 63 | 34 | 31.73 | 94 | 34 |
| Literata | Match height | 64 | 34 | 31.08 | 95 | 35 |
| Literata | Match both | 64 | 34 | 31.08 | 74 | 27 |
| [Alegreya](optical-size/Alegreya.png) | Nominal | 63 | 29 | 40.71 | 86 | 24 |
| Alegreya | Match height | 73 | 34 | 34.70 | 99 | 33 |
| Alegreya | Match both | 73 | 34 | 34.70 | 74 | 24 |
| [OpenDyslexic](optical-size/OpenDyslexic.png) | Nominal | 63 | 36 | 24.52 | 115 | 53 |
| OpenDyslexic | Match height | 59 | 34 | 26.42 | 107 | 45 |
| OpenDyslexic | Match both | 59 | 34 | 26.42 | 73 | 31 |

Alegreya gains 5 px of lowercase height but loses six characters per line. Literata changes its breaks for no gain in median letter height. In OpenDyslexic, matching line height as well as letter height accounts for 14 of the 22 pages saved. The page count alone says little about reading comfort.

## Choices for readers

- **Keep nominal sizing.** Existing sizes and line spacing keep their meaning. Readers may need to adjust the size after switching faces. The current controls can reach the three example sizes above. The 21 and 17 dp samples matched the middle strips pixel for pixel; Literata at 18 dp matches the top strip.
- **Offer a suggestion.** If readers often adjust the size after switching, preview the nearest whole dp that preserves the previous face's letter height. Leave the saved value untouched until the reader accepts. `ReaderPrefs` stores one size for all faces and books, so accepting 21 dp would also leave Literata at 21 dp on switching back. Remembering a separate size per face would require a separate preference decision.
- **Change the default.** Applying the match to existing settings would reinterpret saved numbers and repaginate books. Applying it only to new profiles would give the same number two meanings. Restoring the full #107 rule would also change natural line spacing, even when the reader only wanted larger letters. An explicit book line height can override that rule. These results give little reason to change both settings together.

## Measurement

Desktop `gaps` at `5ba9ce8`, crengine `ab1981c`, with `--width-px 1216 --height-px 2600 --render-dpi 560 --line-spacing 100`. The width matches the [1272 px phone](opendyslexic-webview/phone/README.md) with 8 dp on each side. [ReaderViewModel.laidOut](../../app/src/main/kotlin/org/evsyukov/perigee/reader/ReaderViewModel.kt#L1256) truncates dp multiplied by the density (3.5 here). [ReaderPrefs](../../data/src/main/kotlin/org/evsyukov/perigee/data/ReaderPreferences.kt#L112) supplies the current spacing default. All runs used regular weight (0), Auto hinting, Light shaping, fractional mode 3, Russian hyphenation (`ru-US`), justification and repair on. Paragraph margins and indents were zero.

The temporary probe used [`sizeOfFace` at `e62bfcc`](https://github.com/juev/perigee/blob/e62bfcc/engine/src/main/cpp/jni/face_size.h) with the current renderer. It measured x-height at 1024 px, recalculated optical size twice and rounded to whole pixels. For the third strip it also inserted the old unitless `body` rule. The reference was the repository's desktop Roboto Variable at 63 px (33 px lowercase, 74 px pitch). Matching a font metric does not guarantee identical raster height.

For each face, draw `аеикмнопстх` separately and take the median height of the bounding boxes of pixels below 128 on an 8-bit grayscale page. For character counts and pagination use [the 77 Chekhov paragraphs](word-space-scaling.md#reproduce). Count source characters including interior spaces, excluding trailing whitespace and inserted hyphens. Average over non-final lines of each paragraph. Measure pitch between consecutive baselines in the same paragraph on the same page. The probe checked the resolved face and contiguous source offsets through the end of each paragraph.

Fonts: bundled Literata Variable, [Alegreya Variable](https://github.com/google/fonts/blob/ea38d571f5afd617cab890d5e86377c75ced3e99/ofl/alegreya/Alegreya%5Bwght%5D.ttf) and [local OpenDyslexic Regular 0.990](opendyslexic-webview/README.md). These are desktop measurements at one density. Android's system Roboto, book styles, mixed fonts and other sizes can give different results. Equal ink heights do not establish equal perceived size or preference.
