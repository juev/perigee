#!/usr/bin/env python3
"""Desktop browser test for the Perigee foliate-js stage-1 reader assets.

Run after (or with) tools/foliate/fetch.py:

    python3 tools/foliate/fetch.py
    uv run --with playwright==1.66.0 python tools/foliate/test_reader.py

Environment:
    CHROME  optional path to a Chrome/Chromium binary

The host is emulated with Playwright request interception at
https://trial.invalid/: index.html and the fetched vendor assets are served
from app/src/foliate/assets, /book.epub from the generated public fixtures and
/fonts/literata and /fonts/ptserif from the repository's bundled fonts.  This is
desktop Chromium, not Android WebView, Java, process death or hardware
accessibility.
"""

from __future__ import annotations

import html
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
ASSETS = ROOT / "app/src/foliate/assets"
VENDOR = ASSETS / "vendor"
FONT = ROOT / "engine/src/main/assets/crengine/fonts/Literata-Variable.ttf"
FONT_PT = ROOT / "engine/src/main/assets/crengine/fonts/PTSerif-Regular.ttf"
FONTS = {
    "fonts/literata": FONT,
    "fonts/ptserif": FONT_PT,
}
ORIGIN = "https://trial.invalid/"
MIME = {
    ".html": "text/html",
    ".js": "text/javascript",
    ".css": "text/css",
}

BASE_SETTINGS = {
    "font": "",
    "size": 18,
    "fg": "#222222",
    "bg": "#ffffff",
    "indent": 1.2,
    "line": 1.5,
    "margin": 16,
    "align": "justify",
    "hyphenate": True,
    "spread": False,
    "css": "",
}

CHANGED_SETTINGS = {
    "font": "/fonts/literata",
    "size": 26,
    "fg": "#f0e0c0",
    "bg": "#112233",
    "indent": 2,
    "line": 1.8,
    "spacing": 0.5,
    "margin": 32,
    "align": "left",
    "hyphenate": False,
    "spread": True,
    "css": "p { text-indent: 0; } h1 { letter-spacing: 2px; }",
}

STATE_KEYS = {"ready", "error", "cfi", "title", "toc", "fraction", "menu"}


def ensure_vendor() -> None:
    check = subprocess.run(
        [sys.executable, str(HERE / "fetch.py"), "--check"],
        capture_output=True,
        text=True,
    )
    if check.returncode != 0:
        details = (check.stderr or check.stdout or "").strip()
        raise SystemExit(
            "vendored Foliate assets are missing or changed; update them explicitly "
            "with tools/foliate/fetch.py: " + details
        )


def make_fixtures(out: Path) -> None:
    subprocess.run(
        [sys.executable, str(HERE / "make_fixtures.py"), str(out)],
        check=True,
        stdout=subprocess.DEVNULL,
    )


def make_fidelity_fixtures(out: Path) -> None:
    generator = ROOT / "docs/research/integrated-foliate/formats/make_fixtures.py"
    subprocess.run(
        [sys.executable, str(generator), str(out), "--fidelity"],
        check=True,
        stdout=subprocess.DEVNULL,
    )


FIXED_MARKERS = [
    "First section marker",
    "Left leaf marker",
    "Right leaf marker",
    "Last section marker",
]


def write_fixed_epub(path: Path, files: dict[str, bytes], opf: str,
                     container: bytes | None = None) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    if container is None:
        container = (
            '<?xml version="1.0"?>\n'
            '<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">'
            '<rootfiles><rootfile full-path="OEBPS/content.opf" '
            'media-type="application/oebps-package+xml"/></rootfiles></container>\n'
        ).encode()
    entries = {
        "META-INF/container.xml": container,
        "OEBPS/content.opf": opf.encode(),
        **files,
    }
    with zipfile.ZipFile(path, "w") as archive:
        info = zipfile.ZipInfo("mimetype", SPACING_ZIP_TIME)
        info.compress_type = zipfile.ZIP_STORED
        archive.writestr(info, b"application/epub+zip")
        for name, data in entries.items():
            info = zipfile.ZipInfo(name, SPACING_ZIP_TIME)
            info.compress_type = zipfile.ZIP_DEFLATED
            archive.writestr(info, data)


def fixed_opf(title: str, manifest: str, spine: str, extra_meta: str = "") -> str:
    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">\n'
        '  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">\n'
        f'    <dc:identifier id="id">urn:uuid:{html.escape(title)}</dc:identifier>\n'
        f'    <dc:title>{html.escape(title)}</dc:title>\n'
        '    <dc:creator>Perigee Tests</dc:creator>\n'
        '    <dc:language>en</dc:language>\n'
        '    <meta property="dcterms:modified">2020-01-01T00:00:00Z</meta>\n'
        '    <meta property="rendition:layout">pre-paginated</meta>\n'
        f'{extra_meta}'
        '  </metadata>\n'
        f'  <manifest>{manifest}</manifest>\n'
        f'  <spine>{spine}</spine>\n'
        '</package>\n'
    )


def make_fixed_xhtml_fixture(out: Path, name: str, *, viewport: str,
                             sections: list[tuple[str, str, str]],
                             title: str = "Fixed Sizing Fixture") -> Path:
    manifest_items = []
    spine_items = []
    nav_items = []
    files: dict[str, bytes] = {}
    for item_id, href, body in sections:
        manifest_items.append(
            f'<item id="{item_id}" href="{href}" media-type="application/xhtml+xml"/>'
        )
        spine_items.append(f'<itemref idref="{item_id}"/>')
        nav_items.append(f'<li><a href="{href}">{html.escape(item_id)}</a></li>')
        head = (
            f'<meta name="viewport" content="{html.escape(viewport, quote=True)}"/>'
            '<style>html,body{margin:0;padding:0}'
            'body{width:640px;height:800px}h2{margin:0;font-size:32px}</style>'
        )
        files[f"OEBPS/{href}"] = (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en" lang="en">\n'
            f'<head><title>{html.escape(title)}</title>{head}</head>\n'
            f'<body>{body}</body>\n'
            '</html>\n'
        ).encode()
    manifest_items.append(
        '<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>'
    )
    nav = (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<html xmlns="http://www.w3.org/1999/xhtml" '
        'xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en">\n'
        f'<head><title>{html.escape(title)}</title></head>'
        '<body><nav epub:type="toc"><ol>'
        + "".join(nav_items) + '</ol></nav></body></html>\n'
    )
    files["OEBPS/nav.xhtml"] = nav.encode()
    path = out / name
    write_fixed_epub(path, files, fixed_opf(
        title, "".join(manifest_items), "".join(spine_items)
    ))
    return path


def make_fixed_spreads_fixture(out: Path) -> Path:
    sections = [
        ("s0", "s0.xhtml",
         '<h2>First section marker</h2>'
         '<p><a id="to-left" href="s1.xhtml">To left leaf</a></p>'),
        ("s1", "s1.xhtml",
         '<h2>Left leaf marker</h2>'
         '<p><a id="to-right" href="s2.xhtml#target">To right leaf</a></p>'
         '<p><a id="to-first" href="s0.xhtml">To first section</a></p>'
         '<p><a id="to-last" href="s3.xhtml">To last section</a></p>'),
        ("s2", "s2.xhtml",
         '<h2>Right leaf marker</h2>'
         '<p id="target"><a id="to-left" href="s1.xhtml">Back to left leaf</a></p>'),
        ("s3", "s3.xhtml",
         '<h2>Last section marker</h2>'
         '<p><a id="to-left" href="s1.xhtml">Back to left leaf</a></p>'),
    ]
    return make_fixed_xhtml_fixture(
        out, "spreads.epub", viewport="width=640,height=800",
        sections=sections, title="Fixed Spread Fixture"
    )


def make_fixed_svg_fixture(out: Path, name: str, *, viewbox: str,
                           title: str = "Fixed SVG Fixture") -> Path:
    svg = (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<svg xmlns="http://www.w3.org/2000/svg" '
        f'viewBox="{html.escape(viewbox, quote=True)}" width="640" height="800">'
        '<rect width="640" height="800" fill="#eef"/>'
        '<text x="20" y="80" font-size="32">SVG fixed page</text>'
        '</svg>\n'
    ).encode()
    nav = (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<html xmlns="http://www.w3.org/1999/xhtml" '
        'xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en">\n'
        f'<head><title>{html.escape(title)}</title></head>'
        '<body><nav epub:type="toc"><ol>'
        '<li><a href="page.svg">SVG page</a></li>'
        '</ol></nav></body></html>\n'
    ).encode()
    manifest = (
        '<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>'
        '<item id="page" href="page.svg" media-type="image/svg+xml"/>'
    )
    files = {"OEBPS/nav.xhtml": nav, "OEBPS/page.svg": svg}
    path = out / name
    write_fixed_epub(path, files, fixed_opf(
        title, manifest, '<itemref idref="page"/>'
    ))
    return path


def make_fixed_page_fixture(out: Path, name: str, sections: list[tuple[str, str, str | None, str]],
                            *, title: str = "Fixed Properties Fixture",
                            global_spread: str | None = None) -> Path:
    manifest_items = []
    spine_items = []
    nav_items = []
    files: dict[str, bytes] = {}
    for item_id, href, properties, body in sections:
        manifest_items.append(
            f'<item id="{item_id}" href="{href}" media-type="application/xhtml+xml"/>'
        )
        prop_attr = f' properties="{html.escape(properties, quote=True)}"' if properties else ""
        spine_items.append(f'<itemref idref="{item_id}"{prop_attr}/>')
        nav_items.append(f'<li><a href="{href}">{html.escape(item_id)}</a></li>')
        head = (
            '<meta name="viewport" content="width=640,height=800"/>'
            '<style>html,body{margin:0;padding:0}'
            'body{width:640px;height:800px}h2{margin:0;font-size:32px}</style>'
        )
        files[f"OEBPS/{href}"] = (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en" lang="en">\n'
            f'<head><title>{html.escape(title)}</title>{head}</head>\n'
            f'<body>{body}</body>\n'
            '</html>\n'
        ).encode()
    manifest_items.append(
        '<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>'
    )
    nav = (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<html xmlns="http://www.w3.org/1999/xhtml" '
        'xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en">\n'
        f'<head><title>{html.escape(title)}</title></head>'
        '<body><nav epub:type="toc"><ol>'
        + "".join(nav_items) + '</ol></nav></body></html>\n'
    )
    files["OEBPS/nav.xhtml"] = nav.encode()
    path = out / name
    extra_meta = (f'    <meta property="rendition:spread">{global_spread}</meta>\n'
                  if global_spread else "")
    write_fixed_epub(path, files, fixed_opf(
        title, "".join(manifest_items), "".join(spine_items), extra_meta
    ))
    return path


def make_fixed_centers_fixture(out: Path) -> Path:
    sections = [
        ("s0", "s0.xhtml", "rendition:page-spread-center", "<h2>Center zero marker</h2>"),
        ("s1", "s1.xhtml", "rendition:page-spread-center", "<h2>Center one marker</h2>"),
        ("s2", "s2.xhtml", "page-spread-left", "<h2>Left leaf marker</h2>"),
        ("s3", "s3.xhtml", "page-spread-right", "<h2>Right leaf marker</h2>"),
        ("s4", "s4.xhtml", "rendition:page-spread-center", "<h2>Center four marker</h2>"),
        ("s5", "s5.xhtml", "page-spread-left", "<h2>Left five marker</h2>"),
    ]
    return make_fixed_page_fixture(
        out, "centers.epub", sections, title="Fixed Centers Fixture"
    )


def write_reflow_opf(title: str, manifest: str, spine: str) -> str:
    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">\n'
        '  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">\n'
        f'    <dc:identifier id="id">urn:uuid:{html.escape(title)}</dc:identifier>\n'
        f'    <dc:title>{html.escape(title)}</dc:title>\n'
        '    <dc:creator>Perigee Tests</dc:creator>\n'
        '    <dc:language>en</dc:language>\n'
        '    <meta property="dcterms:modified">2020-01-01T00:00:00Z</meta>\n'
        '  </metadata>\n'
        f'  <manifest>{manifest}</manifest>\n'
        f'  <spine>{spine}</spine>\n'
        '</package>\n'
    )


def make_repeated_spine_fixture(out: Path) -> Path:
    fixed_head = (
        '<meta name="viewport" content="width=640,height=800"/>'
        '<style>html,body{margin:0;padding:0}'
        'body{width:640px;height:800px}h2{margin:0;font-size:32px}</style>'
    )
    files = {
        "OEBPS/a.xhtml": (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en" lang="en">\n'
            f'<head><title>Repeated A</title>{fixed_head}</head>'
            '<body><h2>Repeated A marker</h2></body></html>\n'
        ).encode(),
        "OEBPS/b.xhtml": (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en" lang="en">\n'
            f'<head><title>Middle B</title>{fixed_head}</head>'
            '<body><h2>Middle B marker</h2></body></html>\n'
        ).encode(),
        "OEBPS/nav.xhtml": (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" '
            'xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en">\n'
            '<head><title>Repeated Spine</title></head>'
            '<body><nav epub:type="toc"><ol>'
            '<li><a href="a.xhtml">Repeated A</a></li>'
            '<li><a href="b.xhtml">Middle B</a></li>'
            '</ol></nav></body></html>\n'
        ).encode(),
    }
    manifest = (
        '<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>'
        '<item id="a" href="a.xhtml" media-type="application/xhtml+xml"/>'
        '<item id="b" href="b.xhtml" media-type="application/xhtml+xml"/>'
    )
    spine = (
        '<itemref id="spine-a1" idref="a"/>'
        '<itemref id="spine-b" idref="b"/>'
        '<itemref id="spine-a2" idref="a"/>'
    )
    path = out / "repeated.epub"
    write_fixed_epub(path, files, fixed_opf(
        "Repeated Spine Fixture", manifest, spine
    ))
    return path


def make_svg_xlink_fixtures(out: Path) -> tuple[Path, Path]:
    files: dict[str, bytes] = {
        "OEBPS/page0.svg": (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<svg xmlns="http://www.w3.org/2000/svg" '
            'xmlns:xlink="http://www.w3.org/1999/xlink" '
            'viewBox="0 0 640 800" width="640" height="800">'
            '<rect width="640" height="800" fill="#eef"/>'
            '<a id="svg-target-link" xlink:href="page1.xhtml">'
            '<rect x="40" y="80" width="440" height="120" fill="#ddeeff"/>'
            '<text x="60" y="150" font-size="32">SVG link to target</text>'
            '</a></svg>\n'
        ).encode(),
        "OEBPS/page1.xhtml": (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en" lang="en">\n'
            '<head><title>SVG target</title>'
            '<meta name="viewport" content="width=640,height=800"/>'
            '<style>html,body{margin:0;padding:0}'
            'body{width:640px;height:800px}h2{margin:0;font-size:32px}</style>'
            '</head><body><h2>SVG target marker</h2></body></html>\n'
        ).encode(),
        "OEBPS/nav.xhtml": (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" '
            'xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en">\n'
            '<head><title>SVG XLink</title></head>'
            '<body><nav epub:type="toc"><ol>'
            '<li><a href="page0.svg">SVG origin</a></li>'
            '<li><a href="page1.xhtml">SVG target</a></li>'
            '</ol></nav></body></html>\n'
        ).encode(),
    }
    fixed_manifest = (
        '<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>'
        '<item id="page0" href="page0.svg" media-type="image/svg+xml"/>'
        '<item id="page1" href="page1.xhtml" media-type="application/xhtml+xml"/>'
    )
    fixed_path = out / "fixed-xlink.epub"
    write_fixed_epub(fixed_path, files, fixed_opf(
        "SVG XLink Fixed Fixture", fixed_manifest,
        '<itemref idref="page0"/><itemref idref="page1"/>'
    ))

    reflow_files = {
        "OEBPS/c1.xhtml": (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en" lang="en">\n'
            '<head><title>Inline SVG origin</title></head><body>'
            '<h1>Inline SVG origin marker</h1>'
            '<svg xmlns="http://www.w3.org/2000/svg" '
            'xmlns:xlink="http://www.w3.org/1999/xlink" '
            'width="320" height="120" viewBox="0 0 320 120">'
            '<a id="inline-svg-link" xlink:href="c2.xhtml">'
            '<rect x="0" y="0" width="320" height="120" fill="#ddeeff"/>'
            '<text x="20" y="70" font-size="24">Inline SVG target link</text>'
            '</a></svg></body></html>\n'
        ).encode(),
        "OEBPS/c2.xhtml": (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en" lang="en">\n'
            '<head><title>Inline SVG target</title></head>'
            '<body><h1>Inline SVG target marker</h1></body></html>\n'
        ).encode(),
        "OEBPS/nav.xhtml": (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" '
            'xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en">\n'
            '<head><title>Inline SVG XLink</title></head>'
            '<body><nav epub:type="toc"><ol>'
            '<li><a href="c1.xhtml">Inline SVG origin</a></li>'
            '<li><a href="c2.xhtml">Inline SVG target</a></li>'
            '</ol></nav></body></html>\n'
        ).encode(),
    }
    reflow_manifest = (
        '<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>'
        '<item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/>'
        '<item id="c2" href="c2.xhtml" media-type="application/xhtml+xml"/>'
    )
    reflow_path = out / "reflow-xlink.epub"
    write_fixed_epub(reflow_path, reflow_files, write_reflow_opf(
        "SVG XLink Reflowable Fixture", reflow_manifest,
        '<itemref idref="c1"/><itemref idref="c2"/>'
    ))
    return fixed_path, reflow_path


def make_mixed_layout_fixture(out: Path) -> Path:
    paragraphs = "".join(
        f'<p>Reflowable paragraph {index:02d} keeps the entire authored '
        'chapter readable across the mixed-layout reader.</p>\n'
        for index in range(1, 61)
    )
    fixed_head = (
        '<meta name="viewport" content="width=640,height=800"/>'
        '<style>html,body{margin:0;padding:0}'
        'body{width:640px;height:800px}h2{margin:0;font-size:32px}</style>'
    )
    files = {
        "OEBPS/f0.xhtml": (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en" lang="en">\n'
            f'<head><title>Fixed intro</title>{fixed_head}</head>'
            '<body><h2>Fixed intro marker</h2></body></html>\n'
        ).encode(),
        "OEBPS/r1.xhtml": (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en" lang="en">\n'
            '<head><title>Reflowable middle</title></head><body>'
            '<h2>Reflowable middle marker</h2>\n'
            + paragraphs +
            '<p>Reflowable end marker</p></body></html>\n'
        ).encode(),
        "OEBPS/f2.xhtml": (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en" lang="en">\n'
            f'<head><title>Fixed outro</title>{fixed_head}</head>'
            '<body><h2>Fixed outro marker</h2></body></html>\n'
        ).encode(),
        "OEBPS/nav.xhtml": (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" '
            'xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en">\n'
            '<head><title>Mixed Layout</title></head>'
            '<body><nav epub:type="toc"><ol>'
            '<li><a href="f0.xhtml">Fixed intro</a></li>'
            '<li><a href="r1.xhtml">Reflowable middle</a></li>'
            '<li><a href="f2.xhtml">Fixed outro</a></li>'
            '</ol></nav></body></html>\n'
        ).encode(),
    }
    manifest = (
        '<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>'
        '<item id="f0" href="f0.xhtml" media-type="application/xhtml+xml"/>'
        '<item id="r1" href="r1.xhtml" media-type="application/xhtml+xml"/>'
        '<item id="f2" href="f2.xhtml" media-type="application/xhtml+xml"/>'
    )
    spine = (
        '<itemref idref="f0"/>'
        '<itemref idref="r1" properties="rendition:layout-reflowable"/>'
        '<itemref idref="f2"/>'
    )
    path = out / "mixed.epub"
    write_fixed_epub(path, files, fixed_opf(
        "Mixed Layout Fixture", manifest, spine
    ))
    return path


def make_mixed_spread_fixture(out: Path) -> Path:
    paragraphs = "".join(
        f'<p>Mixed spread paragraph {index:02d} keeps this reflowable '
        'neighbor readable across several pages.</p>\n'
        for index in range(1, 61)
    )
    fixed_head = (
        '<meta name="viewport" content="width=640,height=800"/>'
        '<style>html,body{margin:0;padding:0}'
        'body{width:640px;height:800px}h2{margin:0;font-size:32px}</style>'
    )
    files = {
        "OEBPS/f0.xhtml": (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en" lang="en">\n'
            f'<head><title>Fixed zero</title>{fixed_head}</head>'
            '<body><h2>Fixed zero marker</h2></body></html>\n'
        ).encode(),
        "OEBPS/f1.xhtml": (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en" lang="en">\n'
            f'<head><title>Fixed one</title>{fixed_head}</head>'
            '<body><h2>Fixed one marker</h2></body></html>\n'
        ).encode(),
        "OEBPS/r2.xhtml": (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en" lang="en">\n'
            '<head><title>Reflow two</title></head><body>'
            '<h2>Reflow two marker</h2>\n'
            + paragraphs +
            '<p>Reflow end marker</p></body></html>\n'
        ).encode(),
        "OEBPS/f3.xhtml": (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en" lang="en">\n'
            f'<head><title>Fixed three</title>{fixed_head}</head>'
            '<body><h2>Fixed three marker</h2></body></html>\n'
        ).encode(),
        "OEBPS/nav.xhtml": (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" '
            'xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en">\n'
            '<head><title>Mixed Spread</title></head>'
            '<body><nav epub:type="toc"><ol>'
            '<li><a href="f0.xhtml">Fixed zero</a></li>'
            '<li><a href="f1.xhtml">Fixed one</a></li>'
            '<li><a href="r2.xhtml">Reflow two</a></li>'
            '<li><a href="f3.xhtml">Fixed three</a></li>'
            '</ol></nav></body></html>\n'
        ).encode(),
    }
    manifest = (
        '<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>'
        '<item id="f0" href="f0.xhtml" media-type="application/xhtml+xml"/>'
        '<item id="f1" href="f1.xhtml" media-type="application/xhtml+xml"/>'
        '<item id="r2" href="r2.xhtml" media-type="application/xhtml+xml"/>'
        '<item id="f3" href="f3.xhtml" media-type="application/xhtml+xml"/>'
    )
    spine = (
        '<itemref idref="f0" properties="page-spread-left"/>'
        '<itemref idref="f1" properties="page-spread-right"/>'
        '<itemref idref="r2" properties="rendition:layout-reflowable"/>'
        '<itemref idref="f3"/>'
    )
    path = out / "mixed-spread.epub"
    write_fixed_epub(path, files, fixed_opf(
        "Mixed Spread Fixture", manifest, spine
    ))
    return path


def make_shared_css_fixtures(out: Path) -> dict[str, Path]:
    css = (
        'html,body{margin:0;padding:0}\n'
        '.wide{width:80vw;height:40px;background:#ccd}\n'
    )
    fixed_head = (
        '<meta name="viewport" content="width=640,height=800"/>'
        '<link rel="stylesheet" type="text/css" href="style.css"/>'
        '<style>body{width:640px;height:800px}</style>'
    )
    reflow_head = '<link rel="stylesheet" type="text/css" href="style.css"/>'

    def fixed_page(title: str, marker: str) -> bytes:
        return (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en" lang="en">\n'
            f'<head><title>{title}</title>{fixed_head}</head>'
            f'<body><h2>{marker}</h2><div id="wide" class="wide">fixed</div>'
            '</body></html>\n'
        ).encode()

    def reflow_page(title: str, marker: str) -> bytes:
        text = "".join(
            f'<p>Flow neighbor paragraph {index:02d} in the shared CSS book.</p>\n'
            for index in range(1, 21)
        )
        return (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en" lang="en">\n'
            f'<head><title>{title}</title>{reflow_head}</head>'
            f'<body><h2>{marker}</h2><div id="wide" class="wide">flow</div>\n'
            + text + '</body></html>\n'
        ).encode()

    nav = (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<html xmlns="http://www.w3.org/1999/xhtml" '
        'xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en">\n'
        '<head><title>Shared CSS</title></head>'
        '<body><nav epub:type="toc"><ol>'
        '<li><a href="f0.xhtml">Fixed</a></li>'
        '<li><a href="r0.xhtml">Reflow</a></li>'
        '</ol></nav></body></html>\n'
    ).encode()
    css_item = '<item id="css" href="style.css" media-type="text/css"/>'
    nav_item = (
        '<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>'
    )
    fixed_item = '<item id="f0" href="f0.xhtml" media-type="application/xhtml+xml"/>'
    reflow_item = '<item id="r0" href="r0.xhtml" media-type="application/xhtml+xml"/>'

    paths: dict[str, Path] = {}
    pure = out / "shared-fixed.epub"
    write_fixed_epub(pure, {
        "OEBPS/style.css": css.encode(),
        "OEBPS/f0.xhtml": fixed_page("Shared Fixed", "Fixed CSS marker"),
        "OEBPS/nav.xhtml": nav,
    }, fixed_opf("Shared Fixed", nav_item + css_item + fixed_item,
                 '<itemref idref="f0"/>'))
    paths["fixed"] = pure

    mixed = out / "shared-mixed.epub"
    write_fixed_epub(mixed, {
        "OEBPS/style.css": css.encode(),
        "OEBPS/f0.xhtml": fixed_page("Shared Mixed Fixed", "Fixed CSS marker"),
        "OEBPS/r0.xhtml": reflow_page("Shared Mixed Flow", "Reflow CSS marker"),
        "OEBPS/nav.xhtml": nav,
    }, fixed_opf(
        "Shared Mixed Fixed First", nav_item + css_item + fixed_item + reflow_item,
        '<itemref idref="f0"/>'
        '<itemref idref="r0" properties="rendition:layout-reflowable"/>'))
    paths["mixed"] = mixed

    reverse = out / "shared-mixed-reverse.epub"
    write_fixed_epub(reverse, {
        "OEBPS/style.css": css.encode(),
        "OEBPS/f0.xhtml": fixed_page("Shared Reverse Fixed", "Fixed CSS marker"),
        "OEBPS/r0.xhtml": reflow_page("Shared Reverse Flow", "Reflow CSS marker"),
        "OEBPS/nav.xhtml": nav,
    }, fixed_opf(
        "Shared Mixed Flow First", nav_item + css_item + fixed_item + reflow_item,
        '<itemref idref="r0" properties="rendition:layout-reflowable"/>'
        '<itemref idref="f0"/>'))
    paths["reverse"] = reverse
    return paths


