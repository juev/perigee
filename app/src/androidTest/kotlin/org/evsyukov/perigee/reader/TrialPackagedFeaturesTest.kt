package org.evsyukov.perigee.reader

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.ActivityManager
import android.app.UiAutomation
import android.view.accessibility.AccessibilityNodeInfo
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.evsyukov.perigee.BuildConfig
import org.evsyukov.perigee.R
import org.evsyukov.perigee.data.Alignment
import org.evsyukov.perigee.data.ColorScheme
import org.evsyukov.perigee.data.ReaderPreferences
import org.evsyukov.perigee.data.ReaderPrefs
import org.evsyukov.perigee.library.ImmersiveNoticeSeen
import org.evsyukov.perigee.ui.PerigeeTheme
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Stage 2 features in the real packaged Android WebView, on the public synthetic TestBook. */
@RunWith(AndroidJUnit4::class)
class TrialPackagedFeaturesTest {
    // Hiding the system bars triggers SystemUI's first-run immersive notice, which would take input.
    @get:Rule(order = 0)
    val noticeSeen = ImmersiveNoticeSeen(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)

    @get:Rule(order = 1)
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val activity get() = rule.activity
    private val preferences by lazy { ReaderPreferences.get(activity) }
    private lateinit var book: File

    @Volatile
    private var webView: WebView? = null

    @Before
    fun freshBook() {
        assumeTrue(BuildConfig.FOLIATE_TRIAL)
        webView = null
        runBlocking { preferences.update { ReaderPrefs() } }
        book = TestBook.epub(
            File(activity.cacheDir, "packaged-features-${System.nanoTime()}.epub"),
            title = BOOK_TITLE,
            note = NOTE_TEXT,
        )
    }

    private fun openReader() {
        rule.setContent {
            PerigeeTheme {
                TrialReaderScreen(
                    file = book,
                    onClose = {},
                    webViewFactory = { context, file, fonts ->
                        trialWebView(context, file, fonts).also { webView = it }
                    },
                )
            }
        }
        rule.waitUntil(15_000L) { webView != null }
        waitForState("the packaged trial reader opens") { it.ready && !it.cfi.isNullOrBlank() }
    }

    /** As in the app: the trial page is laid out edge to edge under the system bars. */
    private fun edgeToEdge() = rule.runOnUiThread { activity.enableEdgeToEdge() }

    private fun insetsSummary(insets: WindowInsetsCompat): String =
        "status=${insets.isVisible(WindowInsetsCompat.Type.statusBars())} " +
            "navigation=${insets.isVisible(WindowInsetsCompat.Type.navigationBars())} " +
            "cutout=${insets.getInsets(WindowInsetsCompat.Type.displayCutout())}"

    private fun waitForInsets(
        what: String,
        timeoutMillis: Long = 10_000L,
        accept: (WindowInsetsCompat) -> Boolean,
    ): WindowInsetsCompat {
        val last = AtomicReference<WindowInsetsCompat?>()
        try {
            rule.waitUntil(timeoutMillis) {
                val insets = rule.runOnUiThread { ViewCompat.getRootWindowInsets(activity.window.decorView) }
                if (insets != null) last.set(insets)
                insets != null && accept(insets)
            }
        } catch (error: ComposeTimeoutException) {
            throw AssertionError("$what; last insets: ${last.get()?.let(::insetsSummary)}", error)
        }
        return checkNotNull(last.get())
    }

    private fun visibleLineGeometryScript(): String = inspectionScript(
        """
        const range = view.lastLocation && view.lastLocation.range;
        if (!range) return JSON.stringify({ ok: false, error: 'no visible range' });
        const frame = doc.defaultView.frameElement;
        if (!frame) return JSON.stringify({ ok: false, error: 'book frame missing' });
        const frameRect = frame.getBoundingClientRect();
        const rects = [];
        const lines = Array.from(range.getClientRects());
        for (const note of doc.querySelectorAll('[data-notes-slot] [data-notes-note]')) {
          const noteRange = doc.createRange();
          noteRange.selectNodeContents(note);
          lines.push(...noteRange.getClientRects());
        }
        for (const rect of lines) {
          if (rect.width <= 0 || rect.height <= 0) continue;
          const left = frameRect.left + rect.left;
          const top = frameRect.top + rect.top;
          const right = left + rect.width;
          const bottom = top + rect.height;
          if (right <= 0 || left >= window.innerWidth || bottom <= 0 || top >= window.innerHeight) continue;
          rects.push({ left: left, top: top, right: right, bottom: bottom });
        }
        if (!rects.length) return JSON.stringify({ ok: false, error: 'no visible line rects' });
        return JSON.stringify({
          ok: true,
          minLeft: Math.min(...rects.map(rect => rect.left)),
          maxRight: Math.max(...rects.map(rect => rect.right)),
          firstTop: Math.min(...rects.map(rect => rect.top)),
          lastBottom: Math.max(...rects.map(rect => rect.bottom)),
          viewportWidth: window.innerWidth,
          viewportHeight: window.innerHeight,
          margin: view.renderer.getAttribute('margin') || ''
        });
        """,
    )

