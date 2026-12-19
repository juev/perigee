# A footnote on the page that cites it (#334)

**Vivliostyle passed the short-note test in desktop Chromium.** The original Foliate phone trial shows a reference, not a footer. The native light capture shows the entire note. Keep crengine as the control. This branch contains an isolated experiment, not a renderer switch.

## Phone follow-up: offline probes, not the integrated reader

Both light portrait captures from the builds at `52f374d` show the full short note below the text on the citing page. Vivliostyle draws a short rule and fits more body text here. Foliate Notes draws a full-width rule. The original #333 Foliate build had a link only. The reader reported preferring WebView to native rendering; this is not a controlled comfort verdict or a choice between the two web libraries.

- **Vivliostyle:** the tester reported no visible change from Theme or Indent. The desktop test passed but did not exercise Android's navigation callbacks. Both handlers reload the document; `Probe.java` rejects navigations passed to `shouldOverrideUrlLoading`. Whether that intercepts these reloads on this device remains unconfirmed. The indent switch targets only `p.first`, not all paragraphs.
- **Both Foliate builds:** the tester expected the chapter heading from “Пристань”. Both buttons target `c2.xhtml#target`, paragraph 5 of 8, not the chapter start. A 363 × 752 CSS px Chromium replay of each APK reached chapter two, page four: the visible range intersected the target but not the heading. This explains the mismatch in the control; the phone destination was not independently captured. Test chapter-start and fragment navigation separately in the integrated reader.
- **Before handoff:** the Foliate regression checks caught lost reader CSS in XHTML and a skipped last page when navigating back across chapters. The delivered revision uses `localName` and counts page intervals rather than pages. The packaged desktop replay passed after both changes. Phone checks of these paths remain open.

Do not rebuild either standalone probe just for these observations. Carry the regressions into the integrated trial. Neither a screenshot nor a desktop replay establishes Android restart, selection, performance or position compatibility.

## Same light passage on the phone

