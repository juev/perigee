package org.evsyukov.perigee.reader

import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.graphics.Rect
import android.text.format.DateFormat
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isOff
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.time.LocalTime
import java.util.Date
import kotlin.math.roundToInt
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.evsyukov.perigee.R
import org.evsyukov.perigee.data.Accounts
import org.evsyukov.perigee.data.BookStyleOverride
import org.evsyukov.perigee.data.Tokens
import org.evsyukov.perigee.data.ColorScheme
import org.evsyukov.perigee.data.FileHash
import org.evsyukov.perigee.data.Library
import org.evsyukov.perigee.data.LocalBook
import org.evsyukov.perigee.data.PageTurn
import org.evsyukov.perigee.data.ReadAloudEngine
import org.evsyukov.perigee.data.ReaderPreferences
import org.evsyukov.perigee.data.ReaderPrefs
import org.evsyukov.perigee.data.ReadingStatus
import org.evsyukov.perigee.data.SchemeMode
import org.evsyukov.perigee.data.TapScheme
import org.evsyukov.perigee.engine.ReadingBlock
import org.evsyukov.perigee.library.ImmersiveNoticeSeen
import org.evsyukov.perigee.server.Server
import org.evsyukov.perigee.sync.BookOrbit
import org.evsyukov.perigee.sync.FakeOrbit
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.evsyukov.perigee.data.RemotePosition
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import org.junit.runner.RunWith

/** The reading screen as the reader uses it: requirements R1 and R3. */
@RunWith(AndroidJUnit4::class)
class ReaderScreenTest {
    // Keep the first-run system overlay out of the test, and restore it after closing the Activity.
    @get:Rule(order = 0)
    val noticeSeen = ImmersiveNoticeSeen(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)

    @get:Rule(order = 1)
    val rule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val testName = TestName()

    private val activity get() = rule.activity
    private val preferences by lazy { ReaderPreferences.get(activity) }
    private lateinit var book: File
    private lateinit var title: String

    @Before
    fun freshBookAndDefaultSettings() {
        runBlocking { preferences.update { ReaderPrefs() } }
        // The library knows a book by its contents, and it is the app's own, kept from run to run:
        // a title of its own makes every test, and every run of it, a new book.
        title = "${testName.methodName} ${System.nanoTime()}"
        book = TestBook.write(File(activity.cacheDir, "screen-test.fb2"), title = title)
    }

    private fun show() {
        edgeToEdge()
        rule.setContent { MaterialTheme { ReaderScreen(book, onClose = {}) } }
    }

    /** As in the app: the page has the whole screen from the start, whatever the system bars do. */
    private fun edgeToEdge() = rule.runOnUiThread { activity.enableEdgeToEdge() }

    /** A model made by the test, as with a server of its own; otherwise the one the screen makes. */
    private var made: ReaderViewModel? = null

    private fun model(): ReaderViewModel = made ?: ViewModelProvider(activity)[ReaderViewModel::class.java]

    private fun string(id: Int, vararg args: Any) = activity.getString(id, *args)

    private fun shownPage(): Int? = model().state.value.page?.index

    /** Waits for [done]; on a timeout, says where the model stood. */
    private fun waitFor(what: String, done: () -> Boolean) = try {
        rule.waitUntil(TIMEOUT, done)
    } catch (e: ComposeTimeoutException) {
        val state = model().state.value
        throw AssertionError(
            "$what; the page is ${state.page?.index} of ${state.page?.pageCount}, busy ${state.busy}, " +
                "the scheme ${model().prefs.value.colorScheme}, the menu ${rule.onAllNodesWithTag("position").fetchSemanticsNodes().isNotEmpty()}",
            e,
        )
    }

    private fun waitForPage(index: Int) = waitFor("page $index is shown") { shownPage() == index }

    private fun waitForBook() {
        waitFor("the book is shown") { model().state.value.let { it.page != null && !it.busy } }
        rule.waitForIdle()
    }

