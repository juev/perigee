#!/usr/bin/env python3
"""Desktop browser test for the Perigee foliate-js stage-2 features.

Run after (or with) tools/foliate/fetch.py:

    python3 tools/foliate/fetch.py
    uv run --with playwright==1.66.0 python tools/foliate/test_features.py

Environment:
    CHROME  optional path to a Chrome/Chromium binary

The public fixtures and the desktop host emulation are the same as
tools/foliate/test_reader.py.  This is desktop Chromium, not Android WebView,
Java, process death or hardware text-to-speech/TalkBack.
"""

from __future__ import annotations

import html
import sys
import tempfile
import zipfile
from pathlib import Path

from playwright.sync_api import sync_playwright

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

from make_notes_fixtures import build_epub as build_notes_epub  # noqa: E402
from test_reader import (  # noqa: E402
    ASSETS,
    BASE_SETTINGS,
    ORIGIN,
    Host,
    ensure_vendor,
    launch_browser,
    make_fixtures,
    visible_text,
)

FEATURE_KEYS = {"selection", "canGoBack", "external", "results", "searching"}
BASE_KEYS = {"ready", "error", "cfi", "title", "toc", "fraction", "menu"}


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
    page.on("pageerror", lambda error: errors.append("pageerror: " + str(error)))
    page.route("**/*", host)
    page.goto(ORIGIN + "index.html")
    page.wait_for_function(
        "window.trial && typeof window.trial.state === 'function'",
        timeout=10000,
    )
    return context, page, host, errors


def feature_state(page):
    value = page.evaluate("window.trial.features.state()")
    assert isinstance(value, dict), value
    assert set(value.keys()) == FEATURE_KEYS, value
    assert value["selection"] is None or isinstance(value["selection"], dict), value
    if value["selection"] is not None:
        assert set(value["selection"].keys()) == {"start", "end", "text"}, value
        assert isinstance(value["selection"]["start"], str), value
        assert isinstance(value["selection"]["end"], str), value
        assert isinstance(value["selection"]["text"], str), value
    assert isinstance(value["canGoBack"], bool), value
    assert value["external"] is None or isinstance(value["external"], str), value
    assert isinstance(value["searching"], bool), value
    assert isinstance(value["results"], list), value
    for item in value["results"]:
        assert set(item.keys()) == {"cfi", "text"}, item
        assert isinstance(item["cfi"], str) and item["cfi"].startswith("epubcfi("), item
        assert isinstance(item["text"], str) and item["text"], item
    return value


def state(page):
    value = page.evaluate("window.trial.state()")
    assert isinstance(value, dict), value
    assert BASE_KEYS <= set(value.keys()), value
    assert FEATURE_KEYS <= set(value.keys()), value
    assert value["error"] is None or isinstance(value["error"], str), value
    assert isinstance(value["cfi"], str), value
    assert isinstance(value["fraction"], (int, float)), value
    assert 0 <= value["fraction"] <= 1, value
    features = {key: value[key] for key in FEATURE_KEYS}
    assert set(features.keys()) == FEATURE_KEYS, features
    return value


def open_book(browser, fixtures: Path, book="trial.epub", settings=None):
    context, page, host, errors = open_page(browser, fixtures, book)
    assert page.evaluate(
        "s => window.trial.open(s, '')",
        settings if settings is not None else BASE_SETTINGS,
    ) is True
    page.wait_for_function(
        "window.trial.state().ready || window.trial.state().error",
        timeout=20000,
    )
    opened = state(page)
    assert opened["error"] is None, opened
    assert opened["ready"] is True, opened
    assert page.evaluate("typeof window.trial.features?.state") == "function"
    return context, page, host, errors


def body_html(page):
    return page.evaluate(
        "() => document.querySelector('foliate-view')"
        ".renderer.getContents()[0].doc.body.innerHTML"
    )


def link_center(page, selector):
    point = page.evaluate(
        """(selector) => {
            const view = document.querySelector('foliate-view')
            const doc = view.renderer.getContents()[0].doc
            const element = doc.querySelector(selector)
            if (!element) return null
            const frame = doc.defaultView.frameElement.getBoundingClientRect()
            const rect = element.getBoundingClientRect()
            return {
                x: frame.left + rect.left + rect.width / 2,
                y: frame.top + rect.top + rect.height / 2,
                width: rect.width,
                height: rect.height,
                left: frame.left + rect.left,
                right: frame.left + rect.right,
                top: frame.top + rect.top,
                bottom: frame.top + rect.bottom,
            }
        }""",
        selector,
    )
    assert point is not None, selector
    assert point["width"] > 0 and point["height"] > 0, point
    assert 0 <= point["x"] <= 400 and 0 <= point["y"] <= 800, point
    return point


