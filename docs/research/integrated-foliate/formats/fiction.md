# Fiction formats → local EPUB text — FB2, fb2.zip and FB3

Research branch only; no production cutover, account write or private book. This note
records the FB2/fb2.zip/FB3 extractor for the isolated Perigee Foliate trial and its
standalone evidence. The ordinary Perigee build and its crengine reader are unchanged.

## Scope and files

Owned by this slice:

- `app/src/main/kotlin/org/evsyukov/perigee/library/FictionInput.kt` —
  `internal fun fictionText(file: File, format: String): String`.
- `app/src/test/kotlin/org/evsyukov/perigee/library/FictionInputTest.kt` — JVM
  unit tests (9 methods).
- `docs/research/integrated-foliate/formats/fiction.md` — this report.

The function returns **plain text**, matching the other trial extractors
(`markupText`, `officeText`, `palmText`, `chmText`). The caller escapes it and
wraps it as an EPUB (`ReadingCopy.writeReadingCopy`); this extractor emits no
markup, entities, attributes, links, images, styles or binary data.

## Contract

```kotlin
internal fun fictionText(file: File, format: String): String
```

- `format` is trimmed, lowercased, an optional leading dot is removed and the
  value must be `fb2`, `fb2.zip` or `fb3`; any other value throws `IOException`.
- Input must be a regular, non-empty file no larger than 32 MiB; the parsed FB2
  document, FB3 body and FB3 relationship XML have their own lower caps below.
- Output is at most `4 * 1024 * 1024` UTF-16 code units. One logical block per
  line (`\n`): headings, paragraphs, poem lines, list items and table rows.
  Whitespace inside a block collapses to single spaces; preformatted text keeps
  its line breaks. Characters illegal in XML 1.0 and a leading BOM are dropped.
- Empty books, books with no readable text, malformed XML/zips, unsupported
  formats and unsafe/external references throw `IOException`; nothing is
  truncated silently.
- No network access, no external entity/DTD resolution, no file paths derived
  from book content are opened and no native/crengine code is used.

## Format handling

| Input | What is accepted | Mapping to plain text | Rejected / dropped |
|---|---|---|---|
| `fb2` | One XML document with root `FictionBook` (namespace ignored, `2.0`/`2.1` accepted); XML encoding from the declaration/BOM (e.g. windows-1251) is handled by the platform XML parser. | All `<body>` elements in order (including `name="notes"` / `comments`): body and section titles as lines, `p`, `subtitle`, `epigraph`/`cite`/`annotation`/`blockquote` children, `poem`/`stanza`/`v` lines, `text-author`, `date`, `empty-line`/`br`, `table` rows flattened with cells separated by spaces, inline `emphasis`/`strong`/`sub`/`sup`/`code`/`strikethrough`/`style`/`a` text preserved. | `description`, `stylesheet`, `binary`, `image` and unknown metadata/active elements are skipped; links keep their label only, never an `href`; images and base64 payloads never enter output. |
| `fb2.zip` | Zip archive containing **exactly one** non-directory entry ending in `.fb2` (case-insensitive). Directory entries are ignored. | Same FB2 extraction on that entry. | Archive with zero/multiple files, a non-`.fb2` file, extra files (`readme.txt` etc.), duplicates, unsafe/traversal names, unsupported compression, CRC/size mismatch, compression-ratio bombs or oversized entries. |
| `fb3` | Real FB3 package (zip/OPC-like): `_rels/.rels` → `Book` relationship → `fb3-description` → its `.rels` → `body` relationship → body XML with root `fb3-body` (namespace ignored). Relative and `..` paths are resolved inside the archive; lookup also tries case-insensitive and percent-decoded names (needed by the public `Hardcore file structure.fb3` example). If relationships are absent, falls back to `fb3/body.xml`, then a single `body.xml` entry. | Root `title`, `section` nesting, `p`, `subtitle`, `epigraph`, `poem`/`stanza`, `blockquote`, `div`, `ol`/`ul`/`li`, `pre`, `table` (rows flattened), `subscription`/`notes`/`notebody` included; inline `strong`, `em`, `underline`, `strikethrough`, `sub`, `sup`, `code`, `spacing`, `smallcaps`, `span`, `a`, `note` text preserved. | Raw XML named `.fb3`, non-zip, missing body/description, wrong root, external relationship targets/schemes, missing relationship targets, path traversal out of the archive, scripts/frames/objects/images (`img`), markers, clipped sections. |