    private fun waitForTag(tag: String) =
        rule.waitUntil(TIMEOUT) { rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

    private fun tapPage(x: Float, y: Float) =
        rule.onNodeWithTag("page").performTouchInput { click(Offset(width * x, height * y)) }

    /** Turns forward by touch, one page at a time: touches faster than pages come are dropped. */
    private fun turnForward(times: Int, shown: () -> Int? = ::shownPage) = repeat(times) {
        val before = shown()!!
        tapPage(0.9f, 0.5f)
        rule.waitUntil(TIMEOUT) { shown() == before + 1 }
    }

    private fun openMenu() {
        tapPage(0.5f, 0.5f)
        // What a touch means is settled on the engine thread, a moment later.
        waitForTag("position")
    }

    @Test
    fun syncStatusFollowsTheOpenBookWithoutMovingItsPage() {
        val library = Library.inMemory(activity)
        val accounts = Accounts.of(library)
        val another = TestBook.write(File(activity.cacheDir, "other-sync-status.fb2"), title = "$title other")
        val id = runBlocking {
            accounts.signIn("https://books.example.com", "reader", "Reader", Tokens("access", Long.MAX_VALUE, "refresh", Long.MAX_VALUE), "3.8.0")
            val local = library.open(book, title, "")
            library.onServer(local.id, 7, 70)
            library.stateSent(local.id, local.stateChangedAt)
            local.id
        }
        var active by mutableStateOf(book)
        val reader = ReaderViewModel(activity.application, library) {}
        made = reader
        edgeToEdge()
        rule.setContent { MaterialTheme { ReaderScreen(active, onClose = {}, viewModel = reader) } }
        waitForBook()
        val page = reader.state.value.page!!
        val waiting = string(R.string.reader_sync_waiting)
        val signIn = string(R.string.reader_sync_sign_in)
        rule.onNodeWithContentDescription(waiting).assertDoesNotExist()

        runBlocking {
            library.addPageRead(id, 1, page.pageCount, 100, 8)
            library.addBookmark(id, page.xpointer, "", null)
        }
        waitFor("the book has changes waiting") { reader.state.value.syncStatus == ReaderSyncStatus.Waiting }
        rule.onNodeWithContentDescription(waiting).assertIsDisplayed()
        assertEquals(page.xpointer, reader.state.value.page?.xpointer)
        assertEquals(page.pageCount, reader.state.value.page?.pageCount)
        openMenu()
        rule.onNodeWithText(waiting).assertIsDisplayed()
        tapPage(0.5f, 0.5f)

        runBlocking {
            val marked = checkNotNull(library.book(id))
            library.marksSynced(id, marked.marksChangedAt)
            assertTrue("the page read is still pending", library.unsent(id))
            accounts.saveTokens(Tokens("", 0, "", 0))
        }
        waitFor("the session needs sign-in") { reader.state.value.syncStatus == ReaderSyncStatus.SignIn }
        rule.onNodeWithContentDescription(signIn).assertIsDisplayed()

        rule.runOnIdle { active = another }
        waitFor("the other book is shown") { reader.state.value.book?.title == "$title other" && reader.state.value.page != null }
        rule.onNodeWithContentDescription(signIn).assertDoesNotExist()
        rule.runOnIdle { active = book }
        waitFor("the first book still has a page read waiting") { reader.state.value.syncStatus == ReaderSyncStatus.SignIn }

        runBlocking { library.pageReadsSent(library.pageReadsToSend(10)) }
        waitFor("the queue clears after its last page read") { reader.state.value.syncStatus == null }
        rule.onNodeWithContentDescription(signIn).assertDoesNotExist()

        runBlocking {
            library.addPageRead(id, 1, page.pageCount, 200, 8)
            accounts.signOut()
        }
        rule.waitForIdle()
        rule.onNodeWithContentDescription(waiting).assertDoesNotExist()
        rule.onNodeWithContentDescription(signIn).assertDoesNotExist()
    }

    @Test
    fun syncIconFitsTheNarrowBottomMarginOnANightSpreadWithAFootnote() {
        val note = "Zebras on the plain"
        book = TestBook.write(File(activity.cacheDir, "sync-status-note.fb2"), title = title, note = "$note.")
        val library = Library.inMemory(activity)
        runBlocking {
            Accounts.of(library).signIn(
                "https://books.example.com", "reader", "Reader", Tokens("access", Long.MAX_VALUE, "refresh", Long.MAX_VALUE), "3.8.0",
            )
            val local = library.open(book, title, "")
            library.onServer(local.id, 7, 70)
            preferences.update { it.withScheme(ColorScheme.Night) }
        }
        val reader = ReaderViewModel(activity.application, library) {}
        made = reader
        edgeToEdge()
        rule.setContent {
            MaterialTheme {
                BoxWithConstraints {
                    Box(Modifier.height(maxHeight / 3)) {
                        ReaderScreen(book, onClose = {}, viewModel = reader)
                    }
                }
            }
        }
        waitFor("a night spread with pending changes is shown") {
            reader.state.value.let { !it.busy && it.page?.turnStep == 2 && it.syncStatus == ReaderSyncStatus.Waiting }
        }

        val page = rule.onNodeWithTag("page").fetchSemanticsNode().boundsInRoot
        val noteBounds = rule.onNodeWithText(note, substring = true).fetchSemanticsNode().boundsInRoot
        fun iconBounds() = rule.onNodeWithContentDescription(string(R.string.reader_sync_waiting))
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val icon = iconBounds()
        assertTrue("the icon sits below the footnote", icon.top >= noteBounds.bottom)
        assertTrue("the icon stays inside the page edge", icon.bottom < page.bottom && icon.right < page.right)

        val inset = (8 * activity.resources.displayMetrics.density).roundToInt()
        assertEquals("the 100% icon keeps its original inset", page.right - inset, icon.right, 1f)
        val firstPage = checkNotNull(reader.state.value.page)
        for (percent in listOf(90, 70, 80)) {
            runBlocking { preferences.update { it.copy(progressLineWidth = percent) } }
            waitFor("the progress line is set to $percent%") { reader.prefs.value.progressLineWidth == percent }
            val trackRight = page.center.x + (page.width - 2 * inset) * (percent / 200f)
            val narrowed = iconBounds()
            assertEquals("the sync icon follows the $percent% track endpoint", trackRight, narrowed.right, 1f)
            assertEquals("shortening the track keeps the icon below the footnote", icon.bottom, narrowed.bottom, 1f)
            assertTrue("shortening the track does not replace the page", firstPage === reader.state.value.page)
        }
        fun trackBounds() = rule.onNodeWithTag("reading-progress-track").fetchSemanticsNode().boundsInRoot
        fun clockBounds() = rule.onNodeWithTag("reading-progress-clock").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        for (percent in listOf(100, 70)) {
            runBlocking { preferences.update { it.copy(progressLineWidth = percent, showProgressClock = true) } }
            waitFor("the clock is enabled at $percent% width") {
                reader.prefs.value.let { it.showProgressClock && it.progressLineWidth == percent }
            }
            val track = trackBounds()
            val clock = clockBounds()
            val trackHalfWidth = (page.width - 2 * inset) * (percent / 200f)
            assertEquals("the left edge stays put", page.center.x - trackHalfWidth, track.left, 1f)
            assertEquals("the clock ends at the old right edge", page.center.x + trackHalfWidth, clock.right, 1f)
            val gap = (6 * activity.resources.displayMetrics.density).roundToInt()
            assertEquals("only the clock and its gap shorten the track", gap.toFloat(), clock.left - track.right, 1f)
            val sync = iconBounds()
            assertEquals("the icon follows the shorter track", track.right, sync.right, 1f)
            assertTrue("the icon stays clear of the note ($sync and $noteBounds)", sync.top >= noteBounds.bottom)
            assertTrue("the clock stays clear of the note ($clock and $noteBounds)", clock.top >= noteBounds.bottom)
            assertTrue("showing the clock does not replace the page", firstPage === reader.state.value.page)
        }
        val trackLeft = trackBounds().left
        val clockRight = clockBounds().right
        tapPage(0.9f, 0.5f)
        waitFor("the next spread is shown") { reader.state.value.page?.let { it.progress > firstPage.progress } == true }
        assertEquals("advancing the fill does not move the start of the track", trackLeft, trackBounds().left, 1f)
        assertEquals("the icon still follows the track", trackBounds().right, iconBounds().right, 1f)
        assertEquals("advancing the fill does not move the clock's right edge", clockRight, clockBounds().right, 1f)
    }

    // --- R1: the book opens, turns, and is found where it was left

    @Test
    fun bookOpensOnItsFirstPage() {
        show()
        waitForBook()
        assertEquals(0, shownPage())
        val pages = model().state.value.page!!.pageCount
        rule.onNodeWithContentDescription(string(R.string.page_description, 1, pages)).assertIsDisplayed()
    }

    @Test
    fun theRenderedPageExposesBookTextWithoutImageRecognition() {
        show()
        waitForBook()
        assertEquals(0, shownPage())
        val pages = model().state.value.page!!.pageCount
        rule.onNodeWithContentDescription(string(R.string.page_description, 1, pages)).assertIsDisplayed()

        // Ask for actual semantic text, not a content description or characters found in the bitmap.
        rule.onNodeWithText("Chapter 1, paragraph 1.", substring = true).assertIsDisplayed()
    }

    @Test
    fun androidAccessibilityTreeExposesTheChapterHeadingAndParagraph() {
        show()
        waitForBook()
        val automation = InstrumentationRegistry.getInstrumentation()
            .getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val previousFlags = automation.serviceInfo.flags
        fun flags(value: Int) {
            automation.serviceInfo = automation.serviceInfo.apply { flags = value }
        }
        fun AccessibilityNodeInfo.hasVisibleText(match: (AccessibilityNodeInfo) -> Boolean): Boolean =
            (isVisibleToUser && match(this)) || (0 until childCount).any { getChild(it)?.hasVisibleText(match) == true }
        try {
            flags(previousFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS)
            rule.waitUntil(TIMEOUT) {
                automation.windows.mapNotNull { it.root }.any { root ->
                    root.packageName?.toString() == activity.packageName &&
                        root.hasVisibleText { it.isHeading && it.text?.toString() == "Chapter 1" } &&
                        root.hasVisibleText { it.text?.startsWith("Chapter 1, paragraph 1.") == true }
                }
            }
        } finally {
            flags(previousFlags)
        }
    }

    @Test
    fun readingPageCanBeTurnedBothWaysUsingAccessibilityActions() {
        show()
        waitForBook()
        assertEquals(0, shownPage())
        val pages = model().state.value.page!!.pageCount
        assertTrue("the fixture needs more than two pages", pages > 2)
        val firstParagraph = rule.onNodeWithText("Chapter 1, paragraph 1.", substring = true)
        firstParagraph.assertIsDisplayed()

        fun actions(index: Int) = rule.onNodeWithContentDescription(string(R.string.page_description, index + 1, pages))
            .fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()

        val firstActions = actions(0)
        assertEquals("first page offers only the forward page action", 1, firstActions.size)
        val forward = firstActions.single()
        assertTrue(rule.runOnIdle { forward.action() })
        waitForPage(1)
        firstParagraph.assertDoesNotExist()

        val nextActions = actions(1)
        assertEquals("interior page offers both page actions", 2, nextActions.size)
        assertTrue(nextActions.any { it.label == forward.label })
        val backward = nextActions.single { it.label != forward.label }
        assertTrue(rule.runOnIdle { backward.action() })
        waitForPage(0)
        firstParagraph.assertIsDisplayed()
    }

    @Test
    fun androidAccessibilityOpensReaderControlsAndBackReturnsToTheSamePage() {
        show()
        waitForBook()
        val page = model().state.value.page!!
        val pageLabel = string(R.string.page_description, page.index + 1, page.pageCount)
        val settingsLabel = string(R.string.action_settings)
        val automation = InstrumentationRegistry.getInstrumentation()
            .getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val previousFlags = automation.serviceInfo.flags
        fun flags(value: Int) {
            automation.serviceInfo = automation.serviceInfo.apply { flags = value }
        }
        fun findNode(visibleOnly: Boolean = true, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
            fun search(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
                if ((!visibleOnly || node.isVisibleToUser) && match(node)) return node
                return (0 until node.childCount).firstNotNullOfOrNull { node.getChild(it)?.let(::search) }
            }
            return automation.windows.asSequence().mapNotNull { it.root }
                .filter { it.packageName?.toString() == activity.packageName }.firstNotNullOfOrNull(::search)
        }
        fun pageNode() = findNode { it.contentDescription?.toString() == pageLabel }
        fun paragraph() = findNode { it.text?.startsWith("Chapter 1, paragraph 1.") == true }
        fun settingsButton() = findNode { it.contentDescription?.toString() == settingsLabel && it.isClickable }
        fun waitForProjection(phase: String, condition: () -> Boolean) {
            try {
                rule.waitUntil(TIMEOUT, condition)
            } catch (failure: ComposeTimeoutException) {
                val label = findNode(visibleOnly = false) { it.contentDescription?.toString() == settingsLabel }
                val labelBounds = label?.let { node -> Rect().also(node::getBoundsInScreen) }
                val labelVisible = label?.isVisibleToUser
                val labelClickable = label?.isClickable
                val parentClickable = label?.parent?.isClickable
                val projectionMatches = settingsButton() != null
                val paragraphProjected = paragraph() != null
                // refresh() asks the provider directly. It is a diagnostic, not a way to pass the wait.
                val labelRefreshed = label?.refresh()
                val refreshedBounds = label?.let { node -> Rect().also(node::getBoundsInScreen) }
                val menuComposed = rule.onAllNodesWithTag("position").fetchSemanticsNodes().isNotEmpty()
                val paragraphComposed = rule.onAllNodesWithText("Chapter 1, paragraph 1.", substring = true)
                    .fetchSemanticsNodes().isNotEmpty()
                throw AssertionError(
                    "$phase: menuComposed=$menuComposed paragraphComposed=$paragraphComposed " +
                        "menuButtonInAndroid=$projectionMatches paragraphInAndroid=$paragraphProjected " +
                        "settingsLabelInAndroid=${label != null} labelVisible=$labelVisible labelBounds=$labelBounds " +
                        "labelClickable=$labelClickable parentClickable=$parentClickable " +
                        "labelRefreshed=$labelRefreshed refreshedVisible=${label?.isVisibleToUser} " +
                        "refreshedBounds=$refreshedBounds " +
                        "activityFocused=${rule.runOnUiThread { activity.hasWindowFocus() }}",
                    failure,
                )
            }
        }
        try {
            flags(previousFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS)
            rule.waitUntil(TIMEOUT) { pageNode() != null && paragraph() != null }
            assertTrue(
                "the visible page exposes a click to open reader controls",
                pageNode()?.actionList?.any { it.id == AccessibilityNodeInfo.ACTION_CLICK } == true,
            )
            assertTrue(pageNode()?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
            waitForProjection("after the Android click") { settingsButton() != null && paragraph() == null }

            // Back is also the global action exposed by Android to accessibility services.
            rule.waitUntil(TIMEOUT) { rule.runOnUiThread { activity.hasWindowFocus() } }
            assertTrue(automation.performGlobalAction(GLOBAL_ACTION_BACK))
            waitForProjection("after Android Back") { settingsButton() == null && paragraph() != null && pageNode() != null }
            assertEquals("returning from the controls keeps the reading location", page.xpointer, model().state.value.page?.xpointer)
        } finally {
            flags(previousFlags)
        }
    }

    @Test
    fun readingMenuOffersAnExplicitReadAloudAction() {
        show()
        waitForBook()
        openMenu()
        rule.onNodeWithTag("readAloud").assertIsDisplayed()
    }

    @Test
    fun theReadAloudActionRequestsRealBookTextAndStopInvalidatesTheSource() {
        var request: SpeechRequest? = null
        val local = ReaderViewModel(activity.application, Library.get(activity),
            startSpeechService = { _, run -> request = run }, bookOpened = {})
        try {
            edgeToEdge()
            rule.setContent { MaterialTheme { ReaderScreen(book, onClose = {}, viewModel = local) } }
            rule.waitUntil(TIMEOUT) { local.state.value.page != null && !local.state.value.busy }
            openMenu()
            assertNull("opening a book must not start speech", request)
            rule.onNodeWithTag("readAloud").performClick()
            val run = rule.runOnIdle { checkNotNull(request) }
            val first = runBlocking { checkNotNull(run.load(run.start, 4000)) }
            assertTrue(first.range.text.isNotBlank())
            rule.runOnIdle { local.speechCommand(SpeechCommand.Stop) }
            assertNull("old speech cannot fetch another chunk after Stop", runBlocking { run.load(run.start, 4000) })
            assertFalse("old speech cannot move the reader after Stop", runBlocking { run.moveTo(first.range.start) })
        } finally {
            rule.runOnIdle { local.close() }
        }
    }

    @Test
    fun changingTheSpeechEngineDuringPlaybackUsesTheNewSelection() {
        runBlocking {
            preferences.update {
                it.copy(
                    readAloudEngine = ReadAloudEngine.External,
                    externalTtsUrl = "https://tts.local",
                    externalTtsKey = "sk-test",
                )
            }
        }
        val requests = mutableListOf<SpeechRequest>()
        val local = ReaderViewModel(activity.application, Library.get(activity),
            startSpeechService = { _, run ->
                requests += run
                run.state.value = SpeechState(SpeechPhase.Playing)
            }, bookOpened = {})
        try {
            edgeToEdge()
            rule.setContent { MaterialTheme { ReaderScreen(book, onClose = {}, viewModel = local) } }
            rule.waitUntil(TIMEOUT) { local.state.value.page != null && !local.state.value.busy }
            openMenu()
            rule.onNodeWithTag("readAloud").performClick()
            rule.waitUntil(TIMEOUT) { requests.size == 1 }
            assertEquals("https://tts.local", requests.single().externalTts?.baseUrl)

            rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
            rule.onNodeWithTag("read-aloud-settings-open").performScrollTo().performClick()
            waitForTag("read-aloud-settings-sheet")
            rule.onNodeWithTag("read-aloud-engine").performScrollTo().performClick()
            rule.onNodeWithText(string(R.string.speech_engine_device)).performClick()
            assertNull("the external source is cut off before the preference write finishes", runBlocking { requests[0].load(requests[0].start, 4000) })
            rule.waitUntil(TIMEOUT) { requests.size == 2 }
            assertNull("Device must take effect before the restart", requests[1].externalTts)

            rule.waitUntil(TIMEOUT) { local.prefs.value.readAloudEngine == ReadAloudEngine.Device }
            rule.onNodeWithTag("read-aloud-engine").performScrollTo().performClick()
            rule.onNodeWithText(string(R.string.speech_engine_external)).performClick()
            rule.waitUntil(TIMEOUT) { requests.size == 3 }
            assertEquals("External must take effect before the restart", "https://tts.local", requests[2].externalTts?.baseUrl)
        } finally {
            rule.runOnIdle { local.close() }
        }
    }

    @Test
    fun readAloudSettingsHaveTheirOwnSheetAndKeepExternalFieldsConditional() {
        val detected = """{"base":"https://tts.local","path":"/v1/audio/speech","model":"tts-1","voice":"alloy","kind":"raw","field":"","voices":["alloy","nova"]}"""
        runBlocking { preferences.update { it.copy(externalTtsDetected = detected) } }
        show()
        waitForBook()
        openMenu()
        rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
        rule.onNodeWithTag("read-aloud-settings-open").performScrollTo().performClick()
        waitForTag("read-aloud-settings-sheet")
        rule.onNodeWithTag("read-aloud-engine").assertIsDisplayed()
        rule.onAllNodesWithTag("external-tts-url").assertCountEquals(0)
        rule.onAllNodesWithTag("external-tts-key").assertCountEquals(0)

        rule.onNodeWithTag("read-aloud-engine").performClick()
        rule.onNodeWithText(string(R.string.speech_engine_external)).performClick()
        waitForTag("external-tts-url")
        rule.onNodeWithTag("external-tts-url").performTextInput("https://tts.local")
        rule.onNodeWithTag("external-tts-url").performImeAction()
        rule.onNodeWithTag("external-tts-key").performTextInput("sk-test")
        rule.onNodeWithTag("external-tts-key").performImeAction()
        rule.onNodeWithTag("external-tts-voice").performClick()
        rule.onNodeWithText("nova").performClick()
        waitFor("every speech setting is stored") {
            model().prefs.value.let {
                it.readAloudEngine == ReadAloudEngine.External && it.externalTtsUrl == "https://tts.local" &&
                    it.externalTtsKey == "sk-test" && it.externalTtsVoice == "nova"
            }
        }

        rule.onNodeWithTag("read-aloud-engine").performClick()
        rule.onNodeWithText(string(R.string.speech_engine_device)).performClick()
        rule.waitUntil(TIMEOUT) { model().prefs.value.readAloudEngine == ReadAloudEngine.Device }
        rule.onAllNodesWithTag("external-tts-url").assertCountEquals(0)
        rule.onAllNodesWithTag("external-tts-key").assertCountEquals(0)
    }

    @Test
    fun spokenTextHighlightingIsAnIndependentOptInWhileReadingAloud() {
        var request: SpeechRequest? = null
        val playing = SpeechState(SpeechPhase.Playing)
        val local = ReaderViewModel(activity.application, Library.get(activity),
            startSpeechService = { _, run ->
                request = run
                run.state.value = playing
            }, bookOpened = {})
        try {
            edgeToEdge()
            rule.setContent { MaterialTheme { ReaderScreen(book, onClose = {}, viewModel = local) } }
            rule.waitUntil(TIMEOUT) { local.state.value.page != null && !local.state.value.busy }
            openMenu()
            rule.onNodeWithTag("readAloud").performClick()
            val run = rule.runOnIdle { checkNotNull(request) }
            rule.waitUntil(TIMEOUT) { local.speech.value == playing }

            val highlight = rule.onNodeWithTag("speech-highlight-switch")
            highlight.assertIsDisplayed().assertIsOff()
            highlight.performClick()
            highlight.assertIsOn()
            highlight.performClick()
            highlight.assertIsOff()

            rule.runOnIdle {
                assertEquals(playing, local.speech.value)
                assertTrue("Changing the highlight must not restart speech", request === run)
            }
        } finally {
            rule.runOnIdle { local.close() }
        }
    }

    @Test
    fun theCurrentSpeechChunkIsPaintedOverItsOwnTextOnly() {
        var request: SpeechRequest? = null
        val local = ReaderViewModel(activity.application, Library.get(activity),
            startSpeechService = { _, run -> request = run }, bookOpened = {})
        try {
            edgeToEdge()
            rule.setContent { MaterialTheme { ReaderScreen(book, onClose = {}, viewModel = local) } }
            rule.waitUntil(TIMEOUT) { local.state.value.page != null && !local.state.value.busy }
            openMenu()
            rule.onNodeWithTag("readAloud").performClick()
            val run = rule.runOnIdle { checkNotNull(request) }
            val page = checkNotNull(local.state.value.page)
            val heading = page.readingBlocks.single { it.heading && it.text == "Chapter 1" }
            val paragraph = page.readingBlocks.first { it.text.startsWith("Chapter 1, paragraph 1.") }
            val span = runBlocking { checkNotNull(run.load(heading.anchor, 80)) }
            assertEquals("the audio source must return just the visible heading", heading.text, span.range.text.trim())
            assertTrue(runBlocking { run.moveTo(span.range.start) })
            val playing = SpeechState(SpeechPhase.Playing, chunk = SpeechChunk(span.range.start, span.range.end))
            rule.runOnIdle { run.state.value = playing }
            rule.waitUntil(TIMEOUT) { local.speech.value == playing }
            rule.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
            rule.waitUntil(TIMEOUT) { rule.onAllNodesWithTag("position").fetchSemanticsNodes().isEmpty() }

            fun pixels() = rule.onNodeWithTag("page").captureToImage().toPixelMap()
            val off = pixels()
            val shown = checkNotNull(local.state.value.page)
            assertEquals(page.index, shown.index)
            val crop = (shown.bitmap.width - off.width) / 2
            fun changes(after: PixelMap, block: ReadingBlock): Int {
                assertEquals(off.width, after.width)
                assertEquals(off.height, after.height)
                val left = (block.left - crop).coerceAtLeast(0)
                val right = (block.right - crop).coerceAtMost(off.width)
                val top = block.top.coerceAtLeast(0)
                val bottom = block.bottom.coerceAtMost(off.height)
                assertTrue("fixture text must be inside the captured page", left < right && top < bottom)
                return (top until bottom).sumOf { y ->
                    (left until right).count { x -> off[x, y].toArgb() != after[x, y].toArgb() }
                }
            }

            local.updatePrefs { it.copy(highlightSpokenText = true) }
            rule.waitUntil(TIMEOUT) { local.prefs.value.highlightSpokenText }
            var painted = off
            try {
                rule.waitUntil(5_000) {
                    painted = pixels()
                    changes(painted, heading) > 0
                }
            } catch (e: ComposeTimeoutException) {
                throw AssertionError("the active speech chunk must change pixels over the spoken heading", e)
            }
            assertEquals("the unspoken paragraph is not tinted", 0, changes(painted, paragraph))
            assertTrue("the displayed page is not rebuilt to tint the spoken chunk", shown === local.state.value.page)
            assertEquals(playing, local.speech.value)
        } finally {
            rule.runOnIdle { local.close() }
        }
    }

    @Test
    fun mappedSpeechOnEachLeafUsesTheDisplayedLayoutAndDiscardsTheOldViewport() {
        runBlocking { preferences.update { it.copy(twoPagesInLandscape = true, highlightSpokenText = true) } }
        var request: SpeechRequest? = null
        val local = ReaderViewModel(activity.application, Library.get(activity),
            startSpeechService = { _, run -> request = run }, bookOpened = {})
        val wide = Viewport(960, 540, 1f, 160)
        try {
            rule.runOnUiThread {
                local.setViewport(wide)
                local.open(book)
            }
            rule.waitUntil(TIMEOUT) { local.state.value.page?.turnStep == 2 && !local.state.value.busy }
            val shown = checkNotNull(local.state.value.page)
            val middle = shown.bitmap.width / 2
            val sentence = "The quick brown fox jumps over the lazy dog while the engine lays out this line."
            val paragraphs = shown.readingBlocks.filter { it.text.startsWith("Chapter 1, paragraph ") && sentence in it.text }
            val left = paragraphs.first { it.right <= middle }
            val right = paragraphs.first { it.left >= middle }
            rule.runOnUiThread { local.startSpeech() }
            val run = rule.runOnUiThread { checkNotNull(request) }
            val map = checkNotNull(run.mapTiming)
            val samples = ArrayList<Long>()
            for ((block, isLeft) in listOf(left to true, right to false)) {
                val span = runBlocking { checkNotNull(run.load(block.anchor, 2_000)) }
                val from = span.range.text.indexOf(sentence)
                assertTrue("the submitted paragraph includes the visible sentence", from > 0)
                repeat(6) { attempt ->
                    val startNs = System.nanoTime()
                    val chunk = runBlocking { checkNotNull(map(span, from, from + sentence.length)) }
                    rule.runOnUiThread { run.state.value = SpeechState(SpeechPhase.Playing, chunk = chunk) }
                    val rects = runBlocking { local.speechRects(shown, chunk) }
                    if (attempt > 0) samples += System.nanoTime() - startNs
                    assertTrue("sentence on ${if (isLeft) "left" else "right"} leaf has visible rectangles", rects.isNotEmpty())
                    assertTrue("all rectangles stay on the sentence's leaf", rects.all { rect ->
                        rect.left >= 0 && rect.right <= shown.bitmap.width && rect.top >= 0 && rect.bottom <= shown.bitmap.height &&
                            (if (isLeft) rect.right <= middle else rect.left >= middle)
                    })
                    assertTrue("timing did not replace the displayed bitmap or change pages", shown === local.state.value.page)
                }
            }
            val sorted = samples.sorted()
            println("Speech mapping and geometry (includes dispatch, excludes synthesis and Compose): n=${sorted.size}, " +
                "median_us=${sorted[sorted.size / 2] / 1_000}, max_us=${sorted.last() / 1_000}")
            val current = checkNotNull(run.state.value.chunk)
            rule.runOnUiThread { local.setViewport(wide.copy(width = wide.height, height = wide.width)) }
            rule.waitUntil(TIMEOUT) { local.state.value.page?.turnStep == 1 && !local.state.value.busy }
            assertTrue("outgoing spread can no longer return overlay geometry", runBlocking { local.speechRects(shown, current) }.isEmpty())
            assertEquals("viewport changes do not restart speech", run, rule.runOnUiThread { request })
        } finally {
            rule.runOnUiThread { local.close() }
        }
    }

    @Test
    fun aManualPageTurnRetargetsThePlayingReadAloudSession() {
        val requests = mutableListOf<SpeechRequest>()
        val turns = mutableListOf<Deferred<String?>>()
        val playing = SpeechState(SpeechPhase.Playing, rate = 1.25f)
        val local = ReaderViewModel(activity.application, Library.get(activity),
            startSpeechService = { _, run ->
                requests += run
                run.state.value = playing
                run.followPageTurn = { turns += it }
            }, bookOpened = {})
        try {
            edgeToEdge()
            rule.setContent { MaterialTheme { ReaderScreen(book, onClose = {}, viewModel = local) } }
            rule.waitUntil(TIMEOUT) { local.state.value.page != null && !local.state.value.busy }
            val first = checkNotNull(local.state.value.page)
            assertEquals(0, first.index)
            openMenu()
            rule.onNodeWithTag("readAloud").performClick()
            val run = rule.runOnIdle { requests.single() }
            rule.waitUntil(TIMEOUT) { local.speech.value == playing }

            rule.runOnIdle { local.turn(1) }
            rule.waitUntil(TIMEOUT) { local.state.value.page?.index == first.turnStep }
            assertEquals("turning a page must not end the playing session", playing, local.speech.value)
            val target = rule.runOnIdle {
                assertEquals(listOf(run), requests)
                turns.single()
            }
            rule.waitUntil(TIMEOUT) { target.isCompleted }
            val destination = checkNotNull(local.state.value.page).xpointer
            assertTrue("the fixture must have distinct positions on the two pages", first.xpointer != destination)
            assertEquals("speech must seek to the actual new page", destination, runBlocking { target.await() })
            assertNotNull("the original speech source must remain usable", runBlocking { run.load(destination, 2000) })
        } finally {
            rule.runOnIdle { local.close() }
        }
    }

    @Test
    fun touchingTheRightPartTurnsForwardAndTheLeftPartBack() {
        show()
        waitForBook()
        tapPage(0.9f, 0.5f)
        waitForPage(1)
        tapPage(0.9f, 0.9f)
        waitForPage(2)
        tapPage(0.1f, 0.5f)
        waitForPage(1)
    }

    @Test
    fun swipingTurnsThePage() {
        show()
        waitForBook()
        rule.onNodeWithTag("page").performTouchInput { swipeLeft() }
        waitForPage(1)
        rule.onNodeWithTag("page").performTouchInput { swipeRight() }
        waitForPage(0)
    }

    @Test
    fun withVerticalTurningSwipingUpGoesForward() {
        runBlocking { preferences.update { it.copy(pageTurn = PageTurn.Vertical) } }
        show()
        waitForBook()
        rule.onNodeWithTag("page").performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.2f) }
        waitForPage(1)
        rule.onNodeWithTag("page").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        assertEquals("a sideways swipe does nothing then", 1, shownPage())
    }

