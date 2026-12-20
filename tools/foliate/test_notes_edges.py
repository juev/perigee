#!/usr/bin/env python3
"""Desktop browser tests for the stage-2 footnote review edge cases.

Run from the repository root:

    CHROME=/path/to/chromium uv run --with playwright==1.66.0 \
        python tools/foliate/test_notes_edges.py

Uses the separate public `notes-edges.epub` fixture built by
make_notes_fixtures.py.  The stage-2 `notes.epub` fixture and test_notes.py
remain untouched.  This is desktop Chromium, not Android WebView.
"""

from __future__ import annotations

import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path

from playwright.sync_api import sync_playwright

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

from make_notes_fixtures import (  # noqa: E402
    NOTE_EDGE_A,
    NOTE_EDGE_B,
    NOTE_STACK_A,
    NOTE_STACK_B,
    build_edges_epub,
)
from test_reader import (  # noqa: E402
    BASE_SETTINGS,
    ORIGIN,
    Host,
    ensure_vendor,
    wait_ready,
)

MAX_INDEX_SECTIONS = 256
MAX_INDEX_WORK = 200_000


def normalized(text: str) -> str:
    return re.sub(r"\s+", " ", text).strip()


def launch_browser(playwright):
    candidates = []
    if os.getenv("CHROME"):
        candidates.append(os.getenv("CHROME"))
    candidates.extend(["/usr/bin/chromium", "/usr/bin/google-chrome"])
    for candidate in candidates:
        if candidate and Path(candidate).is_file():
            return playwright.chromium.launch(
                executable_path=candidate,
                args=["--js-flags=--expose-gc"],
            )
    return playwright.chromium.launch(args=["--js-flags=--expose-gc"])


def make_edges_fixture(out: Path) -> Path:
    out.mkdir(parents=True, exist_ok=True)
    build_edges_epub(out / "notes-edges.epub")
    return out / "notes-edges.epub"


