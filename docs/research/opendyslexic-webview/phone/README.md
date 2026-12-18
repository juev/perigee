# Fractional placement on OnePlus 15 ([#304](https://github.com/juev/perigee/issues/304))

Full shaping with strength 3 came closer to Android WebView than Light in 89 of 90 comparisons at reader sizes 14–28. The exception was Alegreya at 19: the difference increased from 7.71% to 8.16%. These are [pixel measurements](pixels.csv), not reader preferences.

## What the setting means

The last digit in each mode is a strength, not a fixed number of subpixels. In crengine `ab1981c`, `LVFreeTypeFace::getFractionalGlyphPositioningGranularity` in `crengine/src/lvfntman.cpp:1604` starts with one phase and doubles it until twice the phase count times the horizontal ppem reaches 96, 192 or 384 respectively. It stops at eight. The full HarfBuzz path accumulates advances in 1/64 px and chooses a phase when drawing. Light does neither. Turning on strength 2 with Light gave identical pixels in every capture.

| Reader size | Physical em | F1 | F2 | F3 |
|---|---:|---:|---:|---:|
| 12 (control) | 42 px | ½ px | ¼ px | ⅛ px |
| 14–27 | 49–94 px | 1 px | ½ px | ¼ px |
| 28 | 98 px | 1 px | 1 px | ½ px |

`L0` and `L2` use Light shaping. `F0` through `F3` use full shaping. Zero means whole pixels. The [earlier emulator comparison](../README.md) at 50 px used the middle row.

## Results by face

Median difference from WebView over 15 sizes per face. Each link opens a 63 px sample in this order: WebView, L0, F2, F3. F0 and F1 matched L0 pixel for pixel at sizes 14–28.

| Face | L0 | F2 | F3 |
|---|---:|---:|---:|
| [OpenDyslexic](OpenDyslexic.png) | 10.56% | 5.44% | 4.02% |
| [Literata](Literata.png) | 13.24% | 6.15% | 5.46% |
| [Source Serif 4](Source-Serif-4.png) | 15.72% | 7.21% | 6.52% |
| [Alegreya](Alegreya.png) | 16.52% | 7.57% | 6.00% |
| [Roboto](Roboto.png) | 12.60% | 6.04% | 5.26% |
| [PT Serif](PT-Serif.png) | 16.38% | 6.99% | 6.68% |
| All 90 pairs | 13.71% | 6.66% | 5.65% |

At 42 px the median across six faces was 19.91% at whole pixels, 10.63% at ½ px, 9.04% at ¼ px and 9.07% at ⅛ px. Only OpenDyslexic and Literata improved from ¼ to ⅛ px. This control does not predict the effect of forcing eight phases at larger sizes.

## Native reading cost

The [150 trials](timing.csv) show where the extra time went. Switching from L0 to F0 roughly doubled layout time without changing the short samples. Moving from F0 to F3 cost much less. At 63 px, F1 still uses whole pixels.

| Mode | Open to first render, ms | Render next page, ms | Reflow, ms | Native heap change, MiB |
|---|---:|---:|---:|---:|
| L0 | 61.76 | 5.70 | 50.17 | 1.91 |
| F0 | 113.62 | 5.93 | 101.83 | 1.90 |
| F1 | 113.53 | 5.91 | 105.70 | 1.95 |
| F2 | 118.35 | 6.18 | 106.97 | 1.99 |
| F3 | 116.68 | 6.45 | 111.27 | 2.01 |

Each cell is the median of 30 trials: six faces in five fresh processes, rotating face and mode order. Each trial created a native view, applied settings, loaded HTML without a saved layout and rendered the first page. It then navigated to pages 1–30, verified the page numbers and averaged navigation plus drawing time. Finally it changed the em from 63 to 70 px and rendered again. Heap change is Android's native allocated bytes after reflow minus the reading before view creation, with the same bitmap allocated at both points. It excludes peak memory, Java heap and GPU allocations. Each trial closed its view and recycled its bitmap.

The test book contained the three [sample paragraphs](../sample.txt) repeated 1,150 times with a numbered first paragraph per repetition (849,961 bytes, 452–699 pages). The canvas was 1272 × 2500 px with 24 px side margins, left alignment, no hyphenation and 140% line height. The measurements exclude application startup, font registration, Compose and display latency. Repeated vocabulary and warm filesystem caches limit extrapolation to real books. Small timing differences between F2 and F3 do not establish which is faster.

Before changing defaults, test whether the Light path can retain fractional advances through measurement and drawing. The current switch alone cannot enable that path. Also compare reading comfort on full pages at normal viewing size.

## Capture method

OnePlus CPH2747, Android 17 (API 37), 1272 × 2772, 560 dpi. A separate probe loaded the ARM64 library from the installed Perigee 0.7.0 APK. Android WebView 158.0.8127.92 drew to a software bitmap at scale 1. This compares the two renderers, not the Readwise stylesheet, hardware compositor or screen panel.

For each integer size use `floor(size × 3.5)` physical pixels. Draw «Тихий дождь» and «Ёж у реки» as separate left-aligned paragraphs, regular weight, black on white, no indents, 24 px side margins and 140 px pitch. This deliberately isolates short lines from wrapping. Disable CSS optical sizing and text autosizing. Wait for the web font to load. Check the native face, em and kerning mode, with antialiasing and Auto hinting. All 90 size/face pairs reproduced exactly on a second capture for all seven render paths.

For each 280 px block take the first 970 columns, use ink = 255 − grey and minimize the sum of absolute differences over one common vertical shift of −5 to +5 px. Divide by the total WebView ink. Keep horizontal positions fixed. The [raw scores](pixels.csv) also record the shift and relative ink change. The PNG labels sit outside the measured areas.

Both renderers used the same font bytes for each pair. Literata and PT Serif came from the APK, Roboto from `/system/fonts/Roboto-Regular.ttf`, OpenDyslexic from the [earlier experiment](../README.md), and Alegreya and Source Serif 4 from Google Fonts revision `ea38d571f5afd617cab890d5e86377c75ced3e99`.
