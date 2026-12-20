#!/usr/bin/env python3
"""Desktop browser test for the Perigee foliate-js stage-2 footnotes.

Run after (or with) tools/foliate/fetch.py:

    python3 tools/foliate/fetch.py
    uv run --with playwright==1.66.0 python tools/foliate/test_notes.py

Environment:
    CHROME  optional path to a Chrome/Chromium binary

Uses the public notes.epub fixture from make_notes_fixtures.py and the same
desktop Chromium host emulation as test_reader.py.  This is not Android
WebView, Java, process death or hardware accessibility.
"""

from __future__ import annotations

import re
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

from playwright.sync_api import sync_playwright

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

from make_notes_fixtures import (  # noqa: E402
    NOTE_CROSS,
)
from test_reader import (  # noqa: E402
    BASE_SETTINGS,
    CHANGED_SETTINGS,
    ORIGIN,
    Host,
    ensure_vendor,
    launch_browser,
    wait_ready,
)

def make_notes_fixture(out: Path) -> Path:
    out.mkdir(parents=True, exist_ok=True)
    subprocess.run(
        [sys.executable, str(HERE / "make_notes_fixtures.py"), str(out)],
        check=True,
        stdout=subprocess.DEVNULL,
    )
    return out / "notes.epub"


def open_page(browser, fixtures: Path, width=400, height=800):
    host = Host(fixtures, "notes.epub")
    context = browser.new_context(
        viewport={"width": width, "height": height},
        service_workers="block",
    )
    page = context.new_page()
    errors: list[str] = []
    page.on("pageerror", lambda error: errors.append(
        "pageerror: " + str(error) + "\n" + str(getattr(error, "stack", ""))
    ))
    page.route("**/*", host)
    page.goto(ORIGIN + "index.html")
    page.wait_for_function(
        "window.trial && typeof window.trial.state === 'function'",
        timeout=10000,
    )
    return context, page, host, errors


def open_book(browser, fixtures: Path, *, footnotes=True, width=400, height=800):
    context, page, host, errors = open_page(browser, fixtures, width, height)
    settings = dict(BASE_SETTINGS, footnotes=footnotes)
    assert page.evaluate("s => window.trial.open(s, '')", settings) is True
    wait_ready(page)
    page.wait_for_timeout(150)
    return context, page, host, errors


def inspect(page):
    return page.evaluate("""() => {
      const view = document.querySelector('foliate-view')
      const renderer = view.renderer
      const content = renderer.getContents()[0]
      const doc = content.doc
      const root = doc.documentElement
      const rootS = doc.defaultView.getComputedStyle(root)
      const sample = doc.querySelector('body p')
      const ps = doc.defaultView.getComputedStyle(sample)
      const H = root.clientHeight
      const padLeft = parseFloat(rootS.paddingLeft) || 0
      const colWidth = parseFloat(rootS.columnWidth) || 0
      const gap = parseFloat(rootS.columnGap) || 0
      const step = colWidth + gap
      const reserve = parseFloat(root.style.paddingBottom || '0') || 0
      const leafForX = x => step > 0 ? Math.max(0, Math.floor((x - padLeft) / step + 0.0001)) : 0
      const rect = el => { const b = el.getBoundingClientRect(); return {left:b.left, top:b.top, right:b.right, bottom:b.bottom, width:b.width, height:b.height} }
      const leafOf = el => leafForX(el.getBoundingClientRect().left)
      const range = view.lastLocation?.range
      const rangeRect = range?.getBoundingClientRect()
      const leaves = new Set()
      if (range) {
        for (const r of range.getClientRects()) {
          if (r.width > 0 && r.height > 0) leaves.add(leafForX(r.left))
        }
      }
      const slots = [...root.querySelectorAll(':scope > [data-notes-slot]')].map(slot => ({
        leaf: Number(slot.getAttribute('data-notes-leaf')),
        rect: rect(slot),
        notes: [...slot.querySelectorAll('[data-notes-note]')].map(note => ({
          for: note.getAttribute('data-notes-for'),
          text: note.textContent,
          rect: rect(note),
          fontSize: doc.defaultView.getComputedStyle(note).fontSize,
          lineHeight: doc.defaultView.getComputedStyle(note).lineHeight,
        })),
      })).sort((a, b) => a.leaf - b.leaf)
      const refs = {}
      for (const a of doc.querySelectorAll('a[id^="fnref"]')) {
        refs[a.id] = { leaf: leafOf(a), rect: rect(a) }
      }
      const hidden = [...doc.querySelectorAll('[data-notes-hidden]')].map(el => el.id)
      const notes = [...doc.body.querySelectorAll('aside[id]')].map(el => ({
        id: el.id,
        hidden: el.hasAttribute('data-notes-hidden'),
        parent: el.parentElement?.localName,
      }))
      // Highest visible main-text rect bottom inside each visible leaf.
      let maxMainBottom = -Infinity
      const walker = doc.createTreeWalker(doc.body, NodeFilter.SHOW_TEXT)
      for (let node = walker.nextNode(); node; node = walker.nextNode()) {
        if (!node.nodeValue.trim()) continue
        const parent = node.parentElement
        if (!parent || parent.closest('[data-notes-hidden]')) continue
        const style = doc.defaultView.getComputedStyle(parent)
        if (style.display === 'none' || style.visibility === 'hidden') continue
        const r = doc.createRange()
        r.selectNodeContents(node)
        for (const q of r.getClientRects()) {
          if (q.width <= 0 || q.height <= 0) continue
          if (leaves.has(leafForX(q.left))) maxMainBottom = Math.max(maxMainBottom, q.bottom)
        }
      }
      return {
        index: content.index,
        page: renderer.page,
        pages: renderer.pages,
        atEnd: renderer.atEnd,
        H,
        padLeft,
        colWidth,
        gap,
        step,
        reserve,
        lineHeight: parseFloat(ps.lineHeight) || 0,
        fontSize: parseFloat(ps.fontSize) || 0,
        rootStyle: { padding: root.style.padding, width: root.style.width },
        frameWidth: doc.defaultView.frameElement?.style.width || '',
        visibleLeaves: [...leaves].sort((a, b) => a - b),
        visibleRangeLeft: rangeRect?.left ?? null,
        visibleRangeRight: rangeRect?.right ?? null,
        text: range?.toString() ?? '',
        slots,
        refs,
        hidden,
        notes,
        maxMainBottom,
        bodyChildren: [...doc.body.children].map(el => ({
          tag: el.localName,
          id: el.id || '',
          hidden: el.hasAttribute('data-notes-hidden'),
        })),
        scripts: doc.querySelectorAll('script').length,
        notePages: doc.querySelectorAll('.note-page').length,
        notesLayerParents: [...root.querySelectorAll('[data-notes-slot]')].map(el => el.parentElement === root),
      }
    }""")