def make_fixed_svg_image_fixture(out: Path) -> Path:
    picture = (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 50" '
        'width="100" height="50">'
        '<view id="full" viewBox="0 0 100 50"/>'
        '<rect width="100" height="50" fill="#e01010"/>'
        '</svg>\n'
    ).encode()
    page0 = (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<svg xmlns="http://www.w3.org/2000/svg" '
        'xmlns:xlink="http://www.w3.org/1999/xlink" '
        'viewBox="0 0 640 800" width="640" height="800">\n'
        '<rect id="top" width="640" height="800" fill="#fff"/>\n'
        '<rect id="local-shape" x="520" y="700" width="40" height="40" fill="#0a0"/>\n'
        '<use id="local-use" href="#local-shape"/>\n'
        '<image id="href-frag" href="picture.svg#full" x="10" y="10" width="100" height="50"/>\n'
        '<image id="xlink-frag" xlink:href="picture.svg#full" x="120" y="10" width="100" height="50"/>\n'
        '<image id="href-plain" href="picture.svg" x="10" y="80" width="100" height="50"/>\n'
        '<image id="xlink-plain" xlink:href="picture.svg" x="120" y="80" width="100" height="50"/>\n'
        '<a id="svg-xlink-link" xlink:href="page1.xhtml#target">'
        '<rect x="10" y="200" width="260" height="70" fill="#ddeeff"/>'
        '<text x="20" y="245" font-size="24">SVG xlink link</text></a>\n'
        '<a id="svg-href-link" href="page1.xhtml#target">'
        '<rect x="300" y="200" width="260" height="70" fill="#ddeeff"/>'
        '<text x="310" y="245" font-size="24">SVG href link</text></a>\n'
        '</svg>\n'
    ).encode()
    page1 = (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<html xmlns="http://www.w3.org/1999/xhtml" '
        'xmlns:xlink="http://www.w3.org/1999/xlink" '
        'xml:lang="en" lang="en">\n'
        '<head><title>SVG target</title>'
        '<meta name="viewport" content="width=640,height=800"/>'
        '<style>html,body{margin:0;padding:0}'
        'body{width:640px;height:800px}h2{margin:0;font-size:32px}</style>'
        '</head><body>'
        '<h2 id="target">SVG target marker</h2>'
        '<svg xmlns="http://www.w3.org/2000/svg" '
        'xmlns:xlink="http://www.w3.org/1999/xlink" '
        'width="200" height="100" viewBox="0 0 200 100">'
        '<image id="inline-href-frag" href="picture.svg#full" '
        'x="10" y="10" width="80" height="50"/>'
        '<image id="inline-xlink-frag" xlink:href="picture.svg#full" '
        'x="110" y="10" width="80" height="50"/>'
        '</svg>'
        '<p><a id="xhtml-back-link" href="page0.svg#top">Back to SVG origin</a></p>'
        '</body></html>\n'
    ).encode()
    nav = (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<html xmlns="http://www.w3.org/1999/xhtml" '
        'xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en">\n'
        '<head><title>SVG Images</title></head>'
        '<body><nav epub:type="toc"><ol>'
        '<li><a href="page0.svg">SVG origin</a></li>'
        '<li><a href="page1.xhtml">SVG target</a></li>'
        '</ol></nav></body></html>\n'
    ).encode()
    manifest = (
        '<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>'
        '<item id="picture" href="picture.svg" media-type="image/svg+xml"/>'
        '<item id="page0" href="page0.svg" media-type="image/svg+xml"/>'
        '<item id="page1" href="page1.xhtml" media-type="application/xhtml+xml"/>'
    )
    path = out / "svg-images.epub"
    write_fixed_epub(path, {
        "OEBPS/picture.svg": picture,
        "OEBPS/page0.svg": page0,
        "OEBPS/page1.xhtml": page1,
        "OEBPS/nav.xhtml": nav,
    }, fixed_opf(
        "SVG Images Fixture", manifest,
        '<itemref idref="page0"/><itemref idref="page1"/>'
    ))
    return path


def make_spread_both_fixtures(out: Path) -> tuple[Path, Path]:
    sections_both = [
        ("s0", "s0.xhtml", None, "<h2>Zero marker</h2>"),
        ("s1", "s1.xhtml", "page-spread-left rendition:spread-both",
         "<h2>Left leaf marker</h2>"),
        ("s2", "s2.xhtml", "page-spread-right rendition:spread-both",
         "<h2>Right leaf marker</h2>"),
        ("s3", "s3.xhtml", None, "<h2>Last marker</h2>"),
    ]
    both = make_fixed_page_fixture(
        out, "spread-both.epub", sections_both, title="Spread Both Fixture"
    )
    sections_default = [
        (item_id, href,
         properties.replace(" rendition:spread-both", "")
         if properties else None, body)
        for item_id, href, properties, body in sections_both
    ]
    default = make_fixed_page_fixture(
        out, "spread-default.epub", sections_default,
        title="Spread Default Fixture"
    )
    return both, default


def make_encoded_and_missing_fixtures(out: Path) -> dict[str, Path]:
    fixed_head = (
        '<meta name="viewport" content="width=640,height=800"/>'
        '<style>html,body{margin:0;padding:0}'
        'body{width:640px;height:800px}h2{margin:0;font-size:32px}</style>'
    )

    def page(title: str, marker: str, *, fixed=False, link: bool = False) -> bytes:
        head = fixed_head if fixed else '<style>p{margin:0}</style>'
        link_html = (
            f'<p><a id="to-encoded" href="b%2Bc.xhtml">Encoded link</a></p>'
            if link else '')
        return (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" '
            'xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en">\n'
            f'<head><title>{html.escape(title)}</title>{head}</head>\n'
            f'<body><h2>{html.escape(marker)}</h2>{link_html}</body>\n'
            '</html>\n'
        ).encode()

    def nav(entries: list[tuple[str, str]]) -> bytes:
        items = ''.join(
            f'<li><a href="{html.escape(href, quote=True)}">{html.escape(label)}</a></li>'
            for href, label in entries)
        return (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" '
            'xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en">\n'
            '<head><title>Encoded navigation</title></head>'
            f'<body><nav epub:type="toc"><ol>{items}</ol></nav></body></html>\n'
        ).encode()

    nav_item = (
        '<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" '
        'properties="nav"/>'
    )
    paths: dict[str, Path] = {}

    for name, entry_name in (
        ("encoded-reflow.epub", "OEBPS/b+c.xhtml"),
        ("encoded-literal.epub", "OEBPS/b%2Bc.xhtml"),
    ):
        manifest = (
            nav_item
            + '<item id="a" href="a.xhtml" media-type="application/xhtml+xml"/>'
            + '<item id="b" href="b%2Bc.xhtml" media-type="application/xhtml+xml"/>'
        )
        path = out / name
        write_fixed_epub(path, {
            "OEBPS/a.xhtml": page(
                "Encoded start", "Encoded start marker", link=True),
            entry_name: page("Encoded target", "Encoded plus target marker"),
            "OEBPS/nav.xhtml": nav([
                ("a.xhtml", "Encoded start"),
                ("b%2Bc.xhtml", "Encoded plus target"),
            ]),
        }, write_reflow_opf(
            "Encoded Reflow Fixture", manifest,
            '<itemref idref="a"/><itemref idref="b"/>'
        ))
        paths[name] = path

    fixed_manifest = (
        nav_item
        + '<item id="a" href="a.xhtml" media-type="application/xhtml+xml"/>'
        + '<item id="b" href="b%2Bc.xhtml" media-type="application/xhtml+xml"/>'
    )
    encoded_fixed = out / "encoded-fixed.epub"
    write_fixed_epub(encoded_fixed, {
        "OEBPS/a.xhtml": page(
            "Fixed encoded start", "Fixed encoded start marker",
            fixed=True, link=True),
        "OEBPS/b+c.xhtml": page(
            "Fixed encoded target", "Fixed encoded target marker", fixed=True),
        "OEBPS/nav.xhtml": nav([
            ("a.xhtml", "Fixed encoded start"),
            ("b%2Bc.xhtml", "Fixed encoded target"),
        ]),
    }, fixed_opf(
        "Encoded Fixed Fixture", fixed_manifest,
        '<itemref idref="a"/><itemref idref="b"/>'
    ))
    paths["encoded-fixed.epub"] = encoded_fixed

    missing_reflow = out / "missing-reflow.epub"
    write_fixed_epub(missing_reflow, {
        "OEBPS/a.xhtml": page("Missing start", "Missing start marker"),
        "OEBPS/nav.xhtml": nav([
            ("a.xhtml", "Missing start"),
            ("missing.xhtml", "Missing page"),
        ]),
    }, write_reflow_opf(
        "Missing Reflow Fixture",
        nav_item
        + '<item id="a" href="a.xhtml" media-type="application/xhtml+xml"/>'
        + '<item id="m" href="missing.xhtml" media-type="application/xhtml+xml"/>',
        '<itemref idref="a"/><itemref idref="m"/>'
    ))
    paths["missing-reflow.epub"] = missing_reflow

    missing_fixed = out / "missing-fixed.epub"
    write_fixed_epub(missing_fixed, {
        "OEBPS/a.xhtml": page(
            "Missing fixed start", "Missing fixed start marker", fixed=True),
        "OEBPS/nav.xhtml": nav([
            ("a.xhtml", "Missing fixed start"),
            ("missing.xhtml", "Missing fixed page"),
        ]),
    }, fixed_opf(
        "Missing Fixed Fixture",
        nav_item
        + '<item id="a" href="a.xhtml" media-type="application/xhtml+xml"/>'
        + '<item id="m" href="missing.xhtml" media-type="application/xhtml+xml"/>',
        '<itemref idref="a"/><itemref idref="m"/>'
    ))
    paths["missing-fixed.epub"] = missing_fixed

    paths["blank-half.epub"] = make_fixed_page_fixture(
        out, "blank-half.epub",
        [("s0", "s0.xhtml", "page-spread-left",
          "<h2>Blank half marker</h2>")],
        title="Blank Half Fixture",
    )
    return paths


def make_mixed_single_flow_fixture(out: Path) -> Path:
    fixed_head = (
        '<meta name="viewport" content="width=640,height=800"/>'
        '<style>html,body{margin:0;padding:0}'
        'body{width:640px;height:800px}h2{margin:0;font-size:32px}</style>'
    )
    files = {
        "OEBPS/f0.xhtml": (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en" lang="en">\n'
            f'<head><title>Single fixed intro</title>{fixed_head}</head>'
            '<body><h2>Fixed intro marker</h2></body></html>\n'
        ).encode(),
        "OEBPS/r1.xhtml": (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en" lang="en">\n'
            '<head><title>Single flow</title></head><body>'
            '<h2>Single flow marker</h2>'
            '<p>One short reflowable page between two fixed pages.</p>'
            '</body></html>\n'
        ).encode(),
        "OEBPS/f2.xhtml": (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en" lang="en">\n'
            f'<head><title>Single fixed outro</title>{fixed_head}</head>'
            '<body><h2>Fixed outro marker</h2></body></html>\n'
        ).encode(),
        "OEBPS/nav.xhtml": (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" '
            'xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en">\n'
            '<head><title>Mixed Single Flow</title></head>'
            '<body><nav epub:type="toc"><ol>'
            '<li><a href="f0.xhtml">Fixed intro</a></li>'
            '<li><a href="r1.xhtml">Single flow</a></li>'
            '<li><a href="f2.xhtml">Fixed outro</a></li>'
            '</ol></nav></body></html>\n'
        ).encode(),
    }
    manifest = (
        '<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>'
        '<item id="f0" href="f0.xhtml" media-type="application/xhtml+xml"/>'
        '<item id="r1" href="r1.xhtml" media-type="application/xhtml+xml"/>'
        '<item id="f2" href="f2.xhtml" media-type="application/xhtml+xml"/>'
    )
    spine = (
        '<itemref idref="f0"/>'
        '<itemref idref="r1" properties="rendition:layout-reflowable"/>'
        '<itemref idref="f2"/>'
    )
    path = out / "mixed-single-flow.epub"
    write_fixed_epub(path, files, fixed_opf(
        "Mixed Single Flow Fixture", manifest, spine
    ))
    return path


def make_spread_override_fixtures(out: Path) -> dict[str, Path]:
    none_both = make_fixed_page_fixture(
        out, "global-none-both.epub",
        [
            ("s0", "s0.xhtml", None, "<h2>Zero marker</h2>"),
            ("s1", "s1.xhtml", "page-spread-left rendition:spread-both",
             "<h2>Left leaf marker</h2>"),
            ("s2", "s2.xhtml", "page-spread-right rendition:spread-both",
             "<h2>Right leaf marker</h2>"),
            ("s3", "s3.xhtml", None, "<h2>Last marker</h2>"),
        ],
        title="Global None Both Fixture",
        global_spread="none",
    )
    both_none = make_fixed_page_fixture(
        out, "global-both-none.epub",
        [
            ("s0", "s0.xhtml", None, "<h2>Zero marker</h2>"),
            ("s1", "s1.xhtml", "page-spread-left rendition:spread-none",
             "<h2>None leaf marker</h2>"),
            ("s2", "s2.xhtml", "page-spread-right rendition:spread-both",
             "<h2>Right leaf marker</h2>"),
            ("s3", "s3.xhtml", None, "<h2>Last marker</h2>"),
        ],
        title="Global Both None Fixture",
        global_spread="both",
    )
    both_control = make_fixed_page_fixture(
        out, "global-both-control.epub",
        [
            ("s0", "s0.xhtml", None, "<h2>Control zero marker</h2>"),
            ("s1", "s1.xhtml", None, "<h2>Control one marker</h2>"),
            ("s2", "s2.xhtml", None, "<h2>Control two marker</h2>"),
            ("s3", "s3.xhtml", None, "<h2>Control three marker</h2>"),
        ],
        title="Global Both Control Fixture",
        global_spread="both",
    )
    auto_control = make_fixed_page_fixture(
        out, "auto-control.epub",
        [
            ("s0", "s0.xhtml", None, "<h2>Auto zero marker</h2>"),
            ("s1", "s1.xhtml", None, "<h2>Auto one marker</h2>"),
            ("s2", "s2.xhtml", None, "<h2>Auto two marker</h2>"),
            ("s3", "s3.xhtml", None, "<h2>Auto three marker</h2>"),
        ],
        title="Auto Control Fixture",
    )
    return {
        "none-both": none_both,
        "both-none": both_none,
        "both-control": both_control,
        "auto-control": auto_control,
    }


SPACING_SENTENCE = (
    "Measure the space between consecutive lines of this synthetic paragraph. "
)
SPACING_ZIP_TIME = (2020, 1, 1, 0, 0, 0)


def make_spacing_fixture(out: Path, *, styled=False, headless=False) -> str:
    """Write a one-paragraph EPUB whose text is only for pitch measurement."""
    name = "styled.epub" if styled else "spacing.epub"
    text = SPACING_SENTENCE * 4
    opf = """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="id">urn:uuid:7f5b5d34-3370-4b6c-9f0e-2f6f5e1c5370</dc:identifier>
    <dc:title>Line Pitch Fixture</dc:title>
    <dc:creator>Perigee Tests</dc:creator>
    <dc:language>en</dc:language>
    <meta property="dcterms:modified">2020-01-01T00:00:00Z</meta>
  </metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" properties="nav" media-type="application/xhtml+xml"/>
    <item id="css" href="style.css" media-type="text/css"/>
    <item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/>
  </manifest>
  <spine><itemref idref="c1"/></spine>
</package>
"""
    nav = """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en">
<head><title>Contents</title></head>
<body><nav epub:type="toc"><ol><li><a href="c1.xhtml">Pitch</a></li></ol></nav></body>
</html>
"""
    chapter = f"""<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en" lang="en">
<head><title>Pitch</title><link rel="stylesheet" type="text/css" href="style.css"/></head>
<body><p id="measure">{html.escape(text)}</p></body>
</html>
"""
    if headless:
        name = "no-head.epub"
        chapter = chapter[:chapter.index("<head>")] + chapter[chapter.index("<body>"):]
    if styled:
        chapter = chapter.replace('<body>', '<body style="background:white!important">').replace(
            '<p id="measure">', '<p id="measure" style="color:black!important;background:white!important">'
            '<em style="font-family:sans-serif!important;color:black!important">Проверка оформления</em> ')
    files = {
        "mimetype": b"application/epub+zip",
        "META-INF/container.xml": (
            '<?xml version="1.0"?>\n'
            '<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">'
            '<rootfiles><rootfile full-path="OEBPS/content.opf" '
            'media-type="application/oebps-package+xml"/></rootfiles></container>\n'
        ).encode(),
        "OEBPS/content.opf": opf.encode(),
        "OEBPS/nav.xhtml": nav.encode(),
        "OEBPS/style.css": b"html, body { margin: 0; padding: 0; }\np { margin: 0; line-height: 1.15; }\n",
        "OEBPS/c1.xhtml": chapter.encode(),
    }
    with zipfile.ZipFile(out / name, "w") as archive:
        info = zipfile.ZipInfo("mimetype", SPACING_ZIP_TIME)
        info.compress_type = zipfile.ZIP_STORED
        archive.writestr(info, files["mimetype"])
        for entry, data in files.items():
            if entry == "mimetype":
                continue
            info = zipfile.ZipInfo(entry, SPACING_ZIP_TIME)
            info.compress_type = zipfile.ZIP_DEFLATED
            archive.writestr(info, data)
    return name


class Host:
    """Playwright route handler with an allow-list, like the Android host."""

    def __init__(self, fixtures: Path, book: str):
        self.fixtures = fixtures
        self.book = book
        self.requests: list[str] = []
        self.rejected: list[str] = []
        self.pwn_requests: list[str] = []
        self.font_requests: list[str] = []

    def __call__(self, route):
        url = route.request.url
        self.requests.append(url)
        if url in (ORIGIN, ORIGIN + "index.html"):
            return route.fulfill(path=ASSETS / "index.html", content_type="text/html")
        if url.startswith(ORIGIN):
            path = url[len(ORIGIN):].split("?")[0].split("#")[0]
            if path == "book.epub":
                return route.fulfill(
                    path=self.fixtures / self.book,
                    content_type="application/epub+zip",
                )
            if path in FONTS:
                self.font_requests.append(url)
                # Deliberately generic MIME: the reader must not depend on the
                # host sending an exact font Content-Type.
                return route.fulfill(path=FONTS[path], content_type="application/octet-stream")
            if path == "pwn.js":
                # Same-origin script referenced by the hostile book.  Serving it
                # makes a sandbox/CSP regression visible as an executed marker.
                self.pwn_requests.append(url)
                return route.fulfill(
                    content_type="text/javascript",
                    body=(
                        'document.documentElement.dataset.pwned="external";'
                        'parent.window.__pwnExternal=true;'
                        'fetch("https://example.invalid/leak2");'
                    ),
                )
            candidate = (ASSETS / path).resolve()
            try:
                inside = candidate.is_relative_to(ASSETS.resolve())
            except AttributeError:  # Python < 3.9
                inside = str(candidate).startswith(str(ASSETS.resolve()))
            if inside and candidate.is_file():
                mime = MIME.get(candidate.suffix, "application/octet-stream")
                return route.fulfill(path=candidate, content_type=mime)
        self.rejected.append(url)
        return route.abort()


def open_page(browser, fixtures: Path, book: str, *, width=400, height=800,
              has_touch=False):
    host = Host(fixtures, book)
    context = browser.new_context(
        viewport={"width": width, "height": height},
        has_touch=has_touch,
        service_workers="block",
    )
    page = context.new_page()
    errors: list[str] = []
    page.on("pageerror", lambda error: errors.append("pageerror: " + (error.stack or str(error))))
    page.route("**/*", host)
    page.goto(ORIGIN + "index.html")
    page.wait_for_function("window.trial && typeof window.trial.state === 'function'",
                           timeout=10000)
    return context, page, host, errors


def state(page):
    value = page.evaluate("window.trial.state()")
    assert isinstance(value, dict), value
    assert STATE_KEYS <= set(value.keys()), value
    assert isinstance(value["ready"], bool), value
    assert value["error"] is None or isinstance(value["error"], str), value
    assert isinstance(value["cfi"], str), value
    assert isinstance(value["title"], str), value
    assert isinstance(value["fraction"], (int, float)), value
    assert 0 <= value["fraction"] <= 1, value
    assert isinstance(value["menu"], int), value
    assert isinstance(value["toc"], list), value
    for item in value["toc"]:
        assert set(item.keys()) == {"label", "href"}, item
        assert isinstance(item["label"], str) and isinstance(item["href"], str), item
    return value


def wait_ready(page):
    page.wait_for_function(
        "window.trial.state().ready || window.trial.state().error",
        timeout=20000,
    )
    value = state(page)
    assert value["error"] is None, value
    assert value["ready"] is True, value
    return value


def visible_text(page):
    return page.evaluate(
        "() => document.querySelector('foliate-view').lastLocation?.range?.toString() ?? ''"
    )


def wait_range_text(page, text):
    page.wait_for_function(
        """(text) => (document.querySelector('foliate-view')
            .lastLocation?.range?.toString() ?? '').includes(text)""",
        arg=text,
        timeout=10000,
    )


