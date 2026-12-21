package org.evsyukov.perigee.contract

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.evsyukov.perigee.data.Book
import org.evsyukov.perigee.data.FileHash
import org.evsyukov.perigee.data.Stamps
import org.evsyukov.perigee.engine.EngineDocument
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The isolated Foliate trial's local EPUB CFIs against a real bookOrbit server.
 *
 * These tests exercise the app's own sync client (`BookOrbit`, `Library`, `Accounts`) and
 * the raw endpoints it uses. They pin where a local Foliate CFI (stored in the existing
 * xpointer-shaped columns of the trial library) is accepted, preserved or refused, and
 * where bookOrbit's own server CFI is a different locator that must be mapped locally.
 * They write only to the disposable contract server and to in-memory libraries.
 */
@RunWith(AndroidJUnit4::class)
class FoliateSyncContractTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.cacheDir, "foliate-sync-contract")
    private lateinit var server: BookOrbitServer
    private lateinit var device: ContractDevice
    private lateinit var book: Book
    private lateinit var file: File

    @Before
    fun connect() {
        server = ContractServer.connect()
        // Fresh in-memory library per test, sharing only the signed-in test account.
        device = ContractDevice(context, ContractDevice.signedIn(context).accounts)
    }

    private suspend fun onDevice() {
        val title = BOOK_TITLE
        val remote = device.orbit.books(title, 0).books.single { it.title == title }
        file = device.orbit.download(remote.files.first(), title, File(dir, "book").apply { deleteRecursively() })
        device.library.open(file, title, "")
        device.orbit.matchLibrary(all = true)
        book = checkNotNull(device.library.book(FileHash.partialMd5(file)))
        assertNotNull("the server has this file", book.serverFileId)
        assertNotNull("the server has this book", book.serverBookId)
    }

    private suspend fun fresh(): Book = checkNotNull(device.library.book(book.id))

    private fun nextSecond() = Thread.sleep(1100)

    private fun latest(): JSONObject = server.koreader("GET", "/koreader/syncs/progress/${book.id}").json()

    private fun webProgress(): JSONObject = server.jwt("GET", "/books/files/${book.serverFileId}/progress").json()

    private fun annotations(): List<JSONObject> =
        server.jwt("GET", "/books/${book.serverBookId}/annotations").array().objects()

    private fun webBookmarks(title: String): List<JSONObject> =
        server.jwt("GET", "/books/${book.serverBookId}/bookmarks").array().objects()
            .filter { it.getString("title") == title }

    private fun words(what: String) = "perigee foliate $what ${System.nanoTime()}"

    /**
     * Saves [xpointer] as the local place and pushes it with the real client. The first place a
     * book opens at is not a move in the library, so a distinct opening anchor is stored first.
     */
    private suspend fun pushPosition(xpointer: String, progress: Float) {
        nextSecond()
        val current = checkNotNull(device.library.book(book.id))
        if (current.xpointer == null || current.xpointer == xpointer) {
            device.library.savePosition(book.id, OPENING_ANCHOR, progress)
        }
        device.library.savePosition(book.id, xpointer, progress)
        var round = device.orbit.syncPlace(book.id)
        val offered = device.library.pendingOffer(book.id)
        if (offered != null) {
            device.library.settleOffer(offered, stay = true)
            nextSecond()
            round = device.orbit.syncPlace(book.id)
        }
        if (round.placesSent == 0) {
            nextSecond()
            round = device.orbit.syncPlace(book.id)
        }
        assertEquals("the local place $xpointer reached the server: $round", 1, round.placesSent)
    }

    private fun serverVersion(): String = server.jwt("GET", "/app-info").json().getString("version")

    private fun atLeast(version: String, major: Int, minor: Int): Boolean {
        val parts = Regex("^v?(\\d+)\\.(\\d+)").find(version.trim())?.groupValues ?: return false
        val foundMajor = parts[1].toIntOrNull() ?: return false
        val foundMinor = parts[2].toIntOrNull() ?: return false
        return foundMajor > major || (foundMajor == major && foundMinor >= minor)
    }

    /** Canonical structural form, ignoring whether optional [1] indices are printed. */
    private fun canonicalXPointer(xpointer: String): String {
        val prefix = Regex("""^/body(?:\[1\])?/DocFragment(?:\[([0-9]+)\])?(.*)$""")
            .matchEntire(xpointer.trim()) ?: error("not a KOReader xpointer: $xpointer")
        val chapter = prefix.groupValues[1].ifEmpty { "1" }
        val text = Regex("""^(.*)/text\(\)(?:\[([0-9]+)\])?(?:\.([0-9]+))?$""")
            .matchEntire(prefix.groupValues[2]) ?: error("xpointer has no text step: $xpointer")
        val steps = text.groupValues[1].split('/').filter { it.isNotEmpty() }.map { segment ->
            val step = Regex("""^([A-Za-z][A-Za-z0-9_:-]*)(?:\[([0-9]+)\])?$""").matchEntire(segment)
                ?: error("bad xpointer step '$segment' in $xpointer")
            "${step.groupValues[1]}[${step.groupValues[2].ifEmpty { "1" }}]"
        }
        val textIndex = text.groupValues[2].ifEmpty { "1" }
        val offset = text.groupValues[3].let { if (it.isEmpty()) "" else ".$it" }
        return "/body[1]/DocFragment[$chapter]/" + steps.joinToString("/") + "/text()[$textIndex]$offset"
    }

    private fun assertXPointerAnchor(message: String, expected: String, actual: String) {
        assertEquals("$message (actual $actual)", canonicalXPointer(expected), canonicalXPointer(actual))
    }

    private fun exchange(
        path: String,
        deviceId: String,
        keys: JSONArray,
        changes: JSONArray,
        keysComplete: Boolean,
    ): JSONObject {
        val bookBody = JSONObject().put("hash", book.id).put("keys", keys)
            .put("keysComplete", keysComplete).put("changes", changes)
        val body = JSONObject().put("deviceId", deviceId).put("deviceModel", "Perigee")
            .put("pluginVersion", "0.2.0").put("books", JSONArray().put(bookBody))
        val response = server.koreader("POST", path, body)
        check(response.code in 200..201) { "$path failed: $response" }
        val json = response.json()
        check(json.getJSONArray("unmatched").length() == 0) { "server did not match the file by hash: $json" }
        return json.getJSONArray("results").getJSONObject(0)
    }

    @Test
    fun localCfiProgressIsKeptByTheDeviceChannelWhileTheServerKeepsItsOwnCfi() = runBlocking<Unit> {
        onDevice()
        pushPosition(TRIAL_POINT_CFI, 0.42f)

        val onServer = latest()
        assertEquals("the device channel stores the local CFI as the xpointer-shaped progress", TRIAL_POINT_CFI, onServer.getString("progress"))

        val stored = webProgress()
        assertTrue("bookOrbit did not make a server CFI of the local Foliate CFI: $stored", stored.isNull("cfi"))
        assertEquals("the raw local locator stays in koreaderProgress", TRIAL_POINT_CFI, stored.getString("koreaderProgress"))
        assertEquals(42.0, stored.getDouble("percentage"), 0.01)

        // A server CFI saved by the web reader is converted to a KOReader xpointer for devices.
        nextSecond()
        val save = server.jwt(
            "POST", "/books/files/${book.serverFileId}/progress",
            JSONObject().put("percentage", 65.0).put("cfi", TRIAL_POINT_CFI),
        )
        assertTrue("web save: $save", save.code in 200..204)
        val pulled = latest()
        assertEquals("web", pulled.getString("device"))
        assertTrue("the server converted the CFI to an xpointer: $pulled", pulled.getString("progress").startsWith("/body/"))
        assertNotEquals("the local CFI is not the server's returned xpointer", TRIAL_POINT_CFI, pulled.getString("progress"))
        assertXPointerAnchor("the server progress xpointer is the exact documented anchor", TRIAL_XPOINTER_START, pulled.getString("progress"))
        assertEquals(0.65, pulled.getDouble("percentage"), 0.01)

        // The trial client is offered that server place and keeps its local CFI until the reader chooses.
        val round = device.orbit.syncPlace(book.id)
        assertEquals(1, round.offers)
        assertEquals(0, round.placesSent)
        val offer = checkNotNull(device.library.pendingOffer(book.id))
        assertNotNull("the offer carries the server's xpointer", offer.xpointer)
        assertTrue("the offer is a server xpointer: ${offer.xpointer}", offer.xpointer!!.startsWith("/body/"))
        assertXPointerAnchor("the offered place is the exact documented anchor", TRIAL_XPOINTER_START, offer.xpointer!!)
        assertEquals("the local trial place was not overwritten", TRIAL_POINT_CFI, fresh().xpointer)
        EngineDocument.open(context, file, 720, 1280).use { doc ->
            assertTrue("the server xpointer resolves in crengine: ${offer.xpointer}", doc.goToXPointer(offer.xpointer!!))
        }
    }

    @Test
    fun localCfiBookmarkIsRejectedWhileAServerCfiBookmarkArrivesAsXPointer() = runBlocking<Unit> {
        onDevice()
        val localTitle = words("trial bookmark")
        device.library.addBookmark(book.id, TRIAL_POINT_CFI, localTitle, null)
        device.orbit.syncMarks(book.id)

        assertTrue("bookOrbit refused the local Foliate CFI as a bookmark xpointer", webBookmarks(localTitle).isEmpty())
        val kept = checkNotNull(device.library.marksOf(book.id).first.firstOrNull { it.text == localTitle })
        assertEquals("the local bookmark keeps its original CFI", TRIAL_POINT_CFI, kept.xpointer)

        // Pin the endpoint refusal directly: an epubcfi() string is not a KOReader xpointer.
        val rawTitle = words("raw bookmark")
        val rawStamp = Stamps.of(System.currentTimeMillis() - 120_000)
        val refused = exchange(
            BOOKMARKS_EXCHANGE, "folio-probe-${System.nanoTime()}", JSONArray(),
            JSONArray().put(
                JSONObject().put("datetime", rawStamp).put("pos", TRIAL_POINT_CFI).put("note", rawTitle),
            ),
            keysComplete = false,
        )
        assertEquals(0, refused.getInt("accepted"))
        assertEquals(1, refused.getInt("rejected"))
        assertTrue(webBookmarks(rawTitle).isEmpty())

        // A bookmark made by the web reader at a server CFI arrives at the device as a server xpointer.
        val webTitle = words("web bookmark")
        val made = server.jwt(
            "POST", "/books/${book.serverBookId}/bookmarks",
            JSONObject().put("cfi", TRIAL_POINT_CFI).put("title", webTitle),
        )
        assertTrue("web bookmark: $made", made.code in 200..201)
        val created = made.json()
        assertEquals("the new bookmark carries the unique creation title: $created", webTitle, created.getString("title"))
        val webId = created.getInt("id")
        try {
            val duplicate = server.jwt(
                "POST", "/books/${book.serverBookId}/bookmarks",
                JSONObject().put("cfi", TRIAL_POINT_CFI).put("title", words("duplicate bookmark")),
            )
            assertTrue("the same CFI is the same bookmark: $duplicate", duplicate.code in 200..201)
            val duplicateJson = duplicate.json()
            assertEquals("no second bookmark was made at that CFI", webId, duplicateJson.getInt("id"))
            assertEquals("the duplicate response keeps the unique creation title", webTitle, duplicateJson.getString("title"))

            device.orbit.syncMarks(book.id)
            val taken = checkNotNull(device.library.marksOf(book.id).first.firstOrNull { it.text == webTitle })
            assertTrue("the server CFI came down as a KOReader xpointer: ${taken.xpointer}", taken.xpointer.startsWith("/body/"))
            assertNotEquals(TRIAL_POINT_CFI, taken.xpointer)
            assertXPointerAnchor("the server bookmark xpointer is the exact documented anchor", TRIAL_XPOINTER_START, taken.xpointer)
            EngineDocument.open(context, file, 720, 1280).use { doc ->
                assertTrue("the server xpointer resolves in crengine", doc.goToXPointer(taken.xpointer))
            }
        } finally {
            server.jwt("DELETE", "/books/${book.serverBookId}/bookmarks/$webId")
        }
    }

    @Test
    fun localCfiQuoteEndpointsRoundTripButTheWebEndpointHasNoCfi() = runBlocking<Unit> {
        onDevice()
        val quoteText = EngineDocument.open(context, file, 720, 1280).use { doc ->
            val passage = doc.textBetween(TRIAL_XPOINTER_START, TRIAL_XPOINTER_END)?.trim()
            assertEquals("the fixture passage is the one the server CFI names", "keeps going", passage)
            checkNotNull(passage)
        }
        val note = words("trial quote")
        device.library.addQuote(book.id, TRIAL_POINT_CFI, TRIAL_END_CFI, quoteText, 0xFFE066, "Chapter 4", note)
        device.orbit.syncMarks(book.id)

        val local = checkNotNull(device.library.marksOf(book.id).second.firstOrNull { it.note == note })
        assertEquals(TRIAL_POINT_CFI, local.start)
        assertEquals(TRIAL_END_CFI, local.end)
        assertEquals(quoteText, local.text)
        assertFalse("the raw xpointer exchange accepted the local CFI endpoints", local.unsent)

        val web = annotations().single { !it.isNull("note") && it.getString("note") == note }
        val serverId = web.getInt("id")
        try {
            assertTrue("bookOrbit made no CFI of the local Foliate range: $web", web.isNull("cfi"))
            assertEquals("the failed conversion is not reported as exact", "failed", web.getString("positionStatus"))
            assertEquals(quoteText, web.getString("text").trim())

            // Sending the same quote again is idempotent on the device exchange.
            val key = Stamps.key(local.stamp, TRIAL_POINT_CFI)
            val repeat = exchange(
                ANNOTATIONS_EXCHANGE, device.accounts.current()!!.deviceId,
                JSONArray().put(JSONObject().put("k", key).put("dt", local.stamp)),
                JSONArray().put(annotationChange(local.stamp, TRIAL_POINT_CFI, TRIAL_END_CFI, quoteText, note, null)),
                keysComplete = true,
            )
            assertEquals(0, repeat.getJSONObject("applied").getInt("created"))
            assertEquals(1, repeat.getJSONObject("applied").getInt("unchanged"))
            assertEquals(1, annotations().count { !it.isNull("note") && it.getString("note") == note })

            // Another device receives the raw local CFI endpoints unchanged through the exchange.
            val other = exchange(
                ANNOTATIONS_EXCHANGE, "folio-other-${System.nanoTime()}", JSONArray(), JSONArray(), keysComplete = false,
            )
            val add = checkNotNull(
                other.getJSONObject("toApply").getJSONArray("add").objects().singleOrNull { it.getInt("serverId") == serverId },
            ) { "the quote reaches another device through the exchange" }
            assertEquals(TRIAL_POINT_CFI, add.getString("pos0"))
            assertEquals(TRIAL_END_CFI, add.getString("pos1"))
            assertEquals(quoteText, add.getString("text"))

            // A real engine xpointer range gives the server's CFI; a web quote at that CFI comes down as xpointers.
            val probeNote = words("cfi probe")
            val probeStamp = Stamps.of(System.currentTimeMillis() - 240_000)
            val probe = exchange(
                ANNOTATIONS_EXCHANGE, "folio-probe-${System.nanoTime()}", JSONArray(),
                JSONArray().put(annotationChange(probeStamp, TRIAL_XPOINTER_START, TRIAL_XPOINTER_END, quoteText, probeNote, null)),
                keysComplete = false,
            )
            assertEquals(1, probe.getJSONObject("applied").getInt("created"))
            val probeRow = annotations().single { !it.isNull("note") && it.getString("note") == probeNote }
            assertFalse("the engine xpointer produced a server CFI: $probeRow", probeRow.isNull("cfi"))
            val probeCfi = probeRow.getString("cfi")
            assertEquals("exact", probeRow.getString("positionStatus"))
            server.jwt("DELETE", "/books/${book.serverBookId}/annotations/${probeRow.getInt("id")}")

            val webNote = words("web quote")
            val made = server.jwt(
                "POST", "/books/${book.serverBookId}/annotations",
                JSONObject().put("text", quoteText).put("cfi", probeCfi).put("color", "blue").put("note", webNote),
            )
            assertEquals("web quote: $made", 201, made.code)
            val webQuoteId = made.json().getInt("id")
            try {
                device.orbit.syncMarks(book.id)
                val taken = checkNotNull(device.library.marksOf(book.id).second.firstOrNull { it.note == webNote })
                assertTrue("the web CFI came down as a KOReader xpointer: ${taken.start}", taken.start.startsWith("/body/"))
                assertTrue(taken.end.startsWith("/body/"))
                assertXPointerAnchor("the web quote start is the exact documented anchor", TRIAL_XPOINTER_START, taken.start)
                assertXPointerAnchor("the web quote end is the exact documented anchor", TRIAL_XPOINTER_END, taken.end)
                EngineDocument.open(context, file, 720, 1280).use { doc ->
                    assertEquals(quoteText, doc.textBetween(taken.start, taken.end)?.trim())
                }
            } finally {
                server.jwt("DELETE", "/books/${book.serverBookId}/annotations/$webQuoteId")
            }
        } finally {
            server.jwt("DELETE", "/books/${book.serverBookId}/annotations/$serverId")
        }
    }

    @Test
    fun staleProgressIsDroppedAndQuoteEditsFollowTheDeviceClock() = runBlocking<Unit> {
        onDevice()
        nextSecond()
        val version = serverVersion()
        val newer = System.currentTimeMillis() / 1000
        val older = newer - 60
        val deviceId = "folio-stale-${System.nanoTime()}"

        val first = server.koreader(
            "PUT", "/koreader/syncs/progress",
            JSONObject().put("document", book.id).put("percentage", 0.60).put("progress", TRIAL_POINT_CFI)
                .put("device", "Probe").put("device_id", deviceId).put("timestamp", newer),
        )
        assertEquals("newer push: $first", 200, first.code)
        val stale = server.koreader(
            "PUT", "/koreader/syncs/progress",
            JSONObject().put("document", book.id).put("percentage", 0.20).put("progress", TRIAL_END_CFI)
                .put("device", "Old Probe").put("device_id", "$deviceId-old").put("timestamp", older),
        )
        assertEquals("stale push still answers 200: $stale", 200, stale.code)
        val pulled = latest()
        if (atLeast(version, 3, 4)) {
            assertEquals("bookOrbit $version kept the newer place", TRIAL_POINT_CFI, pulled.getString("progress"))
            assertEquals(0.60, pulled.getDouble("percentage"), 0.01)
        } else {
            assertEquals("bookOrbit $version accepted the older place", TRIAL_END_CFI, pulled.getString("progress"))
            assertEquals(0.20, pulled.getDouble("percentage"), 0.01)
        }

        // Quote edits use the device's own edit time: an older echo changes nothing, a later edit wins.
        // The edit comes from a different device with the same key: bookOrbit 3.13 keeps a per-device
        // confirmed view, so a same-device note-only edit is taken as that device's change regardless
        // of the older clock. The cross-device path has no confirmed view and judges the edit time.
        val stamp = Stamps.of(System.currentTimeMillis() - 300_000)
        val quoteText = words("conflict text")
        val firstNote = words("first note")
        val staleNote = words("stale note")
        val freshNote = words("fresh note")
        val probeId = "folio-conflict-${System.nanoTime()}"
        val editDeviceId = "folio-conflict-edit-${System.nanoTime()}"
        val created = exchange(
            ANNOTATIONS_EXCHANGE, probeId, JSONArray(),
            JSONArray().put(annotationChange(stamp, TRIAL_POINT_CFI, TRIAL_END_CFI, quoteText, firstNote, null)),
            keysComplete = false,
        )
        assertEquals(1, created.getJSONObject("applied").getInt("created"))
        val row = annotations().single { !it.isNull("note") && it.getString("note") == firstNote }
        val annotationId = row.getInt("id")
        try {
            val key = Stamps.key(stamp, TRIAL_POINT_CFI)
            val keys = JSONArray().put(JSONObject().put("k", key).put("dt", stamp))
            val staleEdit = exchange(
                ANNOTATIONS_EXCHANGE, editDeviceId, keys,
                JSONArray().put(
                    annotationChange(
                        stamp, TRIAL_POINT_CFI, TRIAL_END_CFI, quoteText, staleNote,
                        Stamps.of(System.currentTimeMillis() - 600_000),
                    ),
                ),
                keysComplete = true,
            )
            assertEquals(0, staleEdit.getJSONObject("applied").getInt("updated"))
            assertEquals(1, staleEdit.getJSONObject("applied").getInt("unchanged"))
            assertEquals(firstNote, annotations().single { it.getInt("id") == annotationId }.getString("note"))

            val freshEdit = exchange(
                ANNOTATIONS_EXCHANGE, editDeviceId, keys,
                JSONArray().put(
                    annotationChange(
                        stamp, TRIAL_POINT_CFI, TRIAL_END_CFI, quoteText, freshNote,
                        Stamps.of(System.currentTimeMillis() - 60_000),
                    ),
                ),
                keysComplete = true,
            )
            assertEquals(1, freshEdit.getJSONObject("applied").getInt("updated"))
            assertEquals(freshNote, annotations().single { it.getInt("id") == annotationId }.getString("note"))
        } finally {
            server.jwt("DELETE", "/books/${book.serverBookId}/annotations/$annotationId")
        }
    }

    @Test
    fun trialCfiCanBeRolledBackToTheOriginalXPointer() = runBlocking<Unit> {
        onDevice()
        val beforeHash = FileHash.partialMd5(file)
        EngineDocument.open(context, file, 720, 1280).use { doc ->
            assertTrue(doc.goToPage(doc.pageCount * 2 / 5))
            val originalPage = doc.currentPage
            val originalXpointer = doc.xpointer()
            val originalProgress = doc.progress
            assertTrue("the control engine emits a KOReader xpointer: $originalXpointer", originalXpointer.startsWith("/body"))

            pushPosition(originalXpointer, originalProgress)
            val first = webProgress()
            assertFalse("bookOrbit converted the engine xpointer to its own CFI", first.isNull("cfi"))
            val originalServerCfi = first.getString("cfi")
            assertEquals(originalXpointer, latest().getString("progress"))

            // A trial copy saves its own Foliate CFI over the copied book row and pushes it.
            pushPosition(TRIAL_POINT_CFI, 0.42f)
            assertTrue("the trial CFI left no server CFI", webProgress().isNull("cfi"))
            assertEquals(TRIAL_POINT_CFI, latest().getString("progress"))

            // Roll back: the preserved original locator is restored and sent again.
            pushPosition(originalXpointer, originalProgress)
            val restored = webProgress()
            assertFalse("the original server CFI is back", restored.isNull("cfi"))
            assertEquals("the same server CFI is produced for the restored xpointer", originalServerCfi, restored.getString("cfi"))
            assertEquals(originalXpointer, latest().getString("progress"))
            assertEquals(originalXpointer, fresh().xpointer)
            doc.goToPage(0)
            assertTrue(doc.goToXPointer(originalXpointer))
            assertEquals("the original xpointer still lands on the same page", originalPage, doc.currentPage)
        }
        assertEquals("the book file was never rewritten", beforeHash, FileHash.partialMd5(file))
    }

    private fun annotationChange(
        datetime: String,
        pos0: String,
        pos1: String,
        text: String,
        note: String,
        datetimeUpdated: String?,
    ): JSONObject = JSONObject()
        .put("datetime", datetime)
        .put("drawer", "lighten").put("color", "#FFE066").put("text", text).put("note", note)
        .put("chapter", "Chapter 4").put("posFormat", "xpointer").put("pos0", pos0).put("pos1", pos1)
        .also { change -> if (datetimeUpdated != null) change.put("datetimeUpdated", datetimeUpdated) }

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map(::getJSONObject)

    companion object {
        const val BOOK_TITLE = "Contract Foliate"
        // Server-observed CFIs for Contract Plain in docs/spikes/position-contract.md; same DOM as Contract Foliate.
        const val TRIAL_POINT_CFI = "epubcfi(/6/8!/4/2/36/7:45)"
        const val TRIAL_END_CFI = "epubcfi(/6/8!/4/2/36/7:56)"
        const val TRIAL_XPOINTER_START = "/body/DocFragment[4]/body/div[1]/p[16]/text()[4].45"
        const val TRIAL_XPOINTER_END = "/body/DocFragment[4]/body/div[1]/p[16]/text()[4].56"
        const val OPENING_ANCHOR = "epubcfi(/6/2!/4/2/1:0)"
        const val ANNOTATIONS_EXCHANGE = "/koreader/plugin/annotations/exchange"
        const val BOOKMARKS_EXCHANGE = "/koreader/plugin/bookmarks/exchange"
    }
}