    @Test
    fun aSwipeFromTheBottomEdgeLeavesThePlaceAndTheBrightness() {
        runBlocking { preferences.update { it.copy(pageTurn = PageTurn.Vertical, brightnessGesture = true) } }
        show()
        waitForBook()
        rule.onNodeWithTag("page").performTouchInput { swipeUp() }
        rule.onNodeWithTag("page").performTouchInput { swipe(Offset(width * 0.05f, bottom), Offset(width * 0.05f, height * 0.5f), 200) }
        rule.waitForIdle()
        assertEquals("the place stays", 0, shownPage())
        assertNull("the brightness stays", model().prefs.value.brightness)
    }

    @Test
    fun theMenuShowsTheSystemBarsWithoutLayingTheBookOutAgain() {
        show()
        waitForBook()
        fun barShown() = ViewCompat.getRootWindowInsets(activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.navigationBars()) == true
        fun clockShown() = ViewCompat.getRootWindowInsets(activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.statusBars()) == true
        val before = model().state.value.page
        rule.waitUntil(TIMEOUT) { !barShown() && !clockShown() }
        openMenu()
        rule.waitUntil(TIMEOUT) { barShown() && clockShown() }
        assertFalse("no scrim of the system under the buttons", activity.window.isNavigationBarContrastEnforced)
        @Suppress("DEPRECATION")
        assertFalse("no scrim of the system under the clock", activity.window.isStatusBarContrastEnforced)
        tapPage(0.5f, 0.5f)
        rule.waitUntil(TIMEOUT) { !barShown() && !clockShown() }
        assertEquals("the page is the same", before?.pageCount, model().state.value.page?.pageCount)
    }

    @Test
    fun theStatusBarAndProgressClockCanBeEnabledIndependentlyAndStaySaved() {
        show()
        waitForBook()
        fun insets() = ViewCompat.getRootWindowInsets(activity.window.decorView)
        val status = WindowInsetsCompat.Type.statusBars()
        val navigation = WindowInsetsCompat.Type.navigationBars()
        val clock = rule.onNodeWithTag("reading-progress-clock")
        fun expectBars(statusShown: Boolean, navigationShown: Boolean) {
            rule.waitUntil(TIMEOUT) {
                insets()?.let { it.isVisible(status) == statusShown && it.isVisible(navigation) == navigationShown } == true
            }
        }
        expectBars(statusShown = false, navigationShown = false)
        clock.assertDoesNotExist()

        openMenu()
        rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
        rule.onNodeWithTag("screen-controls-open").performScrollTo().performClick()
        rule.onNodeWithTag("reading-status-bar-switch").performScrollTo().assertIsOff()
        rule.onNodeWithTag("progress-clock-switch").performScrollTo().assertIsOff().performClick().assertIsOn()
        rule.onNodeWithTag("settings-back").performClick()
        waitForTag("settings")
        rule.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
        clock.assertIsDisplayed()
        expectBars(statusShown = false, navigationShown = false)
        val now = System.currentTimeMillis()
        val format = DateFormat.getTimeFormat(activity)
        val clockText = clock.fetchSemanticsNode().config[SemanticsProperties.Text].single().text
        assertTrue(clockText in listOf(format.format(Date(now)), format.format(Date(now - 60_000))))

        runBlocking { preferences.update { it.copy(showReadingStatusBar = true, showProgressClock = false) } }
        expectBars(statusShown = true, navigationShown = false)
        clock.assertDoesNotExist()
        val statusBottom = checkNotNull(insets()).getInsets(status).top
        assertTrue("the page starts below the status bar", rule.onNodeWithTag("page").fetchSemanticsNode().boundsInRoot.top >= statusBottom)
        fun lightIcons() = WindowCompat.getInsetsController(activity.window, activity.window.decorView).isAppearanceLightStatusBars
        assertTrue("the light reading page has dark status icons", lightIcons())
        runBlocking { preferences.update { it.withScheme(ColorScheme.Night).copy(showProgressClock = true) } }
        waitFor("the night page and its light status icons are shown") { !lightIcons() }
        clock.assertIsDisplayed()
        waitForBook()

        val page = model().state.value.page
        openMenu()
        expectBars(statusShown = true, navigationShown = true)
        assertTrue("the light menu has dark status icons", lightIcons())
        tapPage(0.5f, 0.5f)
        expectBars(statusShown = true, navigationShown = false)
        assertTrue("opening the menu keeps the page layout", page === model().state.value.page)

        rule.activityRule.scenario.recreate()
        show()
        waitForBook()
        expectBars(statusShown = true, navigationShown = false)
        clock.assertIsDisplayed()
    }

    @Test
    fun rotationKeepsTheBookOpenAtItsPlace() {
        show()
        waitForBook()
        turnForward(2)
        val position = model().state.value.page!!.xpointer

        rule.activityRule.scenario.recreate()
        show()
        waitForBook()
        rule.waitUntil(TIMEOUT) { model().state.value.page?.xpointer == position }
        assertEquals(2, shownPage())
    }