def book_document(page):
    return page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            const content = view.renderer.getContents()[0]
            const doc = content.doc
            const p = doc.querySelector('p')
            const body = doc.body
            const frame = doc.defaultView.frameElement.getBoundingClientRect()
            const rect = p.getBoundingClientRect()
            const html = doc.documentElement.getBoundingClientRect()
            const style = doc.defaultView.getComputedStyle(p)
            const bodyStyle = doc.defaultView.getComputedStyle(body)
            const rootStyle = doc.defaultView.getComputedStyle(doc.documentElement)
            const h1 = doc.querySelector('h1')
            const h1Style = h1 ? doc.defaultView.getComputedStyle(h1) : null
            const range = view.lastLocation?.range
            let visible = range?.startContainer ?? p
            if (visible?.nodeType === 3) visible = visible.parentElement
            const visibleP = visible?.closest?.('p') ?? visible?.closest?.('h1,h2,h3,h4,h5,h6,div,li,blockquote') ?? p
            const viewRect = [...visibleP.getClientRects()].find(rect =>
                frame.left + rect.right > 0 && frame.left + rect.left < window.innerWidth)
                ?? visibleP.getBoundingClientRect()
            const viewStyle = doc.defaultView.getComputedStyle(visibleP)
            return {
                title: doc.querySelector('h1')?.textContent ?? '',
                paragraphs: doc.querySelectorAll('p').length,
                bodyText: body.innerText,
                bodyTags: [...body.children].map(el => el.localName),
                scripts: doc.querySelectorAll('script').length,
                scriptTexts: [...doc.querySelectorAll('script')].map(el => el.textContent),
                notePages: doc.querySelectorAll('.note-page').length,
                ownerInBody: !!body.querySelector('style[data-trial-owner]'),
                ownerStyle: !!doc.querySelector('style[data-trial-owner]'),
                p: {
                    color: style.color,
                    fontSize: style.fontSize,
                    lineHeight: style.lineHeight,
                    spacing: style.marginBottom,
                    textIndent: style.textIndent,
                    textAlign: style.textAlign,
                    hyphens: style.hyphens,
                    fontFamily: style.fontFamily,
                    width: viewRect.width,
                    left: frame.left + viewRect.left,
                    right: frame.left + viewRect.right,
                    visibleFontSize: viewStyle.fontSize,
                    visibleColor: viewStyle.color,
                    visibleTextIndent: viewStyle.textIndent,
                },
                body: {
                    color: bodyStyle.color,
                    background: bodyStyle.backgroundColor,
                    fontSize: bodyStyle.fontSize,
                },
                h1: h1Style ? {
                    letterSpacing: h1Style.letterSpacing,
                    fontSize: h1Style.fontSize,
                } : null,
                geometry: {
                    frameLeft: frame.left,
                    frameTop: frame.top,
                    htmlWidth: html.width,
                    htmlHeight: html.height,
                    columnWidth: parseFloat(rootStyle.columnWidth),
                    columnGap: parseFloat(rootStyle.columnGap),
                    padding: rootStyle.padding,
                },
                fontReady: doc.fonts.check('26px PerigeeTrialFont'),
                page: view.renderer.page,
                pages: view.renderer.pages,
                columnsAttribute: view.renderer.getAttribute('max-column-count'),
                fraction: view.lastLocation?.fraction,
                cfi: view.lastLocation?.cfi,
                rangeText: view.lastLocation?.range?.toString() ?? '',
                location: location.href,
                topPwned: document.documentElement.dataset.pwned ?? null,
                docPwned: doc.documentElement.dataset.pwned ?? null,
                bodyPwned: body.dataset.pwned ?? null,
                hostileBridge: window.__hostileBridge ?? null,
                externalPwned: window.__pwnExternal ?? null,
                bodyDisplay: body.style.display,
            }
        }"""
    )


def test_regular_reader(browser, fixtures: Path) -> None:
    context, page, host, errors = open_page(browser, fixtures, "trial.epub")
    # API exists before open and state() is a plain serializable object.
    before = state(page)
    assert before["ready"] is False and before["error"] is None, before
    assert before["toc"] == [] and before["cfi"] == "", before

    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    opened = wait_ready(page)
    assert opened["title"] == "Perigee Trial Fixture", opened
    assert [item["label"] for item in opened["toc"]] == [
        "Chapter One", "Chapter Two", "The pier target", "Chapter Three"
    ], opened["toc"]
    assert opened["toc"][2]["href"] == "OEBPS/c2.xhtml#target", opened["toc"]
    assert opened["cfi"].startswith("epubcfi("), opened
    assert 0 <= opened["fraction"] <= 1, opened
    assert opened["menu"] == 0, opened

    # Book DOM stays the authored chapter; no wrappers or note-page rewrite.
    dom = book_document(page)
    assert dom["title"] == "Chapter One", dom
    assert dom["paragraphs"] >= 70, dom["paragraphs"]
    assert "The quick brown fox" not in dom["bodyText"]
    assert "A road along the northern shore" in dom["bodyText"]
    assert dom["notePages"] == 0 and dom["ownerInBody"] is False, dom
    assert dom["bodyTags"][0] == "h1", dom["bodyTags"][:5]

    # Base settings apply to the rendered book, overriding its own CSS.
    p = dom["p"]
    assert p["color"] == "rgb(34, 34, 34)", p
    assert p["fontSize"] == "18px", p
    assert abs(float(p["lineHeight"].removesuffix("px")) - 27) < 0.1, p
    assert abs(float(p["textIndent"].removesuffix("px")) - 21.6) < 0.1, p
    assert p["textAlign"] == "justify", p
    assert p["hyphens"] == "auto", p
    assert "PerigeeTrialFont" not in p["fontFamily"], p
    assert dom["body"]["background"] == "rgb(255, 255, 255)", dom["body"]
    assert dom["body"]["color"] == "rgb(34, 34, 34)", dom["body"]
    # 16px margins: text starts 16px from both sides and 16px from the top.
    assert abs(p["left"] - 16) < 0.6, dom["geometry"] | p
    assert abs((400 - p["right"]) - 16) < 0.6, dom["geometry"] | p
    assert abs(dom["geometry"]["frameTop"] - 16) < 0.6, dom["geometry"]
    assert abs(dom["geometry"]["htmlHeight"] - 768) < 0.6, dom["geometry"]

    # next / prev update CFI and fraction.
    first_cfi = opened["cfi"]
    first_fraction = opened["fraction"]
    assert page.evaluate("() => window.trial.next()") is True
    nxt = state(page)
    assert nxt["cfi"] != first_cfi, nxt
    assert nxt["fraction"] > first_fraction, nxt
    assert page.evaluate("() => window.trial.prev()") is True
    back = state(page)
    assert back["cfi"] == first_cfi, back
    assert abs(back["fraction"] - first_fraction) < 0.001, back

    # Mouse taps: centre increments menu, sides turn pages.
    page.mouse.click(200, 400)
    page.wait_for_timeout(100)
    assert state(page)["menu"] == 1, state(page)
    page.mouse.click(200, 400)
    page.wait_for_timeout(100)
    assert state(page)["menu"] == 2, state(page)
    page.mouse.click(350, 400)
    page.wait_for_timeout(500)
    right = state(page)
    assert right["cfi"] != first_cfi, right
    page.mouse.click(50, 400)
    page.wait_for_timeout(500)
    assert state(page)["cfi"] == first_cfi, state(page)

    # Mouse swipes (pointer drags) turn pages.  The reader cancels mouse
    # pointerdown on non-link content so Chromium does not start a text drag.
    page.mouse.move(340, 400)
    page.mouse.down()
    page.mouse.move(60, 400, steps=6)
    page.mouse.up()
    page.wait_for_timeout(500)
    swiped = state(page)
    assert swiped["cfi"] != first_cfi, swiped
    page.mouse.move(60, 400)
    page.mouse.down()
    page.mouse.move(340, 400, steps=6)
    page.mouse.up()
    page.wait_for_timeout(500)
    assert state(page)["cfi"] == first_cfi, state(page)

    # A chapter start and a fragment well into that chapter must not collapse.
    assert page.evaluate("() => window.trial.go('OEBPS/c2.xhtml')")
    assert "Chapter Two" in visible_text(page)
    assert page.evaluate("() => window.trial.prev()")
    assert book_document(page)["title"] == "Chapter One"
    assert "(70)" in visible_text(page), visible_text(page)[-120:]
    assert page.evaluate("() => window.trial.next()")
    assert "Chapter Two" in visible_text(page)
    # go(href): full TOC href and a relative fallback both resolve.
    assert page.evaluate("() => window.trial.go('OEBPS/c2.xhtml#target')") is True
    target = state(page)
    assert "Chapter Two" not in visible_text(page)
    assert target["fraction"] > first_fraction + 0.2, target
    text = visible_text(page)
    assert "The evening came down quietly" in text, text[:120]
    assert page.evaluate("() => window.trial.go('c3.xhtml')") is True
    third = state(page)
    assert third["fraction"] > target["fraction"], third
    assert "Chapter Three" in visible_text(page), visible_text(page)
    assert page.evaluate("() => window.trial.go('OEBPS/c2.xhtml#target')") is True
    saved_text = visible_text(page)
    assert "The evening came down quietly" in saved_text, saved_text[:120]
    saved_cfi = state(page)["cfi"]

    # seek(fraction) is bounded and moves forward.
    assert page.evaluate("() => window.trial.seek(0.5)") is True
    mid = state(page)
    assert 0.35 <= mid["fraction"] <= 0.65, mid
    assert page.evaluate("() => window.trial.seek(0)") is True
    assert state(page)["fraction"] <= 0.05, state(page)
    assert page.evaluate("() => window.trial.seek(1)") is True
    assert state(page)["fraction"] >= 0.95, state(page)
    # open() is one-shot; return to the saved passage with go().
    assert page.evaluate("() => window.trial.go('OEBPS/c2.xhtml#target')") is True
    assert "The evening came down quietly" in visible_text(page)

    # configure(): apply every setting and verify the rendered book, not only
    # stored values.  Owner CSS beats the reading-setting indent.
    before_configure = state(page)["cfi"]
    assert page.evaluate("s => window.trial.configure(s)", CHANGED_SETTINGS) is True
    changed = wait_ready(page)
    assert "The evening came down quietly" in visible_text(page), visible_text(page)[:120]
    assert changed["cfi"] == before_configure, changed
    dom = book_document(page)
    p = dom["p"]
    assert p["color"] == "rgb(240, 224, 192)", p
    assert p["fontSize"] == "26px", p
    assert p["spacing"] == "13px", p
    assert abs(float(p["lineHeight"].removesuffix("px")) - 46.8) < 0.2, p
    assert p["textIndent"] == "0px", p  # owner CSS wins over indent: 2
    assert p["textAlign"] == "left", p
    assert p["hyphens"] == "none", p
    assert "PerigeeTrialFont" in p["fontFamily"], p
    assert dom["fontReady"] is True, dom
    assert dom["body"]["background"] == "rgb(17, 34, 51)", dom["body"]
    assert dom["body"]["color"] == "rgb(240, 224, 192)", dom["body"]
    assert dom["h1"]["letterSpacing"] == "2px", dom["h1"]
    assert dom["ownerStyle"] is True and dom["ownerInBody"] is False, dom
    # margin: 32 at 400x800 (single column in portrait) -> text margins 32.
    assert abs(p["left"] - 32) < 0.8, dom["geometry"] | p
    assert abs((400 - p["right"]) - 32) < 0.8, dom["geometry"] | p
    assert abs(dom["geometry"]["frameTop"] - 32) < 0.8, dom["geometry"]
    assert abs(dom["geometry"]["htmlHeight"] - 736) < 0.8, dom["geometry"]

    # Rotate landscape: spread=true renders two columns and keeps the passage.
    page.set_viewport_size({"width": 800, "height": 400})
    page.wait_for_timeout(700)
    rotated = book_document(page)
    assert "The evening came down quietly" in rotated["rangeText"], rotated["rangeText"][:120]
    assert rotated["columnsAttribute"] == "2", rotated
    assert rotated["geometry"]["columnWidth"] < 500, rotated["geometry"]
    assert rotated["geometry"]["columnGap"] > 16, rotated["geometry"]
    assert abs(rotated["geometry"]["htmlHeight"] - 336) < 0.8, rotated["geometry"]
    assert abs(rotated["p"]["left"] - 32) < 0.8, rotated["p"]
    assert len(host.rejected) == 0, host.rejected
    assert not errors, errors
    print("regular reader: state, DOM, typography, gestures, navigation, spread OK")
    context.close()


def test_restore_and_partial_settings(browser, fixtures: Path) -> None:
    context, page, host, errors = open_page(browser, fixtures, "trial.epub")
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    assert page.evaluate("() => window.trial.go('OEBPS/c2.xhtml#target')") is True
    saved = state(page)
    saved_text = visible_text(page)
    assert "The evening came down quietly" in saved_text, saved_text[:120]
    context.close()

    context, page, host, errors = open_page(browser, fixtures, "trial.epub")
    assert page.evaluate("([s, c]) => window.trial.open(s, c)",
                         [BASE_SETTINGS, saved["cfi"]]) is True
    restored = wait_ready(page)
    assert abs(restored["fraction"] - saved["fraction"]) < 0.02, (restored, saved)
    assert "The evening came down quietly" in visible_text(page), visible_text(page)[:120]
    # configure() accepts a partial settings object and keeps the rest.
    assert page.evaluate("() => window.trial.configure({size: 22})") is True
    dom = book_document(page)
    assert dom["p"]["fontSize"] == "22px", dom["p"]
    assert dom["p"]["color"] == "rgb(34, 34, 34)", dom["p"]
    assert "The evening came down quietly" in visible_text(page), visible_text(page)[:120]
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    # A stale/invalid CFI falls back to the text start instead of a blank view.
    context, page, host, errors = open_page(browser, fixtures, "trial.epub")
    assert page.evaluate("([s, c]) => window.trial.open(s, c)",
                         [BASE_SETTINGS, "epubcfi(/99/99!/4/999)"]) is True
    fallback = wait_ready(page)
    assert fallback["cfi"].startswith("epubcfi("), fallback
    assert fallback["fraction"] <= 0.05, fallback
    assert "Chapter One" in visible_text(page), visible_text(page)[:120]
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()
    print("restore CFI, invalid CFI fallback, partial configure OK")


def test_touch_reader(browser, fixtures: Path) -> None:
    context, page, host, errors = open_page(
        browser, fixtures, "trial.epub", has_touch=True
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    start = state(page)
    page.touchscreen.tap(200, 400)
    page.wait_for_timeout(150)
    assert state(page)["menu"] == 1, state(page)
    page.touchscreen.tap(350, 400)
    page.wait_for_timeout(650)
    next_state = state(page)
    assert next_state["cfi"] != start["cfi"], next_state
    assert next_state["menu"] == 1, next_state
    page.touchscreen.tap(50, 400)
    page.wait_for_timeout(650)
    assert state(page)["cfi"] == start["cfi"], state(page)

    cdp = context.new_cdp_session(page)

    def swipe(x1, y1, x2, y2, steps=8):
        cdp.send("Input.dispatchTouchEvent", {
            "type": "touchStart", "touchPoints": [{"x": x1, "y": y1, "id": 1}]
        })
        for i in range(1, steps + 1):
            x = x1 + (x2 - x1) * i / steps
            y = y1 + (y2 - y1) * i / steps
            cdp.send("Input.dispatchTouchEvent", {
                "type": "touchMove", "touchPoints": [{"x": x, "y": y, "id": 1}]
            })
        cdp.send("Input.dispatchTouchEvent", {"type": "touchEnd", "touchPoints": []})

    swipe(340, 400, 60, 400)
    page.wait_for_timeout(900)
    after = state(page)
    assert after["cfi"] != start["cfi"], after
    assert after["menu"] == 1, after
    swipe(60, 400, 340, 400)
    page.wait_for_timeout(900)
    assert state(page)["cfi"] == start["cfi"], state(page)
    assert not host.rejected and not errors, (host.rejected, errors)
    print("touch reader: tap zones, menu, swipe turn OK")
    context.close()


def test_hostile_book(browser, fixtures: Path) -> None:
    context, page, host, errors = open_page(browser, fixtures, "hostile.epub")
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    opened = wait_ready(page)
    assert opened["title"] == "Perigee Trial Fixture", opened
    page.wait_for_timeout(500)

    dom = book_document(page)
    # The book DOM is preserved (scripts are still elements), but nothing ran.
    assert dom["scripts"] == 2, dom
    assert any("inline" in text for text in dom["scriptTexts"]), dom["scriptTexts"]
    assert dom["docPwned"] is None and dom["bodyPwned"] is None, dom
    assert dom["topPwned"] is None and dom["hostileBridge"] is None, dom
    assert dom["externalPwned"] is None, dom
    assert dom["bodyDisplay"] == "", dom
    assert "Chapter One" in dom["bodyText"], dom["bodyText"][:80]
    assert dom["location"] == ORIGIN + "index.html", dom["location"]
    assert host.pwn_requests == [], host.pwn_requests
    assert not any("example.invalid" in url for url in host.requests), host.requests
    assert not host.rejected, host.rejected

    # An external book link stays put; an internal link still works.
    page.evaluate(
        "() => document.querySelector('foliate-view').renderer.getContents()[0]"
        ".doc.querySelector('#hostile-external').click()"
    )
    page.wait_for_timeout(300)
    assert page.evaluate("location.href") == ORIGIN + "index.html"
    assert state(page)["cfi"] == opened["cfi"], state(page)
    page.evaluate(
        "() => document.querySelector('foliate-view').renderer.getContents()[0]"
        ".doc.querySelector('#to-target').click()"
    )
    page.wait_for_timeout(700)
    moved = state(page)
    assert moved["fraction"] > opened["fraction"] + 0.2, moved
    assert "The evening came down quietly" in visible_text(page), visible_text(page)[:120]
    assert not any("example.invalid" in url for url in host.requests), host.requests
    assert not host.rejected and not errors, (host.rejected, errors)
    print("hostile book: scripts, network, navigation, frames, forms, bridge blocked OK")
    context.close()


def spacing_metrics(page):
    return page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            const content = view.renderer.getContents()[0]
            const doc = content.doc
            const p = doc.querySelector('#measure')
            if (!p) throw new Error('synthetic pitch paragraph is missing')
            const style = doc.defaultView.getComputedStyle(p)
            const range = doc.createRange()
            range.selectNodeContents(p)
            const rects = [...range.getClientRects()].filter(r => r.width > 0.5 && r.height > 0.5)
            if (rects.length < 2) return { computedLineHeight: style.lineHeight, fontSize: style.fontSize,
                fontFamily: style.fontFamily, fontReady: false, lines: 0, pitches: [] }
            const left = Math.min(...rects.map(r => r.left))
            const column = rects.filter(r => Math.abs(r.left - left) < 2)
            const tops = []
            for (const rect of column) {
                if (!tops.some(top => Math.abs(top - rect.top) < 0.5)) tops.push(rect.top)
            }
            tops.sort((a, b) => a - b)
            return {
                computedLineHeight: style.lineHeight,
                fontSize: style.fontSize,
                fontFamily: style.fontFamily,
                fontReady: doc.fonts.check(`${style.fontSize} PerigeeTrialFont`),
                lines: tops.length,
                pitches: tops.slice(1).map((top, index) => top - tops[index]),
            }
        }"""
    )


def assert_spacing_pitch(page, label, expected, *, allow_normal=False, tolerance=0.2):
    metrics = spacing_metrics(page)
    assert metrics["fontSize"] == "26px", (label, metrics)
    assert "PerigeeTrialFont" in metrics["fontFamily"], (label, metrics)
    assert metrics["fontReady"] is True, (label, metrics)
    assert metrics["lines"] >= 4, (label, metrics)
    pitches = metrics["pitches"]
    assert len(pitches) >= 3, (label, metrics)
    assert all(abs(pitch - expected) <= tolerance for pitch in pitches), (
        label, expected, metrics
    )
    # Consecutive lines in the paragraph must have one steady pitch.
    assert max(pitches) - min(pitches) <= 0.05, (label, metrics)
    computed = metrics["computedLineHeight"]
    if computed == "normal":
        assert allow_normal, (label, "line-height is normal", metrics)
    else:
        assert computed.endswith("px"), (label, computed, metrics)
        value = float(computed.removesuffix("px"))
        assert abs(value - expected) <= tolerance, (label, expected, metrics)
        assert abs(value - pitches[len(pitches) // 2]) <= tolerance, (label, metrics)
    return metrics


def test_styled_chapter(browser, fixtures, *, headless=False):
    book = make_spacing_fixture(fixtures, styled=True, headless=headless)
    context, page, host, errors = open_page(browser, fixtures, book)
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    # Replay the resize observer entry point during the body-less load window.
    assert page.evaluate("""() => {
        const renderer = document.querySelector('foliate-view').renderer
        const doc = renderer.getContents()[0].doc
        const body = doc.body, next = body.nextSibling
        body.remove()
        try { renderer.render(); return true }
        finally { doc.documentElement.insertBefore(body, next) }
    }""")
    original = page.evaluate("""async () => {
        const view = document.querySelector('foliate-view')
        const doc = await view.book.sections[0].createDocument()
        const range = doc.createRange()
        range.selectNodeContents(doc.querySelector('#measure em').firstChild)
        return view.getCFI(0, range)
    }""")
    assert original and original.startswith("epubcfi("), original
    widths = []
    for font, bg, fg in [("literata", "rgb(17, 34, 51)", "rgb(240, 224, 192)"),
                         ("ptserif", "rgb(240, 224, 192)", "rgb(17, 34, 51)")]:
        options = dict(font="/fonts/" + font, bg=bg, fg=fg)
        assert page.evaluate("s => window.trial.configure(s)", options) is True
        wait_ready(page)
        result = page.evaluate("""async () => {
            const doc = document.querySelector('foliate-view').renderer.getContents()[0].doc
            const el = doc.querySelector('#measure em')
            const computed = node => doc.defaultView.getComputedStyle(node)
            const style = computed(el)
            const range = doc.createRange()
            range.selectNodeContents(el)
            el.getBoundingClientRect()
            await doc.fonts.ready
            return [computed(doc.body).backgroundColor, computed(el.parentNode).backgroundColor,
                    style.color, style.fontFamily, style.fontStyle, range.getBoundingClientRect().width]
        }""")
        assert result[:3] == [bg, "rgba(0, 0, 0, 0)", fg], result
        assert "PerigeeTrialFont" in result[3] and result[4] == "italic", result
        assert page.evaluate("""cfi => {
            const view = document.querySelector('foliate-view')
            const doc = view.renderer.getContents()[0].doc
            return view.resolveCFI(cfi).anchor(doc).toString()
        }""", original) == "Проверка оформления"
        widths.append(result[-1])
    assert min(widths) > 0 and abs(widths[0] - widths[1]) > 1, widths
    assert not errors and not host.rejected, (errors, host.rejected)
    context.close()
    print("styled chapter: live theme and nested italic font widths OK", widths)


def test_natural_line_percent(browser, fixtures: Path) -> None:
    # Bundled font metrics at 26px, from hhea/OS2 and FreeType's rounded
    # font->getHeight() (also Chromium line-height: normal):
    #   Literata 1485/1000 * 26 = 38.61 -> 39px
    #   PT Serif 1325/1000 * 26 = 34.45 -> 34px
    # Compact caps natural height at 1.3 em = 33.8px.
    natural = {"literata": 39.0, "ptserif": 34.0}
    size = 26
    compact = size * 1.3
    book = make_spacing_fixture(fixtures)

    def settings(font_key, line):
        return BASE_SETTINGS | {
            "font": f"/fonts/{font_key}",
            "size": size,
            "line": line,
            "spacing": 0,
            "margin": 16,
            "align": "left",
            "hyphenate": False,
            "css": "",
        }

    for font_key, natural_pitch in natural.items():
        context, page, host, errors = open_page(
            browser, fixtures, book, width=500, height=1000
        )
        assert page.evaluate("s => window.trial.open(s, '')",
                             settings(font_key, 1.4)) is True
        wait_ready(page)
        # The old line input still means a CSS multiplier when linePercent is absent.
        assert_spacing_pitch(page, f"{font_key} legacy line=1.4", size * 1.4)
        assert page.evaluate("() => window.trial.configure({line: 1.6})") is True
        wait_ready(page)
        assert_spacing_pitch(page, f"{font_key} legacy configure line=1.6", size * 1.6)

        cases = [
            (100, natural_pitch, True),
            (110, natural_pitch * 1.1, False),
            (80, natural_pitch * 0.8, False),
            (0, min(natural_pitch, compact), False),
        ]
        for percent, expected, allow_normal in cases:
            # linePercent is a percentage of natural height, not of the CSS em;
            # it wins over the legacy line multiplier when both are present.
            assert page.evaluate(
                "s => window.trial.configure(s)", {"linePercent": percent, "line": 1.6}
            ) is True
            wait_ready(page)
            assert_spacing_pitch(
                page,
                f"{font_key} linePercent={percent}",
                expected,
                allow_normal=allow_normal,
            )
        assert any(url.endswith(f"/fonts/{font_key}") for url in host.font_requests), host.font_requests
        assert not host.rejected and not errors, (host.rejected, errors)
        print(
            f"linePercent {font_key}: 100={natural_pitch:g}, "
            f"110={natural_pitch * 1.1:g}, 80={natural_pitch * 0.8:g}, "
            f"compact={min(natural_pitch, compact):g} OK"
        )
        context.close()


    context, page, host, errors = open_page(browser, fixtures, book, width=500, height=1000)
    page.route("**/fonts/broken", lambda route: route.fulfill(
        body=b"invalid font", content_type="font/ttf"))
    broken = settings("broken", 1.4) | {"linePercent": 100}
    assert page.evaluate("s => window.trial.open(s, '')", broken) is True
    wait_ready(page)
    fallback = spacing_metrics(page)
    assert fallback["lines"] >= 4 and min(fallback["pitches"]) > 0, fallback
    assert page.evaluate("() => window.trial.configure({font:'/fonts/literata'})") is True
    wait_ready(page)
    assert_spacing_pitch(page, "recover after invalid font", 39.0)
    assert page.evaluate("s => window.trial.configure(s)", broken) is True
    wait_ready(page)
    assert spacing_metrics(page)["pitches"] == fallback["pitches"]
    assert not errors and not host.rejected, (errors, host.rejected)
    context.close()
    print("undecodable font: open, switch and fallback OK")


def visible_content_text(page):
    return page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            return view.renderer.getContents()
                .map(content => content.doc?.body?.innerText ?? '')
                .filter(text => text.trim())
                .join('\\n')
        }"""
    )


def click_in_visible_content(page, selector):
    return page.evaluate(
        """(selector) => {
            const view = document.querySelector('foliate-view')
            for (const content of view.renderer.getContents()) {
                const doc = content.doc
                const frame = doc?.defaultView?.frameElement
                const rect = frame?.getBoundingClientRect?.()
                if (!doc?.body || !rect || rect.width <= 0 || rect.height <= 0) continue
                const element = doc.querySelector(selector)
                if (element) {
                    element.click()
                    return true
                }
            }
            return false
        }""",
        selector,
    )


def fixed_document(page):
    return page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            const contents = view.renderer.getContents().map(content => {
                const doc = content.doc
                const frame = doc?.defaultView?.frameElement
                const rect = frame?.getBoundingClientRect?.()
                const body = doc?.body
                const p = doc?.querySelector('p')
                const img = doc?.querySelector('img')
                const pStyle = p ? doc.defaultView.getComputedStyle(p) : null
                const bodyStyle = body ? doc.defaultView.getComputedStyle(body) : null
                return {
                    sandbox: frame?.getAttribute('sandbox') ?? null,
                    frame: rect ? {
                        left: rect.left, top: rect.top, right: rect.right, bottom: rect.bottom,
                        width: rect.width, height: rect.height,
                    } : null,
                    styleWidth: frame?.style?.width ?? '',
                    styleHeight: frame?.style?.height ?? '',
                    text: body?.innerText ?? '',
                    rootText: doc?.documentElement?.textContent ?? '',
                    heading: doc?.querySelector('h2')?.textContent ?? '',
                    location: doc?.location?.href ?? '',
                    pFontSize: pStyle?.fontSize ?? '',
                    pColor: pStyle?.color ?? '',
                    bodyColor: bodyStyle?.color ?? '',
                    authoredWidth: bodyStyle?.width ?? '',
                    authoredHeight: bodyStyle?.height ?? '',
                    authoredInlineWidth: body?.style?.width ?? '',
                    authoredInlineHeight: body?.style?.height ?? '',
                    docWidth: doc?.documentElement?.getBoundingClientRect?.().width ?? 0,
                    docHeight: doc?.documentElement?.getBoundingClientRect?.().height ?? 0,
                    image: img ? {
                        alt: img.getAttribute('alt'),
                        src: img.getAttribute('src'),
                        naturalWidth: img.naturalWidth,
                        naturalHeight: img.naturalHeight,
                        complete: img.complete,
                    } : null,
                    cells: [...(doc?.querySelectorAll('th,td') ?? [])].map(el => el.textContent),
                    link: doc?.querySelector('a[href="hill.xhtml#hill"]')?.getAttribute('href') ?? null,
                }
            })
            const visible = contents.find(content =>
                content.frame && content.frame.width > 0 && content.frame.height > 0) ?? null
            return {
                fixed: view.isFixedLayout === true,
                renderer: view.renderer.localName,
                allSandbox: contents.map(content => content.sandbox),
                viewport: { width: window.innerWidth, height: window.innerHeight },
                visible,
            }
        }"""
    )


