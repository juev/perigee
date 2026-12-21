package org.evsyukov.perigee.reader

import android.content.Context
import android.webkit.ValueCallback
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.util.Collections
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.evsyukov.perigee.R
import org.evsyukov.perigee.library.ImmersiveNoticeSeen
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Trial reader: routing, existing reading features, fonts, position and the JS contract. */
@RunWith(AndroidJUnit4::class)
class TrialReaderScreenTest {
    @get:Rule(order = 0)
    val noticeSeen = ImmersiveNoticeSeen()

    @get:Rule(order = 1)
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

    private fun show(
        speechStarter: (Context, SpeechRequest) -> Unit = { ctx, run -> ReadAloudService.start(ctx, run) },
        openExternal: (Context, String) -> Unit = ::openTrialExternalLink,
    ) {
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
                    speechStarter = speechStarter,
                    openExternal = openExternal,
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

    private fun bookId(): String? = runBlocking {
        Library.get(activity).books().first().firstOrNull { it.path == book.path || it.path == book.absolutePath }?.id
    }

    private fun state(
        menu: Int = 0,
        title: String = "Trial Book",
        cfi: String = "epubcfi(/6/4!/2/1:0)",
        fraction: Float = 0.25f,
        toc: List<Pair<String, String>> = listOf("Chapter 1" to "c1.xhtml"),
        selection: JSONObject? = null,
        canGoBack: Boolean = false,
        external: String? = null,
        results: List<Pair<String, String>> = emptyList(),
        searching: Boolean = false,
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
        .put("selection", selection ?: JSONObject.NULL)
        .put("canGoBack", canGoBack)
        .put("external", external ?: JSONObject.NULL)
        .put("results", JSONArray().apply {
            results.forEach { (resultCfi, text) -> put(JSONObject().put("cfi", resultCfi).put("text", text)) }
        })
        .put("searching", searching)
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
        assertEquals(140, settings.getInt("linePercent"))
        assertEquals(34, settings.getInt("margin"))
        assertEquals("left", settings.getString("align"))
        assertFalse(settings.getBoolean("hyphenate"))
        assertFalse(settings.getBoolean("spread"))
        assertTrue(settings.getBoolean("footnotes"))
        assertEquals("p { color: red; }", settings.getString("css"))
        assertEquals(
            setOf(
                "font", "size", "fg", "bg", "indent", "linePercent", "spacing", "margin", "align",
                "hyphenate", "spread", "footnotes", "css",
            ),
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
    fun lateRejectionRetriesOnceAndPersistentFailureNeedsExplicitRetry() {
        show()
        waitFor("trial opened") { webView?.openScript != null }
        val view = checkNotNull(webView)
        rule.runOnUiThread { view.holdSettings = true }
        runBlocking { preferences.update { it.copy(fontSize = 26) } }
        val retry = rule.onAllNodesWithTag("retry-appearance")
        rule.waitUntil(20_000L) { retry.fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, view.configureScripts.size)
        rule.runOnUiThread { view.settingsResult(-1) }
        waitFor("late rejection is retried") { view.configureScripts.size == 2 }
        rule.runOnUiThread { view.settingsResult(-2) }
        waitFor("two rejections expose retry") { retry.fetchSemanticsNodes().isNotEmpty() }
        assertEquals(2, view.configureScripts.size)
        rule.runOnUiThread { view.holdSettings = false }
        rule.onNodeWithTag("retry-appearance").performClick()
        waitFor("manual retry applied") { view.configureScripts.size == 3 && retry.fetchSemanticsNodes().isEmpty() }
        assertTrue(webView === view)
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
        runBlocking { preferences.update { it.copy(pageFootnotes = false) } }
        waitFor("footnotes configured") {
            webView?.configureScripts?.any { it.contains("\"footnotes\":false") } == true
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
    fun onlyEpubFilesBypassTextConversion() {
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
        assertEquals(0, JSONObject(trialSettingsJson(ReaderPrefs(), "")).getInt("linePercent"))
    }

    @Test
    fun stateParserReadsSelectionHistoryExternalAndSearch() {
        val selection = JSONObject().put("start", "start-cfi").put("end", "end-cfi").put("text", "chosen words")
        val parsed = parseTrialState(
            JSONObject.quote(
                state(
                    selection = selection,
                    canGoBack = true,
                    external = "https://example.org/x",
                    results = listOf("epubcfi(/6/4!/2/2:1)" to "found text"),
                    searching = true,
                ),
            ),
        )!!
        assertEquals(TrialSelection("start-cfi", "end-cfi", "chosen words"), parsed.selection)
        assertTrue(parsed.canGoBack)
        assertEquals("https://example.org/x", parsed.external)
        assertEquals(listOf(TrialSearchResult("epubcfi(/6/4!/2/2:1)", "found text")), parsed.results)
        assertTrue(parsed.searching)
        val empty = parseTrialState(JSONObject.quote(state()))!!
        assertNull(empty.selection)
        assertFalse(empty.canGoBack)
        assertNull(empty.external)
        assertTrue(empty.results.isEmpty())
        assertFalse(empty.searching)
        assertEquals("Visible page text", parseTrialString(JSONObject.quote("Visible page text")))
        assertNull(parseTrialString("null"))
    }

    @Test
    fun safeExternalUrlAllowsOnlyHttpAndHttps() {
        assertEquals("https://example.org/a", safeExternalUrl("https://example.org/a"))
        assertEquals("http://example.org/", safeExternalUrl("http://example.org/"))
        assertNull(safeExternalUrl("javascript:alert(1)"))
        assertNull(safeExternalUrl("file:///etc/passwd"))
        assertNull(safeExternalUrl("intent://scan/#Intent;end"))
        assertNull(safeExternalUrl("https://user:pass@example.org/"))
        assertNull(safeExternalUrl("https://example.org/a b"))
        assertNull(safeExternalUrl(""))
        assertNull(safeExternalUrl(null))
    }

    @Test
    fun bookmarksToggleThroughTheExistingMenuAndLibrary() {
        show()
        waitFor("WebView created") { webView != null }
        waitFor("trial opened") { webView?.openScript != null }
        waitFor("book indexed") { bookId() != null }
        val id = bookId()!!
        setState(state(menu = 1))
        waitFor("menu shown") { rule.onAllNodesWithTag("top-bar").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription(activity.getString(R.string.action_bookmark_add)).performClick()
        waitFor("bookmark saved") { runBlocking { Library.get(activity).bookmarks(id).first().isNotEmpty() } }
        val bookmark = runBlocking { Library.get(activity).bookmarks(id).first().single() }
        assertEquals("epubcfi(/6/4!/2/1:0)", bookmark.xpointer)
        assertEquals("Visible page text", bookmark.text)
        waitFor("bookmark marked") {
            rule.onAllNodesWithContentDescription(activity.getString(R.string.action_bookmark_remove))
                .fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithContentDescription(activity.getString(R.string.action_bookmark_remove)).performClick()
        waitFor("bookmark removed") { runBlocking { Library.get(activity).bookmarks(id).first().isEmpty() } }
    }

    @Test
    fun selectionCreatesQuoteWithBothEndpointsAndQuotesWorkFromContents() {
        show()
        waitFor("WebView created") { webView != null }
        waitFor("trial opened") { webView?.openScript != null }
        waitFor("book indexed") { bookId() != null }
        val id = bookId()!!
        val selected = JSONObject().put("start", "epubcfi(/6/4!/2/1:2)")
            .put("end", "epubcfi(/6/4!/2/1:8)").put("text", "Selected words")
        setState(state(selection = selected))
        waitFor("selection bar") { rule.onAllNodesWithTag("trial-selection-bar").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription(activity.getString(R.string.quote_color, 1)).performClick()
        waitFor("quote saved") { runBlocking { Library.get(activity).quotes(id).first().isNotEmpty() } }
        val quote = runBlocking { Library.get(activity).quotes(id).first().single() }
        assertEquals("epubcfi(/6/4!/2/1:2)", quote.start)
        assertEquals("epubcfi(/6/4!/2/1:8)", quote.end)
        assertEquals("Selected words", quote.text)
        assertEquals(QUOTE_COLORS.first(), quote.color)
        waitFor("selection cleared") { webView?.featureScripts?.any { it.contains("clearSelection") } == true }
        setState(state(menu = 1))
        waitFor("menu shown") { rule.onAllNodesWithTag("top-bar").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription(activity.getString(R.string.action_contents)).performClick()
        waitFor("contents sheet") { rule.onAllNodesWithTag("contents").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(activity.getString(R.string.tab_quotes)).performClick()
        waitFor("quote listed") { rule.onAllNodesWithText("Selected words").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Selected words").performClick()
        waitFor("go to quote start") {
            webView?.goScripts?.any { it.contains("window.trial.go(${JSONObject.quote("epubcfi(/6/4!/2/1:2)")})") } == true
        }
        setState(state(menu = 2))
        waitFor("menu shown again") { rule.onAllNodesWithTag("top-bar").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription(activity.getString(R.string.action_contents)).performClick()
        waitFor("contents sheet again") { rule.onAllNodesWithTag("contents").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(activity.getString(R.string.tab_quotes)).performClick()
        waitFor("quote listed again") { rule.onAllNodesWithText("Selected words").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription(activity.getString(R.string.action_delete)).performClick()
        waitFor("quote removed") { runBlocking { Library.get(activity).quotes(id).first().isEmpty() } }
    }

    @Test
    fun backReturnsThroughTrialFeatureHistory() {
        show()
        waitFor("WebView created") { webView != null }
        waitFor("trial opened") { webView?.openScript != null }
        setState(state(menu = 1, canGoBack = true))
        waitFor("menu shown") { rule.onAllNodesWithTag("top-bar").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription(activity.getString(R.string.action_go_back)).performClick()
        waitFor("feature back called") {
            webView?.featureScripts?.any { it.contains("features.back") } == true
        }
    }

    @Test
    fun searchUsesTrialFeatureAndResultsGoToCfi() {
        show()
        waitFor("WebView created") { webView != null }
        waitFor("trial opened") { webView?.openScript != null }
        setState(state(menu = 1))
        waitFor("menu shown") { rule.onAllNodesWithTag("top-bar").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription(activity.getString(R.string.action_search)).performClick()
        waitFor("search sheet") { rule.onAllNodesWithTag("search-field").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("search-field").performTextInput("needle")
        rule.onNodeWithContentDescription(activity.getString(R.string.action_search)).performClick()
        waitFor("feature search called") {
            webView?.featureScripts?.any { it.contains("features.search(\"needle\")") } == true
        }
        setState(state(menu = 1, results = listOf("epubcfi(/6/4!/2/2:3)" to "needle in text")))
        waitFor("search result shown") { rule.onAllNodesWithText("needle in text").fetchSemanticsNodes().isNotEmpty() }
        val fakePage = activity.getString(R.string.search_page, 1)
        assertTrue(rule.onAllNodesWithText(fakePage).fetchSemanticsNodes().isEmpty())
        rule.onNodeWithText("needle in text").performClick()
        waitFor("go to result") {
            webView?.goScripts?.any { it.contains("window.trial.go(${JSONObject.quote("epubcfi(/6/4!/2/2:3)")})") } == true
        }
        waitFor("search sheet removed after navigation") {
            rule.onAllNodesWithTag("search-field").fetchSemanticsNodes().isEmpty()
        }
        rule.waitForIdle()
    }

    @Test
    fun externalLinksRequireConfirmationAndIgnoreUnsafeSchemes() {
        val opened = Collections.synchronizedList(mutableListOf<String>())
        show(openExternal = { _, url -> opened.add(url) })
        waitFor("WebView created") { webView != null }
        waitFor("trial opened") { webView?.openScript != null }
        setState(state(external = "https://example.org/book?q=1"))
        waitFor("confirmation shown") { rule.onAllNodesWithTag("trial-external-open").fetchSemanticsNodes().isNotEmpty() }
        assertTrue("must wait for confirmation", opened.isEmpty())
        rule.onNodeWithText("https://example.org/book?q=1").assertIsDisplayed()
        rule.onNodeWithTag("trial-external-open").performClick()
        waitFor("opened after confirmation") { opened == listOf("https://example.org/book?q=1") }
        waitFor("external cleared") { webView?.featureScripts?.any { it.contains("clearExternal") } == true }
        setState(state(external = "javascript:alert(1)"))
        waitFor("unsafe cleared") {
            (webView?.featureScripts?.count { it.contains("clearExternal") } ?: 0) >= 2
        }
        assertTrue(rule.onAllNodesWithTag("trial-external-open").fetchSemanticsNodes().isEmpty())
        assertEquals(listOf("https://example.org/book?q=1"), opened)
    }

    @Test
    fun readAloudUsesVisibleTrialTextAndDeviceSpeechOnly() {
        val request = java.util.concurrent.atomic.AtomicReference<SpeechRequest?>(null)
        show(speechStarter = { _, run -> request.set(run) })
        waitFor("WebView created") { webView != null }
        waitFor("trial opened") { webView?.openScript != null }
        webView?.speechText = "Visible page text"
        setState(state(menu = 1))
        waitFor("menu shown") { rule.onAllNodesWithTag("top-bar").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("readAloud").performClick()
        waitFor("speech requested") {
            request.get() != null && webView?.speechTextRequests?.isNotEmpty() == true
        }
        val run = request.get()!!
        assertNull(run.externalTts)
        val span = runBlocking { run.load("0", 2_000) }
        assertEquals("Visible page text", span?.range?.text)
        runBlocking {
            val first = requireNotNull(run.load("0", 8))
            assertEquals("Visible ", first.range.text)
            val next = requireNotNull(first.next)
            assertTrue(run.moveTo(next))
            assertEquals("0", run.previous(next))
            assertEquals("page text", run.load(next, 12)?.range?.text)
            assertNull(run.load("-1", 8))
        }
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
            .put("selection", JSONObject.NULL)
            .put("canGoBack", false)
            .put("external", JSONObject.NULL)
            .put("results", JSONArray())
            .put("searching", false)
            .toString()

        @Volatile
        var speechText: String = "Visible page text"

        @Volatile
        var openScript: String? = null
            private set
        var holdSettings = false
        fun settingsResult(revision: Int) {
            stateJson = JSONObject(stateJson).put("settingsResult", revision).toString()
        }
        val configureScripts: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val goScripts: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val turnScripts: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val featureScripts: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val speechTextRequests: MutableList<String> = Collections.synchronizedList(mutableListOf())

        override fun evaluateJavascript(script: String, resultCallback: ValueCallback<String>?) {
            val answer: String? = when {
                script.startsWith("window.trial.open(") -> {
                    openScript = script
                    null
                }
                script.startsWith("window.trial.configure(") -> {
                    configureScripts.add(script)
                    if (!holdSettings) settingsResult(configureScripts.size)
                    null
                }
                script.contains("speechText") -> {
                    speechTextRequests.add(script)
                    JSONObject.quote(speechText)
                }
                script.contains("window.trial.go(") -> {
                    goScripts.add(script)
                    null
                }
                script.contains("window.trial.features") -> {
                    featureScripts.add(script)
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