def select_phrase(page, phrase):
    found = page.evaluate(
        """(phrase) => {
            const view = document.querySelector('foliate-view')
            const doc = view.renderer.getContents()[0].doc
            const walker = doc.createTreeWalker(doc.body, NodeFilter.SHOW_TEXT, {
                acceptNode(node) {
                    const parent = node.parentElement
                    if (!parent) return NodeFilter.FILTER_REJECT
                    const name = parent.localName.toLowerCase()
                    if (name === 'script' || name === 'style' || name === 'noscript')
                        return NodeFilter.FILTER_REJECT
                    return NodeFilter.FILTER_ACCEPT
                },
            })
            const nodes = []
            let text = ''
            for (let node = walker.nextNode(); node; node = walker.nextNode()) {
                nodes.push(node)
                text += node.nodeValue
            }
            const start = text.indexOf(phrase)
            if (start < 0) return { error: 'phrase not found' }
            const end = start + phrase.length
            let offset = 0
            let startNode = null, startOffset = 0, endNode = null, endOffset = 0
            for (const node of nodes) {
                const next = offset + node.nodeValue.length
                if (startNode === null && start >= offset && start < next) {
                    startNode = node
                    startOffset = start - offset
                }
                if (end <= next) {
                    endNode = node
                    endOffset = end - offset
                    break
                }
                offset = next
            }
            if (!startNode || !endNode) return { error: 'offset mapping failed' }
            const range = doc.createRange()
            range.setStart(startNode, startOffset)
            range.setEnd(endNode, endOffset)
            const selection = doc.defaultView.getSelection()
            selection.removeAllRanges()
            selection.addRange(range)
            return {
                text: range.toString(),
                startContainer: startNode.parentElement?.localName ?? '',
                endContainer: endNode.parentElement?.localName ?? '',
                sameNode: startNode === endNode,
                selectionText: selection.toString(),
            }
        }""",
        phrase,
    )
    assert "error" not in found, found
    assert found["text"] == phrase, found
    return found


def verify_selection_endpoints(page, selection):
    return page.evaluate(
        """(selection) => {
            const view = document.querySelector('foliate-view')
            const startNavigation = view.resolveNavigation(selection.start)
            const endNavigation = view.resolveNavigation(selection.end)
            if (!startNavigation || !endNavigation)
                return { ok: false, reason: 'unresolved' }
            if (startNavigation.index !== endNavigation.index)
                return { ok: false, reason: 'different sections' }
            const content = view.renderer.getContents()
                .find(item => item.index === startNavigation.index)
            if (!content) return { ok: false, reason: 'section not loaded' }
            const doc = content.doc
            const start = startNavigation.anchor(doc)
            const end = endNavigation.anchor(doc)
            const range = doc.createRange()
            range.setStart(start.startContainer, start.startOffset)
            range.setEnd(end.endContainer, end.endOffset)
            return {
                ok: true,
                text: range.toString(),
                startCollapsed: start.collapsed,
                endCollapsed: end.collapsed,
            }
        }""",
        selection,
    )


