# Offline TXT, HTML/HTM and RTF text extraction (#337)

Follow-up to the stage 3 [formats and import-safety report](README.md). This
slice adds a real, bounded, offline text extractor for the four simple formats
that do not need an EPUB container or crengine. It is a conversion input: the
parent integration wraps the returned text as an EPUB. It is not an EPUB
validator, a browser, or a replacement for the native reader.

## Scope and files

Owned by this slice:

- `app/src/main/kotlin/org/evsyukov/perigee/library/MarkupInput.kt` — the
  extractor and the `internal fun markupText(file: File, format: String): String`
  entry point in package `org.evsyukov.perigee.library`.
- `app/src/test/kotlin/org/evsyukov/perigee/library/MarkupInputTest.kt` — 18
  standalone JVM tests.
- `docs/research/integrated-foliate/formats/markup.md` — this report.

No other source, build, manifest, dependency or Gradle file was changed. No
crengine code or native library is involved. No git or Gradle write was made.

## Contract

`markupText(file, format)` accepts `txt`, `html`, `htm` and `rtf` (trimmed,
case-insensitive, one leading `.` allowed). Any other format, a missing or
non-regular file, an empty result, malformed RTF, invalid binary text or input
over the bounds throws `IOException`. The method has no Android API dependency
and performs no network, provider or resource lookup beyond reading `file`.

The result is plain text in reading order:

- no HTML tags, character references or RTF control words remain;
- paragraphs are separated by one blank line (`\n\n`);
- HTML `<br>` and RTF `\line` stay as a single newline inside a paragraph;
- leading/trailing empty space of the whole result and of each block is
  removed; whitespace inside `<pre>` is preserved;
- extraction is deterministic and does not add titles, alt text, metadata,
  bullets, page numbers or layout spacing.

## Bounds and failure handling

- Output and decoded input text are capped at 4 Mi characters
  (`4 * 1024 * 1024`). HTML/TXT decoding stops at that limit rather than
  allocating an unbounded string.
- Raw file input is capped at 16 MiB for TXT/HTML/HTM (worst-case UTF-8
  expansion of 4 Mi characters) and at 4 Mi bytes for RTF.
- HTML open skip elements are capped at 256 (`MAX_HTML_SKIP_DEPTH`). Closing
  tags look up the last position from a per-name map and pop from the end, so
  stack maintenance is O(1) amortized; deeper skip nesting throws `IOException`
  instead of growing the stack or rescanning it per close tag.
- RTF saved group states are capped at 256 (`MAX_RTF_DEPTH`). An opening brace
  beyond that throws `IOException` instead of allocating a state for every
  `{` in the input.
- All tokenizer scans advance monotonically through the input. Together with
  the bounded HTML skip stack/position map and RTF group stack, repeated close
  tags, entities, comments, braces and control words stay linear rather than
  creating quadratic work or unbounded state.
- The input must be a regular file readable through `File.inputStream()`.
- TXT rejects NUL and unexpected C0 control bytes. HTML rejects NUL. RTF
  rejects NUL outside skipped binary data.
- RTF requires the `{\rtf` header, balanced root and braces, valid hex escapes
  and valid `\u`, `\uc` and `\bin` parameters; trailing non-whitespace after
  the root group is rejected.
- Unsupported formats and unexpected parser failures surface as `IOException`.

## Format behaviour

### TXT

- Detects UTF-8, UTF-16LE and UTF-16BE BOMs.
- Tries strict UTF-8 first; if the bytes are not valid UTF-8, falls back to
  Windows-1251 for old Cyrillic books.
- Normalises CRLF and CR to LF, keeps internal blank lines and paragraph
  spacing, trims only the outer whitespace, and rejects blank or binary input.

### HTML and HTM

- A pure tokenizer handles comments, declarations, processing instructions,
  CDATA, quoted attributes containing `>`, self-closing tags, uppercase tags,
  unclosed/mismatched tags and a missing `</head>` before `<body>`.
- Character encoding comes from a BOM, otherwise from
  `<meta ... charset=...>` / XML `encoding=...` in the first 8 KiB, otherwise
  strict UTF-8 with Windows-1251 fallback.
