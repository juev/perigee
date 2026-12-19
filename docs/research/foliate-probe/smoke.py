"""Exercise the packaged Foliate notes probe assets in desktop Chromium.

Usage: python smoke.py PATH_TO_APK

This loads only the assets inside the APK through intercepted requests. It does
not execute Java, Android WebView, process death or hardware accessibility.
"""

import io
import os
import re
import sys
import zipfile
from playwright.sync_api import sync_playwright

apk = zipfile.ZipFile(sys.argv[1])
origin = "https://appassets.androidplatform.net/"
errors = []

with zipfile.ZipFile(io.BytesIO(apk.read("assets/book.epub"))) as epub:
    c1 = epub.read("OEBPS/c1.xhtml").decode("utf-8")


def strip(markup):
    markup = re.sub(r"<[^>]+>", " ", markup).replace("&nbsp;", " ")
    return re.sub(r"\s+", " ", markup).strip()


def nospace(text):
    return re.sub(r"\s+", "", text)


body = re.search(r"<body>(.*)</body>", c1, re.S).group(1)
match = re.search(r'<aside[^>]*id="fn1".*?</aside>', body, re.S)
assert match is not None
aside_html = match.group(0)
main_html = body[:match.start()] + body[match.end():]
main_ws = nospace(strip(main_html))
note_ws = nospace(strip(aside_html))
assert len(main_ws) > 3500 and len(note_ws) > 80

mime = {"js": "text/javascript", "html": "text/html", "epub": "application/epub+zip"}


def respond(route):
    url = route.request.url
    if not url.startswith(origin) or "assets/" + url[len(origin):] not in apk.namelist():
        errors.append(url)
        return route.abort()
    path = url[len(origin):].split("?")[0].split("#")[0]
    route.fulfill(
        body=apk.read("assets/" + path),
        content_type=mime[path.split(".")[-1]],
    )


STATE_JS = """() => {
  const v = document.querySelector('foliate-view')
  const r = v.renderer
  const c = r.getContents()[0]
  const d = c?.doc
  if (!d) return null
  const note = d.querySelector('#fn1')
  const ref = d.querySelector('#fnref1')
  const blocks = [...d.querySelectorAll('.note-page')]
  const noteBlock = note?.closest('.note-page') ?? null
  const citeBlock = ref?.closest('.note-page') ?? null
  const rect = el => { const b = el.getBoundingClientRect(); return {top:b.top,bottom:b.bottom,left:b.left,right:b.right,width:b.width,height:b.height} }
  const blockInfo = blocks.map(el => {
    const br = rect(el)
    const blockNote = note && el.contains(note) ? note : null
    const nb = blockNote ? rect(blockNote) : null
    const walker = d.createTreeWalker(el, NodeFilter.SHOW_TEXT)
    let maxMainBottom = -1e9, minMainTop = 1e9, maxAllBottom = -1e9
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      if (!node.nodeValue.trim()) continue
      const range = d.createRange(); range.selectNodeContents(node)
      for (const q of range.getClientRects()) {
        if (!(q.width > 0 && q.height > 0)) continue
        maxAllBottom = Math.max(maxAllBottom, q.bottom)
        if (blockNote && blockNote.contains(node)) continue
        maxMainBottom = Math.max(maxMainBottom, q.bottom)
        minMainTop = Math.min(minMainTop, q.top)
      }
    }
    return {
      top: br.top, bottom: br.bottom, height: br.height, pad: el.style.paddingBottom,
      maxMainBottom, minMainTop, maxAllBottom,
      note: blockNote ? {
        top: nb.top, bottom: nb.bottom, height: nb.height,
        inside: nb.top >= br.top - 0.5 && nb.bottom <= br.bottom + 0.5,
        overlap: maxMainBottom > nb.top + 0.5,
        overflow: blockNote.scrollHeight > blockNote.clientHeight + 1,
      } : null,
    }
  })
  return {
    idx: c.index, page: r.page, pages: r.pages, H: d.documentElement.clientHeight,
    text: v.lastLocation?.range?.toString() ?? '',
    noteMode: document.querySelector('#note').dataset.mode,
    pressed: document.querySelector('#note').getAttribute('aria-pressed'),
    npages: blocks.length, citeIdx: blocks.indexOf(citeBlock), noteIdx: blocks.indexOf(noteBlock),
    noteParent: note?.parentElement?.className ?? null,
    noteText: note?.innerText ?? '',
    blocks: blockInfo,
    hasPageError: document.querySelector('output').textContent.startsWith('Ошибка'),
  }
}"""