    @Test
    fun resizingTheScreenKeepsThePlaceAndTheControls() {
        var inset by mutableStateOf(0.dp)
        edgeToEdge()
        rule.setContent {
            MaterialTheme { Box(Modifier.padding(bottom = inset)) { ReaderScreen(book, onClose = {}) } }
        }
        waitForBook()
        turnForward(3)
        val height = model().state.value.page!!.bitmap.height

        // As a split screen or a keyboard would: the area shrinks and comes back.
        repeat(4) {
            inset = 120.dp
            rule.waitUntil(TIMEOUT) { model().state.value.page!!.bitmap.height < height }
            inset = 0.dp
            rule.waitUntil(TIMEOUT) { model().state.value.page!!.bitmap.height == height }
        }
        assertEquals("back on the page the reader was at", 3, shownPage())

        tapPage(0.9f, 0.5f)
        waitForPage(4)
        openMenu()
    }

    @Test
    fun touchingTheMiddleShowsTheMenuWithTitleAndPosition() {
        show()
        waitForBook()
        openMenu()
        val pages = model().state.value.page!!.pageCount
        rule.onNodeWithTag("position").assertTextEquals(string(R.string.page_of, 1, pages))
        rule.onNodeWithText(title).assertIsDisplayed()
        rule.onNodeWithTag("chapter").assertTextEquals("Chapter 1")

        tapPage(0.5f, 0.2f)
        // What a touch means is settled on the engine thread, a moment later.
        waitFor("the menu is closed") { rule.onAllNodesWithTag("position").fetchSemanticsNodes().isEmpty() }
        assertEquals("the touch that closed the menu did not turn the page", 0, shownPage())
    }

    @Test
    fun touchThatMissesAButtonOfTheMenuStaysOnTheMenu() {
        show()
        waitForBook()
        openMenu()
        // On the title, between the buttons: not a button, and not the page either.
        rule.onNodeWithTag("top-bar").performTouchInput { click(Offset(width * 0.4f, height * 0.5f)) }
        rule.onNodeWithTag("position").performTouchInput { click() }
        rule.waitForIdle()
        rule.onNodeWithTag("position").assertIsDisplayed()
        assertEquals(0, shownPage())

        rule.onNodeWithContentDescription(string(R.string.action_contents)).performClick()
        rule.onNodeWithText("Chapter 3").assertIsDisplayed()
    }

    @Test
    fun otherTurnSchemesFollowTheirOwnZones() {
        runBlocking { preferences.update { it.copy(tapScheme = TapScheme.TopBottom) } }
        show()
        waitForBook()
        tapPage(0.1f, 0.9f)
        waitForPage(1)
        tapPage(0.9f, 0.2f)
        waitForPage(0)

        runBlocking { preferences.update { it.copy(tapScheme = TapScheme.Off) } }
        rule.waitUntil(TIMEOUT) { model().prefs.value.tapScheme == TapScheme.Off }
        tapPage(0.9f, 0.9f)
        rule.waitForIdle()
        assertEquals("touches do not turn pages when switched off", 0, shownPage())
    }

    @Test
    fun contentsLeadToAChapterAndBackReturns() {
        show()
        waitForBook()
        openMenu()
        rule.onNodeWithContentDescription(string(R.string.action_contents)).performClick()
        rule.onNodeWithText("Chapter 3").performClick()

        val third = model().state.value.toc[2]
        waitForPage(third.page)
        assertEquals("Chapter 3", model().state.value.chapter?.title)

        rule.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
        waitForPage(0)
        assertTrue("nothing left to return to", !model().state.value.canGoBack)
    }

    @Test
    fun warmFilterTintsThePageDuringItsHours() {
        show()
        waitForBook()
        fun corner() = rule.onNodeWithTag("page").captureToImage().toPixelMap()[2, 2]
        assertEquals("a white page before", 1f, corner().blue, 0.02f)
        val hour = LocalTime.now().hour * 60
        model().updatePrefs { it.copy(warmFilter = true, warmFromMinute = hour, warmToMinute = (hour + 120) % (24 * 60), warmStrength = 5) }
        rule.waitUntil(TIMEOUT) { corner().blue < 0.5f }
        val tinted = corner()
        assertEquals("the page keeps its red", 1f, tinted.red, 0.02f)
        assertTrue("and loses more blue than green: $tinted", tinted.blue < tinted.green && tinted.green < 0.8f)
    }

    @Test
    fun darkerWithoutFlickerDarkensThePageBelowTheFloor() {
        show()
        waitForBook()
        fun corner() = rule.onNodeWithTag("page").captureToImage().toPixelMap()[2, 2]
        assertEquals("a white page before", 1f, corner().red, 0.02f)
        model().updatePrefs { it.copy(brightnessGesture = true, brightness = 0.01f, dimBelowFlicker = true) }
        rule.waitUntil(TIMEOUT) { corner().red < 0.5f }
        assertEquals("the page gives up four fifths of its light", 1f - Dimming.MAX_DIM, corner().red, 0.03f)
        assertEquals("the backlight stays at the floor", Dimming.FLOOR, activity.window.attributes.screenBrightness, 0.001f)
    }

    @Test
    fun fontTrialShowsEachFontAndTakesTheFastest() {
        show()
        waitForBook()
        openMenu()
        rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
        rule.onNodeWithTag("font-trial-open").performScrollTo().performClick()
        rule.waitUntil(TIMEOUT) { model().state.value.fontTrial?.page != null }
        val faces = model().state.value.fontTrial!!.faces
        assertTrue("fonts to compare: $faces", faces.size >= 2)
        for (step in faces.indices) {
            rule.waitUntil(TIMEOUT) { model().state.value.fontTrial?.let { it.step == step && it.page != null } == true }
            rule.onNodeWithTag("font-trial-next").performClick()
        }
        rule.waitUntil(TIMEOUT) { model().state.value.fontTrial?.done == true }
        val trial = model().state.value.fontTrial!!
        assertEquals(faces, trial.results.map { it.first })
        rule.onNodeWithTag("font-trial-use").performClick()
        rule.waitUntil(TIMEOUT) { model().prefs.value.fontFace == trial.fastest && model().state.value.fontTrial == null }
    }

    @Test
    fun choosingReadingColorsSetsThePairForAutomaticSwitching() {
        runBlocking { preferences.update { ReaderPrefs() } }
        show()
        waitForBook()
        openMenu()
        rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
        fun choose(from: ColorScheme, to: ColorScheme) {
            rule.onNodeWithText(string(from.schemeLabel())).performClick()
            rule.onNodeWithText(string(to.schemeLabel())).performScrollTo().performClick()
            waitFor("chose $to") { model().prefs.value.colorScheme == to }
        }
        choose(ColorScheme.Day, ColorScheme.Paper)
        choose(ColorScheme.Paper, ColorScheme.WarmNight)
        choose(ColorScheme.WarmNight, ColorScheme.Sepia)
        model().updatePrefs { it.copy(schemeMode = SchemeMode.Light) }
        rule.waitUntil(TIMEOUT) { model().prefs.value.schemeMode == SchemeMode.Light }
        model().onLight(2f)
        waitFor("the dark room selects warm text on black") {
            model().prefs.value.colorScheme == ColorScheme.WarmNight &&
                model().state.value.page?.bitmap?.getPixel(2, 2) == 0xFF000000.toInt()
        }
        assertEquals(ColorScheme.Sepia, model().prefs.value.dayScheme)
    }

    @Test
    fun aDarkRoomTurnsThePageDarkUntilTheReaderChoosesByHand() {
        show()
        waitForBook()
        model().updatePrefs { it.copy(schemeMode = SchemeMode.Light) }
        rule.waitUntil(TIMEOUT) { model().prefs.value.schemeMode == SchemeMode.Light }
        model().onLight(2f)
        waitFor("the room is dark: the page goes dark after the level holds") { model().prefs.value.colorScheme == ColorScheme.Night }
        // The page is redrawn in the new colours; touches made meanwhile are dropped.
        val night = 0xFF000000.toInt() or ReaderViewModel.colorsOf(ColorScheme.Night).background
        waitFor("the page is drawn at night") { model().state.value.page?.bitmap?.getPixel(2, 2) == night }
        waitForBook()
        // The reader takes the light scheme back by the corner: the light around decides nothing more for this book.
        tapPage(0.05f, 0.03f)
        waitFor("the scheme is Day by hand") { model().prefs.value.colorScheme == ColorScheme.Day }
        assertEquals("the hand choice is visible in the settings", SchemeMode.Manual, model().prefs.value.schemeMode)
        assertEquals("and stored", SchemeMode.Manual, runBlocking { preferences.prefs.first() }.schemeMode)
        model().onLight(1f)
        Thread.sleep(LightSensorSwitch.HOLD_MILLIS + 1_000)
        assertEquals(ColorScheme.Day, model().prefs.value.colorScheme)
    }

    @Test
    fun theNightScheduleRepaintsTheCurrentPageUntilTheReaderChoosesByHand() {
        show()
        waitForBook()
        tapPage(0.9f, 0.5f)
        waitFor("the next page is shown") { shownPage() == 1 }
        val before = model().state.value.page!!.xpointer
        val hour = LocalTime.now().hour
        model().updatePrefs {
            it.copy(schemeMode = SchemeMode.Schedule, nightFromMinute = ((hour + 23) % 24) * 60, nightToMinute = ((hour + 2) % 24) * 60)
        }
        val night = 0xFF000000.toInt() or ReaderViewModel.colorsOf(ColorScheme.Night).background
        waitFor("the schedule paints the page dark") { model().state.value.page?.bitmap?.getPixel(2, 2) == night }
        assertEquals(1, shownPage())
        assertEquals(before, model().state.value.page!!.xpointer)
        waitForBook()
        tapPage(0.05f, 0.03f)
        waitFor("the manual choice returns to Day") { model().prefs.value.colorScheme == ColorScheme.Day }
        assertEquals(SchemeMode.Manual, model().prefs.value.schemeMode)
        model().onClock(currentMinuteOfDay())
        rule.waitForIdle()
        assertEquals(ColorScheme.Day, model().prefs.value.colorScheme)
    }

    @Test
    fun topLeftCornerSwitchesDayAndNight() {
        show()
        waitForBook()
        tapPage(0.05f, 0.03f)
        waitFor("the scheme is Night") { model().prefs.value.colorScheme == ColorScheme.Night }
        // The page is redrawn in the new colours; touches made meanwhile are dropped.
        val night = 0xFF000000.toInt() or ReaderViewModel.colorsOf(ColorScheme.Night).background
        waitFor("the page is drawn at night") { model().state.value.page?.bitmap?.getPixel(2, 2) == night }
        waitForBook()
        tapPage(0.05f, 0.03f)
        waitFor("the scheme is Day again") { model().prefs.value.colorScheme == ColorScheme.Day }
        assertEquals(0, shownPage())
    }

    @Test
    fun searchListsMatchesAndGoesToTheOneChosen() {
        show()
        waitForBook()
        openMenu()
        rule.onNodeWithContentDescription(string(R.string.action_search)).performClick()
        rule.onNodeWithTag("search-field").performTextInput(TestBook.RARE_WORD)
        rule.onNodeWithTag("search-field").performImeAction()

        rule.waitUntil(TIMEOUT) { model().state.value.search.hits != null }
        val hit = model().state.value.search.hits!!.single()
        rule.onNodeWithText(string(R.string.search_found, 1)).assertIsDisplayed()
        rule.onNodeWithTag("search-results").performTouchInput { click(Offset(width / 2f, 40f)) }
        waitForPage(hit.page)
        assertEquals("Chapter 2", model().state.value.chapter?.title)
    }

    @Test
    fun screenControlsOfferTheManualRulerOffByDefault() {
        show()
        waitForBook()
        openMenu()
        rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
        rule.onNodeWithTag("reading-ruler-switch").assertDoesNotExist()
        rule.onNodeWithTag("screen-controls-open").performScrollTo().performClick()
        rule.onNodeWithTag("reading-ruler-switch").performScrollTo().assertIsDisplayed().assertIsOff()
    }

