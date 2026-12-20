package org.evsyukov.perigee.reader

import android.content.Context
import android.os.SystemClock
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.MessageDigest
import java.time.LocalDateTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.evsyukov.perigee.BuildConfig
import org.evsyukov.perigee.engine.EngineDocument
import org.evsyukov.perigee.engine.EngineSettings
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Stage 3 offline locator replay on synthetic public EPUB copies.
 *
 * The real crengine document supplies the native xpointers (progress,
 * bookmarks and both endpoints of quotes) and the real packaged foliate-js
 * WebView supplies CFIs. No production library, account or private book is
 * touched; the test-only store keeps originals separate from trial CFIs.
 */
@RunWith(AndroidJUnit4::class)
class TrialLocatorTest {
    @get:Rule
    val rule = ActivityScenarioRule(ComponentActivity::class.java)

    private lateinit var target: Context
    private lateinit var bookA: File
    private lateinit var bookB: File
    private lateinit var bookHash: String

    @Volatile
    private var activity: ComponentActivity? = null
    @Volatile
    private var webView: WebView? = null

    @Before
    fun freshCopies() {
        assumeTrue(BuildConfig.FOLIATE_TRIAL)
        webView = null
        target = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(target.cacheDir, "locators-${System.nanoTime()}").apply { mkdirs() }
        val source = File(dir, "locators.epub")
        buildFixture(source)
        bookA = File(dir, "locators-copy-a.epub").apply { writeBytes(source.readBytes()) }
        bookB = File(dir, "locators-copy-b.epub").apply { writeBytes(source.readBytes()) }
        bookHash = sha256(bookA)
        assertEquals("the two synthetic copies have one identity", bookHash, sha256(bookB))
        TrialArchive.validate(bookA)
        TrialArchive.validate(bookB)
    }

    @Test
    fun nativeAndWebLocatorsRoundTripAcrossReflowAndRollback() {
        openWebView()
        val doc = EngineDocument.open(target, bookA, WIDTH, HEIGHT, EngineSettings(), DENSITY)
        val store = TrialStore()
        val records = mutableListOf<PointRecord>()
        val quotes = mutableListOf<QuoteRecord>()
        try {
            val points = pickPoints(doc)
            assertTrue("need at least four page-top text points, got ${points.size}", points.size >= 4)
            points.take(2).forEachIndexed { index, (xp, text) ->
                val key = "progress:$index"
                store.addOriginal(key, OriginalLocator("progress", xp, null, text))
                val cfi = roundTripPoint(doc, xp, text)
                assertEquals("saved", store.save(key, cfi))
                records.add(PointRecord(key, xp, text, cfi))
            }
            points.drop(2).take(2).forEachIndexed { index, (xp, text) ->
                val key = "bookmark:$index"
                store.addOriginal(key, OriginalLocator("bookmark", xp, null, text))
                val cfi = roundTripPoint(doc, xp, text)
                assertEquals("saved", store.save(key, cfi))
                records.add(PointRecord(key, xp, text, cfi))
            }
            assertEquals("four point locators round-trip", 4, records.size)

            val multiHits = doc.search(MULTI_QUOTE, caseInsensitive = false, maxHits = 10)
            assertEquals("one multi-node quote in the fixture", 1, multiHits.size)
            val multi = multiHits.single().range
            assertEquals(MULTI_QUOTE, multi.text)
            val multiKey = "quote:multi"
            store.addOriginal(multiKey, OriginalLocator("quote", multi.start, multi.end, multi.text))
            val multiCfi = roundTripQuote(doc, multi.start, multi.end, multi.text)
            assertEquals("saved", store.save(multiKey, multiCfi))
            quotes.add(QuoteRecord(multiKey, multi.start, multi.end, multi.text, multiCfi))

            val singleHits = doc.search(SINGLE_QUOTE, caseInsensitive = false, maxHits = 10)
            assertEquals("one single-node quote in the fixture", 1, singleHits.size)
            val single = singleHits.single().range
            assertEquals(SINGLE_QUOTE, single.text)
            val singleKey = "quote:single"
            store.addOriginal(singleKey, OriginalLocator("quote", single.start, single.end, single.text))
            val singleCfi = roundTripQuote(doc, single.start, single.end, single.text)
            assertEquals("saved", store.save(singleKey, singleCfi))
            quotes.add(QuoteRecord(singleKey, single.start, single.end, single.text, singleCfi))
            assertEquals("two quote ranges round-trip", 2, quotes.size)

            // A CFI the web reader produces for its visible page maps to
            // native xpointers and back to the same text.
            val opened = waitForState("trial ready") { it.ready && !it.cfi.isNullOrBlank() }
            val webDetail = loc("cfiToDetails", opened.cfi!!)
            assertOk(webDetail, "web progress CFI resolves")
            assertTrue("visible range has text", webDetail.getString("text").isNotEmpty())
            val webBack = loc(
                "xpointerRangeToCfi",
                webDetail.getString("start"),
                webDetail.getString("end"),
            )
            assertOk(webBack, "web progress range maps back")
            assertEquals(webDetail.getString("text"), webBack.getString("text"))
            assertTrue("web next returns true", awaitValue("window.trial.next()") == true)
            val nextState = waitForState("next page") { it.ready && it.cfi != opened.cfi }
            val nextDetail = loc("cfiToDetails", nextState.cfi!!)
            assertOk(nextDetail, "next page CFI resolves")

            // Reflow both engines; mapping is structural and exact text stays.
            val initialPages = doc.pageCount
            assertTrue("initial native pagination has multiple pages", initialPages > 1)
            doc.apply(EngineSettings(fontSize = 40, marginHorizontal = 36), WIDTH, HEIGHT)
            val enlargedPages = doc.pageCount
            assertTrue(
                "enlarged native layout repaginates ($initialPages -> $enlargedPages)",
                enlargedPages > initialPages,
            )
            verifyPointAfterReflow(doc, records)
            verifyQuoteAfterReflow(doc, quotes)
            assertTrue(
                "web configure returns true",
                awaitValue(
                    "window.trial.configure({size:26, margin:32, indent:0.5, line:1.8, spread:true})",
                ) == true,
            )
            doc.apply(EngineSettings(), WIDTH, HEIGHT)
            assertEquals("restored native pagination", initialPages, doc.pageCount)
            assertTrue(
                "web configure back returns true",
                awaitValue("window.trial.configure({size:19, margin:18, indent:1.2, line:1.5, spread:false})") == true,
            )
            verifyPointAfterReflow(doc, records)
            verifyQuoteAfterReflow(doc, quotes)

            val originalsBeforeFailure = LinkedHashMap(store.originals)
            assertEquals("unresolved", store.save("progress:missing", "epubcfi(/6/2!/4/2/1:0)"))
            assertEquals("conflict", store.save("progress:0", records[1].cfi))
            assertEquals(records[0].cfi, store.trials["progress:0"])
            assertEquals(originalsBeforeFailure, store.originals)
            assertWebRestrictions()

            // Rollback drops only trial CFIs; original xpointers on the second
            // byte-identical copy still resolve to the same exact text.
            store.rollback()
            assertTrue(store.trials.isEmpty())
            assertEquals(originalsBeforeFailure, store.originals)
        } finally {
            doc.close()
        }

        val rollbackDoc = EngineDocument.open(target, bookB, WIDTH, HEIGHT, EngineSettings(), DENSITY)
        try {
            for (record in records) {
                assertTrue("engine resolves original ${record.key}", rollbackDoc.goToXPointer(record.xpointer))
                assertEquals(record.text, textSlice(rollbackDoc, record.xpointer, record.text.length))
                assertNotNull("original page exists", rollbackDoc.pageOf(record.xpointer))
            }
            for (quote in quotes) {
                assertTrue("engine resolves quote start ${quote.key}", rollbackDoc.goToXPointer(quote.start))
                assertTrue("engine resolves quote end ${quote.key}", rollbackDoc.goToXPointer(quote.end))
                assertEquals(quote.text, rollbackDoc.textBetween(quote.start, quote.end))
            }
        } finally {
            rollbackDoc.close()
        }
        assertEquals("copy A bytes unchanged", bookHash, sha256(bookA))
        assertEquals("copy B bytes unchanged", bookHash, sha256(bookB))
    }

