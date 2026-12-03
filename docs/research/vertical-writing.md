# Chinese and vertical EPUB: fonts and first rendering check

[Issue #260](https://github.com/juev/perigee/issues/260). Renderer baseline: Perigee `4b151e4094f5c3861a2982f28be8aef1ce4603a0`, crengine `ab1981c22e4e67cf9d98be3c301736941d2d271c` with the Perigee patch stack. This is a host-engine check with explicit fonts, not an Android fallback or EPUB navigation result.

## Font downloads

Start with system or book fonts. The [Android 16 AOSP font configuration](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/data/fonts/fonts.xml#1411) lists `NotoSansCJK-Regular.ttc` with different face indices for Simplified Chinese (2), Traditional Chinese (3), Japanese (0) and Korean (1), and `NotoSansMongolian-Regular.ttf` under `und-Mong` ([entry](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/data/fonts/fonts.xml#1608)). That is not a guarantee for every manufacturer or older Android version. Perigee registers system fallback files itself rather than handing text to Android's layout engine. The AOSP list does not prove Perigee picks the appropriate regional glyph when several faces cover the same character.

Use a download if the device lacks a suitable face or draws the wrong regional forms. Choose it in the reading font picker; use **Show all fonts** if the phone's language hides it. To keep a face the EPUB already carries, turn off **Use my font over the one the book sets** instead. The downloads below are the same pinned `.ttf` bytes and sizes used by the catalog; none is bundled in the APK. Font coverage does not add vertical layout.

| Script | Direct download | File bytes | Mapped code points |
|---|---|---:|---:|
| Simplified Chinese | [Noto Sans SC](https://raw.githubusercontent.com/google/fonts/ea38d571f5afd617cab890d5e86377c75ced3e99/ofl/notosanssc/NotoSansSC%5Bwght%5D.ttf) | 17,772,300 | 30,890 |
| Traditional Chinese | [Noto Sans TC](https://raw.githubusercontent.com/google/fonts/ea38d571f5afd617cab890d5e86377c75ced3e99/ofl/notosanstc/NotoSansTC%5Bwght%5D.ttf) | 11,941,968 | 20,745 |
| Japanese | [Noto Sans JP](https://raw.githubusercontent.com/google/fonts/ea38d571f5afd617cab890d5e86377c75ced3e99/ofl/notosansjp/NotoSansJP%5Bwght%5D.ttf) | 9,589,900 | 16,732 |
| Korean | [Noto Sans KR](https://raw.githubusercontent.com/google/fonts/ea38d571f5afd617cab890d5e86377c75ced3e99/ofl/notosanskr/NotoSansKR%5Bwght%5D.ttf) | 10,414,588 | 23,174 |
| Traditional-script Mongolian | [Noto Sans Mongolian](https://raw.githubusercontent.com/google/fonts/ea38d571f5afd617cab890d5e86377c75ced3e99/ofl/notosansmongolian/NotoSansMongolian-Regular.ttf) | 388,172 | 517 |

The downloaded faces covered their sample passages in `fontTools`' best character map, including Japanese ruby text. The four CJK fonts have vertical metrics (`vhea`, `vmtx`) and `vert`/`vrt2` substitutions; the Mongolian file has `vert` and contextual shaping substitutions, but not those vertical metrics tables. These are properties of the files, not a quality or whole-script coverage claim. The files are published under SIL OFL 1.1; the catalog verifies both byte size and SHA-256.

## What the renderers actually drew

| EPUB language | Horizontal pages | `vertical-rl` pages | `vertical-lr` pages | RTL spine only | Linked CSS at 150% |
|---|---:|---:|---:|---:|---:|
| `zh-Hans` | 3 | 3 | 3 | 3 | 6 |
| `zh-Hant` | 3 | 3 | 3 | 3 | 6 |
| `ja` | 4 | 4 | 4 | 4 | 8 |
| `ko` | 3 | 3 | 3 | 3 | 6 |
| `mn-Mong` | 4 | 4 | 4 | 4 | 10 |

Every vertical and RTL-spine case produced byte-identical page images to its horizontal control; each larger-text control changed the images. See the [raw page counts and raster checksums](vertical-writing/crengine.tsv). Testing an RTL spine here does not test spreads or gestures. The desktop harness uses an explicit face, zero margins and the shipped format stylesheet, not the phone's font list.

Chromium 156 loaded the same five font files and laid out the same passages. Its character rectangles advanced downward in both vertical modes. Tracking the first rectangle of the next line showed movement left in `vertical-rl` and right in `vertical-lr` for all five passages. The Japanese sample shows lateral ruby, sideways Latin letters, and `12` kept horizontal within a vertical line. This tests HTML/CSS, not EPUB pagination or the Android System WebView.

![Chromium: horizontal Japanese followed by right-to-left and left-to-right vertical columns](vertical-writing/chromium-ja.png)

![Perigee desktop crengine: the same Japanese passage remains horizontal despite vertical-rl](vertical-writing/crengine-ja.png)

## Run it again

Download the five files above, preserving the upstream names (for example `NotoSansSC[wght].ttf`), to `$SCRATCH/fonts`. Use an absolute scratch directory outside the checkout. Initialize the pinned submodule first.

```sh
BUILD="$SCRATCH/build" engine/tools/desktop/build.sh
python3 engine/tools/vertical-writing.py "$SCRATCH/build/cmake/gaps" "$SCRATCH/fonts" "$SCRATCH/render"
```

The script requires a new output directory, validates the downloaded catalog bytes, and writes 25 EPUBs, the actual text and page rasters from `gaps`, and `browser.html` using the same font files. Open `browser.html` locally in a browser that allows loading adjacent font files, or serve only that public fixture directory over loopback. The cases use 420 × 600 px and a nominal 28 px em in crengine. A larger paragraph size verifies that the linked CSS is active. Browser and engine images deliberately test direction, not exact layout parity.

## Still open

System glyph and font selection on Android, including device locale versus book language and embedded fonts, still needs device evidence. Native vertical composition is separate: evaluate a vertical-capable EPUB renderer with the same fixtures, then verify EPUB progression, links, search and selection geometry, and position restoration across layout changes before choosing a production path. Do not rotate crengine's horizontal bitmap as a substitute. [W3C writing modes](https://www.w3.org/TR/css-writing-modes-3/) and [EPUB 3.3](https://www.w3.org/TR/epub-33/) define these independently; the public [Kusamakura EPUB](https://github.com/IDPF/epub3-samples/releases/download/20230704/kusamakura-japanese-vertical-writing.epub) adds a real Japanese book to the device acceptance corpus.