def build_simple_epub(path: Path, chapters: dict[str, str], spine: list[str],
                      title: str = "Feature Bounds Fixture") -> None:
    names = sorted(chapters)
    items = "\n".join(
        f'<item id="c{index}" href="{name}" media-type="application/xhtml+xml"/>'
        for index, name in enumerate(names)
    )
    id_of = {name: f"c{index}" for index, name in enumerate(names)}
    itemrefs = "\n".join(f'<itemref idref="{id_of[name]}"/>' for name in spine)
    opf = f"""<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="id">urn:uuid:6c4e8f12-3370-4b6c-9f0e-2f6f5e1c3371</dc:identifier>
    <dc:title>{html.escape(title)}</dc:title>
    <dc:language>en</dc:language>
    <meta property="dcterms:modified">2020-01-01T00:00:00Z</meta>
  </metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" properties="nav" media-type="application/xhtml+xml"/>
    {items}
  </manifest>
  <spine>
    {itemrefs}
  </spine>
</package>
"""
    nav_links = "\n".join(
        f'<li><a href="{name}">{name}</a></li>' for name in names
    )
    nav = f"""<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en">
<head><title>Contents</title></head>
<body><nav epub:type="toc"><ol>{nav_links}</ol></nav></body>
</html>
"""
    files = {
        "mimetype": b"application/epub+zip",
        "META-INF/container.xml": (
            '<?xml version="1.0"?>'
            '<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">'
            '<rootfiles><rootfile full-path="OEBPS/content.opf" '
            'media-type="application/oebps-package+xml"/></rootfiles></container>'
        ).encode(),
        "OEBPS/content.opf": opf.encode(),
        "OEBPS/nav.xhtml": nav.encode(),
    }
    for name, body in chapters.items():
        doc = f"""<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml"
      xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en">
<head><title>{html.escape(name)}</title></head>
<body>
{body}
</body>
</html>
"""
        files[f"OEBPS/{name}"] = doc.encode()
    stamp = (2020, 1, 1, 0, 0, 0)
    with zipfile.ZipFile(path, "w") as archive:
        info = zipfile.ZipInfo("mimetype", stamp)
        info.compress_type = zipfile.ZIP_STORED
        archive.writestr(info, files["mimetype"])
        for name, data in files.items():
            if name == "mimetype":
                continue
            info = zipfile.ZipInfo(name, stamp)
            info.compress_type = zipfile.ZIP_DEFLATED
            archive.writestr(info, data)


def build_feature_fixtures(fixtures: Path) -> None:
    build_simple_epub(
        fixtures / "repeat.epub",
        {
            "c1.xhtml": (
                "<h1>Chapter One</h1>"
                "<p id=\"p1\">REPEATED_SPINE_TOKEN appears once in this chapter.</p>"
            ),
            "c2.xhtml": (
                "<h1>Chapter Two</h1>"
                "<p id=\"p1\">A second chapter without the repeated token.</p>"
            ),
        },
        ["c1.xhtml", "c1.xhtml", "c2.xhtml"],
    )
    build_simple_epub(
        fixtures / "midnote.epub",
        {
            "c1.xhtml": (
                "<h1>Chapter One</h1>"
                "<p id=\"p1\">BEFORE_HIDDEN_TOKEN stays visible "
                "<a id=\"fnref1\" href=\"#fn1\" epub:type=\"noteref\">1</a>.</p>"
                "<aside id=\"fn1\" epub:type=\"footnote\" role=\"doc-footnote\">"
                "<p>HIDDEN_NOTE_TOKEN belongs to the compact note.</p></aside>"
                "<p id=\"p2\">AFTER_HIDDEN_TOKEN follows the hidden note.</p>"
            ),
        },
        ["c1.xhtml"],
        title="Feature Hidden Note Fixture",
    )
    build_notes_epub(fixtures / "notes.epub")