    @Test
    fun conflictsAndUnresolvedMappingsPreserveOriginals() {
        openWebView()
        val doc = EngineDocument.open(target, bookA, WIDTH, HEIGHT, EngineSettings(), DENSITY)
        try {
            val points = pickPoints(doc)
            assertTrue("need two point positions, got ${points.size}", points.size >= 2)
            val (firstXp, firstText) = points[0]
            val (secondXp, _) = points[1]
            val store = TrialStore()
            store.addOriginal("bookmark:1", OriginalLocator("bookmark", firstXp, null, firstText))
            val mapped = loc("xpointerToCfi", firstXp)
            assertOk(mapped, "first bookmark maps")
            val cfi = mapped.getString("cfi")
            val second = loc("xpointerToCfi", secondXp)
            assertOk(second, "second point maps")
            assertTrue("different points have different CFIs", cfi != second.getString("cfi"))
            assertEquals("saved", store.save("bookmark:1", cfi))
            val originalsBefore = LinkedHashMap(store.originals)

            assertEquals("conflict", store.save("bookmark:1", second.getString("cfi")))
            assertEquals("first mapping is kept", cfi, store.trials["bookmark:1"])
            assertEquals(originalsBefore, store.originals)

            val badSyntaxXPointers = listOf(
                "/body[2]/DocFragment[1]/body[1]/div[1]/p[1]/text()[1].0",
                "/body[1]/DocFragment[1]/body[2]/div[1]/p[1]/text()[1].0",
                "/body[1]/DocFragment[0]/body[1]/div[1]/p[1]/text()[1].0",
                "/body[1]/DocFragment[1]/body[1]/div[0]/p[1]/text()[1].0",
                "/body[1]/DocFragment[1]/body[1]/div[1]/p[0]/text()[1].0",
                "/body[1]/DocFragment[1]/body[1]/div[1]/p[1]/text()[0].0",
                "/body[1]/DocFragment[1]/body[1]/div[1]/p[1].0",
            )
            badSyntaxXPointers.forEachIndexed { index, bad ->
                val result = loc("xpointerToCfi", bad)
                assertFalse("bad xpointer $index is unresolved: $result", result.optBoolean("ok"))
                assertTrue("bad xpointer $index names a reason", result.optString("error").isNotBlank())
                val canonicalBad = loc("canonicalXPointer", bad)
                assertFalse("bad xpointer $index is not canonicalized: $canonicalBad", canonicalBad.optBoolean("ok"))
                assertEquals(
                    "unresolved",
                    store.unresolved("bookmark:bad-syntax-$index", result.optString("error")),
                )
            }
            val badXPointers = listOf(
                "/body[1]/DocFragment[99]/body[1]/div[1]/p[1]/text()[1].0",
                "/body[1]/DocFragment[1]/body[1]/div[1]/p[99]/text()[1].0",
                "/body[1]/DocFragment[1]/body[1]/div[1]/p[1]/text()[99].0",
                "/body[1]/DocFragment[1]/body[1]/div[1]/p[1]/text()[1].9999",
                "not-an-xpointer",
            )
            badXPointers.forEachIndexed { index, bad ->
                val result = loc("xpointerToCfi", bad)
                assertFalse("bad xpointer $index is unresolved: $result", result.optBoolean("ok"))
                assertTrue("bad xpointer $index names a reason", result.optString("error").isNotBlank())
                assertEquals(
                    "unresolved",
                    store.unresolved("bookmark:bad-$index", result.optString("error")),
                )
            }
            val badCfis = listOf(
                "epubcfi(/6/99!/4/2/1:0)",
                "epubcfi(bad)",
                "epubcfi(/6/4!/4/2/999:0)",
            )
            badCfis.forEachIndexed { index, bad ->
                val result = loc("cfiToDetails", bad)
                assertFalse("bad CFI $index is unresolved: $result", result.optBoolean("ok"))
                assertTrue("bad CFI $index names a reason", result.optString("error").isNotBlank())
                assertEquals(
                    "unresolved",
                    store.unresolved("quote:bad-$index", result.optString("error")),
                )
            }

            val repeatedHits = doc.search(REPEATED, caseInsensitive = false, maxHits = 10)
            assertEquals("both repeated passages are present", 2, repeatedHits.size)
            val duplicate = loc("uniqueTextCfi", REPEATED)
            assertFalse("text-only duplicate is refused: $duplicate", duplicate.optBoolean("ok"))
            assertEquals("ambiguous text", duplicate.optString("error"))
            assertEquals(2, duplicate.optInt("matches"))
            assertEquals("unresolved", store.unresolved("bookmark:duplicate", "ambiguous text"))
            val repeatedA = loc(
                "xpointerToCfi",
                "/body[1]/DocFragment[1]/body[1]/div[1]/p[2]/text()[1].0",
            )
            val repeatedB = loc(
                "xpointerToCfi",
                "/body[1]/DocFragment[2]/body[1]/div[1]/p[1]/text()[1].0",
            )
            assertOk(repeatedA, "first repeated passage maps structurally")
            assertOk(repeatedB, "second repeated passage maps structurally")
            assertTrue("the structural mappings are distinct", repeatedA.getString("cfi") != repeatedB.getString("cfi"))

            assertEquals("first mapping survives failures", cfi, store.trials["bookmark:1"])
            assertEquals("originals are preserved", originalsBefore, store.originals)
            assertEquals("no unresolved trial locator was stored", 1, store.trials.size)
            store.rollback()
            assertTrue("rollback drops trial locators", store.trials.isEmpty())
            assertEquals("rollback keeps originals", originalsBefore, store.originals)
        } finally {
            doc.close()
        }
        assertEquals("copy A bytes unchanged", bookHash, sha256(bookA))
        assertEquals("copy B bytes unchanged", bookHash, sha256(bookB))
    }

