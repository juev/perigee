package org.evsyukov.perigee.server

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.evsyukov.perigee.FakeAndroidKeyStore
import org.evsyukov.perigee.data.Accounts
import org.evsyukov.perigee.data.Covers
import org.evsyukov.perigee.data.FileHash
import org.evsyukov.perigee.data.Library
import org.evsyukov.perigee.data.LibraryPreferences
import org.evsyukov.perigee.data.LibraryPrefs
import org.evsyukov.perigee.data.LocalBook
import org.evsyukov.perigee.engine.BookDescription
import org.evsyukov.perigee.library.Arrivals
import org.evsyukov.perigee.library.BookSink
import org.evsyukov.perigee.library.Describe
import org.evsyukov.perigee.sync.Answer
import org.evsyukov.perigee.sync.BookOrbit
import org.evsyukov.perigee.sync.DeviceChannel
import org.evsyukov.perigee.sync.FakeOrbit
import org.evsyukov.perigee.sync.TestServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * What the bookOrbit server's screen does, checked on its model: requirements R6 and R10.
 * The screen itself is checked on a device by ServerScreenTest.
 */
@RunWith(RobolectricTestRunner::class)
class ServerViewModelTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val library = Library.inMemory(context)
    private val accounts = Accounts.of(library)
    private val orbit = BookOrbit(accounts, library, "0.0.1")
    private val server = FakeOrbit()
    private val storeScope = CoroutineScope(Dispatchers.IO + Job())
    private val preferences = LibraryPreferences.inFile(File(context.filesDir, "library.preferences_pb"), storeScope)
    private val bookFile = File(context.cacheDir, "server-book.fb2").apply { writeText("<FictionBook>a book</FictionBook>") }

    /** A file the engine would read, as it would describe it; the engine itself does not run on the JVM. */
    private var describe: Describe = { _, _, _ ->
        BookDescription("Title In The File", listOf("File Author"), "en", "", "", "", null)
    }

    private val model by lazy {
        val arrivals = Arrivals(
            context, library, Covers(File(context.cacheDir, "server-covers")), preferences,
            { c, file, name -> describe(c, file, name) },
        ) { BookSink { _, _ -> null } }
        ServerViewModel(context, orbit, accounts, library, arrivals, redirects)
    }

    /** Where the provider's answer arrives, as from the browser. */
    private val redirects = MutableStateFlow<String?>(null)

    @After
    fun stopServer() {
        server.close()
        storeScope.cancel()
    }

    /** Tokens are sealed as on a device, with a key of the JVM's. */
    @Before
    fun keystore() = FakeAndroidKeyStore.install()

    /** Downloaded books stay in the app, as after the reader said so. */
    @Before
    fun downloadsStayInTheApp() = runBlocking<Unit> {
        preferences.update { LibraryPrefs(downloadsFolder = null, downloadsAsked = true) }
    }

    /** Lets the model's work on the main thread run until [done] holds of its state. */
    private fun until(what: String, done: (ServerState) -> Boolean): ServerState {
        val deadline = System.currentTimeMillis() + TIMEOUT
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            val state = model.state.value
            if (done(state)) return state
            if (System.currentTimeMillis() > deadline) throw AssertionError("$what; the state is $state")
            Thread.sleep(5)
        }
    }

    private fun serverHas(vararg books: String) {
        server.books = JSONArray(books.joinToString(",", "[", "]"))
    }

    private fun book(id: Long, title: String, fileId: Long, format: String = "fb2") =
        """{"id":$id,"title":"$title","authors":["Server Author"],"seriesName":null,"seriesIndex":null,"hasCover":false,
            "files":[{"id":$fileId,"format":"$format","role":"primary","sizeBytes":100}]}"""

    private fun signIn(address: String = server.url, password: String = "right-password"): ServerState {
        until("the account is looked up") { it.loaded }
        model.signIn(address, "reader", password)
        return until("signing in is over") { !it.signingIn }
    }

    private fun listed(title: String) = until("$title is listed") { state -> state.books.any { it.title == title } }

    private fun keepBookFile(file: File = bookFile): String {
        val hash = FileHash.partialMd5(file)
        runBlocking { library.keep(file, LocalBook(hash, "fb2", "Title In The File", emptyList(), "", "", "", false)) }
        return hash
    }

    @Test
    fun signingInSaysWhatIsWrongUntilItIsRight() {
        serverHas(book(7, "Listed Title", 70))
        assertEquals(ServerFailure.WrongPassword, signIn(password = "wrong").signInFailure)

        TestServer { Answer(200, "<html>A router</html>".toByteArray(), "text/html") }.use { other ->
            assertEquals(ServerFailure.NotAServer, signIn(address = other.url).signInFailure)
        }
        assertEquals(ServerFailure.BadAddress, signIn(address = "ftp://books.example").signInFailure)
        assertNull("nobody was signed in on the way", runBlocking { accounts.current() })

        assertNull(signIn().signInFailure)
        val state = listed("Listed Title")
        assertEquals(listOf("Server Author"), state.books.single().authors)
        assertEquals(server.url, runBlocking { accounts.current() }?.url)
        assertEquals("reading is ready to be synced, and nothing is asked", DeviceChannel.Ready, state.channel)
    }

    private fun provider(slug: String, name: String) =
        JSONObject().put("slug", slug).put("displayName", name).put("enabled", true).put("clientId", "bookorbit").put("scopes", "openid")

    /** The provider's page the model asks to show; the screen is told it was shown. */
    private fun providerPage(): String {
        val page = checkNotNull(until("the provider's page is to be shown") { it.providerPage != null }.providerPage)
        model.providerPageShown(opened = true)
        return page
    }

    private fun stateOf(page: String) = Regex("[?&]state=([^&]+)").find(page)!!.groupValues[1]

    @Test
    fun signingInThroughTheOnlyProviderGoesStraightToItsPage() {
        server.oidcProviders = JSONArray().put(provider("authelia", "Authelia"))
        until("the account is looked up") { it.loaded }
        model.signInThroughProvider(server.url)
        val page = providerPage()
        assertTrue(page, page.startsWith(server.authorizationEndpoint))
        assertFalse("nothing is busy while the reader is at the provider", model.state.value.signingIn)

        redirects.value = "bookorbit://oauth2-callback?code=c&state=${stateOf(page)}"
        val state = until("the reader is signed in and reading is ready to be synced") { it.account != null && it.channel == DeviceChannel.Ready }
        assertNull(state.signInFailure)
        assertEquals("sso-reader", state.account?.user)
        assertNull("the answer is taken once", redirects.value)
    }

    @Test
    fun providerSignInAsksForTheDevicePasswordBeforeTheCatalogueAnswers() {
        server.deviceUser = "kindle-of-mine"
        server.oidcProviders = JSONArray().put(provider("authelia", "Authelia"))
        server.hold("/books/query")
        try {
            until("the account is looked up") { it.loaded }
            model.signInThroughProvider(server.url)
            val page = providerPage()
            redirects.value = "bookorbit://oauth2-callback?code=c&state=${stateOf(page)}"

            val signedIn = until("the reader is signed in") { it.account != null && !it.signingIn }
            assertEquals(DeviceChannel.PasswordNeeded, signedIn.channel)
            assertEquals("kindle-of-mine", signedIn.account?.deviceUser)
            assertTrue(signedIn.books.isEmpty())
        } finally {
            server.release("/books/query")
        }
    }

    @Test
    fun severalProvidersAreOfferedToChooseFrom() {
        server.oidcProviders = JSONArray().put(provider("authelia", "Authelia")).put(provider("google", "Google"))
        until("the account is looked up") { it.loaded }
        model.signInThroughProvider(server.url)
        val offered = until("the providers are offered") { it.providers.size == 2 }
        assertEquals(listOf("Authelia", "Google"), offered.providers.map { it.name })

        model.chooseProvider(server.url, offered.providers[1])
        providerPage()
        assertEquals(listOf("/api/v1/auth/oidc/google/state"), server.seen.map { it.path }.filter { "/oidc/" in it })
        assertTrue(model.state.value.providers.isEmpty())
    }

    @Test
    fun waysInThroughProvidersSayWhatIsWrong() {
        until("the account is looked up") { it.loaded }
        model.signInThroughProvider(server.url)
        until("a server with no providers is told") { it.signInFailure == ServerFailure.NoProviders && !it.signingIn }

        server.oidcProviders = JSONArray().put(provider("authelia", "Authelia"))
        model.signInThroughProvider(server.url)
        providerPage()
        model.providerPageShown(opened = false)
        until("no browser is told") { it.signInFailure == ServerFailure.NoBrowser }

        model.signInThroughProvider(server.url)
        var page = providerPage()
        redirects.value = "bookorbit://oauth2-callback?error=access_denied&state=${stateOf(page)}"
        until("turning back is no failure") { !it.signingIn && it.signInFailure == null && redirects.value == null }

        model.signInThroughProvider(server.url)
        page = providerPage()
        server.oidcCallbackAnswer = Answer(401, """{"statusCode":401,"message":"No account exists for this user.","errorCode":"oidc_user_not_provisioned"}""")
        redirects.value = "bookorbit://oauth2-callback?code=c&state=${stateOf(page)}"
        until("the server's word is shown") { it.signInFailure == ServerFailure.SignInRefused && it.signInRefusal == "No account exists for this user." }

        redirects.value = "bookorbit://oauth2-callback?code=c&state=${stateOf(page)}"
        until("an answer that is not waited for is told") { it.signInFailure == ServerFailure.SignInExpired }
        assertNull("nobody was signed in on the way", runBlocking { accounts.current() })
    }

    @Test
    fun bookIsDownloadedIntoTheLibrary() {
        serverHas(book(7, "Listed Title", 70))
        server.downloads[70] = Answer(200, bookFile.readBytes(), "application/x-fictionbook+xml", mapOf("Content-Disposition" to "attachment; filename=\"listed.fb2\""))
        signIn()
        val listedBook = listed("Listed Title").books.single()
        model.download(listedBook, readableFiles(listedBook).single())
        until("the book is in the library") { 70L in it.onDevice && it.downloads.isEmpty() }

        val book = runBlocking { library.books().first().single() }
        assertEquals("the book is known by what its file says", "Title In The File", book.title)
        assertEquals("fb2", book.format)
        assertEquals("known to be the server's without asking it", 70L, book.serverFileId)
        assertEquals(7L, book.serverBookId)
        assertEquals(book.path, runBlocking { model.fileOf(book.id) }?.path)
    }

    @Test
    fun lateMatchMissDoesNotUnlinkTheDownloadedBook() {
        val hash = keepBookFile()
        val other = keepBookFile(File(context.cacheDir, "unmatched.fb2").apply { writeText("<FictionBook>another book</FictionBook>") })
        serverHas(book(7, "Listed Title", 70))
        server.downloads[70] = Answer(200, bookFile.readBytes(), "application/x-fictionbook+xml")
        val match = "/koreader/plugin/match-check"
        server.hold(match)
        try {
            signIn()
            val listedBook = listed("Listed Title").books.single()
            until("startup asks about the unlinked files") { server.asked(match).isNotEmpty() }
            val asked = JSONObject(server.asked(match).single().body).getJSONArray("hashes")
            assertEquals(setOf(hash, other), (0 until asked.length()).map(asked::getString).toSet())
            assertNull(runBlocking { library.book(hash) }?.serverFileId)

            model.download(listedBook, readableFiles(listedBook).single())
            until("the download is linked and complete") { it.onDevice[70L] == hash && it.downloads.isEmpty() }
            val downloaded = checkNotNull(runBlocking { library.book(hash) })
            assertEquals(70L, downloaded.serverFileId)
            assertEquals(7L, downloaded.serverBookId)

            server.release(match)
            // The other unlinked row confirms that the negative reply was committed before reading the download again.
            until("the miss for the other book is recorded") { runBlocking { checkNotNull(library.book(other)).serverCheckedAt > 0 } }
            val book = checkNotNull(runBlocking { library.book(hash) })
            assertEquals("known to be the server's without asking it", 70L, book.serverFileId)
            assertEquals(7L, book.serverBookId)
            assertEquals("Title In The File", book.title)
            assertEquals("File Author", book.author)
            assertEquals("fb2", book.format)
            val local = checkNotNull(runBlocking { model.fileOf(book.id) })
            assertEquals(book.path, local.path)
            assertTrue(bookFile.readBytes().contentEquals(local.readBytes()))
        } finally {
            server.release(match)
        }
    }

    @Test
    fun booksWithNoFileTheAppReadsAreNotListed() {
        server.paged = true
        serverHas(
            book(7, "A Comic", 70, format = "cbz"),
            book(8, "A Pdf", 80, format = "pdf"),
            """{"id":9,"title":"Pdf And Epub","authors":[],"seriesName":null,"seriesIndex":null,"hasCover":false,
                "files":[{"id":90,"format":"pdf","role":"primary","sizeBytes":100},{"id":91,"format":"epub","role":"alternative","sizeBytes":100}]}""",
            book(10, "Listed Title", 100),
        )
        signIn()

        val state = until("the books the app reads are listed") { state -> state.books.map { it.title } == listOf("Pdf And Epub", "Listed Title") }
        assertFalse("the server counts only those, and nothing is left to load", state.more)
        assertEquals("a book is offered in the format the app reads", listOf(91L), readableFiles(state.books.first()).map { it.id })
        val filter = JSONObject(server.asked("/books/query").last().body).getJSONObject("filter").getJSONArray("rules").getJSONObject(0)
        assertEquals("format", filter.getString("field"))
        assertEquals(Library.FORMATS, filter.getJSONArray("value").let { formats -> (0 until formats.length()).map(formats::getString) })
    }

    @Test
    fun fileThatIsNotABookIsRefused() {
        describe = { _, _, _ -> null }
        serverHas(book(7, "Listed Title", 70))
        server.downloads[70] = Answer(200, ByteArray(0), "application/x-fictionbook+xml")
        signIn()
        val listedBook = listed("Listed Title").books.single()
        model.download(listedBook, readableFiles(listedBook).single())

        val state = until("the download is over") { it.downloads[70L] is Fetched.Failed }
        assertEquals(Fetched.Failed(ServerFailure.NotABook), state.downloads[70L])
        assertTrue(runBlocking { library.books().first().isEmpty() })
    }

    @Test
    fun booksWithSomethingNotSentAreCounted() {
        val hash = keepBookFile()
        server.files[hash] = 7L to 70L
        serverHas(book(7, "Listed Title", 70))
        signIn()
        until("the book is known to be on the server") { it.onDevice[70L] == hash }
        assertEquals(0, model.state.value.unsent)

        runBlocking {
            library.savePosition(hash, "/a", 0f)
            library.savePosition(hash, "/b", 0.5f)
        }
        until("the place read is counted as not sent") { it.unsent == 1 }

        runBlocking { library.placeSent(hash, checkNotNull(library.book(hash)).movedAt) }
        until("the place sent is not") { it.unsent == 0 }
    }

    @Test
    fun bookTheReaderAlreadyHasIsFoundOnTheServer() {
        // The book came to the device some other way; the server has the same file.
        val hash = keepBookFile()
        server.files[hash] = 7L to 70L
        serverHas(book(7, "Listed Title", 70))
        signIn()

        val state = until("the book is known to be on the server") { it.onDevice[70L] == hash }
        assertEquals("it is shown as kept, not offered for download again", hash, state.onDevice[70L])
        assertEquals(70L, runBlocking { library.book(hash) }?.serverFileId)
    }

    @Test
    fun readerWithAKoreaderUserNameIsAskedForItsPassword() {
        server.deviceUser = "kindle-of-mine"
        server.deviceKey = FakeOrbit.md5("chosen in the browser")
        serverHas(book(7, "Listed Title", 70))
        server.hold("/books/query")
        try {
            val signedIn = signIn()
            assertEquals(DeviceChannel.PasswordNeeded, signedIn.channel)
            assertEquals("kindle-of-mine", signedIn.account?.deviceUser)
            assertTrue(signedIn.books.isEmpty())
        } finally {
            server.release("/books/query")
        }
        listed("Listed Title")

        model.devicePassword("a guess")
        until("the password is turned down") { it.channelPasswordWrong && !it.channelBusy }

        model.devicePassword("chosen in the browser")
        until("the channel is ready") { it.channel == DeviceChannel.Ready }
        assertEquals(server.deviceKey, runBlocking { accounts.deviceKey() })
    }

    @Test
    fun delayedOpenCheckDoesNotReplaceThePasswordResult() {
        server.deviceUser = "kindle-of-mine"
        server.deviceKey = FakeOrbit.md5("chosen in the browser")
        serverHas(book(7, "Listed Title", 70))
        server.slow = { path ->
            // The sign-in version check answers. The next one, from open(), waits.
            if (path == "/app-info") server.hold(path)
            0
        }
        try {
            assertEquals(DeviceChannel.PasswordNeeded, signIn().channel)
            until("open is checking the version") { server.asked("/app-info").size == 2 }
            listed("Listed Title")
            model.devicePassword("chosen in the browser")
            until("the password made the channel ready") { it.channel == DeviceChannel.Ready && !it.channelBusy }

            // If applied, this older check's answer would replace Ready.
            server.slow = { 0 }
            server.version = "v4.0.0"
            server.release("/app-info")
            val state = until("the delayed version has been received") { it.account?.serverVersion == "v4.0.0" }
            assertEquals(DeviceChannel.Ready, state.channel)
        } finally {
            server.release("/app-info")
        }
    }

    /**
     * A new password is set with PATCH, which the JDK's HttpURLConnection refuses to send and
     * Android's sends: setting one is checked on a device, by BookOrbitTest in :sync.
     */
    @Test
    fun newKoreaderPasswordTooShortIsTurnedDown() {
        // The app made the password up, and was installed anew since.
        server.deviceUser = "reader"
        server.deviceKey = FakeOrbit.md5("made up and lost")
        signIn()
        until("the password is asked for") { it.channel == DeviceChannel.PasswordNeeded }

        model.newDevicePassword("short")
        val state = until("the password is turned down") { it.channelPasswordWrong && !it.channelBusy }
        assertEquals(DeviceChannel.PasswordNeeded, state.channel)
        assertEquals("nothing was changed on the server", FakeOrbit.md5("made up and lost"), server.deviceKey)
    }

    @Test
    fun serverOfAnUnknownVersionIsReadButNotSyncedWith() {
        server.version = "v4.0.0"
        serverHas(book(7, "Listed Title", 70))
        assertEquals(DeviceChannel.Unsupported, signIn().channel)
        listed("Listed Title")
        assertTrue("its devices' channel is left alone", server.seen.none { "/koreader/" in it.path })
    }

    @Test
    fun readerNotAllowedToSyncIsToldSo() {
        server.deviceAllowed = false
        assertEquals(DeviceChannel.NotAllowed, signIn().channel)
    }

    @Test
    fun readerWithSyncSwitchedOffIsToldSoAtSignIn() {
        server.deviceUser = "kindle-of-mine"
        server.deviceSwitchedOn = false
        assertEquals(DeviceChannel.SwitchedOff, signIn().channel)
    }

    @Test
    fun searchAsksTheServerAndAnEmptyOneShowsAllAgain() {
        serverHas(book(7, "Listed Title", 70))
        signIn()
        listed("Listed Title")

        model.search("tolstoy")
        until("the search is over") { it.query == "tolstoy" && !it.loading }
        assertTrue(server.asked("/books/query").any { JSONObject(it.body).optString("q") == "tolstoy" })

        val before = server.asked("/books/query").size
        model.search("")
        until("all the books are back") { it.query.isEmpty() && it.books.isNotEmpty() }
        assertTrue(server.asked("/books/query").size > before)
        assertTrue(!JSONObject(server.asked("/books/query").last().body).has("q"))
    }

    @Test
    fun listGrowsAsTheReaderReachesItsEnd() {
        serverHas(book(7, "Listed Title", 70))
        // The server says it has more than it gave.
        server.total = 2
        signIn()
        until("the list says it has more") { it.more && !it.loading }

        model.more()
        until("the next part was asked for") {
            server.asked("/books/query").any { JSONObject(it.body).getJSONObject("pagination").getInt("page") == 1 }
        }
    }

    @Test
    fun sessionThatEndedAsksToSignInAgainToTheSameServer() {
        serverHas(book(7, "Listed Title", 70))
        signIn()
        listed("Listed Title")
        // As after the reader ended the app's session from the server's own pages.
        server.access.clear()
        server.refresh.clear()

        model.search("anything")
        val over = until("the session is over") { it.sessionOver }
        assertEquals(server.url, over.account?.url)

        signIn()
        listed("Listed Title")
    }

    @Test
    fun signingOutForgetsTheServer() {
        val hash = keepBookFile()
        server.files[hash] = 7L to 70L
        signIn()
        until("the book is known to be on the server") { it.onDevice[70L] == hash }

        model.signOut()
        until("signed out") { it.loaded && it.account == null }
        assertNull(runBlocking { accounts.current() })
        assertNull(runBlocking { library.book(hash) }?.serverFileId)
        assertEquals("the book stays", 1, runBlocking { library.books().first().size })
    }

    @Test
    fun serverThatDoesNotAnswerCanBeTriedAgain() {
        serverHas(book(7, "Listed Title", 70))
        signIn()
        listed("Listed Title")
        server.queryAnswer = Answer(500, """{"statusCode":500,"message":"Internal server error"}""")

        model.search("anything")
        until("the failure is told") { it.failure == ServerFailure.Unreachable }

        server.queryAnswer = null
        model.retry()
        listed("Listed Title")
    }

    @Test
    fun booksPageBringsWhatTheServerSaysOfItOnce() {
        serverHas(book(7, "Listed Title", 70))
        server.descriptions[7] = "<p>First of it.</p><p>Second of <em>it</em>.</p>"
        signIn()
        val listedBook = listed("Listed Title").books.single()

        model.openBook(listedBook)
        val state = until("the description has come") { it.detail != null && !it.detailLoading }
        assertEquals(listedBook, state.opened)
        assertEquals("the server's own markup, as it came", "<p>First of it.</p><p>Second of <em>it</em>.</p>", state.detail?.description)
        assertEquals(listOf("Server Author"), state.detail?.authors)
        // What the server has not is null in its answer, and is not taken for a word or a nought.
        assertEquals("", state.detail?.subtitle)
        assertEquals("", state.detail?.series)
        assertNull(state.detail?.publishedYear)
        assertNull(state.detail?.pageCount)
        assertNull(state.detailFailure)

        model.closeBook()
        val closed = model.state.value
        assertNull(closed.opened)
        assertNull(closed.detail)
        assertFalse(closed.detailLoading)

        model.openBook(listedBook)
        val again = model.state.value
        assertEquals("shown at once, from what was kept", state.detail, again.detail)
        assertFalse(again.detailLoading)
        assertEquals("the server was asked once", 1, server.asked("/books/7").size)
    }

    @Test
    fun booksPageThatCannotBeFilledSaysSoAndCanBeTriedAgain() {
        serverHas(book(7, "Listed Title", 70))
        server.descriptions[7] = "<p>About it.</p>"
        signIn()
        val shelf = listed("Listed Title").books
        server.detailAnswer = Answer(500, """{"statusCode":500,"message":"Internal server error"}""")

        model.openBook(shelf.single())
        val failed = until("the failure is told") { it.detailFailure != null }
        assertEquals(ServerFailure.Unreachable, failed.detailFailure)
        assertFalse(failed.detailLoading)
        assertNull(failed.detail)
        assertEquals("the list stays as it was", shelf, failed.books)
        assertNull("the list itself has not failed", failed.failure)

        server.detailAnswer = null
        model.retryDetail()
        val state = until("the description has come") { it.detail != null }
        assertNull(state.detailFailure)
        assertEquals("<p>About it.</p>", state.detail?.description)
        assertEquals(2, server.asked("/books/7").size)
    }

    private companion object {
        const val TIMEOUT = 15_000L
    }
}