    @Test
    fun aShorterProgressLineCentersItsTrackFillAndChapterMarksAndStaysSaved() {
        show()
        waitForBook()
        val firstPage = checkNotNull(model().state.value.page)
        val density = activity.resources.displayMetrics.density
        fun pixels() = rule.onNodeWithTag("page").captureToImage().toPixelMap()
        fun PixelMap.onLine(x: Int): Int = this[x, height - (3 * density).roundToInt()].toArgb()

        val full = pixels()
        val outside = full.width / 10
        val background = full.onLine(1)
        assertTrue("the default track reaches the sides", full.onLine(outside) != background)
        assertTrue("the default track reaches both sides", full.onLine(full.width - outside) != background)

        openMenu()
        rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
        rule.onNodeWithTag("screen-controls-open").performScrollTo().performClick()
        rule.onNodeWithTag("progress-line-width").performScrollTo().assertTextEquals(
            string(R.string.setting_progress_line_width).uppercase(), string(R.string.percent, 100),
        ).performClick()
        rule.onNodeWithText(string(R.string.percent, 70)).performClick()
        waitFor("the progress line is set to 70%") { model().prefs.value.progressLineWidth == 70 }
        rule.onNodeWithTag("settings-back").performClick()
        waitForTag("settings")
        rule.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
        waitFor("settings have closed") { rule.onAllNodesWithTag("settings-sheet").fetchSemanticsNodes().isEmpty() }
        assertTrue("the width change does not replace the page", firstPage === model().state.value.page)

        val narrow = pixels()
        val inset = (8 * density).roundToInt()
        val width = (narrow.width - inset * 2) * 0.7f
        val left = (narrow.width - width) / 2
        val chapter = model().state.value.toc.first { it.depth == 1 && it.page > 0 }
        val mark = (left + width * chapter.page / firstPage.pageCount).roundToInt()
        assertEquals(background, narrow.onLine(outside))
        assertEquals(background, narrow.onLine(narrow.width - outside))
        assertTrue("the chapter mark is on the shortened track", narrow.onLine(mark) != narrow.onLine(mark + 12))

        rule.runOnIdle { model().goToProgress(0.95f) }
        waitFor("a page near the end is shown") { (shownPage() ?: 0) > firstPage.pageCount * 0.8f }
        val nearEnd = pixels()
        assertEquals(background, nearEnd.onLine(outside))
        assertTrue("the fill darkens the shortened track", narrow.onLine(outside * 2) != nearEnd.onLine(outside * 2))
        assertEquals(background, nearEnd.onLine(nearEnd.width - outside))

        rule.activityRule.scenario.recreate()
        show()
        waitForBook()
        assertEquals(70, model().prefs.value.progressLineWidth)
        assertEquals(70, runBlocking { preferences.prefs.first() }.progressLineWidth)
        assertEquals(background, pixels().onLine(outside))
    }

    @Test
    fun theManualRulerMovesAndResizesWithoutReplacingThePage() {
        show()
        waitForBook()
        val shown = checkNotNull(model().state.value.page)
        fun pixels() = rule.onNodeWithTag("page").captureToImage().toPixelMap()
        fun PixelMap.sample(percent: Int) = this[width / 100, height * percent / 100].toArgb()
        fun settings() {
            openMenu()
            rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
            rule.onNodeWithTag("screen-controls-open").performScrollTo().performClick()
        }
        fun closeSettings() {
            rule.onNodeWithTag("settings-back").performClick()
            waitForTag("settings")
            rule.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
            waitFor("settings have closed") { rule.onAllNodesWithTag("settings-sheet").fetchSemanticsNodes().isEmpty() }
        }
        val plain = pixels()
        settings()
        val ruler = rule.onNodeWithTag("reading-ruler-switch")
        ruler.performScrollTo().assertIsOff().performClick()
        waitFor("ruler is on") { model().prefs.value.readingRuler }
        closeSettings()
        val centered = pixels()
        assertTrue("the band must paint at the center", centered.sample(47) != plain.sample(47))
        assertEquals("the context remains unchanged by default", plain.sample(20), centered.sample(20))

        settings()
        rule.onNodeWithTag("reading-ruler-position-more").performScrollTo().performClick()
        waitFor("ruler moved down") { model().prefs.value.rulerPosition == 55 }
        closeSettings()
        val moved = pixels()
        assertEquals("the old upper edge is cleared", plain.sample(47), moved.sample(47))
        assertTrue("the band reaches its new position", moved.sample(57) != plain.sample(57))

        settings()
        rule.onNodeWithTag("reading-ruler-height-more").performScrollTo().performClick()
        waitFor("ruler grew taller") { model().prefs.value.rulerHeight == 15 }
        closeSettings()
        val wider = pixels()
        assertTrue("the wider band reaches farther down", wider.sample(61) != moved.sample(61))
        assertEquals("resizing does not dim the context", plain.sample(20), wider.sample(20))

        settings()
        rule.onNodeWithTag("reading-ruler-dim").performScrollTo().assertIsOff().performClick()
        waitFor("outside dimming is on") { model().prefs.value.rulerDimOutside }
        closeSettings()
        val dimmed = pixels()
        assertTrue("explicit dimming shades the context", dimmed.sample(20) != wider.sample(20))
        assertEquals("dimming does not change the band", wider.sample(61), dimmed.sample(61))
        assertTrue("ruler controls reuse the same laid-out page", shown === model().state.value.page)

        settings()
        ruler.performScrollTo().assertIsOn().performClick()
        waitFor("ruler is off") { !model().prefs.value.readingRuler }
        closeSettings()
        val restored = pixels()
        for (row in listOf(20, 47, 57, 61, 80)) assertEquals(plain.sample(row), restored.sample(row))
        assertEquals(shown.xpointer, model().state.value.page?.xpointer)
        assertTrue(shown === model().state.value.page)
        val stored = runBlocking { preferences.prefs.first() }
        assertFalse(stored.readingRuler)
        assertEquals(55, stored.rulerPosition)
        assertEquals(15, stored.rulerHeight)
        assertTrue(stored.rulerDimOutside)
    }

    @Test
    fun theRulerLeavesPageGesturesAndQuotesAvailable() {
        runBlocking { preferences.update { it.copy(readingRuler = true, rulerHeight = 30, brightnessGesture = true) } }
        show()
        waitForBook()
        val page = rule.onNodeWithTag("page")
        val start = checkNotNull(model().state.value.page)
        turnForward(1)
        tapPage(0.1f, 0.5f)
        waitForPage(start.index)
        assertEquals(start.xpointer, model().state.value.page?.xpointer)

        page.performTouchInput { longClick(Offset(width * 0.5f, height * 0.4f)) }
        waitFor("long press inside the band selects a word") { model().state.value.selection != null }
        val quote = checkNotNull(model().state.value.selection).range.text
        waitForTag("selection-bar")
        rule.onNodeWithContentDescription(string(R.string.quote_color, 2)).performClick()
        waitFor("the word is saved as a quote") {
            model().state.value.let { it.selection == null && it.quotes.singleOrNull()?.text == quote }
        }

        // Check the system edge before any real brightness drag can queue preference writes.
        assertNull("the fixture starts at system brightness", model().prefs.value.brightness)
        page.performTouchInput { swipe(Offset(width * 0.05f, bottom), Offset(width * 0.05f, height * 0.5f), 250) }
        rule.waitForIdle()
        // Serialize behind any preferences edits the gesture dispatched before reading the store.
        val storedAfterEdge = runBlocking {
            preferences.update { it }
            preferences.prefs.first()
        }
        assertNull("a bottom-edge swipe does not adjust brightness", storedAfterEdge.brightness)
        page.performTouchInput {
            swipe(Offset(width * 0.05f, height * 0.5f), Offset(width * 0.05f, height * 0.25f), 300)
        }
        waitFor("swiping up the brightness edge still works") { (model().prefs.value.brightness ?: 0f) > 0.5f }
        openMenu()
        rule.onNodeWithContentDescription(string(R.string.action_settings)).assertIsDisplayed()
        assertEquals(start.xpointer, model().state.value.page?.xpointer)
    }

    @Test
    fun theRulerFitsBothLeavesAfterAVerifiedViewportChange() {
        runBlocking { preferences.update { it.copy(rulerPosition = 70, rulerHeight = 20, twoPagesInLandscape = true) } }
        var wide by mutableStateOf(false)
        edgeToEdge()
        rule.setContent {
            MaterialTheme {
                BoxWithConstraints {
                    Box(if (wide) Modifier.height(maxWidth * 0.6f) else Modifier.width(minOf(maxWidth, maxHeight * 0.75f))) {
                        ReaderScreen(book, onClose = {})
                    }
                }
            }
        }
        waitForBook()
        val page = rule.onNodeWithTag("page")
        val start = checkNotNull(model().state.value.page)
        assertEquals("initial viewport has one leaf", 1, start.turnStep)
        fun checkBand() {
            val shown = checkNotNull(model().state.value.page)
            val plain = page.captureToImage().toPixelMap()
            model().updatePrefs { it.copy(readingRuler = true) }
            waitFor("ruler enabled on the current viewport") { model().prefs.value.readingRuler }
            val band = page.captureToImage().toPixelMap()
            assertEquals(plain.height, band.height)
            for (x in listOf(band.width / 100, band.width - 1 - band.width / 100)) {
                val inside = band.height * 63 / 100
                val outside = band.height * 45 / 100
                assertTrue("band covers the expected row at x=$x", plain[x, inside] != band[x, inside])
                assertEquals("the middle of the page stays clear", plain[x, outside], band[x, outside])
            }
            assertTrue(shown === model().state.value.page)
        }
        checkBand()

        wide = true
        waitFor("the new viewport displays a spread") {
            model().state.value.let { !it.busy && it.page?.turnStep == 2 && it.page !== start }
        }
        assertEquals(0, shownPage())
        rule.onNodeWithText("Chapter 1, paragraph 1.", substring = true).assertIsDisplayed()
        val spread = checkNotNull(model().state.value.page)
        val carriedBand = page.captureToImage().toPixelMap()
        model().updatePrefs { it.copy(readingRuler = false) }
        waitFor("the ruler is off on the spread") { !model().prefs.value.readingRuler }
        checkBand()
        val spreadBand = page.captureToImage().toPixelMap()
        for (x in listOf(spreadBand.width / 100, spreadBand.width - 1 - spreadBand.width / 100)) {
            val row = spreadBand.height * 63 / 100
            assertEquals("placement carries across the viewport change", spreadBand[x, row], carriedBand[x, row])
        }
        assertTrue(spread === model().state.value.page)

        wide = false
        waitFor("the original viewport is restored") {
            model().state.value.let { !it.busy && it.page?.turnStep == 1 && it.page.xpointer == start.xpointer }
        }
        assertEquals(70, model().prefs.value.rulerPosition)
        assertEquals(20, model().prefs.value.rulerHeight)
    }

    @Test
    fun readingSettingsOpenTheOptionalReadingSetupOnTheCurrentBook() {
        show()
        waitForBook()
        val position = checkNotNull(model().state.value.page).xpointer
        openMenu()
        rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
        rule.onNodeWithTag("appearance-profiles-open").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("reading-setup-open").performScrollTo().assertIsDisplayed().performClick()
        rule.onNodeWithTag("reading-setup-sheet").assertIsDisplayed()
        assertEquals(position, model().state.value.page?.xpointer)
    }

    @Test
    fun readingSetupPreviewsTextSizeAndCancelRestoresTheBookWithoutAWrite() {
        show()
        waitForBook()
        turnForward(2)
        val before = checkNotNull(model().state.value.page)
        val initial = runBlocking { preferences.prefs.first() }
        openMenu()
        rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
        rule.onNodeWithTag("reading-setup-open").performScrollTo().performClick()
        rule.onNodeWithTag("reading-setup-font-size-more").performScrollTo().performClick()
        waitFor("the book shows a larger preview") {
            model().prefs.value.fontSize == initial.fontSize + 1 && model().state.value.let {
                !it.busy && it.page?.bitmap?.sameAs(before.bitmap) == false
            }
        }
        assertEquals("preview does not write settings", initial, runBlocking { preferences.prefs.first() })
        runBlocking { preferences.update { it.copy(highlightSpokenText = true, lineSpacingPercent = 140) } }
        waitFor("the preview includes newer unrelated settings") {
            model().prefs.value.let { it.highlightSpokenText && it.lineSpacingPercent == 140 && it.fontSize == initial.fontSize + 1 }
        }
        rule.onNodeWithTag("reading-setup-cancel").performScrollTo().performClick()
        waitFor("cancel restores size without discarding newer choices") {
            model().prefs.value == initial.copy(highlightSpokenText = true, lineSpacingPercent = 140)
        }
        assertEquals(model().prefs.value, runBlocking { preferences.prefs.first() })
        assertTrue(rule.onAllNodesWithTag("reading-setup-sheet").fetchSemanticsNodes().isEmpty())
        runBlocking { preferences.update { it.copy(lineSpacingPercent = initial.lineSpacingPercent) } }
        waitFor("the book returns to the same original layout and place") {
            model().state.value.let { !it.busy && it.page?.pageCount == before.pageCount && it.page.xpointer == before.xpointer }
        }
    }

    @Test
    fun readingSetupRevisitsStepsAndFinishesAsAnOrdinaryAppearanceProfile() {
        val name = "Setup ${System.nanoTime()}"
        val initial = ReaderPrefs(readingRuler = true, highlightSpokenText = true)
        runBlocking { preferences.update { initial } }
        try {
            show()
            waitForBook()
            openMenu()
            rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
            rule.onNodeWithTag("reading-setup-open").performScrollTo().performClick()
            fun press(tag: String) = rule.onNodeWithTag("reading-setup-$tag").performScrollTo().performClick()
            press("font-size-more")
            waitFor("the first step changes the preview") { model().prefs.value.fontSize == initial.fontSize + 1 }
            rule.onNodeWithTag("reading-setup-font-size").performScrollTo().assertTextEquals((initial.fontSize + 1).toString())
            press("next")
            press("margins")
            press("landscape")
            press("next")
            press("skip")
            press("back")
            rule.onNodeWithTag("reading-setup-line-spacing").performScrollTo()
                .assertTextContains(string(R.string.line_spacing_compact)).performClick()
            rule.onNode(hasAnyAncestor(isPopup()) and hasText(string(R.string.percent, 110))).performClick()
            press("next")
            press("theme-night")
            press("next")

            val chosen = initial.copy(fontSize = initial.fontSize + 1, pageMargins = true, twoPagesInLandscape = false,
                lineSpacingPercent = 110).withScheme(ColorScheme.Night)
            waitFor("the open book previews all chosen settings") { model().prefs.value == chosen }
            assertEquals(initial, runBlocking { preferences.prefs.first() })
            rule.onNodeWithTag("reading-setup-name").performScrollTo().performTextInput(name)
            press("finish")
            waitFor("finish dismisses the guide") { rule.onAllNodesWithTag("reading-setup-sheet").fetchSemanticsNodes().isEmpty() }
            assertEquals(chosen, runBlocking { preferences.prefs.first() })
            assertTrue(name in runBlocking { preferences.appearanceProfiles.first().orEmpty() })
            assertEquals(0, shownPage())
        } finally {
            runBlocking { if (name in preferences.appearanceProfiles.first().orEmpty()) preferences.deleteAppearanceProfile(name) }
        }
    }

