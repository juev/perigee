#!/usr/bin/env python3
"""Offline xpointer <-> Foliate CFI replay on a synthetic public EPUB copy.

This is the desktop Chromium half of the stage-3 locator experiment.  It does
not run crengine: ``TrialLocatorTest.kt`` runs the same mapping against the
real native engine on Android and the real packaged WebView.  The desktop
script proves the structural mapping and CFI behaviour against the actual
pinned foliate-js viewer with the reader's host restrictions.

Run from the repository root:

    uv run --with playwright==1.66.0 python \
        docs/research/integrated-foliate/locators/replay.py

Set CHROME to a Chromium binary if Playwright's default is not installed.
No network, private books or live data are used; only the pinned local assets
and a generated synthetic fixture are served.
"""
from __future__ import annotations

import copy
import hashlib
import os
import sys
import tempfile
from pathlib import Path

from playwright.sync_api import sync_playwright

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[3]
ASSETS = ROOT / "app/src/foliate/assets"
sys.path.insert(0, str(HERE))
from make_fixture import (  # noqa: E402
    MULTI_QUOTE,
    REPEATED,
    SINGLE_QUOTE,
    build,
)

ORIGIN = "https://trial.invalid/"
MIME = {".html": "text/html", ".js": "text/javascript", ".css": "text/css"}

BASE_SETTINGS = {
    "font": "",
    "size": 18,
    "fg": "#222222",
    "bg": "#ffffff",
    "indent": 1.2,
    "line": 1.5,
    "spacing": 0.2,
    "margin": 16,
    "align": "justify",
    "hyphenate": True,
    "spread": False,
    "footnotes": False,
    "css": "",
}

# Points written in crengine's xpointer grammar; the Android replay takes the
# same grammar from EngineDocument.xpointer().
POINTS = [
    ("progress", "c1-span", "/body[1]/DocFragment[1]/body[1]/div[1]/p[1]/span[1]/text()[1].7"),
    ("progress", "c2-bold", "/body[1]/DocFragment[2]/body[1]/div[1]/p[2]/text()[2].4"),
    ("bookmark", "c1-tail", "/body[1]/DocFragment[1]/body[1]/div[1]/p[1]/text()[3].5"),
    ("bookmark", "c1-filler", "/body[1]/DocFragment[1]/body[1]/div[1]/p[5]/text()[1].10"),
    ("bookmark", "c3-last", "/body[1]/DocFragment[3]/body[1]/div[1]/p[21]/text()[1].8"),
]

QUOTES = [
    (
        "multi-node",
        "/body[1]/DocFragment[1]/body[1]/div[1]/p[1]/em[1]/text()[1].0",
        "/body[1]/DocFragment[1]/body[1]/div[1]/p[1]/span[1]/text()[1].13",
        MULTI_QUOTE,
    ),
    (
        "single-node",
        "/body[1]/DocFragment[1]/body[1]/div[1]/p[1]/span[1]/text()[1].0",
        "/body[1]/DocFragment[1]/body[1]/div[1]/p[1]/span[1]/text()[1].13",
        SINGLE_QUOTE,
    ),
]