Metadata (`description`/`dc:*`) is not included in the text; as with the other
trial formats the caller uses the filename title and language `und`.

## Safety and bounds

| Control | Limit / behaviour |
|---|---|
| Input file | 32 MiB (`MAX_FILE_BYTES`), regular non-empty file; streaming read. |
| FB2 document / FB3 body XML | 8 MiB (`MAX_XML_BYTES`), bounded entry stream. |
| FB3 relationship XML | 1 MiB (`MAX_RELS_BYTES`). |
| Zip containers | 4,096 entries, 32 MiB per entry, 128 MiB declared total, 200:1 compression ratio, stored/deflated only, duplicate and unsafe names (`..`, absolute, backslash, colon, control chars) rejected, CRC and read-size verified. |
| XML safety | Pre-scan rejects any `<!ENTITY` (case-insensitive, UTF-16/UTF-8 aware) before parsing; external general/parameter entities, external DTD loading and XInclude are disabled; an empty `EntityResolver` prevents external DTD fetches; parser errors fail with `IOException`. A DOCTYPE `SYSTEM` reference is not fetched (verified with `file:///etc/passwd`). |
| Active content | Whitelist-free text extraction never emits tags or attributes. `script`, `iframe`, `frame`, `frameset`, `object`, `embed`, `applet`, `handler`, `base`, `link`, `meta`, `noscript`, `template`, `binary`, `description`, `stylesheet`, `image`/`img`, `marker` and FB3 `paper-page-break`/`clipped` subtrees are skipped. `<style>` without an FB2 `name` attribute is dropped; attributes such as `href`, `src`, `onclick` and `style` are never read into output. Text from the book is escaped later by the caller, not interpreted. |
| Nesting | Before DOM creation SAX rejects depth over 128, over 100,000 elements plus attributes, or over 200,000 opening angle brackets in the input. The writer also checks nested stanzas. Tests reject 276 nested sections, 130 nested stanzas and a wide node set. |
| Output | 4 MiB characters (`MAX_OUTPUT_CHARS`), enforced on every append; exceeding it fails instead of truncating. Illegal XML characters are removed. |

## Standalone evidence

No local Gradle, Android build, emulator or phone was used. Everything below was
compiled and run on JDK 21 with Kotlin 2.2.20 from the host Gradle cache.

### Unit tests

`FictionInputTest` was compiled with `FictionInput.kt` and run with
`org.junit.runner.JUnitCore`:

- **OK (9 tests)**.

Methods and assertions actually executed:

- `convertsFb2StructureAndFormattingToPlainText` — FB2 description/title,
  epigraph, nested sections, formatting/links, poem/stanza, cite, table,
  empty-line, image, notes body; exact line output; description/binary/link
  URL/image names absent.
- `extractsTextAndDropsActiveContentInFb2` — `<script>`, `<iframe>`, `onclick`,
  `javascript:` link, CSS `style` attribute and CDATA; raw `<`/`&`/`>` text
  preserved as plain text; active strings/tags absent.
- `readsWindows1251Fb2` — `encoding="windows-1251"` declaration decoded and
  Cyrillic lines preserved.
- `rejectsInvalidFb2AndUnsupportedInputs` — missing file/directory, unsupported
  format, inline `<!ENTITY` XXE, malformed XML, wrong root, empty body, no body,
  276 nested sections; external `DOCTYPE SYSTEM file:///etc/passwd` is not
  fetched and the book text still extracts.
- `boundsInputAndOutputSizes` — sparse FB2 over 8 MiB, sparse FB3 over 32 MiB,
  output over 4 Mi chars (all `IOException`).
- `convertsFb2ZipWithOneFb2AndRejectsOtherArchives` — directory + nested
  `story.fb2`, uppercase `STORY.FB2`, two FB2s, extra text file, only text file,
  non-zip, traversal entry, XXE entry, compression-ratio bomb.
- `convertsFb3PackageToPlainText` — full package with relationships,
  `[Content_Types].xml`, description, image entry; all mapped FB3 text/tags and
  notes; exact line output; external URL/image/attributes absent.