    // ---------------------------------------------------------------- verification

    private fun verifyPointAfterReflow(doc: EngineDocument, records: List<PointRecord>) {
        for (record in records) {
            val detail = loc("cfiToDetails", record.cfi)
            assertOk(detail, "reflowed ${record.key} CFI")
            assertTrue("reflowed ${record.key} stays collapsed", detail.getBoolean("collapsed"))
            assertEquals(canonical(record.xpointer), canonical(detail.getString("start")))
            assertEquals(canonical(record.xpointer), canonical(detail.getString("end")))
            val dom = loc("textAtXPointer", detail.getString("start"), record.text.length)
            assertOk(dom, "reflowed ${record.key} DOM text")
            assertEquals(record.text, dom.getString("text"))
            val again = loc("xpointerToCfi", record.xpointer)
            assertOk(again, "reflowed ${record.key} xpointer maps again")
            assertEquals("CFI identity is structural", record.cfi, again.getString("cfi"))
            assertTrue("engine resolves original ${record.key}", doc.goToXPointer(record.xpointer))
            assertTrue("engine resolves round-trip ${record.key}", doc.goToXPointer(detail.getString("start")))
            assertEquals(record.text, textSlice(doc, record.xpointer, record.text.length))
            assertEquals(record.text, textSlice(doc, detail.getString("start"), record.text.length))
        }
    }

    private fun verifyQuoteAfterReflow(doc: EngineDocument, quotes: List<QuoteRecord>) {
        for (quote in quotes) {
            val detail = loc("cfiRangeToXPointers", quote.cfi)
            assertOk(detail, "reflowed ${quote.key} CFI")
            assertFalse("reflowed ${quote.key} stays a range", detail.getBoolean("collapsed"))
            assertEquals(quote.text, detail.getString("text"))
            assertEquals(canonical(quote.start), canonical(detail.getString("start")))
            assertEquals(canonical(quote.end), canonical(detail.getString("end")))
            val again = loc("xpointerRangeToCfi", quote.start, quote.end)
            assertOk(again, "reflowed ${quote.key} endpoints map again")
            assertEquals(quote.text, again.getString("text"))
            assertEquals("range CFI identity is structural", quote.cfi, again.getString("cfi"))
            assertTrue("engine resolves quote start ${quote.key}", doc.goToXPointer(quote.start))
            assertTrue("engine resolves quote end ${quote.key}", doc.goToXPointer(quote.end))
            assertEquals(quote.text, doc.textBetween(quote.start, quote.end))
            assertEquals(
                "round-trip endpoints select the same words",
                quote.text,
                doc.textBetween(detail.getString("start"), detail.getString("end")),
            )
        }
    }