# Keep this helper free of template literals so the exact block can also be
# embedded as a Kotlin raw string in TrialLocatorTest.kt.
LOCATOR_JS = r"""
window.__loc = {
  parseXPointer: function (xp) {
    if (typeof xp !== 'string') return { ok: false, error: 'not a string' };
    var s = xp.trim();
    var prefix = /^\/body(?:\[(\d+)\])?\/DocFragment(?:\[(\d+)\])?\/body(?:\[(\d+)\])?/.exec(s);
    if (!prefix) return { ok: false, error: 'unsupported xpointer prefix' };
    if (prefix[1] !== undefined && prefix[1] !== '1') {
      return { ok: false, error: 'unsupported outer body index ' + prefix[1] };
    }
    if (prefix[3] !== undefined && prefix[3] !== '1') {
      return { ok: false, error: 'unsupported inner body index ' + prefix[3] };
    }
    var fragmentRaw = prefix[2] || '1';
    var section = Number(fragmentRaw) - 1;
    if (fragmentRaw.charAt(0) === '0' || !Number.isSafeInteger(section + 1) || section < 0) {
      return { ok: false, error: 'unsupported DocFragment index ' + fragmentRaw };
    }
    var rest = s.slice(prefix[0].length);
    var steps = [];
    var textIndex = 0, offset = 0, hasText = false, hasOffset = false;
    var tm = /\/text\(\)(?:\[(\d+)\])?(?:\.(\d+))?$/.exec(rest);
    if (tm) {
      rest = rest.slice(0, tm.index);
      var textRaw = tm[1] || '1';
      textIndex = Number(textRaw);
      if (textRaw.charAt(0) === '0' || !Number.isSafeInteger(textIndex) || textIndex < 1) {
        return { ok: false, error: 'unsupported text index ' + textRaw };
      }
      hasText = true;
      if (tm[2] !== undefined) {
        offset = Number(tm[2]);
        if (!Number.isSafeInteger(offset) || String(offset) !== tm[2]) {
          return { ok: false, error: 'unsupported text offset ' + tm[2] };
        }
        hasOffset = true;
      }
    }
    if (rest.indexOf('.') !== -1) {
      return { ok: false, error: 'unsupported element offset in ' + rest.slice(0, 24) };
    }
    while (rest.length) {
      var m = /^\/([A-Za-z0-9_:\-]+)(?:\[(\d+)\])?/.exec(rest);
      if (!m) return { ok: false, error: 'bad step: ' + rest.slice(0, 20) };
      var indexRaw = m[2] || '1';
      var index = Number(indexRaw);
      if (indexRaw.charAt(0) === '0' || !Number.isSafeInteger(index) || index < 1) {
        return { ok: false, error: 'unsupported element index ' + indexRaw + ' on ' + m[1] };
      }
      if (m[1].toLowerCase() === 'body' && index !== 1) {
        return { ok: false, error: 'unsupported inner body index ' + indexRaw };
      }
      steps.push({ tag: m[1].toLowerCase(), index: index });
      rest = rest.slice(m[0].length);
    }
    return { ok: true, section: section, steps: steps, hasText: hasText,
             textIndex: textIndex, hasOffset: hasOffset, offset: offset };
  },
  formatXPointer: function (parsed) {
    var out = '/body[1]/DocFragment[' + (parsed.section + 1) + ']/body[1]';
    for (var i = 0; i < parsed.steps.length; i++) {
      var step = parsed.steps[i];
      out += '/' + step.tag + '[' + step.index + ']';
    }
    if (parsed.hasText) {
      out += '/text()[' + parsed.textIndex + ']';
      if (parsed.hasOffset) out += '.' + parsed.offset;
    }
    return out;
  },
  canonicalXPointer: function (xp) {
    var parsed = this.parseXPointer(xp);
    if (!parsed.ok) return { ok: false, error: parsed.error };
    return { ok: true, xpointer: this.formatXPointer(parsed) };
  },
  elementBySteps: function (root, steps) {
    var el = root.body;
    if (!el) return { ok: false, error: 'no body' };
    for (var i = 0; i < steps.length; i++) {
      var step = steps[i];
      var kids = Array.from(el.children).filter(function (x) {
        return x.localName.toLowerCase() === step.tag;
      });
      if (step.index < 1 || step.index > kids.length) {
        return { ok: false, error: 'missing element ' + step.tag + '[' + step.index + ']' };
      }
      el = kids[step.index - 1];
    }
    return { ok: true, el: el };
  },
  pointFromXPointer: function (doc, parsed) {
    var found = this.elementBySteps(doc, parsed.steps);
    if (!found.ok) return found;
    if (!parsed.hasText) return { ok: true, container: found.el, offset: 0, isElement: true };
    var texts = Array.from(found.el.childNodes).filter(function (n) {
      return n.nodeType === 3 || n.nodeType === 4;
    });
    if (parsed.textIndex < 1 || parsed.textIndex > texts.length) {
      return { ok: false, error: 'missing text node ' + parsed.textIndex + ' of ' + texts.length };
    }
    var node = texts[parsed.textIndex - 1];
    if (parsed.offset < 0 || parsed.offset > node.data.length) {
      return { ok: false, error: 'offset out of range' };
    }
    return { ok: true, container: node, offset: parsed.offset, isElement: false };
  },
  elementPath: function (el) {
    var steps = [];
    var cur = el;
    while (cur && cur.nodeType === 1 && cur.localName.toLowerCase() !== 'body') {
      if (!cur.parentElement) return { ok: false, error: 'no parent' };
      var tag = cur.localName.toLowerCase();
      var same = Array.from(cur.parentElement.children).filter(function (x) {
        return x.localName.toLowerCase() === tag;
      });
      steps.unshift(tag + '[' + (same.indexOf(cur) + 1) + ']');
      cur = cur.parentElement;
    }
    if (!cur || cur.localName.toLowerCase() !== 'body') return { ok: false, error: 'not in body' };
    return { ok: true, path: steps.map(function (s) { return '/' + s; }).join('') };
  },
  xpointerFromPoint: function (node, offset, section) {
    if (node.nodeType === 3 || node.nodeType === 4) {
      var parent = node.parentNode;
      var texts = Array.from(parent.childNodes).filter(function (n) {
        return n.nodeType === 3 || n.nodeType === 4;
      });
      var ti = texts.indexOf(node);
      if (ti < 0) return { ok: false, error: 'text node not found' };
      var p = this.elementPath(parent);
      if (!p.ok) return p;
      return { ok: true, xpointer: '/body[1]/DocFragment[' + (section + 1) +
        ']/body[1]' + p.path + '/text()[' + (ti + 1) + '].' + offset };
    }
    if (node.nodeType === 1) {
      if (node.localName.toLowerCase() === 'body') {
        return { ok: true, xpointer: '/body[1]/DocFragment[' + (section + 1) + ']/body[1]' };
      }
      var e = this.elementPath(node);
      if (!e.ok) return e;
      return { ok: true, xpointer: '/body[1]/DocFragment[' + (section + 1) +
        ']/body[1]' + e.path };
    }
    return { ok: false, error: 'unsupported node type' };
  },
  sectionDoc: function (index) {
    var view = document.querySelector('foliate-view');
    if (!view || !view.book) return Promise.resolve({ ok: false, error: 'no book' });
    var sections = view.book.sections;
    if (!Number.isInteger(index) || index < 0 || index >= sections.length) {
      return Promise.resolve({ ok: false, error: 'section out of range' });
    }
    var section = sections[index];
    if (!section || typeof section.createDocument !== 'function') {
      return Promise.resolve({ ok: false, error: 'no section document' });
    }
    return section.createDocument().then(function (doc) {
      return { ok: true, doc: doc, view: view };
    });
  },
  xpointerToCfi: function (xp) {
    var self = this;
    var parsed = self.parseXPointer(xp);
    if (!parsed.ok) return Promise.resolve(parsed);
    return self.sectionDoc(parsed.section).then(function (loaded) {
      if (!loaded.ok) return loaded;
      var point = self.pointFromXPointer(loaded.doc, parsed);
      if (!point.ok) return point;
      var range = loaded.doc.createRange();
      range.setStart(point.container, point.offset);
      range.collapse(true);
      var cfi = loaded.view.getCFI(parsed.section, range);
      var back = self.xpointerFromPoint(point.container, point.offset, parsed.section);
      return { ok: true, cfi: cfi, point: back.ok ? back.xpointer : null,
               section: parsed.section, error: back.ok ? null : back.error };
    });
  },
  cfiToDetails: function (cfi) {
    var self = this;
    var view = document.querySelector('foliate-view');
    if (!view || !view.book) return Promise.resolve({ ok: false, error: 'no book' });
    var resolved;
    try { resolved = view.resolveCFI(cfi); }
    catch (e) { return Promise.resolve({ ok: false, error: String(e) }); }
    if (!resolved || !Number.isInteger(resolved.index)) {
      return Promise.resolve({ ok: false, error: 'unresolved CFI' });
    }
    return self.sectionDoc(resolved.index).then(function (loaded) {
      if (!loaded.ok) return loaded;
      var range;
      try { range = resolved.anchor(loaded.doc); }
      catch (e) { return { ok: false, error: String(e) }; }
      if (!range || typeof range.startContainer === 'undefined' ||
          typeof range.endContainer === 'undefined') {
        return { ok: false, error: 'anchor is not a range' };
      }
      var start = self.xpointerFromPoint(range.startContainer, range.startOffset, resolved.index);
      var end = self.xpointerFromPoint(range.endContainer, range.endOffset, resolved.index);
      if (!start.ok) return { ok: false, error: 'start: ' + start.error };
      if (!end.ok) return { ok: false, error: 'end: ' + end.error };
      return { ok: true, index: resolved.index, start: start.xpointer, end: end.xpointer,
               collapsed: range.collapsed, text: range.toString() };
    });
  },
  cfiRangeToXPointers: function (cfi) {
    return this.cfiToDetails(cfi);
  },
  xpointerRangeToCfi: function (startXp, endXp) {
    var self = this;
    var ps = self.parseXPointer(startXp), pe = self.parseXPointer(endXp);
    if (!ps.ok) return Promise.resolve(ps);
    if (!pe.ok) return Promise.resolve(pe);
    if (ps.section !== pe.section) {
      return Promise.resolve({ ok: false, error: 'cross-section range' });
    }
    return self.sectionDoc(ps.section).then(function (loaded) {
      if (!loaded.ok) return loaded;
      var a = self.pointFromXPointer(loaded.doc, ps), b = self.pointFromXPointer(loaded.doc, pe);
      if (!a.ok) return a;
      if (!b.ok) return b;
      var range = loaded.doc.createRange();
      range.setStart(a.container, a.offset);
      range.setEnd(b.container, b.offset);
      var cfi = loaded.view.getCFI(ps.section, range);
      return { ok: true, cfi: cfi, text: range.toString(), section: ps.section,
               start: self.formatXPointer(ps), end: self.formatXPointer(pe) };
    });
  },
  textAtXPointer: function (xp, length) {
    var self = this;
    var parsed = self.parseXPointer(xp);
    if (!parsed.ok) return Promise.resolve(parsed);
    return self.sectionDoc(parsed.section).then(function (loaded) {
      if (!loaded.ok) return loaded;
      var point = self.pointFromXPointer(loaded.doc, parsed);
      if (!point.ok) return point;
      if (point.container.nodeType !== 3 && point.container.nodeType !== 4) {
        return { ok: false, error: 'point is not in a text node' };
      }
      return { ok: true, text: point.container.data.slice(point.offset, point.offset + length) };
    });
  },
  uniqueTextCfi: function (query) {
    var features = window.trial && window.trial.features;
    if (!features || typeof features.search !== 'function') {
      return Promise.resolve({ ok: false, error: 'search feature unavailable' });
    }
    return features.search(query).then(function (results) {
      if (!Array.isArray(results)) return { ok: false, error: 'search did not return an array' };
      if (results.length !== 1) {
        return { ok: false, error: results.length === 0 ? 'no match' : 'ambiguous text',
                 matches: results.length };
      }
      return { ok: true, cfi: results[0].cfi, text: results[0].text };
    }).catch(function (e) {
      return { ok: false, error: String(e) };
    });
  }
};
"""


