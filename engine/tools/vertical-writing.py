#!/usr/bin/env python3
"""Compare writing modes with identical text and an explicitly selected face in crengine."""

import argparse
import hashlib
from pathlib import Path
import subprocess
from urllib.parse import quote, unquote, urlsplit
from xml.sax.saxutils import escape
import zipfile

ROOT = Path(__file__).resolve().parents[2]
MODES = ("horizontal-tb", "vertical-rl", "vertical-lr")
SAMPLES = (
    ("zh-Hans", "Noto Sans SC", "春天来了，河边的柳树长出了新叶。夜里下雨，清早山间起了雾。"),
    ("zh-Hant", "Noto Sans TC", "春天來了，河邊的柳樹長出了新葉。夜裏下雨，清早山間起了霧。"),
    ("ja", "Noto Sans JP", "春になり、川辺の柳に新しい葉が出ました。朝には山に霧がかかりました。"),
    ("ko", "Noto Sans KR", "봄이 오고 강가의 버드나무에서 새잎이 돋았다. 아침에는 산에 안개가 꼈다."),
    ("mn-Mong", "Noto Sans Mongolian", "ᠮᠣᠩᠭᠣᠯ ᠪᠢᠴᠢᠭ ᠪᠣᠯ ᠮᠠᠨ ᠤ ᠰᠣᠶᠣᠯ ᠤᠨ ᠨᠢᠭᠡ ᠬᠡᠰᠡᠭ ᠶᠤᠮ᠃"),
)
CONTAINER = '<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>'


def epub(path, lang, body, css, progression):
    book = f'''<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
<metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">urn:example:perigee:writing-mode</dc:identifier><dc:title>Writing mode sample</dc:title><dc:language>{lang}</dc:language><meta property="dcterms:modified">2026-01-01T00:00:00Z</meta></metadata>
<manifest><item id="content" href="content.xhtml" media-type="application/xhtml+xml"/><item id="css" href="book.css" media-type="text/css"/><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/></manifest>
<spine page-progression-direction="{progression}"><itemref idref="content"/></spine></package>'''
    xhtml = f'''<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" lang="{lang}" xml:lang="{lang}"><head><title>Writing mode sample</title>'''
    with zipfile.ZipFile(path, "w") as out:
        out.writestr("mimetype", "application/epub+zip")
        out.writestr("META-INF/container.xml", CONTAINER)
        out.writestr("book.opf", book)
        out.writestr("book.css", css)
        out.writestr("content.xhtml", xhtml + '<link rel="stylesheet" href="book.css"/></head><body>' + body + '</body></html>')
        out.writestr("nav.xhtml", xhtml + '</head><body><nav epub:type="toc"><ol><li><a href="content.xhtml">Sample</a></li></ol></nav></body></html>')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("gaps", type=Path)
    parser.add_argument("font_dir", type=Path, help="directory with the five catalog fonts under their upstream file names")
    parser.add_argument("output", type=Path, help="new directory for EPUBs, page images, and browser reference")
    args = parser.parse_args()
    catalog = {row.split("\t")[0]: row.split("\t")[1:] for row in (ROOT / "app/src/main/assets/font-catalog.tsv").read_text().splitlines()}
    output = args.output.absolute()
    output.mkdir()
    print("language\tcase\tpages\tsha256\tmatches_horizontal")
    html = ['<!doctype html><meta charset="utf-8"><title>Vertical EPUB samples</title><style>main{display:flex;gap:16px;overflow:auto}section{width:280px;height:290px;border:1px solid;padding:8px;font-size:23px;line-height:1.5} .digits{text-combine-upright:all}</style>']
    data = ROOT / "third_party/crengine/cr3gui/data"
    for lang, face, passage in SAMPLES:
        size, fingerprint, url = catalog[face]
        file = args.font_dir.resolve() / unquote(Path(urlsplit(url).path).name)
        size = int(size)
        with file.open("rb") as source:
            font = source.read(size + 1)
        if size != len(font) or fingerprint != hashlib.sha256(font).hexdigest():
            raise ValueError(f"Unexpected font bytes: {file.name}")
        ruby = "<ruby>漢字<rt>かんじ</rt></ruby>" if lang == "ja" else ""
        paragraph = f'<p>{escape(passage)}{ruby} ABC <span class="digits">12</span></p>'
        font_path = output / "fonts" / file.name
        font_path.parent.mkdir(exist_ok=True)
        font_path.write_bytes(font)
        html.append(f'<style>@font-face{{font-family:"{face}";src:url("fonts/{quote(file.name)}")}}</style>')
        html.append(f'<h2 lang="{lang}">{lang}</h2><main lang="{lang}" style=\'font-family:"{face}",sans-serif\'>')
        for mode in MODES:
            html.append(f'<div>{mode}<section style="writing-mode:{mode}">{paragraph}</section></div>')
        html.append("</main>")
        baseline = None
        for mode, progression, scale in [(mode, "ltr", 100) for mode in MODES] + [(MODES[0], "rtl", 100), (MODES[0], "ltr", 150)]:
            case = "rtl-spine" if progression == "rtl" else "css-control" if scale != 100 else mode
            out = output / lang / case
            out.mkdir(parents=True)
            css = f"html, body, p {{ writing-mode: {mode}; }} p {{ font-size: {scale}%; }} .digits {{ text-combine-upright: all; }}"
            book = out / "sample.epub"
            epub(book, lang, paragraph * 12, css, progression)
            with (out / "render.log").open("w") as log:
                subprocess.run([str(args.gaps.resolve()), "--book", str(book), "--font", f"{face}={file}", "--face", face,
                                "--data", str(data), "--css", "epub.css", "--size-px", "28", "--width-px", "420",
                                "--height-px", "600", "--hyphenation", "on", "--repair", "on", "--png", str(out),
                                "--text", "pages.txt", "--out", "gaps.csv"], cwd=out, stdout=log, stderr=subprocess.STDOUT, check=True)
            rasters = sorted(out.glob("*.pgm"), key=lambda p: int(p.name.split("-")[1][1:]))
            assert rasters and passage[:3] in (out / "pages.txt").read_text(), lang
            digest = hashlib.sha256(b"".join(page.read_bytes() for page in rasters)).hexdigest()
            if baseline is None:
                baseline = digest
            if case == "css-control":
                assert digest != baseline, f"Linked stylesheet had no effect for {lang}"
            print(lang, case, len(rasters), digest, digest == baseline, sep="\t")
    (output / "browser.html").write_text("\n".join(html), encoding="utf-8")


if __name__ == "__main__":
    main()