    @Test
    fun aFreshReaderDoesNotResumeAnInterruptedSetup() {
        val initial = ReaderPrefs(fontSize = 21)
        runBlocking { preferences.update { initial } }
        val names = runBlocking { preferences.appearanceProfiles.first() }
        val first = ReaderViewModel(activity.application, Library.get(activity), bookOpened = {})
        val replacement = ReaderViewModel(activity.application, Library.get(activity), bookOpened = {})
        var active by mutableStateOf(first)
        made = first
        try {
            edgeToEdge()
            rule.setContent { MaterialTheme { ReaderScreen(book, onClose = {}, viewModel = active) } }
            waitForBook()
            turnForward(1)
            val position = checkNotNull(first.state.value.page).xpointer
            openMenu()
            rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
            rule.onNodeWithTag("reading-setup-open").performScrollTo().performClick()
            rule.onNodeWithTag("reading-setup-font-size-more").performScrollTo().performClick()
            waitFor("a draft was active before replacement") { first.prefs.value.fontSize == 22 && first.readingSetup.value != null }
            // Replace the reader model without invoking the guide's Cancel or Finish.
            rule.runOnUiThread { made = replacement; active = replacement }
            waitForBook()
            assertEquals(initial, replacement.prefs.value)
            assertEquals(initial, runBlocking { preferences.prefs.first() })
            assertEquals(names, runBlocking { preferences.appearanceProfiles.first() })
            assertTrue(rule.onAllNodesWithTag("reading-setup-sheet").fetchSemanticsNodes().isEmpty())
            assertEquals(position, replacement.state.value.page?.xpointer)
        } finally {
            rule.runOnIdle { first.close(); replacement.close() }
        }
    }

    @Test
    fun readingSettingsOfferNamedAppearanceProfiles() {
        show()
        waitForBook()
        openMenu()
        rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
        rule.onNodeWithTag("font-size").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("appearance-profiles-open").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun applyingAndUndoingAnAppearanceProfileReflowsTheOpenBook() {
        val name = "Large text ${System.nanoTime()}"
        val css = "p { color: inherit; }"
        runBlocking { preferences.update { it.copy(fontSize = 36) } }
        try {
            show()
            waitForBook()
            waitFor("fonts are ready") { model().state.value.fontFaces.isNotEmpty() }
            val large = checkNotNull(model().state.value.page)
            turnForward(2)
            openMenu()
            rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
            rule.onNodeWithTag("appearance-profiles-open").performScrollTo().performClick()
            waitForTag("appearance-profiles-sheet")
            rule.onNodeWithTag("appearance-profile-save").performScrollTo().performClick()
            rule.onNodeWithTag("appearance-profile-name").performTextInput(name)
            rule.onNodeWithTag("appearance-profile-confirm").performClick()
            waitForTag("appearance-profile-apply")
            runBlocking { preferences.update { it.copy(fontSize = 18, userCss = css, highlightSpokenText = true) } }
            waitFor("the open book has the smaller appearance") {
                model().prefs.value.fontSize == 18 && model().state.value.let {
                    !it.busy && (it.page?.pageCount ?: Int.MAX_VALUE) < large.pageCount
                }
            }
            val before = checkNotNull(model().state.value.page)
            rule.onNodeWithTag("appearance-profile-apply").performScrollTo().performClick()
            waitFor("the profile has reflowed the book") {
                model().prefs.value.fontSize == 36 && model().state.value.let {
                    !it.busy && (it.page?.pageCount ?: 0) > before.pageCount
                }
            }
            val stored = runBlocking { preferences.prefs.first() }
            assertEquals(css, stored.userCss)
            assertTrue(stored.highlightSpokenText)
            rule.onNodeWithTag("appearance-profile-undo").performScrollTo().performClick()
            waitFor("undo returns to the original layout and position") {
                model().prefs.value.fontSize == 18 && model().state.value.let {
                    !it.busy && it.page?.pageCount == before.pageCount && it.page.xpointer == before.xpointer
                }
            }
        } finally {
            runBlocking {
                if (name in preferences.appearanceProfiles.first().orEmpty()) preferences.deleteAppearanceProfile(name)
            }
        }
    }

    @Test
    fun largerFontFromSettingsReflowsTheBook() {
        show()
        waitForBook()
        val pagesBefore = model().state.value.page!!.pageCount
        openMenu()
        rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
        rule.onNodeWithTag("font-size").performScrollTo().assertTextEquals(ReaderPrefs().fontSize.toString())
        val charsBefore = model().state.value.charsPerLine!!
        rule.onNodeWithTag("chars-per-line").performScrollTo().assertTextEquals(string(R.string.chars_per_line, charsBefore))
        repeat(4) { rule.onNodeWithTag("font-size-more").performScrollTo().performClick() }

        // Each press is stored first and shown when the stored value comes back.
        rule.waitUntil(TIMEOUT) { model().prefs.value.fontSize == ReaderPrefs().fontSize + 4 }
        rule.onNodeWithTag("font-size").performScrollTo().assertTextEquals((ReaderPrefs().fontSize + 4).toString())
        rule.waitUntil(TIMEOUT) { model().state.value.page!!.pageCount > pagesBefore && model().state.value.charsPerLine!! < charsBefore }
        rule.onNodeWithTag("chars-per-line").performScrollTo().assertTextEquals(string(R.string.chars_per_line, model().state.value.charsPerLine!!))
        assertEquals("the setting is stored", ReaderPrefs().fontSize + 4, runBlocking { preferences.prefs.first() }.fontSize)
    }

    @Test
    fun lineSpacingCanSwitchBetweenCompactAndNatural() {
        runBlocking { preferences.update { ReaderPrefs(lineSpacingPercent = 100) } }
        show()
        waitForBook()
        openMenu()
        rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
        fun choose(from: String, to: String, value: Int) {
            rule.onNodeWithTag("line-spacing").performScrollTo().assertTextContains(from).performClick()
            rule.onNode(hasAnyAncestor(isPopup()) and hasText(to)).performClick()
            waitFor("spacing changes to $to") { model().prefs.value.lineSpacingPercent == value }
            assertEquals(value, runBlocking { preferences.prefs.first().lineSpacingPercent })
        }
        val compact = string(R.string.line_spacing_compact)
        val natural = string(R.string.percent, 100)
        choose(natural, compact, ReaderPrefs.COMPACT_LINE_SPACING)
        choose(compact, natural, 100)
    }

    @Test
    fun resettingFontWeightKeepsOtherReadingSettings() {
        val initial = ReaderPrefs(fontWeight = 650, fontSize = 22, lineSpacingPercent = 140)
        runBlocking { preferences.update { initial } }
        show()
        waitForBook()
        openMenu()
        rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
        rule.onNodeWithTag("font-weight-reset").performScrollTo().performClick()
        val reset = initial.copy(fontWeight = ReaderPrefs.AUTO_FONT_WEIGHT)
        waitFor("the original font weight is restored") { model().prefs.value == reset }
        assertEquals(reset, runBlocking { preferences.prefs.first() })
        rule.onNodeWithText(string(R.string.font_weight_auto)).assertIsDisplayed()
    }

    @Test
    fun theRobotoVariantsAreNoLongerOfferedForDownload() {
        val offered = runBlocking { ReaderFonts(activity).load() }.downloadable
        assertTrue(offered.intersect(setOf("Roboto Condensed", "Roboto Mono", "Roboto Slab")).isEmpty())
    }

    @Test
    fun fontSizeCanGrowPastFortyFromSettings() {
        // A reader at 40 dp, the largest size before issue #154; the other settings stay as they are.
        runBlocking { preferences.update { it.copy(fontSize = 40) } }
        show()
        waitForBook()
        turnForward(2)
        val read = model().state.value.page!!
        openMenu()
        rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
        rule.onNodeWithTag("font-size").performScrollTo().assertTextEquals("40")

        var drawn = read
        for (size in 41..48) {
            rule.onNodeWithTag("font-size-more").performScrollTo().performClick()
            // Each press is stored first and shown when the stored value comes back; the book is laid out again.
            waitFor("size $size is in the model") { model().prefs.value.fontSize == size }
            rule.onNodeWithTag("font-size").performScrollTo().assertTextEquals(size.toString())
            assertEquals("size $size is stored", size, runBlocking { preferences.prefs.first() }.fontSize)
            val before = drawn
            waitFor("the page is drawn anew at $size") {
                model().state.value.let { !it.busy && it.page?.bitmap?.sameAs(before.bitmap) == false }
            }
            drawn = model().state.value.page!!
            assertTrue("the place read stays at $size, not back at the start", drawn.index >= read.index)
        }

        // 48 is the largest size: one more press changes nothing.
        rule.onNodeWithTag("font-size-more").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(48, model().prefs.value.fontSize)
        assertEquals(48, runBlocking { preferences.prefs.first() }.fontSize)
        rule.onNodeWithTag("font-size").performScrollTo().assertTextEquals("48")

        // Back at 40 the page read before is shown again, as it was drawn.
        repeat(8) { rule.onNodeWithTag("font-size-less").performScrollTo().performClick() }
        waitFor("the page read is shown again at 40") {
            model().prefs.value.fontSize == 40 && model().state.value.let { !it.busy && it.page?.xpointer == read.xpointer }
        }
        assertEquals(read.index, shownPage())
        assertTrue("the page is drawn as before", model().state.value.page!!.bitmap.sameAs(read.bitmap))
        assertEquals("the setting is stored", 40, runBlocking { preferences.prefs.first() }.fontSize)
    }

    @Test
    fun screenControlsFollowDirectSettingsAndKeepTheLandscapeChoice() {
        show()
        waitForBook()
        openMenu()
        rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
        waitForTag("settings")
        rule.waitForIdle()
        // The navigation rows follow the last direct setting.
        fun top(tag: String) = rule.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.y
        val lastDirectSetting = rule.onNodeWithText(string(R.string.setting_paragraph_indent))
            .fetchSemanticsNode().positionInRoot.y
        for (link in listOf(
            "book-styles-open", "screen-controls-open", "read-aloud-settings-open",
            "appearance-profiles-open", "reading-setup-open", "font-trial-open",
        )) {
            assertTrue("$link comes after the direct settings", top(link) > lastDirectSetting)
        }
        rule.onNodeWithTag("two-pages").assertDoesNotExist()
        rule.onNodeWithText(string(R.string.setting_page_margins)).assertDoesNotExist()
        // The settings of how glyphs are drawn are hidden until #147 is fixed.
        for (hidden in listOf("antialiasing", "hinting", "ligatures", "fractional")) {
            assertTrue("$hidden is not shown", rule.onAllNodes(hasTestTag(hidden)).fetchSemanticsNodes().isEmpty())
        }
        val screenControls = rule.onNodeWithTag("screen-controls-open")
        screenControls.performScrollTo().performClick()
        rule.onNodeWithTag("screen-controls-sheet").assertIsDisplayed()
        rule.onNodeWithText(string(R.string.setting_page_turn), ignoreCase = true).assertIsDisplayed().performClick()
        rule.onNodeWithText(string(R.string.page_turn_vertical)).assertIsDisplayed().performClick()
        waitFor("page-turn direction is vertical") { model().prefs.value.pageTurn == PageTurn.Vertical }
        assertEquals(PageTurn.Vertical, runBlocking { preferences.prefs.first() }.pageTurn)
        rule.onNodeWithText(string(R.string.setting_two_pages)).performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("two-pages-hint").performScrollTo().assertIsDisplayed().assertTextEquals(string(R.string.hint_two_pages))
        val twoPages = rule.onNodeWithTag("two-pages")
        twoPages.performScrollTo().assertIsOn().performClick()
        rule.waitUntil(TIMEOUT) { rule.onAllNodes(hasTestTag("two-pages") and isOff()).fetchSemanticsNodes().isNotEmpty() }
        assertFalse("the model has it", model().prefs.value.twoPagesInLandscape)
        assertFalse("it is stored", runBlocking { preferences.prefs.first() }.twoPagesInLandscape)
        rule.onNodeWithTag("settings-back").performClick()
        waitForTag("settings")
        screenControls.assertIsDisplayed()

        rule.activityRule.scenario.recreate()
        show()
        waitForBook()
        openMenu()
        rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
        waitForTag("settings")
        rule.waitForIdle()
        screenControls.performScrollTo().performClick()
        rule.onNodeWithTag("two-pages").performScrollTo().assertIsOff()
    }

    @Test
    fun bookStyleOverridesCanBeChangedIndependentlyInTheirOwnSheet() {
        runBlocking { preferences.update { it.copy(overrideBookFont = false) } }
        show()
        waitForBook()
        openMenu()
        rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
        rule.onNodeWithTag("code-size").assertDoesNotExist()
        rule.onNodeWithTag("book-styles-open").performScrollTo().performClick()
        val lineHeight = rule.onNodeWithTag("book-style-LineHeight")
        lineHeight.performScrollTo().assertIsOff()
        rule.onNodeWithContentDescription(string(R.string.book_styles_ignore_line_height)).assertIsDisplayed()
        lineHeight.performClick()
        waitFor("only line height is overridden") { model().prefs.value.bookStyleOverrides == setOf(BookStyleOverride.LineHeight) }
        assertEquals(setOf(BookStyleOverride.LineHeight), runBlocking { preferences.prefs.first() }.bookStyleOverrides)
        rule.onNodeWithTag("override-book-font").performScrollTo().assertIsOff()
        rule.onNodeWithTag("book-style-FontSize").performScrollTo().assertIsOff()
        rule.onNodeWithTag("code-size-more").performScrollTo().performClick()
        waitFor("the code font size changes") { model().prefs.value.monospaceSizePercent == 110 }
        rule.onNodeWithTag("code-size").performScrollTo().assertTextEquals(string(R.string.percent, 110))
        assertEquals(110, runBlocking { preferences.prefs.first() }.monospaceSizePercent)
        rule.onNodeWithTag("styles-open").performScrollTo().assertIsDisplayed().performClick()
        rule.onNodeWithTag("styles-cancel").assertIsDisplayed().performClick()
        rule.onNodeWithTag("book-styles-sheet").assertIsDisplayed()
        lineHeight.performScrollTo().assertIsOn()
        rule.onNodeWithTag("settings-back").performClick()
        waitForTag("settings")
        rule.onNodeWithTag("book-styles-open").assertIsDisplayed()
    }

    @Test
    fun theBooksOwnFontsHaveNoSwitchWhileTheReadersFontStillOverridesThem() {
        show()
        waitForBook()
        openMenu()
        rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
        waitForTag("settings")
        rule.waitForIdle()
        rule.onNodeWithTag("book-styles-open").performScrollTo().performClick()
        // The reader's face over the book's stays a choice, on by default, and the switch still turns it off and on.
        rule.onNodeWithText(string(R.string.setting_override_book_font)).performScrollTo().assertIsDisplayed()
        assertTrue(ReaderPrefs().overrideBookFont)
        val overrideSwitch = rule.onNodeWithTag("override-book-font")
        overrideSwitch.performScrollTo().assertIsOn().performClick()
        rule.waitUntil(TIMEOUT) { !model().prefs.value.overrideBookFont }
        overrideSwitch.assertIsOff()
        assertFalse("off is stored", runBlocking { preferences.prefs.first() }.overrideBookFont)
        overrideSwitch.performClick()
        rule.waitUntil(TIMEOUT) { model().prefs.value.overrideBookFont }
        overrideSwitch.assertIsOn()
        assertTrue("on again is stored", runBlocking { preferences.prefs.first() }.overrideBookFont)
        // The fonts a book carries are always there for it: nothing in the settings, in either language, turns them off.
        rule.onAllNodesWithTag("embedded-fonts").assertCountEquals(0)
        rule.onAllNodesWithText("The book's own fonts").assertCountEquals(0)
        rule.onAllNodesWithText("Шрифты книги").assertCountEquals(0)
    }

    @Test
    fun turningOffPageFootnotesOpensTheNoteFromItsReference() {
        val noteText = "Zebras live on the plain."
        book = TestBook.write(File(activity.cacheDir, "screen-test.fb2"), title = title, note = noteText).apply {
            writeText(readText().replace("This paragraph cites a note<a", "<a")
                .replace(">1</a>.</p>", ">Read note</a></p>"))
        }
        show()
        waitForBook()
        val withFooter = model().state.value.page!!
        assertTrue("the default page draws the note", withFooter.readingBlocks.any { noteText in it.text })
        openMenu()
        rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
        waitForTag("settings")
        rule.onNodeWithTag("book-styles-open").performScrollTo().performClick()
        waitForTag("book-styles-sheet")
        val setting = rule.onNodeWithTag("page-footnotes")
        setting.performScrollTo().assertIsDisplayed().assertIsOn().performClick()
        rule.waitUntil(TIMEOUT) { rule.onAllNodes(hasTestTag("page-footnotes") and isOff()).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("full-size-footnotes").assertDoesNotExist()
        waitFor("the reflow removes the note from the citing page") {
            model().state.value.let {
                !it.busy && it.page != null && it.page !== withFooter && it.page.readingBlocks.none { noteText in it.text }
            }
        }
        repeat(2) { rule.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() } }
        rule.waitForIdle()
        val page = model().state.value.page!!
        assertEquals(withFooter.index, page.index)
        val reference = page.readingBlocks.single { it.text == "Read note" }
        rule.onNodeWithTag("page").performTouchInput {
            val crop = (page.bitmap.width - width) / 2
            click(Offset((reference.left + reference.right) / 2f - crop, (reference.top + reference.bottom) / 2f))
        }
        waitForTag("footnote-dialog")
        rule.onNodeWithText(noteText, substring = true).assertIsDisplayed()
        rule.onNodeWithTag("footnote-close").performClick()
        rule.onNodeWithTag("footnote-dialog").assertDoesNotExist()
        assertTrue("opening and closing the note keeps the rendered page", page === model().state.value.page)
    }

    @Test
    fun pageFootnotesCanBeTurnedBackOnWithoutLosingThePlace() {
        // The first page cites a note, which the engine sets at its bottom.
        book = TestBook.write(File(activity.cacheDir, "screen-test.fb2"), title = title, note = "A note of a few words about zebras on the plain.")
        show()
        waitForBook()
        val compactPage = model().state.value.page!!
        assertEquals(0, compactPage.index)
        openMenu()
        rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
        waitForTag("settings")
        rule.waitForIdle()
        rule.onNodeWithTag("book-styles-open").performScrollTo().performClick()
        rule.onNodeWithText(string(R.string.setting_page_footnotes)).performScrollTo().assertIsDisplayed()
        val setting = rule.onNodeWithTag("page-footnotes")
        setting.performScrollTo().assertIsOn().performClick()
        rule.waitUntil(TIMEOUT) { rule.onAllNodes(hasTestTag("page-footnotes") and isOff()).fetchSemanticsNodes().isNotEmpty() }
        assertFalse("popup mode is stored", runBlocking { preferences.prefs.first() }.pageFootnotes)
        waitFor("the page is drawn without a footer") {
            model().state.value.let { !it.busy && it.page?.bitmap?.sameAs(compactPage.bitmap) == false }
        }
        assertEquals(0, shownPage())

        setting.performClick()
        rule.waitUntil(TIMEOUT) { rule.onAllNodes(hasTestTag("page-footnotes") and isOn()).fetchSemanticsNodes().isNotEmpty() }
        assertTrue("page footnotes are stored", runBlocking { preferences.prefs.first() }.pageFootnotes)
        waitFor("the page is drawn as it was with compact notes") {
            model().state.value.let { !it.busy && it.page?.bitmap?.sameAs(compactPage.bitmap) == true }
        }
        assertEquals(0, shownPage())
    }

    @Test
    fun aLongEpubNoteOpensInPlaceWithoutInterceptingOrdinaryLinks() {
        val tail = "End of the footnote."
        book = TestBook.epub(File(activity.cacheDir, "screen-note.epub"), "Note test $title",
            note = "A long paragraph in the footnote. ".repeat(140) + tail)
        runBlocking { preferences.update { it.copy(pageFootnotes = false) } }
        show()
        waitForBook()
        val page = model().state.value.page!!
        val hadHistory = model().state.value.canGoBack
        fun tapLink(text: String) {
            val link = page.readingBlocks.single { it.text == text }
            rule.onNodeWithTag("page").performTouchInput {
                click(Offset((link.left + link.right) / 2f - (page.bitmap.width - width) / 2, (link.top + link.bottom) / 2f))
            }
        }
        fun note() {
            tapLink("Read note")
            waitForTag("footnote-dialog")
        }
        fun closedInPlace() {
            rule.waitUntil(TIMEOUT) { rule.onAllNodesWithTag("footnote-dialog").fetchSemanticsNodes().isEmpty() }
            assertTrue("the underlying page does not move", page === model().state.value.page)
            assertEquals("the popup doesn't add a jump", hadHistory, model().state.value.canGoBack)
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()

        assertFalse(page.readingBlocks.any { "A long paragraph in the footnote." in it.text })
        note()
        val body = rule.onNodeWithTag("footnote-text")
        body.assertIsDisplayed()
        val semantics = body.fetchSemanticsNode().config
        assertTrue("the complete note is supplied to the scrollable dialog",
            semantics[SemanticsProperties.Text].single().text.endsWith(tail))
        val scroll = semantics[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue(scroll.maxValue() > 0f)
        body.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 500f) }
        rule.waitUntil(TIMEOUT) { scroll.value() > 0f }
        val (x, y) = rule.runOnIdle {
            val window = activity.window.decorView
            val location = IntArray(2).also(window::getLocationOnScreen)
            location[0] + window.width / 40 to location[1] + window.height / 2
        }
        // Send a real outside tap; Compose's touch helper dispatches directly to its chosen root.
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        android.os.ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("input tap $x $y")).use { it.readBytes() }
        closedInPlace()

        note()
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        closedInPlace()

        tapLink("Ordinary link")
        waitFor("the ordinary link still navigates") {
            model().state.value.let { !it.busy && it.page?.readingBlocks?.any { block -> "Ordinary destination." in block.text } == true }
        }
        rule.onNodeWithTag("footnote-dialog").assertDoesNotExist()
        assertTrue("a normal jump still enters history", model().state.value.canGoBack)
    }