def slot_for(state, note_id):
    for slot in state["slots"]:
        for note in slot["notes"]:
            if note["for"] == note_id:
                return slot, note
    return None, None


def visible_note_ids(state):
    visible = set(state["visibleLeaves"])
    out = []
    for slot in state["slots"]:
        if slot["leaf"] in visible:
            out.extend(note["for"] for note in slot["notes"])
    return out


def normalized(text: str) -> str:
    return re.sub(r"\s+", " ", text).strip()


def assert_slots_geom(state):
    """Every overlay slot is on its citing leaf, inside its column, not overlapping text."""
    reserve = state["reserve"]
    for note_id, ref in state["refs"].items():
        slot, note = slot_for(state, note_id)
        if slot is None:
            continue
        assert ref["leaf"] == slot["leaf"], (note_id, ref, slot["leaf"])
    text_limit = state["H"] - reserve
    for slot in state["slots"]:
        column_left = state["padLeft"] + slot["leaf"] * state["step"]
        column_right = column_left + state["colWidth"]
        assert slot["rect"]["left"] >= column_left - 0.6, slot
        assert slot["rect"]["right"] <= column_right + 0.6, slot
        assert slot["rect"]["bottom"] <= state["H"] + 0.6, slot
        assert slot["rect"]["top"] >= text_limit - 0.6, (slot, text_limit)
        for i, note in enumerate(slot["notes"]):
            assert note["rect"]["top"] >= text_limit - 0.6, (note, text_limit)
            assert note["rect"]["bottom"] <= state["H"] + 0.6, (note, state["H"])
            assert note["rect"]["width"] <= state["colWidth"] + 0.6, note
            if i + 1 < len(slot["notes"]):
                nxt = slot["notes"][i + 1]
                assert note["rect"]["bottom"] <= nxt["rect"]["top"] + 0.6, (note, nxt)
    if state["slots"]:
        assert state["maxMainBottom"] <= text_limit + 1.0, (state["maxMainBottom"], text_limit)


