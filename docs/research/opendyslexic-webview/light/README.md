# Fractional placement with Light shaping ([#304](https://github.com/juev/perigee/issues/304))

On the [OnePlus test](../phone/README.md), the Light prototype matched Full pixel for pixel on both Russian lines at all 90 face/size pairs, plus six 42 px controls. The first page of the repeated Russian sample also matched Full in all six faces. With fractional placement off, the prototype reproduced the released Light rasters. Full also matched its released counterpart. These comparisons used the ARM64 library from Perigee 0.7.0 as the control.

## What changed

Light asks HarfBuzz about a character and its two neighbours, then caches the result. It rounded the advance before caching it. The [experimental diff](light.diff) retains the advance and offset in 1/64 px units and the glyph index alongside the rounded metrics. During measurement it rounds the cumulative advance. During drawing it uses the same precision to pick a shifted glyph bitmap from the existing Full cache. Light still shapes character triplets, not whole runs.

The diff applies to `crengine/src/lvfntman.cpp` in the build tree after the Perigee 0.7.0 patches. The experiment used `ab1981c`, Android NDK 28.2.13676358, API 30, arm64-v8a and RelWithDebInfo. The app does not load this diff.

## Images

`L0` means Light with whole pixels. `L3` means the Light prototype at strength 3. `F3` means Full at the same strength. At 63 px both fractional modes use a quarter-pixel step. The [comparison CSV](comparison.csv) records the difference from WebView 158 and the number of differing pixels between L3 and F3. The first three scores use the [previous measurement procedure](../phone/README.md). Every L0 and F3 score reproduced the previous value to three decimal places.

| Face | Median L0 difference | Median L3 and F3 difference | First four lines at 63 px |
|---|---:|---:|---|
| [OpenDyslexic](OpenDyslexic.png) | 10.56% | 4.02% | [Sample](page-0.png) |
| [Literata](Literata.png) | 13.24% | 5.46% | [Sample](page-1.png) |
| [Source Serif 4](Source-Serif-4.png) | 15.72% | 6.52% | |
| [Alegreya](Alegreya.png) | 16.52% | 6.00% | |
| [Roboto](Roboto.png) | 12.60% | 5.26% | |
| [PT Serif](PT-Serif.png) | 16.38% | 6.68% | [Sample](page-5.png) |

Across sizes 14–28 the median fell from 13.71% to 5.65%. The two lines moved closer to WebView in 89 of 90 pairs. A closer bitmap does not establish reading comfort. Fractional advances can also change pagination: on the synthetic book PT Serif went from 493 pages to 464 in both fractional modes.

## Where the match ends

We compared SHA-256 hashes of the ARGB buffers for pages 0–30 at 63 px, checking the page index after each turn. The six faces produced [186 identical page pairs](pages.csv) for Derzhavin and 42 for Austen. OpenDyslexic matched on all 31 pages of each book. For the other faces, only one to three English pages per face matched. Page counts agreed between L3 and F3 for both books, even when pixels differed.

![In Literata the letters f and i in first are separate above and joined below](first.png)

In this crop from Austen, Full uses a ligature in “first”. Light disables `liga` and other substitutions that can merge or split characters (`lvfntman.cpp:1949`). Retaining the positions does not restore those substitutions. The crop explains one difference, not every mismatched page.

## Time and memory

All three modes ran in the same experimental build. We rotated the order of the modes and faces in six fresh processes for the repeated sample and three per book. Each process ran all 18 combinations. The [216 trials](timing.csv) use the [same canvas and timing boundaries](../phone/README.md#native-reading-cost) as before. The table gives medians in milliseconds. Turn time is the mean of 30 turns within each trial.

| Input | Mode | Open | Turn | Reflow |
|---|---|---:|---:|---:|
| Repeated paragraphs | L0 | 32.80 | 3.03 | 27.45 |
| | L3 | 33.57 | 3.45 | 27.46 |
| | F3 | 70.73 | 3.51 | 62.92 |
| Derzhavin | L0 | 22.87 | 3.03 | 18.62 |
| | L3 | 23.89 | 3.43 | 19.45 |
| | F3 | 25.27 | 3.54 | 20.50 |
| Austen | L0 | 115.69 | 5.75 | 103.31 |
| | L3 | 118.02 | 5.95 | 105.38 |
| | F3 | 164.71 | 6.51 | 153.11 |

Absolute speed varied substantially: L0 opened the synthetic book in 31.7–64.5 ms. Compare modes within a run rather than against the earlier phone session. Paired by input, process and face, the median L3/L0 open ratios were 1.020, 1.046 and 1.019 respectively. The gain over Full was smallest on the shorter, more varied Russian text.

The median allocated native heap after reflow was 0.10–0.16 MiB higher for L3 than L0 across inputs. This is not a peak or a comparison with the unmodified library. Even L0 in the prototype pays for a larger triplet cache value (4 to 16 bytes before table overhead).

Inputs in the CSV:

- `trial`: the [repeated sample](../phone/README.md#native-reading-cost), 849,961 bytes.
- `bookru`: [Derzhavin, Духовные оды](https://www.gutenberg.org/ebooks/14741), starting at “Кто может, Господи”, 197,988 bytes of HTML.
- `booken`: [Austen, Pride and Prejudice](https://www.gutenberg.org/ebooks/1342), starting at “It is a truth universally”, 712,702 bytes of HTML.

Both books stop before the Gutenberg end marker. Blank lines split paragraphs and whitespace within each paragraph collapses to a space. The Russian sample therefore tests text layout, not preservation of verse lines.

## Decision

Light with fractional placement is worth developing for simple text. Keep Full for complex shaping and requested ligatures. Before changing defaults, test mixed scripts, combining marks, fallback, spacing, live settings changes and layout cache reuse. The prototype explicitly skips stretched and special CJK drawing, and the fallback path stores only integer advances. It also looks up an ordinary bitmap before requesting a shifted one. A production patch should avoid that extra lookup and measure cache growth on longer, diverse books.
