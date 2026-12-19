from html import escape
from pathlib import Path
from xml.etree import ElementTree as ET
from zipfile import ZipFile

paras = Path("sample.txt").read_text().strip().splitlines()[-3:]
assert paras[0].startswith("На рассвете")
paras.append(
    "Путешественники остановились возле полуразрушенной обсерватории. Непредсказуемость погоды и продолжительность путешествия совершенно обескуражили проводника."
)
text = paras * 5
cases = [
    ("pt", "PT Serif", "pt.ttf", 24, 36, text),
    ("lit", "Literata", "lit.ttf", 24, 36, text),
    ("dys", "OpenDyslexic", "dys.otf", 24, 36, text),
    ("large", "PT Serif", "pt.ttf", 40, 60, text),
    ("long", "PT Serif", "pt.ttf", 24, 36, paras * 200),
    ("note", "PT Serif", "pt.ttf", 24, 36, paras),
]
outputs = [Path(key + ext) for key, *_ in cases for ext in (".txt", ".epub")]
for path in [*outputs, Path("pt.fb2")]:
    if path.exists() or path.is_symlink():
        raise FileExistsError(path)

for key, family, font, size, pitch, ps in cases:
    Path(key + ".txt").write_text("\n".join(ps))
    markup = "".join("<p>" + escape(p) + "</p>" for p in ps)
    if key == "note":
        markup = (
            markup.replace("ветер", '<span style="color:#cc0000">ветер</span>').replace(
                "стих.", 'стих.<a href="#n" role="doc-noteref">1</a>'
            )
            + '<aside role="doc-footnote" id="n"><p>Маркер сноски.</p></aside>'
        )
    css = (
        """@font-face{font-family:"PT Serif";src:url(FONT)}html,body,p{padding:0;margin:0;text-indent:0;font-family:"PT Serif";font-size:24px;line-height:32px;text-align:justify;hyphens:auto;color:black;background:white}""".replace(
            "FONT", font
        )
        .replace("PT Serif", family)
        .replace("24px", str(size) + "px")
        .replace("32px", str(pitch) + "px")
    )
    with ZipFile(key + ".epub", "w") as z:
        z.writestr("mimetype", "application/epub+zip")
        z.writestr(
            "META-INF/container.xml",
            '<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>',
        )
        z.writestr(
            "book.opf",
            '''<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">perigee-ru</dc:identifier><dc:language>ru</dc:language><dc:title>У реки</dc:title><meta property="dcterms:modified">2026-12-19T00:00:00Z</meta></metadata><manifest><item id="c" href="page.xhtml" media-type="application/xhtml+xml"/><item id="f" href="'''
            + font
            + """" media-type="font/"""
            + font[-3:]
            + """"/><item id="n" href="nav.xhtml" properties="nav" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c"/></spine></package>""",
        )
        z.writestr(
            "nav.xhtml",
            '<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Оглавление</title></head><body><nav epub:type="toc"><ol><li><a href="page.xhtml">У реки</a></li></ol></nav></body></html>',
        )
        z.write(font)
        z.writestr(
            "page.xhtml",
            f'<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="ru" lang="ru"><head><title>У реки</title><style>{css}</style></head><body>'
            + markup
            + "</body></html>",
        )
    with ZipFile(key + ".epub") as z:
        assert z.testzip() is None and z.read(font) == Path(font).read_bytes()
        assert f"url({font})".encode() in z.read("page.xhtml") and font in z.namelist()
        for n in ["META-INF/container.xml", "book.opf", "nav.xhtml", "page.xhtml"]:
            root = ET.fromstring(z.read(n))
        if key != "note":
            assert [p.text for p in root.iter("{http://www.w3.org/1999/xhtml}p")] == ps
        print(key, len(ps), sum(map(len, ps)))
Path("pt.fb2").write_text(
    '<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0"><description><title-info><genre>prose</genre><author><nickname>Test</nickname></author><book-title>У реки</book-title><lang>ru</lang></title-info></description><body><section>'
    + "".join("<p>" + escape(p) + "</p>" for p in text)
    + "</section></body></FictionBook>"
)
