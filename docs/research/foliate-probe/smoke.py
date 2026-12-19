"""Exercise the shipped web assets, not an Android device."""
import os
import sys
from zipfile import ZipFile
from playwright.sync_api import sync_playwright

apk = ZipFile(sys.argv[1])
origin = 'https://appassets.androidplatform.net/'
errors = []


def respond(route):
    url = route.request.url
    if not url.startswith(origin) or 'assets/' + url[len(origin):] not in apk.namelist():
        errors.append(url)
        return route.abort()
    mime = {'js': 'text/javascript', 'html': 'text/html', 'epub': 'application/epub+zip'}
    route.fulfill(body=apk.read('assets/' + url[len(origin):]), content_type=mime[url.split('.')[-1]])


with sync_playwright() as pw:
    browser = pw.chromium.launch(executable_path=os.getenv('CHROME'))
    page = browser.new_page(viewport={'width': 400, 'height': 800})
    page.route('**/*', respond)
    page.on('pageerror', lambda e: errors.append(str(e)))
    page.set_default_timeout(6000)
    page.goto(origin + 'index.html')
    page.evaluate("window.reader = document.querySelector('foliate-view'); true")
    page.wait_for_function('reader.lastLocation')
    page.click('#next')
    page.wait_for_function('reader.renderer.page > 1')
    page.click('#prev')
    page.wait_for_function('reader.renderer.page === 1')
    page.wait_for_function("!document.querySelector('#prev').disabled")
    page.evaluate("reader.renderer.getContents()[0].doc.querySelector('#fnref1').click()")
    page.wait_for_function("reader.lastLocation.range.intersectsNode(reader.renderer.getContents()[0].doc.querySelector('#fn1'))")
    page.evaluate("reader.renderer.getContents()[0].doc.querySelector('.backlink').click()")
    page.wait_for_function('reader.renderer.page === 1')
    page.click('#theme')
    page.click('#style')
    page.click('#target')
    target = "document.querySelector('foliate-view').lastLocation?.range.toString().includes('Лунная пристань')"
    page.wait_for_function(target)
    page.set_viewport_size({'width': 800, 'height': 400})
    page.wait_for_function('reader.renderer.getContents()[0].doc.documentElement.clientHeight < 400')
    page.wait_for_function(target)
    page.reload()
    page.wait_for_function(target)
    assert page.evaluate('localStorage.layout === "reader" && localStorage.theme === "1"')
    assert not errors, errors
    print(browser.version, page.locator('output').inner_text(), 'navigation, layout and resume OK')
    browser.close()