def test_popup_mode(browser, fixtures):
    context, page, host, errors = open_book(browser, fixtures, footnotes=False)
    try:
        before = inspect(page)
        assert before["slots"] == [] and before["hidden"] == [], before
        assert before["reserve"] == 0, before
        assert before["notePages"] == 0, before
        assert before["scripts"] == 0, before
        cfi = page.evaluate("window.trial.state().cfi")
        page_index = before["index"]

        def click(ref_id):
            page.evaluate(
                "id => document.querySelector('foliate-view').renderer"
                ".getContents()[0].doc.getElementById(id).click()",
                ref_id,
            )
            page.wait_for_timeout(120)

        def popup_text():
            return page.evaluate(
                "() => { const p = document.querySelector('[data-notes-popup]');"
                " return p && !p.hidden ? p.querySelector('[data-notes-popup-body]').innerText : null }"
            )

        click("fnref1")
        assert "NOTE_ONE_TOKEN" in popup_text(), popup_text()
        assert page.evaluate("window.trial.state().cfi") == cfi
        assert inspect(page)["index"] == page_index
        page.evaluate("document.querySelector('[data-notes-popup]').click()")
        page.wait_for_timeout(50)
        assert popup_text() is None

        click("fnref2a")
        assert "NOTE_TWO_A_TOKEN" in popup_text()
        page.keyboard.press("Escape")
        page.wait_for_timeout(50)
        assert popup_text() is None

        click("fnref4")
        assert NOTE_CROSS in normalized(popup_text() or "")
        assert inspect(page)["index"] == page_index
        assert page.evaluate("window.trial.state().cfi") == cfi
        page.evaluate("document.querySelector('[data-notes-popup-close]').click()")
        page.wait_for_timeout(50)
        assert popup_text() is None

        click("fnref5")
        huge_text = normalized(popup_text() or "")
        assert "NOTE_HUGE_TOKEN" in huge_text and "NOTE_HUGE_END_TOKEN" in huge_text
        scrollable = page.evaluate(
            "() => { const p = document.querySelector('[data-notes-popup-panel]');"
            " return p.scrollHeight > p.clientHeight + 1 }"
        )
        assert scrollable is True
        page.keyboard.press("Escape")
        page.wait_for_timeout(50)
        assert popup_text() is None

        # Ordinary internal and external links still use the normal path.
        assert page.evaluate("window.trial.go('OEBPS/c2.xhtml#target')")
        page.wait_for_timeout(250)
        assert "Chapter Two" in page.evaluate(
            "document.querySelector('foliate-view').lastLocation?.range?.toString() || ''"
        )
        assert page.evaluate("window.trial.go('OEBPS/c1.xhtml')")
        page.wait_for_timeout(250)
        before_external = page.evaluate("window.trial.state().cfi")
        page.evaluate(
            "document.querySelector('foliate-view').renderer.getContents()[0].doc"
            ".getElementById('external-link').click()"
        )
        page.wait_for_timeout(150)
        assert page.evaluate("window.trial.state().cfi") == before_external
        assert host.rejected == [] and errors == []
        print("popup mode: short, multiple, cross-file, long, close paths, links OK")
    finally:
        context.close()