def state(page):
    value = page.evaluate(STATE_JS)
    assert value and not value["hasPageError"], value
    return value


def open_book(browser, width, height):
    context = browser.new_context(viewport={"width": width, "height": height})
    page = context.new_page()
    page.route("**/*", respond)
    page.on("pageerror", lambda e: errors.append("pageerror:" + str(e)))
    page.set_default_timeout(10000)
    page.goto(origin + "index.html")
    page.evaluate("window.reader = document.querySelector('foliate-view'); true")
    page.wait_for_function("reader.lastLocation")
    return context, page


def wait_inline(page):
    page.wait_for_function(
        "(() => { const d = document.querySelector('foliate-view')"
        ".renderer.getContents()[0]?.doc; return d?.querySelectorAll('.note-page').length > 0"
        " && d.querySelector('.note-page').getBoundingClientRect().height > 0 })()"
    )
    page.wait_for_timeout(250)


def wait_original(page):
    page.wait_for_function(
        "(() => { const d = document.querySelector('foliate-view')"
        ".renderer.getContents()[0]?.doc; return d?.querySelectorAll('.note-page').length === 0 })()"
    )
    page.wait_for_timeout(250)


def go_home(page):
    page.click("#home")
    page.wait_for_function("document.querySelector('foliate-view').renderer.page === 1")
    page.wait_for_timeout(100)
    wait_inline(page)


def collect_chapter1(page, limit=100):
    pages = []
    while True:
        st = state(page)
        if st["idx"] != 0:
            break
        pages.append(st)
        if page.evaluate("document.querySelector('foliate-view').renderer.atEnd"):
            break
        page.wait_for_function("!document.querySelector('#next').disabled")
        page.click("#next")
        page.wait_for_function("!document.querySelector('#next').disabled")
        page.wait_for_timeout(30)
        assert len(pages) < limit, "too many chapter 1 pages"
    return pages


def check_geometry(pages, expect_note_pages):
    for i, st in enumerate(pages):
        if st["npages"] == 0:
            continue
        assert len(st["blocks"]) == st["npages"]
        for j, block in enumerate(st["blocks"]):
            assert abs(block["height"] - st["H"]) < 1.0, (i, block["height"], st["H"])
            assert block["maxAllBottom"] <= block["bottom"] + 1.0, (i, block)
            if block["note"]:
                n = block["note"]
                assert n["inside"], (i, n, block)
                assert not n["overlap"], (i, n, block["maxMainBottom"])
                assert not n["overflow"], (i, n)
            assert (block["note"] is not None) == (j in expect_note_pages), (i, j)


def check_inline_text(pages, expect_note_page):
    combined = "".join(nospace(p["text"]) for p in pages)
    assert combined.count(note_ws) == 1, combined.count(note_ws)
    assert combined.replace(note_ws, "") == main_ws
    note_pages = [i for i, p in enumerate(pages) if note_ws in nospace(p["text"])]
    assert note_pages == [expect_note_page], note_pages
    return combined


