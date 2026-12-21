#!/usr/bin/env python3
"""Measure CSS line pitches of the bundled Literata and PT Serif fonts.

Run from the repository root:

    uv run --with playwright==1.66.0 python docs/research/integrated-foliate/spacing_probe.py

CHROME optionally selects the Chromium binary.  This measures synthetic text in
desktop Chromium, independently of the trial reader: line-height:normal gives
the natural pitch, and the percentage/compact rows are the pitches the reader
contract expects.
"""

from __future__ import annotations

import os
from pathlib import Path

from playwright.sync_api import sync_playwright

ROOT = Path(__file__).resolve().parents[3]
FONTS = {
    "literata": ROOT / "engine/src/main/assets/crengine/fonts/Literata-Variable.ttf",
    "ptserif": ROOT / "engine/src/main/assets/crengine/fonts/PTSerif-Regular.ttf",
}
ORIGIN = "https://probe.invalid/"
SIZE = 26
TEXT = "Measure the space between consecutive lines of this synthetic paragraph. " * 4
HTML = f"""<!doctype html><meta charset="utf-8"><style>
html, body {{ margin: 0; padding: 0; }}
p {{ margin: 0; padding: 0; width: 468px; font-size: {SIZE}px; text-align: left; hyphens: none; }}
</style><body><p id="measure">{TEXT}</p></body>"""


def launch(playwright):
    candidates = [os.getenv("CHROME"), "/usr/bin/chromium", "/usr/bin/google-chrome"]
    for candidate in candidates:
        if candidate and Path(candidate).is_file():
            return playwright.chromium.launch(executable_path=candidate)
    return playwright.chromium.launch()


def main() -> int:
    with sync_playwright() as playwright:
        browser = launch(playwright)
        context = browser.new_context(viewport={"width": 500, "height": 1000})
        page = context.new_page()

        def route_handler(route):
            url = route.request.url
            if url == ORIGIN + "page.html":
                return route.fulfill(content_type="text/html", body=HTML)
            if url.startswith(ORIGIN + "fonts/"):
                key = url.rsplit("/", 1)[-1]
                if key in FONTS:
                    return route.fulfill(path=FONTS[key], content_type="application/octet-stream")
            return route.abort()

        page.route("**/*", route_handler)
        page.goto(ORIGIN + "page.html")
        rows = {}
        for key in FONTS:
            rows[key] = page.evaluate(
                """async ({ key, size }) => {
                    const face = new FontFace('ProbeFont', `url(/fonts/${key})`)
                    await face.load()
                    document.fonts.add(face)
                    const p = document.getElementById('measure')
                    p.style.fontFamily = 'ProbeFont'
                    const measure = async lineHeight => {
                        p.style.lineHeight = lineHeight
                        await document.fonts.ready
                        await new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r)))
                        const range = document.createRange()
                        range.selectNodeContents(p)
                        const rects = [...range.getClientRects()].filter(r => r.width > 0.5)
                        const left = Math.min(...rects.map(r => r.left))
                        const tops = []
                        for (const rect of rects.filter(r => Math.abs(r.left - left) < 2)) {
                            if (!tops.some(top => Math.abs(top - rect.top) < 0.5)) tops.push(rect.top)
                        }
                        tops.sort((a, b) => a - b)
                        const pitches = tops.slice(1).map((top, i) => top - tops[i])
                        return {
                            css: lineHeight,
                            computed: getComputedStyle(p).lineHeight,
                            pitch: pitches.length ? pitches[pitches.length >> 1] : 0,
                            lines: tops.length,
                        }
                    }
                    const natural = await measure('normal')
                    const compact = Math.min(natural.pitch, size * 1.3)
                    return {
                        '100%': natural,
                        '110%': await measure(`${natural.pitch * 1.1}px`),
                        '80%': await measure(`${natural.pitch * 0.8}px`),
                        'compact': await measure(`${compact}px`),
                    }
                }""",
                {"key": key, "size": SIZE},
            )
        context.close()
        browser.close()

    print("font | 100% natural | 110% | 80% | compact")
    print("|---|---:|---:|---:|---:|")
    for key, values in rows.items():
        cells = [
            f"{values[label]['pitch']:.3f}px ({values[label]['lines']} lines)"
            for label in ("100%", "110%", "80%", "compact")
        ]
        print(f"{key} | {' | '.join(cells)}")
    for key, values in rows.items():
        print(key, {label: values[label]["computed"] for label in values})
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