    private fun assertVisibleLinesInsideSafeMargins(marginCss: Int) {
        val geometry = waitForJs(
            what = "the real WebView lays out visible lines with a $marginCss px page margin",
            script = visibleLineGeometryScript(),
        ) {
            it.optBoolean("ok") &&
                it.optString("margin") == "${marginCss}px"
        }
        val view = checkNotNull(webView) { "trial WebView is missing" }
        val location = IntArray(2)
        var width = 0
        var height = 0
        rule.runOnUiThread {
            view.getLocationInWindow(location)
            width = view.width
            height = view.height
        }
        val viewportWidth = geometry.getDouble("viewportWidth")
        val viewportHeight = geometry.getDouble("viewportHeight")
        assertTrue("WebView viewport is ${viewportWidth}x$viewportHeight", viewportWidth > 0.0 && viewportHeight > 0.0)
        val scaleX = width / viewportWidth
        val scaleY = height / viewportHeight
        val insets = waitForInsets("the window reports its safe-area insets") { true }
        val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
        val statusVisible = insets.isVisible(WindowInsetsCompat.Type.statusBars())
        val navigationVisible = insets.isVisible(WindowInsetsCompat.Type.navigationBars())
        val status = insets.getInsets(WindowInsetsCompat.Type.statusBars())
        val navigation = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
        val (windowWidth, windowHeight) = rule.runOnUiThread {
            activity.window.decorView.run { this.width to this.height }
        }
        val safeTop = maxOf(cutout.top, if (statusVisible) status.top else 0)
        val safeBottomInset = maxOf(cutout.bottom, if (navigationVisible) navigation.bottom else 0)
        val firstTop = location[1] + geometry.getDouble("firstTop") * scaleY
        val lastBottom = location[1] + geometry.getDouble("lastBottom") * scaleY
        val minLeft = location[0] + geometry.getDouble("minLeft") * scaleX
        val maxRight = location[0] + geometry.getDouble("maxRight") * scaleX
        val verticalMargin = marginCss * scaleY
        val horizontalMargin = marginCss * scaleX
        val tolerance = 3.0
        assertTrue(
            "the first visible line starts below the safe top and page margin: " +
                "firstTop=$firstTop, safeTop=$safeTop, margin=$verticalMargin",
            firstTop >= safeTop + verticalMargin - tolerance,
        )
        assertTrue(
            "the last visible line stays above the safe bottom and page margin: " +
                "lastBottom=$lastBottom, safeBottom=${windowHeight - safeBottomInset}, margin=$verticalMargin",
            lastBottom <= windowHeight - safeBottomInset - verticalMargin + tolerance,
        )
        assertTrue(
            "the visible lines stay inside the left safe edge and page margin: " +
                "minLeft=$minLeft, safeLeft=${cutout.left}, margin=$horizontalMargin",
            minLeft >= cutout.left + horizontalMargin - tolerance,
        )
        assertTrue(
            "the visible lines stay inside the right safe edge and page margin: " +
                "maxRight=$maxRight, safeRight=${windowWidth - cutout.right}, margin=$horizontalMargin",
            maxRight <= windowWidth - cutout.right - horizontalMargin + tolerance,
        )
    }

    private fun fontStateScript(): String = inspectionScript(
        """
        const family = 'PerigeeTrialFont';
        const style = doc.defaultView.getComputedStyle(doc.body);
        const sample = doc.getElementById('sample');
        const ink = doc.defaultView.getComputedStyle(sample);
        const faces = [];
        try {
          doc.fonts.forEach(face => faces.push({
            family: String(face.family || '').replace(/^["']|["']$/g, ''),
            status: String(face.status || '')
          }));
        } catch (error) {
          return JSON.stringify({ ok: false, error: 'document.fonts unavailable: ' + error });
        }
        const range = doc.createRange();
        range.selectNodeContents(sample);
        const width = Array.from(range.getClientRects()).reduce((sum, rect) => sum + rect.width, 0);
        return JSON.stringify({
          ok: true,
          paper: style.backgroundColor,
          paragraph: doc.defaultView.getComputedStyle(sample.parentNode).backgroundColor,
          ink: ink.color,
          sampleFamily: ink.fontFamily,
          emphasis: ink.fontStyle,
          bodyFamily: style.fontFamily,
          fontSize: style.fontSize,
          loaded: faces.filter(face => face.family === family && face.status === 'loaded').length,
          faces: faces,
          check: doc.fonts.check(style.fontSize + ' "' + family + '"'),
          width: width
        });
        """,
    )

    private fun waitForFont(
        what: String,
        timeoutMillis: Long = 20_000L,
        accept: (JSONObject) -> Boolean = { true },
    ): JSONObject = waitForJs(
        what = what,
        timeoutMillis = timeoutMillis,
        script = fontStateScript(),
    ) {
        it.optBoolean("ok") &&
            it.optString("bodyFamily").contains("PerigeeTrialFont") &&
            it.optString("sampleFamily").contains("PerigeeTrialFont") &&
            it.optString("emphasis") == "italic" &&
            it.optString("paragraph") == "rgba(0, 0, 0, 0)" &&
            it.optInt("loaded", 0) > 0 &&
            it.optBoolean("check") &&
            it.optDouble("width", 0.0) > 0.0 &&
            accept(it)
    }

    private fun evaluateRaw(script: String, timeoutMillis: Long = 10_000L): String? {
        val latch = CountDownLatch(1)
        val result = AtomicReference<String?>()
        rule.runOnUiThread {
            val view = webView
            if (view == null) {
                latch.countDown()
                return@runOnUiThread
            }
            try {
                view.evaluateJavascript(script) { value ->
                    result.set(value)
                    latch.countDown()
                }
            } catch (error: RuntimeException) {
                result.set(JSONObject.quote("error: ${error.message}"))
                latch.countDown()
            }
        }
        if (!latch.await(timeoutMillis, TimeUnit.MILLISECONDS)) {
            throw AssertionError("WebView did not answer in ${timeoutMillis}ms")
        }
        return result.get()
    }

    private fun decode(raw: String?): Any? {
        if (raw.isNullOrBlank() || raw == "null" || raw == "undefined") return null
        return JSONTokener(raw).nextValue()
    }

    private fun evaluateString(script: String, timeoutMillis: Long = 10_000L): String? =
        decode(evaluateRaw(script, timeoutMillis)) as? String

    private fun evaluateJson(script: String, timeoutMillis: Long = 10_000L): JSONObject? {
        val text = evaluateString(script, timeoutMillis) ?: return null
        if (text.isBlank() || text == "null") return null
        return JSONObject(text)
    }