    private fun roundTripPoint(doc: EngineDocument, xp: String, expected: String): String {
        assertTrue("engine resolves original $xp", doc.goToXPointer(xp))
        assertEquals(expected, textSlice(doc, xp, expected.length))
        val mapped = loc("xpointerToCfi", xp)
        assertOk(mapped, "xpointer maps: $xp")
        val cfi = mapped.getString("cfi")
        assertTrue("mapped CFI: $cfi", cfi.startsWith("epubcfi("))
        assertEquals(canonical(xp), canonical(mapped.getString("point")))
        val detail = loc("cfiToDetails", cfi)
        assertOk(detail, "CFI resolves: $cfi")
        assertTrue("point CFI collapses", detail.getBoolean("collapsed"))
        assertEquals(canonical(xp), canonical(detail.getString("start")))
        assertEquals(canonical(xp), canonical(detail.getString("end")))
        val dom = loc("textAtXPointer", detail.getString("start"), expected.length)
        assertOk(dom, "DOM text at round-trip point")
        assertEquals(expected, dom.getString("text"))
        assertTrue("engine resolves round-trip point", doc.goToXPointer(detail.getString("start")))
        assertEquals(expected, textSlice(doc, detail.getString("start"), expected.length))
        return cfi
    }

    private fun roundTripQuote(
        doc: EngineDocument,
        startXp: String,
        endXp: String,
        expected: String,
    ): String {
        assertTrue("engine resolves quote start", doc.goToXPointer(startXp))
        assertTrue("engine resolves quote end", doc.goToXPointer(endXp))
        assertEquals("engine selects quote text", expected, doc.textBetween(startXp, endXp))
        val mapped = loc("xpointerRangeToCfi", startXp, endXp)
        assertOk(mapped, "quote endpoints map")
        assertEquals(expected, mapped.getString("text"))
        val cfi = mapped.getString("cfi")
        val detail = loc("cfiRangeToXPointers", cfi)
        assertOk(detail, "quote CFI resolves: $cfi")
        assertFalse("quote CFI stays a range", detail.getBoolean("collapsed"))
        assertEquals(expected, detail.getString("text"))
        val backStart = detail.getString("start")
        val backEnd = detail.getString("end")
        assertEquals(canonical(startXp), canonical(backStart))
        assertEquals(canonical(endXp), canonical(backEnd))
        assertTrue("engine resolves round-trip quote start", doc.goToXPointer(backStart))
        assertTrue("engine resolves round-trip quote end", doc.goToXPointer(backEnd))
        assertEquals("round-trip endpoints select the same words", expected, doc.textBetween(backStart, backEnd))
        return cfi
    }

    private fun pickPoints(doc: EngineDocument): List<Pair<String, String>> {
        val result = mutableListOf<Pair<String, String>>()
        fun tryPage(page: Int) {
            if (page !in 0 until doc.pageCount) return
            doc.goToPage(page)
            val xp = doc.xpointer()
            if (!TEXT_POINTER.matches(xp)) return
            val slice = runCatching { textSlice(doc, xp) }.getOrNull() ?: return
            if (slice.length >= 4 && result.none { it.first == xp }) result.add(xp to slice)
        }
        listOf(1, 2, 3, doc.pageCount / 2, doc.pageCount - 2).forEach(::tryPage)
        var page = 0
        while (result.size < 4 && page < doc.pageCount) {
            tryPage(page)
            page++
        }
        return result
    }

    private fun textSlice(doc: EngineDocument, xp: String, max: Int = 24): String {
        val match = TEXT_POINTER.matchEntire(xp) ?: error("not a text xpointer: $xp")
        val node = match.groupValues[1]
        val offset = match.groupValues[2].toInt()
        for (length in listOf(max, 16, 12, 8, 4, 2, 1).distinct().filter { it > 0 }) {
            val end = "$node.${offset + length}"
            val text = doc.textBetween(xp, end)
            if (text != null && text.length == length && text.isNotBlank()) return text
        }
        error("no text slice at $xp")
    }

    // ---------------------------------------------------------------- WebView and JS

    private fun openWebView() {
        rule.scenario.onActivity { act ->
            activity = act
            val view = trialWebView(act, bookA, emptyMap())
            act.setContentView(view)
            webView = view
        }
        assertWebRestrictions()
        val settings = JSONObject()
            .put("font", "")
            .put("size", 18)
            .put("fg", "#222222")
            .put("bg", "#ffffff")
            .put("indent", 1.2)
            .put("line", 1.5)
            .put("spacing", 0.2)
            .put("margin", 16)
            .put("align", "justify")
            .put("hyphenate", true)
            .put("spread", false)
            .put("footnotes", false)
            .put("css", "")
            .toString()
        val deadline = SystemClock.elapsedRealtime() + 20_000L
        var apiReady = false
        while (SystemClock.elapsedRealtime() < deadline) {
            if (evaluateBoolean("typeof window.trial === 'object' && typeof window.trial.open === 'function'") == true) {
                apiReady = true
                break
            }
            Thread.sleep(50)
        }
        assertTrue("trial API exists", apiReady)
        evaluateRaw("window.trial.open($settings, null);")
        waitForState("trial opens") { it.ready && !it.cfi.isNullOrBlank() }
        assertEquals("installed", evaluateString("(function(){ $LOCATOR_JS; return 'installed'; })()"))
    }