class Host:
    """Playwright route handler with the trial origin allow-list."""

    def __init__(self, book: Path):
        self.book = book
        self.requests: list[str] = []
        self.rejected: list[str] = []

    def __call__(self, route):
        url = route.request.url
        self.requests.append(url)
        if url in (ORIGIN, ORIGIN + "index.html"):
            return route.fulfill(path=ASSETS / "index.html", content_type="text/html")
        if url.startswith(ORIGIN):
            path = url[len(ORIGIN):].split("?")[0].split("#")[0]
            if path == "book.epub":
                return route.fulfill(path=self.book, content_type="application/epub+zip")
            candidate = (ASSETS / path).resolve()
            if candidate.is_relative_to(ASSETS.resolve()) and candidate.is_file():
                mime = MIME.get(candidate.suffix, "application/octet-stream")
                return route.fulfill(path=candidate, content_type=mime)
        self.rejected.append(url)
        return route.abort()


class TrialStore:
    """Test-only copy of original xpointers plus separate trial CFIs."""

    def __init__(self):
        self.originals: dict[str, dict] = {}
        self.trials: dict[str, dict] = {}
        self.audit: list[tuple[str, str]] = []

    def add_original(self, key: str, record: dict) -> None:
        if key in self.originals:
            raise AssertionError(f"duplicate original key {key}")
        self.originals[key] = copy.deepcopy(record)

    def save(self, key: str, cfi: str) -> dict:
        if key not in self.originals:
            self.audit.append(("unresolved", key))
            return {"status": "unresolved", "reason": "unknown original"}
        if key in self.trials and self.trials[key]["cfi"] != cfi:
            self.audit.append(("conflict", key))
            return {"status": "conflict", "reason": "different trial locator",
                    "kept": self.trials[key]["cfi"]}
        if key not in self.trials:
            self.trials[key] = {"cfi": cfi}
            self.audit.append(("saved", key))
        return {"status": "saved", "cfi": cfi}

    def unresolved(self, key: str, reason: str) -> dict:
        self.audit.append(("unresolved", key))
        return {"status": "unresolved", "reason": reason}

    def rollback(self) -> None:
        self.trials.clear()
        self.audit.append(("rollback", "*"))