    private fun readState(): TrialPageState? {
        val script = """
            (function () {
              try {
                if (!window.trial || typeof window.trial.state !== 'function') return 'null';
                return JSON.stringify(window.trial.state());
              } catch (error) {
                return 'null';
              }
            })()
        """.trimIndent()
        val raw = evaluateString(script) ?: return null
        return parseTrialState(raw)
    }

    private fun waitForState(
        what: String,
        timeoutMillis: Long = 40_000L,
        accept: (TrialPageState) -> Boolean,
    ): TrialPageState {
        val last = AtomicReference<TrialPageState?>()
        try {
            rule.waitUntil(timeoutMillis) {
                val state = readState()
                if (state != null) last.set(state)
                state != null && state.error == null && accept(state)
            }
        } catch (error: ComposeTimeoutException) {
            throw AssertionError("$what; last state: ${last.get()}", error)
        }
        return checkNotNull(last.get())
    }

    private fun waitForJs(
        what: String,
        timeoutMillis: Long = 20_000L,
        script: String,
        accept: (JSONObject) -> Boolean,
    ): JSONObject {
        val last = AtomicReference<JSONObject?>()
        try {
            rule.waitUntil(timeoutMillis) {
                val json = evaluateJson(script)
                if (json != null) last.set(json)
                json != null && accept(json)
            }
        } catch (error: ComposeTimeoutException) {
            throw AssertionError("$what; last JavaScript result: ${last.get()}", error)
        }
        return checkNotNull(last.get())
    }

    private fun inspectionScript(body: String): String = """
        (function () {
          try {
            const view = document.querySelector('foliate-view');
            const contents = view && view.renderer && view.renderer.getContents
              ? view.renderer.getContents() : [];
            const content = contents && contents.length ? contents[0] : null;
            const doc = content && content.doc;
            if (!doc || !doc.body) return JSON.stringify({ ok: false, error: 'no book document' });
            const lastText = view && view.lastLocation && view.lastLocation.range
              ? view.lastLocation.range.toString() : '';
            const speech = window.trial && window.trial.features
              && typeof window.trial.features.speechText === 'function'
              ? window.trial.features.speechText() : '';
            $body
          } catch (error) {
            return JSON.stringify({ ok: false, error: String(error) });
          }
        })()
    """.trimIndent()

    @Test
    fun renderedPageAppliesReaderTypographyAndOwnerCss() {
        runBlocking {
            preferences.update {
                ReaderPrefs(
                    fontSize = 22,
                    colorScheme = ColorScheme.Day,
                    paragraphIndent = true,
                    lineSpacingPercent = 140,
                    pageMargins = true,
                    alignment = Alignment.Left,
                    hyphenation = false,
                    userCss = "p { color: rgb(1, 2, 3); }",
                )
            }
        }
        openReader()
        val script = inspectionScript(
            """
            const p = Array.from(doc.querySelectorAll('body p'))
              .find(el => (el.textContent || '').trim().startsWith('Paragraph 1.'));
            if (!p) return JSON.stringify({ ok: false, error: 'Paragraph 1 not rendered' });
            const ps = doc.defaultView.getComputedStyle(p);
            const bs = doc.defaultView.getComputedStyle(doc.body);
            const rs = doc.defaultView.getComputedStyle(doc.documentElement);
            const owner = doc.querySelector('style[data-trial-owner]');
            const sample = doc.createElement('span');
            sample.style.cssText = 'line-height:normal!important;position:absolute;visibility:hidden';
            sample.textContent = 'Hg';
            doc.body.append(sample);
            const natural = sample.getBoundingClientRect().height;
            sample.remove();
            return JSON.stringify({
              ok: true,
              bodyColor: bs.color,
              bodyBackground: bs.backgroundColor,
              rootColor: rs.color,
              rootBackground: rs.backgroundColor,
              fontSize: ps.fontSize,
              natural, lineHeight: ps.lineHeight,
              textIndent: ps.textIndent,
              textAlign: ps.textAlign,
              hyphens: ps.hyphens || ps.webkitHyphens || '',
              color: ps.color,
              ownerPresent: !!owner,
              ownerText: owner ? owner.textContent : ''
            });
            """,
        )
        val rendered = waitForJs("reader settings and owner CSS render in the book", script = script) {
            it.optBoolean("ok") &&
                it.optString("fontSize") == "22px" &&
                it.optString("color") == "rgb(1, 2, 3)"
        }
        assertEquals("rgb(255, 255, 255)", rendered.getString("bodyBackground"))
        assertEquals("rgb(0, 0, 0)", rendered.getString("bodyColor"))
        assertEquals("rgb(0, 0, 0)", rendered.getString("rootColor"))
        assertEquals("rgb(255, 255, 255)", rendered.getString("rootBackground"))
        assertEquals(1.4 * rendered.getDouble("natural"), rendered.getString("lineHeight").removeSuffix("px").toDouble(), 0.6)
        assertEquals(26.4, rendered.getString("textIndent").removeSuffix("px").toDouble(), 0.6)
        assertEquals("left", rendered.getString("textAlign"))
        assertEquals("none", rendered.getString("hyphens"))
        assertTrue(rendered.getBoolean("ownerPresent"))
        assertTrue(rendered.getString("ownerText").contains("@layer owner"))
        assertTrue(rendered.getString("ownerText").contains("rgb(1, 2, 3)"))
    }

