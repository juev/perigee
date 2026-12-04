#!/usr/bin/env python3
"""Generate paired horizontal/vertical EPUBs for the #260 phone experiments."""

import argparse
import hashlib
import io
from pathlib import Path
import xml.etree.ElementTree as ET
import zipfile
from xml.sax.saxutils import escape

ROOT = Path(__file__).resolve().parents[2]
HAN = "骨直令雨曜雪海青高角述返冷言読國国，春天来了（春雨）。"
MONG = "ᠮᠣᠩᠭᠣᠯ ᠪᠢᠴᠢᠭ ᠪᠣᠯ ᠮᠠᠨ ᠤ ᠰᠣᠶᠣᠯ ᠤᠨ ᠨᠢᠭᠡ ᠬᠡᠰᠡᠭ ᠶᠤᠮ᠃"
KO = "봄이 오고 강가의 버드나무에서 새잎이 돋았다. 아침에는 산에 안개가 꼈다."
FIND = "FIND260"


def make_book(folder, name, lang, mode="horizontal-tb", progression="ltr", text=HAN, embedded=None):
    ns = 'xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"'
    nav = '<nav epub:type="toc"><ol><li><a href="one.xhtml">Chapter one</a></li><li><a href="two.xhtml">Chapter two</a></li></ol></nav>'
    font_item = '<item id="font" href="book.ttf" media-type="font/ttf"/>' if embedded else ''
    css = f'html, body {{ writing-mode: {mode}; }} .digits {{ text-combine-upright: all; }}'
    if embedded:
        css += '@font-face { font-family: "Probe Embedded"; src: url(book.ttf); } p { font-family: "Probe Embedded"; }'
    opf = f'''<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
<metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="uid">urn:example:perigee:{name}</dc:identifier><dc:title>{name}</dc:title><dc:language>{lang}</dc:language><meta property="dcterms:modified">2000-01-01T00:00:00Z</meta></metadata>
<manifest><item id="one" href="one.xhtml" media-type="application/xhtml+xml"/><item id="two" href="two.xhtml" media-type="application/xhtml+xml"/><item id="style" href="book.css" media-type="text/css"/><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>{font_item}</manifest>
<spine page-progression-direction="{progression}"><itemref idref="one"/><itemref idref="two"/></spine></package>'''
    def page(body):
        return f'<html {ns} lang="{lang}" xml:lang="{lang}"><head><title>{name}</title><link rel="stylesheet" type="text/css" href="book.css"/></head><body>{body}</body></html>'
    ruby = '<ruby>漢字<rt>かんじ</rt></ruby>' if lang == 'ja' else ''
    para = f'<p>{escape(text)}{ruby} ABC <span class="digits">12</span></p>'
    with zipfile.ZipFile(folder / f"{name}.epub", "x") as book:
        book.writestr(zipfile.ZipInfo("mimetype"), "application/epub+zip")
        entries = {
            "META-INF/container.xml": '<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>',
            "book.opf": opf,
            "book.css": css,
            "nav.xhtml": page(nav),
            "one.xhtml": page('<h1>1</h1>' + para + '<p><a href="two.xhtml#target">Go to chapter two</a></p>' + para * 16),
            "two.xhtml": page(f'<h1 id="target">2 — {FIND}</h1>' + para * 17),
        }
        for path, contents in entries.items():
            if path.endswith((".opf", ".xml", ".xhtml")):
                ET.fromstring(contents)
            book.writestr(zipfile.ZipInfo(path), contents, compress_type=zipfile.ZIP_DEFLATED)
        if embedded:
            book.writestr(zipfile.ZipInfo("book.ttf"), embedded, compress_type=zipfile.ZIP_DEFLATED)
            book.writestr(zipfile.ZipInfo("OFL.txt"), (ROOT / "licenses/Noto Sans CJK.txt").read_bytes())


def embedded_font(path):
    from fontTools import subset
    from fontTools.ttLib import TTFont

    _, size, digest, _ = next(row.split("\t") for row in (ROOT / "app/src/main/assets/font-catalog.tsv").read_text().splitlines()
                               if row.startswith("Noto Sans JP\t"))
    with path.open("rb") as inp:
        data = inp.read(int(size) + 1)
    if len(data) != int(size) or hashlib.sha256(data).hexdigest() != digest:
        raise ValueError("Japan font does not match the pinned catalog file")
    with TTFont(io.BytesIO(data)) as font:
        options = subset.Options()
        options.name_IDs = [0, 1, 2, 3, 4, 5, 6, 13, 14]
        cut = subset.Subsetter(options=options)
        cut.populate(text=HAN + "漢字かんじ ABC 12")
        cut.subset(font)
        for entry in font['name'].names:
            if entry.nameID in (1, 3, 4, 6):
                entry.string = "PerigeeProbeEmbedded"
        assert set(map(ord, HAN)) <= set(font.getBestCmap())
        out = io.BytesIO()
        font.save(out)
        return out.getvalue()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("out", type=Path)
    parser.add_argument("jp_font", type=Path, help="pinned NotoSansJP[wght].ttf from the catalog")
    args = parser.parse_args()
    embedded = embedded_font(args.jp_font)
    args.out.mkdir()
    for lang in ("zh-Hans", "zh-Hant", "ja"):
        make_book(args.out, f"260-horizontal-{lang}", lang)
    make_book(args.out, "260-horizontal-embedded", "ja", embedded=embedded)
    make_book(args.out, "260-horizontal-rtl-spine", "zh-Hant", progression="rtl")
    make_book(args.out, "260-vertical-rl-zh-Hant", "zh-Hant", "vertical-rl", "rtl")
    make_book(args.out, "260-vertical-rl-ja", "ja", "vertical-rl", "rtl")
    make_book(args.out, "260-vertical-rl-ko", "ko", "vertical-rl", "rtl", KO)
    make_book(args.out, "260-vertical-lr-mn", "mn-Mong", "vertical-lr", "ltr", MONG)


if __name__ == "__main__":
    main()