def visible_frames(page):
    return page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            const frames = []
            for (const content of view.renderer.getContents()) {
                const doc = content.doc
                const frame = doc?.defaultView?.frameElement
                const rect = frame?.getBoundingClientRect?.()
                if (!doc?.body || !rect || rect.width <= 0 || rect.height <= 0) continue
                frames.push({
                    index: content.index,
                    text: doc.body.innerText ?? '',
                    rect: {
                        left: rect.left, top: rect.top, right: rect.right,
                        bottom: rect.bottom, width: rect.width, height: rect.height,
                    },
                })
            }
            return frames
        }"""
    )


def cdp_swipe_path(context, page, x1, y1, x2, y2, steps=8, extra=()):
    cdp = context.new_cdp_session(page)
    cdp.send("Input.dispatchTouchEvent", {
        "type": "touchStart", "touchPoints": [{"x": x1, "y": y1, "id": 1}],
    })
    for index in range(1, steps + 1):
        x = x1 + (x2 - x1) * index / steps
        y = y1 + (y2 - y1) * index / steps
        cdp.send("Input.dispatchTouchEvent", {
            "type": "touchMove", "touchPoints": [{"x": x, "y": y, "id": 1}],
        })
    for x, y in extra:
        cdp.send("Input.dispatchTouchEvent", {
            "type": "touchMove", "touchPoints": [{"x": x, "y": y, "id": 1}],
        })
    cdp.send("Input.dispatchTouchEvent", {"type": "touchEnd", "touchPoints": []})
    cdp.detach()


def cdp_swipe(context, page, x1, y1, x2, y2, steps=8):
    cdp_swipe_path(context, page, x1, y1, x2, y2, steps)


def start_frame_sampler(page):
    page.evaluate(
        """() => {
            if (window.__frameSampler) clearInterval(window.__frameSampler)
            window.__frameSamples = []
            const sample = () => {
                const view = document.querySelector('foliate-view')
                const state = window.trial.state()
                let resolvedIndex = null
                try {
                    resolvedIndex = view.resolveCFI(state.cfi)?.index ?? null
                } catch (_) { /* keep null for invalid CFI */ }
                const visible = view.renderer.getContents().map(content => {
                    const doc = content.doc
                    const frame = doc?.defaultView?.frameElement
                    const rect = frame?.getBoundingClientRect?.()
                    if (!doc?.body || !rect || rect.width <= 0 || rect.height <= 0)
                        return null
                    return { index: content.index, text: doc.body.innerText ?? '' }
                }).filter(Boolean)
                window.__frameSamples.push({
                    cfi: state.cfi,
                    resolvedIndex,
                    error: state.error,
                    rendererIndex: view.renderer.index,
                    visible,
                })
            }
            window.__frameSampler = setInterval(sample, 25)
            sample()
        }"""
    )


def stop_frame_sampler(page):
    return page.evaluate(
        """() => {
            if (window.__frameSampler) clearInterval(window.__frameSampler)
            window.__frameSampler = null
            return window.__frameSamples ?? []
        }"""
    )


def assert_frame_samples_coherent(samples, cfis, markers):
    for sample in samples:
        index = sample["resolvedIndex"]
        assert isinstance(index, int) and 0 <= index < len(markers), (sample, cfis)
        assert sample["rendererIndex"] == index, (sample, index, cfis)
        assert sample["cfi"], sample
        assert sample["visible"], sample
        assert any(markers[index] in item["text"] for item in sample["visible"]), (
            sample, markers[index]
        )
        for other in sample["visible"]:
            assert other["index"] == index, (sample, index, cfis)


def test_fidelity_reflowable(browser, fixtures: Path) -> None:
    fidelity = fixtures / "fidelity"
    context, page, host, errors = open_page(browser, fidelity, "reflowable.epub")
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    opened = wait_ready(page)
    assert opened["title"] == "The Paper Atlas (reflowable)", opened
    assert [item["label"] for item in opened["toc"]] == [
        "Harbour chapter", "Hill chapter",
    ], opened["toc"]
    assert opened["cfi"].startswith("epubcfi("), opened
    document = page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            const contents = view.renderer.getContents()
            const doc = contents[0].doc
            const p = doc.querySelector('p')
            const style = doc.defaultView.getComputedStyle(p)
            return {
                fixed: view.isFixedLayout === true,
                renderer: view.renderer.localName,
                sandbox: doc.defaultView.frameElement.getAttribute('sandbox'),
                text: doc.body.innerText,
                fontSize: style.fontSize,
                color: style.color,
            }
        }"""
    )
    assert document["fixed"] is False and document["renderer"] == "foliate-paginator", document
    assert document["sandbox"] == "allow-same-origin", document
    assert document["fontSize"] == "18px" and document["color"] == "rgb(34, 34, 34)", document
    assert "Harbour chapter" in document["text"] and "Permanent hill marker." not in document["text"], document

    assert click_in_visible_content(page, 'a[href="hill.xhtml#hill"]')
    page.wait_for_function(
        "() => document.querySelector('foliate-view').renderer.getContents()"
        "[0].doc.body.innerText.includes('Permanent hill marker.')",
        timeout=10000,
    )
    moved = state(page)
    assert moved["cfi"] != opened["cfi"], (opened, moved)
    saved_cfi = moved["cfi"]
    assert "Permanent hill marker." in visible_content_text(page)

    page.set_viewport_size({"width": 800, "height": 400})
    page.wait_for_timeout(700)
    rotated = state(page)
    assert rotated["cfi"] == saved_cfi, (saved_cfi, rotated)
    assert "Permanent hill marker." in visible_content_text(page)
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    context, page, host, errors = open_page(browser, fidelity, "reflowable.epub")
    assert page.evaluate("([s, c]) => window.trial.open(s, c)",
                         [BASE_SETTINGS, saved_cfi]) is True
    restored = wait_ready(page)
    assert restored["cfi"] == saved_cfi, (saved_cfi, restored)
    assert "Permanent hill marker." in visible_content_text(page)
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()
    print("fidelity reflowable EPUB: open, link, rotation, restart OK")


def test_fixed_layout_pair(browser, fixtures: Path) -> None:
    fidelity = fixtures / "fidelity"
    context, page, host, errors = open_page(browser, fidelity, "fixed.epub")
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    opened = wait_ready(page)
    assert opened["title"] == "The Paper Atlas (fixed)", opened
    assert [item["label"] for item in opened["toc"]] == [
        "Harbour chapter", "Hill chapter",
    ], opened["toc"]
    assert opened["cfi"].startswith("epubcfi("), opened

    document = fixed_document(page)
    assert document["fixed"] is True and document["renderer"] == "foliate-fxl", document
    assert document["allSandbox"] and all(
        sandbox == "allow-same-origin" for sandbox in document["allSandbox"]
    ), document
    visible = document["visible"]
    assert visible is not None, document
    assert visible["sandbox"] == "allow-same-origin", visible
    assert "Harbour chapter" in visible["text"], visible["text"][:160]
    assert "Permanent hill marker." not in visible["text"], visible["text"][:160]
    # Authored layout stays in force: the fixture's viewport and default
    # typography win over the reader's reflowable settings (18 px, #222).
    assert visible["authoredWidth"] == "640px", visible
    assert visible["authoredHeight"] == "800px", visible
    assert visible["pFontSize"] == "16px", visible
    assert visible["pColor"] == "rgb(0, 0, 0)", visible
    assert abs(visible["docWidth"] / visible["docHeight"] - 640 / 800) < 0.05, visible
    frame = visible["frame"]
    assert frame["width"] > 0 and frame["height"] > 0, frame
    assert frame["left"] >= -0.5 and frame["top"] >= -0.5, frame
    assert frame["right"] <= document["viewport"]["width"] + 0.5, (frame, document["viewport"])
    assert frame["bottom"] <= document["viewport"]["height"] + 0.5, (frame, document["viewport"])
    assert abs(frame["width"] / frame["height"] - 640 / 800) < 0.05, frame
    assert visible["image"]["alt"] == "Red and blue atlas tile", visible["image"]
    assert visible["image"]["naturalWidth"] == 120 and visible["image"]["naturalHeight"] == 60, visible["image"]
    assert visible["cells"] == ["Harbour", "Depth", "West", "10 m"], visible["cells"]
    assert visible["location"].startswith("blob:"), visible["location"]
    assert visible["link"] == "hill.xhtml#hill", visible

    # Reader settings do not reflow a fixed-layout page or move its position.
    assert page.evaluate("() => window.trial.configure({size: 26, fg: '#f0e0c0', bg: '#112233'})") is True
    configured_state = state(page)
    assert configured_state["cfi"] == opened["cfi"], (opened, configured_state)
    configured = fixed_document(page)["visible"]
    assert configured["pFontSize"] == "16px" and configured["pColor"] == "rgb(0, 0, 0)", configured
    assert configured["authoredWidth"] == "640px", configured

    assert click_in_visible_content(page, 'a[href="hill.xhtml#hill"]'), "internal link missing"
    page.wait_for_function(
        "() => document.querySelector('foliate-view').renderer.getContents()"
        ".some(content => content.doc?.body?.innerText.includes('Permanent hill marker.'))",
        timeout=10000,
    )
    moved = state(page)
    assert moved["cfi"] != opened["cfi"], (opened, moved)
    hill = fixed_document(page)["visible"]
    assert hill is not None and "Permanent hill marker." in hill["text"], hill
    assert hill["sandbox"] == "allow-same-origin", hill
    saved_cfi = moved["cfi"]

    page.set_viewport_size({"width": 800, "height": 400})
    page.wait_for_timeout(700)
    rotated_state = state(page)
    assert rotated_state["cfi"] == saved_cfi, (saved_cfi, rotated_state)
    rotated = fixed_document(page)
    assert rotated["visible"] is not None and "Permanent hill marker." in rotated["visible"]["text"], rotated
    rotated_frame = rotated["visible"]["frame"]
    assert rotated_frame["width"] > 0 and rotated_frame["height"] > 0, rotated_frame
    assert abs(rotated_frame["width"] / rotated_frame["height"] - 640 / 800) < 0.05, rotated_frame
    assert rotated["visible"]["pFontSize"] == "16px", rotated["visible"]
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    context, page, host, errors = open_page(browser, fidelity, "fixed.epub")
    assert page.evaluate("([s, c]) => window.trial.open(s, c)",
                         [BASE_SETTINGS, saved_cfi]) is True
    restored = wait_ready(page)
    assert restored["cfi"] == saved_cfi, (saved_cfi, restored)
    restored_doc = fixed_document(page)
    assert restored_doc["visible"] is not None, restored_doc
    assert "Permanent hill marker." in restored_doc["visible"]["text"], restored_doc["visible"]["text"]
    assert restored_doc["visible"]["sandbox"] == "allow-same-origin", restored_doc
    assert restored_doc["visible"]["pFontSize"] == "16px", restored_doc["visible"]
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()
    print("fidelity fixed-layout EPUB: open, authored layout, link, rotation, restart OK")


def wait_fixed_text(page, text):
    page.wait_for_function(
        """(text) => {
            const view = document.querySelector('foliate-view')
            return view.renderer.getContents().some(content => {
                const doc = content.doc
                const frame = doc?.defaultView?.frameElement
                const rect = frame?.getBoundingClientRect?.()
                return rect && rect.width > 0 && rect.height > 0
                    && (doc.body?.innerText ?? '').includes(text)
            })
        }""",
        arg=text,
        timeout=10000,
    )


def fixed_link_point(page, selector):
    return page.evaluate(
        """(selector) => {
            const view = document.querySelector('foliate-view')
            for (const content of view.renderer.getContents()) {
                const doc = content.doc
                const frame = doc?.defaultView?.frameElement
                const rect = frame?.getBoundingClientRect?.()
                if (!doc?.documentElement || !rect
                    || rect.width <= 0 || rect.height <= 0) continue
                const link = doc.querySelector(selector)
                if (!link) continue
                const box = link.getBoundingClientRect()
                const scaleX = doc.defaultView.innerWidth > 0
                    ? rect.width / doc.defaultView.innerWidth : 1
                const scaleY = doc.defaultView.innerHeight > 0
                    ? rect.height / doc.defaultView.innerHeight : 1
                return {
                    x: rect.left + (box.left + box.width / 2) * scaleX,
                    y: rect.top + (box.top + box.height / 2) * scaleY,
                }
            }
            return null
        }""",
        selector,
    )


def test_fixed_layout_tap_zones(browser, fixtures: Path) -> None:
    fidelity = fixtures / "fidelity"
    context, page, host, errors = open_page(
        browser, fidelity, "fixed.epub", has_touch=True
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    opened = wait_ready(page)
    document = fixed_document(page)
    visible = document["visible"]
    assert visible is not None, document
    frame = visible["frame"]
    # The fixed page is CSS-scaled from its 640x800 viewport to the window.
    assert abs(frame["width"] / visible["docWidth"] - 400 / 640) < 0.02, (frame, visible["docWidth"])
    assert "Harbour chapter" in visible["text"], visible["text"][:160]
    center_x = frame["left"] + frame["width"] / 2
    center_y = frame["top"] + frame["height"] / 2

    # A centre tap in the scaled iframe opens the menu and must not turn the page.
    page.touchscreen.tap(center_x, center_y)
    page.wait_for_timeout(200)
    tapped = state(page)
    assert tapped["menu"] == 1, tapped
    assert tapped["cfi"] == opened["cfi"], (opened, tapped)
    assert "Harbour chapter" in visible_content_text(page)
    assert "Permanent hill marker." not in visible_content_text(page)
    page.touchscreen.tap(center_x, center_y)
    page.wait_for_timeout(200)
    twice = state(page)
    assert twice["menu"] == 2, twice
    assert twice["cfi"] == opened["cfi"], (opened, twice)
    assert "Harbour chapter" in visible_content_text(page)

    # The actual link hit target (not element.click()) navigates in the scaled page.
    point = fixed_link_point(page, 'a[href="hill.xhtml#hill"]')
    assert point is not None, point
    page.touchscreen.tap(point["x"], point["y"])
    wait_fixed_text(page, "Permanent hill marker.")
    linked = state(page)
    assert linked["cfi"] != opened["cfi"], (opened, linked)
    assert linked["menu"] == 2, linked

    # Edge taps keep the normal page-turn zones in the scaled fixed page.
    hill_frame = fixed_document(page)["visible"]["frame"]
    page.touchscreen.tap(
        hill_frame["left"] + hill_frame["width"] * 0.1,
        hill_frame["top"] + hill_frame["height"] / 2,
    )
    wait_fixed_text(page, "Harbour chapter")
    back = state(page)
    assert back["menu"] == 2, back
    assert "Permanent hill marker." not in visible_content_text(page)
    harbour_frame = fixed_document(page)["visible"]["frame"]
    page.touchscreen.tap(
        harbour_frame["left"] + harbour_frame["width"] * 0.9,
        harbour_frame["top"] + harbour_frame["height"] / 2,
    )
    wait_fixed_text(page, "Permanent hill marker.")
    assert state(page)["menu"] == 2, state(page)

    # The same mapping applies to mouse events on the scaled iframe.
    page.mouse.click(center_x, center_y)
    page.wait_for_timeout(200)
    mouse = state(page)
    assert mouse["menu"] == 3, mouse
    assert "Permanent hill marker." in visible_content_text(page)
    assert not host.rejected and not errors, (host.rejected, errors)
    print("fixed-layout scaled taps: menu, link, page turns OK")
    context.close()


def install_relocation_trace(page):
    page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            if (window.__relocationListener) {
                view.removeEventListener('relocate', window.__relocationListener)
            }
            window.__relocations = []
            window.__relocationListener = () => {
                const view = document.querySelector('foliate-view')
                const visible = view.renderer.getContents().filter(content => {
                    const frame = content.doc?.defaultView?.frameElement
                    const rect = frame?.getBoundingClientRect?.()
                    return rect && rect.width > 0 && rect.height > 0
                })
                window.__relocations.push({
                    cfi: window.trial.state().cfi,
                    rendererIndex: view.renderer.index,
                    visible: visible.map(content =>
                        content.doc?.body?.innerText
                        ?? content.doc?.documentElement?.textContent ?? ''),
                })
            }
            view.addEventListener('relocate', window.__relocationListener)
        }"""
    )


def clear_relocations(page):
    page.evaluate("() => { window.__relocations = [] }")


def relocation_events(page):
    return page.evaluate("() => window.__relocations")


def cfi_for_sections(page):
    return page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            return view.book.sections.map((_, index) => view.getCFI(index))
        }"""
    )


def assert_relocations_coherent(events, cfis, markers):
    for event in events:
        matches = [index for index, cfi in enumerate(cfis) if cfi == event["cfi"]]
        assert len(matches) == 1, (event, cfis)
        index = matches[0]
        assert event["rendererIndex"] == index, (event, index, cfis)
        assert any(markers[index] in text for text in event["visible"]), (
            event, markers[index], event["visible"]
        )


def set_section_load_delays(page, delays):
    page.evaluate(
        """(delays) => {
            const view = document.querySelector('foliate-view')
            const sections = view.book.sections
            if (!window.__originalSectionLoads) {
                window.__originalSectionLoads = sections.map(
                    section => section.load.bind(section))
            }
            sections.forEach((section, index) => {
                const original = window.__originalSectionLoads[index]
                const delay = delays[index] || 0
                section.load = async () => {
                    if (delay) await new Promise(resolve => setTimeout(resolve, delay))
                    return original()
                }
            })
        }""",
        delays,
    )


def click_selectors_in_visible_content(page, selectors):
    return page.evaluate(
        """(selectors) => {
            const view = document.querySelector('foliate-view')
            const content = view.renderer.getContents().find(content => {
                const frame = content.doc?.defaultView?.frameElement
                const rect = frame?.getBoundingClientRect?.()
                return rect && rect.width > 0 && rect.height > 0
            })
            if (!content) return false
            for (const selector of selectors) {
                const element = content.doc.querySelector(selector)
                if (!element) return false
                element.click()
            }
            return true
        }""",
        selectors,
    )