The [fixture](https://github.com/juev/perigee/blob/620c1b82bf15b59270a6c951bcfc231e92bc16bf/docs/research/foliate-probe/book.py) gives the opening `p.first` zero indent. Perigee can instead apply `p { text-indent: 1.2em !important }` in [EngineSettings](../../../engine/src/main/kotlin/org/evsyukov/perigee/engine/EngineSettings.kt). Do not interpret nominally similar settings as matched glyphs.

| Visible ink, image px | Native | Original Foliate reader / book |
|---|---:|---:|
| First line left / median of following lines | 158 / 91 | 89 / 91 |
| Width of «Автобус» | 233 | 225 |
| Internal blanks over 12 px on the first line | 53, 56, 57, 55 | 32, 35, 34, 34, 33 |
| Lines in first paragraph | 15 | 14 |
| Median of the widest blank on each non-final line | 28 | 28 |

`python measure.py native.jpg reader.jpg book.jpg` requires Pillow and the three original 1272 × 2772 light captures (not published). Horizontal projection, luminance below 140. At 100, first word widths were 233 vs 224; median widest blanks 28.5 vs 28. These are neither font advances nor measurements of comfort. The opening line is unusual, not evidence that every native line has larger spaces. Pale paper versus white, glyph widths and line starts still differ. Both Foliate captures report Chromium 159.0.8154.107.

`python indent.py ORIGINAL_FOLIATE_APK` uses Playwright, Chromium and the [#333 build](https://github.com/juev/perigee/issues/333), **not** the new reader. In a 363 CSS px mobile viewport, changing just the first indent 0 → 1.2em → 0 preserved all six words through «пять» at 16px. The five DOM space widths went from about 8.27 CSS px to 4.44 and back. Indentation matters but is not sufficient to reproduce the native break in this control.

## Vivliostyle trial

The standalone APK has no permissions, library, import or native JavaScript bridge. It opens only the verified fixture's extracted OPF with [Vivliostyle Core 2.47.2](https://github.com/vivliostyle/vivliostyle.js/tree/v2.47.2/packages/core) (AGPL-3.0, unmodified distribution). All EPUB entries, including Literata and its licence, were checked byte for byte. The page footer uses the book's semantic markup, not manually copied text. The probe and build inputs are provided with source; this is not a decision on production distribution.

Desktop Chrome for Testing 158.0.8127.88, separate fresh loads. The note text and reference were both on page one and the note appeared only once. The last paragraph ended above the note, which ended 18 CSS px above the page edge, in both sizes. The author stylesheet here explicitly sets margins, colours and widow/orphan limits. Phone agreement is unverified.

| CSS viewport | Pages | Main text characters | Extra page-end hyphens | Note top / bottom in viewport |
|---|---:|---:|---:|---:|
| 363 × 792 | 12 | 7629 | 5 | 643.77 / 718 |
| 792 × 363 | 17 | 7629 | 3 | 251.89 / 289 |

`smoke.py` checks the visible page DOM in order against both chapters, excluding whitespace, soft hyphens, the separately verified note and added hyphens at page boundaries only when the source prefix proves they are extra. It also checks the chapter-two target across theme reload and both indent states. This does not prove every glyph was painted. No long or cross-chapter notes, untrusted books, Android lifecycle, performance, TalkBack, xpointer migration or sync tested.

## Reproduction and phone check

Use the exact EPUB delivered with #333. Set `JAVA_HOME` (JDK 21), `ANDROID_HOME` (SDK 36 and build-tools 36.0.0), `EPUBCHECK` (5.4.0 jar), `TMPDIR` and optionally `CHROME`. Run here:

```sh
sh build.sh /path/to/Perigee-Foliate.epub
# Use the printed directory as WORK; do not share the disposable keystore.
python smoke.py "$WORK/Perigee-Vivliostyle-Probe.apk" /path/to/Perigee-Foliate.epub "$WORK"
```

Install next to the other trials. Start at **Начало**, look for note 1 at the bottom, turn forward and back. Switch **Отступ** without changing the theme. Check light and dark, then landscape. Tap **Пристань** and check «Лунная пристань» after reopening. Report any overlapping text, missing last line, repeated footer or changed location. This package is separately test-signed; replacing it with a new signer requires uninstalling this probe only.

## Native control and comparison

Run `python native.py /path/to/cr_probe /path/to/cr3gui/data /path/to/Perigee-Foliate.epub` here. The control used the existing patched desktop binary (SHA-256 `424aa497283132af9a8be76b9b0e030fc6e1013efd3b1cc0430a93b23663331a`). `cr_probe.cpp` is its source with repository-relative include and data paths, not a rebuilt binary. For a local rebuild use the [desktop harness](../../../engine/tools/desktop/) with a temporary `add_executable(cr_probe ../../../docs/research/page-notes/cr_probe.cpp)` and `target_link_libraries(cr_probe PRIVATE crengine)` beside the `gaps` target.

At 56 px em, page widths 1094 and 1216 (before the book's 5% body margins), offsets relative to the modal line start were identical across widths:

| CSS applied to the same book | Chapter 1 opening | Ordinary paragraph | Chapter 2 opening |
|---|---:|---:|---:|
| Book | 0 | 70 | 0 |
| Reader default, 1.2em important | 66 | 66 | 66 |
| Reader off, zero important | 0 | 0 | 0 |

This reproduces the indent, not the exact phone line break. Disabling it globally also changes ordinary paragraphs. To try a narrower change, compare the original book in an offline profile with and without `p.first { text-indent: 0 !important; }` in user CSS; verify precedence on device.

The [Foliate variant](../foliate-probe/) and Vivliostyle both kept the note on the citing page at 400 × 800 and 800 × 400 CSS px in Chromium. Foliate checked chapter one (6 / 11 pages); Vivliostyle checked both chapters (10 / 14 pages). Do not compare these counts as density. At 400 × 280 Foliate reverted to end matter. Neither trial proves general note handling. Vivliostyle is the first choice for further **footnote testing** because it needed no chapter reconstruction. Foliate's custom blocks change the DOM used for position anchors. Neither is ready to replace crengine.

## Build timing is not a speedup ratio

Three local `sh build.sh` runs in fresh output directories including downloads, EPUBCheck and disposable signing: 19.98, 9.36, 8.46 seconds. The separate `Build the engine` steps (`:engine:assembleDebug`, x86_64) on GitHub Actions took 67–104 seconds, median 88 across [one](https://github.com/juev/perigee/actions/runs/50536687050), [two](https://github.com/juev/perigee/actions/runs/50534726641) and [three](https://github.com/juev/perigee/actions/runs/50532265821) runs. These are different machines and tasks. Removing native builds could save time; adding a second engine without removing the first does not avoid those builds. No matched full-app measurement.