def test_search_with_excerpts(browser, fixtures: Path) -> None:
    context, page, host, errors = open_book(browser, fixtures)
    initial = state(page)
    features = feature_state(page)
    assert features == {
        "selection": None,
        "canGoBack": False,
        "external": None,
        "results": [],
        "searching": False,
    }, features
    assert initial["selection"] is None and initial["external"] is None, initial
    before_dom = body_html(page)

    busy = page.evaluate(
        """() => {
            window.__featureSearch = window.trial.features.search('the')
            return window.trial.features.state()
        }"""
    )
    assert busy["searching"] is True, busy
    assert busy["results"] == [], busy
    assert state(page)["searching"] is True, state(page)
    results = page.evaluate("() => window.__featureSearch")
    done = feature_state(page)
    assert done["searching"] is False, done
    assert done["results"] == results, (done, results)
    assert 0 < len(results) <= 100, len(results)
    assert all("the" in item["text"].lower() for item in results[:20]), results[:2]

    pier = page.evaluate("() => window.trial.features.search('PIER')")
    assert pier, "pier search returned nothing"
    match = next(
        (item for item in pier if "came out on the pier" in item["text"]), None
    )
    assert match is not None, pier[:3]
    assert "came out on the pier" in match["text"], match
    assert "lamp" in match["text"].lower(), match
    assert "…" in match["text"], match
    assert all("pier" in item["text"].lower() for item in pier), pier[:2]

    twilight = page.evaluate("() => window.trial.features.search('TWILIGHT')")
    assert twilight, "twilight search returned nothing"
    assert all("without twilight" in item["text"].lower() for item in twilight), twilight
    assert "The sun set behind" in twilight[0]["text"], twilight[0]
    assert page.evaluate("c => window.trial.go(c)", twilight[0]["cfi"]) is True
    assert "The evening came down quietly" in visible_text(page), visible_text(page)[:120]

    none = page.evaluate("() => window.trial.features.search('zzzznotfound')")
    assert none == [], none
    cleared = feature_state(page)
    assert cleared["results"] == [] and cleared["searching"] is False, cleared
    empty = page.evaluate("() => window.trial.features.search('   ')")
    assert empty == [], empty

    # A superseded search must not overwrite the newer results.
    latest = page.evaluate(
        """async () => {
            const first = window.trial.features.search('the')
            const second = window.trial.features.search('harbour')
            const [a, b] = await Promise.all([first, second])
            return { a, b, state: window.trial.features.state() }
        }"""
    )
    assert latest["state"]["searching"] is False, latest["state"]
    assert latest["b"], latest
    assert latest["state"]["results"] == latest["b"], latest["state"]
    assert all("harbour" in item["text"].lower() for item in latest["b"]), latest["b"][:2]

    assert not host.rejected and not errors, (host.rejected, errors)
    print(f"search: {len(results)} results/excerpts, CFI navigation, cancellation OK")
    context.close()

    # Search itself changes neither the rendered DOM nor the visible chapter.
    context, page, host, errors = open_book(browser, fixtures)
    before = body_html(page)
    before_cfi = state(page)["cfi"]
    page.evaluate("() => window.trial.features.search('harbour')")
    assert body_html(page) == before
    assert state(page)["cfi"] == before_cfi
    assert not host.rejected and not errors, (host.rejected, errors)
    print("search: rendered book DOM untouched OK")
    context.close()


def test_selection_quote(browser, fixtures: Path) -> None:
    context, page, host, errors = open_book(browser, fixtures)
    assert page.evaluate("() => window.trial.go('OEBPS/c2.xhtml#target')") is True
    before = body_html(page)
    phrase = "twilight. The sun set behind"
    found = select_phrase(page, phrase)
    assert not found["sameNode"], found
    assert found["selectionText"] == phrase, found
    selected = state(page)["selection"]
    assert selected is not None, state(page)
    assert selected["text"] == phrase, selected
    assert selected["start"].startswith("epubcfi("), selected
    assert selected["end"].startswith("epubcfi("), selected
    assert selected["start"] != selected["end"], selected
    features = feature_state(page)
    assert features["selection"] == selected, features

    endpoints = verify_selection_endpoints(page, selected)
    assert endpoints["ok"] is True, endpoints
    assert endpoints["text"] == phrase, endpoints
    assert endpoints["startCollapsed"] and endpoints["endCollapsed"], endpoints

    assert page.evaluate("() => window.trial.features.clearSelection()") is None
    cleared = state(page)
    assert cleared["selection"] is None, cleared
    assert page.evaluate(
        "() => document.querySelector('foliate-view')"
        ".renderer.getContents()[0].doc.defaultView.getSelection().rangeCount"
    ) == 0
    assert body_html(page) == before

    # The stored endpoints navigate to the quoted passage.
    select_phrase(page, phrase)
    selected_again = state(page)["selection"]
    assert selected_again is not None, state(page)
    assert page.evaluate("c => window.trial.go(c)", selected_again["start"]) is True
    assert "evening came down quietly" in visible_text(page).lower(), visible_text(page)[:120]
    assert page.evaluate("c => window.trial.go(c)", selected_again["end"]) is True
    assert "sun set behind" in visible_text(page), visible_text(page)[:120]
    assert body_html(page) == before
    assert not host.rejected and not errors, (host.rejected, errors)
    print("selection: exact text, both endpoint CFIs, round trip, clear OK")
    context.close()


