# OpenDyslexic on one Android page ([#304](https://github.com/juev/perigee/issues/304))

With the same font and line height, half-pixel placement brought crengine closer to WebView on three short Russian lines. The engines still broke paragraphs at different words. This measures similarity to WebView, not reading comfort.

| WebView | crengine, Auto | crengine, Auto + full shaping + ½ px |
|---|---|---|
| [![WebView](web.png)](web.png) | [![Whole pixels](cr200.png)](cr200.png) | [![Quarter pixels](cr212.png)](cr212.png) |

![One line enlarged three times with nearest-neighbour scaling](detail.png)

## What differed

On the three isolated letters Н, х and Ж, crengine with Auto hinting differed by 2.09% from WebView. Across the next three lines, the difference rose to 24.01%. Full shaping alone produced a byte-identical page. With full shaping and half-pixel placement, the difference fell to 6.06% even though the total ink stayed 3.14% above WebView. The main improvement in this sample came from where the letters landed.

Correction: the last digit of each capture name records strength, not a fixed step. At 50 px, strengths 2 and 3 give ½ and ¼ px respectively. See the [phone comparison](phone/README.md) for the thresholds.

The hinting labels link to the raw captures. Identical runs share one image. [Measurement](#measurement) gives the pixel calculation.

| Hinting | Shaping | Horizontal step | Three-line difference | Ink vs WebView |
|---|---|---:|---:|---:|
| [Auto](cr200.png) | Light | 1 px | 24.01% | +3.14% |
| [Native](cr100.png) | Light | 1 px | 27.32% | +4.84% |
| [Off](cr000.png) | Light | 1 px | 26.92% | +4.85% |
| [Auto](cr200.png) | Full | 1 px | 24.01% | +3.14% |
| [Auto](cr212.png) | Full | ½ px | 6.06% | +3.14% |
| [Native](cr112.png) | Full | ½ px | 10.16% | +4.83% |
| [Off](cr000.png) | Full | 1 px | 26.92% | +4.85% |
| [Off](cr012.png) | Full | ½ px | 9.53% | +4.84% |
| [Off](cr013.png) | Full | ¼ px | 9.46% | +4.84% |

The three prose paragraphs occupied 19 lines in WebView and 17 in every crengine run. The first different break came after «Рядом с ней на». crengine also fit «деревянной» on that line. WebView measured the longer string at 996.7 px for a 960 px column. The difference persisted with fractional placement. The captures alone cannot isolate space compression from other line-fitting rules.

With [natural line height](natural.png), crengine placed the first and third capitals 182 px apart, or 91 px per line. With explicit 140% spacing both engines used 70 px. At this size the natural pitch was 30% larger. That difference requires no changes to the font file. The sample does not establish a safe minimum for mixed scripts, accents or inline styles.

## Measurement

The probe ran on one arm64 Android 16 emulator at 160 dpi. It used the ARM64 library from Perigee 0.7.0 (tag points to crengine `ab1981c`) and Android System WebView 133.0.6943.137. Both rendered [the same text](sample.txt) to software bitmaps. WebView reported a loaded font, device pixel ratio 1 and scale 1. crengine reported OpenDyslexic at 50 px and one page. A second Auto/Light render after the other modes matched the first exactly.

Both received [OpenDyslexic Regular 0.990](https://raw.githubusercontent.com/antijingoist/opendyslexic/1824da5c0e41dc3e13ffc7f3a636dcaf695d61b7/compiled/OpenDyslexic-Regular.otf), SHA-256 `32f5840fb2bf844bdabafe372591ddfb9286e98117f5b21950aaf54ea856919a`. The page was 1080 × 2000 px with 60 px margins, black on white, regular weight, 50 px em, 70 px pitch, left alignment, no indentation, paragraph gaps or hyphenation. Each of the first six lines was a separate paragraph. The remaining paragraphs wrapped freely.

For each pixel use ink = 255 − grey. For the three short lines compare rows 270–479 against the same rows in crengine shifted down one pixel. This single vertical offset minimized the sum of absolute differences within ±3 px. Keep horizontal positions unchanged. Divide that sum by total WebView ink in the crop. For the isolated letters use rows 60–269. Exclude freely wrapped paragraphs from both scores.

This is a WebView control, not a capture of Readwise. Its Android build used a different OpenDyslexic version (0.920), and the phone had WebView 158. The experiment does not test display compositing, other sizes or the cost of full shaping.
