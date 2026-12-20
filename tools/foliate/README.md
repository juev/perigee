# Foliate trial reader assets (stages 1 and 2)

Owned paths: `app/src/foliate/assets/` (including `index.html` and
`reader.js`) and `tools/foliate/`.  The Android host serves these files from
`https://trial.invalid/` together with `GET /book.epub` and
`GET /fonts/<key>`.

## Pinned upstream dependencies

`tools/foliate/fetch.py` downloads and verifies only what a reflowable EPUB
reader needs:

- [foliate-js](https://github.com/johnfactotum/foliate-js) at
  `78914aef4466eb960965702401634c2cb348e9b1` (MIT), tarball
  `https://codeload.github.com/johnfactotum/foliate-js/tar.gz/78914aef4466eb960965702401634c2cb348e9b1`
  SHA-256 `4878cd5f04073af5046ea543da73a963a7f9e1a4b30ddc63ac86cea5adf02f38`.
- Files fetched into the git-ignored paths next to `index.html`:
  `LICENSE`, `view.js`, `epub.js`, `epubcfi.js`, `progress.js`,
  `overlayer.js`, `text-walker.js`, `search.js`, `paginator.js`, `vendor/zip.js`,
  `LICENSE.zip.js` and `UPSTREAM.json`.  This matches the earlier standalone
  probe layout, so a host allow-list for root `*.js` and `vendor/*.js` works.
  No `fflate.js`/MOBI, no PDF, no CBZ, no UI modules.
- The bundled `vendor/zip.js` is `@zip.js/zip.js` 2.8.22 (BSD-3-Clause);
  its license is pinned from `gildas-lormeau/zip.js` commit
  `63b6a4ec87f97cd2c20d2998556fdcfef7131879`, SHA-256
  `1b7ebc8d7889ed25491484ab2b102370742ca6c0b26650a0c62cc2269b579b84`, and
  written as `LICENSE.zip.js`.
- Upstream file SHA-256 values and the patched hashes are in `fetch.py` and
  in the generated `UPSTREAM.json`.

The only local change to upstream JavaScript is in `paginator.js`: the book
iframe sandbox is changed from `allow-same-origin allow-scripts` to
`allow-same-origin` (patched SHA-256
`21406bef95466f614c7e48ec979bc8151130ce406d7f4125f2e774f6070e0079`,
upstream `51cec81572d5d182e231fe68ce9c3b5489a0976b36172060516336ba893565ea`).
Chromium WebView does not need `allow-scripts` for foliate's parent-attached
event listeners; the book document therefore cannot run script at all, even
if its XHTML carries inline or self-hosted scripts.

## Commands

Run from the repository root:

```sh
python3 tools/foliate/fetch.py          # download, verify, patch assets/
python3 tools/foliate/fetch.py --check  # verify existing fetched files only
```

Required before an Android trial build (the fetched files are not
committed):

```sh
python3 tools/foliate/fetch.py
./gradlew -PperigeeFoliate=true :app:assembleDebug
```

`app/build.gradle.kts` adds `app/src/foliate/assets` as a debug assets
directory when `perigeeFoliate=true`; the host can also call
`tools/foliate/fetch.py` in its own build step.  This task ran no Gradle
build.

Desktop browser test (Chromium via Playwright; `CHROME` selects a binary):

```sh
uv run --with playwright==1.66.0 python tools/foliate/test_reader.py
# or, in a Python with Playwright installed:
python3 tools/foliate/test_reader.py
```

`make_fixtures.py OUTPUT_DIR` builds the deterministic public fixtures used
by the test: `trial.epub` (nested TOC, fragment target, external link, book
CSS and enough prose to paginate) and `hostile.epub` (the same book with
book scripts, remote stylesheet/image/iframe, a form, a meta refresh and
navigation/`window.open`/`fetch`/parent-bridge attempts).

## Host contract and security

- `window.trial` exists synchronously when `reader.js` starts evaluating.
  `state()` returns `{ready, error, cfi, title, toc: [{label, href}], fraction, menu, popupOpen, selection, results, searching, canGoBack, external}`;
  `open(settings, cfi)` opens `/book.epub` once; `configure(settings)`,
  `go(href)`, `next()`, `prev()`, `seek(fraction)` return promises.
- Settings keys: `font` (`/fonts/<key>` or empty), `size` (CSS px), `fg`,
  `bg` (CSS colors), `indent` (em), `line` (multiplier), `spacing` (em), `footnotes` (bool), `margin` (CSS px),
  `align` (CSS), `hyphenate` (bool), `spread` (bool), `css` (owner CSS).
  Partial `configure()` preserves omitted settings.
- `index.html` has a Content-Security-Policy allowing only same-origin
  reader assets, blob book content, owner/book inline styles and same-origin
  `/book.epub`/`/fonts/...` fetches; external scripts, styles, images,
  frames, forms and connections are denied.  Book iframes are sandboxed
  without `allow-scripts`; manifest script resources are also denied by
  the reader.
- The reader leaves the book DOM intact (no chapter or footnote rewriting,
  no script removal).  It adds only style elements to the book head and
  reads/sets layout attributes on foliate's renderer.
- Book links are intercepted: external links are cancelled and internal
  links navigate through `view.goTo`.  Center taps increment `menu`; outer
  thirds turn pages; horizontal swipes (touch via foliate, mouse/pen via
  the reader) turn pages.
- No Android JavaScript interface or privileged bridge is added by these
  assets.

Desktop Chromium is not Android WebView, Java, process death or hardware
accessibility.  Those observations remain separate.