def test_search_traversal_bounds(browser, fixtures: Path) -> None:
    # Repeated spine entries are searched once, and results are not duplicated.
    context, page, host, errors = open_book(browser, fixtures, "repeat.epub")
    page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            window.__sectionLoads = {}
            for (const section of view.book.sections) {
                const original = section.createDocument.bind(section)
                section.createDocument = async () => {
                    const id = section.id
                    window.__sectionLoads[id] = (window.__sectionLoads[id] || 0) + 1
                    return original()
                }
            }
        }"""
    )
    repeated = page.evaluate(
        "() => window.trial.features.search('REPEATED_SPINE_TOKEN')"
    )
    assert len(repeated) == 1, repeated
    assert "REPEATED_SPINE_TOKEN" in repeated[0]["text"], repeated
    loads = page.evaluate("window.__sectionLoads")
    assert loads.get("OEBPS/c1.xhtml") == 1, loads
    assert loads.get("OEBPS/c2.xhtml") == 1, loads
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    # Cumulative section and character budgets stop a search over a huge book.
    context, page, host, errors = open_book(browser, fixtures)
    page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            window.__fakeLoads = 0
            const sections = []
            for (let i = 0; i < 400; i++) {
                sections.push({
                    id: 'fake-' + i,
                    cfi: 'epubcfi(/6/' + ((i + 1) * 2) + ')',
                    createDocument: async () => {
                        window.__fakeLoads++
                        const doc = document.implementation.createHTMLDocument('')
                        const p = doc.createElement('p')
                        p.textContent = i === 399
                            ? 'LAST_FAKE_SECTION_TOKEN'
                            : 'ordinary fake section text'
                        doc.body.appendChild(p)
                        return doc
                    },
                })
            }
            view.book.sections = sections
        }"""
    )
    late_section = page.evaluate(
        "() => window.trial.features.search('LAST_FAKE_SECTION_TOKEN')"
    )
    assert late_section == [], late_section
    loads = page.evaluate("window.__fakeLoads")
    assert 0 < loads <= 256, loads
    assert loads < 400, loads

    page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            const chunk = 'ordinary filler words for the cumulative search traversal bound. '
            const textFor = index => {
                if (index !== 2) {
                    return chunk.repeat(Math.ceil(700000 / chunk.length)).slice(0, 700000)
                }
                const prefix = 'EARLY_THIRD_TOKEN '
                const filler = chunk.repeat(Math.ceil(700000 / chunk.length))
                return (prefix + filler).slice(0, 700000) + ' LATE_THIRD_TOKEN'
            }
            window.__fakeCharLoads = 0
            const sections = []
            for (let i = 0; i < 3; i++) {
                sections.push({
                    id: 'chars-' + i,
                    cfi: 'epubcfi(/6/' + ((i + 1) * 2) + ')',
                    createDocument: async () => {
                        window.__fakeCharLoads++
                        const doc = document.implementation.createHTMLDocument('')
                        const p = doc.createElement('p')
                        p.textContent = textFor(i)
                        doc.body.appendChild(p)
                        return doc
                    },
                })
            }
            view.book.sections = sections
        }"""
    )
    late_char = page.evaluate(
        "() => window.trial.features.search('LATE_THIRD_TOKEN')"
    )
    assert late_char == [], late_char
    assert page.evaluate("window.__fakeCharLoads") == 3
    early_char = page.evaluate(
        "() => window.trial.features.search('EARLY_THIRD_TOKEN')"
    )
    assert early_char and "EARLY_THIRD_TOKEN" in early_char[0]["text"], early_char
    assert not host.rejected and not errors, (host.rejected, errors)
    print("search: cumulative traversal bounds and repeated spine OK")
    context.close()


def test_hidden_note_boundaries(browser, fixtures: Path) -> None:
    # A hidden compact note between two visible paragraphs must not leak into
    # speech text or become a quote with temporary/hidden CFI endpoints.
    context, page, host, errors = open_book(browser, fixtures, "midnote.epub")
    hidden = page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            const doc = view.renderer.getContents()[0].doc
            return [...doc.querySelectorAll('[data-notes-hidden]')].map(el => el.id)
        }"""
    )
    assert hidden == ["fn1"], hidden
    raw = page.evaluate(
        "() => document.querySelector('foliate-view').lastLocation.range.toString()"
    )
    assert "HIDDEN_NOTE_TOKEN" in raw, raw
    speech = page.evaluate("() => window.trial.features.speechText()")
    assert "HIDDEN_NOTE_TOKEN" not in speech, speech
    assert "BEFORE_HIDDEN_TOKEN" in speech, speech
    assert "AFTER_HIDDEN_TOKEN" in speech, speech

    crossing = page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            const doc = view.renderer.getContents()[0].doc
            const p1 = doc.getElementById('p1').firstChild
            const p2 = doc.getElementById('p2').firstChild
            const range = doc.createRange()
            range.setStart(p1, 0)
            range.setEnd(p2, p2.nodeValue.length)
            const selection = doc.defaultView.getSelection()
            selection.removeAllRanges()
            selection.addRange(range)
            return { raw: range.toString(), selection: window.trial.features.state().selection }
        }"""
    )
    assert "HIDDEN_NOTE_TOKEN" in crossing["raw"], crossing
    assert crossing["selection"] is None, crossing

    inside_hidden = page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            const doc = view.renderer.getContents()[0].doc
            const range = doc.createRange()
            range.selectNodeContents(doc.getElementById('fn1'))
            const selection = doc.defaultView.getSelection()
            selection.removeAllRanges()
            selection.addRange(range)
            return window.trial.features.state().selection
        }"""
    )
    assert inside_hidden is None, inside_hidden

    visible = page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            const doc = view.renderer.getContents()[0].doc
            const p2 = doc.getElementById('p2').firstChild
            const range = doc.createRange()
            range.setStart(p2, 0)
            range.setEnd(p2, p2.nodeValue.length)
            const selection = doc.defaultView.getSelection()
            selection.removeAllRanges()
            selection.addRange(range)
            return window.trial.features.state().selection
        }"""
    )
    assert visible is not None, visible
    assert visible["text"] == "AFTER_HIDDEN_TOKEN follows the hidden note.", visible
    endpoints = verify_selection_endpoints(page, visible)
    assert endpoints["ok"] is True and endpoints["text"] == visible["text"], endpoints
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    # Overlay note clones live outside the authored body; selecting them must
    # not produce a quote CFI, and marked-note text is excluded from search.
    context, page, host, errors = open_book(browser, fixtures, "notes.epub")
    overlay = page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            const doc = view.renderer.getContents()[0].doc
            const slot = doc.querySelector('[data-notes-slot]')
            const target = slot?.querySelector('[data-notes-note]') || slot
            if (!target) return null
            const range = doc.createRange()
            range.selectNodeContents(target)
            const selection = doc.defaultView.getSelection()
            selection.removeAllRanges()
            selection.addRange(range)
            return { raw: range.toString(), selection: window.trial.features.state().selection }
        }"""
    )
    assert overlay is not None and "NOTE_ONE_TOKEN" in overlay["raw"], overlay
    assert overlay["selection"] is None, overlay
    page.evaluate("() => window.trial.features.clearSelection()")
    hidden_search = page.evaluate(
        "() => window.trial.features.search('NOTE_')"
    )
    assert hidden_search == [], hidden_search
    visible_search = page.evaluate(
        "() => window.trial.features.search('A road along the northern shore')"
    )
    assert visible_search, visible_search
    assert all(
        "road" in item["text"].lower() for item in visible_search
    ), visible_search[:2]
    assert not host.rejected and not errors, (host.rejected, errors)
    context.close()

    # The explicit exclusion also applies in popup mode, where notes are visible.
    popup_settings = dict(BASE_SETTINGS, footnotes=False)
    context, page, host, errors = open_book(
        browser, fixtures, "notes.epub", settings=popup_settings
    )
    assert page.evaluate("() => window.trial.features.search('NOTE_')") == []
    assert not host.rejected and not errors, (host.rejected, errors)
    print("hidden notes: quotes/speech/overlay CFIs and search exclusion OK")
    context.close()


