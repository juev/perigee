#!/usr/bin/env python3
"""Build deterministic public fixtures for the #337 format/import-safety checks.

Usage:
    python3 docs/research/integrated-foliate/formats/make_fixtures.py OUTPUT_DIR [--large | --fidelity]

With --fidelity, writes only paired reflowable and fixed-layout EPUBs and a
plain and zipped FB2 with the same sample content. Prints their SHA-256 values.

Otherwise creates:
    representative/  valid synthetic books for EPUB, FB2, FB2-in-zip, TXT,
                     HTML/HTM, RTF, DOCX and ODT, plus non-book controls.
                     Signature-only probes for FB3, MOBI, PRC, PDB, DOC and CHM
                     are named signature.* and are not valid books; real books
                     in those formats are not tested by this stage.
    hostile/         EPUB variants carrying scripts, active frames, event
                     handlers, active URLs/CSS, XML entities, remote resources,
                     path traversal, duplicate entries, bad mimetype/container/
                     manifest, meta refresh and a compression-ratio probe.
    changed/         a second valid EPUB with different bytes, for changed-input
                     and duplicate-name checks.
    size/            with --large, a valid EPUB larger than the 32 MiB trial
                     copy cap (still under TrialArchive's 64 MiB archive cap).
    manifest.json    byte counts and SHA-256 values for every fixture file.
    expectations.tsv outcome, reason category, expected message substring and
                     SHA-256 for the standalone Kotlin probe.

All bytes are synthetic and deterministic; re-running produces identical files.
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import json
import struct
import sys
import zipfile
import zlib
from pathlib import Path

ZIP_TIME = (2020, 1, 1, 0, 0, 0)
MIMETYPE = "application/epub+zip"
TITLE = "Perigee Format Fixture"

CONTAINER = (
    '<?xml version="1.0"?>\n'
    '<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">'
    '<rootfiles><rootfile full-path="OEBPS/content.opf" '
    'media-type="application/oebps-package+xml"/></rootfiles></container>\n'
)


def opf(manifest: str | None = None, spine: str | None = None, title: str = TITLE) -> str:
    if manifest is None:
        manifest = (
            '<item id="c1" href="Text/chapter.xhtml" media-type="application/xhtml+xml"/>'
            '<item id="css" href="Styles/book.css" media-type="text/css"/>'
        )
    if spine is None:
        spine = '<itemref idref="c1"/>'
    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">\n'
        '  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">\n'
        f'    <dc:identifier id="id">urn:uuid:3370-format-fixture</dc:identifier>\n'
        f'    <dc:title>{title}</dc:title>\n'
        '    <dc:creator>Perigee Tests</dc:creator>\n'
        '    <dc:language>en</dc:language>\n'
        '    <meta property="dcterms:modified">2020-01-01T00:00:00Z</meta>\n'
        '  </metadata>\n'
        f'  <manifest>{manifest}</manifest>\n'
        f'  <spine>{spine}</spine>\n'
        '</package>\n'
    )


def xhtml(body: str = "<p>Fixture pass 1.</p>", head: str = "") -> str:
    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" '
        'xml:lang="en" lang="en">\n'
        f'<head><title>{TITLE}</title>{head}</head>\n'
        f'<body><h1>{TITLE}</h1>{body}</body>\n'
        '</html>\n'
    )


def css() -> str:
    return "body { font-family: serif; }\np { text-indent: 1em; }\n"


def write_zip(path: Path, entries: list[tuple[str, bytes]], *, mimetype: str = MIMETYPE,
              stored_mimetype: bool = True, mimetype_first: bool = True) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(path, "w") as archive:
        def add(name: str, data: bytes, stored: bool = False) -> None:
            info = zipfile.ZipInfo(name, ZIP_TIME)
            info.compress_type = zipfile.ZIP_STORED if stored else zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            archive.writestr(info, data)

        if mimetype_first:
            add("mimetype", mimetype.encode(), stored=stored_mimetype)
        for name, data in entries:
            add(name, data)
        if not mimetype_first:
            add("mimetype", mimetype.encode(), stored=stored_mimetype)


def valid_entries(title: str = TITLE, body: str = "<p>Fixture pass 1.</p>", head: str = "",
                  manifest: str | None = None, spine: str | None = None,
                  opf_path: str = "OEBPS/content.opf", chapter_path: str = "OEBPS/Text/chapter.xhtml",
                  chapter_bytes: bytes | None = None) -> list[tuple[str, bytes]]:
    chapter = chapter_bytes if chapter_bytes is not None else xhtml(body, head).encode()
    return [
        ("META-INF/container.xml", CONTAINER.encode()),
        (opf_path, opf(manifest=manifest, spine=spine, title=title).encode()),
        (chapter_path, chapter),
        ("OEBPS/Styles/book.css", css().encode()),
    ]


def write_epub(path: Path, entries: list[tuple[str, bytes]], **kwargs) -> None:
    write_zip(path, entries, **kwargs)


def write_package(path: Path, entries: list[tuple[str, bytes]], *, mimetype: str | None = None) -> None:
    """Write a deterministic zip package, with an optional stored-first mimetype."""
    path.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(path, "w") as archive:
        def add(name: str, data: bytes, stored: bool = False) -> None:
            info = zipfile.ZipInfo(name, ZIP_TIME)
            info.compress_type = zipfile.ZIP_STORED if stored else zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            archive.writestr(info, data)

        if mimetype is not None:
            add("mimetype", mimetype.encode(), stored=True)
        for name, data in entries:
            add(name, data)


def fb2_bytes() -> bytes:
    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0" '
        'xmlns:l="http://www.w3.org/1999/xlink">\n'
        '  <description>\n'
        '    <title-info>\n'
        '      <genre>fiction</genre>\n'
        '      <author><first-name>Perigee</first-name><last-name>Tests</last-name></author>\n'
        '      <book-title>Format FB2 Fixture</book-title>\n'
        '      <lang>en</lang>\n'
        '    </title-info>\n'
        '    <document-info>\n'
        '      <author><nickname>perigee</nickname></author>\n'
        '      <date value="2020-01-01">2020-01-01</date>\n'
        '      <id>3370-format-fixture</id>\n'
        '      <version>1.0</version>\n'
        '    </document-info>\n'
        '  </description>\n'
        '  <body>\n'
        '    <title><p>Format FB2 Fixture</p></title>\n'
        '    <section><title><p>Chapter 1</p></title><p>Fixture FB2 text.</p></section>\n'
        '    <section><title><p>Chapter 2</p></title><p>Second FB2 section.</p></section>\n'
        '  </body>\n'
        '</FictionBook>\n'
    ).encode()


def html_bytes(title: str, body: str) -> bytes:
    return (
        '<!DOCTYPE html>\n'
        '<html lang="en">\n'
        '<head>\n'
        '  <meta charset="utf-8"/>\n'
        f'  <title>{title}</title>\n'
        '</head>\n'
        '<body>\n'
        f'  <h1>{title}</h1>\n'
        f'  {body}\n'
        '</body>\n'
        '</html>\n'
    ).encode()


def rtf_bytes() -> bytes:
    return (
        '{\\rtf1\\ansi\\deff0{\\fonttbl{\\f0\\fswiss Helvetica;}}\n'
        '{\\info{\\title Format RTF Fixture}}\n'
        '\\pard\\f0\\fs24 Fixture RTF text.\\par\n'
        '\\pard\\f0\\fs24 Second RTF paragraph.\\par\n'
        '}\n'
    ).encode()


def docx_entries() -> list[tuple[str, bytes]]:
    content_types = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n'
        '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">\n'
        '  <Default Extension="rels" '
        'ContentType="application/vnd.openxmlformats-package.relationships+xml"/>\n'
        '  <Default Extension="xml" ContentType="application/xml"/>\n'
        '  <Override PartName="/word/document.xml" '
        'ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>\n'
        '</Types>\n'
    )
    rels = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n'
        '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">\n'
        '  <Relationship Id="rId1" '
        'Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" '
        'Target="word/document.xml"/>\n'
        '</Relationships>\n'
    )
    document = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n'
        '<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">\n'
        '  <w:body><w:p><w:r><w:t>Fixture DOCX text.</w:t></w:r></w:p><w:sectPr/></w:body>\n'
        '</w:document>\n'
    )
    return [
        ("[Content_Types].xml", content_types.encode()),
        ("_rels/.rels", rels.encode()),
        ("word/document.xml", document.encode()),
    ]


def odt_entries() -> list[tuple[str, bytes]]:
    manifest = (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<manifest:manifest '
        'xmlns:manifest="urn:oasis:names:tc:opendocument:xmlns:manifest:1.0" manifest:version="1.3">\n'
        '  <manifest:file-entry manifest:full-path="/" manifest:version="1.3" '
        'manifest:media-type="application/vnd.oasis.opendocument.text"/>\n'
        '  <manifest:file-entry manifest:full-path="content.xml" manifest:media-type="text/xml"/>\n'
        '  <manifest:file-entry manifest:full-path="styles.xml" manifest:media-type="text/xml"/>\n'
        '  <manifest:file-entry manifest:full-path="meta.xml" manifest:media-type="text/xml"/>\n'
        '</manifest:manifest>\n'
    )
    content = (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<office:document-content '
        'xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" '
        'xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0" office:version="1.3">\n'
        '  <office:body><office:text><text:h text:outline-level="1">Format ODT Fixture</text:h>'
        '<text:p>Fixture ODT text.</text:p></office:text></office:body>\n'
        '</office:document-content>\n'
    )
    styles = (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<office:document-styles '
        'xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" office:version="1.3">\n'
        '  <office:styles/>\n'
        '</office:document-styles>\n'
    )
    meta = (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<office:document-meta '
        'xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" '
        'xmlns:dc="http://purl.org/dc/elements/1.1/" office:version="1.3">\n'
        '  <office:meta><dc:title>Format ODT Fixture</dc:title></office:meta>\n'
        '</office:document-meta>\n'
    )
    return [
        ("META-INF/manifest.xml", manifest.encode()),
        ("content.xml", content.encode()),
        ("styles.xml", styles.encode()),
        ("meta.xml", meta.encode()),
    ]


def build_representative(root: Path) -> None:
    directory = root / "representative"
    directory.mkdir(parents=True, exist_ok=True)
    write_epub(directory / "valid.epub", valid_entries())
    # A second valid EPUB with nested path, percent-encoded href and a second
    # chapter file. Exercises manifest resolution rather than only the flat
    # TestBook layout.
    nested_manifest = (
        '<item id="c1" href="Text/Chapter%201.xhtml" media-type="application/xhtml+xml"/>'
        '<item id="c2" href="Text/chapter2.xhtml" media-type="application/xhtml+xml"/>'
        '<item id="css" href="Styles/book.css" media-type="text/css"/>'
    )
    write_epub(
        directory / "nested.epub",
        valid_entries(
            title="Nested Fixture",
            manifest=nested_manifest,
            spine='<itemref idref="c1"/><itemref idref="c2"/>',
            chapter_path="OEBPS/Text/Chapter 1.xhtml",
            body="<p>Nested chapter one.</p>",
        ) + [("OEBPS/Text/chapter2.xhtml", xhtml("<p>Nested chapter two.</p>").encode())],
    )

    fb2 = fb2_bytes()
    (directory / "valid.fb2").write_bytes(fb2)
    write_package(
        directory / "valid.fb2.zip",
        [("format-fixture.fb2", fb2)],
    )
    (directory / "valid.txt").write_text(
        "Fixture plain text.\n\nSecond paragraph with punctuation, digits 337 and a final line.\n",
        encoding="utf-8",
    )
    (directory / "valid.html").write_bytes(
        html_bytes("Format HTML Fixture", "<p>Fixture HTML text.</p>")
    )
    (directory / "valid.htm").write_bytes(
        html_bytes("Format HTM Fixture", "<p>Fixture HTM text.</p>")
    )
    (directory / "valid.rtf").write_bytes(rtf_bytes())
    write_package(directory / "valid.docx", docx_entries())
    write_package(
        directory / "valid.odt",
        odt_entries(),
        mimetype="application/vnd.oasis.opendocument.text",
    )

    # Signature/header probes only: these are not valid books and real books in
    # these formats remain untested. They still exercise extension routing and
    # the trial's non-archive rejection path.
    probes: dict[str, bytes] = {
        "signature.fb3": b'<?xml version="1.0"?><fb3>Fixture FB3 signature probe.</fb3>',
        "signature.mobi": b"BOOKMOBI" + b"\x00" * 120 + b"Fixture MOBI signature probe",
        "signature.prc": b"TEXtREAd" + b"\x00" * 120 + b"Fixture PRC signature probe",
        "signature.pdb": b"TEXtREAd" + b"\x00" * 120 + b"Fixture PDB signature probe",
        "signature.doc": b"\xd0\xcf\x11\xe0\xa1\xb1\x1a\xe1" + b"\x00" * 120,
        "signature.chm": b"ITSF" + b"\x00" * 120 + b"Fixture CHM signature probe",
    }
    for name, data in probes.items():
        (directory / name).write_bytes(data)

    # Non-book controls: formatOf must reject these before opening them.
    (directory / "scan.pdf").write_bytes(b"%PDF-1.4\nFixture PDF\n")
    (directory / "cover.jpg").write_bytes(b"\xff\xd8\xff\xe0" + b"\x00" * 32)


def fidelity_png() -> bytes:
    def chunk(tag: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data))

    row = b"\x00" + bytes.fromhex("be452c") * 60 + bytes.fromhex("276ba8") * 60
    header = struct.pack(">IIBBBBB", 120, 60, 8, 2, 0, 0, 0)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header)
            + chunk(b"IDAT", zlib.compress(row * 60)) + chunk(b"IEND", b""))


def build_fidelity(root: Path) -> None:
    """Comparable EPUB and FB2 books; all references stay inside each book."""
    image = fidelity_png()
    text = "Синий берег. Café, coöperate, naïve."
    image_link = '<image l:href="#tile.png"/>'
    fb2 = f"""<?xml version="1.0" encoding="UTF-8"?>
