"""Desktop evidence only. Usage: smoke.py APK EPUB OUTPUT_DIR"""
import os
import re
import sys
from pathlib import Path
from xml.etree import ElementTree as ET
from zipfile import ZipFile
from playwright.sync_api import sync_playwright

apk, epub, out = ZipFile(sys.argv[1]), ZipFile(sys.argv[2]), Path(sys.argv[3])
for part in epub.namelist():
    assert apk.read('assets/book/' + part) == epub.read(part)
origin = 'https://appassets.androidplatform.net/'
errors = []
mime = {'html':'text/html', 'js':'text/javascript', 'opf':'application/oebps-package+xml',
        'css':'text/css', 'ttf':'font/ttf', 'xhtml':'application/xhtml+xml'}


def serve(route):
    url = route.request.url
    name = 'assets/' + url[len(origin):]
    if not url.startswith(origin) or name not in apk.namelist():
        errors.append(url)
        return route.abort()
    route.fulfill(body=apk.read(name), content_type=mime[name.split('.')[-1]])


def clean(text):
    return re.sub(r'\s+|\u00ad', '', text)


source = ''
for chapter in ('c1','c2'):
    root = ET.fromstring(epub.read(f'OEBPS/{chapter}.xhtml'))
    body = root.find('{*}body')
    for section in body.findall('{*}section'):
        for aside in section.findall('{*}aside'):
            note = clean(''.join(aside.itertext()))
            section.remove(aside)
    source += clean(''.join(body.itertext()))

with sync_playwright() as pw:
    browser = pw.chromium.launch(executable_path=os.getenv('CHROME'))
    print(browser.version)
    for width, height in [(363,792), (792,363), (400,800), (800,400)]:
        page = browser.new_page(viewport=dict(width=width, height=height))
        page.set_default_timeout(5000)
        page.on('pageerror',lambda e: errors.append(str(e)))
        page.route('**/*', serve)
        page.goto(origin+'index.html')
        page.wait_for_selector('#next:enabled')
        visible = page.locator('[data-vivliostyle-page-container]:visible')
        text = ''
        notes = []
        breaks = 0
        pages = page.locator('[data-vivliostyle-page-container]')
        total = pages.count()
        assert total > 1
        for i in range(total):
            assert pages.nth(i).is_visible()
            content = clean(visible.inner_text())
            if 'Расписание' in content:
                notes.append(i+1)
                assert content.count(note) == 1 and 'спал1' in content, content
                coords = visible.evaluate("""el => {
                    const aside = el.querySelector('aside').getBoundingClientRect()
                    const last = [...el.querySelectorAll('p')].filter(n=>!n.closest('aside')).at(-1)
                    return [last.getBoundingClientRect().bottom, aside.top, aside.bottom, el.getBoundingClientRect().bottom]
                }""")
                print(width, i+1, coords)
                assert coords[0] <= coords[1] < coords[2] <= coords[3]
                page.screenshot(path=out/f'page-{width}.png')
            text += content.replace(note,'',1)
            if text.endswith('-') and not source.startswith(text) and source.startswith(text[:-1]):
                text = text[:-1]
                breaks += 1
            assert source.startswith(text), (i, text[-40:], source[len(text)-40:len(text)])
            if i+1 == total:
                break
            before = page.evaluate('localStorage.position')
            page.click('#next')
            page.wait_for_function('old => localStorage.position !== old', arg=before)
        print(width, i+1, len(text),len(source),notes)
        print('added page-end hyphens:', breaks)
        assert len(notes)==1 and text==source
        page.click('#home')
        page.wait_for_function("document.body.innerText.includes('Глава первая')")
        page.click('#target')
        page.wait_for_function("document.body.innerText.includes('Лунная пристань')")
        color = "el => getComputedStyle(el.querySelector('p')).color"
        assert visible.evaluate(color) == 'rgb(35, 35, 35)'
        with page.expect_event('load'):
            page.click('#theme')
        page.wait_for_selector('#next:enabled')
        assert visible.evaluate(color) == 'rgb(66, 52, 40)'
        assert 'Лунная пристань' in visible.inner_text()
        page.click('#home')
        page.wait_for_function("document.body.innerText.includes('Глава первая')")
        for mode in ('no','yes'):
            if mode == 'yes':
                page.click('#indent')
                page.wait_for_selector('#next:enabled')
            line = visible.locator('p.first').first.evaluate("""p => {
                const r = new Range(), node = p.firstChild
                const y = p.getBoundingClientRect().top
                let end = 0
                for (let i=0;i<node.length;i++) {
                    r.setStart(node,i); r.setEnd(node,i+1)
                    if (r.getBoundingClientRect().top > y+15) break
                    end++
                }
                return [getComputedStyle(p).textIndent,node.data.slice(0,end)]
            }""")
            print(mode, line)
            assert (float(line[0].removesuffix('px')) > 0) == (mode == 'yes')
            assert clean(visible.inner_text()).count(note) == 1
            page.screenshot(path=out/f'{mode}-{width}.png')
        page.close()
    assert not errors, errors
    browser.close()