def call(page, name: str, *args):
    return page.evaluate(
        "async ([name, args]) => await window.__loc[name](...args)",
        [name, list(args)],
    )


def canonical(page, xp: str) -> str:
    result = page.evaluate("xp => window.__loc.canonicalXPointer(xp)", xp)
    assert result["ok"], result
    return result["xpointer"]


def wait_ready(page):
    page.wait_for_function(
        "window.trial && (window.trial.state().ready || window.trial.state().error)",
        timeout=30000,
    )
    value = page.evaluate("window.trial.state()")
    assert value["error"] is None, value
    assert value["ready"] is True, value
    return value


def main() -> None:
    if not (ASSETS / "reader.js").is_file():
        sys.exit(f"missing trial assets in {ASSETS}; run python3 tools/foliate/fetch.py")
    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        source = work / "locators.epub"
        copy_book = work / "locators-copy.epub"
        build(source)
        copy_book.write_bytes(source.read_bytes())
        digest = hashlib.sha256(source.read_bytes()).hexdigest()
        assert hashlib.sha256(copy_book.read_bytes()).hexdigest() == digest
        print(f"fixture {source.stat().st_size} bytes sha256 {digest} (copy identical)")

        host = Host(copy_book)
        with sync_playwright() as pw:
            browser = pw.chromium.launch(executable_path=os.getenv("CHROME"))
            print("Chromium", browser.version)
            context = browser.new_context(
                viewport={"width": 400, "height": 800},
                service_workers="block",
            )
            page = context.new_page()
            errors: list[str] = []
            page.on("pageerror", lambda error: errors.append("pageerror: " + str(error)))
            page.route("**/*", host)
            page.goto(ORIGIN + "index.html")
            page.wait_for_function(
                "window.trial && typeof window.trial.state === 'function'", timeout=10000
            )
            assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS) is True
            opened = wait_ready(page)
            page.evaluate(LOCATOR_JS)
            sections = page.evaluate(
                "() => document.querySelector('foliate-view').book.sections.map(s => s.cfi)"
            )
            assert sections == ["epubcfi(/6/2)", "epubcfi(/6/4)", "epubcfi(/6/6)"], sections

            store = TrialStore()
            points: dict[str, dict] = {}
            for kind, name, xp in POINTS:
                key = kind + ":" + name
                mapped = call(page, "xpointerToCfi", xp)
                assert mapped["ok"], (key, mapped)
                assert mapped["cfi"].startswith("epubcfi("), mapped
                assert canonical(page, mapped["point"]) == canonical(page, xp), mapped
                detail = call(page, "cfiToDetails", mapped["cfi"])
                assert detail["ok"], (key, detail)
                assert detail["collapsed"] is True, detail
                assert canonical(page, detail["start"]) == canonical(page, xp), detail
                assert canonical(page, detail["end"]) == canonical(page, xp), detail
                slice_result = call(page, "textAtXPointer", xp, 24)
                assert slice_result["ok"] and slice_result["text"], (key, slice_result)
                back_slice = call(page, "textAtXPointer", detail["start"], 24)
                assert back_slice["ok"] and back_slice["text"] == slice_result["text"], (key, back_slice)
                record = {"kind": kind, "xpointer": xp, "text": slice_result["text"]}
                store.add_original(key, record)
                saved = store.save(key, mapped["cfi"])
                assert saved["status"] == "saved", saved
                points[key] = {"cfi": mapped["cfi"], "xpointer": xp, "text": slice_result["text"]}
            print(f"points: {len(points)} progress/bookmark locators round-tripped")

            quotes: dict[str, dict] = {}
            for name, start_xp, end_xp, expected in QUOTES:
                key = "quote:" + name
                mapped = call(page, "xpointerRangeToCfi", start_xp, end_xp)
                assert mapped["ok"], (key, mapped)
                assert mapped["text"] == expected, (key, mapped)
                back = call(page, "cfiRangeToXPointers", mapped["cfi"])
                assert back["ok"], (key, back)
                assert back["collapsed"] is False, (key, back)
                assert canonical(page, back["start"]) == canonical(page, start_xp), (key, back)
                assert canonical(page, back["end"]) == canonical(page, end_xp), (key, back)
                assert back["text"] == expected, (key, back)
                store.add_original(key, {
                    "kind": "quote", "start": start_xp, "end": end_xp, "text": expected,
                })
                saved = store.save(key, mapped["cfi"])
                assert saved["status"] == "saved", saved
                quotes[key] = {"cfi": mapped["cfi"], "start": start_xp, "end": end_xp,
                               "text": expected}
            print("quotes: multi-node and single-node endpoints exact")

            # A CFI produced by the web reader for its visible page maps to
            # native xpointers and back to an equivalent range/text.
            first_web_cfi = opened["cfi"]
            web_detail = call(page, "cfiToDetails", first_web_cfi)
            assert web_detail["ok"], web_detail
            assert web_detail["text"], web_detail
            web_back = call(page, "xpointerRangeToCfi", web_detail["start"], web_detail["end"])
            assert web_back["ok"], web_back
            assert web_back["text"] == web_detail["text"], (web_detail, web_back)
            assert page.evaluate("() => window.trial.next()") is True
            next_state = page.evaluate("window.trial.state()")
            assert next_state["cfi"] != first_web_cfi
            next_detail = call(page, "cfiToDetails", next_state["cfi"])
            assert next_detail["ok"] and next_detail["text"], next_detail
            print("web progress CFI: range -> xpointers -> range/text OK")

            # Reflow in both dimensions.  The CFI is structural and must still
            # resolve to the same xpointers and exact text after layout changes.
            assert page.evaluate(
                "async () => await window.trial.configure({size: 26, margin: 32, "
                "indent: 0.5, line: 1.8})"
            ) is True
            page.set_viewport_size({"width": 800, "height": 400})
            page.wait_for_timeout(250)
            assert page.evaluate(
                "async () => await window.trial.configure({size: 22, margin: 24, spread: true})"
            ) is True
            reflowed = 0
            for key, item in points.items():
                detail = call(page, "cfiToDetails", item["cfi"])
                assert detail["ok"], (key, detail)
                assert canonical(page, detail["start"]) == canonical(page, item["xpointer"]), detail
                assert call(page, "textAtXPointer", detail["start"], 24)["text"] == item["text"], key
                again = call(page, "xpointerToCfi", item["xpointer"])
                assert again["ok"] and again["cfi"] == item["cfi"], (key, again, item)
                reflowed += 1
            for key, item in quotes.items():
                detail = call(page, "cfiRangeToXPointers", item["cfi"])
                assert detail["ok"] and detail["text"] == item["text"], (key, detail)
                assert canonical(page, detail["start"]) == canonical(page, item["start"]), detail
                assert canonical(page, detail["end"]) == canonical(page, item["end"]), detail
                again = call(page, "xpointerRangeToCfi", item["start"], item["end"])
                assert again["ok"] and again["cfi"] == item["cfi"], (key, again, item)
                reflowed += 1
            print(f"reflow: 400x800 -> 800x400, {reflowed} locators identical")

            # Offline after the book is loaded: no request leaves the trial
            # origin and loaded section documents still support both directions.
            context.set_offline(True)
            offline_detail = call(page, "cfiToDetails", next(iter(points.values()))["cfi"])
            assert offline_detail["ok"], offline_detail
            offline_map = call(page, "xpointerToCfi", next(iter(points.values()))["xpointer"])
            assert offline_map["ok"], offline_map
            offline_quote = call(page, "cfiRangeToXPointers", next(iter(quotes.values()))["cfi"])
            assert offline_quote["ok"] and offline_quote["text"] == MULTI_QUOTE, offline_quote
            context.set_offline(False)
            assert host.rejected == [], host.rejected
            print("offline: post-load mapping OK, zero rejected requests")

            # Unresolved xpointers, unresolved/ambiguous CFIs and ambiguous
            # text-only lookup are refused without touching originals.
            bad_syntax_xpointers = [
                "/body[2]/DocFragment[1]/body[1]/div[1]/p[1]/text()[1].0",
                "/body[1]/DocFragment[1]/body[2]/div[1]/p[1]/text()[1].0",
                "/body[1]/DocFragment[0]/body[1]/div[1]/p[1]/text()[1].0",
                "/body[1]/DocFragment[1]/body[1]/div[0]/p[1]/text()[1].0",
                "/body[1]/DocFragment[1]/body[1]/div[1]/p[0]/text()[1].0",
                "/body[1]/DocFragment[1]/body[1]/div[1]/p[1]/text()[0].0",
                "/body[1]/DocFragment[1]/body[1]/div[1]/p[1].0",
            ]
            for xp in bad_syntax_xpointers:
                result = call(page, "xpointerToCfi", xp)
                assert result["ok"] is False and result["error"], (xp, result)
                canonical_bad = page.evaluate("xp => window.__loc.canonicalXPointer(xp)", xp)
                assert canonical_bad["ok"] is False and canonical_bad["error"], (xp, canonical_bad)
            bad_xpointers = [
                "/body[1]/DocFragment[99]/body[1]/div[1]/p[1]/text()[1].0",
                "/body[1]/DocFragment[1]/body[1]/div[1]/p[99]/text()[1].0",
                "/body[1]/DocFragment[1]/body[1]/div[1]/p[1]/text()[99].0",
                "/body[1]/DocFragment[1]/body[1]/div[1]/p[1]/text()[1].9999",
                "not-an-xpointer",
            ]
            for xp in bad_xpointers:
                result = call(page, "xpointerToCfi", xp)
                assert result["ok"] is False and result["error"], (xp, result)
            bad_cfis = [
                "epubcfi(/6/99!/4/2/1:0)",
                "epubcfi(bad)",
                "epubcfi(/6/4!/4/2/999:0)",
            ]
            for cfi in bad_cfis:
                result = call(page, "cfiToDetails", cfi)
                assert result["ok"] is False and result["error"], (cfi, result)
            duplicate = call(page, "uniqueTextCfi", REPEATED)
            assert duplicate["ok"] is False, duplicate
            assert duplicate.get("matches") == 2, duplicate
            # The two repeated passages map structurally to different places.
            a = call(page, "xpointerToCfi",
                     "/body[1]/DocFragment[1]/body[1]/div[1]/p[2]/text()[1].0")
            b = call(page, "xpointerToCfi",
                     "/body[1]/DocFragment[2]/body[1]/div[1]/p[1]/text()[1].0")
            assert a["ok"] and b["ok"] and a["cfi"] != b["cfi"], (a, b)

            # Conflict keeps the first trial locator; unresolved keeps the
            # original and any existing trial mapping untouched.
            first_point = next(iter(points.items()))
            key, item = first_point
            second_cfi = next(v["cfi"] for k, v in points.items() if k != key)
            conflict = store.save(key, second_cfi)
            assert conflict["status"] == "conflict", conflict
            assert store.trials[key]["cfi"] == item["cfi"], store.trials
            unresolved = store.unresolved("progress:missing", "xpointer did not resolve")
            assert unresolved["status"] == "unresolved"
            assert "progress:missing" not in store.trials
            originals_before_rollback = copy.deepcopy(store.originals)
            print("conflicts/unresolved: refused, originals and first mapping kept")

            # Rollback: drop only the separate trial locators; originals are
            # byte-identical and still map cleanly in both directions.
            store.rollback()
            assert store.trials == {}
            assert store.originals == originals_before_rollback
            for key, item in points.items():
                mapped = call(page, "xpointerToCfi", item["xpointer"])
                assert mapped["ok"] and mapped["cfi"] == item["cfi"], (key, mapped)
            for key, item in quotes.items():
                mapped = call(page, "xpointerRangeToCfi", item["start"], item["end"])
                assert mapped["ok"] and mapped["cfi"] == item["cfi"], (key, mapped)
                assert mapped["text"] == item["text"], (key, mapped)
            assert page.evaluate("() => window.trial.features.search('')") == []
            assert not errors, errors
            assert host.rejected == [], host.rejected
            print("rollback: trial locators dropped, originals exact and usable")
            print("Locator replay: desktop Chromium OK")
            browser.close()


if __name__ == "__main__":
    main()
