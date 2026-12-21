"""Run from the repo root with Python Playwright and CHROME set."""
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[4] / "tools/foliate"))
from test_reader import BASE_SETTINGS, launch_browser, open_page, sync_playwright, visible_text, wait_ready


def replay(browser, book, marker):
    context, page, host, errors = open_page(browser, book.parent, book.name)
    try:
        assert page.evaluate("s => window.trial.open(s, '')", BASE_SETTINGS)
        start = wait_ready(page)
        assert marker in visible_text(page), visible_text(page)[:130]
        assert page.evaluate("() => window.trial.next()")
        moved = wait_ready(page)
        passage = visible_text(page).strip()
        assert passage and moved["cfi"] != start["cfi"], moved
        assert not errors, errors
    finally:
        context.close()
    context, page, host, errors = open_page(browser, book.parent, book.name)
    try:
        assert page.evaluate("([s,c]) => window.trial.open(s,c)", [BASE_SETTINGS, moved["cfi"]])
        wait_ready(page)
        assert passage == visible_text(page).strip()
        assert not errors, errors
        print(book.name, "visible, next, reopen OK")
    finally:
        context.close()


if __name__ == "__main__":
    with sync_playwright() as pw:
        browser = launch_browser(pw)
        try:
            for name in sys.argv[1:]:
                book = Path(name).resolve()
                replay(browser, book, "Проверка 0" if book.stem == "copy" else f"PERIGEE-{book.stem}-0.")
        finally:
            browser.close()