    @Test
    fun settingsLeaveThePageInViewWhileTheyChangeIt() {
        show()
        waitForBook()
        openMenu()
        rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
        waitForTag("settings")
        rule.waitForIdle()
        // The sheet is a window of its own: both are measured on the screen, whose bottom is the page's.
        val page = rule.onNodeWithTag("page").fetchSemanticsNode()
        val half = (page.positionOnScreen.y + page.size.height) * (1 - SETTINGS_SHARE)
        fun settingsTop() = rule.onNodeWithTag("settings-sheet").fetchSemanticsNode().positionOnScreen.y
        assertTrue("the settings keep below the upper half: ${settingsTop()} vs $half", settingsTop() >= half - 1)

        // A setting at the end of the list is reached by scrolling the settings, not by raising them over the page.
        rule.onNodeWithText(string(R.string.setting_paragraph_indent)).performScrollTo().assertIsDisplayed()
        rule.waitForIdle()
        assertTrue("the settings stay below the upper half after a scroll", settingsTop() >= half - 1)

        // A change shows on the page with the settings still open.
        val pagesBefore = model().state.value.page!!.pageCount
        rule.onNodeWithTag("font-size").performScrollTo()
        repeat(2) { rule.onNodeWithTag("font-size-more").performClick() }
        rule.waitUntil(TIMEOUT) { model().state.value.page!!.pageCount > pagesBefore }
        rule.onNodeWithTag("settings").assertIsDisplayed()
    }

    @Test
    fun fontSizeButtonsExposeWhichSettingTheyChange() {
        show()
        waitForBook()
        openMenu()
        rule.onNodeWithContentDescription(string(R.string.action_settings)).performClick()
        waitForTag("settings")

        val setting = string(R.string.setting_font_size)
        val actions = listOf("font-size-less", "font-size-more").associateWith { tag ->
            val button = rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
            button.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        }
        assertTrue(
            "Both font-size buttons should name '$setting'; accessibility descriptions: $actions",
            actions.values.all { descriptions -> descriptions.any { it.contains(setting, ignoreCase = true) } },
        )
    }

    @Test
    fun heldWordBecomesAQuoteWithANote() {
        show()
        waitForBook()
        rule.onNodeWithTag("page").performTouchInput { longClick(Offset(width * 0.5f, height * 0.5f)) }
        rule.waitUntil(TIMEOUT) { model().state.value.selection != null }
        val word = model().state.value.selection!!.range.text
        // Where the word is on the page, to touch it again once it is a quote.
        val place = model().state.value.selection!!.rects.first()
        val onWord = Offset(place.exactCenterX(), place.exactCenterY())
        assertTrue("one word is selected: '$word'", word.isNotBlank() && ' ' !in word.trim())
        waitForTag("selection-bar")

        rule.onNodeWithContentDescription(string(R.string.action_note)).performClick()
        rule.onNodeWithTag("note-field").performTextInput("worth remembering")
        rule.onNodeWithText(string(R.string.action_save)).performClick()

        rule.waitUntil(TIMEOUT) { model().state.value.quotes.size == 1 }
        val quote = model().state.value.quotes.single()
        assertEquals(word, quote.text)
        assertEquals("worth remembering", quote.note)
        assertNull("the selection is done with", model().state.value.selection)

        // Touching the quote brings its actions back: a star, and deleting.
        rule.onNodeWithTag("page").performTouchInput { click(onWord) }
        rule.waitUntil(TIMEOUT) { model().state.value.quoteTouch != null }
        rule.onNodeWithContentDescription(string(R.string.action_star)).performClick()
        waitFor("the quote has a star") { model().state.value.quotes.single().starred }
        rule.onNodeWithTag("page").performTouchInput { click(onWord) }
        rule.waitUntil(TIMEOUT) { model().state.value.quoteTouch != null }
        assertNotNull(model().state.value.quoteTouch)
        rule.onNodeWithContentDescription(string(R.string.action_unstar)).assertIsDisplayed()
        rule.onNodeWithContentDescription(string(R.string.action_delete)).performClick()
        rule.waitUntil(TIMEOUT) { model().state.value.quotes.isEmpty() }
        assertEquals("touching a quote does not turn the page", 0, shownPage())
    }