- Visible body text is extracted. `head`, `title`, `script`, `style`,
  `noscript`, `template`, `iframe`, `object`, `canvas`, `svg` and `math`
  content is not output. Skip-tag nesting is bounded at 256 open elements;
  deeper input is rejected.
- Block elements (`p`, `div`, headings, lists, table rows, sections, etc.)
  become paragraphs; `br` becomes a line break; `td`/`th` are separated by a
  space; `pre` keeps its whitespace.
- Named entities commonly found in books, decimal/hex numeric references and
  `&nbsp;` are decoded once (`&amp;lt;` becomes `&lt;`, not `<`). Unknown
  entities remain literal. Invalid numeric references become U+FFFD.
- External `link`, `img`, media and CSS URLs are never dereferenced and are
  not emitted.

### RTF

- Requires an RTF root group and parses groups, control words, signed numeric
  parameters, optional word-delimiter spaces, escaped braces/backslash,
  `\'hh` hex bytes, `\binN`, `\uN` with `\ucN` fallback skipping, and
  `\ansicpg` code pages (Windows-1250..1258, 1252 default, UTF-8, Cyrillic and
  common single-byte/DBCS labels where the JVM/Android charset exists).
  Group nesting is bounded at 256 saved states; deeper input is rejected.
- Metadata and non-body destinations are skipped: `fonttbl`, `colortbl`,
  `stylesheet`, `info`, `pict`, `object`, headers/footers, field instructions,
  bookmarks, annotations, generators, list tables and similar `\*` groups.
- `\par`/`\sect`/`\page`/`\row` end paragraphs; `\line` is a soft break;
  `\tab`/`\cell` emit tab; `\emdash`, `\endash`, `\bullet`, curly quotes and
  spaces emit their characters; `\~` becomes a space, `\_` a hyphen, `\-` is
  omitted.
- Footnotes (`\footnote{...}`) are kept as their own paragraph rather than
  dropped or merged inline.
- Output is plain text; formatting (bold, italics, sizes, colours, alignment),
  images, tables' geometry, field codes and headers/footers are not
  reproduced.

## Standalone test evidence

No Gradle, Android build, instrumentation test, emulator, APK or phone was
used. The extractor and tests were compiled directly with Kotlin 2.2.20,
JDK 21 and JUnit 4.13.2 from the local Gradle dependency cache:

```sh
CACHE="$GRADLE_USER_HOME/caches/modules-2/files-2.1"
JAVA="$JAVA_HOME/bin/java"
ROOT="$PWD"
OUT="$TMPDIR/markup-classes"
# Compiler classpath: kotlin-compiler-embeddable, kotlin-stdlib,
# kotlin-script-runtime, kotlin-reflect and annotations jars from $CACHE.
# See docs/research/integrated-foliate/formats/run_evidence.py for the same
# local cache lookup pattern.
$JAVA -cp "$COMPILER_CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -cp "$RUNTIME_CP" -d "$OUT" \
  "$ROOT"/app/src/main/kotlin/org/evsyukov/perigee/library/*Input.kt \
  "$ROOT/app/src/main/kotlin/org/evsyukov/perigee/library/ReadingCopy.kt" \
  "$ROOT/app/src/main/kotlin/org/evsyukov/perigee/reader/TrialArchive.kt" \
  "$ROOT/app/src/test/kotlin/org/evsyukov/perigee/library/ReadingCopyTest.kt" \
  "$ROOT/app/src/test/kotlin/org/evsyukov/perigee/library/MarkupInputTest.kt"
$JAVA -cp "$OUT:$RUNTIME_CP" org.junit.runner.JUnitCore \
  org.evsyukov.perigee.library.ReadingCopyTest \
  org.evsyukov.perigee.library.MarkupInputTest
```

Actual result:

- `MarkupInputTest`: **OK (18 tests)** — 0 failures, 0 skips.
- Combined `ReadingCopyTest` + `MarkupInputTest` run over all `*Input.kt`,
  `ReadingCopy.kt` and `TrialArchive.kt`: **OK (19 tests)**.