def check_inline_case(page, label):
    assert state(page)["page"] == 1
    pages = collect_chapter1(page)
    assert len(pages) == pages[0]["npages"], (len(pages), pages[0]["npages"])
    note_page = pages[0]["noteIdx"]
    assert note_page == pages[0]["citeIdx"], (note_page, pages[0]["citeIdx"])
    check_geometry(pages, {note_page})
    check_inline_text(pages, note_page)
    page.click('#prev')
    wait_inline(page)
    last = state(page)
    assert last['page'] == len(pages), (last['page'], len(pages))
    assert nospace(last['text']) == nospace(pages[-1]['text'])
    first = pages[0]
    assert first["noteMode"] == "inline" and first["pressed"] == "true"
    if len(pages) > 1:
        assert note_ws not in nospace(pages[1]["text"]), "note leaked to next page"
    print(f"{label}: {len(pages)} pages, note page {note_page + 1}, text complete, next page clean")


with sync_playwright() as pw:
    browser = pw.chromium.launch(executable_path=os.getenv("CHROME"))

    context, page = open_book(browser, 363, 792)
    wait_inline(page)
    page.click('#theme')
    page.click('#style')
    wait_inline(page)
    styles = page.evaluate("""() => {
        const doc = reader.renderer.getContents()[0].doc
        const p = doc.defaultView.getComputedStyle(doc.querySelector('p.first'))
        return [p.color, parseFloat(p.lineHeight)/parseFloat(p.fontSize)]
    }""")
    assert styles == ['rgb(66, 52, 40)', 1.5], styles
    check_geometry([state(page)], {0})
    context.close()

    # Portrait: citing-page note, links, include switch and existing controls.
    context, page = open_book(browser, 400, 800)
    wait_inline(page)
    first = state(page)
    assert first["page"] == 1 and first["noteParent"] == "note-page"
    assert note_ws in nospace(first["text"])
    assert first["blocks"][0]["note"]["inside"]
    assert not first["blocks"][0]["note"]["overlap"]
    assert not first["blocks"][0]["note"]["overflow"]

    # Note and backlink must stay on the citing page.
    page.evaluate("reader.renderer.getContents()[0].doc.querySelector('#fnref1').click()")
    page.wait_for_timeout(250)
    assert state(page)["page"] == 1 and note_ws in nospace(state(page)["text"])
    page.evaluate("reader.renderer.getContents()[0].doc.querySelector('.backlink').click()")
    page.wait_for_timeout(250)
    assert state(page)["page"] == 1

    # Include switch: original endnote/link, then inserted note again.
    page.click("#note")
    wait_original(page)
    st = state(page)
    assert st["noteMode"] == "original" and st["pressed"] == "false"
    assert st["noteParent"] == "chapter" and st["npages"] == 0
    assert note_ws not in nospace(st["text"])
    page.evaluate("reader.renderer.getContents()[0].doc.querySelector('#fnref1').click()")
    page.wait_for_function(
        "document.querySelector('foliate-view').lastLocation?.range?.toString()?.includes('Расписание на этой ветке')"
    )
    assert note_ws in nospace(state(page)["text"])
    page.click("#note")
    wait_inline(page)
    assert state(page)["noteParent"] == "note-page"
    go_home(page)
    check_inline_case(page, "portrait 400x800")

    # Existing controls still work in note mode.
    go_home(page)
    page.click("#theme")
    page.click("#style")
    page.wait_for_timeout(600)
    wait_inline(page)
    st = state(page)
    assert st["page"] == 1 and st["noteIdx"] == st["citeIdx"] == 0
    assert st["blocks"][0]["note"]["inside"] and not st["blocks"][0]["note"]["overlap"]
    assert page.evaluate("localStorage.theme === '1' && localStorage.layout === 'reader'")
    page.click("#target")
    page.wait_for_function(
        "document.querySelector('foliate-view').lastLocation?.range?.toString()?.includes('Лунная пристань')"
    )
    page.set_viewport_size({"width": 800, "height": 400})
    page.wait_for_function(
        "document.querySelector('foliate-view').renderer.getContents()[0]"
        ".doc.documentElement.clientHeight < 400"
    )
    page.wait_for_function(
        "document.querySelector('foliate-view').lastLocation?.range?.toString()?.includes('Лунная пристань')"
    )
    page.reload()
    page.wait_for_function(
        "document.querySelector('foliate-view')?.lastLocation"
        " && document.querySelector('foliate-view').renderer.getContents()[0]?.index === 1"
    )
    assert page.evaluate("localStorage.layout === 'reader' && localStorage.theme === '1'")
    page.click("#target")
    page.wait_for_function(
        "document.querySelector('foliate-view').lastLocation?.range?.toString()?.includes('Лунная пристань')"
    )
    print("controls, switch, theme/layout, target and reload: OK")
    context.close()

    # Landscape: orientation, citing-page note and complete text.
    context, page = open_book(browser, 800, 400)
    wait_inline(page)
    check_inline_case(page, "landscape 800x400")
    assert state(page)["H"] < 400
    go_home(page)
    page.set_viewport_size({"width": 400, "height": 800})
    page.wait_for_function(
        "(() => { const d = document.querySelector('foliate-view')"
        ".renderer.getContents()[0]?.doc; return d?.querySelector('.note-page')"
        "?.getBoundingClientRect().height === 592 })()"
    )
    page.wait_for_timeout(300)
    wait_inline(page)
    st = state(page)
    assert st["page"] == 1 and st["noteIdx"] == st["citeIdx"] == 0
    assert st["blocks"][0]["note"]["inside"] and not st["blocks"][0]["note"]["overlap"]
    assert note_ws in nospace(st["text"])
    print("rotation landscape -> portrait: note stays on citing page")
    context.close()

    # Fallback 1: note does not fit with the citation line; stays whole on
    # the following leaf.
    context, page = open_book(browser, 400, 340)
    wait_inline(page)
    pages = collect_chapter1(page)
    assert len(pages) == pages[0]["npages"]
    assert pages[0]["noteIdx"] == pages[0]["citeIdx"] + 1
    check_geometry(pages, {pages[0]["noteIdx"]})
    combined = "".join(nospace(p["text"]) for p in pages)
    assert combined.count(note_ws) == 1 and combined.replace(note_ws, "") == main_ws
    note_pages = [i for i, p in enumerate(pages) if note_ws in nospace(p["text"])]
    assert note_pages == [pages[0]["noteIdx"]], note_pages
    assert note_ws not in nospace(pages[0]["text"])
    print("fallback following leaf 400x340: OK")
    context.close()

    # Fallback 2: the note needs its own leaf (no main text beside it).
    context, page = open_book(browser, 400, 320)
    wait_inline(page)
    st = state(page)
    assert st["noteIdx"] == st["citeIdx"] + 1
    note_block = st["blocks"][st["noteIdx"]]
    assert note_block["note"]["inside"] and not note_block["note"]["overflow"]
    assert note_ws in nospace(st["noteText"])
    page.wait_for_function(
        "(idx) => { const d = document.querySelector('foliate-view').renderer.getContents()[0].doc;"
        " const b = d.querySelectorAll('.note-page')[idx];"
        " return b && b.innerText.includes('Расписание на этой ветке') }",
        arg=st["noteIdx"],
    )
    print("fallback whole note leaf 400x320: OK")
    context.close()

    # Fallback 3: the note exceeds a whole leaf; the probe restores the
    # authored end matter and stock columns split it without losing text.
    context, page = open_book(browser, 400, 280)
    page.wait_for_timeout(700)
    st = state(page)
    assert st["npages"] == 0 and st["noteParent"] == "chapter"
    pages = collect_chapter1(page)
    combined = "".join(nospace(p["text"]) for p in pages)
    assert combined.count(note_ws) == 1
    assert combined.replace(note_ws, "") == main_ws
    assert combined == main_ws + note_ws
    print(f"fallback endnote split 400x280: {len(pages)} pages, all text preserved")
    context.close()

    browser.close()

assert not errors, errors
print("Foliate notes probe: packaged assets OK")
