package org.evsyukov.perigee.reader

import android.content.Context
import android.webkit.ValueCallback
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.util.Collections
import kotlinx.coroutines.runBlocking
import org.evsyukov.perigee.R
import org.evsyukov.perigee.data.Alignment
import org.evsyukov.perigee.data.ColorScheme
import org.evsyukov.perigee.data.Library
import org.evsyukov.perigee.data.ReaderPreferences
import org.evsyukov.perigee.data.ReaderPrefs
import org.evsyukov.perigee.ui.PerigeeTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Stage 1 trial reader: routing, existing menus/settings, fonts, position and the JS contract. */
@RunWith(AndroidJUnit4::class)
class TrialReaderScreenTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val activity get() = rule.activity
    private val preferences by lazy { ReaderPreferences.get(activity) }
    private lateinit var book: File
    private var closed = 0

    @Volatile
    private var webView: FakeTrialWebView? = null
    @Volatile
    private var receivedFonts: Map<String, File>? = null

    private val fontFile by lazy { File(activity.cacheDir, "trial-font.ttf").apply { writeBytes(byteArrayOf(0, 1, 0, 0)) } }
    private val fonts by lazy {
        TrialFonts(
            FontChoices(listOf("Literata", "PT Serif"), emptySet(), null, true),
            mapOf("f-literata.ttf" to fontFile, "f-ptserif.ttf" to fontFile),
            mapOf("Literata" to "/fonts/f-literata.ttf", "PT Serif" to "/fonts/f-ptserif.ttf"),
        )
    }

    @Before
    fun freshBookAndSettings() {
        closed = 0
        webView = null
        receivedFonts = null
        runBlocking { preferences.update { ReaderPrefs() } }
        book = TestBook.epub(File(activity.cacheDir, "trial-${System.nanoTime()}.epub"), title = "Trial fixture")
    }

    private fun show() {
        rule.setContent {
            PerigeeTheme {
                TrialReaderScreen(
                    file = book,
                    onClose = { closed++ },
                    webViewFactory = { context, _, files ->
                        receivedFonts = files
                        FakeTrialWebView(context).also { webView = it }
                    },
                    fontLoader = { fonts },
                )
            }
        }
    }

    private fun waitFor(what: String, done: () -> Boolean) {
        rule.waitUntil(8_000L, done)
    }

    private fun setState(state: String) {
        rule.runOnUiThread { webView?.stateJson = state }
    }

    private fun state(
        menu: Int = 0,
        title: String = "Trial Book",
        cfi: String = "epubcfi(/6/4!/2/1:0)",
        fraction: Float = 0.25f,
        toc: List<Pair<String, String>> = listOf("Chapter 1" to "c1.xhtml"),
    ): String = JSONObject()
        .put("ready", true)
        .put("error", JSONObject.NULL)
        .put("cfi", cfi)
        .put("title", title)
        .put("toc", JSONArray().apply {
            toc.forEach { (label, href) -> put(JSONObject().put("label", label).put("href", href)) }
        })
        .put("fraction", fraction.toDouble())
        .put("menu", menu)
        .toString()

    private fun openSettings(script: String): JSONObject {
        val prefix = "window.trial.open("
        val cfi = "epubcfi(/6/4!/2/1:0)"
        val suffix = ", ${JSONObject.quote(cfi)});"
        assertTrue("open script: $script", script.startsWith(prefix))
        assertTrue("open script keeps the saved CFI: $script", script.endsWith(suffix))
        return JSONObject(script.substring(prefix.length, script.length - suffix.length))
    }

    @Test
    fun openingSendsExistingAppearanceFontsAndSavedCfi() {
        val savedCfi = "epubcfi(/6/4!/2/1:0)"
        runBlocking {
            preferences.update {
                ReaderPrefs(
                    fontFace = "Literata", fontSize = 22, colorScheme = ColorScheme.Sepia,
                    paragraphIndent = true, lineSpacingPercent = 140, pageMargins = true,
                    alignment = Alignment.Left, hyphenation = false, twoPagesInLandscape = false,
                    userCss = "p { color: red; }",
                )
            }
            val library = Library.get(activity)
            val opened = library.open(book, "Saved", "Author")
            library.savePosition(opened.id, savedCfi, 0.25f)
        }
        show()
        waitFor("WebView created") { webView != null }
        waitFor("trial opened") { webView?.openScript != null }
        assertEquals(fonts.files, receivedFonts)
        val settings = openSettings(webView!!.openScript!!)
        assertEquals("/fonts/f-literata.ttf", settings.getString("font"))
        assertEquals(22, settings.getInt("size"))
        assertEquals("#5B4935", settings.getString("fg"))
        assertEquals("#F0DEC7", settings.getString("bg"))
        assertEquals(1.2, settings.getDouble("indent"), 0.0001)
        assertEquals(1.4, settings.getDouble("line"), 0.0001)
        assertEquals(34, settings.getInt("margin"))
        assertEquals("left", settings.getString("align"))
        assertFalse(settings.getBoolean("hyphenate"))
        assertFalse(settings.getBoolean("spread"))
        assertEquals("p { color: red; }", settings.getString("css"))
        assertEquals(
            setOf("font", "size", "fg", "bg", "indent", "line", "spacing", "margin", "align", "hyphenate", "spread", "css"),
            settings.keys().asSequence().toSet(),
        )
    }

    @Test
    fun centerTapCounterOpensAndClosesTheExistingMenu() {
        show()
        waitFor("WebView created") { webView != null }
        waitFor("trial opened") { webView?.openScript != null }
        setState(state(menu = 0))
        rule.waitUntil(4_000L) { rule.onAllNodesWithTag("trial-busy").fetchSemanticsNodes().isEmpty() }
        setState(state(menu = 1))
        waitFor("menu shown") { rule.onAllNodesWithTag("top-bar").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Trial Book").assertIsDisplayed()
        setState(state(menu = 2))
        waitFor("menu hidden") { rule.onAllNodesWithTag("top-bar").fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun settingsAndFontChangesReconfigureTheTrialPage() {
        show()
        waitFor("WebView created") { webView != null }
        waitFor("trial opened") { webView?.openScript != null }
        runBlocking { preferences.update { it.copy(fontSize = 26) } }
        waitFor("font size configured") {
            webView?.configureScripts?.any { it.contains("\"size\":26") } == true
        }
        runBlocking { preferences.update { it.copy(fontFace = "PT Serif") } }
        waitFor("font path configured") {
            webView?.configureScripts?.any { it.contains(JSONObject.quote("/fonts/f-ptserif.ttf")) } == true
        }
    }

    @Test
    fun contentsReusesTheExistingSheetAndGoesToHref() {
        show()
        waitFor("WebView created") { webView != null }
        waitFor("trial opened") { webView?.openScript != null }
        setState(state(menu = 1))
        waitFor("menu shown") { rule.onAllNodesWithTag("top-bar").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription(activity.getString(R.string.action_contents)).performClick()
        waitFor("contents sheet") { rule.onAllNodesWithTag("contents").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Chapter 1").performClick()
        waitFor("go called") {
            webView?.goScripts?.any { it.contains("window.trial.go(\"c1.xhtml\")") } == true
        }
    }

    @Test
    fun packagedWebViewTurnsAndRestoresTheSamePassage() {
        org.junit.Assume.assumeTrue(org.evsyukov.perigee.BuildConfig.FOLIATE_TRIAL)
        var real: WebView? = null
        val generation = androidx.compose.runtime.mutableIntStateOf(0)
        rule.setContent {
            PerigeeTheme {
                androidx.compose.runtime.key(generation.intValue) {
                    TrialReaderScreen(book, onClose = {}, webViewFactory = { ctx, file, map ->
                        trialWebView(ctx, file, map).also { real = it }
                    })
                }
            }
        }
        val state = java.util.concurrent.atomic.AtomicReference<TrialPageState>()
        fun awaitPage(accept: (String) -> Boolean): String {
            state.set(null)
            rule.waitUntil(40_000L) {
                rule.runOnUiThread {
                    real?.evaluateJavascript("window.trial?.state()") { state.set(parseTrialState(it)) }
                }
                val page = state.get()
                check(page?.error == null) { page?.error.orEmpty() }
                page?.ready == true && !page.cfi.isNullOrBlank() && accept(page.cfi)
            }
            return checkNotNull(state.get().cfi)
        }
        val first = awaitPage { true }
        rule.runOnUiThread { real!!.evaluateJavascript("window.trial.next()", null) }
        val next = awaitPage { it != first }
        val library = Library.get(activity)
        rule.waitUntil(8_000L) { runBlocking { library.lastOpened()?.xpointer == next } }
        rule.runOnUiThread { real = null; generation.intValue++ }
        awaitPage { it == next }
    }

    @Test
    fun onlyEpubFilesTakeTheTrialRoute() {
        assertTrue(isTrialEpub(File("book.epub")))
        assertTrue(isTrialEpub(File("BOOK.EPUB")))
        assertFalse(isTrialEpub(File("book.fb2")))
        assertFalse(isTrialEpub(File("book.epub.zip")))
    }

    @Test
    fun stateParserReadsTheTrialContractAndMenuCounter() {
        val raw = JSONObject.quote(state(menu = 7, fraction = 0.6f, toc = listOf("One" to "a.xhtml")))
        val parsed = parseTrialState(raw)
        assertNotNull(parsed)
        assertTrue(parsed!!.ready)
        assertEquals("Trial Book", parsed.title)
        assertEquals("epubcfi(/6/4!/2/1:0)", parsed.cfi)
        assertEquals(0.6f, parsed.fraction, 0.001f)
        assertEquals(7, parsed.menu)
        assertEquals(listOf(TrialTocEntry("One", "a.xhtml")), parsed.toc)
        assertFalse(parseTrialState("null") != null)
        assertEquals(1.3, lineMultiplier(ReaderPrefs.COMPACT_LINE_SPACING), 0.0001)
        assertEquals(1.1, lineMultiplier(110), 0.0001)
    }

    private class FakeTrialWebView(context: Context) : WebView(context) {
        @Volatile
        var stateJson: String = JSONObject()
            .put("ready", true)
            .put("error", JSONObject.NULL)
            .put("cfi", "epubcfi(/6/4!/2/1:0)")
            .put("title", "Trial Book")
            .put("toc", JSONArray().put(JSONObject().put("label", "Chapter 1").put("href", "c1.xhtml")))
            .put("fraction", 0.25)
            .put("menu", 0)
            .toString()

        @Volatile
        var openScript: String? = null
            private set
        val configureScripts: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val goScripts: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val turnScripts: MutableList<String> = Collections.synchronizedList(mutableListOf())

        override fun evaluateJavascript(script: String, resultCallback: ValueCallback<String>?) {
            val answer: String? = when {
                script.startsWith("window.trial.open(") -> {
                    openScript = script
                    null
                }
                script.startsWith("window.trial.configure(") -> {
                    configureScripts.add(script)
                    null
                }
                script.contains("window.trial.go(") -> {
                    goScripts.add(script)
                    null
                }
                script.contains("window.trial.next(") || script.contains("window.trial.prev(") ||
                    script.contains("window.trial.seek(") -> {
                    turnScripts.add(script)
                    null
                }
                script.contains("window.trial.state()") -> JSONObject.quote(stateJson)
                script.contains("typeof window.trial.open") -> "true"
                else -> null
            }
            if (answer != null) resultCallback?.onReceiveValue(answer)
        }
    }
}