def test_compact_mode(browser, fixtures):
    context, page, host, errors = open_book(browser, fixtures, footnotes=True)
    try:
        st = inspect(page)
        assert st["index"] == 0 and st["slots"], st
        assert set(["fn1", "fn2a", "fn2b", "fn3"]).issubset(set(st["hidden"])), st["hidden"]
        assert "fn5" not in st["hidden"], st["hidden"]
        assert st["reserve"] > 0, st
        assert st["notePages"] == 0, st
        assert st["scripts"] == 0, st

        # Each fitting note is on the leaf that cites it, in citation order.
        slot1, note1 = slot_for(st, "fn1")
        assert slot1 is not None and note1 is not None
        assert st["refs"]["fnref1"]["leaf"] == slot1["leaf"], (st["refs"]["fnref1"], slot1["leaf"])
        assert "NOTE_ONE_TOKEN" in visible_text_for(page, st)
        assert abs(float(note1["fontSize"].removesuffix("px")) - st["fontSize"] * 0.8) < 0.2

        # Both notes cited from the same line share that line's leaf in order.
        slot2, note2a = slot_for(st, "fn2a")
        slot2b, note2b = slot_for(st, "fn2b")
        assert slot2 is not None and slot2 is slot2b, (slot2, slot2b)
        assert st["refs"]["fnref2a"]["leaf"] == slot2["leaf"]
        assert st["refs"]["fnref2b"]["leaf"] == slot2["leaf"]
        assert [n["for"] for n in slot2["notes"]] == ["fn2a", "fn2b"], slot2
        assert "NOTE_TWO_A_TOKEN" in note2a["text"] and "NOTE_TWO_B_TOKEN" in note2b["text"]
        assert note2a["rect"]["bottom"] <= note2b["rect"]["top"] + 0.6, (note2a, note2b)
        assert_slots_geom(st)

        # Turning to the next leaf removes the previous leaf's note and shows
        # only notes cited by that next leaf.
        assert page.evaluate("window.trial.next()") is True
        page.wait_for_timeout(150)
        st2 = inspect(page)
        assert st2["index"] == 0 and st2["page"] == 2, (st2["index"], st2["page"])
        assert "NOTE_ONE_TOKEN" not in st2["text"]
        visible2 = visible_note_ids(st2)
        assert "fn1" not in visible2, visible2
        for note_id in visible2:
            slot, _ = slot_for(st2, note_id)
            assert slot["leaf"] in st2["visibleLeaves"], (note_id, slot["leaf"], st2["visibleLeaves"])
        assert "NOTE_ONE_TOKEN" not in visible_text_for(page, st2)
        assert page.evaluate("window.trial.prev()") is True
        page.wait_for_timeout(150)

        # Boundary note: the citation is near the bottom of the text area and
        # still shares its leaf with the whole note.
        st = inspect(page)
        slot3, note3 = slot_for(st, "fn3")
        assert slot3 is not None and note3 is not None, st["slots"]
        ref3 = st["refs"]["fnref3"]
        text_limit = st["H"] - st["reserve"]
        assert ref3["leaf"] == slot3["leaf"], (ref3, slot3["leaf"])
        assert ref3["rect"]["bottom"] <= text_limit + 0.6, (ref3, text_limit)
        assert text_limit - ref3["rect"]["bottom"] < 2 * st["lineHeight"], (ref3, text_limit)
        assert note3["rect"]["top"] >= text_limit - 0.6, (note3, text_limit)
        assert_slots_geom(st)

        # Cross-file note is shown in chapter 1 and still exists, hidden, in
        # chapter 2; its slot is aligned to the citing leaf in chapter 1.
        slot4, note4 = slot_for(st, "fn4")
        assert slot4 is not None and "NOTE_CROSS_TOKEN" in note4["text"], st["slots"]
        assert st["refs"]["fnref4"]["leaf"] == slot4["leaf"]

        # Compact citation tap stays on the page; overlay backlink works.
        before_cfi = page.evaluate("window.trial.state().cfi")
        page.evaluate(
            "document.querySelector('foliate-view').renderer.getContents()[0].doc"
            ".getElementById('fnref1').click()"
        )
        page.wait_for_timeout(150)
        assert page.evaluate("window.trial.state().cfi") == before_cfi
        assert inspect(page)["index"] == 0
        page.evaluate(
            "document.querySelector('foliate-view').renderer.getContents()[0].doc"
            ".querySelector('[data-notes-slot] [data-notes-for=\"fn1\"] a.backlink').click()"
        )
        page.wait_for_timeout(250)
        assert inspect(page)["index"] == 0
        assert errors == []

        # Cross-file citation tap stays put; its overlay back link returns to
        # the cross-file reference in chapter 1.
        cross_cfi = page.evaluate("window.trial.state().cfi")
        page.evaluate(
            "document.querySelector('foliate-view').renderer.getContents()[0].doc"
            ".getElementById('fnref4').click()"
        )
        page.wait_for_timeout(150)
        assert page.evaluate("window.trial.state().cfi") == cross_cfi
        page.evaluate(
            "document.querySelector('foliate-view').renderer.getContents()[0].doc"
            ".querySelector('[data-notes-slot] [data-notes-for=\"fn4\"] a.backlink').click()"
        )
        page.wait_for_function(
            "document.querySelector('foliate-view').lastLocation?.range"
            "?.toString()?.includes('A cross-file reference lives here')",
            timeout=10000,
        )
        assert inspect(page)["index"] == 0
        page.wait_for_timeout(150)

        # Fallback long note: no overlay, normal link to authored endnote and back.
        assert slot_for(st, "fn5") == (None, None), st["slots"]
        fn5 = next(n for n in st["notes"] if n["id"] == "fn5")
        assert fn5["hidden"] is False, fn5
        page.evaluate(
            "document.querySelector('foliate-view').renderer.getContents()[0].doc"
            ".getElementById('fnref5').click()"
        )
        page.wait_for_function(
            "document.querySelector('foliate-view').lastLocation?.range"
            "?.toString()?.includes('NOTE_HUGE_TOKEN')",
            timeout=10000,
        )
        assert inspect(page)["index"] == 0
        page.evaluate(
            "document.querySelector('foliate-view').renderer.getContents()[0].doc"
            ".querySelector('#fn5 a.backlink').click()"
        )
        page.wait_for_function(
            "document.querySelector('foliate-view').lastLocation?.range"
            "?.toString()?.includes('A very long note is cited here')",
            timeout=10000,
        )
        assert inspect(page)["index"] == 0
        page.wait_for_timeout(150)

        # Chapter 2: cross-file note stays hidden; its local note is compact.
        assert page.evaluate("window.trial.go('OEBPS/c2.xhtml')") is True
        page.wait_for_timeout(300)
        stc2 = inspect(page)
        assert stc2["index"] == 1 and stc2["slots"], stc2
        fn4_c2 = next(n for n in stc2["notes"] if n["id"] == "fn4")
        fn6_c2 = next(n for n in stc2["notes"] if n["id"] == "fn6")
        assert fn4_c2["hidden"] is True, fn4_c2
        assert fn6_c2["hidden"] is True, fn6_c2
        assert slot_for(stc2, "fn4") == (None, None), stc2["slots"]
        slot6, note6 = slot_for(stc2, "fn6")
        assert slot6 is not None and "NOTE_SECOND_TOKEN" in note6["text"], stc2["slots"]
        assert_slots_geom(stc2)

        # Chapter 3: long but fitting note stays whole on its citing leaf.
        assert page.evaluate("window.trial.go('OEBPS/c3.xhtml')") is True
        page.wait_for_timeout(300)
        stc3 = inspect(page)
        assert stc3["index"] == 2, stc3
        slot7, note7 = slot_for(stc3, "fn7")
        assert slot7 is not None, stc3["slots"]
        assert "NOTE_LONG_TOKEN" in note7["text"] and "NOTE_LONG_END_TOKEN" in note7["text"]
        assert stc3["refs"]["fnref7"]["leaf"] == slot7["leaf"]
        assert_slots_geom(stc3)
        assert errors == [] and host.rejected == [], (errors, host.rejected)
        print("compact mode: same-page, multiple, boundary, cross-file, long, links/back OK")
    finally:
        context.close()