def all_frame_styles(page):
    return page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            return view.renderer.getContents().map(content => {
                const frame = content.doc?.defaultView?.frameElement
                return {
                    width: frame?.style?.width ?? '',
                    height: frame?.style?.height ?? '',
                }
            })
        }"""
    )


def test_fixed_layout_same_spread_and_restore(browser, fixtures: Path) -> None:
    fixed = fixtures / "fixed-spreads"
    context, page, host, errors = open_page(
        browser, fixed, "spreads.epub", width=400, height=800
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    install_relocation_trace(page)
    cfis = cfi_for_sections(page)
    assert len(cfis) == 4 and len(set(cfis)) == 4, cfis

    assert page.evaluate("() => window.trial.go('s1.xhtml')") is True
    wait_fixed_text(page, "Left leaf marker")
    page.wait_for_function(
        "cfi => window.trial.state().cfi === cfi", arg=cfis[1]
    )
    assert "Left leaf marker" in fixed_document(page)["visible"]["text"]

    # Same-spread link in portrait: persist the right leaf as the current side
    # and emit relocate, so rotation and restart keep the target visible.
    clear_relocations(page)
    assert click_in_visible_content(page, '#to-right')
    wait_fixed_text(page, "Right leaf marker")
    page.wait_for_function(
        "cfi => window.trial.state().cfi === cfi", arg=cfis[2]
    )
    visible = fixed_document(page)["visible"]
    assert "Right leaf marker" in visible["text"], visible
    assert "Left leaf marker" not in visible["text"], visible
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 2
    events = relocation_events(page)
    assert events and events[-1]["cfi"] == cfis[2], events
    assert_relocations_coherent(events, cfis, FIXED_MARKERS)

    page.set_viewport_size({"width": 800, "height": 400})
    page.wait_for_timeout(500)
    assert state(page)["cfi"] == cfis[2], state(page)
    landscape = fixed_document(page)
    assert landscape["visible"] is not None
    assert landscape["visible"]["frame"]["width"] > 0, landscape
    assert landscape["visible"]["frame"]["height"] > 0, landscape

    page.set_viewport_size({"width": 400, "height": 800})
    page.wait_for_timeout(500)
    assert state(page)["cfi"] == cfis[2], state(page)
    portrait = fixed_document(page)["visible"]
    assert "Right leaf marker" in portrait["text"], portrait
    assert "Left leaf marker" not in portrait["text"], portrait
    assert not host.rejected and not errors, (host.rejected, errors)
    saved_cfi = state(page)["cfi"]
    context.close()

    context, page, host, errors = open_page(
        browser, fixed, "spreads.epub", width=400, height=800
    )
    assert page.evaluate("([s, c]) => window.trial.open(s, c)",
                         [BASE_SETTINGS, saved_cfi]) is True
    restored = wait_ready(page)
    assert restored["cfi"] == saved_cfi, (restored, saved_cfi)
    restored_visible = fixed_document(page)["visible"]
    assert "Right leaf marker" in restored_visible["text"], restored_visible
    assert "Left leaf marker" not in restored_visible["text"], restored_visible

    # The opposite same-spread link (right leaf back to left leaf) persists too.
    assert click_in_visible_content(page, '#to-left')
    wait_fixed_text(page, "Left leaf marker")
    page.wait_for_function(
        "cfi => window.trial.state().cfi === cfi", arg=cfis[1]
    )
    back_left = fixed_document(page)["visible"]
    assert "Left leaf marker" in back_left["text"], back_left
    assert "Right leaf marker" not in back_left["text"], back_left

    # Normal cross-spread navigation still works from the same-spread link.
    assert page.evaluate("() => window.trial.go('s1.xhtml')") is True
    wait_fixed_text(page, "Left leaf marker")
    assert click_in_visible_content(page, '#to-last')
    wait_fixed_text(page, "Last section marker")
    page.wait_for_function(
        "cfi => window.trial.state().cfi === cfi", arg=cfis[3]
    )
    cross = fixed_document(page)["visible"]
    assert "Last section marker" in cross["text"], cross
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 3
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()
    print("fixed-layout same-spread link, rotate, restart and cross-spread OK")


def test_fixed_layout_internal_link_queue(browser, fixtures: Path) -> None:
    fixed = fixtures / "fixed-spreads"
    context, page, host, errors = open_page(
        browser, fixed, "spreads.epub", width=400, height=800
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    install_relocation_trace(page)
    cfis = cfi_for_sections(page)

    def go_to_start():
        set_section_load_delays(page, {})
        assert page.evaluate("() => window.trial.go('s1.xhtml')") is True
        wait_fixed_text(page, "Left leaf marker")
        page.wait_for_function(
            "cfi => window.trial.state().cfi === cfi", arg=cfis[1]
        )
        clear_relocations(page)

    # Slow first link then fast second link: queue order is FIFO, so the
    # second target wins and every relocate matches the visible leaf.
    go_to_start()
    set_section_load_delays(page, {0: 500, 3: 30})
    assert click_selectors_in_visible_content(page, ['#to-first', '#to-last'])
    page.wait_for_function(
        "([cfi, count]) => window.trial.state().cfi === cfi"
        " && window.__relocations.length >= count",
        arg=[cfis[3], 2], timeout=15000,
    )
    final = fixed_document(page)["visible"]
    assert "Last section marker" in final["text"], final
    assert "First section marker" not in final["text"], final
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 3
    events = relocation_events(page)
    assert [event["cfi"] for event in events] == [cfis[0], cfis[3]], events
    assert_relocations_coherent(events, cfis, FIXED_MARKERS)

    # Fast first then slow second: same FIFO result and no stale visible page
    # paired with the newer CFI during the overlapping loads.
    go_to_start()
    set_section_load_delays(page, {0: 30, 3: 400})
    assert click_selectors_in_visible_content(page, ['#to-last', '#to-first'])
    page.wait_for_function(
        "([cfi, count]) => window.trial.state().cfi === cfi"
        " && window.__relocations.length >= count",
        arg=[cfis[0], 2], timeout=15000,
    )
    final = fixed_document(page)["visible"]
    assert "First section marker" in final["text"], final
    assert "Last section marker" not in final["text"], final
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 0
    events = relocation_events(page)
    assert [event["cfi"] for event in events] == [cfis[3], cfis[0]], events
    assert_relocations_coherent(events, cfis, FIXED_MARKERS)

    # Repeated requests to the same target stay coherent and leave the last
    # requested page visible with its own CFI.
    go_to_start()
    set_section_load_delays(page, {3: 150})
    assert click_selectors_in_visible_content(page, ['#to-last', '#to-last'])
    page.wait_for_function(
        "([cfi, count]) => window.trial.state().cfi === cfi"
        " && window.__relocations.length >= count",
        arg=[cfis[3], 1], timeout=15000,
    )
    page.wait_for_timeout(500)
    final = fixed_document(page)["visible"]
    assert "Last section marker" in final["text"], final
    assert state(page)["cfi"] == cfis[3], state(page)
    assert_relocations_coherent(
        relocation_events(page), cfis, FIXED_MARKERS
    )

    # A live reader action queued behind a slow link runs after it, so the
    # final visible page and CFI belong to the combined request order.
    go_to_start()
    set_section_load_delays(page, {0: 400})
    assert page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            const content = view.renderer.getContents().find(content => {
                const frame = content.doc?.defaultView?.frameElement
                const rect = frame?.getBoundingClientRect?.()
                return rect && rect.width > 0 && rect.height > 0
            })
            content.doc.querySelector('#to-first').click()
            return window.trial.next()
        }"""
    ) is True
    page.wait_for_function(
        "([cfi, count]) => window.trial.state().cfi === cfi"
        " && window.__relocations.length >= count",
        arg=[cfis[1], 2], timeout=15000,
    )
    final = fixed_document(page)["visible"]
    assert "Left leaf marker" in final["text"], final
    assert state(page)["cfi"] == cfis[1], state(page)
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 1
    assert_relocations_coherent(
        relocation_events(page), cfis, FIXED_MARKERS
    )

    go_to_start()
    set_section_load_delays(page, {0: 350})
    assert page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            const content = view.renderer.getContents().find(content => {
                const frame = content.doc?.defaultView?.frameElement
                const rect = frame?.getBoundingClientRect?.()
                return rect && rect.width > 0 && rect.height > 0
            })
            content.doc.querySelector('#to-first').click()
            return window.trial.configure({size: 26})
        }"""
    ) is True
    page.wait_for_function(
        "cfi => window.trial.state().cfi === cfi", arg=cfis[0], timeout=15000
    )
    final = fixed_document(page)["visible"]
    assert "First section marker" in final["text"], final
    assert final["pFontSize"] == "16px", final
    assert_relocations_coherent(
        relocation_events(page), cfis, FIXED_MARKERS
    )
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()
    print("fixed-layout internal link queue: overlapping, repeated and live actions OK")


def test_fixed_layout_authored_sizing(browser, fixtures: Path) -> None:
    sizing = fixtures / "fixed-sizing"
    body = '<h2>Authored fixed marker</h2>'
    xhtml_cases = [
        ("normal.epub", "width=640,height=800"),
        ("spaced.epub", "width = 640, height = 800"),
        ("semicolon.epub", "width=640; height=800"),
    ]
    for name, viewport in xhtml_cases:
        make_fixed_xhtml_fixture(
            sizing, name, viewport=viewport,
            sections=[("c1", "c1.xhtml", body)], title="Fixed Sizing Fixture"
        )
        context, page, host, errors = open_page(
            browser, sizing, name, width=400, height=800
        )
        assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
        wait_ready(page)
        document = fixed_document(page)
        visible = document["visible"]
        assert visible is not None, document
        assert visible["styleWidth"] == "640px", (name, visible)
        assert visible["styleHeight"] == "800px", (name, visible)
        assert "NaN" not in visible["styleWidth"] + visible["styleHeight"], visible
        assert abs(visible["frame"]["width"] / visible["frame"]["height"] - 640 / 800) < 0.05, (
            name, visible["frame"]
        )
        assert "Authored fixed marker" in visible["text"], visible
        for style in all_frame_styles(page):
            assert "NaN" not in style["width"] + style["height"], (name, style)
        assert not host.rejected and not errors, (name, host.rejected, errors)
        context.close()

    svg_cases = [
        ("svg-space.epub", "0 0 640 800", 640, 800),
        ("svg-comma.epub", "0,0,640,800", 640, 800),
        ("svg-comma-spaces.epub", "0, 0, 640, 800", 640, 800),
        ("svg-exponent.epub", "0 0 1.6e3 8e2", 1600, 800),
        ("svg-exponent-sign.epub", "-1.5e1,-2e1,+6.4E2,8.0e2", 640, 800),
    ]
    for name, viewbox, expected_width, expected_height in svg_cases:
        make_fixed_svg_fixture(
            sizing, name, viewbox=viewbox, title="Fixed SVG Fixture"
        )
        context, page, host, errors = open_page(
            browser, sizing, name, width=400, height=800
        )
        assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
        wait_ready(page)
        document = fixed_document(page)
        visible = document["visible"]
        assert visible is not None, document
        assert visible["styleWidth"] == f"{expected_width}px", (name, visible)
        assert visible["styleHeight"] == f"{expected_height}px", (name, visible)
        assert "NaN" not in visible["styleWidth"] + visible["styleHeight"], visible
        assert abs(
            visible["frame"]["width"] / visible["frame"]["height"]
            - expected_width / expected_height
        ) < 0.05, (name, visible["frame"])
        assert "SVG fixed page" in visible["rootText"], visible
        for style in all_frame_styles(page):
            assert "NaN" not in style["width"] + style["height"], (name, style)
        assert not host.rejected and not errors, (name, host.rejected, errors)
        context.close()

    make_fixed_xhtml_fixture(
        sizing, "malformed-meta.epub", viewport="width=,height=oops",
        sections=[("c1", "c1.xhtml", body)], title="Malformed Viewport Fixture"
    )
    context, page, host, errors = open_page(
        browser, sizing, "malformed-meta.epub", width=400, height=800
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    visible = fixed_document(page)["visible"]
    assert visible is not None, visible
    assert visible["styleWidth"] == "1000px", visible
    assert visible["styleHeight"] == "2000px", visible
    assert "NaN" not in visible["styleWidth"] + visible["styleHeight"], visible
    assert abs(visible["frame"]["width"] / visible["frame"]["height"] - 1000 / 2000) < 0.05, (
        visible["frame"]
    )
    assert "Authored fixed marker" in visible["text"], visible
    for style in all_frame_styles(page):
        assert "NaN" not in style["width"] + style["height"], style
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    malformed_svg_cases = [
        ("malformed-svg.epub", "0,0,640"),
        ("malformed-svg-exponent.epub", "0 0 1e 8e2"),
        ("malformed-svg-zero.epub", "0 0 0 800"),
        ("malformed-svg-negative.epub", "0 0 640 -800"),
    ]
    for name, viewbox in malformed_svg_cases:
        make_fixed_svg_fixture(
            sizing, name, viewbox=viewbox,
            title="Malformed SVG Fixture"
        )
        context, page, host, errors = open_page(
            browser, sizing, name, width=400, height=800
        )
        assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
        wait_ready(page)
        visible = fixed_document(page)["visible"]
        assert visible is not None, (name, visible)
        assert visible["styleWidth"] == "1000px", (name, visible)
        assert visible["styleHeight"] == "2000px", (name, visible)
        assert "NaN" not in visible["styleWidth"] + visible["styleHeight"], (name, visible)
        assert "SVG fixed page" in visible["rootText"], (name, visible)
        for style in all_frame_styles(page):
            assert "NaN" not in style["width"] + style["height"], (name, style)
        assert not host.rejected and not errors, (name, host.rejected, errors)
        context.close()
    print("fixed-layout authored viewport/viewBox sizing and malformed fallbacks OK")


def test_fixed_layout_centered_spreads(browser, fixtures: Path) -> None:
    fixed = fixtures / "fixed-centers"
    make_fixed_centers_fixture(fixed)
    context, page, host, errors = open_page(
        browser, fixed, "centers.epub", width=400, height=800
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    opened = wait_ready(page)
    install_relocation_trace(page)
    cfis = cfi_for_sections(page)
    assert len(cfis) == 6 and len(set(cfis)) == 6, cfis
    markers = [
        "Center zero marker",
        "Center one marker",
        "Left leaf marker",
        "Right leaf marker",
        "Center four marker",
        "Left five marker",
    ]

    def assert_section(index: int) -> None:
        wait_fixed_text(page, markers[index])
        page.wait_for_function(
            "cfi => window.trial.state().cfi === cfi", arg=cfis[index]
        )
        visible = fixed_document(page)["visible"]
        assert visible is not None and markers[index] in visible["text"], (
            index, visible
        )
        assert page.evaluate(
            "() => document.querySelector('foliate-view').renderer.index"
        ) == index

    assert opened["cfi"] == cfis[0], (opened, cfis)
    assert_section(0)  # TOC/text start is the first centered page.

    # Both consecutive centered items and a later centered page are reachable.
    for index in (0, 1, 4):
        assert page.evaluate("href => window.trial.go(href)", f"s{index}.xhtml")
        assert_section(index)

    # Consecutive centers, then mixed left/right placements, then center again.
    assert page.evaluate("() => window.trial.go('s0.xhtml')")
    assert_section(0)
    for index in (1, 2, 3, 4, 5):
        assert page.evaluate("() => window.trial.next()") is True
        assert_section(index)
    assert page.evaluate("() => window.trial.prev()") is True
    assert_section(4)

    # The second consecutive centered page also goes back to the first center.
    assert page.evaluate("() => window.trial.go('s1.xhtml')")
    assert_section(1)
    assert page.evaluate("() => window.trial.prev()") is True
    assert_section(0)
    assert_relocations_coherent(relocation_events(page), cfis, markers)
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()
    print("fixed-layout centered spreads: consecutive/mixed neighbors OK")


def test_svg_xlink_links(browser, fixtures: Path) -> None:
    xlinks = fixtures / "svg-xlinks"
    make_svg_xlink_fixtures(xlinks)

    def link_info(page, selector):
        return page.evaluate(
            """(selector) => {
                const view = document.querySelector('foliate-view')
                const content = view.renderer.getContents().find(content => {
                    const doc = content.doc
                    const frame = doc?.defaultView?.frameElement
                    const rect = frame?.getBoundingClientRect?.()
                    return doc && rect && rect.width > 0 && rect.height > 0
                })
                const link = content.doc.querySelector(selector)
                return {
                    href: link?.getAttributeNS(
                        'http://www.w3.org/1999/xlink', 'href') ?? null,
                    sandbox: content.doc.defaultView.frameElement.getAttribute('sandbox'),
                }
            }""",
            selector,
        )

    context, page, host, errors = open_page(
        browser, xlinks, "fixed-xlink.epub", has_touch=True
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    opened = wait_ready(page)
    fixed_link = link_info(page, "#svg-target-link")
    assert fixed_link["href"] == "page1.xhtml", fixed_link
    assert fixed_link["sandbox"] == "allow-same-origin", fixed_link
    point = fixed_link_point(page, "a#svg-target-link rect")
    assert point is not None, point
    page.touchscreen.tap(point["x"], point["y"])
    wait_fixed_text(page, "SVG target marker")
    moved = state(page)
    assert moved["cfi"] != opened["cfi"], (opened, moved)
    assert moved["menu"] == 0, moved
    saved_cfi = moved["cfi"]
    context.close()

    context, page, host, errors = open_page(browser, xlinks, "fixed-xlink.epub")
    assert page.evaluate(
        "([s, c]) => window.trial.open(s, c)", [BASE_SETTINGS, saved_cfi]
    ) is True
    restored = wait_ready(page)
    assert restored["cfi"] == saved_cfi, (saved_cfi, restored)
    visible = fixed_document(page)["visible"]
    assert visible is not None and "SVG target marker" in visible["text"], visible
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    # Neighboring reflowable path: inline SVG xlink link through the paginator.
    context, page, host, errors = open_page(
        browser, xlinks, "reflow-xlink.epub", has_touch=True
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    opened = wait_ready(page)
    inline_link = link_info(page, "#inline-svg-link")
    assert inline_link["href"] == "c2.xhtml", inline_link
    assert inline_link["sandbox"] == "allow-same-origin", inline_link
    point = fixed_link_point(page, "a#inline-svg-link rect")
    assert point is not None, point
    page.touchscreen.tap(point["x"], point["y"])
    wait_range_text(page, "Inline SVG target marker")
    moved = state(page)
    assert moved["cfi"] != opened["cfi"], (opened, moved)
    assert moved["menu"] == 0, moved
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()
    print("SVG xlink internal links: fixed and reflowable controlled navigation OK")


def test_repeated_spine_cfi(browser, fixtures: Path) -> None:
    repeated = fixtures / "repeated"
    make_repeated_spine_fixture(repeated)
    context, page, host, errors = open_page(browser, repeated, "repeated.epub")
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    cfis = cfi_for_sections(page)
    assert len(cfis) == 3 and len(set(cfis)) == 3, cfis
    resolved = page.evaluate(
        """cfis => cfis.map(cfi =>
            document.querySelector('foliate-view').resolveCFI(cfi).index)""",
        cfis,
    )
    assert resolved == [0, 1, 2], (cfis, resolved)
    first_cfi, middle_cfi, third_cfi = cfis
    assert middle_cfi.startswith("epubcfi("), middle_cfi
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    # Restoring the third spine occurrence must render index 2, not index 0.
    context, page, host, errors = open_page(browser, repeated, "repeated.epub")
    assert page.evaluate(
        "([s, c]) => window.trial.open(s, c)", [BASE_SETTINGS, third_cfi]
    ) is True
    restored = wait_ready(page)
    assert restored["cfi"] == third_cfi, (restored, third_cfi)
    wait_fixed_text(page, "Repeated A marker")
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 2
    visible = fixed_document(page)["visible"]
    assert visible is not None and "Repeated A marker" in visible["text"], visible
    # Previous from the third occurrence (not the first) reaches B.
    assert page.evaluate("() => window.trial.prev()") is True
    wait_fixed_text(page, "Middle B marker")
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 1
    assert page.evaluate("() => window.trial.next()") is True
    wait_fixed_text(page, "Repeated A marker")
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 2
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    # The first occurrence still resolves to index 0 and advances to B.
    context, page, host, errors = open_page(browser, repeated, "repeated.epub")
    assert page.evaluate(
        "([s, c]) => window.trial.open(s, c)", [BASE_SETTINGS, first_cfi]
    ) is True
    restored = wait_ready(page)
    assert restored["cfi"] == first_cfi, (restored, first_cfi)
    wait_fixed_text(page, "Repeated A marker")
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 0
    assert page.evaluate("() => window.trial.next()") is True
    wait_fixed_text(page, "Middle B marker")
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 1
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()
    print("repeated spine CFI: third and first occurrences restore/navigate OK")


def test_mixed_layout_epub(browser, fixtures: Path) -> None:
    mixed = fixtures / "mixed-layout"
    make_mixed_layout_fixture(mixed)
    context, page, host, errors = open_page(
        browser, mixed, "mixed.epub", width=400, height=800
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    opened = wait_ready(page)
    assert opened["title"] == "Mixed Layout Fixture", opened
    info = page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            return {
                mixed: view.isMixedLayout === true,
                fixed: view.isFixedLayout === true,
                renderer: view.renderer.localName,
                layouts: view.book.sections.map(section => section.layout),
            }
        }"""
    )
    assert info == {
        "mixed": True,
        "fixed": False,
        "renderer": "foliate-mixed",
        "layouts": ["pre-paginated", "reflowable", "pre-paginated"],
    }, info

    wait_fixed_text(page, "Fixed intro marker")
    intro = fixed_document(page)["visible"]
    assert intro is not None, intro
    assert intro["authoredWidth"] == "640px", intro
    assert intro["sandbox"] == "allow-same-origin", intro
    assert "Fixed intro marker" in intro["text"], intro
    fixed_style = page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            const content = view.renderer.getContents().find(content => {
                const frame = content.doc?.defaultView?.frameElement
                const rect = frame?.getBoundingClientRect?.()
                return rect && rect.width > 0 && rect.height > 0
            })
            const doc = content.doc
            const heading = doc.querySelector('h2')
            return {
                fontSize: doc.defaultView.getComputedStyle(heading).fontSize,
                color: doc.defaultView.getComputedStyle(heading).color,
                ownerStyle: !!doc.querySelector('style[data-trial-owner]'),
            }
        }"""
    )
    assert fixed_style == {
        "fontSize": "32px",
        "color": "rgb(0, 0, 0)",
        "ownerStyle": False,
    }, fixed_style

    # Forward crossing: fixed intro -> reflowable first page.
    assert page.evaluate("() => window.trial.next()") is True
    wait_range_text(page, "Reflowable middle marker")
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.getContents()[0].index"
    ) == 1
    reflow = page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            const content = view.renderer.getContents()[0]
            const doc = content.doc
            const p = doc.querySelector('p')
            return {
                index: content.index,
                fontSize: doc.defaultView.getComputedStyle(p).fontSize,
                color: doc.defaultView.getComputedStyle(p).color,
                sandbox: doc.defaultView.frameElement.getAttribute('sandbox'),
            }
        }"""
    )
    assert reflow["index"] == 1, reflow
    assert reflow["fontSize"] == "18px", reflow
    assert reflow["color"] == "rgb(34, 34, 34)", reflow
    assert reflow["sandbox"] == "allow-same-origin", reflow

    # Page through the entire reflowable item instead of skipping it.
    saw_end = False
    for _ in range(30):
        visible = visible_text(page)
        assert "Fixed outro marker" not in visible, visible
        if "Reflowable end marker" in visible:
            saw_end = True
            break
        assert page.evaluate(
            "() => document.querySelector('foliate-view').renderer.getContents()[0].index"
        ) == 1
        assert page.evaluate("() => window.trial.next()") is True
    assert saw_end, visible_text(page)
    saved_reflow_cfi = state(page)["cfi"]

    # Forward crossing after the last reflowable page enters the fixed outro.
    assert page.evaluate("() => window.trial.next()") is True
    wait_fixed_text(page, "Fixed outro marker")
    outro = fixed_document(page)["visible"]
    assert outro is not None and "Fixed outro marker" in outro["text"], outro
    assert outro["authoredWidth"] == "640px", outro
    assert outro["sandbox"] == "allow-same-origin", outro

    # Backward crossing from fixed outro lands on the reflowable end page.
    assert page.evaluate("() => window.trial.prev()") is True
    wait_range_text(page, "Reflowable end marker")
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.getContents()[0].index"
    ) == 1
    assert "Reflowable middle marker" not in visible_text(page), visible_text(page)

    # Walk back through the reflowable pages without skipping to fixed intro.
    saw_start = False
    for _ in range(30):
        visible = visible_text(page)
        assert "Fixed intro marker" not in visible, visible
        if "Reflowable middle marker" in visible:
            saw_start = True
            break
        assert page.evaluate(
            "() => document.querySelector('foliate-view').renderer.getContents()[0].index"
        ) == 1
        assert page.evaluate("() => window.trial.prev()") is True
    assert saw_start, visible_text(page)
    assert page.evaluate("() => window.trial.prev()") is True
    wait_fixed_text(page, "Fixed intro marker")
    intro = fixed_document(page)["visible"]
    assert intro is not None and intro["authoredWidth"] == "640px", intro
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    # Reopening at a saved reflowable CFI keeps its layout and position.
    context, page, host, errors = open_page(
        browser, mixed, "mixed.epub", width=400, height=800
    )
    assert page.evaluate(
        "([s, c]) => window.trial.open(s, c)",
        [BASE_SETTINGS, saved_reflow_cfi],
    ) is True
    restored = wait_ready(page)
    assert restored["cfi"] == saved_reflow_cfi, (saved_reflow_cfi, restored)
    wait_range_text(page, "Reflowable end marker")
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.getContents()[0].index"
    ) == 1
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()
    print("mixed layout EPUB: fixed/reflowable modes, full content and crossings OK")


def test_mixed_fixed_spread_landscape_layout(browser, fixtures: Path) -> None:
    spread = fixtures / "mixed-spread"
    spread.mkdir()
    make_mixed_spread_fixture(spread)
    make_fixed_page_fixture(
        spread, "fixed-pair.epub",
        [
            ("f0", "f0.xhtml", "page-spread-left",
             "<h2>Fixed zero marker</h2>"),
            ("f1", "f1.xhtml", "page-spread-right",
             "<h2>Fixed one marker</h2>"),
        ],
        title="Fixed Pair Fixture",
    )
    geometries = {}
    for book in ("mixed-spread.epub", "fixed-pair.epub"):
        context, page, host, errors = open_page(
            browser, spread, book, width=900, height=440
        )
        assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
        wait_ready(page)
        cfis = cfi_for_sections(page)
        frames = visible_frames(page)
        assert len(frames) == 2, (book, frames)
        zero = next(frame for frame in frames if "Fixed zero marker" in frame["text"])
        one = next(frame for frame in frames if "Fixed one marker" in frame["text"])
        assert zero["index"] == 0 and one["index"] == 1, (book, frames)
        for frame in (zero, one):
            rect = frame["rect"]
            assert rect["width"] > 0 and rect["height"] > 0, (book, frame)
            assert rect["top"] >= -0.5 and rect["bottom"] <= 440.5, (book, frame)
            assert rect["left"] >= -0.5 and rect["right"] <= 900.5, (book, frame)
        assert abs(zero["rect"]["top"] - one["rect"]["top"]) < 1, (
            book, zero, one
        )
        assert zero["rect"]["right"] <= one["rect"]["left"] + 0.5, (
            book, zero, one
        )
        assert zero["rect"]["left"] < one["rect"]["left"], (book, zero, one)
        assert state(page)["cfi"] == cfis[0], (book, state(page), cfis)
        geometries[book] = (zero["rect"], one["rect"])

        # Selecting the right leaf updates the CFI while that same leaf stays
        # inside the viewport beside the left leaf.
        assert page.evaluate("() => window.trial.go('f1.xhtml')") is True
        page.wait_for_function(
            "cfi => window.trial.state().cfi === cfi", arg=cfis[1]
        )
        assert page.evaluate(
            "() => document.querySelector('foliate-view').renderer.index"
        ) == 1
        selected = visible_frames(page)
        assert len(selected) == 2, (book, selected)
        right = next(
            frame for frame in selected if "Fixed one marker" in frame["text"]
        )
        assert right["rect"]["top"] >= -0.5, (book, right)
        assert right["rect"]["bottom"] <= 440.5, (book, right)
        assert right["rect"]["width"] > 0 and right["rect"]["height"] > 0, (
            book, right
        )
        assert any("Fixed zero marker" in frame["text"] for frame in selected), (
            book, selected
        )

        if book == "mixed-spread.epub":
            # Neighboring reflowable item remains reachable and returning to
            # the fixed spread keeps both leaves side-by-side in landscape.
            assert page.evaluate("() => window.trial.next()") is True
            wait_range_text(page, "Reflow two marker")
            assert page.evaluate(
                "() => document.querySelector('foliate-view').renderer.getContents()[0].index"
            ) == 2
            assert all(frame["index"] == 2 for frame in visible_frames(page))
            assert page.evaluate("() => window.trial.prev()") is True
            wait_fixed_text(page, "Fixed one marker")
            back = visible_frames(page)
            assert len(back) == 2, back
            assert all(frame["rect"]["bottom"] <= 440.5 for frame in back), back
            assert abs(back[0]["rect"]["top"] - back[1]["rect"]["top"]) < 1, back
        assert not host.rejected and not errors, (book, host.rejected, errors)
        context.close()
    for mixed_rect, fixed_rect in zip(
        geometries["mixed-spread.epub"], geometries["fixed-pair.epub"]
    ):
        for key in ("left", "top", "right", "bottom"):
            assert abs(mixed_rect[key] - fixed_rect[key]) < 0.5, (
                mixed_rect, fixed_rect
            )
    print("mixed fixed spread landscape geometry and neighbor OK")