- The tests cover: TXT normalisation/UTF-8 BOM/UTF-16LE/UTF-16BE/Windows-1251
  fallback/empty, NUL/binary/oversized refusal; HTML block and inline text,
  entities, comments, uppercase/unclosed markup, `<pre>`, Windows-1251 meta
  decoding, active/external content removal, numeric Unicode/unknown
  entities, HTM equivalence, bounded skip-stack nesting and repeated close
  tags, unsupported formats; RTF body extraction with
  skipped metadata/font/colour/picture/generator groups, escapes, `\par`,
  `\line`, `\tab`, Unicode positive/negative and `\u` fallback, `\uc`, `\bin`,
  Windows-1251/1252/UTF-8 `\'hh`, nested groups/footnote, bounded group
  nesting, malformed headers, braces, hex, trailing data and oversized input;
  missing files, directories and case-insensitive format names.
- A standalone scaling probe (not a CI timing assertion) ran 200k–1.6M
  character adversarial inputs with repeated tags, 256-deep skip stacks and
  repeated closes, entities, ampersand runs, comments, RTF groups and control
  words: every median run stayed within tens-to-hundreds of milliseconds with
  no quadratic blow-up. A 100,000-deep HTML skip stack rejected in about 17 ms
  and a 100,000-deep RTF brace nest in about 5 ms.
- The generated stage 3 representative fixtures were also passed through the
  compiled extractor:

```text
valid.txt (txt): Fixture plain text.\n\nSecond paragraph with punctuation, digits 337 and a final line.
valid.html (html): Format HTML Fixture\n\nFixture HTML text.
valid.htm (htm): Format HTM Fixture\n\nFixture HTM text.
valid.rtf (rtf): Fixture RTF text.\n\nSecond RTF paragraph.
```

These are standalone JVM results. Android execution, EPUB wrapping, Android
file-provider access, library import and device rendering are not exercised by
this slice and remain with the parent integration.

## Limitations and untested cases

- **Not an EPUB writer.** The caller still has to escape and wrap the returned
  text as valid EPUB/XHTML, decide document title/metadata and preserve reading
  positions. No EPUB output was produced or validated here.
- **TXT encoding heuristic is intentionally narrow.** UTF-8 and UTF-16 BOMs
  plus UTF-8/Windows-1251 fallback are covered; Windows-1252, KOI8-R, UTF-32,
  UTF-16 without BOM and language detection are not. A non-UTF-8 file in
  another legacy encoding can be mis-decoded.
- **HTML is extraction, not a browser or a full HTML5 parser.** CSS, scripts,
  active content, frames, shapes, images and alt text are omitted; link
  targets, emphasis, list numbers, table geometry and fixed layout are lost.
  Only a subset of named entities is decoded; unknown entities stay literal.
  Malformed HTML is tolerated by best-effort tokenization rather than rejected
  at the first error.
- **RTF coverage is a practical book subset, not the complete RTF spec.**
  Complex fields (only `fldrslt` text is kept), list numbering, tables'
  structure, headers/footers, annotations, shapes, embedded objects, pictures,
  document metadata, style definitions and some destination controls are not
  emitted. Text in `\footnote` is kept without a backlink/reference marker.
  Unsupported code pages fall back to Windows-1252; DBCS decoding depends on
  the platform charset being present.
- **Bounds are character/byte caps, not a streaming parser.** TXT/HTML read
  the bounded file into memory and RTF uses bounded byte parsing; the output
  guard is enforced while building, so no benchmark is part of the test suite.
  The HTML skip stack and RTF group stack are additionally depth-bounded to
  avoid unbounded state and quadratic lookups.
- **No device or Android evidence.** No Gradle test, Robolectric run, Android
  instrumentation, APK, emulator or phone test was executed for this slice.
  The parent's EPUB wrapping and the real picker/share/folder paths remain to
  be tested in the trial build.

## Verdict

**Usable as a standalone, offline, bounded TXT/HTML/HTM/RTF-to-text front end
for the Foliate trial's EPUB wrapper.** The 18 JVM tests and the combined
ReadingCopy run pass, and the stage 3 representative fixtures pass with no
external resource access and no crengine.
Remaining work is the parent EPUB wrapping/import integration and Android-side
execution evidence; complex layout, formatting and non-body RTF/HTML constructs
remain outside this extractor.
