# Foliate trial reader assets

Owned paths: `app/src/foliate/assets/` (including `index.html`, `reader.js`,
`features.js`, `notes.js` and the pinned vendored files) and `tools/foliate/`.
The Android host serves these files from `https://trial.invalid/` together
with `GET /book.epub` and `GET /fonts/<key>`.

## Pinned upstream dependencies

The checked-in files under `app/src/foliate/assets/` are the pinned package;
`app/src/foliate/assets/UPSTREAM.json` records every file hash. Both EPUB
rendering paths are covered:

- [foliate-js](https://github.com/johnfactotum/foliate-js) at
  `78914aef4466eb960965702401634c2cb348e9b1` (MIT), tarball
  `https://codeload.github.com/johnfactotum/foliate-js/tar.gz/78914aef4466eb960965702401634c2cb348e9b1`
  SHA-256 `4878cd5f04073af5046ea543da73a963a7f9e1a4b30ddc63ac86cea5adf02f38`.
- Tracked files: `LICENSE`, `view.js`, `epub.js`, `epubcfi.js`, `progress.js`,
  `overlayer.js`, `text-walker.js`, `search.js`, `paginator.js`,
  `fixed-layout.js`, `vendor/zip.js`, `LICENSE.zip.js` and `UPSTREAM.json`.
  These are the reachable static and dynamic imports of the reflowable and
  fixed-layout EPUB paths, including ZIP and search. No `fflate.js`/MOBI, PDF,
  CBZ or UI modules are included.
- The bundled `vendor/zip.js` is `@zip.js/zip.js` 2.8.22 (BSD-3-Clause); its
  license is pinned from `gildas-lormeau/zip.js` commit
  `63b6a4ec87f97cd2c20d2998556fdcfef7131879`, SHA-256
  `1b7ebc8d7889ed25491484ab2b102370742ca6c0b26650a0c62cc2269b579b84`, and
  stored as `LICENSE.zip.js`.
- Upstream file SHA-256 values, patched hashes and the exact manifest are in
  `tools/foliate/fetch.py` and the generated `UPSTREAM.json`.

The only local changes to upstream JavaScript are the deterministic patches in
`tools/foliate/fetch.py`:

- `paginator.js`: the book iframe uses `sandbox="allow-same-origin"` instead of
  `allow-same-origin allow-scripts`; adjacent-section navigation stops at a
  fixed-layout item so mixed-layout books can hand off renderers; a touch snap
  uses the whole gesture displacement/dominant axis (including boundary
  correction and vertical rejection) and only crosses a settled flow boundary
  to an adjacent fixed item; CSS viewport/page-break transforms are skipped for
  pre-paginated data events; a missing required section load leaves the prior
  document, index, CFI and history intact; and teardown/late loads after
  `destroy()` are safe even before the first document exists; a pending iframe
  load is cancelled on teardown so `goTo` settles without retaining the view
  (patched SHA-256
  `e12fca867ff6001fdec9b6e2967e25b7993405b9df5da1c7074db5d0a34ee200`,
  upstream `51cec81572d5d182e231fe68ce9c3b5489a0976b36172060516336ba893565ea`).
- `fixed-layout.js`: the same sandbox change, defensive authored sizing
  (spaced `width = 640, height = 800`, comma/whitespace SVG `viewBox`, SVG
  exponent/sign numeric forms such as `1.6e3`, and positive-finite fallback
  instead of `NaNpx` for malformed metadata), a FIFO navigation queue with
  atomic commit after frame loads, same-spread portrait leaf updates that emit
  `relocate`, hidden new frames that are never detached/reloaded at commit,
  distinct consecutive centered spreads with mixed left/right placement,
  per-spread itemref `rendition:spread-*` overrides honored during grouping and
  rendering in both directions (`spread-none` isolates even under book
  `both`; `spread-both` pairs even under book `none`), fixed-run boundaries
  around reflowable spine items, required-page load failures distinct from
  intentional blank spread halves, late-load and early-destroy guards,
  cancellation of pending frame promotion after `destroy()` so its promise
  settles and the shadow frames are released, and indexed `getContents` for
  mixed-layout coordination. Patched SHA-256
  `63b06bce988b000e52a44d22ec46d2e283d0c6d7273c2f46ae60922bf6fd2184`, upstream
  `7aee1d15d8e0479b8a6c59a20304b250dafc4c7dc158147a2b2c6bed9e180b4c`.
- `epub.js`: keeps `rendition:layout-reflowable` / `rendition:layout-pre-paginated`
  spine overrides with a resolved per-section layout and per-section itemref
  `spread` values, resolves repeated spine CFIs by itemref occurrence instead of
  the first matching `idref`, decodes percent-encoded path segments once so
  valid OPF names such as `b%2Bc.xhtml` resolve the ZIP resource `b+c.xhtml`
  while malformed escapes such as `100%.xhtml` stay literal, keeps TOC/NCX
  navigation to one decode, and prefers an exact already-resolved manifest path
  in `resolveHref` before decoding a raw path fallback (so `b%252Bc.xhtml` and
  `b%2Bc.xhtml` remain distinct when both archive entries exist). It isolates the
  resource cache and transform events by layout so shared stylesheets keep both
  fixed authored CSS and reflow transforms, and preserves local resource
  fragments on SVG `href`/`xlink:href` images while keeping anchors relative and
  fragment-only references local for the view's controlled link path. Patched
  SHA-256 `00448d6e0f1d59c65ef13247a81fe50ecbffd71bd2b46343e1c88ee814482b0f`,
  upstream `dfe347495039e9b5991478986ec6b7713cf9efbcd8f475a77ef7b967c5176298`.
- `view.js`: routes both `href` and namespaced SVG `xlink:href` anchors through
  the same internal-link emission; resolves percent-encoded ZIP resource names
  against decoded or literal entry names with exact-match priority and keeps
  malformed percent escapes (such as a literal `100%.xhtml` entry) unchanged
  instead of throwing; adds the mixed-layout coordinator that switches between
  the fixed and reflowable renderers for mixed EPUBs while keeping the original
  single renderer for pure fixed and pure reflowable books. The coordinator
  preserves both fixed leaves' flex layout, keeps a slow pending renderer hidden
  until its same-index commit, leaves the visible page and CFI on the committed
  renderer across load failures or cancellation, and tears down all child
  renderers idempotently. The view commits history only after successful
  navigation, ignores late navigation after `close()`, and guards every
  `open()` await and renderer mount so a close before `open()` completes cannot
  mount a late renderer, location or history entry. Patched SHA-256
  `e75c29ed70b259392f72f4b9bbba49ba5c0495dfacf910969b73b423b9d8e789`, upstream
  `e0093af921feb03bb58fb51aeedc321fa108a4158d215f6913ecf7925415c945`.

Chromium WebView does not need `allow-scripts` for foliate's parent-attached
event listeners; book documents therefore cannot run script even if their XHTML
carries inline or self-hosted scripts.

## Checking and updating

Run from the repository root:

```sh
python3 tools/foliate/fetch.py --check
```

`--check` is local verification only: it verifies the committed files, the
exact manifest and license, requires the hand-written host entry points
(`index.html`, `reader.js`, `features.js`, `notes.js`) for the repository asset
directory, and fails on a missing, changed or unexpected package member without
downloading anything. `docs/research/integrated-foliate/verify.py` enforces the
same host list for both the checkout and the APK. A custom `--out` remains a
standalone vendor bundle (pinned modules, license and manifest only), so
`fetch.py --out DIR` followed by `fetch.py --out DIR --check` keeps working
without host files. The stdlib asset tests also run under:

```sh
python3 -m unittest discover -s tools/foliate -p 'test_reader.py'
```

`tools/foliate/fetch.py` without `--check` is an explicit manual update when
the pin changes. It downloads the exact tarball, verifies every upstream hash,
applies the documented patches, writes `UPSTREAM.json`, and then runs the same
check. Builds and workflows only use `--check`; they never download Foliate.

The Android trial build uses the checked-in assets directly:

```sh
./gradlew -PperigeeFoliate=true :app:assembleDebug
```

`app/build.gradle.kts` adds `app/src/foliate/assets` as a debug assets
directory when `perigeeFoliate=true`.

## Fixtures and desktop Chromium tests

`tools/foliate/make_fixtures.py OUTPUT_DIR` builds the deterministic public
`trial.epub` (nested TOC, fragment target, external link, book CSS and enough
prose to paginate) and `hostile.epub` (the same book with book scripts, remote
resources, a form, a meta refresh and navigation/bridge attempts).

`docs/research/integrated-foliate/formats/make_fixtures.py OUTPUT_DIR --fidelity`
builds the matched public `reflowable.epub` and `fixed.epub` pair with the
same content (mixed-script text, emphasis, two-colour image, table, internal
link and note). The fixed-layout book declares `rendition:layout=pre-paginated`
and a 640 × 800 viewport.

Desktop browser test (Chromium via Playwright; `CHROME` selects a binary):

```sh
uv run --with playwright==1.66.0 python tools/foliate/test_reader.py
# or, in a Python with Playwright installed:
python3 tools/foliate/test_reader.py
```

The test runs the existing reflowable smoke and hostile checks, then both
fidelity modes: authored fixed-layout pages, internal links, rotation and CFI
restart. Additional fixed-layout checks cover same-spread portrait link
navigation with rotation/restart, overlapping/repeated/live-action internal
link queues with coherent relocate traces, spaced/comma/semicolon viewport and
SVG `viewBox` sizing (including exponent/sign numeric forms), and malformed
metadata fallbacks without `NaNpx`. Regression checks also cover consecutive and
mixed `page-spread-center`/left/right spreads, controlled SVG `xlink:href`
navigation in both rendering modes, repeated spine `A→B→A` CFI occurrence
restoration, and a fixed EPUB with an explicitly reflowable long spine item
whose full content is paginated and crossed in both directions. Mixed-layout
coverage also checks side-by-side fixed leaves in landscape (compared with a
pure fixed control), shared-stylesheet `80vw` handling in both modes, coherent
slow forward/backward transitions with failure and cancellation, real touch
swipes on fixed pages and mixed snap boundaries including one interior reflow
page, local SVG image `href`/`xlink:href` fragments versus anchors and benign
controls, and itemref `rendition:spread-both` next to normal portrait defaults.
Round-6 checks also cover percent-encoded resource names (`b%2Bc.xhtml` to
`b+c.xhtml` and literal encoded ZIP entries) in both modes, missing required
page failure preserving document/index/CFI/history across resize and reopen
with intentional blank spread halves still working, restored mixed CFI touch
and `go()` passage clearing with rotation/restart and exact within-section
anchors, whole-gesture boundary corrections and vertical rejection, itemref
spread overrides under global `none`/`both` and inherited auto/both behavior,
and safe close before the first document or during pending transitions in
both directions. Round-7 checks also cover malformed-percent OPF
`100%25.xhtml` resolving a literal `100%.xhtml` ZIP entry, the literal
`100%25.xhtml` alias neighbor, and missing required-page failure vs an
intentional blank half; dual literal `b%2Bc.xhtml`/`b+c.xhtml` archive
navigation from `b%252Bc.xhtml` and `b%2Bc.xhtml` links with visible target and
CFI in both modes; failed/cancelled link history leaving `canGoBack` and
position unchanged with exact Back origin and rotate/reopen preservation in
both modes; delayed local-font configure with a flow→fixed touch crossing in
both directions keeping the newer target and CFI during and after settings;
fixed-layout vertical/near-vertical touch rejection, a horizontal swipe with a
final reverse correction turning once, and ordinary reflowable touch preserved;
close before `View.open()` completes mounting nothing; and close between
`iframe.src` assignment and load settling `goTo` and releasing frames/state in
pure fixed, pure reflowable and mixed flow→fixed / fixed→flow paths. The stdlib
`AssetPackageTest` also checks host entry points missing from source or only
from the APK, an intact pack, and standalone `--out` vendor bundles.

## Host contract and security

- `window.trial` exists synchronously when `reader.js` starts evaluating.
  `state()` returns `{ready, error, cfi, title, toc: [{label, href}], fraction, menu, popupOpen, selection, results, searching, canGoBack, external}`;
  `open(settings, cfi)` opens `/book.epub` once; `configure(settings)`,
  `go(href)`, `next()`, `prev()`, `seek(fraction)` return promises.
- Settings keys: `font` (`/fonts/<key>` or empty), `size` (CSS px), `fg`,
  `bg` (CSS colors), `indent` (em), `line` (multiplier), `spacing` (em), `footnotes` (bool), `margin` (CSS px),
  `align` (CSS), `hyphenate` (bool), `spread` (bool), `css` (owner CSS).
  Partial `configure()` preserves omitted settings.
- Reflowable EPUBs use `paginator.js` and apply reader settings and owner CSS.
  Fixed-layout (pre-paginated) EPUBs use `fixed-layout.js`, preserve the
  authored layout and viewport, skip reflow styling and note overlays, keep the
  target leaf and CFI across same-spread links, configure, rotation and reopen,
  and serialize internal links with reader actions through the same FIFO queue
  (`view.js`'s own link navigation is cancelled). A mixed EPUB with both
  pre-paginated and explicitly reflowable spine items uses
  `view.js`'s `foliate-mixed` coordinator, which keeps each item in its
  authored mode, exposes indexed contents, pages through the entire reflowable
  item and crosses in both directions. Async ordering invariants are
  modeled and proved in `FoliateOrdering.lean` and the mixed-coordinator
  visible/CFI transition invariants in `MixedLayoutAsync.lean` (Lean 4.36.0)
  outside the repo; proof hashes are recorded in the formats report.
- `index.html` has a Content-Security-Policy allowing only same-origin
  reader assets, blob book content, owner/book inline styles and same-origin
  `/book.epub`/`/fonts/...` fetches; external scripts, styles, images,
  frames, forms and connections are denied. Both book iframe renderers are
  sandboxed without `allow-scripts`; manifest script resources are also denied
  by the reader.
- The reader leaves the book DOM intact (no chapter or footnote rewriting,
  no script removal). It adds only style elements to the book head for
  reflowable chapters and reads/sets layout attributes on foliate's renderer.
- Book links are intercepted: external links are cancelled and internal
  links navigate through `view.goTo`. Internal-link return history records the
  origin CFI only after a confirmed successful navigation; failed or cancelled
  links leave Android Back state (`canGoBack`) and the visible position
  unchanged. Center taps increment `menu`; outer
  thirds turn pages; horizontal swipes turn pages both in reflowable pages
  (via foliate's paginator, including mixed snap boundaries) and in fixed
  layout pages (the reader keeps fixed pointer events alive and maps scaled
  touch coordinates; mouse/pen gestures use the same reader path).
- No Android JavaScript interface or privileged bridge is added by these
  assets. The WebView request gate allows only bundled assets, the validated
  book, mapped fonts and blob subframes; it has no INTERNET permission in the
  trial overlay.

Desktop Chromium is not Android WebView, Java, process death or hardware
accessibility. Those observations remain separate.