def visible_text_for(page, state):
    # Text of overlay notes visible on the current leaves plus the page range.
    pieces = [state["text"]]
    for note_id in visible_note_ids(state):
        slot, note = slot_for(state, note_id)
        if note:
            pieces.append(note["text"])
    return normalized(" ".join(pieces))


def without_space(text: str) -> str:
    return re.sub(r"\s+", "", text)


def collect_coverage(page):
    """Walk forward to the renderer's terminal page without repeating one."""
    pages = []
    seen = set()
    for _ in range(400):
        st = inspect(page)
        key = (st["index"], st["page"])
        assert key not in seen, f"repeated page {key} during coverage traversal"
        seen.add(key)
        pages.append(st)
        if st["atEnd"]:
            return pages
        assert page.evaluate("window.trial.next()") is True
        page.wait_for_timeout(90)
    raise AssertionError(
        f"coverage traversal did not reach terminal page after {len(pages)} pages"
    )


XHTML = "{http://www.w3.org/1999/xhtml}"
EPUB_TYPE = "{http://www.idpf.org/2007/ops}type"


def aside_is_overlay_notes(el) -> bool:
    kinds = (el.get(EPUB_TYPE) or "").split()
    return "footnote" in kinds or el.get("role") == "doc-footnote"


def fixture_expectations(epub_path: Path):
    """Expected visible main text order and overlay notes from the fixture.

    Compact footnotes leave the authored flow and are rendered on the page of
    their citation; the endnote (the whole huge note) stays in the authored
    main-text stream.  The fixture defines both, not the chapter DOM.
    """
    names = ("OEBPS/c1.xhtml", "OEBPS/c2.xhtml", "OEBPS/c3.xhtml")
    with zipfile.ZipFile(epub_path) as archive:
        bodies = []
        note_info = {}
        for index, name in enumerate(names):
            root = ET.fromstring(archive.read(name).decode("utf-8"))
            body = root.find(XHTML + "body")
            assert body is not None, name
            bodies.append(body)
            for aside in body.iter(XHTML + "aside"):
                note_id = aside.get("id")
                if not note_id:
                    continue
                note_info[note_id] = {
                    "overlay": aside_is_overlay_notes(aside),
                    "text": normalized("".join(aside.itertext())),
                }
    expected_main = {}
    expected_refs = {}
    expected_overlay = []
    for index, body in enumerate(bodies):
        pieces = []
        for child in list(body):
            if child.tag == XHTML + "aside":
                info = note_info.get(child.get("id"))
                if info and info["overlay"]:
                    continue
            pieces.append("".join(child.itertext()))
        expected_main[index] = without_space("".join(pieces))
        refs = []
        for anchor in body.iter(XHTML + "a"):
            if "noteref" not in (anchor.get(EPUB_TYPE) or "").split():
                continue
            href = anchor.get("href") or ""
            target = href.rsplit("#", 1)[-1] if "#" in href else ""
            info = note_info.get(target)
            assert info is not None, (index, href)
            ref_id = anchor.get("id") or ""
            refs.append((ref_id, target, info["overlay"]))
            if info["overlay"]:
                expected_overlay.append((target, info["text"]))
        expected_refs[index] = refs
    return expected_main, expected_refs, expected_overlay


