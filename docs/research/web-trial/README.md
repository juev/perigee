# Can a web reader reopen Perigee books? (#329)

**Partial. Try a separate Android EPUB build; do not switch existing books.** A server CFI can identify the right text in foliate-js. That is useful for interoperating with web readers. It does not give an offline reader a converter for its own saved xpointers. Even within one browser two ranges with identical selected text behaved differently.

See the [comparative selection report](selection.md) for the subsequent EPUB.js control and Android shortlist.

## What ran

Perigee `e047363`, [foliate-js](https://github.com/johnfactotum/foliate-js/tree/78914aef4466eb960965702401634c2cb348e9b1), Linux Chrome for Testing 158.0.8127.88, Playwright 1.66.0. No Android app, live server, private files or sync writes. [The original contract](../../spikes/position-contract.md) supplies the three historical **server** point CFIs. We regenerated the corpus, not the conversions. Each row below represents two independent loads in single-column mode, CSS pixels. Numbers are renderer-local page indices before, after Next and after Previous.

| EPUB | Point in chapter 4, paragraph 16 | 400 × 800 | 800 × 400 |
|---|---|---|---|
| plain | before `keeps going` | 5 → 6 → 5 | 6 → 7 → 6 |
| spine-nonxhtml (SVG first) | before `keeps going` | 5 → 6 → 5 | 6 → 7 → 6 |
| media-css | before `4-16` | 5 → 6 → 5 | 6 → 7 → 6 |

The point was inside the renderer's reported visible range in all six loads. Changing CFI step 36 to 34 still resolved but hit paragraph 15 in every case. The probe waits for fonts and six frames: early reads of media-css gave a stale page in development. This is not a readiness protocol or a pixel check. An exploratory run also logged a null style target during reload; the replay fails on uncaught page errors.

**Quote control:** selecting the contents of the `.mark` span yielded `marked text number 4-16` but its serialized range restored **empty** on all six loads. Selecting the contents of its text node restored the exact string, including when reopening the portrait CFI in landscape. This is a programmatic DOM range, not a finger selection or a converted native annotation. Test both boundaries, whitespace, repeated phrases and multi-node selections before saving. Never replace a mark on an ambiguous match.

## What changes for the reader

- **Layout.** Browser CSS and shaping could replace parts of the [14-patch stack](../../crengine-patches.md), especially fractional positioning and variable advances. [Phone glyph comparisons](../opendyslexic-webview/phone/README.md) used WebView as a reference, not a preference test. Palette contrast (#316), reader CSS precedence, line breaks and bottom gaps (#328) still need matched pages. A different paginator can leave gaps too. [Vertical CSS](../vertical-writing.md) is promising; that is not full EPUB support.
- **Interaction.** A DOM offers text selection, search and speech hooks instead of inferring content from a bitmap. Reconnect gestures, search hits, TTS progression, quote overlays and TalkBack focus to real pages. Verify both popup and whole citing-page footnotes; a link to an endnote is not that footer. Readium is another EPUB option (#260), not a translator for existing data.
- **Formats and maintenance.** The pinned MIT library advertises EPUB, FB2, MOBI and KF8/AZW3, but not the complete [current list](../../../README.md) including FB3, DOC/DOCX, ODT, RTF and CHM. Its API is explicitly unstable. Keeping crengine as fallback preserves reach but retains JNI, adds a JS integration and doubles some tests. No APK size or speed saving established.
- **Preservation.** [Progress and mark identity](../../specs/sync-bookorbit.md) use xpointers. Preserve originals and file identity, store trial locators separately, and verify native → web → native positions, bookmarks and both quote endpoints offline and through sync. Require zero mismatches or refuse the switch. Never substitute page numbers or percentages.
- **Isolation.** Bundle pinned assets locally, allow only scoped book resources, deny network, file/content access and book scripts, expose no privileged JS bridge. Verify malicious links, subresources and offline startup separately; the replay intercepts requests, not a production sandbox. See [Android local content](https://developer.android.com/develop/ui/views/layout/webapps/load-local-content).

## Next decision

Use a separate package with generated EPUBs and no accounts. Compare the same font bytes, size, margins, colours and passages on one phone. Record WebView version, cold first readable page, repeated turn latency, process memory including renderer, lost lines, landscape bottom space, theme screenshots and restoration after rotation and restart. Reject adoption on data loss or uncontained content regardless of speed. No production changes here.

## Replay from repository root

Use an empty temporary directory and a Playwright environment with Chromium installed. Set `CHROME` to an existing Chrome binary to override Playwright's default. The script asserts the observed failure too; investigate if a new version fixes it.

```sh
set -eu
work=$(mktemp -d)
curl -fsSL https://codeload.github.com/johnfactotum/foliate-js/tar.gz/78914aef4466eb960965702401634c2cb348e9b1 -o "$work/source.tar.gz"
mkdir "$work/foliate"
tar -xzf "$work/source.tar.gz" --strip-components=1 -C "$work/foliate"
python contract/make_corpus.py "$work/books"
python docs/research/web-trial/replay.py "$work/foliate" "$work/books"
```
