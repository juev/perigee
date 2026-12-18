# Reading themes [#303](https://github.com/juev/perigee/issues/303)

Perigee uses **Paper**, **PSL page** and **RW Night** (Warm night). Paper softens Day without a strong tint. [Sepia](https://github.com/juev/perigee/issues/316) now uses near-black ink on light cream paper (15.47:1, up from 6.03:1). PSL keeps a deeper amber tint. Warm night adds warm text on black. Explicit blue links and yellow highlights have lower contrast in this scheme.

![The same page in four Perigee schemes and eight Readwise samples](comparison.png)

The four Perigee schemes are Day, Sepia, Night and OLED. The other tiles use colors sampled on a OnePlus phone running Readwise Books 7.4.1 on 2026-12-18. Only **PSL page** uses measurements from the book itself. The rest use the theme picker. PSL's two samples show why the distinction matters: the same background gives 10.84:1 on the page and 6.21:1 in the picker.

## Contrast

Ratios to 1, using sRGB relative luminance. Text includes the footnote and the underlined «старой карте». Link is «судовой журнал» with an explicit blue book style. Marker is the lowest text contrast among the four quote colors. Selection covers «первую запись». The [full results](contrast.csv) also compare each painted background with the surrounding page.

| Sample | Ink / paper | Text | Link | Marker | Selection | Closest Perigee comparison |
|---|---|---:|---:|---:|---:|---|
| Day | 000000 / FFFFFF | 21.00 | 9.40 | 11.66 | 9.33 | Current |
| Paper | 33312D / FAF9F5 | 12.32 | 7.37 | 8.10 | 5.51 | Day, slightly warm |
| Soft | 4A4A4A / EBEBEB | 7.43 | 6.05 | 5.53 | 3.87 | Day, lower contrast on neutral grey |
| Slate | 2C3440 / EEF1F4 | 11.08 | 6.91 | 7.39 | 5.03 | Day, cool grey |
| RW Sepia | 3A332A / F8F2E3 | 11.15 | 6.92 | 7.39 | 5.19 | Sepia, softer contrast |
| Sepia | 211C17 / FFF4DC | 15.47 | 8.02 | 9.23 | 6.60 | Current |
| PSL page | 4A2413 / F8E3CB | 10.84 | 7.02 | 6.89 | 5.28 | Sepia, warmer paper and brown ink |
| PSL swatch | 8A3B0F / F8E3CB | 6.21 | 5.94 | 4.14 | 3.83 | Sepia, redder ink |
| Night | C8C8C8 / 1E1E1E | 9.96 | 2.82 | 3.45 | 4.79 | Current |
| RW Night | D8C3A0 / 000000 | 12.23 | 3.28 | 4.48 | 6.16 | OLED, warm ink |
| OLED | FFFFFF / 000000 | 21.00 | 4.66 | 6.16 | 9.33 | Current |
| RW Ink | 000000 / FFFFFF | 21.00 | 9.40 | 11.66 | 9.33 | Identical to Day |

Soft offers the largest reduction in light-page contrast. Selected text falls below a 4.5:1 reading target. Slate is a cooler alternative to Paper with similar contrast. RW Sepia sits between Paper and PSL in warmth. RW Ink duplicates Day. On RW Night the blue link drops to 3.28:1 and yellow-marked text to 4.48:1. Even where text stays clear, the yellow mark on Paper is only 1.30:1 against the page.

## Reproduce

Run `uv run --no-project --with pillow python compare.py` here. The script draws PT Serif at 32 px with a 26 px footnote. These are comparison mockups. They model Perigee at `34a9ea2` with the sampled colors and the revised Sepia palette. They do not measure screen brightness, reading comfort, antialiased edges or Android compositing.

The script uses `PageColors` and its dark-page test, the `engine_jni.cpp` channel mapping for a `#0000EE` link, and the four `ReaderMenu.QUOTE_COLORS`. As in [EngineDocument.renderPage](../../../engine/src/main/kotlin/org/evsyukov/perigee/engine/EngineDocument.kt), marks multiply on light pages and blend at 40% on dark pages (`0x66 / 255`). Selection uses `ReaderScreen`'s `#553D8BFD` overlay. Both ink and paper change under the overlays. Each sample tests one overlay at a time.

Reading settings and Reading setup list the three additions after the four original schemes. Saved schemes keep their names. Automatic switching treats Paper and PSL as light and Warm night as dark.