    private fun assertWebRestrictions() {
        var blockNetwork = false
        var allowFile = true
        var allowContent = true
        rule.scenario.onActivity { _ ->
            val settings = checkNotNull(webView) { "trial WebView is not ready" }.settings
            blockNetwork = settings.blockNetworkLoads
            allowFile = settings.allowFileAccess
            allowContent = settings.allowContentAccess
        }
        assertTrue("trial WebView blocks network loads", blockNetwork)
        assertFalse("trial WebView has no file access", allowFile)
        assertFalse("trial WebView has no content access", allowContent)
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
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        var last: TrialPageState? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            val state = readState()
            if (state != null) {
                last = state
                if (state.error == null && accept(state)) return state
            }
            Thread.sleep(50)
        }
        throw AssertionError("$what; last state: $last")
    }

    private fun evaluateRaw(script: String, timeoutMillis: Long = 15_000L): String? {
        val latch = CountDownLatch(1)
        val result = AtomicReference<String?>()
        val host = checkNotNull(activity) { "activity is not ready" }
        host.runOnUiThread {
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
            throw AssertionError("WebView did not answer in ${timeoutMillis}ms: ${script.take(120)}")
        }
        return result.get()
    }

    private fun decode(raw: String?): Any? {
        if (raw.isNullOrBlank() || raw == "null" || raw == "undefined") return null
        return runCatching { JSONTokener(raw).nextValue() }.getOrNull()
    }

    private fun evaluateString(script: String, timeoutMillis: Long = 15_000L): String? =
        decode(evaluateRaw(script, timeoutMillis)) as? String

    private fun evaluateBoolean(script: String, timeoutMillis: Long = 15_000L): Boolean? =
        decode(evaluateRaw(script, timeoutMillis)) as? Boolean

    private fun awaitValue(expression: String, timeoutMillis: Long = 25_000L): Any? {
        val bootstrap = """
            (function () {
              window.__locAwait = false;
              window.__locValue = null;
              try {
                Promise.resolve($expression).then(function (value) {
                  window.__locValue = JSON.stringify(value);
                  window.__locAwait = true;
                }).catch(function (error) {
                  window.__locValue = JSON.stringify({ ok: false, error: String(error) });
                  window.__locAwait = true;
                });
              } catch (error) {
                window.__locValue = JSON.stringify({ ok: false, error: String(error) });
                window.__locAwait = true;
              }
              return 'started';
            })()
        """.trimIndent()
        assertEquals("started", evaluateString(bootstrap))
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        var done = false
        while (SystemClock.elapsedRealtime() < deadline) {
            if (decode(evaluateRaw("window.__locAwait === true")) == true) {
                done = true
                break
            }
            Thread.sleep(25)
        }
        assertTrue("timed out waiting for async JS: ${expression.take(120)}", done)
        val payload = evaluateString("window.__locValue")
            ?: throw AssertionError("no async value for ${expression.take(120)}")
        return decode(payload)
    }

    private fun loc(name: String, vararg args: Any?): JSONObject {
        val jsArgs = args.joinToString(",") { arg ->
            when (arg) {
                null -> "null"
                is String -> JSONObject.quote(arg)
                is Number, is Boolean -> arg.toString()
                else -> JSONObject.quote(arg.toString())
            }
        }
        val value = awaitValue("window.__loc.$name($jsArgs)")
        return value as? JSONObject ?: throw AssertionError("expected object from $name, got $value")
    }

    private fun canonical(xp: String): String {
        val result = loc("canonicalXPointer", xp)
        assertOk(result, "canonical xpointer: $xp")
        return result.getString("xpointer")
    }

    private fun assertOk(result: JSONObject, what: String) {
        assertTrue("$what: $result", result.optBoolean("ok"))
    }

    // ---------------------------------------------------------------- synthetic book and store

    private fun buildFixture(file: File) {
        ZipOutputStream(file.outputStream()).use { zip ->
            val mimetype = "application/epub+zip".toByteArray(Charsets.UTF_8)
            zip.putNextEntry(
                ZipEntry("mimetype").apply {
                    method = ZipEntry.STORED
                    size = mimetype.size.toLong()
                    compressedSize = size
                    crc = CRC32().apply { update(mimetype) }.value
                    setTimeLocal(ZIP_DATE)
                },
            )
            zip.write(mimetype)
            zip.closeEntry()

            fun entry(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name).apply { setTimeLocal(ZIP_DATE) })
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }

            entry(
                "META-INF/container.xml",
                """<?xml version="1.0"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""",
            )
            val items = (1..3).joinToString("\n") {
                """<item id="c$it" href="c$it.xhtml" media-type="application/xhtml+xml"/>"""
            }
            val spine = (1..3).joinToString("\n") { """<itemref idref="c$it"/>""" }
            entry(
                "OEBPS/content.opf",
                """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="2.0" unique-identifier="id">
<metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Locator Replay</dc:title><dc:creator>Perigee Test</dc:creator><dc:language>en</dc:language><dc:identifier id="id">perigee-locator-replay</dc:identifier></metadata>
<manifest>
$items
</manifest>
<spine>
$spine
</spine></package>""",
            )
            for (chapter in 1..3) {
                val name = listOf("One", "Two", "Three")[chapter - 1]
                val lead = when (chapter) {
                    1 -> """<p id="first">First paragraph has <em>emphasized words</em> and a <span class="mark">marked phrase</span> plus tail text for quotes.</p>
<p id="repeat-a">$REPEATED</p>"""
                    2 -> """<p id="repeat-b">$REPEATED</p>
<p id="bold">Second chapter opens with a distinct passage and <b>bold words</b> inside.</p>"""
                    else -> ""
                }
                val filler = (1..20).joinToString("\n") { paragraph(chapter, it) }
                val tail = if (chapter == 3) "\n<p id=\"last\">Final paragraph closes the replay book.</p>" else ""
                val parts = listOfNotNull(
                    """<h1 id="ch$chapter">Chapter $name</h1>""",
                    lead.takeIf { it.isNotEmpty() },
                    filler + tail,
                ).joinToString("\n")
                entry(
                    "OEBPS/c$chapter.xhtml",
                    """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Chapter $chapter</title></head><body><div class="chapter">
$parts
</div></body></html>""",
                )
            }
        }
    }

    private fun paragraph(chapter: Int, number: Int): String =
        "<p>Chapter $chapter, paragraph $number. " + SENTENCE.repeat(2) + "</p>"

    private fun sha256(file: File): String =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") {
            "%02x".format(it)
        }

    private data class OriginalLocator(
        val kind: String,
        val start: String,
        val end: String?,
        val text: String?,
    )

    private data class PointRecord(
        val key: String,
        val xpointer: String,
        val text: String,
        val cfi: String,
    )

    private data class QuoteRecord(
        val key: String,
        val start: String,
        val end: String,
        val text: String,
        val cfi: String,
    )

    /** Test-only separation of originals from trial locators, with conflict audit. */
    private class TrialStore {
        val originals = LinkedHashMap<String, OriginalLocator>()
        val trials = LinkedHashMap<String, String>()
        val audit = mutableListOf<String>()

        fun addOriginal(key: String, locator: OriginalLocator) {
            check(key !in originals) { "duplicate original key $key" }
            originals[key] = locator
        }

        fun save(key: String, cfi: String): String {
            if (key !in originals) {
                audit.add("unresolved:$key")
                return "unresolved"
            }
            val existing = trials[key]
            if (existing != null && existing != cfi) {
                audit.add("conflict:$key")
                return "conflict"
            }
            if (existing == null) {
                trials[key] = cfi
                audit.add("saved:$key")
            }
            return "saved"
        }

        fun unresolved(key: String, reason: String): String {
            audit.add("unresolved:$key:$reason")
            return "unresolved"
        }

        fun rollback() {
            trials.clear()
            audit.add("rollback")
        }
    }

    private companion object {
        const val WIDTH = 720
        const val HEIGHT = 1280
        const val DENSITY = 320
        const val SENTENCE =
            "The quick brown fox jumps over the lazy dog while the engine lays out this line. "
        const val MULTI_QUOTE = "emphasized words and a marked phrase"
        const val SINGLE_QUOTE = "marked phrase"
        const val REPEATED = "Repeated passage appears in two chapters."
        val ZIP_DATE: LocalDateTime = LocalDateTime.of(2026, 1, 1, 0, 0, 0)
        val TEXT_POINTER = Regex("""^(.*/text\(\)(?:\[\d+])?)\.(\d+)$""")
    }
}