    @Test
    fun packedNotesRenderCompactlyAndOpenAsPopupOnTap() {
        openReader()
        val script = inspectionScript(
            """
            const root = doc.documentElement;
            const slots = Array.from(root.querySelectorAll('[data-notes-slot]')).map(slot => ({
              leaf: Number(slot.getAttribute('data-notes-leaf')),
              notes: Array.from(slot.querySelectorAll('[data-notes-note]')).map(note => ({
                forId: note.getAttribute('data-notes-for') || '',
                text: note.textContent || ''
              }))
            }));
            const note = doc.getElementById('note');
            const popup = document.querySelector('[data-notes-popup]');
            const popupBody = popup ? popup.querySelector('[data-notes-popup-body]') : null;
            const citation = doc.querySelector('a[href^="#note"]');
            return JSON.stringify({
              ok: true,
              slots: slots,
              hidden: Array.from(doc.querySelectorAll('[data-notes-hidden]'))
                .map(el => el.id || ''),
              reserve: parseFloat(root.style.paddingBottom || '0') || 0,
              noteHidden: !!(note && note.hasAttribute('data-notes-hidden')),
              noteParent: note && note.parentElement ? note.parentElement.localName : '',
              citation: citation ? (citation.getAttribute('href') || '') : '',
              popupVisible: !!(popup && !popup.hidden),
              popupText: popupBody ? (popupBody.textContent || '') : '',
              wrappers: doc.querySelectorAll('.note-page').length,
              scripts: doc.querySelectorAll('script').length
            });
            """,
        )

        val compact = waitForJs("compact note is placed beside its citation", script = script) {
            it.optBoolean("ok") &&
                (it.optJSONArray("slots")?.length() ?: 0) > 0 &&
                it.optBoolean("noteHidden")
        }
        assertTrue(compact.getString("citation").startsWith("#note"))
        val slots = compact.getJSONArray("slots")
        assertTrue("a compact note slot is present", slots.length() > 0)
        var compactText = ""
        for (index in 0 until slots.length()) {
            val slot = slots.getJSONObject(index)
            val notes = slot.getJSONArray("notes")
            for (noteIndex in 0 until notes.length()) {
                compactText += notes.getJSONObject(noteIndex).optString("text")
            }
        }
        assertTrue("the compact slot has the note text: $compactText", compactText.contains(NOTE_TOKEN))
        assertTrue("the original note keeps its place in the body", compact.getString("noteParent") == "body")
        assertTrue("space is reserved at the bottom of the page", compact.getDouble("reserve") > 0.0)
        assertTrue("no wrapper elements are added", compact.getInt("wrappers") == 0)
        assertTrue("no scripts are added", compact.getInt("scripts") == 0)

        runBlocking { preferences.update { it.copy(pageFootnotes = false) } }
        val popupMode = waitForJs("popup mode removes compact slots and hiding", script = script) {
            it.optBoolean("ok") &&
                (it.optJSONArray("slots")?.length() ?: -1) == 0 &&
                !it.optBoolean("noteHidden") &&
                it.optDouble("reserve", -1.0) == 0.0
        }
        assertFalse(popupMode.getBoolean("popupVisible"))

        val cfiBefore = waitForState("reader ready before popup") { true }.cfi
        val clicked = evaluateJson(
            inspectionScript(
                """
                const citation = doc.querySelector('a[href^="#note"]');
                if (!citation) return JSON.stringify({ ok: false, error: 'note citation missing' });
                const href = citation.getAttribute('href');
                citation.click();
                return JSON.stringify({ ok: true, href: href });
                """,
            ),
        )
        assertNotNull(clicked)
        assertTrue(clicked!!.getBoolean("ok"))

        waitForState("popup note opens from a citation tap") { it.popupOpen }
        val opened = waitForJs("popup shows the note text", script = script) {
            it.optBoolean("popupVisible") && it.optString("popupText").contains(NOTE_TOKEN)
        }
        assertTrue(opened.getString("popupText").contains(NOTE_TOKEN))
        assertEquals(cfiBefore, waitForState("the popup does not move the page") { true }.cfi)

        val closed = evaluateString(
            """
            (function () {
              const button = document.querySelector('[data-notes-popup-close]');
              if (!button) return 'missing';
              button.click();
              return 'clicked';
            })()
            """.trimIndent(),
        )
        assertEquals("clicked", closed)
        waitForState("the popup closes") { !it.popupOpen }
        waitForJs("the popup overlay is hidden", script = script) { !it.optBoolean("popupVisible") }

        runBlocking { preferences.update { it.copy(pageFootnotes = true) } }
        waitForJs("compact notes return after switching back", script = script) {
            it.optBoolean("ok") &&
                (it.optJSONArray("slots")?.length() ?: 0) > 0 &&
                it.optBoolean("noteHidden")
        }
    }

