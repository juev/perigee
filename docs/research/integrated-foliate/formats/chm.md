# CHM text extraction — offline implementation

Owned files:

- `app/src/main/kotlin/org/evsyukov/perigee/library/ChmInput.kt`
- `app/src/test/kotlin/org/evsyukov/perigee/library/ChmInputTest.kt`
- this note

The public entry point is `internal fun chmText(file: File): String` in
`org.evsyukov.perigee.library`. It reads a `.chm` locally with Java/Kotlin
standard library APIs only, returns plain text for the parent to wrap as an
EPUB, and throws `IOException` for missing, damaged, oversized or unsupported
archives. It has no Android, WebView, native or network dependencies and
never follows links or loads external resources.

## What is supported

- **Container** — ITSF v2/v3 header, ITSP directory header, PMGL directory
  pages chained through `block_next`, UTF-8 entry names and compressed
  directory integers. Entry paths are matched case-insensitively and with or
  without a leading slash.
- **Uncompressed objects** — entries in storage space 0 are sliced directly
  from the ITSF data section.
- **MSCompressed LZX** — storage space 1 entries are read from
  `::DataSpace/Storage/MSCompressed/Content` using the LZXC control block
  (v1/v2 scaling), ResetTable block offsets and reset interval. The Kotlin LZX
  decoder implements verbatim, aligned-offset and uncompressed blocks,
  canonical Huffman trees, LRU repeated offsets, the window and the Intel E8
  post-filter. Multi-block streams reset at the declared interval.
- **Text** — `.html`, `.htm` and `.xhtml` topics are extracted in `.hhc`
  table-of-contents order when local TOC entries resolve to topics; missing
  TOC pages and books without a usable TOC are appended in natural path order.
  An unreadable `.hhc` entry fails the whole book instead of being silently
  skipped. TOC titles are used as chapter headings when they differ from the
  body's first line. HTML is tokenized locally: comments, `<head>`, `<script>`,
  `<style>` and `<noscript>` are skipped; block elements and `<br>` become
  paragraph/line breaks; named and numeric entities are decoded with a bounded
  entity-name scan; markup and attributes (including image and URL attributes)
  are dropped. TOC tags and attributes are scanned linearly without
  backtracking regular expressions, so unmatched `<object>`/`<param>`
  fragments are not quadratic. Line normalization streams the buffer without
  splitting it into per-line strings or compiling a regular expression per
  line. Charset comes from BOM or `<meta charset>` / `Content-Type`, otherwise
  UTF-8 with a windows-1252 fallback.

## Bounds and safety

| Control | Limit / behaviour |
|---|---|
| Input file | 4 MiB (`CHM_MAX_INPUT_BYTES`), checked before reading and while copying into memory. |
| Output text | 4 Mi chars (`CHM_MAX_OUTPUT_CHARS`); excess text rejects the whole book. A five-topic regression previously returned an incomplete book. |
| Cumulative reads | 64 MiB across all entry reads (`CHM_MAX_TOTAL_READ_BYTES`), including `.hhc` TOCs and repeated path aliases pointing at the same content; exceeding it rejects the whole book. |
| Cumulative decompression | 64 MiB of decoded block output (`CHM_MAX_DECOMPRESSED_BYTES`), counting repeated decodes of the same reset interval for TOCs, topics and aliases; exceeding it rejects the whole book. |
| Decompressed content | 64 MiB maximum declared uncompressed length; reset table and compressed block offsets must be monotonic and inside the content object. |
| Extracted object | 8 MiB maximum (`CHM_MAX_ENTRY_BYTES`); larger topics fail the book and larger TOCs are not skipped. |
| Structural bounds | 100,000 directory entries, 65,536 directory pages, 8,192 topics, 1,024-byte names, 4 MiB metadata object, 1,000,000 reset blocks. |
| LZX window/block | Window must be a 32 KiB..2 MiB power of two; output block must not exceed the window. History is initialized per reset: matches cannot refer before the reset or extend past the current output run. The bit reader rejects streams whose decoding consumes bits past the compressed input (EOF zero padding). |
| Hostile input | Bounds and signatures are checked at every read; bad offsets, loops, truncated data, bad Huffman tables, invalid match offsets and overrun blocks throw `IOException`. TOC/entity scans and line normalization are linear, with no unbounded `indexOf` entity scans, backtracking TOC regexes or per-line splits/regexes. No URL, script, style, image or other external resource is loaded. |

## Verification

Standalone JVM verification (no Gradle, no Android/emulator, no git writes):

- Compiled all library `*Input.kt` files, `ReadingCopy.kt`, `TrialArchive.kt`,
  `ReadingCopyTest.kt` and `ChmInputTest.kt` together with the local Kotlin
  compiler (`K2JVMCompiler` 2.2.20) and JUnit 4.13.2 jars, then ran
  `org.junit.runner.JUnitCore org.evsyukov.perigee.library.ChmInputTest
  org.evsyukov.perigee.library.ReadingCopyTest`: **OK (17 tests)** (16 in
  `ChmInputTest`, 1 in `ReadingCopyTest`). Tests cover uncompressed TOC ordering
  and text reduction, charset/entities, natural path fallback, a real
  LZX-compressed CHM content stream, malformed headers, truncated data,
  no-topic books and the 4 MiB input bound; plus linear entity/TOC/line
  normalization scans, cumulative TOC read and repeated-decompression bounds,
  unreadable-TOC rejection, LZX history, match-run and EOF-padding rejection.
- Probed real public CHM samples from `mlocati/chm-lib`,
  `apache/tika`, `mattslay/Visual-FoxPro-Toolkit-for-.NET` and
  `normanbrobinson/chmProcessor` with the standalone reader: `tcpip.CHM`,
  `WarningBrokenLink.chm`, `putty.chm`, `VFPToolkitNET.chm`, `admin.chm`,
  `cmak_ops.CHM` and `gpedit.CHM` extracted non-empty text with LZX.
  `main.chm` and `second.chm` were rejected as having no local HTML topics
  (they are TOC/merge fixtures); `issue-chm-lzx.chm` has a malformed reset
  table and was rejected; a random/short `test.chm` was rejected.

## Limitations

- Text only. Images, CSS layout, tables' visual structure, frames, forms,
  scripts, ActiveX, search index (`.hhk`/`$FIftiMain`), bookmarks and
  embedded objects are not rendered.
- No merged-CHM support: `Merge=` TOC entries and `ms-its:other.chm::...`
  local targets are not followed beyond the current file. External
  `http:`, `https:`, `mailto:` and similar TOC links are ignored.
- Only MSCompressed LZX (LZXC v1/v2) is supported. Other compression schemes,
  encrypted/DRM archives and unsupported storage spaces throw
  `IOException`. ITSF versions other than 2/3 and ITSP directories other than
  version 1 are rejected.
- Reading order is a single depth-first `.hhc` pass (first usable TOC files
  sorted by path) with path-sorted remainder. Multiple merged TOCs, anchors
  within one page as separate chapters and `.hhk` index order are not
  modeled; duplicate page entries are dropped by path.
- HTML parsing is a bounded tokenizer, not a full HTML5 parser. Malformed
  markup can lose text, `<pre>` whitespace is normalized, and table cells
  are separated by spaces rather than reconstructed as columns. Charset
  detection covers BOM and `<meta>` declarations plus UTF-8/windows-1252
  fallback; exotic or misdeclared encodings may produce replacement
  characters.
- The LZX decoder passed the standalone synthetic test and the public sample
  corpus above; it has not been fuzz-tested or run on Android/emulator in
  this stage.