def first_difference(actual: str, expected: str) -> int:
    for pos, (a, b) in enumerate(zip(actual, expected)):
        if a != b:
            return pos
    return min(len(actual), len(expected))


def validate_coverage(pages, expected_main, expected_refs, expected_overlay):
    assert pages, "coverage traversal returned no pages"
    seen = set()
    for pos, st in enumerate(pages):
        key = (st["index"], st["page"])
        assert key not in seen, f"repeated page {key} in coverage traversal"
        seen.add(key)
        if pos == 0:
            assert key == (0, 1), f"coverage started at {key}, expected (0, 1)"
        else:
            prev = pages[pos - 1]
            prev_key = (prev["index"], prev["page"])
            assert not prev["atEnd"], (
                f"traversal continued after terminal page {prev_key}"
            )
            if st["index"] == prev["index"]:
                assert st["page"] == prev["page"] + 1, (
                    f"skipped page in section {st['index']}: "
                    f"{prev_key} -> {key}"
                )
            else:
                assert st["index"] == prev["index"] + 1, (
                    f"skipped section: {prev_key} -> {key}"
                )
                assert prev["page"] == prev["pages"] - 2, (
                    f"section {prev['index']} ended at page {prev['page']} of "
                    f"{prev['pages']} before turning: {prev_key} -> {key}"
                )
                assert st["page"] == 1, (
                    f"section {st['index']} did not start at page 1: {key}"
                )
        assert normalized(st["text"]), f"empty visible text on page {key}"

    last = pages[-1]
    last_key = (last["index"], last["page"])
    assert last["atEnd"] is True, (
        f"traversal stopped before terminal atEnd at {last_key}"
    )
    last_section = max(expected_main)
    assert last["index"] == last_section, (
        f"traversal ended in section {last['index']}, expected {last_section}"
    )
    assert last["page"] == last["pages"] - 2, (
        f"traversal ended before last text page at {last_key} "
        f"of {last['pages']} pages"
    )

    page_sections = {}
    for st in pages:
        page_sections.setdefault(st["index"], []).append(st)
    assert set(page_sections) == set(expected_main), (
        f"visited sections {sorted(page_sections)}, expected {sorted(expected_main)}"
    )
    for index, expected in expected_main.items():
        actual = without_space("".join(st["text"] for st in page_sections[index]))
        if actual != expected:
            diff = first_difference(actual, expected)
            raise AssertionError(
                f"visible text order in section {index} differs from fixture "
                f"at character {diff} (actual {len(actual)}, expected "
                f"{len(expected)}): actual "
                f"{actual[max(0, diff - 40):diff + 80]!r} vs expected "
                f"{expected[max(0, diff - 40):diff + 80]!r}"
            )

    actual_overlay = []
    for st in pages:
        index = st["index"]
        expected_visible = []
        for ref_id, note_id, overlay in expected_refs[index]:
            if not overlay:
                continue
            ref = st["refs"].get(ref_id)
            assert ref is not None, (index, ref_id, st["page"])
            if ref["leaf"] in st["visibleLeaves"]:
                expected_visible.append(note_id)
        actual_visible = visible_note_ids(st)
        assert actual_visible == expected_visible, (
            f"visible notes on section {index} page {st['page']} are "
            f"{actual_visible}, expected {expected_visible}"
        )
        for note_id in actual_visible:
            slot, note = slot_for(st, note_id)
            assert slot is not None and note is not None, (
                index, st["page"], note_id
            )
            actual_overlay.append((note_id, normalized(note["text"])))
    assert [note_id for note_id, _ in actual_overlay] == [
        note_id for note_id, _ in expected_overlay
    ], (
        f"overlay note order {[n for n, _ in actual_overlay]}, expected "
        f"{[n for n, _ in expected_overlay]}"
    )
    for (note_id, text), (_, expected_text) in zip(actual_overlay, expected_overlay):
        assert text == expected_text, (
            f"visible note {note_id} text differs from fixture: "
            f"actual {text!r}, expected {expected_text!r}"
        )


def expect_coverage_failure(pages, expected_main, expected_refs,
                            expected_overlay, needle):
    try:
        validate_coverage(pages, expected_main, expected_refs, expected_overlay)
    except AssertionError as exc:
        assert needle in str(exc), (needle, str(exc))
        return
    raise AssertionError(f"coverage oracle accepted invalid pages ({needle})")