    @Test
    fun fingerHeldAndMovedStretchesTheSelectionOverLines() {
        show()
        waitForBook()
        val pageBefore = shownPage()
        rule.onNodeWithTag("page").performTouchInput {
            down(Offset(width * 0.3f, height * 0.4f))
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            // In small steps, as a finger moves, to a line further down.
            repeat(10) { step -> moveTo(Offset(width * (0.3f + 0.04f * (step + 1)), height * (0.4f + 0.01f * (step + 1)))) }
            up()
        }
        waitFor("the selection takes more than one line") { (model().state.value.selection?.rects?.size ?: 0) > 1 }
        val text = model().state.value.selection!!.range.text
        assertTrue("several words are selected: '$text'", text.trim().contains(' '))
        assertEquals("stretching a selection does not turn the page", pageBefore, shownPage())
    }

    @Test
    fun handlesMoveTheEndsOfTheSelectionAndTheQuoteTakesItAll() {
        show()
        waitForBook()
        val pageBefore = shownPage()
        rule.onNodeWithTag("page").performTouchInput { longClick(Offset(width * 0.5f, height * 0.4f)) }
        waitFor("a word is selected") { model().state.value.selection != null }
        val word = model().state.value.selection!!.range.text.trim()
        waitForTag("selection-end")

        // The end handle is dragged a few lines down: the selection follows it over the lines.
        rule.onNodeWithTag("selection-end").performTouchInput { swipe(center, center + Offset(0f, height * 2f), 500) }
        waitFor("the selection takes more than one line") { (model().state.value.selection?.rects?.size ?: 0) > 1 }
        val stretched = model().state.value.selection!!.range.text
        assertTrue("the selection starts with the word held: '$stretched'", stretched.trim().startsWith(word))

        // The start handle is dragged to the left: the selection gains words before, and keeps its end.
        rule.onNodeWithTag("selection-start").performTouchInput { swipe(center, center - Offset(width * 3f, 0f), 500) }
        waitFor("the selection starts earlier") { model().state.value.selection!!.range.text.length > stretched.length }
        val whole = model().state.value.selection!!.range.text
        assertTrue("the end stays where it was: '$whole'", whole.trimEnd().endsWith(stretched.trimEnd()))
        assertEquals("handles do not turn the page", pageBefore, shownPage())

        rule.onNodeWithContentDescription(string(R.string.action_note)).performClick()
        rule.onNodeWithTag("note-field").performTextInput("the whole phrase")
        rule.onNodeWithText(string(R.string.action_save)).performClick()
        waitFor("the quote is kept") { model().state.value.quotes.size == 1 }
        assertEquals(whole, model().state.value.quotes.single().text)
    }

    @Test
    fun colourDotTurnsTheSelectionIntoAQuoteOfThatColour() {
        show()
        waitForBook()
        rule.onNodeWithTag("page").performTouchInput { longClick(Offset(width * 0.5f, height * 0.4f)) }
        rule.waitUntil(TIMEOUT) { model().state.value.selection != null }
        waitForTag("selection-bar")
        rule.onNodeWithContentDescription(string(R.string.quote_color, 2)).performClick()
        rule.waitUntil(TIMEOUT) { model().state.value.quotes.size == 1 }
        assertEquals(QUOTE_COLORS[1], model().state.value.quotes.single().color)
    }

    @Test
    fun unreadableFileSaysSo() {
        book = File(activity.cacheDir, "no-such-book.epub").apply { delete() }
        show()
        rule.waitUntil(TIMEOUT) { model().state.value.failed }
        rule.onNodeWithText(string(R.string.cannot_open)).assertIsDisplayed()
    }

    // --- R7, R9: a later place from elsewhere is offered, and the time on pages is kept for the server

    private val library get() = Library.get(activity)

    private fun bookId(): String = model().state.value.book!!.id

    private fun offered(position: RemotePosition) {
        runBlocking { library.offer(position) }
        waitForTag("offer")
    }

    /** Where the reader stands with a place from elsewhere is checked by ReaderViewModelTest; here, the question itself. */
    @Test
    fun placeFromElsewhereIsOfferedAndGoneTo() {
        show()
        waitForBook()
        // A place further on, as another device would name it.
        turnForward(5)
        val there = model().state.value.page!!.xpointer
        rule.runOnUiThread { model().goToProgress(0f) }
        waitForPage(0)
        offered(RemotePosition(bookId(), there, 0.3f, "web", at = 100))
        rule.onNodeWithText(string(R.string.offer_text, 30, "web")).assertIsDisplayed()

        rule.onNodeWithText(string(R.string.offer_go)).performClick()

        waitForPage(5)
        rule.waitUntil(TIMEOUT) { rule.onAllNodesWithTag("offer").fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun backAfterRestartReturnsFromTheFirstServerXpointer() = returnsFromTheFirstServerPlace(hasXpointer = true)

    @Test
    fun backAfterRestartReturnsFromTheFirstServerPercentage() = returnsFromTheFirstServerPlace(hasXpointer = false)

    private fun returnsFromTheFirstServerPlace(hasXpointer: Boolean) {
        val library = Library.inMemory(activity)
        val accounts = Accounts.of(library)
        val orbit = BookOrbit(accounts, library, "0.0.1")
        FakeOrbit().use { server ->
            val id = runBlocking {
                orbit.signIn(server.url, "reader", "right-password")
                val known = library.open(book, title, "")
                server.files[known.id] = 7L to 70L
                library.onServer(known.id, 7, 70)
                known.id
            }
            server.deviceSwitchedOn = false

            fun newModel() = ReaderViewModel(activity.application, library) { Server.bookOpened(accounts, orbit, it) }
            var active by mutableStateOf(newModel())
            made = active
            edgeToEdge()
            rule.setContent { MaterialTheme { key(active) { ReaderScreen(book, onClose = {}, viewModel = active) } } }
            waitForBook()
            turnForward(2)
            val here = model().state.value.page!!.xpointer
            waitFor("the local position is saved") { runBlocking { library.book(id)?.xpointer == here } }

            val reader = model().state.value
            val pageCount = reader.page!!.pageCount
            val chapter = reader.toc[2]
            val share = if (hasXpointer) chapter.page.toDouble() / (pageCount - 1) else 0.65
            val there = if (hasXpointer) chapter.page else (share * (pageCount - 1)).roundToInt()
            val remoteAt = System.currentTimeMillis() / 1000 - 3600
            server.places[id] = JSONObject().put("document", id).put("percentage", share)
                .put("progress", if (hasXpointer) chapter.xpointer else JSONObject.NULL)
                .put("device", "web").put("device_id", "bookorbit-web").put("timestamp", remoteAt)
            server.deviceSwitchedOn = true
            assertEquals(1, runBlocking { orbit.syncPlace(id).offers })

            waitForTag("offer")
            rule.onNodeWithText(string(R.string.offer_go)).performClick()
            waitFor("the offered position is applied") { shownPage() == there && model().state.value.offer == null }
            assertEquals(listOf(here), runBlocking { library.book(id)?.jumpedFrom })
            assertEquals(1, runBlocking { orbit.syncPlace(id).placesSent })
            assertTrue(server.places.getValue(id).getString("progress") != here)

            rule.runOnUiThread { active.close() }
            waitFor("the old reader is closed") { shownPage() == null }
            rule.runOnUiThread { active = newModel().also { made = it } }
            waitForBook()
            waitForPage(there)
            openMenu()
            rule.onNodeWithContentDescription(string(R.string.action_go_back)).performClick()
            waitForPage(2)
            waitFor("the return is saved for sync") { runBlocking { library.book(id)?.xpointer == here } }

            assertEquals(1, runBlocking { orbit.syncPlace(id).placesSent })
            assertEquals(here, server.places.getValue(id).getString("progress"))
            assertTrue(server.places.getValue(id).getLong("timestamp") > remoteAt)
        }
    }

    @Test
    fun quoteMadeElsewhereAppearsInTheOpenBook() {
        val library = Library.inMemory(activity)
        val accounts = Accounts.of(library)
        val orbit = BookOrbit(accounts, library, "0.0.1")
        FakeOrbit().use { server ->
            runBlocking {
                orbit.signIn(server.url, "reader", "right-password")
                // The server has the book: the library knows it by its file, as the screen will open it.
                val known = library.open(book, title, "")
                server.files[known.id] = 7L to 70L
                library.onServer(known.id, 7, 70)
                server.webQuote(known.id, "/FictionBook/body/section/p[2]/text().0", "/FictionBook/body/section/p[2]/text().5", "Words from the web")
            }
            val model = ReaderViewModel(activity.application, library) { Server.bookOpened(accounts, orbit, it) }
            made = model
            edgeToEdge()
            rule.setContent { MaterialTheme { ReaderScreen(book, onClose = {}, viewModel = model) } }
            waitForBook()

            waitFor("the quote from the server is in the book") { model.state.value.quotes.any { it.text == "Words from the web" } }
            openMenu()
            rule.onNodeWithContentDescription(string(R.string.action_contents)).performClick()
            rule.onNodeWithText(string(R.string.tab_quotes)).performClick()
            rule.onNodeWithText("Words from the web").assertIsDisplayed()
        }
    }

    @Test
    fun goingPastTheLastPageOffersToFinishAndOpenTheNextBook() {
        val library = Library.inMemory(activity)
        val nextTitle = "$title next"
        val next = TestBook.write(File(activity.cacheDir, "next-series-book.fb2"), title = nextTitle)
        val bytes = next.readBytes()
        val current = runBlocking {
            library.keep(next, LocalBook(FileHash.partialMd5(next), "fb2", nextTitle, emptyList(), "en", "Cycle", "3", false))
            library.keep(book, LocalBook(FileHash.partialMd5(book), "fb2", title, emptyList(), "en", "Cycle", "1", false))
        }
        var active by mutableStateOf(book)
        val reader = ReaderViewModel(activity.application, library) {}
        made = reader
        edgeToEdge()
        rule.setContent { MaterialTheme { ReaderScreen(active, onClose = {}, viewModel = reader, onOpenNext = { active = it }) } }
        waitForBook()
        rule.runOnIdle { reader.goToProgress(1f) }
        waitFor("the last page is shown") { reader.state.value.page?.let { it.index + it.turnStep >= it.pageCount } == true }
        val last = checkNotNull(reader.state.value.page)
        rule.onNodeWithTag("book-end").assertDoesNotExist()
        tapPage(0.9f, 0.5f)
        waitForTag("book-end")
        assertEquals(ReadingStatus.Reading, runBlocking { library.book(current.id)?.status })
        rule.onNodeWithText(string(R.string.offer_stay)).performScrollTo().performClick()
        assertEquals(last.xpointer, reader.state.value.page?.xpointer)

        val action = rule.onNodeWithTag("page").fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions)
            ?.single { it.label == string(R.string.book_end) }
        assertTrue(rule.runOnIdle { action?.action() == true })
        waitForTextInReader(string(R.string.book_end_next))
        rule.onNodeWithText(string(R.string.book_end_mark_read)).performScrollTo().performClick()
        waitForTextInReader(string(R.string.book_end_marked))
        val finished = runBlocking { checkNotNull(library.book(current.id)) }
        assertEquals(ReadingStatus.Read, finished.status)
        assertTrue(finished.finishedAt > 0)

        assertTrue(next.delete())
        rule.onNodeWithText(string(R.string.book_read)).performScrollTo().performClick()
        waitForTextInReader(string(R.string.book_unavailable))
        assertEquals(last.xpointer, reader.state.value.page?.xpointer)
        next.writeBytes(bytes)
        rule.onNodeWithText(string(R.string.book_read)).performScrollTo().performClick()
        waitFor("the next book is open") { reader.state.value.book?.title == nextTitle && reader.state.value.page != null }
        assertEquals(finished.finishedAt, runBlocking { library.book(current.id)?.finishedAt })
    }

    @Test
    fun theLastSpreadOffersToFinishAnAlreadyReadBookWithoutAMissingNextBook() {
        val library = Library.inMemory(activity)
        val saved = runBlocking {
            library.open(book, title, "").also { library.markFinished(it.id) }
            checkNotNull(library.lastOpened())
        }
        val reader = ReaderViewModel(activity.application, library) {}
        made = reader
        rule.setContent {
            MaterialTheme {
                BoxWithConstraints {
                    Box(Modifier.height(maxHeight / 3)) {
                        ReaderScreen(book, onClose = {}, viewModel = reader)
                    }
                }
            }
        }
        waitFor("a spread is shown") { reader.state.value.let { !it.busy && it.page?.turnStep == 2 } }
        rule.runOnIdle { reader.goToProgress(1f) }
        waitFor("the last spread is shown") { reader.state.value.page?.let { it.index + it.turnStep >= it.pageCount } == true }
        rule.onNodeWithTag("book-end").assertDoesNotExist()
        tapPage(0.9f, 0.5f)
        waitForTextInReader(string(R.string.book_end_marked))
        rule.onNodeWithText(string(R.string.book_end_next)).assertDoesNotExist()
        rule.onNodeWithText(string(R.string.book_end_mark_read)).assertDoesNotExist()
        assertEquals(saved.finishedAt, runBlocking { library.book(saved.id)?.finishedAt })
    }

    private fun waitForTextInReader(text: String) =
        rule.waitUntil(TIMEOUT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private companion object {
        // An emulator on a shared CI machine can stall for seconds; only a failing wait lasts this long.
        const val TIMEOUT = 30_000L
    }
}