- `resolvesFb3BodyThroughRelationshipsAndFallbacks` — body relocated via
  relationships (`../book/text.xml`), standard `fb3/body.xml` fallback,
  percent-encoded relationship target resolving to a UTF-8 entry name.
- `rejectsInvalidAndHostileFb3` — raw XML `.fb3`, empty zip, missing body, wrong
  root, XXE, unsafe entry, external `Book` relationship, escaping relationship
  target, hostile body with script/iframe/javascript link/CDATA.

### Public fixtures and real FB3 packages

`python3 docs/research/integrated-foliate/formats/make_fixtures.py WORK` produced
the 40 deterministic fixtures. With the standalone probe:

- `representative/valid.fb2` — converted (76 chars, 5 lines: the fixture title,
  two sections and their paragraphs).
- `representative/valid.fb2.zip` — converted identically (76 chars, 5 lines).
- `representative/signature.fb3` — rejected: `not a readable FB3 archive`
  (it is the signature probe, not a valid FB3 package).

Three public example packages from `gribuser/FB3` master commit
`92bdc0d1fe89d9ac122ad342fd3c4cdc81a11c24` were downloaded to scratch
(not committed) and converted with the same compiled code:

| File | SHA-256 | Result |
|---|---|---|
| `Examples/Anathomy tutorial example.fb3` | `d2b0484224ccbbcf84ecf9b7918ec90625baf892a003a8ea986787261c8704d5` | 24,155 chars / 76 lines; starts `Анатомия человека` |
| `Examples/nightmare_example.fb3` | `78590f293181f5e4bfcb47ca5773130822307be2fcebf8405e12cd1a647a0ffe` | 396,249 chars / 762 lines; title containing nested blocks handled; notes/poetry/tables/pre/blockquote present |
| `Examples/Hardcore file structure.fb3` | `78b116a3d669985129c6de9e573d222d46b87f378659c64a2cfc595d59218f2d` | 104,471 chars / 452 lines; case-insensitive `.rels` lookup and percent-encoded archive entry path resolved |

For all five successful conversions the probe also called the real
`ReadingCopy.writeReadingCopy` (compiled in the same standalone module), opened
the resulting EPUB zip and parsed every generated `.xhtml` and `.opf` document
with the JDK XML parser: all docs parsed, no tags/attributes leaked into the
text (`tagLike=false`, `attrLike=false`), and generated chapter counts were 3/3/3/7/4.
This checks the local wrapping boundary, not Android WebView rendering.

### Reproduce

```sh
# Standalone compile + JUnit (paths are host toolchain jars; see scratch script)
# Compiled FictionInput.kt and FictionInputTest.kt with K2JVMCompiler 2.2.20,
# then: java -cp OUT:STDLIB:JUNIT:HAMCREST org.junit.runner.JUnitCore \
#   org.evsyukov.perigee.library.FictionInputTest
python3 docs/research/integrated-foliate/formats/make_fixtures.py /tmp/fiction-fixtures
# Then compile FictionInput.kt with a small probe calling fictionText and,
# optionally, ReadingCopy.writeReadingCopy on:
#   /tmp/fiction-fixtures/representative/valid.fb2        (format fb2)
#   /tmp/fiction-fixtures/representative/valid.fb2.zip    (format fb2.zip)
#   /tmp/fiction-fixtures/representative/signature.fb3    (format fb3, expected error)
```

## Limits and not done

- No Android instrumentation, trial APK, WebView layout or phone check was run
  for this slice; standalone JVM results are not device rendering evidence.
- Inline emphasis/bold/underline styling, headings hierarchy, list bullets,
  table column layout and footnote navigation are not represented in plain
  text; the caller wraps each line as a paragraph. Images, covers, CSS and FB3
  relationship image/font resources are intentionally ignored.
- Metadata (FB2 description, FB3 description/core properties) is not extracted.
- The public FB3 example set is three packages, not a corpus; other producers'
  packaging variants (unusual relationship types, extra XML parts, zip
  encryption, ZIP64) remain unverified; unsupported ones fail with `IOException`.
- Encodings other than those supported by the platform XML parser (tested
  UTF-8 and windows-1251) are not specifically normalized here.
- Books whose XML exceeds 8 MiB, whose file/package exceeds 32 MiB, or whose
  text exceeds 4 Mi characters are rejected rather than rendered.
- No crengine, no Gradle, no APK, and no git commit/push was made for this
  slice.
