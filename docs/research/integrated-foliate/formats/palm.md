# Palm/MOBI text extraction (#337)

Offline extraction of readable text from DRM-free Mobipocket (MOBI/PRC) and
Palm database (PDB) books for the integrated Foliate trial. This is a Kotlin
implementation with no crengine, no native code, no network access and no
external resources. The caller wraps the returned text as an EPUB.

## Interface and files

```kotlin
package org.evsyukov.perigee.library

internal fun palmText(file: File, format: String): String
```

- `format` is `mobi`, `prc` or `pdb` (case-insensitive); any other name throws
  `IOException`.
- Returns the book's text as lines separated by `\n` (paragraph/block
  boundaries become line breaks; whitespace is normalized). It is plain text,
  not markup or an EPUB. The parent wraps it as an EPUB.
- Throws `IOException` for a missing/empty/non-Palm file, an unsupported
  container, malformed offsets or records, encryption/DRM, unsupported
  compression or encoding, KF8/AZW3, truncation, no readable text, or
  input/output outside the bounds below. Nothing is truncated silently on an
  over-limit input/output.

Owned files:

- `app/src/main/kotlin/org/evsyukov/perigee/library/PalmInput.kt`
- `app/src/test/kotlin/org/evsyukov/perigee/library/PalmInputTest.kt`
- `docs/research/integrated-foliate/formats/palm.md` (this report)

No other production source, build file, Gradle task or git state was changed.

## What is parsed

- **Palm database container** — 78-byte header, big-endian record list at 78,
  checked record offsets (inside the file, ordered, after the list) and record
  sizes. Record 0 is the header record; records 1..N are the text records.
- **MOBI/PRC** — `BOOK`/`MOBI` with a `MOBI` header at record 0 offset 16
  (MOBI type 2/3/257/258/259/517/518, version < 8), and `TEXt`/`REAd`
  PalmDOC files (including old PRC files with that signature). The MOBI header
  length is measured from offset 16 and validated against `record0.size - 16`;
  type, encoding, version, DRM offset/count, first non-book index and
  extra-record-data flags are validated/read from their standard offsets.
- **PalmDOC `TEXt`/`REAd`** — 16-byte PalmDOC header in record 0, compression
  1 (stored), 2 (PalmDOC LZ77) or 10 (zlib).
- **eReader `PNRd`/`PPrs`** — the eReader header in record 0 (compression 1/2/10,
  `nonTextRecordStart` at offset 12), CP1252 text, no declared text length.
- **Text records** — only the text records are read; image, font, index, FLIS,
  FCIS, EXTH and other resource records are never loaded or emitted. Splitting
  across multiple records is joined before decoding.
- **Decompression** — stored, PalmDOC LZ77 (literal runs, back-references with
  overlap, space+character pairs) and zlib (`java.util.zip.Inflater`, bounded
  output). HUFF/CDIC (`17480`) is rejected as unsupported.
- **MOBI trailing data** — extra-record-data flag bit 0 (multibyte overlap
  byte plus terminal bytes) and regular trailing entries (backward
  variable-width integer size) are stripped before decompression. The
  `firstNonBookIndex`/PalmDOC record count are cross-checked against the
  available records.
- **Encoding** — MOBI `65001` is decoded as UTF-8, `1252` as `windows-1252`;
  PalmDOC/eReader text is `windows-1252`. Undecodable bytes are replaced with
  U+FFFD. The declared PalmDOC text length is validated: too few decoded bytes
  is an error, extra bytes (record padding) are discarded.

## Bounds and safety

| Bound | Value | Behaviour |
|---|---:|---|
| File size | 32 MiB (`MAX_PALM_FILE_BYTES`) | larger file → `IOException` |
| Record 0 | 4 MiB (`MAX_PALM_RECORD0_BYTES`) | larger header record → `IOException` |
| Uncompressed text bytes | 16 MiB (`MAX_PALM_TEXT_BYTES`) | checked before/during every record decompression; over-limit → `IOException` |
| Output/normalized input characters | 4 Mi characters (`PALM_MAX_TEXT_CHARS`, 4 × 1024 × 1024) | checked during decoding and while building text; over-limit → `IOException` |

Every record read, zlib inflate step and text append is bounded. A compressed
bomb cannot expand past the byte cap, and a declared length or decoded text
past 4 Mi characters is refused. The extractor never follows offsets outside
the recorded file, never allocates from an unchecked declared size, and never
recurses on markup.