def test_text_coverage(browser, fixtures, epub_path: Path):
    expected_main, expected_refs, expected_overlay = fixture_expectations(epub_path)
    assert "NOTE_HUGE_TOKEN" in expected_main[0]
    assert "NOTE_HUGE_END_TOKEN" in expected_main[0]
    assert without_space("Long note sentence 45 carries extra words") in expected_main[0]

    context, page, host, errors = open_book(browser, fixtures, footnotes=True)
    try:
        assert page.evaluate("window.trial.go('OEBPS/c1.xhtml')") is True
        page.wait_for_timeout(250)
        pages = collect_coverage(page)
        validate_coverage(pages, expected_main, expected_refs, expected_overlay)
        assert len(pages) > 20, len(pages)

        # Prove the oracle rejects skips, repeats, early stops and a truncated
        # huge note rather than passing on whole-chapter DOM text.
        skipped = pages[:5] + pages[6:]
        expect_coverage_failure(
            skipped, expected_main, expected_refs, expected_overlay, "skipped page"
        )
        repeated = pages[:4] + [pages[3]] + pages[4:]
        expect_coverage_failure(
            repeated, expected_main, expected_refs, expected_overlay,
            "repeated page",
        )
        truncated = pages[:-1]
        expect_coverage_failure(
            truncated, expected_main, expected_refs, expected_overlay, "terminal"
        )
        broken_huge = [dict(st) for st in pages]
        huge_index = next(
            pos for pos, st in enumerate(broken_huge)
            if "Long note sentence 45 carries" in st["text"]
        )
        broken_huge[huge_index]["text"] = broken_huge[huge_index]["text"].replace(
            "Long note sentence 45 carries extra words so the note cannot share "
            "a normal leaf.",
            "",
        )
        expect_coverage_failure(
            broken_huge, expected_main, expected_refs, expected_overlay,
            "differs from fixture",
        )

        assert errors == [] and host.rejected == [], (errors, host.rejected)
        print(
            f"text coverage: {len(pages)} pages, terminal traversal, no repeats, "
            "visible text order/full huge note matched fixture, mutants rejected OK"
        )
    finally:
        context.close()


def test_reflow_and_modes(browser, fixtures):
    context, page, host, errors = open_book(browser, fixtures, footnotes=True)
    try:
        assert page.evaluate("window.trial.go('OEBPS/c1.xhtml#fnref3')") is True
        page.wait_for_timeout(300)
        before = inspect(page)
        assert "Near the bottom of the page" in before["text"], before["text"][:200]
        assert slot_for(before, "fn3")[0] is not None
        before_cfi = page.evaluate("window.trial.state().cfi")

        changed = dict(CHANGED_SETTINGS, footnotes=True)
        assert page.evaluate("s => window.trial.configure(s)", changed) is True
        page.wait_for_timeout(400)
        reflowed = inspect(page)
        assert "Near the bottom of the page" in reflowed["text"], reflowed["text"][:200]
        assert page.evaluate("window.trial.state().cfi") == before_cfi, (
            page.evaluate("window.trial.state().cfi"), before_cfi,
        )
        assert slot_for(reflowed, "fn3")[0] is not None
        assert reflowed["refs"]["fnref3"]["leaf"] == slot_for(reflowed, "fn3")[0]["leaf"]
        assert abs(reflowed["fontSize"] - 26) < 0.2, reflowed["fontSize"]
        note3 = slot_for(reflowed, "fn3")[1]
        assert abs(float(note3["fontSize"].removesuffix("px")) - 20.8) < 0.2, note3
        assert_slots_geom(reflowed)

        # Landscape with two columns (spread configured above).
        page.set_viewport_size({"width": 800, "height": 400})
        page.wait_for_timeout(900)
        landscape = inspect(page)
        assert landscape["index"] == 0
        cfg_anchor = normalized(reflowed["text"])[:40]
        assert cfg_anchor in normalized(landscape["text"]), (cfg_anchor, landscape["text"][:200])
        assert slot_for(landscape, "fn3")[0] is not None
        assert landscape["refs"]["fnref3"]["leaf"] == slot_for(landscape, "fn3")[0]["leaf"]
        assert len(landscape["visibleLeaves"]) == 2, landscape["visibleLeaves"]
        assert_slots_geom(landscape)

        page.set_viewport_size({"width": 400, "height": 800})
        page.wait_for_timeout(900)
        portrait = inspect(page)
        land_anchor = normalized(landscape["text"])[:40]
        assert land_anchor in normalized(portrait["text"]), (land_anchor, portrait["text"][:200])
        assert slot_for(portrait, "fn3")[0] is not None
        assert portrait["refs"]["fnref3"]["leaf"] == slot_for(portrait, "fn3")[0]["leaf"]
        assert_slots_geom(portrait)

        # Direct resize while compact: notes recompute and stay aligned.
        page.set_viewport_size({"width": 400, "height": 640})
        page.wait_for_timeout(900)
        small = inspect(page)
        assert slot_for(small, "fn3")[0] is not None, small["slots"]
        assert_slots_geom(small)

        # Switch to popup, then back to compact, through configure().
        assert page.evaluate("s => window.trial.configure(s)", dict(BASE_SETTINGS, footnotes=False)) is True
        page.wait_for_timeout(300)
        popup_state = inspect(page)
        assert popup_state["slots"] == [] and popup_state["hidden"] == [], popup_state
        assert popup_state["reserve"] == 0, popup_state
        assert popup_state["notePages"] == 0
        page.evaluate("window.trial.go('OEBPS/c1.xhtml#fnref1')")
        page.wait_for_timeout(250)
        page.evaluate(
            "document.querySelector('foliate-view').renderer.getContents()[0].doc"
            ".getElementById('fnref1').click()"
        )
        page.wait_for_timeout(120)
        assert page.evaluate(
            "() => { const p = document.querySelector('[data-notes-popup]');"
            " return !!p && !p.hidden && p.innerText.includes('NOTE_ONE_TOKEN') }"
        )
        page.keyboard.press('Escape')
        page.wait_for_timeout(50)

        assert page.evaluate("s => window.trial.configure(s)", dict(BASE_SETTINGS, footnotes=True)) is True
        page.wait_for_timeout(400)
        back = inspect(page)
        assert back["slots"] and back["reserve"] > 0, back
        assert slot_for(back, "fn1")[0] is not None
        assert_slots_geom(back)

        assert errors == [] and host.rejected == [], (errors, host.rejected)
        print("reflow: configure, landscape spread, rotate, resize and mode switch OK")
    finally:
        context.close()