def test_mixed_shared_stylesheet_layout_modes(browser, fixtures: Path) -> None:
    shared = fixtures / "shared-css"
    shared.mkdir()
    books = make_shared_css_fixtures(shared)

    def measure(page):
        return page.evaluate(
            """() => {
                const view = document.querySelector('foliate-view')
                const rows = []
                for (const content of view.renderer.getContents()) {
                    const doc = content.doc
                    const frame = doc?.defaultView?.frameElement
                    const rect = frame?.getBoundingClientRect?.()
                    const wide = doc?.querySelector('#wide')
                    if (!wide || !rect || rect.width <= 0 || rect.height <= 0)
                        continue
                    rows.push({
                        index: content.index,
                        width: doc.defaultView.getComputedStyle(wide).width,
                        link: doc.querySelector('link[href]')?.getAttribute('href') ?? null,
                        text: doc.body.innerText ?? '',
                    })
                }
                return rows
            }"""
        )

    context, page, host, errors = open_page(
        browser, shared, books["fixed"].name, width=900, height=700
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    fixed_control = measure(page)
    assert len(fixed_control) == 1, fixed_control
    assert fixed_control[0]["index"] == 0, fixed_control
    assert fixed_control[0]["width"] == "512px", fixed_control
    assert fixed_control[0]["link"].startswith("blob:"), fixed_control
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    context, page, host, errors = open_page(
        browser, shared, books["mixed"].name, width=900, height=700
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    fixed_first = measure(page)
    assert len(fixed_first) == 1 and fixed_first[0]["index"] == 0, fixed_first
    assert fixed_first[0]["width"] == "512px", fixed_first
    fixed_link = fixed_first[0]["link"]
    assert fixed_link.startswith("blob:"), fixed_first
    assert page.evaluate("() => window.trial.next()") is True
    wait_range_text(page, "Reflow CSS marker")
    flow = measure(page)
    assert len(flow) == 1 and flow[0]["index"] == 1, flow
    assert flow[0]["width"] == "720px", flow
    assert flow[0]["link"].startswith("blob:"), flow
    assert flow[0]["link"] != fixed_link, (flow, fixed_first)
    flow_link = flow[0]["link"]
    # The transformed flow stylesheet stays in the flow cache while paging.
    assert page.evaluate("() => window.trial.next()") is True
    page.wait_for_timeout(300)
    flow_next = measure(page)
    assert len(flow_next) == 1 and flow_next[0]["index"] == 1, flow_next
    assert flow_next[0]["width"] == "720px" and flow_next[0]["link"] == flow_link, flow_next
    assert page.evaluate("() => window.trial.go('f0.xhtml')") is True
    wait_fixed_text(page, "Fixed CSS marker")
    back_fixed = measure(page)
    assert len(back_fixed) == 1 and back_fixed[0]["index"] == 0, back_fixed
    assert back_fixed[0]["width"] == "512px", back_fixed
    assert back_fixed[0]["link"] == fixed_link, (back_fixed, fixed_first)
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    context, page, host, errors = open_page(
        browser, shared, books["reverse"].name, width=900, height=700
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    flow_first = measure(page)
    assert len(flow_first) == 1 and flow_first[0]["index"] == 0, flow_first
    assert flow_first[0]["width"] == "720px", flow_first
    reverse_flow_link = flow_first[0]["link"]
    assert reverse_flow_link.startswith("blob:"), flow_first
    assert page.evaluate("() => window.trial.go('f0.xhtml')") is True
    wait_fixed_text(page, "Fixed CSS marker")
    reverse_fixed = measure(page)
    assert len(reverse_fixed) == 1 and reverse_fixed[0]["index"] == 1, reverse_fixed
    assert reverse_fixed[0]["width"] == "512px", reverse_fixed
    assert reverse_fixed[0]["link"].startswith("blob:"), reverse_fixed
    assert reverse_fixed[0]["link"] != reverse_flow_link, (
        reverse_fixed, flow_first
    )
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()
    print("mixed shared CSS: fixed 80vw and reflow transformation cache OK")


def test_mixed_layout_transition_coherence(browser, fixtures: Path) -> None:
    mixed = fixtures / "mixed-layout"
    mixed.mkdir(exist_ok=True)
    make_mixed_layout_fixture(mixed)
    markers = [
        "Fixed intro marker",
        "Reflowable middle marker",
        "Fixed outro marker",
    ]

    def open_mixed():
        context, page, host, errors = open_page(
            browser, mixed, "mixed.epub", width=400, height=800
        )
        assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
        wait_ready(page)
        install_relocation_trace(page)
        return context, page, host, errors, cfi_for_sections(page)

    def resolved_index(page):
        return page.evaluate(
            "() => document.querySelector('foliate-view')"
            ".resolveCFI(window.trial.state().cfi).index"
        )

    def assert_mid(page, index, marker, forbidden, allow_error=False):
        current = state(page)
        if not allow_error:
            assert current["error"] is None, current
        assert resolved_index(page) == index, (current, index)
        assert page.evaluate(
            "() => document.querySelector('foliate-view').renderer.index"
        ) == index
        frames = visible_frames(page)
        assert frames and any(marker in frame["text"] for frame in frames), (
            index, marker, frames
        )
        for text in forbidden:
            assert not any(text in frame["text"] for frame in frames), (
                index, text, frames
            )

    # Forward: fixed A -> slow reflow B, then slow fixed C (the stale-A case).
    context, page, host, errors, cfis = open_mixed()
    set_section_load_delays(page, {1: 600, 2: 600})
    start_frame_sampler(page)
    clear_relocations(page)
    page.evaluate("() => { window.trial.go('r1.xhtml') }")
    page.wait_for_timeout(150)
    assert_mid(page, 0, markers[0], markers[1:])
    page.wait_for_function(
        "() => { const s = window.trial.state(); return !s.error"
        " && document.querySelector('foliate-view').resolveCFI(s.cfi).index === 1 }"
    )
    wait_range_text(page, "Reflowable middle marker")
    assert_mid(page, 1, markers[1], [markers[0], markers[2]])
    clear_relocations(page)
    page.evaluate("() => { window.trial.go('f2.xhtml') }")
    page.wait_for_timeout(150)
    assert_mid(page, 1, markers[1], [markers[0], markers[2]])
    page.wait_for_function(
        "cfi => window.trial.state().cfi === cfi", arg=cfis[2]
    )
    wait_fixed_text(page, "Fixed outro marker")
    assert_mid(page, 2, markers[2], [markers[0], markers[1]])
    samples = stop_frame_sampler(page)
    assert_frame_samples_coherent(samples, cfis, markers)
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    # Backward: fixed C -> slow reflow B, then slow fixed A.
    context, page, host, errors, cfis = open_mixed()
    assert page.evaluate("() => window.trial.go('f2.xhtml')") is True
    wait_fixed_text(page, "Fixed outro marker")
    page.wait_for_function(
        "cfi => window.trial.state().cfi === cfi", arg=cfis[2]
    )
    set_section_load_delays(page, {1: 600, 0: 600})
    start_frame_sampler(page)
    clear_relocations(page)
    page.evaluate("() => { window.trial.go('r1.xhtml') }")
    page.wait_for_timeout(150)
    assert_mid(page, 2, markers[2], [markers[0], markers[1]])
    page.wait_for_function(
        "() => { const s = window.trial.state(); return !s.error"
        " && document.querySelector('foliate-view').resolveCFI(s.cfi).index === 1 }"
    )
    wait_range_text(page, "Reflowable middle marker")
    assert_mid(page, 1, markers[1], [markers[0], markers[2]])
    clear_relocations(page)
    page.evaluate("() => { window.trial.go('f0.xhtml') }")
    page.wait_for_timeout(150)
    assert_mid(page, 1, markers[1], [markers[0], markers[2]])
    page.wait_for_function(
        "cfi => window.trial.state().cfi === cfi", arg=cfis[0]
    )
    wait_fixed_text(page, "Fixed intro marker")
    assert_mid(page, 0, markers[0], markers[1:])
    samples = stop_frame_sampler(page)
    assert_frame_samples_coherent(samples, cfis, markers)
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    # Failure: fixed A -> rejected reflow B keeps A visible with A's CFI.
    context, page, host, errors, cfis = open_mixed()
    start_frame_sampler(page)
    page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            view.book.sections[1].load = async () => {
                throw new Error('synthetic reflow load failure')
            }
        }"""
    )
    result = page.evaluate("() => window.trial.go('r1.xhtml')")
    assert result is False, result
    assert_mid(page, 0, markers[0], markers[1:], allow_error=True)
    samples = stop_frame_sampler(page)
    assert_frame_samples_coherent(samples, cfis, markers)
    assert not errors, errors
    context.close()

    # Failure: reflow B -> rejected fixed C keeps B visible with B's CFI.
    context, page, host, errors, cfis = open_mixed()
    assert page.evaluate("() => window.trial.go('r1.xhtml')") is True
    wait_range_text(page, "Reflowable middle marker")
    start_frame_sampler(page)
    page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            view.book.sections[2].load = async () => {
                throw new Error('synthetic fixed load failure')
            }
        }"""
    )
    result = page.evaluate("() => window.trial.go('f2.xhtml')")
    assert result is False, result
    assert_mid(page, 1, markers[1], [markers[0], markers[2]], allow_error=True)
    samples = stop_frame_sampler(page)
    assert_frame_samples_coherent(samples, cfis, markers)
    assert not errors, errors
    context.close()

    # Cancellation: closing during a pending fixed transition must not commit
    # or expose the pending page/CFI later.
    context, page, host, errors, cfis = open_mixed()
    assert page.evaluate("() => window.trial.go('r1.xhtml')") is True
    wait_range_text(page, "Reflowable middle marker")
    set_section_load_delays(page, {2: 500})
    clear_relocations(page)
    page.evaluate("() => { window.trial.go('f2.xhtml') }")
    page.wait_for_timeout(120)
    assert_mid(page, 1, markers[1], [markers[0], markers[2]])
    page.evaluate("() => document.querySelector('foliate-view').close()")
    page.wait_for_timeout(700)
    assert not errors, errors
    closed_events = relocation_events(page)
    assert not any(
        event["cfi"].startswith(cfis[2]) for event in closed_events
    ), closed_events
    assert not host.rejected, host.rejected
    context.close()
    print("mixed layout slow transitions, failure and cancellation OK")


def test_mixed_layout_touch_swipes(browser, fixtures: Path) -> None:
    mixed = fixtures / "mixed-layout"
    mixed.mkdir(exist_ok=True)
    make_mixed_layout_fixture(mixed)

    # Pure fixed control: horizontal swipe turns exactly one fixed page.
    fidelity = fixtures / "fidelity"
    if not (fidelity / "fixed.epub").is_file():
        make_fidelity_fixtures(fidelity)
    context, page, host, errors = open_page(
        browser, fidelity, "fixed.epub", width=400, height=800, has_touch=True
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    fixed_cfis = cfi_for_sections(page)
    started = state(page)
    cdp_swipe(context, page, 340, 400, 60, 400)
    wait_fixed_text(page, "Permanent hill marker.")
    page.wait_for_function(
        "cfi => window.trial.state().cfi === cfi", arg=fixed_cfis[1]
    )
    forward = state(page)
    assert forward["menu"] == started["menu"] == 0, forward
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 1
    cdp_swipe(context, page, 60, 400, 340, 400)
    wait_fixed_text(page, "Harbour chapter")
    page.wait_for_function(
        "cfi => window.trial.state().cfi === cfi", arg=fixed_cfis[0]
    )
    assert state(page)["menu"] == 0, state(page)
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    context, page, host, errors = open_page(
        browser, mixed, "mixed.epub", width=400, height=800, has_touch=True
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    cfis = cfi_for_sections(page)
    install_relocation_trace(page)

    def resolved_index():
        return page.evaluate(
            "() => document.querySelector('foliate-view')"
            ".resolveCFI(window.trial.state().cfi).index"
        )

    # Mixed fixed -> reflow via a real touch swipe (exactly one section).
    cdp_swipe(context, page, 340, 400, 60, 400)
    wait_range_text(page, "Reflowable middle marker")
    page.wait_for_timeout(400)
    assert resolved_index() == 1, state(page)
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 1
    assert state(page)["menu"] == 0, state(page)
    assert "Fixed outro marker" not in visible_content_text(page)

    # Mixed reflow first page -> fixed prev via touch snap (backward boundary).
    cdp_swipe(context, page, 60, 400, 340, 400)
    wait_fixed_text(page, "Fixed intro marker")
    page.wait_for_function(
        "cfi => window.trial.state().cfi === cfi", arg=cfis[0]
    )
    page.wait_for_timeout(300)
    assert resolved_index() == 0, state(page)
    assert state(page)["menu"] == 0, state(page)

    # Return to the reflowable neighbor and verify one interior page turn.
    cdp_swipe(context, page, 340, 400, 60, 400)
    wait_range_text(page, "Reflowable middle marker")
    page.wait_for_timeout(400)
    assert resolved_index() == 1, state(page)
    first_run_range = visible_text(page)
    first_run_cfi = state(page)["cfi"]
    clear_relocations(page)
    cdp_swipe(context, page, 340, 400, 60, 400)
    page.wait_for_timeout(900)
    assert resolved_index() == 1, state(page)
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 1
    assert state(page)["cfi"] != first_run_cfi, state(page)
    assert visible_text(page) != first_run_range, visible_text(page)
    assert "Reflowable end marker" not in visible_text(page)
    interior_events = relocation_events(page)
    assert len(interior_events) == 1, interior_events
    assert interior_events[0]["cfi"] == state(page)["cfi"], interior_events
    assert state(page)["menu"] == 0, state(page)

    clear_relocations(page)
    cdp_swipe(context, page, 60, 400, 340, 400)
    page.wait_for_timeout(900)
    assert state(page)["cfi"] == first_run_cfi, (state(page), first_run_cfi)
    back_events = relocation_events(page)
    assert len(back_events) == 1, back_events
    assert back_events[0]["cfi"] == first_run_cfi, back_events
    assert visible_text(page) == first_run_range, visible_text(page)
    assert state(page)["menu"] == 0, state(page)

    # Reflow last page -> fixed next through paginator snap (forward boundary).
    for _ in range(30):
        if "Reflowable end marker" in visible_text(page):
            break
        assert page.evaluate("() => window.trial.next()") is True
    assert "Reflowable end marker" in visible_text(page)
    clear_relocations(page)
    cdp_swipe(context, page, 340, 400, 60, 400)
    wait_fixed_text(page, "Fixed outro marker")
    page.wait_for_function(
        "cfi => window.trial.state().cfi === cfi", arg=cfis[2]
    )
    page.wait_for_timeout(300)
    assert resolved_index() == 2, state(page)
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 2
    assert state(page)["menu"] == 0, state(page)
    assert "Fixed intro marker" not in visible_content_text(page)
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()
    print("mixed touch swipes: fixed, reflow interior and snap boundary OK")


def test_fixed_svg_image_hrefs_and_fragments(browser, fixtures: Path) -> None:
    svg = fixtures / "svg-images"
    svg.mkdir()
    make_fixed_svg_image_fixture(svg)
    context, page, host, errors = open_page(
        browser, svg, "svg-images.epub", width=400, height=800
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    opened = wait_ready(page)
    inspect = page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            const content = view.renderer.getContents().find(content => {
                const rect = content.doc?.defaultView?.frameElement
                    ?.getBoundingClientRect?.()
                return content.doc?.querySelector('image')
                    && rect && rect.width > 0 && rect.height > 0
            })
            const doc = content.doc
            const attr = (selector, name) =>
                doc.querySelector(selector)?.getAttribute(name) ?? null
            const xattr = (selector, name) =>
                doc.querySelector(selector)?.getAttributeNS(
                    'http://www.w3.org/1999/xlink', name) ?? null
            return {
                images: [...doc.querySelectorAll('image')].map(el => ({
                    id: el.id,
                    href: el.getAttribute('href'),
                    xlink: el.getAttributeNS(
                        'http://www.w3.org/1999/xlink', 'href'),
                })),
                xlinkLink: xattr('#svg-xlink-link', 'href'),
                hrefLink: attr('#svg-href-link', 'href'),
                localUse: attr('#local-use', 'href'),
                sandbox: doc.defaultView.frameElement.getAttribute('sandbox'),
            }
        }"""
    )
    assert inspect["sandbox"] == "allow-same-origin", inspect
    images = {item["id"]: item for item in inspect["images"]}
    assert set(images) == {
        "href-frag", "xlink-frag", "href-plain", "xlink-plain"
    }, images
    for name, attribute in (
        ("href-frag", "href"), ("xlink-frag", "xlink"),
        ("href-plain", "href"), ("xlink-plain", "xlink"),
    ):
        value = images[name][attribute]
        assert isinstance(value, str) and value.startswith("blob:"), (
            name, attribute, images[name]
        )
        if name.endswith("-frag"):
            assert value.endswith("#full"), (name, value)
        else:
            assert "#" not in value, (name, value)
    bases = {
        (images[name][attribute]).split("#", 1)[0]
        for name, attribute in (
            ("href-frag", "href"), ("xlink-frag", "xlink"),
            ("href-plain", "href"), ("xlink-plain", "xlink"),
        )
    }
    assert len(bases) == 1, bases
    # Anchor navigation stays relative; same-document fragment use stays local.
    assert inspect["xlinkLink"] == "page1.xhtml#target", inspect
    assert inspect["hrefLink"] == "page1.xhtml#target", inspect
    assert inspect["localUse"] == "#local-shape", inspect

    def sample_pixels(page, ids):
        return page.evaluate(
            """async (ids) => {
                const view = document.querySelector('foliate-view')
                const content = view.renderer.getContents().find(content => {
                    const rect = content.doc?.defaultView?.frameElement
                        ?.getBoundingClientRect?.()
                    return rect && rect.width > 0 && rect.height > 0
                        && ids.every(id => content.doc?.getElementById(id))
                })
                const doc = content.doc
                const samples = {}
                for (const id of ids) {
                    const image = doc.getElementById(id)
                    const canvas = doc.createElementNS(
                        'http://www.w3.org/1999/xhtml', 'canvas')
                    canvas.width = 100
                    canvas.height = 50
                    const ctx = canvas.getContext('2d')
                    let pixel = null
                    for (let attempt = 0; attempt < 100; attempt++) {
                        ctx.clearRect(0, 0, 100, 50)
                        ctx.drawImage(image, 0, 0, 100, 50)
                        const data = ctx.getImageData(50, 25, 1, 1).data
                        pixel = [...data]
                        if (data[0] > 200 && data[3] > 200) break
                        await new Promise(resolve => setTimeout(resolve, 25))
                    }
                    samples[id] = pixel
                }
                return samples
            }""",
            ids,
        )

    pixels = sample_pixels(
        page, ["href-frag", "xlink-frag", "href-plain", "xlink-plain"]
    )
    for name, pixel in pixels.items():
        assert pixel is not None and pixel[0] > 200 and pixel[1] < 100, (
            name, pixel
        )
        assert pixel[3] > 200, (name, pixel)

    # The SVG anchor still navigates through the controlled link path.
    point = fixed_link_point(page, "a#svg-xlink-link rect")
    assert point is not None, point
    page.mouse.click(point["x"], point["y"])
    wait_fixed_text(page, "SVG target marker")
    moved = state(page)
    assert moved["cfi"] != opened["cfi"], (opened, moved)

    # Fixed XHTML inline SVG images also keep blob resource plus fragment.
    inline = page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            const content = view.renderer.getContents().find(content => {
                const rect = content.doc?.defaultView?.frameElement
                    ?.getBoundingClientRect?.()
                return content.doc?.querySelector('#inline-href-frag')
                    && rect && rect.width > 0 && rect.height > 0
            })
            const doc = content.doc
            const data = id => {
                const el = doc.getElementById(id)
                return {
                    href: el?.getAttribute('href') ?? null,
                    xlink: el?.getAttributeNS(
                        'http://www.w3.org/1999/xlink', 'href') ?? null,
                }
            }
            return {
                href: data('inline-href-frag'),
                xlink: data('inline-xlink-frag'),
                back: doc.querySelector('#xhtml-back-link')
                    ?.getAttribute('href') ?? null,
            }
        }"""
    )
    assert inline["href"]["href"].startswith("blob:"), inline
    assert inline["href"]["href"].endswith("#full"), inline
    assert inline["xlink"]["xlink"].startswith("blob:"), inline
    assert inline["xlink"]["xlink"].endswith("#full"), inline
    assert inline["back"] == "page0.svg#top", inline
    inline_pixels = sample_pixels(
        page, ["inline-href-frag", "inline-xlink-frag"]
    )
    for name, pixel in inline_pixels.items():
        assert pixel is not None and pixel[0] > 200 and pixel[1] < 100, (
            name, pixel
        )
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()
    print("fixed SVG image href/xlink fragments and anchors OK")


def test_fixed_layout_itemref_spread_both(browser, fixtures: Path) -> None:
    spreads = fixtures / "spread-both"
    spreads.mkdir()
    make_spread_both_fixtures(spreads)

    context, page, host, errors = open_page(
        browser, spreads, "spread-both.epub", width=400, height=800
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    cfis = cfi_for_sections(page)
    assert page.evaluate("() => window.trial.go('s1.xhtml')") is True
    wait_fixed_text(page, "Left leaf marker")
    page.wait_for_function(
        "cfi => window.trial.state().cfi === cfi", arg=cfis[1]
    )
    frames = visible_frames(page)
    assert len(frames) == 2, frames
    left = next(frame for frame in frames if "Left leaf marker" in frame["text"])
    right = next(frame for frame in frames if "Right leaf marker" in frame["text"])
    assert left["index"] == 1 and right["index"] == 2, frames
    for frame in (left, right):
        assert frame["rect"]["width"] > 0 and frame["rect"]["height"] > 0, (
            frame
        )
    assert left["rect"]["right"] <= right["rect"]["left"] + 0.5, (
        left, right
    )
    assert abs(left["rect"]["top"] - right["rect"]["top"]) < 1, (left, right)
    assert page.evaluate("() => window.trial.go('s2.xhtml')") is True
    page.wait_for_function(
        "cfi => window.trial.state().cfi === cfi", arg=cfis[2]
    )
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 2
    selected = visible_frames(page)
    assert len(selected) == 2, selected
    assert all(frame["rect"]["width"] > 0 for frame in selected), selected
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    # Normal defaults still show one portrait leaf at a time.
    context, page, host, errors = open_page(
        browser, spreads, "spread-default.epub", width=400, height=800
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    default_cfis = cfi_for_sections(page)
    assert page.evaluate("() => window.trial.go('s1.xhtml')") is True
    wait_fixed_text(page, "Left leaf marker")
    page.wait_for_function(
        "cfi => window.trial.state().cfi === cfi", arg=default_cfis[1]
    )
    default_left = visible_frames(page)
    assert len(default_left) == 1, default_left
    assert "Left leaf marker" in default_left[0]["text"], default_left
    assert page.evaluate("() => window.trial.go('s2.xhtml')") is True
    wait_fixed_text(page, "Right leaf marker")
    page.wait_for_function(
        "cfi => window.trial.state().cfi === cfi", arg=default_cfis[2]
    )
    default_right = visible_frames(page)
    assert len(default_right) == 1, default_right
    assert "Right leaf marker" in default_right[0]["text"], default_right
    assert all("Left leaf marker" not in frame["text"] for frame in default_right), (
        default_right
    )
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()
    print("fixed-layout itemref spread-both and default portrait spreads OK")


def test_encoded_resource_and_missing_page_failures(browser, fixtures: Path) -> None:
    encoded = fixtures / "encoded-r6"
    encoded.mkdir()
    make_encoded_and_missing_fixtures(encoded)

    def resolved_index(page):
        return page.evaluate(
            "() => document.querySelector('foliate-view')"
            ".resolveCFI(window.trial.state().cfi).index"
        )

    # Percent-encoded OPF href b%2Bc.xhtml resolves ZIP entry b+c.xhtml.
    for book, marker in (
        ("encoded-reflow.epub", "Encoded plus target marker"),
        ("encoded-literal.epub", "Encoded plus target marker"),
    ):
        context, page, host, errors = open_page(
            browser, encoded, book, width=400, height=800
        )
        assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
        wait_ready(page)
        wait_range_text(page, "Encoded start marker")
        assert page.evaluate(
            "() => window.trial.go('OEBPS/b%2Bc.xhtml')"
        ) is True
        wait_range_text(page, marker)
        assert resolved_index(page) == 1, state(page)
        assert page.evaluate(
            "() => document.querySelector('foliate-view').renderer.getContents()[0].index"
        ) == 1
        # The controlled link path also resolves the encoded relative href.
        assert page.evaluate("() => window.trial.go('OEBPS/a.xhtml')") is True
        wait_range_text(page, "Encoded start marker")
        assert click_in_visible_content(page, 'a[href="b%2Bc.xhtml"]')
        wait_range_text(page, marker)
        assert resolved_index(page) == 1, state(page)
        assert not host.rejected and not errors, (book, host.rejected, errors)
        context.close()

    context, page, host, errors = open_page(
        browser, encoded, "encoded-fixed.epub", width=400, height=800
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    wait_fixed_text(page, "Fixed encoded start marker")
    assert page.evaluate("() => window.trial.go('OEBPS/b%2Bc.xhtml')") is True
    wait_fixed_text(page, "Fixed encoded target marker")
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 1
    assert resolved_index(page) == 1, state(page)
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    def history_flags(page):
        return page.evaluate(
            "() => { const h = document.querySelector('foliate-view').history;"
            " return { back: h.canGoBack, forward: h.canGoForward } }"
        )

    # Missing required reflowable page: no visible/index/history/CFI change,
    # after resize, and restoring the saved CFI reopens the prior page.
    context, page, host, errors = open_page(
        browser, encoded, "missing-reflow.epub", width=400, height=800
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    wait_range_text(page, "Missing start marker")
    start = state(page)
    start_history = history_flags(page)
    assert resolved_index(page) == 0, start
    assert page.evaluate(
        "() => window.trial.go('OEBPS/missing.xhtml')"
    ) is False
    failed = state(page)
    assert failed["cfi"] == start["cfi"], (start, failed)
    assert abs(failed["fraction"] - start["fraction"]) < 0.001, (start, failed)
    assert "Missing start marker" in visible_text(page), visible_text(page)
    assert resolved_index(page) == 0, failed
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.getContents()[0].index"
    ) == 0
    assert history_flags(page) == start_history, (start_history, history_flags(page))
    page.set_viewport_size({"width": 800, "height": 400})
    page.wait_for_timeout(700)
    assert "Missing start marker" in visible_text(page), visible_text(page)
    assert resolved_index(page) == 0, state(page)
    assert state(page)["cfi"] == start["cfi"], (start, state(page))
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.getContents()[0].index"
    ) == 0
    assert not host.rejected and not errors, (host.rejected, errors)
    saved_cfi = start["cfi"]
    context.close()

    context, page, host, errors = open_page(
        browser, encoded, "missing-reflow.epub", width=400, height=800
    )
    assert page.evaluate(
        "([s, c]) => window.trial.open(s, c)", [BASE_SETTINGS, saved_cfi]
    ) is True
    restored = wait_ready(page)
    assert restored["cfi"] == saved_cfi, (saved_cfi, restored)
    assert "Missing start marker" in visible_text(page), visible_text(page)
    assert resolved_index(page) == 0, restored
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    # Missing required fixed page: same preservation and intentional blank half.
    context, page, host, errors = open_page(
        browser, encoded, "missing-fixed.epub", width=400, height=800
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    wait_fixed_text(page, "Missing fixed start marker")
    start = state(page)
    start_history = history_flags(page)
    assert page.evaluate(
        "() => window.trial.go('OEBPS/missing.xhtml')"
    ) is False
    failed = state(page)
    assert failed["cfi"] == start["cfi"], (start, failed)
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 0
    visible = fixed_document(page)["visible"]
    assert visible is not None and "Missing fixed start marker" in visible["text"], visible
    assert history_flags(page) == start_history, (start_history, history_flags(page))
    page.set_viewport_size({"width": 800, "height": 400})
    page.wait_for_timeout(700)
    visible = fixed_document(page)["visible"]
    assert visible is not None and "Missing fixed start marker" in visible["text"], visible
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 0
    assert state(page)["cfi"] == start["cfi"], (start, state(page))
    assert not host.rejected and not errors, (host.rejected, errors)
    saved_cfi = start["cfi"]
    context.close()

    context, page, host, errors = open_page(
        browser, encoded, "missing-fixed.epub", width=400, height=800
    )
    assert page.evaluate(
        "([s, c]) => window.trial.open(s, c)", [BASE_SETTINGS, saved_cfi]
    ) is True
    restored = wait_ready(page)
    assert restored["cfi"] == saved_cfi, (saved_cfi, restored)
    visible = fixed_document(page)["visible"]
    assert visible is not None and "Missing fixed start marker" in visible["text"], visible
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 0
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    # An intentionally blank spread half is not a failed required page.
    context, page, host, errors = open_page(
        browser, encoded, "blank-half.epub", width=400, height=800
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    wait_fixed_text(page, "Blank half marker")
    visible = fixed_document(page)["visible"]
    assert visible is not None and "Blank half marker" in visible["text"], visible
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 0
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()
    print("encoded resources, missing-page failure preservation and blank half OK")


def test_restored_mixed_cfi_touch_and_go_no_stale_passage(browser, fixtures: Path) -> None:
    mixed = fixtures / "mixed-layout-r6"
    mixed.mkdir()
    make_mixed_layout_fixture(mixed)

    def resolved_index(page):
        return page.evaluate(
            "() => document.querySelector('foliate-view')"
            ".resolveCFI(window.trial.state().cfi).index"
        )

    # Obtain a restored reflow end CFI and a reflow start CFI.
    context, page, host, errors = open_page(
        browser, mixed, "mixed.epub", width=400, height=800
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    assert page.evaluate("() => window.trial.next()") is True
    wait_range_text(page, "Reflowable middle marker")
    for _ in range(30):
        if "Reflowable end marker" in visible_text(page):
            break
        assert page.evaluate("() => window.trial.next()") is True
    end_cfi = state(page)["cfi"]
    assert page.evaluate("() => window.trial.go('r1.xhtml')") is True
    wait_range_text(page, "Reflowable middle marker")
    start_cfi = state(page)["cfi"]
    assert not errors, errors
    context.close()

    # Forward touch snap from restored reflow CFI -> fixed outro; rotate and
    # restart must keep the visible fixed chapter and its CFI.
    context, page, host, errors = open_page(
        browser, mixed, "mixed.epub", width=400, height=800, has_touch=True
    )
    assert page.evaluate(
        "([s, c]) => window.trial.open(s, c)", [BASE_SETTINGS, end_cfi]
    ) is True
    wait_ready(page)
    wait_range_text(page, "Reflowable end marker")
    assert resolved_index(page) == 1, state(page)
    install_relocation_trace(page)
    cdp_swipe(context, page, 340, 400, 60, 400)
    wait_fixed_text(page, "Fixed outro marker")
    page.wait_for_function(
        "() => document.querySelector('foliate-view')"
        ".resolveCFI(window.trial.state().cfi).index === 2"
    )
    assert resolved_index(page) == 2, state(page)
    assert "Fixed outro marker" in visible_content_text(page)
    assert "Reflowable end marker" not in visible_content_text(page)
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 2
    assert state(page)["menu"] == 0, state(page)
    for event in relocation_events(page):
        assert event["rendererIndex"] == 2 or "Reflowable end marker" in " ".join(event["visible"]), event
    page.set_viewport_size({"width": 800, "height": 400})
    page.wait_for_timeout(700)
    assert resolved_index(page) == 2, state(page)
    assert "Fixed outro marker" in visible_content_text(page)
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 2
    saved_fixed = state(page)["cfi"]
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    context, page, host, errors = open_page(
        browser, mixed, "mixed.epub", width=400, height=800
    )
    assert page.evaluate(
        "([s, c]) => window.trial.open(s, c)", [BASE_SETTINGS, saved_fixed]
    ) is True
    wait_ready(page)
    wait_fixed_text(page, "Fixed outro marker")
    assert resolved_index(page) == 2, state(page)
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    # Backward touch snap from restored reflow CFI -> fixed intro.
    context, page, host, errors = open_page(
        browser, mixed, "mixed.epub", width=400, height=800, has_touch=True
    )
    assert page.evaluate(
        "([s, c]) => window.trial.open(s, c)", [BASE_SETTINGS, start_cfi]
    ) is True
    wait_ready(page)
    wait_range_text(page, "Reflowable middle marker")
    assert resolved_index(page) == 1, state(page)
    cdp_swipe(context, page, 60, 400, 340, 400)
    wait_fixed_text(page, "Fixed intro marker")
    page.wait_for_function(
        "() => document.querySelector('foliate-view')"
        ".resolveCFI(window.trial.state().cfi).index === 0"
    )
    assert resolved_index(page) == 0, state(page)
    assert "Fixed intro marker" in visible_content_text(page)
    assert "Reflowable middle marker" not in visible_content_text(page)
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 0
    page.set_viewport_size({"width": 800, "height": 400})
    page.wait_for_timeout(700)
    assert resolved_index(page) == 0, state(page)
    assert "Fixed intro marker" in visible_content_text(page)
    saved_intro = state(page)["cfi"]
    context.close()

    context, page, host, errors = open_page(
        browser, mixed, "mixed.epub", width=400, height=800
    )
    assert page.evaluate(
        "([s, c]) => window.trial.open(s, c)", [BASE_SETTINGS, saved_intro]
    ) is True
    wait_ready(page)
    wait_fixed_text(page, "Fixed intro marker")
    assert resolved_index(page) == 0, state(page)
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    # go() must not expose the old passage during its settle window.
    context, page, host, errors = open_page(
        browser, mixed, "mixed.epub", width=400, height=800
    )
    assert page.evaluate(
        "([s, c]) => window.trial.open(s, c)", [BASE_SETTINGS, end_cfi]
    ) is True
    wait_ready(page)
    wait_range_text(page, "Reflowable end marker")
    assert resolved_index(page) == 1, state(page)
    page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            window.__goGapSamples = []
            view.addEventListener('relocate', () => {
                const value = window.trial.state()
                let index = null
                try { index = view.resolveCFI(value.cfi)?.index ?? null } catch (_) {}
                const visible = view.renderer.getContents().filter(content => {
                    const frame = content.doc?.defaultView?.frameElement
                    const rect = frame?.getBoundingClientRect?.()
                    return rect && rect.width > 0 && rect.height > 0
                }).map(content => content.doc?.body?.innerText ?? '')
                window.__goGapSamples.push({ cfi: value.cfi, index, visible })
            })
        }"""
    )
    assert page.evaluate("() => window.trial.go('f2.xhtml')") is True
    samples = page.evaluate("() => window.__goGapSamples")
    target_samples = [
        sample for sample in samples
        if any("Fixed outro marker" in text for text in sample["visible"])
    ]
    assert target_samples, samples
    for sample in target_samples:
        assert sample["index"] == 2, sample
        assert "Fixed outro marker" in " ".join(sample["visible"]), sample
    assert resolved_index(page) == 2, state(page)
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    # Within-section anchor from go() stays exact across rotation and restore.
    context, page, host, errors = open_page(browser, fixtures, "trial.epub")
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    assert page.evaluate("() => window.trial.go('OEBPS/c2.xhtml#target')") is True
    wait_range_text(page, "The evening came down quietly")
    anchor_cfi = state(page)["cfi"]
    assert resolved_index(page) == 1, state(page)
    page.set_viewport_size({"width": 800, "height": 400})
    page.wait_for_timeout(700)
    assert state(page)["cfi"] == anchor_cfi, (anchor_cfi, state(page))
    assert "The evening came down quietly" in visible_text(page), visible_text(page)
    context.close()

    context, page, host, errors = open_page(browser, fixtures, "trial.epub")
    assert page.evaluate(
        "([s, c]) => window.trial.open(s, c)", [BASE_SETTINGS, anchor_cfi]
    ) is True
    restored = wait_ready(page)
    assert restored["cfi"] == anchor_cfi, (anchor_cfi, restored)
    assert "The evening came down quietly" in visible_text(page), visible_text(page)
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()
    print("mixed restored CFI touch/go passage and within-section anchor OK")


def test_mixed_single_flow_boundary_gestures(browser, fixtures: Path) -> None:
    single = fixtures / "single-flow"
    single.mkdir()
    make_mixed_single_flow_fixture(single)
    mixed = fixtures / "mixed-layout-gesture"
    mixed.mkdir()
    make_mixed_layout_fixture(mixed)

    def resolved_index(page):
        return page.evaluate(
            "() => document.querySelector('foliate-view')"
            ".resolveCFI(window.trial.state().cfi).index"
        )

    context, page, host, errors = open_page(
        browser, single, "mixed-single-flow.epub",
        width=400, height=800, has_touch=True
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    assert page.evaluate("() => window.trial.go('r1.xhtml')") is True
    wait_range_text(page, "Single flow marker")
    assert resolved_index(page) == 1, state(page)
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.activeLayout"
    ) == "reflowable"
    install_relocation_trace(page)

    # Full left swipe followed by an 8 px right correction turns forward once.
    clear_relocations(page)
    cdp_swipe_path(context, page, 340, 400, 60, 400, steps=8,
                   extra=[(68, 400)])
    wait_fixed_text(page, "Fixed outro marker")
    page.wait_for_function(
        "() => document.querySelector('foliate-view')"
        ".resolveCFI(window.trial.state().cfi).index === 2"
    )
    assert resolved_index(page) == 2, state(page)
    assert "Fixed outro marker" in visible_content_text(page)
    assert "Fixed intro marker" not in visible_content_text(page)
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 2
    assert state(page)["menu"] == 0, state(page)
    for event in relocation_events(page):
        assert event["rendererIndex"] in (1, 2), event

    # Return to the one-page flow chapter and test the opposite swipe.
    assert page.evaluate("() => window.trial.prev()") is True
    wait_range_text(page, "Single flow marker")
    assert resolved_index(page) == 1, state(page)
    clear_relocations(page)
    cdp_swipe_path(context, page, 60, 400, 340, 400, steps=8,
                   extra=[(332, 400)])
    wait_fixed_text(page, "Fixed intro marker")
    page.wait_for_function(
        "() => document.querySelector('foliate-view')"
        ".resolveCFI(window.trial.state().cfi).index === 0"
    )
    assert resolved_index(page) == 0, state(page)
    assert "Fixed intro marker" in visible_content_text(page)
    assert "Fixed outro marker" not in visible_content_text(page)
    for event in relocation_events(page):
        assert event["rendererIndex"] in (1, 0), event

    # 120 px vertical swipe with 2 px sideways drift must not turn the page.
    assert page.evaluate("() => window.trial.next()") is True
    wait_range_text(page, "Single flow marker")
    assert resolved_index(page) == 1, state(page)
    before_cfi = state(page)["cfi"]
    before_text = visible_text(page)
    cdp_swipe_path(context, page, 200, 250, 202, 370, steps=8)
    page.wait_for_timeout(600)
    assert resolved_index(page) == 1, state(page)
    assert state(page)["cfi"] == before_cfi, (before_cfi, state(page))
    assert visible_text(page) == before_text, (before_text, visible_text(page))
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 1
    assert "Single flow marker" in visible_content_text(page)
    assert state(page)["menu"] == 0, state(page)
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    # Ordinary interior flow still turns exactly one page in each direction.
    context, page, host, errors = open_page(
        browser, mixed, "mixed.epub", width=400, height=800, has_touch=True
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    assert page.evaluate("() => window.trial.go('r1.xhtml')") is True
    wait_range_text(page, "Reflowable middle marker")
    install_relocation_trace(page)
    first_range = visible_text(page)
    first_cfi = state(page)["cfi"]
    clear_relocations(page)
    cdp_swipe(context, page, 340, 400, 60, 400)
    page.wait_for_timeout(900)
    assert resolved_index(page) == 1, state(page)
    assert state(page)["cfi"] != first_cfi, state(page)
    assert visible_text(page) != first_range, visible_text(page)
    assert "Reflowable end marker" not in visible_text(page)
    assert len(relocation_events(page)) == 1, relocation_events(page)
    clear_relocations(page)
    cdp_swipe(context, page, 60, 400, 340, 400)
    page.wait_for_timeout(900)
    assert state(page)["cfi"] == first_cfi, (first_cfi, state(page))
    assert visible_text(page) == first_range, visible_text(page)
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()
    print("single-flow boundary corrections, vertical axis and interior flow OK")


def test_fixed_layout_itemref_spread_overrides(browser, fixtures: Path) -> None:
    override = fixtures / "spread-overrides"
    override.mkdir()
    books = make_spread_override_fixtures(override)

    # Book spread=none with itemref spread-both: pair both ways, inherited none
    # pages stay single in portrait and landscape.
    context, page, host, errors = open_page(
        browser, override, books["none-both"].name, width=400, height=800
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    cfis = cfi_for_sections(page)
    assert page.evaluate("() => window.trial.go('s1.xhtml')") is True
    wait_fixed_text(page, "Left leaf marker")
    page.wait_for_function(
        "cfi => window.trial.state().cfi === cfi", arg=cfis[1]
    )
    frames = visible_frames(page)
    assert len(frames) == 2, frames
    assert {frame["index"] for frame in frames} == {1, 2}, frames
    left = next(frame for frame in frames if "Left leaf marker" in frame["text"])
    right = next(frame for frame in frames if "Right leaf marker" in frame["text"])
    assert left["rect"]["right"] <= right["rect"]["left"] + 0.5, (left, right)
    assert abs(left["rect"]["top"] - right["rect"]["top"]) < 1, (left, right)
    assert page.evaluate("() => window.trial.go('s2.xhtml')") is True
    wait_fixed_text(page, "Right leaf marker")
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 2
    assert len(visible_frames(page)) == 2, visible_frames(page)
    for item, marker in (("s0", "Zero marker"), ("s3", "Last marker")):
        assert page.evaluate(f"() => window.trial.go('{item}.xhtml')") is True
        wait_fixed_text(page, marker)
        single = visible_frames(page)
        assert len(single) == 1 and single[0]["index"] == int(item[1]), single
    page.set_viewport_size({"width": 900, "height": 440})
    page.wait_for_timeout(500)
    assert page.evaluate("() => window.trial.go('s0.xhtml')") is True
    wait_fixed_text(page, "Zero marker")
    single = visible_frames(page)
    assert len(single) == 1 and single[0]["index"] == 0, single
    assert page.evaluate("() => window.trial.go('s1.xhtml')") is True
    wait_fixed_text(page, "Left leaf marker")
    assert len(visible_frames(page)) == 2, visible_frames(page)
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    # Book spread=both with an itemref spread-none stays single in landscape.
    context, page, host, errors = open_page(
        browser, override, books["both-none"].name, width=900, height=440
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    assert page.evaluate("() => window.trial.go('s1.xhtml')") is True
    wait_fixed_text(page, "None leaf marker")
    frames = visible_frames(page)
    assert len(frames) == 1, frames
    assert frames[0]["index"] == 1 and "None leaf marker" in frames[0]["text"], frames
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 1
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    # Inherited book spread=both shows spreads in portrait and landscape.
    for width, height in ((400, 800), (900, 440)):
        context, page, host, errors = open_page(
            browser, override, books["both-control"].name,
            width=width, height=height
        )
        assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
        wait_ready(page)
        assert page.evaluate("() => window.trial.go('s1.xhtml')") is True
        wait_fixed_text(page, "Control one marker")
        frames = visible_frames(page)
        assert len(frames) == 2, (width, height, frames)
        assert {frame["index"] for frame in frames} == {1, 2}, frames
        assert not host.rejected and not errors, (host.rejected, errors)
        context.close()

    # Inherited normal auto behavior: single in portrait, spread in landscape.
    context, page, host, errors = open_page(
        browser, override, books["auto-control"].name, width=400, height=800
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    assert page.evaluate("() => window.trial.go('s1.xhtml')") is True
    wait_fixed_text(page, "Auto one marker")
    assert len(visible_frames(page)) == 1, visible_frames(page)
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    context, page, host, errors = open_page(
        browser, override, books["auto-control"].name, width=900, height=440
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    assert page.evaluate("() => window.trial.go('s1.xhtml')") is True
    wait_fixed_text(page, "Auto one marker")
    frames = visible_frames(page)
    assert len(frames) == 2, frames
    assert {frame["index"] for frame in frames} == {1, 2}, frames
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()
    print("itemref spread overrides both ways and inherited auto/both OK")


def test_close_pending_transitions_and_before_first_document(browser, fixtures: Path) -> None:
    mixed = fixtures / "mixed-layout-close"
    mixed.mkdir()
    make_mixed_layout_fixture(mixed)

    def view_snapshot(page):
        return page.evaluate(
            """() => {
                const view = document.querySelector('foliate-view')
                const history = view.history
                return {
                    connected: view.renderer?.isConnected ?? false,
                    lastLocation: view.lastLocation ?? null,
                    canBack: history.canGoBack,
                    canForward: history.canGoForward,
                    contents: view.renderer?.getContents?.().length ?? -1,
                }
            }"""
        )

    def assert_closed(snapshot, label):
        assert snapshot["connected"] is False, (label, snapshot)
        assert snapshot["lastLocation"] is None, (label, snapshot)
        assert snapshot["canBack"] is False and snapshot["canForward"] is False, (label, snapshot)
        assert snapshot["contents"] == 0, (label, snapshot)

    # Reported: close while the first fixed -> flow section.load is pending.
    context, page, host, errors = open_page(
        browser, mixed, "mixed.epub", width=400, height=800
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    install_relocation_trace(page)
    set_section_load_delays(page, {1: 500})
    page.evaluate(
        """() => {
            window.__closeGo = undefined
            window.trial.go('r1.xhtml').then(value => { window.__closeGo = value })
        }"""
    )
    page.wait_for_timeout(120)
    clear_relocations(page)
    page.evaluate("() => document.querySelector('foliate-view').close()")
    assert_closed(view_snapshot(page), "fixed-to-flow-close")
    page.wait_for_timeout(700)
    assert_closed(view_snapshot(page), "fixed-to-flow-late")
    assert page.evaluate("() => window.__closeGo") is False
    assert relocation_events(page) == [], relocation_events(page)
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    # Reverse: close while the first flow -> fixed section.load is pending.
    context, page, host, errors = open_page(
        browser, mixed, "mixed.epub", width=400, height=800
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    assert page.evaluate("() => window.trial.go('r1.xhtml')") is True
    wait_range_text(page, "Reflowable middle marker")
    install_relocation_trace(page)
    set_section_load_delays(page, {2: 500})
    page.evaluate(
        """() => {
            window.__closeGo = undefined
            window.trial.go('f2.xhtml').then(value => { window.__closeGo = value })
        }"""
    )
    page.wait_for_timeout(120)
    clear_relocations(page)
    page.evaluate("() => document.querySelector('foliate-view').close()")
    assert_closed(view_snapshot(page), "flow-to-fixed-close")
    page.wait_for_timeout(700)
    assert_closed(view_snapshot(page), "flow-to-fixed-late")
    assert page.evaluate("() => window.__closeGo") is False
    assert relocation_events(page) == [], relocation_events(page)
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    # Fresh view closed before its first document, and while the first load is
    # pending, in both pure reflowable and pure fixed-layout modes.
    fidelity = fixtures / "fidelity"
    for book in ("reflowable.epub", "fixed.epub"):
        context, page, host, errors = open_page(
            browser, fidelity, book, width=400, height=800
        )
        assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
        wait_ready(page)
        probe = page.evaluate(
            """async () => {
                const source = document.querySelector('foliate-view')
                const book = source.book
                const sleep = ms => new Promise(resolve => setTimeout(resolve, ms))
                const snapshot = view => ({
                    connected: view.renderer?.isConnected ?? false,
                    lastLocation: view.lastLocation ?? null,
                    canBack: view.history.canGoBack,
                    canForward: view.history.canGoForward,
                    contents: view.renderer?.getContents?.().length ?? -1,
                })
                const empty = document.createElement('foliate-view')
                document.body.append(empty)
                await empty.open(book)
                const openedConnected = empty.renderer?.isConnected ?? false
                empty.close()
                const closed = snapshot(empty)
                const late = await empty.goTo(0)
                const lateSnapshot = snapshot(empty)
                empty.remove()

                const original = book.sections[0].load
                let started = false
                book.sections[0].load = async () => {
                    started = true
                    await sleep(300)
                    return original()
                }
                const pendingView = document.createElement('foliate-view')
                document.body.append(pendingView)
                await pendingView.open(book)
                const pending = pendingView.next()
                for (let i = 0; i < 50 && !started; i++) await sleep(10)
                pendingView.close()
                const pendingClosed = snapshot(pendingView)
                let pendingResult = 'resolved'
                try { await pending } catch (error) {
                    pendingResult = 'rejected:' + error.message
                }
                await sleep(450)
                const pendingLate = snapshot(pendingView)
                book.sections[0].load = original
                pendingView.remove()
                return { openedConnected, closed, late, lateSnapshot,
                    started, pendingClosed, pendingResult, pendingLate }
            }"""
        )
        assert probe["openedConnected"] is True, (book, probe)
        assert_closed(probe["closed"], f"{book}-before-first")
        assert probe["late"] is None, (book, probe)
        assert_closed(probe["lateSnapshot"], f"{book}-late-before-first")
        assert probe["started"] is True, (book, probe)
        assert_closed(probe["pendingClosed"], f"{book}-pending-first")
        assert probe["pendingResult"] == "resolved", (book, probe)
        assert_closed(probe["pendingLate"], f"{book}-pending-first-late")
        assert not host.rejected and not errors, (book, host.rejected, errors)
        context.close()
    print("close during pending mixed transitions and before first document OK")


def make_round7_path_fixtures(out: Path) -> dict[str, Path]:
    fixed_head = (
        '<meta name="viewport" content="width=640,height=800"/>'
        '<style>html,body{margin:0;padding:0}'
        'body{width:640px;height:800px}h2{margin:0;font-size:32px}'
        'a{display:inline-block;padding:6px;font-size:18px}</style>'
    )

    def page(title: str, marker: str, *, fixed=False, links: str = "") -> bytes:
        head = fixed_head if fixed else '<style>p{margin:0}</style>'
        return (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" '
            'xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en">\n'
            f'<head><title>{html.escape(title)}</title>{head}</head>\n'
            f'<body><h2>{html.escape(marker)}</h2>{links}</body>\n'
            '</html>\n'
        ).encode()

    def nav(entries: list[tuple[str, str]]) -> bytes:
        items = ''.join(
            f'<li><a href="{html.escape(href, quote=True)}">{html.escape(label)}</a></li>'
            for href, label in entries)
        return (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" '
            'xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en">\n'
            '<head><title>Round 7 navigation</title></head>'
            f'<body><nav epub:type="toc"><ol>{items}</ol></nav></body></html>\n'
        ).encode()

    nav_item = (
        '<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" '
        'properties="nav"/>'
    )
    paths: dict[str, Path] = {}

    # 1a: malformed-percent ZIP entries are literal; missing page still fails.
    for name, fixed, entry_name, marker in (
        ("malformed-reflow.epub", False, "OEBPS/100%.xhtml",
         "Percent literal target marker"),
        ("malformed-fixed.epub", True, "OEBPS/100%.xhtml",
         "Percent literal target marker"),
        ("malformed-literal-reflow.epub", False, "OEBPS/100%25.xhtml",
         "Percent encoded literal marker"),
    ):
        manifest = (
            nav_item
            + '<item id="a" href="a.xhtml" media-type="application/xhtml+xml"/>'
            + '<item id="p" href="100%25.xhtml" media-type="application/xhtml+xml"/>'
            + '<item id="m" href="missing.xhtml" media-type="application/xhtml+xml"/>'
        )
        files = {
            "OEBPS/a.xhtml": page(
                "Percent start", "Percent start marker", fixed=fixed),
            entry_name: page("Percent target", marker, fixed=fixed),
            "OEBPS/nav.xhtml": nav([
                ("a.xhtml", "Percent start"),
                ("100%25.xhtml", "Percent target"),
            ]),
        }
        opf = (fixed_opf if fixed else None)
        path = out / name
        if fixed:
            write_fixed_epub(path, files, fixed_opf(
                "Malformed Percent Fixture", manifest,
                '<itemref idref="a" properties="rendition:spread-none"/>'
                '<itemref idref="p" properties="rendition:spread-none"/>'
                '<itemref idref="m" properties="rendition:spread-none"/>'
            ))
        else:
            write_fixed_epub(path, files, write_reflow_opf(
                "Malformed Percent Fixture", manifest,
                '<itemref idref="a"/><itemref idref="p"/><itemref idref="m"/>'
            ))
        paths[name] = path

    # 1b: both literal b%2Bc.xhtml and b+c.xhtml exist in the archive.
    for name, fixed in (
        ("double-decode-reflow.epub", False),
        ("double-decode-fixed.epub", True),
    ):
        start_links = (
            '<p><a id="link-double" href="b%252Bc.xhtml">Double encoded link</a></p>'
            '<p><a id="link-plus" href="b%2Bc.xhtml">Original encoded link</a></p>'
        )
        files = {
            "OEBPS/a.xhtml": page(
                "Double start", "Double decode start marker",
                fixed=fixed, links=start_links),
            "OEBPS/b%2Bc.xhtml": page(
                "Encoded literal target", "Encoded literal target marker", fixed=fixed),
            "OEBPS/b+c.xhtml": page(
                "Plus target", "Plus target marker", fixed=fixed),
            "OEBPS/nav.xhtml": nav([
                ("a.xhtml", "Double start"),
                ("b%252Bc.xhtml", "Encoded literal target"),
                ("b%2Bc.xhtml", "Plus target"),
            ]),
        }
        manifest = (
            nav_item
            + '<item id="a" href="a.xhtml" media-type="application/xhtml+xml"/>'
            + '<item id="enc" href="b%252Bc.xhtml" media-type="application/xhtml+xml"/>'
            + '<item id="plus" href="b%2Bc.xhtml" media-type="application/xhtml+xml"/>'
        )
        path = out / name
        if fixed:
            write_fixed_epub(path, files, fixed_opf(
                "Double Decode Fixture", manifest,
                '<itemref idref="a" properties="rendition:spread-none"/>'
                '<itemref idref="enc" properties="rendition:spread-none"/>'
                '<itemref idref="plus" properties="rendition:spread-none"/>'
            ))
        else:
            write_fixed_epub(path, files, write_reflow_opf(
                "Double Decode Fixture", manifest,
                '<itemref idref="a"/><itemref idref="enc"/><itemref idref="plus"/>'
            ))
        paths[name] = path
    return paths


def make_round7_history_fixtures(out: Path) -> dict[str, Path]:
    fixed_head = (
        '<meta name="viewport" content="width=640,height=800"/>'
        '<style>html,body{margin:0;padding:0}'
        'body{width:640px;height:800px}h2{margin:0;font-size:32px}'
        'a{display:inline-block;padding:6px;font-size:18px}</style>'
    )

    def page(title: str, marker: str, *, fixed=False, links: str = "") -> bytes:
        head = fixed_head if fixed else '<style>p{margin:0}</style>'
        return (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" '
            'xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en">\n'
            f'<head><title>{html.escape(title)}</title>{head}</head>\n'
            f'<body><h2>{html.escape(marker)}</h2>{links}</body>\n'
            '</html>\n'
        ).encode()

    nav_item = (
        '<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" '
        'properties="nav"/>'
    )
    nav = (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<html xmlns="http://www.w3.org/1999/xhtml" '
        'xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en">\n'
        '<head><title>History navigation</title></head>'
        '<body><nav epub:type="toc"><ol>'
        '<li><a href="a.xhtml">History start</a></li>'
        '<li><a href="target.xhtml">History target</a></li>'
        '</ol></nav></body></html>\n'
    ).encode()
    paths: dict[str, Path] = {}
    for name, fixed in (
        ("history-reflow.epub", False),
        ("history-fixed.epub", True),
    ):
        files = {
            "OEBPS/a.xhtml": page(
                "History start", "History start marker", fixed=fixed,
                links=(
                    '<p><a id="to-target" href="target.xhtml">To target</a></p>'
                    '<p><a id="to-missing" href="missing.xhtml">To missing</a></p>'
                )),
            "OEBPS/target.xhtml": page(
                "History target", "History target marker", fixed=fixed,
                links='<p><a id="to-missing" href="missing.xhtml">To missing</a></p>'),
            "OEBPS/nav.xhtml": nav,
        }
        manifest = (
            nav_item
            + '<item id="a" href="a.xhtml" media-type="application/xhtml+xml"/>'
            + '<item id="t" href="target.xhtml" media-type="application/xhtml+xml"/>'
            + '<item id="m" href="missing.xhtml" media-type="application/xhtml+xml"/>'
        )
        spine = '<itemref idref="a"/><itemref idref="t"/><itemref idref="m"/>'
        fixed_spine = (
            '<itemref idref="a" properties="rendition:spread-none"/>'
            '<itemref idref="t" properties="rendition:spread-none"/>'
            '<itemref idref="m" properties="rendition:spread-none"/>'
        )
        path = out / name
        if fixed:
            write_fixed_epub(path, files, fixed_opf(
                "History Fixture", manifest, fixed_spine))
        else:
            write_fixed_epub(path, files, write_reflow_opf(
                "History Fixture", manifest, spine))
        paths[name] = path
    return paths


def resolved_state_index(page):
    return page.evaluate(
        "() => document.querySelector('foliate-view')"
        ".resolveCFI(window.trial.state().cfi).index"
    )


def active_renderer_index(page):
    return page.evaluate(
        """() => {
            const renderer = document.querySelector('foliate-view').renderer
            return Number.isInteger(renderer?.index) ? renderer.index
                : renderer?.getContents?.()[0]?.index ?? null
        }"""
    )


def wait_for_index(page, index):
    page.wait_for_function(
        """(index) => {
            const view = document.querySelector('foliate-view')
            const state = window.trial.state()
            try { return view.resolveCFI(state.cfi)?.index === index }
            catch (_) { return false }
        }""",
        arg=index,
        timeout=10000,
    )


def test_round7_percent_paths_and_single_decode(browser, fixtures: Path) -> None:
    root = fixtures / "round7-paths"
    root.mkdir()
    books = make_round7_path_fixtures(root)

    for name, fixed, marker in (
        ("malformed-reflow.epub", False, "Percent literal target marker"),
        ("malformed-fixed.epub", True, "Percent literal target marker"),
        ("malformed-literal-reflow.epub", False, "Percent encoded literal marker"),
    ):
        context, page, host, errors = open_page(
            browser, root, name, width=400, height=800
        )
        assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
        wait_ready(page)
        if fixed:
            wait_fixed_text(page, "Percent start marker")
        else:
            wait_range_text(page, "Percent start marker")
        assert page.evaluate("() => window.trial.go('OEBPS/100%25.xhtml')") is True
        if fixed:
            wait_fixed_text(page, marker)
        else:
            wait_range_text(page, marker)
        wait_for_index(page, 1)
        assert resolved_state_index(page) == 1, state(page)
        assert active_renderer_index(page) == 1, state(page)
        before = state(page)
        # An actually missing required page still fails and preserves the target;
        # it is not confused with an intentional blank spread half.
        assert page.evaluate("() => window.trial.go('OEBPS/missing.xhtml')") is False
        page.wait_for_timeout(300)
        after = state(page)
        assert after["cfi"] == before["cfi"], (before, after)
        assert resolved_state_index(page) == 1, after
        if fixed:
            visible = fixed_document(page)["visible"]
            assert visible is not None and marker in visible["text"], visible
        else:
            assert marker in visible_text(page), visible_text(page)
        assert not host.rejected and not errors, (name, host.rejected, errors)
        context.close()

    for name, fixed in (
        ("double-decode-reflow.epub", False),
        ("double-decode-fixed.epub", True),
    ):
        context, page, host, errors = open_page(
            browser, root, name, width=400, height=800
        )
        assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
        wait_ready(page)
        if fixed:
            wait_fixed_text(page, "Double decode start marker")
        else:
            wait_range_text(page, "Double decode start marker")
        assert click_selectors_in_visible_content(page, ["#link-double"]) is True
        if fixed:
            wait_fixed_text(page, "Encoded literal target marker")
        else:
            wait_range_text(page, "Encoded literal target marker")
        wait_for_index(page, 1)
        assert resolved_state_index(page) == 1, state(page)
        assert active_renderer_index(page) == 1, state(page)
        encoded_cfi = state(page)["cfi"]
        assert encoded_cfi.startswith("epubcfi("), encoded_cfi
        visible = visible_content_text(page)
        assert "Encoded literal target marker" in visible, visible
        assert "Plus target marker" not in visible, visible
        if fixed:
            assert encoded_cfi == cfi_for_sections(page)[1], (
                encoded_cfi, cfi_for_sections(page)[1]
            )

        assert page.evaluate("() => window.trial.go('OEBPS/a.xhtml')") is True
        if fixed:
            wait_fixed_text(page, "Double decode start marker")
        else:
            wait_range_text(page, "Double decode start marker")
        assert click_selectors_in_visible_content(page, ["#link-plus"]) is True
        if fixed:
            wait_fixed_text(page, "Plus target marker")
        else:
            wait_range_text(page, "Plus target marker")
        wait_for_index(page, 2)
        assert resolved_state_index(page) == 2, state(page)
        visible = visible_content_text(page)
        assert "Plus target marker" in visible, visible
        assert "Encoded literal target marker" not in visible, visible
        if fixed:
            assert state(page)["cfi"] == cfi_for_sections(page)[2], state(page)
        # The raw double-encoded full path also decodes exactly once.
        assert page.evaluate("() => window.trial.go('OEBPS/b%252Bc.xhtml')") is True
        if fixed:
            wait_fixed_text(page, "Encoded literal target marker")
        else:
            wait_range_text(page, "Encoded literal target marker")
        wait_for_index(page, 1)
        assert resolved_state_index(page) == 1, state(page)
        assert not host.rejected and not errors, (name, host.rejected, errors)
        context.close()
    print("percent paths: malformed literal entries and single decode OK")


def test_round7_link_history_commit_only_on_success(browser, fixtures: Path) -> None:
    root = fixtures / "round7-history"
    root.mkdir()
    books = make_round7_history_fixtures(root)

    for name, fixed in (
        ("history-reflow.epub", False),
        ("history-fixed.epub", True),
    ):
        context, page, host, errors = open_page(
            browser, root, name, width=400, height=800
        )
        assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
        wait_ready(page)
        if fixed:
            wait_fixed_text(page, "History start marker")
        else:
            wait_range_text(page, "History start marker")
        start = state(page)
        assert start["canGoBack"] is False, start
        assert click_selectors_in_visible_content(page, ["#to-missing"]) is True
        page.wait_for_timeout(500)
        failed = state(page)
        assert failed["canGoBack"] is False, failed
        assert failed["cfi"] == start["cfi"], (start, failed)
        assert resolved_state_index(page) == 0, failed
        if fixed:
            visible = fixed_document(page)["visible"]
            assert visible is not None and "History start marker" in visible["text"], visible
        else:
            assert "History start marker" in visible_text(page), visible_text(page)

        assert click_selectors_in_visible_content(page, ["#to-target"]) is True
        if fixed:
            wait_fixed_text(page, "History target marker")
        else:
            wait_range_text(page, "History target marker")
        page.wait_for_timeout(200)
        moved = state(page)
        assert moved["canGoBack"] is True, moved
        assert resolved_state_index(page) == 1, moved
        target_cfi = moved["cfi"]

        # Failed link with a prepopulated history neither adds an entry nor
        # loses the previous one.
        assert click_selectors_in_visible_content(page, ["#to-missing"]) is True
        page.wait_for_timeout(500)
        still = state(page)
        assert still["canGoBack"] is True, still
        assert still["cfi"] == target_cfi, (target_cfi, still)
        assert resolved_state_index(page) == 1, still
        if fixed:
            visible = fixed_document(page)["visible"]
            assert visible is not None and "History target marker" in visible["text"], visible
        else:
            assert "History target marker" in visible_text(page), visible_text(page)

        page.set_viewport_size({"width": 800, "height": 400})
        page.wait_for_timeout(700)
        rotated = state(page)
        assert resolved_state_index(page) == 1, rotated
        if fixed:
            visible = fixed_document(page)["visible"]
            assert visible is not None and "History target marker" in visible["text"], visible
            assert rotated["cfi"] == target_cfi, (target_cfi, rotated)
        else:
            assert "History target marker" in visible_text(page), visible_text(page)
        reopen_cfi = rotated["cfi"]

        assert page.evaluate("() => window.trial.features.back()") is True
        page.wait_for_timeout(300)
        restored = state(page)
        assert restored["canGoBack"] is False, restored
        assert restored["cfi"] == start["cfi"], (start, restored)
        assert resolved_state_index(page) == 0, restored
        if fixed:
            visible = fixed_document(page)["visible"]
            assert visible is not None and "History start marker" in visible["text"], visible
        else:
            assert "History start marker" in visible_text(page), visible_text(page)
        assert page.evaluate("() => window.trial.features.back()") is False
        assert not host.rejected and not errors, (name, host.rejected, errors)
        context.close()

        context, page, host, errors = open_page(
            browser, root, name, width=400, height=800
        )
        assert page.evaluate(
            "([s, c]) => window.trial.open(s, c)", [BASE_SETTINGS, reopen_cfi]
        ) is True
        wait_ready(page)
        if fixed:
            wait_fixed_text(page, "History target marker")
        else:
            wait_range_text(page, "History target marker")
        reopened = state(page)
        assert reopened["canGoBack"] is False, reopened
        assert resolved_state_index(page) == 1, reopened
        if fixed:
            assert reopened["cfi"] == reopen_cfi, (reopen_cfi, reopened)
        assert not host.rejected and not errors, (name, host.rejected, errors)
        context.close()
    print("link history: failure/cancel leaves history uncommitted in both modes OK")


def test_round7_delayed_font_configure_preserves_newer_target(
    browser, fixtures: Path
) -> None:
    mixed = fixtures / "mixed-layout-r7"
    mixed.mkdir()
    make_mixed_layout_fixture(mixed)

    def resolved_index(page):
        return page.evaluate(
            "() => document.querySelector('foliate-view')"
            ".resolveCFI(window.trial.state().cfi).index"
        )

    # Obtain restored flow start and end CFIs.
    context, page, host, errors = open_page(
        browser, mixed, "mixed.epub", width=400, height=800
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    assert page.evaluate("() => window.trial.next()") is True
    wait_range_text(page, "Reflowable middle marker")
    for _ in range(30):
        if "Reflowable end marker" in visible_text(page):
            break
        assert page.evaluate("() => window.trial.next()") is True
    end_cfi = state(page)["cfi"]
    assert page.evaluate("() => window.trial.go('r1.xhtml')") is True
    wait_range_text(page, "Reflowable middle marker")
    start_cfi = state(page)["cfi"]
    context.close()

    for label, cfi, swipe, expected_index, marker in (
        ("forward", end_cfi, (340, 400, 60, 400), 2, "Fixed outro marker"),
        ("backward", start_cfi, (60, 400, 340, 400), 0, "Fixed intro marker"),
    ):
        context, page, host, errors = open_page(
            browser, mixed, "mixed.epub", width=400, height=800, has_touch=True
        )
        assert page.evaluate(
            "([s, c]) => window.trial.open(s, c)", [BASE_SETTINGS, cfi]
        ) is True
        wait_ready(page)
        wait_range_text(page, "Reflowable")
        assert resolved_index(page) == 1, state(page)
        page.evaluate(
            """() => {
                const original = window.fetch.bind(window)
                window.__fontStarted = false
                window.__fontConfigDone = undefined
                window.__fontRelease = null
                window.fetch = async (input, init) => {
                    const url = String(input)
                    if (url.includes('/fonts/literata') && !window.__fontStarted) {
                        window.__fontStarted = true
                        await new Promise(resolve => { window.__fontRelease = resolve })
                    }
                    return original(input, init)
                }
            }"""
        )
        assert page.evaluate(
            """() => {
                window.__fontConfig = window.trial.configure({
                    font: '/fonts/literata', size: 21,
                }).then(value => { window.__fontConfigDone = value; return value })
                return true
            }"""
        ) is True
        page.wait_for_function("window.__fontStarted === true", timeout=10000)
        cdp_swipe(context, page, *swipe)
        wait_fixed_text(page, marker)
        page.wait_for_function(
            """(index) => {
                const view = document.querySelector('foliate-view')
                try { return view.resolveCFI(window.trial.state().cfi)?.index === index }
                catch (_) { return false }
            }""",
            arg=expected_index,
            timeout=10000,
        )
        assert resolved_index(page) == expected_index, (label, state(page))
        assert marker in visible_content_text(page), (label, visible_content_text(page))
        assert page.evaluate(
            "() => document.querySelector('foliate-view').renderer.activeLayout"
        ) == "pre-paginated", label
        pending_cfi = state(page)["cfi"]

        assert page.evaluate(
            "() => { window.__fontRelease?.(); return true }"
        ) is True
        page.wait_for_function("window.__fontConfigDone === true", timeout=15000)
        page.wait_for_timeout(500)
        assert resolved_index(page) == expected_index, (label, state(page))
        assert marker in visible_content_text(page), (label, visible_content_text(page))
        assert page.evaluate(
            "() => document.querySelector('foliate-view').renderer.index"
        ) == expected_index, label
        assert state(page)["cfi"] == pending_cfi, (label, pending_cfi, state(page))

        page.set_viewport_size({"width": 800, "height": 400})
        page.wait_for_timeout(700)
        assert resolved_index(page) == expected_index, (label, state(page))
        assert marker in visible_content_text(page), (label, visible_content_text(page))
        assert not host.rejected and not errors, (label, host.rejected, errors)
        context.close()
    print("delayed font configure preserves newer flow->fixed target both ways OK")


def test_round7_fixed_touch_axis_and_horizontal_correction(
    browser, fixtures: Path
) -> None:
    fidelity = fixtures / "fidelity"
    context, page, host, errors = open_page(
        browser, fidelity, "fixed.epub", width=400, height=800, has_touch=True
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    wait_fixed_text(page, "Harbour chapter")
    cfis = cfi_for_sections(page)
    started = state(page)
    assert resolved_state_index(page) == 0, started
    install_relocation_trace(page)

    # Pure vertical and near-vertical touch gestures must not turn fixed pages.
    clear_relocations(page)
    cdp_swipe_path(context, page, 200, 560, 200, 220, steps=8)
    page.wait_for_timeout(500)
    assert resolved_state_index(page) == 0, state(page)
    assert state(page)["cfi"] == started["cfi"], (started, state(page))
    assert state(page)["menu"] == 0, state(page)
    assert "Harbour chapter" in visible_content_text(page), visible_content_text(page)
    assert relocation_events(page) == [], relocation_events(page)

    clear_relocations(page)
    cdp_swipe_path(context, page, 200, 560, 218, 230, steps=8)
    page.wait_for_timeout(500)
    assert resolved_state_index(page) == 0, state(page)
    assert state(page)["cfi"] == started["cfi"], (started, state(page))
    assert "Harbour chapter" in visible_content_text(page), visible_content_text(page)
    assert relocation_events(page) == [], relocation_events(page)

    # Real horizontal swipe with a final reverse correction turns exactly once.
    clear_relocations(page)
    cdp_swipe_path(context, page, 340, 400, 60, 400, steps=8,
                   extra=[(68, 400)])
    wait_fixed_text(page, "Permanent hill marker.")
    page.wait_for_function(
        "cfi => window.trial.state().cfi === cfi", arg=cfis[1]
    )
    assert resolved_state_index(page) == 1, state(page)
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 1
    assert state(page)["menu"] == 0, state(page)
    events = relocation_events(page)
    assert len(events) == 1, events
    assert events[0]["cfi"] == cfis[1], events

    clear_relocations(page)
    cdp_swipe_path(context, page, 60, 400, 340, 400, steps=8,
                   extra=[(332, 400)])
    wait_fixed_text(page, "Harbour chapter")
    page.wait_for_function(
        "cfi => window.trial.state().cfi === cfi", arg=cfis[0]
    )
    assert resolved_state_index(page) == 0, state(page)
    events = relocation_events(page)
    assert len(events) == 1, events
    assert events[0]["cfi"] == cfis[0], events
    assert page.evaluate(
        "() => document.querySelector('foliate-view').renderer.index"
    ) == 0
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    # Neighboring ordinary reflowable touch pagination still turns normally.
    context, page, host, errors = open_page(
        browser, fixtures, "trial.epub", width=400, height=800, has_touch=True
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    first = state(page)
    first_text = visible_text(page)
    cdp_swipe(context, page, 340, 400, 60, 400)
    page.wait_for_timeout(700)
    moved = state(page)
    assert moved["cfi"] != first["cfi"], (first, moved)
    assert visible_text(page) != first_text, visible_text(page)
    cdp_swipe(context, page, 60, 400, 340, 400)
    page.wait_for_timeout(700)
    assert state(page)["cfi"] == first["cfi"], (first, state(page))
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()
    print("fixed touch: vertical rejection, horizontal correction once, flow preserved OK")


def test_round7_close_before_view_open_completes(browser, fixtures: Path) -> None:
    fidelity = fixtures / "fidelity"

    def assert_closed(value, label):
        assert value["connected"] is False, (label, value)
        assert value["lastLocation"] is None, (label, value)
        assert value["canBack"] is False and value["canForward"] is False, (label, value)
        assert value["contents"] in (-1, 0), (label, value)

    for book in ("reflowable.epub", "fixed.epub"):
        context, page, host, errors = open_page(
            browser, fidelity, book, width=400, height=800
        )
        assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
        wait_ready(page)
        probe = page.evaluate(
            """async () => {
                const source = document.querySelector('foliate-view')
                const book = source.book
                const sleep = ms => new Promise(resolve => setTimeout(resolve, ms))
                const snapshot = view => ({
                    connected: view.renderer?.isConnected ?? false,
                    hasRenderer: !!view.renderer,
                    lastLocation: view.lastLocation ?? null,
                    canBack: view.history.canGoBack,
                    canForward: view.history.canGoForward,
                    contents: view.renderer?.getContents?.().length ?? -1,
                })
                const waitClosed = async pending => {
                    let outcome = 'resolved'
                    try { await Promise.race([
                        pending,
                        sleep(2000).then(() => { outcome = 'timeout' }),
                    ]) } catch (error) { outcome = 'rejected:' + error.message }
                    return outcome
                }

                // Close while open('/book.epub') is still fetching the book.
                const fetching = document.createElement('foliate-view')
                document.body.append(fetching)
                const pendingFetch = fetching.open('/book.epub')
                fetching.close()
                const immediateFetch = snapshot(fetching)
                const fetchOutcome = await waitClosed(pendingFetch)
                await sleep(350)
                const lateFetch = snapshot(fetching)
                fetching.remove()

                // Close while the TOC progress initialization is still pending.
                const tocView = document.createElement('foliate-view')
                document.body.append(tocView)
                const pendingToc = tocView.open(book)
                tocView.close()
                const immediateToc = snapshot(tocView)
                const tocOutcome = await waitClosed(pendingToc)
                await sleep(350)
                const lateToc = snapshot(tocView)
                tocView.remove()
                return { immediateFetch, fetchOutcome, lateFetch,
                    immediateToc, tocOutcome, lateToc }
            }"""
        )
        assert probe["fetchOutcome"] == "resolved", (book, probe)
        assert probe["tocOutcome"] == "resolved", (book, probe)
        for label in ("immediateFetch", "lateFetch", "immediateToc", "lateToc"):
            assert_closed(probe[label], f"{book}-{label}")
            assert probe[label]["hasRenderer"] is False, (book, label, probe[label])
        # The reader itself is still healthy after the cancelled opens.
        page.wait_for_timeout(100)
        assert state(page)["ready"] is True, state(page)
        assert not host.rejected and not errors, (book, host.rejected, errors)
        context.close()
    print("close before View.open completes: no late renderer/location/history OK")


def test_round7_close_after_iframe_src_before_load(browser, fixtures: Path) -> None:
    fidelity = fixtures / "fidelity"
    mixed = fixtures / "mixed-layout-r7-close"
    mixed.mkdir()
    make_mixed_layout_fixture(mixed)

    def run_close_scenario(page, target, *, index=None):
        page.evaluate(
            """() => {
                const view = document.querySelector('foliate-view')
                const proto = HTMLIFrameElement.prototype
                const desc = Object.getOwnPropertyDescriptor(proto, 'src')
                window.__srcDesc = desc
                let fired = false
                Object.defineProperty(proto, 'src', {
                    configurable: true,
                    enumerable: desc.enumerable,
                    get: desc.get,
                    set(value) {
                        desc.set.call(this, value)
                        if (fired) return
                        fired = true
                        view.close()
                    },
                })
            }"""
        )
        outcome = page.evaluate(
            """async (target) => {
                const view = document.querySelector('foliate-view')
                const sleep = ms => new Promise(resolve => setTimeout(resolve, ms))
                let result = 'timeout'
                const run = Promise.resolve()
                    .then(() => view.goTo(target))
                    .then(value => { result = value === false ? 'false' : 'settled' },
                        error => { result = 'rejected:' + error.message })
                await Promise.race([run, sleep(2000)])
                const snapshot = {
                    result,
                    connected: view.renderer?.isConnected ?? false,
                    lastLocation: view.lastLocation ?? null,
                    canBack: view.history.canGoBack,
                    canForward: view.history.canGoForward,
                    contents: view.renderer?.getContents?.().length ?? -1,
                }
                return snapshot
            }""",
            target,
        )
        page.evaluate(
            "() => Object.defineProperty(HTMLIFrameElement.prototype, 'src', window.__srcDesc)"
        )
        assert outcome["result"] in ("false", "settled"), outcome
        assert outcome["connected"] is False, outcome
        assert outcome["lastLocation"] is None, outcome
        assert outcome["canBack"] is False and outcome["canForward"] is False, outcome
        assert outcome["contents"] == 0, outcome
        return outcome

    for book in ("fixed.epub", "reflowable.epub"):
        context, page, host, errors = open_page(
            browser, fidelity, book, width=400, height=800
        )
        assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
        wait_ready(page)
        cfis = cfi_for_sections(page)
        assert len(cfis) >= 2, cfis
        run_close_scenario(page, cfis[1])
        assert not host.rejected and not errors, (book, host.rejected, errors)
        context.close()

    # Mixed flow -> fixed: close while the new fixed iframe src is set.
    context, page, host, errors = open_page(
        browser, mixed, "mixed.epub", width=400, height=800
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    assert page.evaluate("() => window.trial.go('r1.xhtml')") is True
    wait_range_text(page, "Reflowable middle marker")
    cfis = cfi_for_sections(page)
    run_close_scenario(page, cfis[2])
    assert not host.rejected and not errors, ("mixed-flow-fixed", host.rejected, errors)
    context.close()

    # Mixed fixed -> flow: close while the new paginator iframe src is set.
    context, page, host, errors = open_page(
        browser, mixed, "mixed.epub", width=400, height=800
    )
    assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
    wait_ready(page)
    wait_fixed_text(page, "Fixed intro marker")
    cfis = cfi_for_sections(page)
    run_close_scenario(page, cfis[1])
    assert not host.rejected and not errors, ("mixed-fixed-flow", host.rejected, errors)
    context.close()
    print("close after iframe.src before load settles and releases fixed/mixed state OK")

class AssetPackageTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        import importlib.util
        spec = importlib.util.spec_from_file_location(
            "perigee_trial_verify", ROOT / "docs/research/integrated-foliate/verify.py"
        )
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        cls.verify = module

    def check(self, out: Path) -> subprocess.CompletedProcess:
        return subprocess.run(
            [sys.executable, str(HERE / "fetch.py"), "--out", str(out), "--check"],
            capture_output=True,
            text=True,
        )

    def write_asset_apk(self, apk: Path, assets: Path, *, skip=()) -> Path:
        with zipfile.ZipFile(apk, "w") as archive:
            for source in sorted(assets.rglob("*")):
                if not source.is_file() or source.name == ".gitignore":
                    continue
                name = source.relative_to(assets).as_posix()
                if name in skip:
                    continue
                archive.writestr("assets/" + name, source.read_bytes())
        return apk

    def test_committed_assets_match_the_pinned_manifest(self):
        result = self.check(ASSETS)
        self.assertEqual(result.returncode, 0, result.stderr or result.stdout)
        self.assertIn("manifest verified", result.stdout)
        self.assertIn("host entry points", result.stdout)

    def test_required_host_entry_points_missing_from_source_and_apk_fail(self):
        with tempfile.TemporaryDirectory(prefix="perigee-host-assets-") as tmp:
            assets = Path(tmp) / "assets"
            shutil.copytree(ASSETS, assets)
            expected = self.verify.source_assets(assets)
            for name in sorted(self.verify.foliate_fetch.REQUIRED_HOST_FILES):
                self.assertIn(name, expected)
            intact = self.write_asset_apk(Path(tmp) / "intact.apk", assets)
            self.verify.verify_packaged_assets(str(intact), expected, assets)

            for name in sorted(self.verify.foliate_fetch.REQUIRED_HOST_FILES):
                original = (assets / name).read_bytes()
                (assets / name).unlink()
                with self.assertRaises(SystemExit) as error:
                    self.verify.source_assets(assets)
                self.assertIn(name, str(error.exception))
                with self.assertRaises(SystemExit) as error:
                    self.verify.foliate_fetch.check(assets, require_host=True)
                self.assertIn(name, str(error.exception))
                (assets / name).write_bytes(original)

                missing_apk = self.write_asset_apk(
                    Path(tmp) / f"missing-{name}.apk", assets, skip={name}
                )
                with self.assertRaises(SystemExit) as error:
                    self.verify.verify_packaged_assets(
                        str(missing_apk), expected, assets
                    )
                self.assertIn(name, str(error.exception))

    def test_standalone_fetch_out_can_generate_and_check_just_the_vendor_bundle(self):
        with tempfile.TemporaryDirectory(prefix="perigee-vendor-only-") as tmp:
            vendor = Path(tmp) / "vendor-bundle"
            names = set(self.verify.foliate_fetch.FINAL_HASHES) | {
                self.verify.foliate_fetch.ZIP_LICENSE_NAME,
                "UPSTREAM.json",
            }
            for name in sorted(names):
                destination = vendor / name
                destination.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(ASSETS / name, destination)
            self.verify.foliate_fetch.check(vendor, require_host=False)
            with self.assertRaises(SystemExit) as error:
                self.verify.foliate_fetch.check(vendor, require_host=True)
            self.assertIn("reader.js", str(error.exception))

            result = subprocess.run(
                [sys.executable, str(HERE / "fetch.py"),
                 "--out", str(vendor), "--check"],
                capture_output=True,
                text=True,
            )
            self.assertEqual(result.returncode, 0, result.stderr or result.stdout)
            self.assertIn("standalone vendor bundle", result.stdout)

    def test_missing_changed_or_extra_modules_fail_verification(self):
        with tempfile.TemporaryDirectory(prefix="perigee-foliate-assets-") as tmp:
            out = Path(tmp) / "assets"
            shutil.copytree(ASSETS, out)
            self.assertEqual(self.check(out).returncode, 0)

            fixed = out / "fixed-layout.js"
            original = fixed.read_bytes()
            fixed.unlink()
            missing = self.check(out)
            self.assertNotEqual(missing.returncode, 0)
            self.assertIn("fixed-layout.js", missing.stderr)
            fixed.write_bytes(original + b"\n// changed\n")
            changed = self.check(out)
            self.assertNotEqual(changed.returncode, 0)
            self.assertIn("fixed-layout.js", changed.stderr)
            fixed.write_bytes(original)

            manifest = out / "UPSTREAM.json"
            manifest_bytes = manifest.read_bytes()
            data = json.loads(manifest_bytes)
            data["files"].pop("fixed-layout.js")
            manifest.write_text(json.dumps(data))
            wrong_manifest = self.check(out)
            self.assertNotEqual(wrong_manifest.returncode, 0)
            self.assertIn("UPSTREAM.json", wrong_manifest.stderr)
            manifest.write_bytes(manifest_bytes)

            extra = out / "unused-route.js"
            extra.write_text("export {}\n")
            unexpected = self.check(out)
            self.assertNotEqual(unexpected.returncode, 0)
            self.assertIn("unused-route.js", unexpected.stderr)
            extra.unlink()

            zip_module = out / "vendor/zip.js"
            zip_original = zip_module.read_bytes()
            zip_module.write_bytes(zip_original + b"\n")
            changed_zip = self.check(out)
            self.assertNotEqual(changed_zip.returncode, 0)
            self.assertIn("vendor/zip.js", changed_zip.stderr)
            zip_module.write_bytes(zip_original)
            self.assertEqual(self.check(out).returncode, 0)


def launch_browser(playwright):
    candidates = []
    if os.getenv("CHROME"):
        candidates.append(os.getenv("CHROME"))
    candidates.extend(["/usr/bin/chromium", "/usr/bin/google-chrome"])
    for candidate in candidates:
        if candidate and Path(candidate).is_file():
            return playwright.chromium.launch(executable_path=candidate)
    return playwright.chromium.launch()


def main() -> int:
    ensure_vendor()
    for font in (FONT, FONT_PT):
        if not font.is_file():
            raise SystemExit(f"missing repository font fixture: {font}")
    with tempfile.TemporaryDirectory(prefix="perigee-foliate-test-") as tmp:
        fixtures = Path(tmp)
        make_fixtures(fixtures)
        make_fidelity_fixtures(fixtures / "fidelity")
        make_fixed_spreads_fixture(fixtures / "fixed-spreads")
        from playwright.sync_api import sync_playwright
        with sync_playwright() as playwright:
            browser = launch_browser(playwright)
            print("Chromium", browser.version)
            try:
                test_styled_chapter(browser, fixtures)
                test_styled_chapter(browser, fixtures, headless=True)
                test_regular_reader(browser, fixtures)
                test_restore_and_partial_settings(browser, fixtures)
                test_natural_line_percent(browser, fixtures)
                test_touch_reader(browser, fixtures)
                test_hostile_book(browser, fixtures)
                test_fidelity_reflowable(browser, fixtures)
                test_fixed_layout_pair(browser, fixtures)
                test_fixed_layout_tap_zones(browser, fixtures)
                test_fixed_layout_same_spread_and_restore(browser, fixtures)
                test_fixed_layout_internal_link_queue(browser, fixtures)
                test_fixed_layout_authored_sizing(browser, fixtures)
                test_fixed_layout_centered_spreads(browser, fixtures)
                test_svg_xlink_links(browser, fixtures)
                test_fixed_svg_image_hrefs_and_fragments(browser, fixtures)
                test_fixed_layout_itemref_spread_both(browser, fixtures)
                test_repeated_spine_cfi(browser, fixtures)
                test_mixed_layout_epub(browser, fixtures)
                test_mixed_fixed_spread_landscape_layout(browser, fixtures)
                test_mixed_shared_stylesheet_layout_modes(browser, fixtures)
                test_mixed_layout_transition_coherence(browser, fixtures)
                test_mixed_layout_touch_swipes(browser, fixtures)
                test_encoded_resource_and_missing_page_failures(browser, fixtures)
                test_restored_mixed_cfi_touch_and_go_no_stale_passage(browser, fixtures)
                test_mixed_single_flow_boundary_gestures(browser, fixtures)
                test_fixed_layout_itemref_spread_overrides(browser, fixtures)
                test_close_pending_transitions_and_before_first_document(browser, fixtures)
                test_round7_percent_paths_and_single_decode(browser, fixtures)
                test_round7_link_history_commit_only_on_success(browser, fixtures)
                test_round7_delayed_font_configure_preserves_newer_target(browser, fixtures)
                test_round7_fixed_touch_axis_and_horizontal_correction(browser, fixtures)
                test_round7_close_before_view_open_completes(browser, fixtures)
                test_round7_close_after_iframe_src_before_load(browser, fixtures)
            finally:
                browser.close()
    print("Foliate trial assets: desktop browser test passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())