**No external resources:** markup is tokenized and reduced to text; `<head>`,
`<title>`, `<script>`, `<style>`, frames, objects, embeds, applets, canvas,
SVG, comments and processing instructions are skipped. Void `<embed>`/`<frame>`
tags and self-closing skipped tags (`<object/>`, `<iframe/>`, `<svg/>`, …) skip
only the tag itself, so following text is kept. All attributes are discarded
(only `img alt` text is kept as a replacement for the image); links become
their label text; tags and URLs are not written to the output. No
image/font/cover record is read, no URL is resolved and no network API is
used. Common named and numeric HTML entities are decoded once, with the `;`
lookahead bounded to 32 characters instead of scanning the rest of the text.
Markup that contains no tag is treated as plain text and keeps its line
breaks. A final pass scans line by line (no per-line split list), trims lines,
drops blank lines, removes control characters and checks the output bound as
it appends.

## Standalone verification

No Gradle, APK build, Android instrumentation, emulator or device was used.
`PalmInput.kt` was compiled together with the other `*Input.kt` extractors,
`ReadingCopy.kt`, `TrialArchive.kt`, `ReadingCopyTest.kt` and
`PalmInputTest.kt` on JDK 21 with the standalone Kotlin JVM compiler and JUnit
4.13.2 (scratch output under `$OUT`):

```sh
# Kotlin compiler embeddable from the local Gradle distribution; stdlib, JUnit
# and Hamcrest from the local Gradle cache, as in the other standalone probes.
java -cp "$GLIB/*:$STD" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -jvm-target 17 -cp "$STD:$JUNIT:$HAM" -d "$OUT" \
  app/src/main/kotlin/org/evsyukov/perigee/library/*Input.kt \
  app/src/main/kotlin/org/evsyukov/perigee/library/ReadingCopy.kt \
  app/src/main/kotlin/org/evsyukov/perigee/reader/TrialArchive.kt \
  app/src/test/kotlin/org/evsyukov/perigee/library/ReadingCopyTest.kt \
  app/src/test/kotlin/org/evsyukov/perigee/library/PalmInputTest.kt
java -cp "$OUT:$STD:$JUNIT:$HAM" org.junit.runner.JUnitCore \
  org.evsyukov.perigee.library.PalmInputTest \
  org.evsyukov.perigee.library.ReadingCopyTest
```

Result: **OK (16 tests in `PalmInputTest`, 1 in `ReadingCopyTest`)**. Tests
cover: stored PalmDOC with CP1252 and line breaks; literal/run/back-reference/
space-pair PalmDOC compression; UTF-8 MOBI HTML-to-text with entities, skipped
head/title/style/script/comments and stripped links/images; CP1252 MOBI across
split records; zlib compression via `prc`; trailing entries including a large
backward-varint size and multibyte overlap; the eReader container;
case-insensitive formats; a rejected-input batch (missing/empty/short/non-Palm/
zero-record files, encryption, DRM, bad compression, HUFF/CDIC, bad encoding,
KF8, bad MOBI type/header length, truncated text, invalid back-reference,
truncated literal run, over-limit declared length, blank/no-readable-text
books); the MOBI header length bound measured from offset 16; the 4 Mi+1-
character output bound; bounded `&` entity lookahead on a million ampersands;
incremental normalization of millions of blank lines; and void/self-closing
skipped tags not hiding following text.

## Limitations and untested cases

- Plain-text extraction only: no CSS/layout, tables, images, covers, fonts,
  audio/video, TOC/NCX/INDX navigation, page breaks or original inline markup
  are preserved. Paragraphs/headings/list items become lines; whitespace and
  `<pre>` formatting are normalized; unknown entities are left as written.
- No DRM/encryption. No KF8/AZW3 or KF8 resource/flow parsing; a hybrid file
  is read only through its readable MOBI 6 header part, and a version >= 8
  MOBI is rejected.
- No HUFF/CDIC compression. No Plucker, iSilo, DOC, PDF or other Palm
  containers. eReader support is limited to CP1252 `PNRd`/`PPrs` with
  compression 1/2/10.
- No Android/Gradle execution or on-device test here; compile/runtime checks
  are standalone JVM only. Android charset/inflater support is assumed to
  match the JDK for `windows-1252`, UTF-8 and zlib.
- Real-book coverage is synthetic fixtures only; no copyrighted, DRM or
  private books were used.
