# Local office text extraction — DOC, DOCX and ODT

Owned implementation: `app/src/main/kotlin/org/evsyukov/perigee/library/OfficeInput.kt`.
Owned tests: `app/src/test/kotlin/org/evsyukov/perigee/library/OfficeInputTest.kt`.

`OfficeInput.kt` is pure JDK/Java XML code (no Android classes, no crengine, no third-party
dependencies). It extracts local plain text from Word 97–2003 binary `.doc`, OOXML `.docx` and
OpenDocument `.odt` files so the parent flow can wrap the text as an EPUB:

```kotlin
package org.evsyukov.perigee.library

internal fun officeText(file: File, format: String): String
```

`format` is case-insensitive and accepts an optional leading dot (`doc`, `docx`, `odt`).
Malformed files, unsupported formats, missing files, encrypted files and inputs/outputs outside
the bounds throw `IOException`. Empty extracted text throws `IOException` as well (no readable
text).

## Extraction

### DOCX (`docx`)

- Opens the zip with `ZipFile`; entries are streamed, never extracted to disk.
- Resolves the main part from `_rels/.rels` (`.../officeDocument` relationship) and falls back to
  `word/document.xml`. External relationship targets are rejected; relative and absolute package
  paths are normalised without allowing `..` escape.
- Walks `w:body` in document order: paragraphs (`w:p`), runs (`w:r`), hyperlinks/inserted content,
  `w:t`, tabs (`w:tab`), line breaks (`w:br`/`w:cr`), non-breaking hyphens, symbols, and tables
  (`w:tbl`/`w:tr`/`w:tc`). Table rows become tab-separated lines.
- Deleted text (`w:del`, `w:moveFrom`), field instructions (`w:instrText`/`w:fldChar`), drawings,
  pictures, objects, comment/footnote anchors and property elements are skipped. Field results
  remain in the text.
- Handles Unicode and XML entities through the platform DOM parser. Only the main document is
  read; headers, footers, footnotes, endnotes and comments are excluded.

### ODT (`odt`)

- Requires the `mimetype` entry to be `application/vnd.oasis.opendocument.text` and reads
  `content.xml` from the zip.
- Requires a `document-content` root and extracts `office:body/office:text`: headings and
  paragraphs (`text:h`/`text:p`), spans/links and inline text, `text:s` counts, tabs, line breaks,
  nested lists, and tables (cells tab-separated, covered cells empty, rows on separate lines).
- Skips notes, annotations, comments/tracked changes, bookmarks, text-frame drawings, embedded
  objects and presentation shapes. Links are emitted as their visible text only.
- A shared extraction-work budget (`MAX_OFFICE_OUTPUT_CHARS`) bounds all ODT text and whitespace
  expansion before it is accumulated, including whitespace that is later trimmed or discarded and
  table cells that never reach the output. Table rows are built incrementally under that bound
  instead of collecting all cell strings first.

### DOC (legacy Word 97–2003 binary)

- Parses the OLE2 Compound File Binary Format locally: header, DIFAT/FAT chains, directory
  entries, mini-FAT and mini stream. Both regular-sector and mini-stream files are supported.
  Version 3 files with nonzero high dwords in stream sizes and storage entries without a
  meaningful size are accepted, matching writers such as Word 97.
- Reads the `WordDocument` stream, requires Word 97–2003 FIB (`wIdent == 0xA5EC`), selects
  `1Table` or `0Table` from `fWhichTblStm`, and parses the CLX piece table (`Prc`/`Pcdt`).
- Supports mixed compressed 8-bit and UTF-16LE pieces across the main story (`ccpText`), with
  paragraph, cell/row, tab, line/page break, field and hyphen control characters handled. Field
  instructions are suppressed and field results kept. Common ANSI code pages are chosen from the
  document language id (for example CP1251 for Russian, CP1250 for Central European, CP1254,
  CP1253, CP1255, CP1256, CP1257, CP1258, CP874), falling back to CP1252.
- A cumulative decoded-character budget (`MAX_OFFICE_OUTPUT_CHARS`) is charged before decoding
  every piece and the fallback text, including repeated piece references and field-instruction
  pieces whose characters are discarded from the output.
- Encrypted documents (`fEncrypted`), Word 6/95 and other `wIdent` versions, missing streams and
  invalid piece tables are rejected.

## Bounds and isolation

