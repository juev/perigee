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
import os
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

from playwright.sync_api import sync_playwright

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
    if check.returncode == 0:
        return
    print("vendor assets missing or changed; running pinned fetch", flush=True)
    subprocess.run([sys.executable, str(HERE / "fetch.py")], check=True)


def make_fixtures(out: Path) -> None:
    subprocess.run(
        [sys.executable, str(HERE / "make_fixtures.py"), str(out)],
        check=True,
        stdout=subprocess.DEVNULL,
    )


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
            finally:
                browser.close()
    print("Foliate trial assets: desktop browser test passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())
