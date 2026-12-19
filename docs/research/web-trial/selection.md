---
title: Choosing an Android reading engine for Perigee
date: 2026-12-19T22:39:44+03:00
---
# Which engine deserves a phone trial? (#329)

**Keep crengine in production. Test foliate-js first for a multi-format alternative, Readium Kotlin first if the goal narrows to EPUB on Android.** Give Vivliostyle a separate footnote test rather than building a third app. No candidate has demonstrated lossless replacement of the current format and annotation contracts.[^1][^2][^14][^15][^19]

The deciding question is whether a book reopens at the right words with its marks intact. A pretty page cannot offset a lost quote. Compare data preservation and offline containment first, then format reach, then integration and maintenance. Judge comfort and speed on a device, not by counting API features.[^14][^15]

## Shortlist and exclusions

| Option | Evidence at the linked revision | Decision and cost |
|---|---|---|
| crengine control | GPL, JNI, existing xpointer contract and 14 carried patches. Supports FB3, RTF, DOC/DOCX, ODT and CHM as well as EPUB, FB2 and MOBI.[^19][^21][^15] | Only demonstrated continuity. Retain for unsupported formats and as the reference for layout and marks. A second reader does not remove the native build. |
| 1. foliate-js | MIT; EPUB, FB2, MOBI and KF8/AZW3; search and TTS building blocks. Pinned May 2026 source warns of API instability.[^1] | Best format overlap among web candidates. Keep the revision pinned. Budget for Kotlin/JS communication, focus, overlays, offline resources and a locator adapter. Verify zipped FB2 separately. |
| 2. Readium Kotlin | BSD-3-Clause. EPUB 2/3, PDF and audio; EPUB search, decorations and TTS. No FB2 or MOBI listed. The 3.4.0 Compose navigators are experimental.[^2][^17][^10] | Strongest Android integration candidate. Reuse the isolated 3.3.0 Fragment probe first. Do not assume toolkit-wide capabilities are present in every Compose navigator.[^18] |
| 3. Vivliostyle.js | AGPL-3.0; paged HTML/CSS and EPUB. Documents semantic footnotes and CSS footnote floats.[^6][^11] | Best targeted lead for bottom notes. Check long notes, cross-file links and citation-line movement, then Android cost and distribution obligations. Not a proven bookmark or speech layer. |
| EPUB.js | BSD-2-Clause package 0.3.93; JSZip for archives. Browser EPUB pagination.[^3][^16] | Useful control. Narrower format reach and a first-display mismatch below. No demonstrated reason to choose over the first two. |
| Readium Web | BSD-3 ecosystem; typical model separates publication streaming and manifests from the TypeScript navigator. Minor updates may break callers.[^4][^5] | Consider if a Web Publication pipeline already exists. Offline Android would need equivalent local resources and manifest handling; not necessarily a remote server. Prefer the Kotlin toolkit here. |
| Bibi | MIT, ready-made web reader for reflowable and fixed EPUB; inspected default head dates to July 2021.[^7] | Replacing its interface with Perigee controls and maintaining compatibility looks costlier than embedding a library. Age is a risk signal, not proof of abandonment. |
| Custom WebView | Android provides local resource plumbing, not Perigee's reading contract.[^13][^14] | Useful typography control. We would own archive handling, pagination, search, anchors, navigation, selection and security. Do not build a new reader to answer a font question. |

**Build boundary.** Perigee uses compile SDK 36, min SDK 30 and Compose plugin 2.2.20. Readium 3.4.0 has a minimum of API 24; that is not the blocker.[^24][^25][^22] The previous probe records a compile SDK 37 and Kotlin metadata mismatch; the upstream catalog uses Kotlin 2.4.20. Reproduce in isolation before changing the app toolchain. No new Android build here.[^18][^23]

**Other apps.** Readest's architecture and Anx Reader's contributor guide explicitly identify foliate-js. They show viable integrations, not behavior of stock upstream or comparative performance.[^8][^9] Readwise Books advertises EPUB and highlighting but its product page does not name the renderer. Treat it as unknown; neither appearance nor shared content identifies a library.[^12]

## Paired replay

The [initial report](README.md) tested foliate-js. This extension uses the same three generated books and previously recorded server CFIs, not live server requests or a conversion of local xpointers.[^15] Each engine loads each book independently at 400 × 800 and 800 × 400 CSS pixels, one column, Chrome for Testing 158.0.8127.88, Playwright 1.66.0. Engine defaults differ; page indices are not a density comparison.

