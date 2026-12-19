# Offline Foliate notes probe (#334)

Variant of the #333 trial branch; not a production module. It renders the same
fixed, generated Russian EPUB with embedded Literata and the same controls, plus
a **Сноска** switch (pressed = bottom note on the citing page, unpressed =
original end-of-chapter note and link). The package is
`org.evsyukov.perigee.foliatenotes`, labelled **Perigee Foliate Notes**, so it
installs alongside the #333 `Perigee-Foliate-Probe` and ordinary Perigee.

No account, import path, native JS interface or permissions. Do not add
arbitrary files: the engine uses same-origin scripted frames. `localStorage`
contains only the test location, theme, layout and note mode. A CFI is not an
xpointer. The Chromium version in the footer comes from the user agent and may
be reduced.

## What the note variant does

This is deliberately fixture-only, not a general footnote engine:

- In the default inserted mode, `aside#fn1` is moved to the bottom of the page
  holding `#fnref1`. Only that page gets a shorter text area; its text stops
  above the complete note, with the authored rule, padding and gap preserved.
- Other pages keep the normal full height. The original end matter is removed
  rather than duplicated, so the note appears once, on the citing page.
- If the note cannot share a leaf with its citation line, the citing line is
  moved to a fresh leaf when possible. If the line is already on a fresh leaf
  and the note still does not fit there, the note stays whole on the following
  leaf (using its own leaf when no text line fits beside it).
- If the note is taller than a whole usable leaf, the probe restores the
  original authored endnote layout; stock columns paginate and split it without
  losing text. Splitting a compact bottom note across leaves is not implemented.

## Phone checklist

1. Install alongside Perigee and the #333 probe. Open in airplane mode. Record
   the Android System WebView version separately. Compare with the same EPUB in
   an offline Perigee profile without sync. Do not use a personal library.
2. Leave **Сноска** pressed. Note 1 should be visible at the bottom of the
   citing page, complete and not overlapping text; the next page should not
   contain it. Follow note 1 and its return link.
3. Toggle **Сноска** off. Expect the original end-of-chapter note and link
   navigation. Toggle it on again.
4. Tap **Пристань**. Look for **Лунная пристань**. Rotate, close and reopen.
   Record which words remain visible. The saved location is the start of the
   visible range; changing layout need not keep the same page number.
5. Cycle **Тема** and toggle **Вёрстка книги** / **Вёрстка читалки**. Compare
   bottom space, hyphens, missing lines and stroke contrast. The latter changes
   spacing and relaxes paragraph breaks in landscape. These are probe styles,
   not matched Perigee presets.

## Build and verify

From this directory in a disposable environment with JDK 21, Android SDK 36,
build-tools 36.0.0, Python 3 and EPUBCheck 5.4.0. Set `JAVA_HOME`,
`ANDROID_HOME`, `EPUBCHECK` (absolute JAR path) and `TMPDIR`. `sh build.sh`
downloads checked inputs, validates `assets/book.epub` and prints the temporary
output directory. The EPUB is generated from the same `book.py` and is
byte-identical to the #333 fixture (SHA-256
`91d03d317b71157b855372d66f84925347f8f551de11c38df03b683e19348d5d`;
EPUBCheck 5.4.0: zero errors and warnings). Each build uses a new disposable
test signer. Distribute only `Perigee-Foliate-Notes.apk` and
`assets/book.epub`, never the build directory. For a later build of this probe
with a different signer uninstall only this probe first; its local position is
lost.

Run `python smoke.py PATH_TO_APK` with Playwright and Chromium (`CHROME` can
select a binary). Inspect the actual APK with `aapt2 dump badging`,
`aapt2 dump permissions` and `apksigner verify --verbose`.

The smoke script loads packaged assets from the APK through intercepted
requests and checks:

- portrait 400x800 and landscape 800x400: note is inside the citing page block
  with no main-text overlap or clipping, the next page does not contain it, and
  page-turn concatenation matches the EPUB text with the note appearing once
  (no missing or duplicated text);
- rotation landscape -> portrait keeps the note on the citing page;
- note/backlink taps stay on the page in inserted mode; the **Сноска** switch
  restores the stock endnote/link and back; theme/layout, **Пристань** target
  and reload still pass;
- fallback 400x340: whole note on the following leaf with all text preserved;
  400x320: note on its own leaf; 400x280: note exceeds a leaf, restores the
  authored endnote and stock columns split it with all text preserved.

## Limits

Desktop Chromium loading APK assets is not Android WebView, Java execution,
process death or hardware accessibility. The implementation is fixture-specific:
it rewrites the chapter containing `#fnref1` into page blocks with the same
visual geometry, changes that chapter's DOM/CFI structure, and leaves the rest
of the book on stock Foliate. It is not a general note layout, does not add
offline xpointer conversion or sync, and makes no performance or rollout claim.
Android observations remain open.