    @Test
    fun realSelectionProducesDistinctNavigableEndpoints() {
        openReader()
        val phrase = "quick brown fox jumps over the lazy dog"
        val selectionResult = evaluateJson(
            inspectionScript(
                """
                const walker = doc.createTreeWalker(doc.body, NodeFilter.SHOW_TEXT, {
                  acceptNode(node) {
                    const parent = node.parentElement;
                    if (!parent) return NodeFilter.FILTER_REJECT;
                    const name = parent.localName.toLowerCase();
                    if (name === 'script' || name === 'style' || name === 'noscript') {
                      return NodeFilter.FILTER_REJECT;
                    }
                    return NodeFilter.FILTER_ACCEPT;
                  }
                });
                for (let node = walker.nextNode(); node; node = walker.nextNode()) {
                  if (!(node.nodeValue || '').includes('Paragraph 30.')) continue;
                  const at = node.nodeValue.indexOf(${JSONObject.quote(phrase)});
                  if (at < 0) continue;
                  const range = doc.createRange();
                  range.setStart(node, at);
                  range.setEnd(node, at + ${phrase.length});
                  const selection = doc.defaultView.getSelection();
                  selection.removeAllRanges();
                  selection.addRange(range);
                  return JSON.stringify({
                    ok: true,
                    text: range.toString(),
                    selectionText: selection.toString(),
                    nodeText: node.nodeValue.slice(0, 40)
                  });
                }
                return JSON.stringify({ ok: false, error: 'passage not found' });
                """,
            ),
        )
        assertNotNull(selectionResult)
        assertTrue(selectionResult!!.getBoolean("ok"))
        assertEquals(phrase, selectionResult.getString("text"))
        assertEquals(phrase, selectionResult.getString("selectionText"))

        val state = waitForState("the real WebView selection reaches the host contract") {
            it.selection?.text == phrase
        }
        val selection = state.selection!!
        assertTrue("start is a CFI: ${selection.start}", selection.start.startsWith("epubcfi("))
        assertTrue("end is a CFI: ${selection.end}", selection.end.startsWith("epubcfi("))
        assertNotEquals("selection endpoints are distinct", selection.start, selection.end)

        val endpoints = evaluateJson(
            inspectionScript(
                """
                const startNavigation = view.resolveNavigation(${JSONObject.quote(selection.start)});
                const endNavigation = view.resolveNavigation(${JSONObject.quote(selection.end)});
                if (!startNavigation || !endNavigation) {
                  return JSON.stringify({ ok: false, error: 'unresolved endpoint CFI' });
                }
                if (startNavigation.index !== endNavigation.index) {
                  return JSON.stringify({ ok: false, error: 'endpoints in different sections' });
                }
                const loaded = view.renderer.getContents()
                  .find(item => item.index === startNavigation.index);
                if (!loaded) return JSON.stringify({ ok: false, error: 'section is not loaded' });
                const startAnchor = startNavigation.anchor(doc);
                const endAnchor = endNavigation.anchor(doc);
                const reconstructed = doc.createRange();
                reconstructed.setStart(startAnchor.startContainer, startAnchor.startOffset);
                reconstructed.setEnd(endAnchor.endContainer, endAnchor.endOffset);
                return JSON.stringify({
                  ok: true,
                  text: reconstructed.toString(),
                  startCollapsed: startAnchor.collapsed,
                  endCollapsed: endAnchor.collapsed
                });
                """,
            ),
        )
        assertNotNull(endpoints)
        assertTrue(endpoints!!.getBoolean("ok"))
        assertEquals("both endpoint CFIs reconstruct the selected text", phrase, endpoints.getString("text"))
        assertTrue(endpoints.getBoolean("startCollapsed"))
        assertTrue(endpoints.getBoolean("endCollapsed"))

        evaluateString(
            """
            (function () {
              if (!window.trial || !window.trial.features) return 'missing';
              window.trial.go(${JSONObject.quote(selection.start)});
              return JSON.stringify('started');
            })()
            """.trimIndent(),
        )
        waitForState("navigation to the start endpoint has settled") { it.cfi == selection.start }
        waitForJs(
            "the selection start CFI navigates to the passage",
            script = inspectionScript(
                "return JSON.stringify({ ok: true, speech: speech, lastText: lastText });",
            ),
        ) {
            it.optString("speech").contains("Paragraph 30.") ||
                it.optString("lastText").contains("Paragraph 30.")
        }
        evaluateString(
            """
            (function () {
              window.trial.go(${JSONObject.quote(selection.end)});
              return JSON.stringify('started');
            })()
            """.trimIndent(),
        )
        waitForState("navigation to the end endpoint has settled") { it.cfi == selection.end }
        waitForJs(
            "the selection end CFI navigates to the passage",
            script = inspectionScript(
                "return JSON.stringify({ ok: true, speech: speech, lastText: lastText });",
            ),
        ) {
            it.optString("speech").contains("Paragraph 30.") ||
                it.optString("lastText").contains("Paragraph 30.")
        }

        evaluateString(
            "(function () { window.trial.features.clearSelection(); return JSON.stringify('cleared'); })()",
        )
        waitForState("the selection clears") { it.selection == null }
        val cleared = evaluateJson(
            inspectionScript(
                """
                const selection = doc.defaultView.getSelection();
                return JSON.stringify({
                  ok: true,
                  ranges: selection ? selection.rangeCount : -1
                });
                """,
            ),
        )
        assertNotNull(cleared)
        assertEquals(0, cleared!!.getInt("ranges"))
    }

    @Test
    fun searchFindsSyntheticTextAndKeepsTheRenderedDom() {
        openReader()
        val before = evaluateString(
            inspectionScript("return JSON.stringify(doc.body.innerHTML);"),
        )
        assertNotNull(before)

        val query = "Paragraph 37."
        val started = evaluateJson(
            """
            (function () {
              try {
                if (!window.trial || !window.trial.features) {
                  return JSON.stringify({ ok: false, error: 'features missing' });
                }
                window.__packagedSearch = window.trial.features.search(${JSONObject.quote(query)});
                return JSON.stringify({ ok: true, state: window.trial.features.state() });
              } catch (error) {
                return JSON.stringify({ ok: false, error: String(error) });
              }
            })()
            """.trimIndent(),
        )
        assertNotNull(started)
        assertTrue(started!!.getBoolean("ok"))
        assertTrue("searching is true before the first await", started.getJSONObject("state").getBoolean("searching"))

        val found = waitForState("the search returns a result and finishes") {
            !it.searching && it.results.isNotEmpty()
        }
        assertEquals("one synthetic paragraph matches", 1, found.results.size)
        val result = found.results.single()
        assertTrue("the result is a CFI: ${result.cfi}", result.cfi.startsWith("epubcfi("))
        assertTrue("the excerpt names the paragraph: ${result.text}", result.text.contains(query))

        val after = evaluateString(
            inspectionScript("return JSON.stringify(doc.body.innerHTML);"),
        )
        assertEquals("search leaves the rendered book DOM untouched", before, after)

        val cfiBefore = found.cfi
        evaluateString(
            "(function () { window.trial.go(${JSONObject.quote(result.cfi)}); return JSON.stringify('started'); })()",
        )
        waitForJs(
            "the search result CFI navigates to the match",
            script = inspectionScript(
                "return JSON.stringify({ ok: true, speech: speech, lastText: lastText, cfi: window.trial.state().cfi });",
            ),
        ) {
            it.optString("speech").contains("Paragraph 37.") ||
                it.optString("lastText").contains("Paragraph 37.")
        }
        assertNotEquals(cfiBefore, waitForState("the reader moved to the search result") { true }.cfi)
    }