def open_page(browser, fixtures: Path, book: str = "notes-edges.epub"):
    host = Host(fixtures, book)
    context = browser.new_context(
        viewport={"width": 400, "height": 800},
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


def open_book(browser, fixtures: Path, *, footnotes=True):
    context, page, host, errors = open_page(browser, fixtures)
    settings = dict(BASE_SETTINGS, footnotes=footnotes)
    assert page.evaluate("s => window.trial.open(s, '')", settings) is True
    wait_ready(page)
    page.wait_for_timeout(200)
    return context, page, host, errors


INSPECT = """() => {
  const view = document.querySelector('foliate-view')
  const renderer = view.renderer
  const content = renderer.getContents()[0]
  const doc = content.doc
  const root = doc.documentElement
  const rootS = doc.defaultView.getComputedStyle(root)
  const padLeft = parseFloat(rootS.paddingLeft) || 0
  const colWidth = parseFloat(rootS.columnWidth) || 0
  const gap = parseFloat(rootS.columnGap) || 0
  const step = colWidth + gap
  const leafForX = x => step > 0 ? Math.max(0, Math.floor((x - padLeft) / step + 0.0001)) : 0
  const rect = el => { const b = el.getBoundingClientRect(); return {left:b.left, top:b.top, right:b.right, bottom:b.bottom, width:b.width, height:b.height} }
  const leafOf = el => leafForX(el.getBoundingClientRect().left)
  const range = view.lastLocation?.range
  const leaves = new Set()
  if (range) {
    for (const r of range.getClientRects()) {
      if (r.width > 0 && r.height > 0) leaves.add(leafForX(r.left))
    }
  }
  const slots = [...root.querySelectorAll(':scope > [data-notes-slot]')].map(slot => ({
    leaf: Number(slot.getAttribute('data-notes-leaf')),
    rect: rect(slot),
    ids: slot.querySelectorAll('[id]').length,
    notes: [...slot.querySelectorAll('[data-notes-note]')].map(note => ({
      for: note.getAttribute('data-notes-for'),
      text: note.textContent,
      rect: rect(note),
      hrefs: [...note.querySelectorAll('a[href]')].map(a => a.getAttribute('href')),
      ids: note.querySelectorAll('[id]').length,
    })),
  })).sort((a, b) => a.leaf - b.leaf)
  const refs = {}
  for (const a of doc.querySelectorAll('a[id]')) {
    refs[a.id] = { leaf: leafOf(a), rect: rect(a) }
  }
  const noteHidden = {}
  for (const el of doc.body.querySelectorAll('aside[id]')) {
    noteHidden[el.id] = el.hasAttribute('data-notes-hidden')
  }
  return {
    index: content.index,
    page: renderer.page,
    pages: renderer.pages,
    H: root.clientHeight,
    reserve: parseFloat(root.style.paddingBottom || '0') || 0,
    lineHeight: parseFloat(doc.defaultView.getComputedStyle(doc.querySelector('body p')).lineHeight) || 0,
    visibleLeaves: [...leaves].sort((a, b) => a - b),
    text: range?.toString() ?? '',
    slots,
    refs,
    hidden: [...doc.querySelectorAll('[data-notes-hidden]')].map(el => el.id),
    noteHidden,
    bodyText: doc.body.textContent,
    hasFnABody: !!doc.getElementById('fnA-body'),
    hasFnBChild: !!doc.getElementById('fnB-child'),
  }
}"""


def inspect(page):
    return page.evaluate(INSPECT)


def slot_notes(state, note_id):
    found = []
    for slot in state["slots"]:
        for note in slot["notes"]:
            if note["for"] == note_id:
                found.append((slot, note))
    return found


def test_descendant_duplicates_and_backlink_rebase(browser, fixtures):
    context, page, host, errors = open_book(browser, fixtures, footnotes=True)
    try:
        st = inspect(page)
        assert st["index"] == 0, st["index"]
        # Descendant ids resolve to the marked note root; two citations on the
        # same leaf render one wrapper for that target, not two.
        assert st["hasFnABody"] and st["hasFnBChild"] is False, st
        fn_a = slot_notes(st, "fnA")
        fn_b = slot_notes(st, "fnB")
        assert len(fn_a) == 1, fn_a
        assert len(fn_b) == 1, fn_b
        assert NOTE_EDGE_A in fn_a[0][1]["text"], fn_a[0][1]
        assert NOTE_EDGE_B in fn_b[0][1]["text"], fn_b[0][1]
        assert "fnA" in st["hidden"], st["hidden"]
        assert st["refs"]["fnrefA1"]["leaf"] == fn_a[0][0]["leaf"]
        assert st["refs"]["fnrefA2"]["leaf"] == fn_a[0][0]["leaf"]
        assert st["refs"]["fnrefB1"]["leaf"] == fn_b[0][0]["leaf"]
        assert st["refs"]["fnrefB2"]["leaf"] == fn_b[0][0]["leaf"]
        # Clones strip descendant ids, authored notes keep them.
        for slot in st["slots"]:
            assert slot["ids"] == 0, slot
            for note in slot["notes"]:
                assert note["ids"] == 0, note
        # The local backlink in the cross-file note is rebased for chapter 1.
        assert "c2.xhtml#c2-citation" in fn_b[0][1]["hrefs"], fn_b[0][1]["hrefs"]
        assert "#fnrefA1" in fn_a[0][1]["hrefs"], fn_a[0][1]["hrefs"]

        # Both duplicate citations are inert: the compact note is already on
        # their leaf, so tapping does not navigate to the authored note.
        before_cfi = page.evaluate("window.trial.state().cfi")
        for ref_id in ("fnrefA1", "fnrefA2", "fnrefB1", "fnrefB2"):
            click_ref(page, ref_id)
            assert page.evaluate("window.trial.state().cfi") == before_cfi, ref_id
            assert inspect(page)["index"] == 0, ref_id
        assert inspect(page)["page"] == st["page"]

        # The rebased cross-file backlink navigates to the chapter 2 anchor.
        page.evaluate(
            "document.querySelector('foliate-view').renderer.getContents()[0].doc"
            ".querySelector('[data-notes-slot] [data-notes-for=\"fnB\"] a.backlink').click()"
        )
        page.wait_for_function(
            "document.querySelector('foliate-view').lastLocation?.range"
            "?.toString()?.includes('EDGE_C2_BACK_TOKEN')",
            timeout=10000,
        )
        c2 = inspect(page)
        assert c2["index"] == 1
        assert c2["noteHidden"]["fnB"] is True, c2["noteHidden"]
        page.wait_for_timeout(150)
        assert errors == [] and host.rejected == [], (errors, host.rejected)
        print("edges: descendant ids, same-leaf dedup, rebased backlink OK")
    finally:
        context.close()


def click_ref(page, ref_id):
    page.evaluate(
        "id => document.querySelector('foliate-view').renderer.getContents()[0].doc"
        ".getElementById(id).click()",
        ref_id,
    )
    page.wait_for_timeout(150)


def test_overflow_cross_file_stack_fallback(browser, fixtures):
    context, page, host, errors = open_book(browser, fixtures, footnotes=True)
    try:
        assert page.evaluate("window.trial.go('OEBPS/c1.xhtml#fnrefS1')") is True
        page.wait_for_timeout(300)
        st = inspect(page)
        assert st["index"] == 0, st["index"]
        assert st["refs"]["fnrefS1"]["leaf"] == st["refs"]["fnrefS2"]["leaf"], st["refs"]
        fn_s1 = slot_notes(st, "fnS1")
        fn_s2 = slot_notes(st, "fnS2")
        assert len(fn_s1) == 1 and NOTE_STACK_A in fn_s1[0][1]["text"], st["slots"]
        assert fn_s2 == [], st["slots"]
        max_stack = (st["H"] - max(st["lineHeight"] * 2.5, 48)
                     - max(6, st["lineHeight"] * 0.4))
        h = fn_s1[0][1]["rect"]["height"]
        assert h <= max_stack + 0.6, (h, max_stack)
        assert h * 2 + 4 > max_stack, (h, max_stack)

        # Dropped cross-file note keeps ordinary link behaviour and its
        # authored endnote stays visible in chapter 3.
        click_ref(page, "fnrefS2")
        page.wait_for_function(
            "document.querySelector('foliate-view').lastLocation?.range"
            "?.toString()?.includes('NOTE_STACK_B_TOKEN')",
            timeout=10000,
        )
        page.wait_for_timeout(250)
        c3 = inspect(page)
        assert c3["index"] == 2, c3["index"]
        assert c3["noteHidden"]["fnS2"] is False, c3["noteHidden"]
        assert "NOTE_STACK_B_TOKEN" in normalized(c3["text"]), c3["text"][:300]
        assert "NOTE_STACK_B_TOKEN" not in [
            note["for"] for slot in c3["slots"] for note in slot["notes"]
        ]

        # The authored cross-file backlink still returns to the chapter 1 ref.
        page.evaluate(
            "document.querySelector('foliate-view').renderer.getContents()[0].doc"
            ".querySelector('#fnS2 a.backlink').click()"
        )
        page.wait_for_function(
            "document.querySelector('foliate-view').lastLocation?.range"
            "?.toString()?.includes('Two cross-file notes share this line')",
            timeout=10000,
        )
        assert inspect(page)["index"] == 0
        page.wait_for_timeout(150)
        assert errors == [] and host.rejected == [], (errors, host.rejected)
        print("edges: overflowing cross-file stack keeps authored fallback OK")
    finally:
        context.close()


def test_popup_descendant_ids(browser, fixtures):
    context, page, host, errors = open_book(browser, fixtures, footnotes=False)
    try:
        cfi = page.evaluate("window.trial.state().cfi")
        for ref_id, token in (
            ("fnrefA1", "NOTE_EDGE_A_TOKEN"),
            ("fnrefB1", "NOTE_EDGE_B_TOKEN"),
        ):
            click_ref(page, ref_id)
            body = page.evaluate(
                "() => { const p = document.querySelector('[data-notes-popup]');"
                " return p && !p.hidden ? p.querySelector('[data-notes-popup-body]').innerText : null }"
            )
            assert body and token in body, (ref_id, body)
            assert page.evaluate("window.trial.state().cfi") == cfi
            page.keyboard.press("Escape")
            page.wait_for_timeout(60)
            assert page.evaluate("window.trial.state().popupOpen") is False
        assert errors == [] and host.rejected == [], (errors, host.rejected)
        print("edges popup: descendant ids open the enclosing note OK")
    finally:
        context.close()


FAKE_VIEW_PREFIX = """
  const currentDoc = document.implementation.createHTMLDocument('current');
  const view = new EventTarget();
  view.book = book;
  view.lastLocation = {};
  view.renderer = {
    getContents: () => [{ doc: currentDoc, index: 0 }],
    setStyles() {},
    scrollToAnchor() {},
  };
  const { installNotes } = await import('/notes.js');
"""


def test_index_bounds_unique_and_retention(browser, fixtures):
    context, page, host, errors = open_page(browser, fixtures)
    try:
        result = page.evaluate("""async () => {
          const total = 600;
          const calls = [];
          const refs = [];
          const sections = [];
          for (let i = 0; i < total; i++) {
            sections.push({
              id: `OEBPS/c${Math.floor(i / 2)}.xhtml`,
              async createDocument() {
                calls.push(this.id);
                const doc = new DOMParser().parseFromString(
                  `<html xmlns="http://www.w3.org/1999/xhtml"><head><title>${i}</title></head>`
                  + `<body><p>Section ${i} text</p></body></html>`,
                  'application/xhtml+xml');
                refs.push(new WeakRef(doc));
                return doc;
              },
              resolveHref(href) { return href; },
            });
          }
          const book = {
            sections,
            resolveHref() { return null; },
            isExternal() { return false; },
          };
          """ + FAKE_VIEW_PREFIX + """
          const notes = installNotes(view, () => ({ footnotes: false }));
          await notes.refresh();
          const afterFirst = calls.slice();
          await notes.refresh();
          const afterSecond = calls.slice();
          const gcAvailable = typeof gc === 'function';
          for (let i = 0; i < 8; i++) {
            if (gcAvailable) gc();
            await new Promise(resolve => setTimeout(resolve, 30));
          }
          const alive = refs.filter(ref => ref.deref()).length;
          return {
            total,
            first: afterFirst.length,
            second: afterSecond.length,
            unique: new Set(afterFirst).size,
            alive,
            gcAvailable,
          };
        }""")
        assert result["gcAvailable"] is True, result
        assert result["first"] > 0, result
        assert result["first"] == MAX_INDEX_SECTIONS, result
        assert result["first"] == result["second"], result
        assert result["unique"] == result["first"], result
        assert result["alive"] <= 5, result
        assert errors == [] and host.rejected == [], (errors, host.rejected)
        print(f"edges index: unique/bounded sections, docs collected ({result})")

        work = page.evaluate("""async () => {
          const calls = [];
          const sections = [];
          for (let i = 0; i < 100; i++) {
            sections.push({
              id: `OEBPS/w${i}.xhtml`,
              async createDocument() {
                calls.push(i);
                return {
                  getElementsByTagName(name) {
                    return { length: name === '*' ? 5000 : 0 };
                  },
                  querySelectorAll() { return []; },
                  getElementById() { return null; },
                  addEventListener() {},
                };
              },
              resolveHref(href) { return href; },
            });
          }
          const book = {
            sections,
            resolveHref() { return null; },
            isExternal() { return false; },
          };
          """ + FAKE_VIEW_PREFIX + """
          const notes = installNotes(view, () => ({ footnotes: false }));
          await notes.refresh();
          return { calls: calls.length, last: calls[calls.length - 1], total: sections.length };
        }""")
        max_by_work = MAX_INDEX_WORK // 5001 + 1
        assert 0 < work["calls"] <= max_by_work, work
        assert work["calls"] < 60, work
        assert work["calls"] <= MAX_INDEX_SECTIONS, work
        assert work["calls"] < work["total"], work
        assert errors == [] and host.rejected == [], (errors, host.rejected)
        print(f"edges index: cumulative element budget stops scan ({work})")
    finally:
        context.close()


def main() -> int:
    ensure_vendor()
    with tempfile.TemporaryDirectory(prefix="perigee-foliate-notes-edges-") as tmp:
        fixtures = Path(tmp)
        make_edges_fixture(fixtures)
        with sync_playwright() as playwright:
            browser = launch_browser(playwright)
            print("Chromium", browser.version)
            try:
                test_descendant_duplicates_and_backlink_rebase(browser, fixtures)
                test_overflow_cross_file_stack_fallback(browser, fixtures)
                test_popup_descendant_ids(browser, fixtures)
                test_index_bounds_unique_and_retention(browser, fixtures)
            finally:
                browser.close()
    print("Foliate stage-2 notes edges: desktop browser test passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())