| Observed in [replay.py](replay.py) | foliate-js | EPUB.js 0.3.93 |
|---|---:|---:|
| Correct chapter, paragraph and suffix at resolved point | 6/6 | 6/6 |
| Point in reported visible range after first navigation | 6/6 | 4/6 |
| Point in range after Next, Previous and explicit second jump | 6/6 | 6/6 |
| Next advanced one page and Previous restored section and page | 6/6 | 6/6 |
| Wrong paragraph control detected | 6/6 | 6/6 |
| Exact quote from text-node boundaries | 6/6 | 6/6 |
| Exact quote from element boundaries | 0/6 (empty) | 0/6 (`m` only) |

Both EPUB.js misses were `media-css`: the first reported page was 1 in both orientations. The target still resolved to `4-16`. The two libraries expose different visibility APIs (DOM range versus start/end CFIs); this is not a screenshot, a proven CSS cause or a general failure rate. The two sizes repeat the same book. In a preliminary EPUB.js mount directly on `body`, Previous crossed chapters; the final run uses a dedicated div. An initial harness call to a nonexistent comparator was discarded. The second jump is a diagnostic, not a fix.

The portrait text-node range is reopened in landscape. The element-boundary check is an immediate round trip of the same selected string. Neither simulates touch. Validate both endpoints and matching text before saving; test repeated passages, multi-node quotes, whitespace and SVG spines in both directions. Preserve original file IDs and xpointers, keep trial locators separate and fall back on ambiguity. The earlier native contract covers server conversion for EPUB, not general offline conversion or FB2 interoperability.[^15]

## What a switch might fix — and what it will not establish

