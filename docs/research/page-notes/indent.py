import os, sys
from zipfile import ZipFile
from playwright.sync_api import sync_playwright

apk = ZipFile(sys.argv[1])
origin = 'https://appassets.androidplatform.net/'


def respond(route):
    name = route.request.url.removeprefix(origin)
    mime = {'js':'text/javascript', 'html':'text/html', 'epub':'application/epub+zip'}
    route.fulfill(body=apk.read('assets/'+name), content_type=mime[name.split('.')[-1]])


with sync_playwright() as pw:
    browser = pw.chromium.launch(executable_path=os.getenv('CHROME'))
    page = browser.new_page(viewport={'width':363,'height':792}, is_mobile=True, device_scale_factor=3.5)
    page.route('**/*', respond)
    page.goto(origin+'index.html')
    page.wait_for_function("document.querySelector('foliate-view').lastLocation",timeout=6000)
    for indent in (0, 1.2, 0):
        row = page.evaluate("""async indent => {
            const doc = document.querySelector('foliate-view').renderer.getContents()[0].doc
            await doc.fonts.ready
            const p=doc.querySelector('p.first'), r=doc.createRange(), text=p.firstChild
            p.style.setProperty('text-indent',indent+'em','important')
            for (let i=0;i<6;i++) await new Promise(requestAnimationFrame)
            const chars=[]
            for(let i=0;i<text.length;i++) {
                r.setStart(text,i); r.setEnd(text,i+1)
                const rect=r.getBoundingClientRect()
                if (i && rect.top>chars[0].top+8) break
                chars.push(rect)
            }
            const style=doc.defaultView.getComputedStyle(p)
            return [style.fontSize,style.textIndent,p.clientWidth,text.data.slice(0,chars.length),chars[0].x,
                chars.flatMap((box,i)=> text.data[i]===' ' && i+1<chars.length ? [box.width] : [])]
        }""",indent)
        print(row)
        assert row[3].strip() == "Автобус уходил в шесть сорок пять,"
    browser.close()