    @Test
    fun importedTextRendersInThePackagedReaderWithoutInterpretingMarkup() {
        val marker = "Converted <script> & кириллица"
        val importer = org.evsyukov.perigee.library.BookImport(
            activity, org.evsyukov.perigee.data.Library.get(activity), org.evsyukov.perigee.data.Covers.get(activity),
            describe = { _, _, _ -> error("native metadata") },
            nameOf = { "text.txt" }, open = { marker.byteInputStream() },
        )
        val kept = runBlocking { importer.take(android.net.Uri.parse("content://fixture.example/text.txt")) }
            as org.evsyukov.perigee.library.Imported.Kept
        book = File(kept.path)
        openReader()
        waitForJs("visible converted text", script = inspectionScript(
            "return JSON.stringify({visible: lastText, scripts: doc.scripts.length});",
        )) { it.optString("visible").contains(marker) && it.optInt("scripts", -1) == 0 }
        assertEquals(marker, book.readText())
    }

    @Test
    fun accessibilityExposesRegionFrameLabelAndBookText() {
        openReader()
        val attrs = evaluateJson(
            inspectionScript(
                """
                const frame = doc.defaultView.frameElement;
                const heading = doc.querySelector('h1');
                return JSON.stringify({
                  ok: true,
                  role: view.getAttribute('role') || '',
                  label: view.getAttribute('aria-label') || '',
                  frameTitle: frame ? (frame.getAttribute('title') || '') : '',
                  frameLabel: frame ? (frame.getAttribute('aria-label') || '') : '',
                  heading: heading ? (heading.textContent || '').trim() : ''
                });
                """,
            ),
        )
        assertNotNull(attrs)
        attrs!!
        assertEquals("region", attrs.getString("role"))
        assertEquals(BOOK_TITLE, attrs.getString("label"))
        assertEquals(BOOK_TITLE, attrs.getString("frameTitle"))
        assertEquals(BOOK_TITLE, attrs.getString("frameLabel"))
        assertEquals(BOOK_TITLE, attrs.getString("heading"))

        try {
            waitForAndroidAccessibilityText()
        } catch (error: ComposeTimeoutException) {
            throw windowFailure("Android accessibility text", error)
        }
    }