def test_dom_anchors(browser, fixtures):
    # Start with popup mode (stock DOM), record DOM/CFI, switch to compact and
    # verify the authored chapter structure and CFI anchors are unchanged.
    context, page, host, errors = open_book(browser, fixtures, footnotes=False)
    try:
        baseline = inspect(page)
        cfi = page.evaluate("""() => {
          const view = document.querySelector('foliate-view')
          const content = view.renderer.getContents()[0]
          const doc = content.doc
          const p = doc.getElementById('p1')
          const range = doc.createRange()
          range.selectNodeContents(p)
          return view.getCFI(content.index, range)
        }""")
        body_children = [(x["tag"], x["id"]) for x in baseline["bodyChildren"]]
        assert baseline["notePages"] == 0 and baseline["scripts"] == 0
        assert page.evaluate("s => window.trial.configure(s)", dict(BASE_SETTINGS, footnotes=True)) is True
        page.wait_for_timeout(400)
        compact = inspect(page)
        compact_children = [(x["tag"], x["id"]) for x in compact["bodyChildren"]]
        assert compact_children == body_children, (compact_children, body_children)
        assert compact["notePages"] == 0
        assert compact["scripts"] == 0
        # Every authored body child keeps its parent; note children are not moved.
        parents = page.evaluate("""() => {
          const doc = document.querySelector('foliate-view').renderer.getContents()[0].doc
          const out = {}
          for (const el of doc.body.querySelectorAll('aside[id]')) {
            out[el.id] = {
              parent: el.parentElement === doc.body ? 'body' : el.parentElement?.localName,
              children: el.children.length,
            }
          }
          return out
        }""")
        for note_id in ('fn1', 'fn2a', 'fn2b', 'fn3', 'fn5'):
            assert parents[note_id]["parent"] == "body", (note_id, parents[note_id])
            assert parents[note_id]["children"] == 2, (note_id, parents[note_id])
        cfi_after = page.evaluate("""() => {
          const view = document.querySelector('foliate-view')
          const content = view.renderer.getContents()[0]
          const doc = content.doc
          const p = doc.getElementById('p1')
          const range = doc.createRange()
          range.selectNodeContents(p)
          return view.getCFI(content.index, range)
        }""")
        assert cfi_after == cfi, (cfi_after, cfi)
        assert compact["notesLayerParents"] and all(compact["notesLayerParents"])
        assert errors == [] and host.rejected == [], (errors, host.rejected)
        print("DOM/CFI: body structure and paragraph CFI unchanged, overlays outside body OK")
    finally:
        context.close()


def main() -> int:
    ensure_vendor()
    with tempfile.TemporaryDirectory(prefix="perigee-foliate-notes-") as tmp:
        fixtures = Path(tmp)
        epub = make_notes_fixture(fixtures)
        with sync_playwright() as playwright:
            browser = launch_browser(playwright)
            print("Chromium", browser.version)
            try:
                test_popup_mode(browser, fixtures)
                test_compact_mode(browser, fixtures)
                test_text_coverage(browser, fixtures, epub)
                test_reflow_and_modes(browser, fixtures)
                test_dom_anchors(browser, fixtures)
            finally:
                browser.close()
    print("Foliate stage-2 notes: desktop browser test passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())