def test_links_history_and_external(browser, fixtures: Path) -> None:
    context, page, host, errors = open_book(browser, fixtures)
    opened = state(page)
    original_cfi = opened["cfi"]
    original_text = visible_text(page)
    assert opened["external"] is None and opened["canGoBack"] is False, opened
    page.evaluate(
        "() => { window.__opened = []; window.open = (...args) => { "
        "window.__opened.push(args); return null; }; }"
    )

    # Synthetic link clicks are not a user gesture: no handoff, no navigation.
    page.evaluate(
        "() => document.querySelector('foliate-view').renderer.getContents()[0]"
        ".doc.querySelector('#external-link').click()"
    )
    page.wait_for_timeout(200)
    untrusted = state(page)
    assert untrusted["external"] is None, untrusted
    assert untrusted["cfi"] == original_cfi, untrusted
    assert page.evaluate("location.href") == ORIGIN + "index.html"
    assert page.evaluate("window.__opened.length") == 0
    assert not any("example.invalid" in url for url in host.requests), host.requests

    # Directly dispatched external-link events are also cancelled and ignored.
    dispatched = page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            const event = new CustomEvent('external-link', {
                cancelable: true,
                detail: { a: null, href_: 'https://example.invalid/auto' },
            })
            const allowed = view.dispatchEvent(event)
            return { allowed, external: window.trial.features.state().external }
        }"""
    )
    assert dispatched["allowed"] is False, dispatched
    assert dispatched["external"] is None, dispatched

    # A trusted gesture records an https URL for the host; nothing opens.
    external_point = link_center(page, "#external-link")
    page.mouse.click(external_point["x"], external_point["y"])
    page.wait_for_timeout(300)
    external = state(page)
    assert external["external"] == "https://example.invalid/external", external
    assert external["cfi"] == original_cfi, external
    assert external["canGoBack"] is False, external
    assert page.evaluate("location.href") == ORIGIN + "index.html"
    assert page.evaluate("window.__opened.length") == 0
    assert not any("example.invalid" in url for url in host.requests), host.requests
    assert page.evaluate("() => window.trial.features.clearExternal()") is None
    assert state(page)["external"] is None, state(page)

    # Replaying the same link without a fresh gesture does nothing.
    page.evaluate(
        "() => document.querySelector('foliate-view').renderer.getContents()[0]"
        ".doc.querySelector('#external-link').click()"
    )
    page.wait_for_timeout(150)
    assert state(page)["external"] is None, state(page)

    # Trusted internal link navigates and can be returned from.
    internal_point = link_center(page, "#to-target")
    page.mouse.click(internal_point["x"], internal_point["y"])
    page.wait_for_timeout(700)
    moved = state(page)
    assert moved["fraction"] > opened["fraction"] + 0.2, moved
    assert moved["canGoBack"] is True, moved
    assert "The evening came down quietly" in visible_text(page), visible_text(page)[:120]
    assert page.evaluate("() => window.trial.features.back()") is True
    page.wait_for_timeout(300)
    restored = state(page)
    assert restored["cfi"] == original_cfi, restored
    assert restored["canGoBack"] is False, restored
    assert abs(restored["fraction"] - opened["fraction"]) < 0.001, (restored, opened)
    assert "A road along the northern shore" in visible_text(page), visible_text(page)[:120]
    assert visible_text(page) == original_text
    assert page.evaluate("() => window.trial.features.back()") is False
    assert not host.rejected and not errors, (host.rejected, errors)
    print("links: internal return history, external handoff on gesture only OK")
    context.close()

    # HTTP/S only: javascript: and data: links are rejected, http is accepted.
    context, page, host, errors = open_book(browser, fixtures)
    page.evaluate(
        """() => {
            const doc = document.querySelector('foliate-view')
                .renderer.getContents()[0].doc
            const heading = doc.querySelector('h1')
            const anchor = doc.createElement('a')
            anchor.id = 'unsafe-link'
            anchor.setAttribute('href', 'javascript:alert(1)')
            anchor.textContent = ' unsafe'
            anchor.style.display = 'inline-block'
            heading.append(anchor)
            window.__opened = []
            window.open = (...args) => { window.__opened.push(args); return null }
        }"""
    )
    point = link_center(page, "#unsafe-link")
    page.mouse.click(point["x"], point["y"])
    page.wait_for_timeout(200)
    assert state(page)["external"] is None, state(page)
    assert page.evaluate("window.__opened.length") == 0
    for scheme in ("data:text/html,unsafe", "file:///etc/passwd"):
        page.evaluate(
            "(href) => document.querySelector('foliate-view')"
            ".renderer.getContents()[0].doc.querySelector('#unsafe-link')"
            ".setAttribute('href', href)",
            scheme,
        )
        point = link_center(page, "#unsafe-link")
        page.mouse.click(point["x"], point["y"])
        page.wait_for_timeout(150)
        assert state(page)["external"] is None, state(page)
        assert page.evaluate("window.__opened.length") == 0
    page.evaluate(
        "() => document.querySelector('foliate-view').renderer.getContents()[0]"
        ".doc.querySelector('#unsafe-link').setAttribute('href', 'http://example.invalid/http')"
    )
    point = link_center(page, "#unsafe-link")
    page.mouse.click(point["x"], point["y"])
    page.wait_for_timeout(200)
    assert state(page)["external"] == "http://example.invalid/http", state(page)
    assert page.evaluate("window.__opened.length") == 0
    assert not any("example.invalid" in url for url in host.requests), host.requests
    assert not host.rejected and not errors, (host.rejected, errors)
    print("external: javascript/data/file rejected, http/https only OK")
    context.close()


def test_speech_and_accessibility(browser, fixtures: Path) -> None:
    context, page, host, errors = open_book(browser, fixtures)
    speech = page.evaluate("() => window.trial.features.speechText()")
    assert isinstance(speech, str) and speech, speech
    assert "A road along the northern shore" in speech, speech[:160]
    assert "\n" not in speech and "  " not in speech, speech[:160]
    assert "(70)" not in speech, speech[-160:]
    assert "Chapter Three" not in speech, speech[-160:]
    full_text = page.evaluate(
        "() => document.querySelector('foliate-view')"
        ".renderer.getContents()[0].doc.body.innerText"
    )
    assert len(speech) < len(full_text), (len(speech), len(full_text))
    visible = visible_text(page).replace("\n", " ")
    assert " ".join(visible.split()) in speech or speech in " ".join(visible.split())

    a11y = page.evaluate(
        """() => {
            const view = document.querySelector('foliate-view')
            const content = view.renderer.getContents()[0]
            const doc = content.doc
            const frame = doc.defaultView.frameElement
            return {
                role: view.getAttribute('role'),
                label: view.getAttribute('aria-label'),
                frameTitle: frame.getAttribute('title'),
                frameLabel: frame.getAttribute('aria-label'),
                lang: doc.documentElement.getAttribute('lang'),
                heading: doc.querySelector('h1')?.textContent ?? '',
            }
        }"""
    )
    assert a11y["role"] == "region", a11y
    assert a11y["label"] == "Perigee Trial Fixture", a11y
    assert a11y["frameTitle"] == "Chapter One", a11y
    assert a11y["frameLabel"] == "Chapter One", a11y
    assert a11y["lang"] == "en", a11y
    assert a11y["heading"] == "Chapter One", a11y

    assert page.evaluate("() => window.trial.next()") is True
    page.wait_for_timeout(500)
    speech_next = page.evaluate("() => window.trial.features.speechText()")
    assert speech_next and speech_next != speech, speech_next[:120]
    assert "A road along the northern shore" not in speech_next or "(7)" in speech_next

    assert page.evaluate("() => window.trial.go('OEBPS/c2.xhtml#target')") is True
    speech_target = page.evaluate("() => window.trial.features.speechText()")
    assert "The evening came down quietly" in speech_target, speech_target[:160]
    assert "Chapter One" not in speech_target, speech_target[:160]
    frame_after = page.evaluate(
        "() => document.querySelector('foliate-view')"
        ".renderer.getContents()[0].doc.defaultView.frameElement.getAttribute('title')"
    )
    assert frame_after == "Chapter Two", frame_after

    # Chromium's accessibility tree exposes the frame title and book text.
    cdp = context.new_cdp_session(page)
    frame_ids = []

    def collect_frames(node):
        frame_ids.append(node["frame"]["id"])
        for child in node.get("childFrames", []):
            collect_frames(child)

    collect_frames(cdp.send("Page.getFrameTree")["frameTree"])
    assert len(frame_ids) >= 2, frame_ids
    names = []
    for frame_id in frame_ids:
        tree = cdp.send("Accessibility.getFullAXTree", {"frameId": frame_id})
        for node in tree.get("nodes", []):
            names.append(node.get("name", {}).get("value", ""))
    assert any("Chapter Two" in name for name in names), names[:60]
    assert any("The evening came down quietly" in name for name in names), names[:60]

    assert not host.rejected and not errors, (host.rejected, errors)
    print("speech: visible page text synchronous; accessibility attributes/tree OK")
    context.close()


def main() -> int:
    ensure_vendor()
    if not (ASSETS / "search.js").is_file():
        raise SystemExit("missing pinned search.js; run tools/foliate/fetch.py")
    with tempfile.TemporaryDirectory(prefix="perigee-foliate-features-") as tmp:
        fixtures = Path(tmp)
        make_fixtures(fixtures)
        build_feature_fixtures(fixtures)
        with sync_playwright() as playwright:
            browser = launch_browser(playwright)
            print("Chromium", browser.version)
            try:
                test_search_with_excerpts(browser, fixtures)
                test_search_traversal_bounds(browser, fixtures)
                test_selection_quote(browser, fixtures)
                test_hidden_note_boundaries(browser, fixtures)
                test_links_history_and_external(browser, fixtures)
                test_speech_and_accessibility(browser, fixtures)
            finally:
                browser.close()
    print("Foliate trial features: desktop browser test passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())
