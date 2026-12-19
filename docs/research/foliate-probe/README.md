# Offline Foliate probe (#333)

Trial branch only; not a production module. This APK renders a fixed, generated Russian EPUB with embedded Literata. No account, import path, native JS interface or permissions. Do not add arbitrary files: the engine uses same-origin scripted frames. `localStorage` contains only the test location, theme and layout. A CFI is not an xpointer. The Chromium version in the footer comes from the user agent and may be reduced.

## Phone checklist

1. Install alongside Perigee. Open in airplane mode. Record the Android System WebView version separately. Compare with the same EPUB in an offline Perigee profile without sync. Do not use a personal library for this test.
2. Use the arrows, follow note 1 and its return link, try a long-press selection. Expect a link to the note, not an inserted bottom note.
3. Tap **Пристань**. Look for **Лунная пристань**. Rotate, close and reopen. Record which words remain visible. The saved location is the start of the visible range; changing layout need not keep the same page number.
4. Cycle **Тема** and toggle **Вёрстка книги** / **Вёрстка читалки**. Compare bottom space, hyphens, missing lines and stroke contrast. The latter changes spacing and relaxes paragraph breaks in landscape. These are probe styles, not matched Perigee presets.

## Build and verify

From this directory in a disposable environment with JDK 21, Android SDK 36, build-tools 36.0.0, Python 3 and EPUBCheck 5.4.0. Set `JAVA_HOME`, `ANDROID_HOME`, `EPUBCHECK` (absolute JAR path) and `TMPDIR`. `sh build.sh` downloads checked inputs, validates `assets/book.epub` and prints the temporary output directory. Each build uses a new disposable test signer. Distribute only `Perigee-Foliate-Probe.apk` and `assets/book.epub`, never the build directory. For a later build with a different signer uninstall only this probe first; its local position is lost.

Run `python smoke.py PATH_TO_APK` with Playwright and Chromium (`CHROME` can select a binary). Inspect the actual APK with `aapt2 dump badging`, `aapt2 dump permissions` and `apksigner verify --verbose`. Desktop smoke loads packaged assets through intercepted requests. It does not execute Java, Android WebView, process death or hardware accessibility.

## Results on the trial build

EPUBCheck reported zero errors and warnings. Chrome for Testing 158.0.8127.88 initially missed a rapid reverse turn during the renderer lock. Disabling both arrows until navigation completes fixed that replay. Next/previous, note/backlink, layout, theme, chapter target, viewport change and reload passed in the browser. Android observations remain open. No rollout or performance claim.