    @Test
    fun pageTurnsAndMenuStillRespondAfterStopAndResume() {
        openReader()
        val host = activity
        fun turn(from: String, phase: String): String {
            rule.onNodeWithTag("trial-webview").performTouchInput {
                click(Offset(width * 0.85f, height * 0.5f))
            }
            return checkNotNull(waitForState("page turn $phase", 10_000L) {
                it.ready && !it.cfi.isNullOrBlank() && it.cfi != from
            }.cfi)
        }
        val before = turn(checkNotNull(readState()?.cfi), "before backgrounding")
        val scenario = rule.activityRule.scenario
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        waitForFocus(host, "scenario resume")
        waitForState("same passage after resume", 10_000L) { it.ready && it.cfi == before }
        val resumed = turn(before, "after resume")
        val task = checkNotNull(host.getSystemService(ActivityManager::class.java)).appTasks.single {
            it.taskInfo.taskId == host.taskId
        }
        assertTrue("send the real task behind the launcher", rule.runOnUiThread { host.moveTaskToBack(true) })
        rule.waitUntil(10_000L) { rule.runOnUiThread { host.lifecycle.currentState == Lifecycle.State.CREATED } }
        task.moveToFront()
        waitForFocus(host, "task return")
        waitForState("passage after returning to the task", 10_000L) { it.ready && it.cfi == resumed }
        turn(resumed, "after returning to the task")
        rule.onNodeWithTag("trial-webview").performTouchInput { click() }
        rule.waitUntil(10_000L) {
            rule.onAllNodesWithTag("top-bar").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun systemBarsAreHiddenWhileReadingWithStatusBarPreferenceOff() {
        runBlocking {
            preferences.update { ReaderPrefs(showReadingStatusBar = false) }
        }
        edgeToEdge()
        waitForInsets("the system bars are visible before the reader opens") {
            it.isVisible(WindowInsetsCompat.Type.statusBars())
        }
        openReader()
        val hidden = waitForInsets("the reading screen hides the status and navigation bars") {
            !it.isVisible(WindowInsetsCompat.Type.statusBars()) &&
                !it.isVisible(WindowInsetsCompat.Type.navigationBars())
        }
        assertFalse(hidden.isVisible(WindowInsetsCompat.Type.statusBars()))
        assertFalse(hidden.isVisible(WindowInsetsCompat.Type.navigationBars()))
    }

    @Test
    fun visibleLinesStayInsideSafeMarginsInRealWebView() {
        runBlocking {
            preferences.update {
                ReaderPrefs(
                    fontSize = 22,
                    pageMargins = true,
                    showReadingStatusBar = true,
                )
            }
        }
        edgeToEdge()
        openReader()
        waitForInsets("the reading status bar is visible for the margin measurement") {
            it.isVisible(WindowInsetsCompat.Type.statusBars())
        }
        assertVisibleLinesInsideSafeMargins(34)
        runBlocking { preferences.update { it.copy(pageMargins = false) } }
        assertVisibleLinesInsideSafeMargins(8)
    }

    @Test
    fun bundledFontsLoadAndApplyToBodyWhenSwitching() {
        book = TestBook.epub(File(activity.cacheDir, "styled-${System.nanoTime()}.epub"), BOOK_TITLE, styled = true)
        runBlocking {
            preferences.update {
                ReaderPrefs(
                    fontFace = "Literata",
                    colorScheme = ColorScheme.Day,
                    fontSize = 22,
                )
            }
        }
        val fonts = runBlocking { prepareTrialFonts(activity) }
        assertTrue("no remote downloads in an offline APK", fonts.choices.downloadable.isEmpty())
        assertTrue("bundled Literata is offered: ${fonts.choices.available}", "Literata" in fonts.choices.available)
        assertTrue("bundled PT Serif is offered: ${fonts.choices.available}", "PT Serif" in fonts.choices.available)
        val literataPath = fonts.paths["Literata"]
        val ptSerifPath = fonts.paths["PT Serif"]
        assertNotNull("bundled Literata has a served font file", literataPath)
        assertNotNull("bundled PT Serif has a served font file", ptSerifPath)
        assertNotEquals("Literata and PT Serif use different files", literataPath, ptSerifPath)
        val literataFile = fonts.files[literataPath!!.removePrefix("/fonts/")]
        val ptSerifFile = fonts.files[ptSerifPath!!.removePrefix("/fonts/")]
        assertNotNull("bundled Literata file is mapped", literataFile)
        assertNotNull("bundled PT Serif file is mapped", ptSerifFile)
        fun assertBundled(name: String, file: File) {
            val expected = activity.assets.open("crengine/fonts/$name").use { it.readBytes() }
            assertTrue("wrong bundled face for $name", expected.contentEquals(file.readBytes()))
        }
        assertBundled("Literata-Variable.ttf", checkNotNull(literataFile))
        assertBundled("PTSerif-Regular.ttf", checkNotNull(ptSerifFile))
        openReader()
        val literata = waitForFont("the real bundled Literata face is loaded and applied to the body")
        assertTrue(
            "the body names the trial font face: ${literata.optString("bodyFamily")}",
            literata.getString("bodyFamily").contains("PerigeeTrialFont"),
        )
        assertEquals("22px", literata.getString("fontSize"))
        assertTrue("document.fonts has loaded Literata", literata.getInt("loaded") > 0)
        val literataWidth = literata.getDouble("width")
        assertTrue("Literata rendered text has a width", literataWidth > 0.0)

        assertEquals("rgb(255, 255, 255)", literata.getString("paper"))
        runBlocking { preferences.update { it.copy(colorScheme = ColorScheme.Night) } }
        waitForFont("live night theme on nested text") {
            it.optString("paper") == "rgb(30, 30, 30)" && it.optString("ink") == "rgb(200, 200, 200)"
        }
        runBlocking { preferences.update { it.copy(fontFace = "PT Serif") } }
        val ptSerif = waitForFont("the real bundled PT Serif face loads after switching") {
            abs(it.optDouble("width", 0.0) - literataWidth) > 1.0
        }
        assertTrue(
            "the body still names the trial font face: ${ptSerif.optString("bodyFamily")}",
            ptSerif.getString("bodyFamily").contains("PerigeeTrialFont"),
        )
        assertEquals("rgb(30, 30, 30)", ptSerif.getString("paper"))
        assertTrue("document.fonts has loaded PT Serif", ptSerif.getInt("loaded") > 0)
        assertTrue("document.fonts.check reports the face ready", ptSerif.getBoolean("check"))
        val ptSerifWidth = ptSerif.getDouble("width")
        assertTrue(
            "switching faces changes the rendered text width: Literata=$literataWidth, PT Serif=$ptSerifWidth",
            abs(ptSerifWidth - literataWidth) > 1.0,
        )

        runBlocking { preferences.update { it.copy(fontFace = "Literata") } }
        val back = waitForFont("switching back restores the real bundled Literata face") {
            abs(it.optDouble("width", 0.0) - literataWidth) < 0.5
        }
        assertEquals(literataWidth, back.getDouble("width"), 0.5)
    }

    @Test
    fun rejectedAppearanceUpdateRecoversWithoutAnotherPreferenceEdit() {
        book = TestBook.epub(File(activity.cacheDir, "retry-${System.nanoTime()}.epub"), BOOK_TITLE, styled = true)
        openReader()
        val opened = checkNotNull(webView)
        val before = checkNotNull(readState()?.cfi)
        assertEquals("armed", evaluateString("""
            (() => {
              const api = window.trial;
              const configure = api.configure;
              window.rejectedOnce = false;
              api.configure = (...args) => {
                api.configure = configure;
                window.rejectedOnce = true;
                return Promise.resolve(false);
              };
              return 'armed';
            })()
        """.trimIndent()))
        runBlocking { preferences.update { it.copy(colorScheme = ColorScheme.Night) } }
        waitForUi("the first appearance request was rejected") {
            evaluateRaw("window.rejectedOnce") == "true"
        }
        waitForFont("the same book retries the rejected Night setting") {
            it.optString("paper") == "rgb(30, 30, 30)" && it.optString("ink") == "rgb(200, 200, 200)"
        }
        assertTrue(opened === webView)
        assertEquals(before, readState()?.cfi)
    }

    @Test
    fun settingsSheetThemeAndFontApplyLiveWithoutReopening() {
        book = TestBook.epub(
            File(activity.cacheDir, "styled-settings-${System.nanoTime()}.epub"),
            BOOK_TITLE,
            styled = true,
        )
        openReader()
        val initial = waitForFont("the styled fixture opens with the default day theme and face")
        assertEquals("rgb(255, 255, 255)", initial.getString("paper"))
        assertEquals("rgb(0, 0, 0)", initial.getString("ink"))
        val initialWidth = initial.getDouble("width")
        val openedView = checkNotNull(webView) { "trial WebView is missing" }

        waitForFocus(activity, "before opening the settings menu")
        waitForUi("Compose has observed the ready chapter") {
            rule.onAllNodesWithTag("trial-busy").fetchSemanticsNodes().isEmpty()
        }
        rule.onNodeWithTag("trial-webview").performTouchInput { click() }
        waitForUi("a centre tap opens the reader menu") {
            rule.onAllNodesWithTag("top-bar").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithContentDescription(activity.getString(R.string.action_settings)).performClick()
        waitForUi("the settings sheet opens from the reader menu") {
            rule.onAllNodesWithTag("settings-sheet").fetchSemanticsNodes().isNotEmpty()
        }

        rule.onNodeWithText(activity.getString(R.string.scheme_day)).performClick()
        rule.onNodeWithText(activity.getString(R.string.scheme_night)).performScrollTo().performClick()
        waitForUi("the settings sheet shows the chosen Night theme") {
            rule.onAllNodesWithText(activity.getString(R.string.scheme_night)).fetchSemanticsNodes().isNotEmpty()
        }

        rule.onNodeWithTag("fonts-open").performScrollTo().performClick()
        waitForUi("the fonts sheet opens from settings") {
            rule.onAllNodesWithTag("fonts-sheet").fetchSemanticsNodes().isNotEmpty()
        }
        fun hasFontName(name: String) = rule.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty()
        val showAll = activity.getString(R.string.font_show_all)
        waitForUi("the fonts sheet lists its available faces", 20_000L) {
            hasFontName("PT Serif") || hasFontName(showAll)
        }
        if (!hasFontName("PT Serif")) {
            rule.onNodeWithText(showAll).performClick()
            waitForUi("Show all fonts lists PT Serif") { hasFontName("PT Serif") }
        }
        rule.onNodeWithText("PT Serif").performScrollTo().performClick()
        waitForUi("the settings sheet returns after choosing the font") {
            rule.onAllNodesWithTag("settings-sheet").fetchSemanticsNodes().isNotEmpty()
        }

        rule.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
        waitForUi("the settings sheet is dismissed") {
            rule.onAllNodesWithTag("settings-sheet").fetchSemanticsNodes().isEmpty()
        }
        assertTrue("the open WebView was not replaced or reopened", openedView === webView)

        waitForFont("Night and PT Serif apply to the open chapter after dismissing settings") {
            it.optString("paper") == "rgb(30, 30, 30)" &&
                it.optString("ink") == "rgb(200, 200, 200)" &&
                abs(it.optDouble("width", 0.0) - initialWidth) > 1.0
        }
    }

    private fun waitForUi(
        what: String,
        timeoutMillis: Long = 10_000L,
        condition: () -> Boolean,
    ) {
        try {
            rule.waitUntil(timeoutMillis) { condition() }
        } catch (error: ComposeTimeoutException) {
            val tags = runCatching {
                listOf("top-bar", "settings-sheet", "fonts-sheet").joinToString(prefix = "[", postfix = "]") { tag ->
                    "$tag=${rule.onAllNodesWithTag(tag).fetchSemanticsNodes().size}"
                }
            }.getOrNull()
            throw windowFailure("$what; panels=$tags", error)
        }
    }

    private fun waitForFocus(host: ComponentActivity, phase: String) {
        try {
            rule.waitUntil(10_000L) { rule.runOnUiThread { host.hasWindowFocus() } }
        } catch (error: ComposeTimeoutException) {
            throw windowFailure(phase, error)
        }
    }

    private fun windowFailure(phase: String, error: ComposeTimeoutException): AssertionError {
        val state = runCatching {
            rule.runOnUiThread {
                "lifecycle=${activity.lifecycle.currentState} focused=${activity.hasWindowFocus()} " +
                    "webVisible=${webView?.isShown} webFocus=${webView?.hasWindowFocus()}"
            }
        }.getOrNull()
        val focus = runCatching { ImmersiveNoticeSeen.focus() }.getOrNull()
        return AssertionError("$phase; $state; input=$focus", error)
    }

    private fun waitForAndroidAccessibilityText(timeoutMillis: Long = 20_000L) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.getUiAutomation(
            UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES,
        )
        val previousFlags = automation.serviceInfo.flags
        fun containsVisible(node: AccessibilityNodeInfo, match: (AccessibilityNodeInfo) -> Boolean): Boolean {
            if (node.isVisibleToUser && match(node)) return true
            for (index in 0 until node.childCount) {
                val child = node.getChild(index) ?: continue
                if (containsVisible(child, match)) return true
            }
            return false
        }
        var roots = 0
        var webViews = 0
        try {
            automation.serviceInfo = automation.serviceInfo.apply {
                flags = previousFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            rule.waitUntil(timeoutMillis) {
                roots = 0
                webViews = 0
                automation.windows.asSequence().mapNotNull { it.root }
                    .filter { it.packageName?.toString() == activity.packageName }
                    .any { root ->
                        roots++
                        containsVisible(root) { node ->
                            if (node.className?.toString() == "android.webkit.WebView") webViews++
                            val text = node.text?.toString().orEmpty()
                            val description = node.contentDescription?.toString().orEmpty()
                            text.contains("Paragraph 1.") || description.contains(BOOK_TITLE)
                        }
                    }
            }
        } catch (error: ComposeTimeoutException) {
            error.addSuppressed(AssertionError("last app roots=$roots visible WebViews=$webViews"))
            throw error
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { flags = previousFlags }
        }
    }

    private companion object {
        const val BOOK_TITLE = "Packaged Stage Two Fixture"
        const val NOTE_TOKEN = "NOTE_PACKAGED_TOKEN"
        const val NOTE_TEXT = "NOTE_PACKAGED_TOKEN: a short synthetic note beside the citing line."
    }
}
