#!/usr/bin/env python3
"""Build the deterministic public EPUB used by the locator replay.

The book is synthetic and contains no third-party text.  It has three XHTML
chapters with a nested ``div``, inline markup inside the first paragraph of
chapter one, a repeated sentence in two chapters (to exercise ambiguous
text-only fallback), and enough prose to paginate.  The same recipe is built
into ``TrialLocatorTest.kt`` so the Android instrumentation class does not
depend on a generated file being present on the device.

Usage: make_fixture.py OUTPUT_DIR
"""
from __future__ import annotations

import sys
import zipfile
from pathlib import Path

ZIP_DATE = (2026, 1, 1, 0, 0, 0)

MULTI_QUOTE = "emphasized words and a marked phrase"
SINGLE_QUOTE = "marked phrase"
REPEATED = "Repeated passage appears in two chapters."
CHAPTERS = 3
FILLER_PARAGRAPHS = 20


def paragraph(chapter: int, number: int) -> str:
    return (
        f"<p>Chapter {chapter}, paragraph {number}. "
        + "The quick brown fox jumps over the lazy dog while the engine lays out this line. " * 2
        + "</p>"
    )


def chapter_body(chapter: int) -> str:
    if chapter == 1:
        lead = (
            f'<p id="first">First paragraph has <em>emphasized words</em> and a '
            f'<span class="mark">marked phrase</span> plus tail text for quotes.</p>\n'
            f'<p id="repeat-a">{REPEATED}</p>'
        )
    elif chapter == 2:
        lead = (
            f'<p id="repeat-b">{REPEATED}</p>\n'
            '<p id="bold">Second chapter opens with a distinct passage and '
            '<b>bold words</b> inside.</p>'
        )
    else:
        lead = ""
    filler = "\n".join(paragraph(chapter, n) for n in range(1, FILLER_PARAGRAPHS + 1))
    tail = '\n<p id="last">Final paragraph closes the replay book.</p>' if chapter == 3 else ""
    parts = [f'<h1 id="ch{chapter}">Chapter {"One Two Three".split()[chapter - 1]}</h1>']
    if lead:
        parts.append(lead)
    parts.append(filler + tail)
    return "\n".join(parts)


def build(path: Path) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(path, "w") as archive:
        def add(name: str, text: str, stored: bool = False) -> None:
            info = zipfile.ZipInfo(name, ZIP_DATE)
            info.compress_type = zipfile.ZIP_STORED if stored else zipfile.ZIP_DEFLATED
            archive.writestr(info, text.encode("utf-8"))

        add("mimetype", "application/epub+zip", stored=True)
        add(
            "META-INF/container.xml",
            '<?xml version="1.0"?>\n'
            '<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">'
            '<rootfiles><rootfile full-path="OEBPS/content.opf" '
            'media-type="application/oebps-package+xml"/></rootfiles></container>',
        )
        items = "\n".join(
            f'<item id="c{i}" href="c{i}.xhtml" media-type="application/xhtml+xml"/>'
            for i in range(1, CHAPTERS + 1)
        )
        spine = "\n".join(f'<itemref idref="c{i}"/>' for i in range(1, CHAPTERS + 1))
        add(
            "OEBPS/content.opf",
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<package xmlns="http://www.idpf.org/2007/opf" version="2.0" unique-identifier="id">\n'
            '<metadata xmlns:dc="http://purl.org/dc/elements/1.1/">'
            '<dc:title>Locator Replay</dc:title><dc:creator>Perigee Test</dc:creator>'
            '<dc:language>en</dc:language><dc:identifier id="id">perigee-locator-replay</dc:identifier>'
            f'</metadata>\n<manifest>\n{items}\n</manifest>\n<spine>\n{spine}\n</spine></package>',
        )
        for chapter in range(1, CHAPTERS + 1):
            body = chapter_body(chapter)
            add(
                f"OEBPS/c{chapter}.xhtml",
                '<?xml version="1.0" encoding="UTF-8"?>\n'
                f'<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Chapter {chapter}</title>'
                f'</head><body><div class="chapter">\n{body}\n</div></body></html>',
            )


def main() -> None:
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    output = Path(sys.argv[1]) / "locators.epub"
    build(output)
    print(f"fixture: {output} ({output.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