| Bound | Behaviour |
|---|---|
| Input file | Maximum 4 MiB (`MAX_OFFICE_INPUT_BYTES`); larger files throw `IOException`. |
| Output text | Maximum 4 Mi characters (`MAX_OFFICE_OUTPUT_CHARS`); exceeding it throws `IOException` (no silent truncation). ODT also charges every extracted/expanded character (including discarded whitespace and cells) to the same bound; DOC charges cumulative decoded piece characters. |
| Zip XML entry | Maximum 16 MiB per read; total archive reads maximum 32 MiB; maximum 4,096 entries; name length 512; duplicate names and unsafe paths rejected; only `STORED`/`DEFLATED` accepted; missing CRCs and read-size/CRC mismatches throw `IOException`. |
| XML | Before DOM parsing, `checkTrialXml` limits XML depth (128), element/attribute nodes (100,000) and `<` count (200,000); existing pre-scan rejects `<DOCTYPE`/`<!ENTITY`; parser disables external entities/DTD loading, secure processing and returns an empty external entity resolver; extraction recursion is capped at 256 XML levels; DOM `StackOverflowError` is converted to `IOException`. |
| Resources | No network, no external files, no image/font/embedding extraction, no macro execution, no temp files. |
| Legacy DOC | Whole bounded file is read into memory and parsed structurally; sector/mini-sector chains are cycle- and bounds-checked; FIB/stream sizes are validated; cumulative decoded characters, including repeated and discarded field pieces, are bounded. |

## Verification

Standalone JVM tests were compiled and run without Gradle or Android instrumentation, using
Kotlin 2.4.10 against JDK 21 and JUnit 4.13.2:

```sh
# Compile OfficeInput.kt + OfficeInputTest.kt with kotlinc/K2JVMCompiler and the JUnit 4 jar,
# then:
java -cp "$CLASSES:$KOTLIN_STDLIB:$JUNIT:$HAMCREST" \
  org.junit.runner.JUnitCore org.evsyukov.perigee.library.OfficeInputTest
```

Result: **OK (16 tests)** covering:

- DOCX paragraphs/runs/tabs/breaks/fields/deleted text/tables/entities, custom main-part
  relationship, Unicode; format case/dot handling.
- ODT headings/paragraphs/spaces/tabs/breaks/lists/tables/covered cells/notes/links.
- DOC mixed compressed and UTF-16LE pieces, controls/fields/hyphens, language-id CP1251,
  mini-stream and regular-sector paths, `0Table`/`1Table`.
- Rejection of wrong format, missing/empty files, non-zip files, wrong ODT mimetype, missing
  body/streams, malformed/truncated DOC, encrypted DOC, XXE/DOCTYPE in DOCX and ODT, external
  main-part relationships, oversized input and oversized output.
- Zip CRC mismatch rejection; ODT discarded whitespace-expansion and table-cell aggregate bounds;
  DOC repeated/discarded field-piece decoded-character bound; deep and over-node DOCX XML
  rejection.

Also compiled cleanly against Android API 36 `android.jar` with `-no-jdk` (no Android-only
symbols missing). Manual standalone checks parsed the generated fixtures
`make_fixtures.py/representative/valid.docx` and `valid.odt`, and the real
`third_party/crengine/thirdparty/antiword/Docs/testdoc.doc` (362 characters including headings,
field results, curly quotes and image captions).

**Not run:** Gradle unit tests, an APK build, emulator/phone instrumentation. The committed test
class is a normal JVM JUnit test and is ready for the parent build.

## Limitations

- Output is plain text only: bold/italic/fonts/colours/styles, page layout, columns, footnotes
  placement, images, diagrams, charts and embedded objects are not preserved.
- Paragraphs are separated by a single newline; blank paragraphs and leading/trailing spaces of
  each line are dropped. Table cells are joined with tabs and table rows are lines.
- DOCX: main document only. Headers, footers, footnotes, endnotes, comments, text boxes, shapes,
  drawings, equations, alternative-content fallbacks beyond the first branch and macros
  (`.docm`) are not extracted or executed. Encrypted/password-protected packages are rejected by
  the zip/XML reader.
- ODT: `content.xml` body only; `styles.xml`/`meta.xml` are not read. Notes, annotations,
  tracked changes, frames/text boxes, indexes generated from fields, and embedded objects are
  skipped. Flat `.fodt`, templates and non-text OpenDocument types are unsupported.
- DOC: Word 97–2003 binary only (not Word 6/95, `.docx`, `.rtf` or Word 2003 XML). Encrypted
  files are rejected. Header/footer/footnote/comments stories outside `ccpText`, text boxes and
  drawings are excluded. Compressed pieces use the language-id code page map listed above;
  documents with uncommon/multibyte ANSI code pages can decode incorrectly. Field results are
  kept but field instruction text and field formatting are not represented. Table row/cell
  marks become tabs rather than reconstructed cells.
- The input bound is 4 MiB of office bytes; the output bound is 4 Mi characters. Exceeding either
  throws `IOException` rather than returning a partial book. Large embedded media can make a
  small text document exceed the input bound.
- No external resources are fetched; external relationships, hyperlinks and remote images are
  ignored/rejected and only local file bytes are read.