- **Typography and themes (#304, #316).** Browser shaping may avoid some native glyph patches. The earlier phone work measures closeness to WebView, not comfort. A different engine does not choose higher contrast or guarantee identical ink. Compare the same font bytes, actual size, colours and lines in every theme.[^20][^21]
- **Landscape (#328).** Both JS readers use CSS columns. Neither eliminates fragmentation by construction. Check short pages, justification, hyphenation dictionaries, publisher CSS versus reader overrides, explicit breaks, vertical writing and one/two columns. Measure unused height and missing or duplicated lines separately.[^1][^14]
- **Notes.** Following a link or showing a popup is not keeping a note whole on its citing page. Readium offers link handling; Vivliostyle's semantic support still needs checks against both Perigee modes.[^22][^11][^14]
- **Accessibility.** A DOM is an opportunity, not a TalkBack result. Test focus order, selection handles, search jumps, speech continuation at page turns and background resume separately. Do not infer accessible text from working TTS.[^2][^14]
- **Offline boundary.** Serve scoped local assets, reject external requests, book scripts and arbitrary file access, and expose no privileged bridge to book content. Exercise malformed archives and navigation separately. Playwright route interception here is not an Android security test.[^13]

**What changes the ranking?** If only EPUB matters and the Kotlin probe preserves anchors with less custom code, prefer it. If neither preserves marks, stop at a read-only preview. If footer parity dominates, test Vivliostyle before integrating anything. On the same phone compare cold time to readable text, turn latency distribution, app plus renderer memory, restart and rotation, matched theme screenshots and missed lines. Require zero lost positions, bookmarks and quote endpoints offline and through sync. None of these phone gates was run here.[^14][^15]

## Reproduce

Follow the [first replay](README.md#replay-from-repository-root) in the same shell, then run the following. The assertions pin observed failures too. A changed result calls for investigation, not automatic acceptance.[^3][^16]

```sh
curl -fsSL https://registry.npmjs.org/epubjs/-/epubjs-0.3.93.tgz -o "$work/epubjs.tgz"
curl -fsSL https://registry.npmjs.org/jszip/-/jszip-3.10.1.tgz -o "$work/jszip.tgz"
(
  cd "$work"
  printf '%s  %s\n' 180b33059ca15e2b4f129eb7fef6cae0bf6005c02af5194d13e5cb48378d538f epubjs.tgz 5117f4a2a645aeb307bf3b829c575ad58135cc97e75291e594532ab5b5b21b23 jszip.tgz | sha256sum -c -
  tar xOf epubjs.tgz package/dist/epub.min.js > epub.min.js
  tar xOf jszip.tgz package/dist/jszip.min.js > jszip.min.js
)
python docs/research/web-trial/replay.py "$work" "$work/books" epubjs
```

## Quality Metrics

| Metric | Value |
|---|---:|
| Sources found | 25 |
| Sources read | 25 |
| Sources cited | 25 |

Counts cover the selected primary documents and package metadata, not independent trials. Repository snapshots represent the revisions inspected, not promises about future maintenance.

[^1]: [foliate-js](https://github.com/johnfactotum/foliate-js/blob/78914aef4466eb960965702401634c2cb348e9b1/README.md) — accessed 2026-12-19.
[^2]: [Readium Kotlin Toolkit](https://github.com/readium/kotlin-toolkit/blob/89b96c20c447d0aec17db57a06456b7decffde4c/README.md) — accessed 2026-12-19.
[^3]: [Epub.js v0.3](https://github.com/futurepress/epub.js/blob/eee359d0790002115a1156a9833c54f4bcd44c1d/README.md) — accessed 2026-12-19.
[^4]: [Readium Web](https://github.com/readium/web/blob/737f11ce689adf77909795d83c0e8dd1fc5db434/README.md) — accessed 2026-12-19.
[^5]: [Readium Web (TypeScript)](https://github.com/readium/ts-toolkit/blob/19dc7380c9b2b17a59c911b245b71e66c10e1d90/README.md) — accessed 2026-12-19.
[^6]: [Vivliostyle.js](https://github.com/vivliostyle/vivliostyle.js/blob/a6499d95e2bd3c3d9f372d9fcf21ce7e9d826873/README.md) — accessed 2026-12-19.
[^7]: [Bibi](https://github.com/satorumurmur/bibi/blob/9edd8ca77f3ef85c8fc9b824e937b41715e618fa/README.md) — accessed 2026-12-19.
[^8]: [Readest Architecture](https://github.com/readest/readest/blob/3074b9a5d2e5bedce3ed26db5b6ded6acb97bfe1/apps/readest-app/docs/architecture.md) — accessed 2026-12-19.
[^9]: [Contributing to Anx Reader](https://github.com/Anxcye/anx-reader/blob/c3a4a0e58600380fd3d50a0a4e6eedfe3ca4be56/CONTRIBUTING.md) — accessed 2026-12-19.
[^10]: [Web Navigators](https://github.com/readium/kotlin-toolkit/blob/3.4.0/docs/guides/navigator/web-navigators.md) — accessed 2026-12-19.
[^11]: [Supported CSS Features | Vivliostyle Documentation](https://docs.vivliostyle.org/en/reference/supported-css-features) — accessed 2026-12-19.
[^12]: [Readwise Books: A book app unlike any other](https://readwise.io/books) — accessed 2026-12-19.
[^13]: [WebViewAssetLoader | Android Developers](https://developer.android.com/reference/androidx/webkit/WebViewAssetLoader) — accessed 2026-12-19.
[^14]: [Reader: engine API and reading settings](https://github.com/juev/perigee/blob/067b99bac7f70d6e4c3c3ac3c88b50fc61b1ac65/docs/specs/reader.md) — accessed 2026-12-19.
[^15]: [Position contract with bookOrbit: spike report](https://github.com/juev/perigee/blob/067b99bac7f70d6e4c3c3ac3c88b50fc61b1ac65/docs/spikes/position-contract.md) — accessed 2026-12-19.
[^16]: [epubjs 0.3.93](https://registry.npmjs.org/epubjs/0.3.93) — accessed 2026-12-19.
[^17]: [BSD 3-Clause License](https://github.com/readium/kotlin-toolkit/blob/3.4.0/LICENSE) — accessed 2026-12-19.
[^18]: [#260 — вертикальный EPUB на Android: проба Readium](https://github.com/juev/perigee/blob/5fef2a1/docs/research/260-readium-phone.md) — accessed 2026-12-19.
[^19]: [Perigee](https://github.com/juev/perigee/blob/067b99bac7f70d6e4c3c3ac3c88b50fc61b1ac65/README.md) — accessed 2026-12-19.
[^20]: [Fractional placement on OnePlus 15 (#304)](https://github.com/juev/perigee/blob/067b99bac7f70d6e4c3c3ac3c88b50fc61b1ac65/docs/research/opendyslexic-webview/phone/README.md) — accessed 2026-12-19.
[^21]: [Perigee’s crengine patches](https://github.com/juev/perigee/blob/067b99bac7f70d6e4c3c3ac3c88b50fc61b1ac65/docs/crengine-patches.md) — accessed 2026-12-19.
[^22]: [Changelog](https://github.com/readium/kotlin-toolkit/blob/3.4.0/CHANGELOG.md) — accessed 2026-12-19.
[^23]: [Readium 3.4.0 version catalog](https://github.com/readium/kotlin-toolkit/blob/3.4.0/gradle/libs.versions.toml) — accessed 2026-12-19.
[^24]: [Perigee app/build.gradle.kts](https://github.com/juev/perigee/blob/067b99bac7f70d6e4c3c3ac3c88b50fc61b1ac65/app/build.gradle.kts) — accessed 2026-12-19.
[^25]: [Perigee build.gradle.kts](https://github.com/juev/perigee/blob/067b99bac7f70d6e4c3c3ac3c88b50fc61b1ac65/build.gradle.kts) — accessed 2026-12-19.