<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0" xmlns:l="http://www.w3.org/1999/xlink">
 <description>
  <title-info><genre>sf</genre><author><first-name>Ada</first-name><last-name>Page</last-name></author>
   <book-title>The Paper Atlas</book-title><coverpage>{image_link}</coverpage><lang>en</lang></title-info>
  <document-info><author><nickname>Perigee</nickname></author>
   <date value="2020-01-01">2020-01-01</date><id>perigee-s1-atlas</id><version>1.0</version></document-info>
 </description>
 <body>
  <section id="harbour"><title><p>Harbour chapter</p></title>
   <p>{text} <strong>Bold compass</strong> and <emphasis>italic coast</emphasis>.</p>
   {image_link}
   <table><tr><th>Harbour</th><th>Depth</th></tr><tr><td>West</td><td>10 m</td></tr></table>
   <p><a l:href="#hill">Visit the hill</a>. <a l:href="#note1" type="note">[1]</a></p>
  </section>
  <section id="hill"><title><p>Hill chapter</p></title><p>Permanent hill marker.</p></section>
 </body>
 <body name="notes"><section id="note1"><title><p>1</p></title><p>Soundings at low tide.</p></section></body>
 <binary id="tile.png" content-type="image/png">{base64.b64encode(image).decode("ascii")}</binary>