// Embedded reference copy of the desktop replay helper. It uses no template
// literals, so the same script runs in the packaged Android WebView and in
// docs/research/integrated-foliate/locators/replay.py.
private val LOCATOR_JS = """
window.__loc = {
  parseXPointer: function (xp) {
    if (typeof xp !== 'string') return { ok: false, error: 'not a string' };
    var s = xp.trim();
    var prefix = /^\/body(?:\[(\d+)\])?\/DocFragment(?:\[(\d+)\])?\/body(?:\[(\d+)\])?/.exec(s);
    if (!prefix) return { ok: false, error: 'unsupported xpointer prefix' };
    if (prefix[1] !== undefined && prefix[1] !== '1') {
      return { ok: false, error: 'unsupported outer body index ' + prefix[1] };
    }
    if (prefix[3] !== undefined && prefix[3] !== '1') {
      return { ok: false, error: 'unsupported inner body index ' + prefix[3] };
    }
    var fragmentRaw = prefix[2] || '1';
    var section = Number(fragmentRaw) - 1;
    if (fragmentRaw.charAt(0) === '0' || !Number.isSafeInteger(section + 1) || section < 0) {
      return { ok: false, error: 'unsupported DocFragment index ' + fragmentRaw };
    }
    var rest = s.slice(prefix[0].length);
    var steps = [];
    var textIndex = 0, offset = 0, hasText = false, hasOffset = false;
    var tm = /\/text\(\)(?:\[(\d+)\])?(?:\.(\d+))?${'$'}/.exec(rest);
    if (tm) {
      rest = rest.slice(0, tm.index);
      var textRaw = tm[1] || '1';
      textIndex = Number(textRaw);
      if (textRaw.charAt(0) === '0' || !Number.isSafeInteger(textIndex) || textIndex < 1) {
        return { ok: false, error: 'unsupported text index ' + textRaw };
      }
      hasText = true;
      if (tm[2] !== undefined) {
        offset = Number(tm[2]);
        if (!Number.isSafeInteger(offset) || String(offset) !== tm[2]) {
          return { ok: false, error: 'unsupported text offset ' + tm[2] };
        }
        hasOffset = true;
      }
    }
    if (rest.indexOf('.') !== -1) {
      return { ok: false, error: 'unsupported element offset in ' + rest.slice(0, 24) };
    }
    while (rest.length) {
      var m = /^\/([A-Za-z0-9_:\-]+)(?:\[(\d+)\])?/.exec(rest);
      if (!m) return { ok: false, error: 'bad step: ' + rest.slice(0, 20) };
      var indexRaw = m[2] || '1';
      var index = Number(indexRaw);
      if (indexRaw.charAt(0) === '0' || !Number.isSafeInteger(index) || index < 1) {
        return { ok: false, error: 'unsupported element index ' + indexRaw + ' on ' + m[1] };
      }
      if (m[1].toLowerCase() === 'body' && index !== 1) {
        return { ok: false, error: 'unsupported inner body index ' + indexRaw };
      }
      steps.push({ tag: m[1].toLowerCase(), index: index });
      rest = rest.slice(m[0].length);
    }
    return { ok: true, section: section, steps: steps, hasText: hasText,
             textIndex: textIndex, hasOffset: hasOffset, offset: offset };
  },
  formatXPointer: function (parsed) {
    var out = '/body[1]/DocFragment[' + (parsed.section + 1) + ']/body[1]';
    for (var i = 0; i < parsed.steps.length; i++) {
      var step = parsed.steps[i];
      out += '/' + step.tag + '[' + step.index + ']';
    }
    if (parsed.hasText) {
      out += '/text()[' + parsed.textIndex + ']';
      if (parsed.hasOffset) out += '.' + parsed.offset;
    }
    return out;
  },
  canonicalXPointer: function (xp) {
    var parsed = this.parseXPointer(xp);
    if (!parsed.ok) return { ok: false, error: parsed.error };
    return { ok: true, xpointer: this.formatXPointer(parsed) };
  },
  elementBySteps: function (root, steps) {
    var el = root.body;
    if (!el) return { ok: false, error: 'no body' };
    for (var i = 0; i < steps.length; i++) {
      var step = steps[i];
      var kids = Array.from(el.children).filter(function (x) {
        return x.localName.toLowerCase() === step.tag;
      });
      if (step.index < 1 || step.index > kids.length) {
        return { ok: false, error: 'missing element ' + step.tag + '[' + step.index + ']' };
      }
      el = kids[step.index - 1];
    }
    return { ok: true, el: el };
  },
  pointFromXPointer: function (doc, parsed) {
    var found = this.elementBySteps(doc, parsed.steps);
    if (!found.ok) return found;
    if (!parsed.hasText) return { ok: true, container: found.el, offset: 0, isElement: true };
    var texts = Array.from(found.el.childNodes).filter(function (n) {
      return n.nodeType === 3 || n.nodeType === 4;
    });
    if (parsed.textIndex < 1 || parsed.textIndex > texts.length) {
      return { ok: false, error: 'missing text node ' + parsed.textIndex + ' of ' + texts.length };
    }
    var node = texts[parsed.textIndex - 1];
    if (parsed.offset < 0 || parsed.offset > node.data.length) {
      return { ok: false, error: 'offset out of range' };
    }
    return { ok: true, container: node, offset: parsed.offset, isElement: false };
  },
  elementPath: function (el) {
    var steps = [];
    var cur = el;
    while (cur && cur.nodeType === 1 && cur.localName.toLowerCase() !== 'body') {
      if (!cur.parentElement) return { ok: false, error: 'no parent' };
      var tag = cur.localName.toLowerCase();
      var same = Array.from(cur.parentElement.children).filter(function (x) {
        return x.localName.toLowerCase() === tag;
      });
      steps.unshift(tag + '[' + (same.indexOf(cur) + 1) + ']');
      cur = cur.parentElement;
    }
    if (!cur || cur.localName.toLowerCase() !== 'body') return { ok: false, error: 'not in body' };
    return { ok: true, path: steps.map(function (s) { return '/' + s; }).join('') };
  },
  xpointerFromPoint: function (node, offset, section) {
    if (node.nodeType === 3 || node.nodeType === 4) {
      var parent = node.parentNode;
      var texts = Array.from(parent.childNodes).filter(function (n) {
        return n.nodeType === 3 || n.nodeType === 4;
      });
      var ti = texts.indexOf(node);
      if (ti < 0) return { ok: false, error: 'text node not found' };
      var p = this.elementPath(parent);
      if (!p.ok) return p;
      return { ok: true, xpointer: '/body[1]/DocFragment[' + (section + 1) +
        ']/body[1]' + p.path + '/text()[' + (ti + 1) + '].' + offset };
    }
    if (node.nodeType === 1) {
      if (node.localName.toLowerCase() === 'body') {
        return { ok: true, xpointer: '/body[1]/DocFragment[' + (section + 1) + ']/body[1]' };
      }
      var e = this.elementPath(node);
      if (!e.ok) return e;
      return { ok: true, xpointer: '/body[1]/DocFragment[' + (section + 1) +
        ']/body[1]' + e.path };
    }
    return { ok: false, error: 'unsupported node type' };
  },
  sectionDoc: function (index) {
    var view = document.querySelector('foliate-view');
    if (!view || !view.book) return Promise.resolve({ ok: false, error: 'no book' });
    var sections = view.book.sections;
    if (!Number.isInteger(index) || index < 0 || index >= sections.length) {
      return Promise.resolve({ ok: false, error: 'section out of range' });
    }
    var section = sections[index];
    if (!section || typeof section.createDocument !== 'function') {
      return Promise.resolve({ ok: false, error: 'no section document' });
    }
    return section.createDocument().then(function (doc) {
      return { ok: true, doc: doc, view: view };
    });
  },
  xpointerToCfi: function (xp) {
    var self = this;
    var parsed = self.parseXPointer(xp);
    if (!parsed.ok) return Promise.resolve(parsed);
    return self.sectionDoc(parsed.section).then(function (loaded) {
      if (!loaded.ok) return loaded;
      var point = self.pointFromXPointer(loaded.doc, parsed);
      if (!point.ok) return point;
      var range = loaded.doc.createRange();
      range.setStart(point.container, point.offset);
      range.collapse(true);
      var cfi = loaded.view.getCFI(parsed.section, range);
      var back = self.xpointerFromPoint(point.container, point.offset, parsed.section);
      return { ok: true, cfi: cfi, point: back.ok ? back.xpointer : null,
               section: parsed.section, error: back.ok ? null : back.error };
    });
  },
  cfiToDetails: function (cfi) {
    var self = this;
    var view = document.querySelector('foliate-view');
    if (!view || !view.book) return Promise.resolve({ ok: false, error: 'no book' });
    var resolved;
    try { resolved = view.resolveCFI(cfi); }
    catch (e) { return Promise.resolve({ ok: false, error: String(e) }); }
    if (!resolved || !Number.isInteger(resolved.index)) {
      return Promise.resolve({ ok: false, error: 'unresolved CFI' });
    }
    return self.sectionDoc(resolved.index).then(function (loaded) {
      if (!loaded.ok) return loaded;
      var range;
      try { range = resolved.anchor(loaded.doc); }
      catch (e) { return { ok: false, error: String(e) }; }
      if (!range || typeof range.startContainer === 'undefined' ||
          typeof range.endContainer === 'undefined') {
        return { ok: false, error: 'anchor is not a range' };
      }
      var start = self.xpointerFromPoint(range.startContainer, range.startOffset, resolved.index);
      var end = self.xpointerFromPoint(range.endContainer, range.endOffset, resolved.index);
      if (!start.ok) return { ok: false, error: 'start: ' + start.error };
      if (!end.ok) return { ok: false, error: 'end: ' + end.error };
      return { ok: true, index: resolved.index, start: start.xpointer, end: end.xpointer,
               collapsed: range.collapsed, text: range.toString() };
    });
  },
  cfiRangeToXPointers: function (cfi) {
    return this.cfiToDetails(cfi);
  },
  xpointerRangeToCfi: function (startXp, endXp) {
    var self = this;
    var ps = self.parseXPointer(startXp), pe = self.parseXPointer(endXp);
    if (!ps.ok) return Promise.resolve(ps);
    if (!pe.ok) return Promise.resolve(pe);
    if (ps.section !== pe.section) {
      return Promise.resolve({ ok: false, error: 'cross-section range' });
    }
    return self.sectionDoc(ps.section).then(function (loaded) {
      if (!loaded.ok) return loaded;
      var a = self.pointFromXPointer(loaded.doc, ps), b = self.pointFromXPointer(loaded.doc, pe);
      if (!a.ok) return a;
      if (!b.ok) return b;
      var range = loaded.doc.createRange();
      range.setStart(a.container, a.offset);
      range.setEnd(b.container, b.offset);
      var cfi = loaded.view.getCFI(ps.section, range);
      return { ok: true, cfi: cfi, text: range.toString(), section: ps.section,
               start: self.formatXPointer(ps), end: self.formatXPointer(pe) };
    });
  },
  textAtXPointer: function (xp, length) {
    var self = this;
    var parsed = self.parseXPointer(xp);
    if (!parsed.ok) return Promise.resolve(parsed);
    return self.sectionDoc(parsed.section).then(function (loaded) {
      if (!loaded.ok) return loaded;
      var point = self.pointFromXPointer(loaded.doc, parsed);
      if (!point.ok) return point;
      if (point.container.nodeType !== 3 && point.container.nodeType !== 4) {
        return { ok: false, error: 'point is not in a text node' };
      }
      return { ok: true, text: point.container.data.slice(point.offset, point.offset + length) };
    });
  },
  uniqueTextCfi: function (query) {
    var features = window.trial && window.trial.features;
    if (!features || typeof features.search !== 'function') {
      return Promise.resolve({ ok: false, error: 'search feature unavailable' });
    }
    return features.search(query).then(function (results) {
      if (!Array.isArray(results)) return { ok: false, error: 'search did not return an array' };
      if (results.length !== 1) {
        return { ok: false, error: results.length === 0 ? 'no match' : 'ambiguous text',
                 matches: results.length };
      }
      return { ok: true, cfi: results[0].cfi, text: results[0].text };
    }).catch(function (e) {
      return { ok: false, error: String(e) };
    });
  }
};
"""