</FictionBook>
""".encode()
    (root / "reference.fb2").write_bytes(fb2)
    write_package(root / "reference.fb2.zip", [("reference.fb2", fb2)])

    manifest = (
        '<item id="harbour" href="harbour.xhtml" media-type="application/xhtml+xml"/>'
        '<item id="hill" href="hill.xhtml" media-type="application/xhtml+xml"/>'
        '<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>'
        '<item id="tile" href="tile.png" media-type="image/png" properties="cover-image"/>'
    )
    spine = '<itemref idref="harbour"/><itemref idref="hill"/>'
    harbour = f"""<section id="harbour"><h2>Harbour chapter</h2>
        <p>{text} <strong>Bold compass</strong> and <em>italic coast</em>.</p>
        <img src="tile.png" alt="Red and blue atlas tile"/>
        <table><tr><th>Harbour</th><th>Depth</th></tr><tr><td>West</td><td>10 m</td></tr></table>
        <p><a href="hill.xhtml#hill">Visit the hill</a>. <a href="#note1" epub:type="noteref">[1]</a></p>
        <aside id="note1" epub:type="footnote"><p>Soundings at low tide.</p></aside>
        </section>"""
    hill = '<section id="hill"><h2>Hill chapter</h2><p>Permanent hill marker.</p></section>'
    nav = ('<nav epub:type="toc" id="toc"><ol><li><a href="harbour.xhtml#harbour">Harbour chapter</a></li>'
           '<li><a href="hill.xhtml#hill">Hill chapter</a></li></ol></nav>')
    for mode in ("reflowable", "fixed"):
        package = opf(manifest, spine, f"The Paper Atlas ({mode})").replace(
            "<dc:creator>Perigee Tests</dc:creator>", "<dc:creator>Ada Page</dc:creator>"
        )
        head = ""
        if mode == "fixed":
            package = package.replace(
                "</metadata>", '<meta property="rendition:layout">pre-paginated</meta></metadata>'
            )
            head = '<meta name="viewport" content="width=640,height=800"/><style>body{width:640px;height:800px}</style>'
        write_epub(root / f"{mode}.epub", [
            ("META-INF/container.xml", CONTAINER.encode()),
            ("OEBPS/content.opf", package.encode()),
            ("OEBPS/harbour.xhtml", xhtml(harbour, head).encode()),
            ("OEBPS/hill.xhtml", xhtml(hill, head).encode()),
            ("OEBPS/nav.xhtml", xhtml(nav).encode()),
            ("OEBPS/tile.png", image),
        ])


def replace_entry(entries: list[tuple[str, bytes]], name: str, data: bytes) -> list[tuple[str, bytes]]:
    return [(entry, data if entry == name else body) for entry, body in entries]


def build_hostile(root: Path) -> None:
    directory = root / "hostile"
    directory.mkdir(parents=True, exist_ok=True)
    two_rootfiles_container = (
        '<?xml version="1.0"?>\n'
        '<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">'
        '<rootfiles>'
        '<rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>'
        '<rootfile full-path="OEBPS/other.opf" media-type="application/oebps-package+xml"/>'
        '</rootfiles></container>'
    ).encode()
    cases: dict[str, list[tuple[str, bytes]]] = {
        "script-inline.epub": valid_entries(head="<script>alert(1)</script>"),
        "script-uppercase.epub": valid_entries(head="<SCRIPT>alert(1)</SCRIPT>"),
        "iframe.epub": valid_entries(body='<p>ok</p><iframe src="https://example.invalid/f"></iframe>'),
        "object-embed.epub": valid_entries(body='<p>ok</p><object data="x.swf"></object><embed src="x.swf"/>'),
        "event-handler.epub": valid_entries(body='<p onclick="alert(1)">ok</p>'),
        "javascript-url.epub": valid_entries(body='<p><a href="java&#x0A;script:alert(1)">ok</a></p>'),
        "entity-xxe.epub": [
            ("META-INF/container.xml", CONTAINER.encode()),
            ("OEBPS/content.opf", opf().encode()),
            ("OEBPS/Text/chapter.xhtml", (
                '<?xml version="1.0"?>\n'
                '<!DOCTYPE html [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>\n'
                '<html xmlns="http://www.w3.org/1999/xhtml"><body><p>&xxe;</p></body></html>'
            ).encode()),
            ("OEBPS/Styles/book.css", css().encode()),
        ],
        "remote-manifest.epub": valid_entries(
            manifest=(
                '<item id="c1" href="Text/chapter.xhtml" media-type="application/xhtml+xml"/>'
                '<item id="remote" href="https://example.invalid/r.xhtml" media-type="application/xhtml+xml"/>'
            ),
        ),
        "remote-resources-property.epub": valid_entries(
            manifest=(
                '<item id="c1" href="Text/chapter.xhtml" media-type="application/xhtml+xml" '
                'properties="remote-resources"/>'
            ),
        ),
        "scripted-property.epub": valid_entries(
            manifest=(
                '<item id="c1" href="Text/chapter.xhtml" media-type="application/xhtml+xml" '
                'properties="scripted"/>'
            ),
        ),
        "script-manifest.epub": valid_entries(
            manifest=(
                '<item id="c1" href="Text/chapter.xhtml" media-type="application/xhtml+xml"/>'
                '<item id="js" href="evil.js" media-type="application/javascript"/>'
            ),
            chapter_bytes=xhtml().encode(),
        ) + [("OEBPS/evil.js", b"alert(1)")],
        "script-file.epub": valid_entries() + [("OEBPS/extra.js", b"alert(1)")],
        "css-active.epub": replace_entry(
            valid_entries(),
            "OEBPS/Styles/book.css",
            b"p { background: url(javascript:alert(1)); }\n",
        ),
        "meta-refresh.epub": valid_entries(
            head='<meta http-equiv="refresh" content="0;url=https://example.invalid/"/>',
        ),
        "traversal-entry.epub": valid_entries() + [("../evil.xhtml", b"<p>evil</p>")],
        "duplicate-entry.epub": valid_entries() + [("OEBPS/Styles/book.css", b"p { color: red; }\n")],
        "wrong-mimetype.epub": valid_entries(),
        "bad-mimetype-order.epub": valid_entries(),
        "two-rootfiles.epub": replace_entry(
            valid_entries(),
            "META-INF/container.xml",
            two_rootfiles_container,
        ),
        "missing-resource.epub": valid_entries(
            manifest='<item id="missing" href="missing.xhtml" media-type="application/xhtml+xml"/>',
            spine='<itemref idref="missing"/>',
        ),
        "compression-ratio.epub": valid_entries() + [
            ("OEBPS/bomb.bin", b"\x00" * (1024 * 1024)),
        ],
    }
    for name, entries in cases.items():
        kwargs: dict[str, object] = {}
        if name == "wrong-mimetype.epub":
            kwargs["mimetype"] = "application/pdf+zip!"
        elif name == "bad-mimetype-order.epub":
            kwargs["mimetype_first"] = False
        elif name == "duplicate-entry.epub":
            # Write duplicate names by hand: zipfile writes both entries.
            path = directory / name
            with zipfile.ZipFile(path, "w") as archive:
                for entry_name, data in [
                    ("mimetype", MIMETYPE.encode()),
                    *entries,
                    ("OEBPS/Styles/book.css", b"p { color: blue; }\n"),
                ]:
                    info = zipfile.ZipInfo(entry_name, ZIP_TIME)
                    info.compress_type = (
                        zipfile.ZIP_STORED if entry_name == "mimetype" else zipfile.ZIP_DEFLATED
                    )
                    info.external_attr = 0o644 << 16
                    archive.writestr(info, data)
            continue
        write_epub(directory / name, entries, **kwargs)


def build_changed(root: Path) -> None:
    directory = root / "changed"
    directory.mkdir(parents=True, exist_ok=True)
    write_epub(directory / "changed.epub", valid_entries(title="Changed Fixture", body="<p>Fixture pass 2.</p>"))


def build_large(root: Path) -> None:
    directory = root / "size"
    directory.mkdir(parents=True, exist_ok=True)
    # Two deterministic stored padding entries under the 32 MiB per-entry cap,
    # together just over the 32 MiB trial copy cap but under the 64 MiB archive
    # and 128 MiB total-uncompressed archive caps.
    pattern = bytes(range(256))
    payload = (pattern * ((17 * 1024 * 1024) // len(pattern) + 1))[: 17 * 1024 * 1024]
    path = directory / "over-copy-limit.epub"
    with zipfile.ZipFile(path, "w") as archive:
        info = zipfile.ZipInfo("mimetype", ZIP_TIME)
        info.compress_type = zipfile.ZIP_STORED
        info.external_attr = 0o644 << 16
        archive.writestr(info, MIMETYPE)
        for name, data in valid_entries():
            info = zipfile.ZipInfo(name, ZIP_TIME)
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            archive.writestr(info, data)
        for name in ("OEBPS/padding-1.bin", "OEBPS/padding-2.bin"):
            info = zipfile.ZipInfo(name, ZIP_TIME)
            info.compress_type = zipfile.ZIP_STORED
            info.external_attr = 0o644 << 16
            archive.writestr(info, payload)


def digest(path: Path) -> str:
    value = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1 << 20), b""):
            value.update(chunk)
    return value.hexdigest()


NON_ARCHIVE_REJECT = ("reject", "unreadable-archive", "not a readable EPUB archive")

EXPECTATIONS: dict[str, tuple[str, str, str]] = {
    "representative/valid.epub": ("accept", "accepted", ""),
    "representative/nested.epub": ("accept", "accepted", ""),
    "representative/valid.fb2": NON_ARCHIVE_REJECT,
    "representative/valid.fb2.zip": ("reject", "mimetype", "mimetype is not the first entry"),
    "representative/valid.txt": NON_ARCHIVE_REJECT,
    "representative/valid.html": NON_ARCHIVE_REJECT,
    "representative/valid.htm": NON_ARCHIVE_REJECT,
    "representative/valid.rtf": NON_ARCHIVE_REJECT,
    "representative/valid.docx": ("reject", "mimetype", "mimetype is not the first entry"),
    "representative/valid.odt": ("reject", "mimetype", "mimetype entry is not stored as EPUB requires"),
    "representative/signature.fb3": NON_ARCHIVE_REJECT,
    "representative/signature.mobi": NON_ARCHIVE_REJECT,
    "representative/signature.prc": NON_ARCHIVE_REJECT,
    "representative/signature.pdb": NON_ARCHIVE_REJECT,
    "representative/signature.doc": NON_ARCHIVE_REJECT,
    "representative/signature.chm": NON_ARCHIVE_REJECT,
    "representative/scan.pdf": NON_ARCHIVE_REJECT,
    "representative/cover.jpg": NON_ARCHIVE_REJECT,
    "hostile/script-inline.epub": ("reject", "active-content", "active <script> element in OEBPS/Text/chapter.xhtml"),
    "hostile/script-uppercase.epub": ("reject", "active-content", "active <script> element in OEBPS/Text/chapter.xhtml"),
    "hostile/iframe.epub": ("reject", "active-content", "active <iframe> element in OEBPS/Text/chapter.xhtml"),
    "hostile/object-embed.epub": ("reject", "active-content", "active <embed> element in OEBPS/Text/chapter.xhtml"),
    "hostile/event-handler.epub": ("reject", "active-content", "event handler attribute in OEBPS/Text/chapter.xhtml"),
    "hostile/javascript-url.epub": ("reject", "active-content", "active URL in OEBPS/Text/chapter.xhtml"),
    "hostile/entity-xxe.epub": ("reject", "xml", "XML entity declarations are not allowed in OEBPS/Text/chapter.xhtml"),
    "hostile/remote-manifest.epub": ("reject", "unsafe-path", "external manifest resource"),
    "hostile/remote-resources-property.epub": ("reject", "active-content", "active or remote manifest item"),
    "hostile/scripted-property.epub": ("reject", "active-content", "active or remote manifest item"),
    "hostile/script-manifest.epub": ("reject", "script", "script resource in archive"),
    "hostile/script-file.epub": ("reject", "script", "script resource in archive"),
    "hostile/css-active.epub": ("reject", "active-content", "active style content"),
    "hostile/meta-refresh.epub": ("reject", "active-content", "meta refresh is not allowed in OEBPS/Text/chapter.xhtml"),
    "hostile/traversal-entry.epub": ("reject", "unsafe-path", "unsafe archive entry path"),
    "hostile/duplicate-entry.epub": ("reject", "archive-integrity", "duplicate archive entry"),
    "hostile/wrong-mimetype.epub": ("reject", "mimetype", "mimetype content is not application/epub+zip"),
    "hostile/bad-mimetype-order.epub": ("reject", "mimetype", "mimetype is not the first entry"),
    "hostile/two-rootfiles.epub": ("reject", "package-structure", "expected a single package document"),
    "hostile/missing-resource.epub": ("reject", "manifest", "manifest resource is missing"),
    "hostile/compression-ratio.epub": ("reject", "archive-bounds", "archive entry expands too far"),
    "changed/changed.epub": ("accept", "accepted", ""),
}

LARGE_EXPECTATION = ("size/over-copy-limit.epub", ("accept", "accepted", ""))


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--large", action="store_true", help="also build the >32 MiB archive")
    mode.add_argument("--fidelity", action="store_true", help="build only the matched EPUB and FB2 books")
    args = parser.parse_args()
    root: Path = args.output
    root.mkdir(parents=True, exist_ok=True)
    if any(root.iterdir()):
        parser.error("choose an empty fixture directory; existing files are never removed")

    if args.fidelity:
        build_fidelity(root)
        for path in sorted(root.iterdir()):
            print(f"{digest(path)}  {path.name}")
        return 0

    build_representative(root)
    build_hostile(root)
    build_changed(root)
    if args.large:
        build_large(root)

    fixture_paths = sorted(
        str(path.relative_to(root))
        for path in root.rglob("*")
        if path.is_file()
    )
    expected = dict(EXPECTATIONS)
    if args.large:
        name, value = LARGE_EXPECTATION
        expected[name] = value
    missing = sorted(set(expected) - set(fixture_paths))
    unexpected = sorted(set(fixture_paths) - set(expected))
    if missing or unexpected:
        print(f"fixture expectation mismatch: missing={missing} unexpected={unexpected}", file=sys.stderr)
        return 1

    manifest = {}
    for rel in fixture_paths:
        path = root / rel
        manifest[rel] = {
            "bytes": path.stat().st_size,
            "sha256": digest(path),
        }
    (root / "manifest.json").write_text(json.dumps(manifest, indent=2, sort_keys=True) + "\n")
    lines = ["path\texpect\tcategory\treason\tsha256"]
    for rel in sorted(expected):
        outcome, category, reason = expected[rel]
        lines.append(f"{rel}\t{outcome}\t{category}\t{reason}\t{manifest[rel]['sha256']}")
    (root / "expectations.tsv").write_text("\n".join(lines) + "\n")
    print(f"{len(manifest)} fixtures in {root}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
