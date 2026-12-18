package org.evsyukov.perigee.reader

import android.app.Application
import android.content.Context
import android.util.Log
import android.graphics.Point
import android.graphics.Rect
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.evsyukov.perigee.R
import org.evsyukov.perigee.data.Accounts
import org.evsyukov.perigee.data.Alignment
import org.evsyukov.perigee.data.Book
import org.evsyukov.perigee.data.Bookmark
import org.evsyukov.perigee.data.ColorScheme
import org.evsyukov.perigee.data.SchemeMode
import org.evsyukov.perigee.data.Hinting
import org.evsyukov.perigee.data.Library
import org.evsyukov.perigee.data.Quote
import org.evsyukov.perigee.data.ReadAloudEngine
import org.evsyukov.perigee.data.ReaderPreferences
import org.evsyukov.perigee.data.ReaderPrefs
import org.evsyukov.perigee.data.ReadingStatus
import org.evsyukov.perigee.data.RemotePosition
import org.evsyukov.perigee.diagnostics.Diagnostics
import org.evsyukov.perigee.engine.BookReader
import org.evsyukov.perigee.engine.Engine
import org.evsyukov.perigee.engine.EngineSettings
import org.evsyukov.perigee.library.localCopy
import org.evsyukov.perigee.library.nextInSeries
import org.evsyukov.perigee.engine.EngineTrace
import org.evsyukov.perigee.engine.Highlight
import org.evsyukov.perigee.engine.HintingMode
import org.evsyukov.perigee.engine.Layout
import org.evsyukov.perigee.engine.Page
import org.evsyukov.perigee.engine.PageColors
import org.evsyukov.perigee.engine.SearchHit
import org.evsyukov.perigee.engine.TextAlign
import org.evsyukov.perigee.engine.TextRange
import org.evsyukov.perigee.engine.TocEntry
import org.evsyukov.perigee.server.Server
import org.evsyukov.perigee.server.SyncWork
import org.json.JSONException

/** The size of the area the page is shown in, in pixels, and the screen density. */
data class Viewport(
    val width: Int, val height: Int, val density: Float, val densityDpi: Int,
    /** The strip above the area that the page keeps clear of, as under a camera cutout, in pixels. */
    val clearAbove: Int = 0,
)

/** Text the reader is selecting, with where it lies on the page shown. */
data class Selection(val range: TextRange, val rects: List<Rect>, val anchorX: Int, val anchorY: Int) {
    /** A point on the first glyph selected: the selection stretched from it keeps its start. */
    val startPoint: Point? get() = rects.firstOrNull()?.let { Point(it.left, it.centerY()) }

    /** A point on the last glyph selected: the selection stretched from it keeps its end. */
    val endPoint: Point? get() = rects.lastOrNull()?.let { Point(it.right - 1, it.centerY()) }
}

/** A quote the reader touched, with where it lies on the page shown. */
data class QuoteTouch(val quote: Quote, val rects: List<Rect>)

data class SearchState(val query: String = "", val running: Boolean = false, val hits: List<SearchHit>? = null)

/** What a touch on the page turned out to be, for the screen to act on. */
sealed interface TapResult {
    /** The touch was used up: a link was followed, a selection dropped. */
    data object Handled : TapResult

    /** A link that leads out of the book. */
    data class ExternalLink(val url: String) : TapResult

    data class Footnote(val text: String) : TapResult

    /** Nothing under the touch; the screen decides by where it was. */
    data object Nothing : TapResult
}

enum class ReaderSyncStatus { Waiting, SignIn }

data class ReaderState(
    val book: Book? = null,
    val failed: Boolean = false,
    /** The book is being opened or laid out again; touches wait for nothing and are dropped. */
    val busy: Boolean = false,
    val page: Page? = null,
    /** Which way the page shown was reached, for the turn animation: 1 forward, -1 back, 0 a jump. */
    val turned: Int = 0,
    val toc: List<TocEntry> = emptyList(),
    val fontFaces: List<String> = emptyList(),
    val bookmarks: List<Bookmark> = emptyList(),
    val quotes: List<Quote> = emptyList(),
    /** The bookmark on the page shown, if it has one. */
    val pageBookmark: Bookmark? = null,
    val selection: Selection? = null,
    val quoteTouch: QuoteTouch? = null,
    val canGoBack: Boolean = false,
    val search: SearchState = SearchState(),
    /** A place the reader got to somewhere else, later than here, and has not decided about. */
    val offer: RemotePosition? = null,
    val syncStatus: ReaderSyncStatus? = null,
    /** About how many characters a line of the book holds as it is laid out; null when the pages shown are not text enough. */
    val charsPerLine: Int? = null,
    /** A font trial under way or just finished; null when there is none. */
    val fontTrial: FontTrialState? = null,
) {
    /** The contents entry the page shown belongs to. */
    val chapter: TocEntry? get() = page?.let { shown -> toc.lastOrNull { it.page <= shown.index } }
}

/** Where the reader's place and the pages they read are written: the library, unless a test holds the writes back. */
internal interface ReadingStore {
    suspend fun savePosition(bookId: String, xpointer: String, progress: Float)
    suspend fun addPageRead(bookId: String, page: Int, totalPages: Int, startedAt: Long, seconds: Int)

    companion object {
        fun of(library: Library) = object : ReadingStore {
            override suspend fun savePosition(bookId: String, xpointer: String, progress: Float) =
                library.savePosition(bookId, xpointer, progress)

            override suspend fun addPageRead(bookId: String, page: Int, totalPages: Int, startedAt: Long, seconds: Int) =
                library.addPageRead(bookId, page, totalPages, startedAt, seconds)
        }
    }
}

/**
 * One book on the screen. Outlives rotations: the screen comes back to the
 * same open book and only tells its new size.
 */
class ReaderViewModel internal constructor(
    application: Application,
    private val library: Library,
    private val store: ReadingStore = ReadingStore.of(library),
    private val startSpeechService: (Context, SpeechRequest) -> Unit = { context, run -> ReadAloudService.start(context, run) },
    /** Asks the server about a book just opened, or come back to, see [Server.bookOpened]. */
    private val bookOpened: suspend (bookId: String) -> Unit,
) : AndroidViewModel(application) {

    @Suppress("unused") // The constructor the system makes the model with.
    constructor(application: Application) : this(application, Library.get(application), bookOpened = { Server.bookOpened(application, it) })

    private val preferences = ReaderPreferences.get(application)
    private val accounts = Accounts.of(library)
    internal val appearancePreferences get() = preferences

    internal suspend fun restoreAppearance(name: String?): String? {
        val faces = state.value.fontFaces.toSet()
        check(faces.isNotEmpty())
        val scheme = preferences.prefs.first().colorScheme
        val missingFace = if (name == null) preferences.undoAppearanceProfile(faces)
        else preferences.applyAppearanceProfile(name, faces)
        if (preferences.prefs.first().colorScheme != scheme) {
            lightSwitch.pause()
            preferences.update { it.copy(schemeMode = SchemeMode.Manual) }
        }
        return missingFace
    }

    private val _state = MutableStateFlow(ReaderState())
    val state: StateFlow<ReaderState> = _state.asStateFlow()

    private val readerFonts = ReaderFonts(application)
    private val fontsReady = CompletableDeferred<Unit>()
    private val _fonts = MutableStateFlow(FontPickerState())
    internal val fonts: StateFlow<FontPickerState> = _fonts.asStateFlow()

    private val _bookEnd = MutableStateFlow<BookEnd?>(null)
    internal val bookEnd = _bookEnd.asStateFlow()

    private val _prefs = MutableStateFlow(ReaderPrefs())
    val prefs: StateFlow<ReaderPrefs> = _prefs.asStateFlow()
    private var storedPrefs = ReaderPrefs()

    /** The diagnostic build's glyph edge profile for this reader session: 0 identity, 1 sample-4, 2 sample-7. */
    private val _glyphCoverage = MutableStateFlow(0)
    internal val glyphCoverage: StateFlow<Int> = _glyphCoverage.asStateFlow()
    private val shownGlyphCoverage: Int get() = if (Diagnostics.enabled) _glyphCoverage.value else 0

    private val _readingSetup = MutableStateFlow<ReadingSetupDraft?>(null)
    internal val readingSetup = _readingSetup.asStateFlow()

    internal fun startReadingSetup() {
        if (_state.value.page == null || _readingSetup.value != null) return
        _readingSetup.value = ReadingSetupDraft(before = storedPrefs)
    }

    internal fun changeReadingSetup(change: (ReaderPrefs) -> ReaderPrefs) = editReadingSetup { draft ->
        draft.edit(storedPrefs, change)
    }

    internal fun moveReadingSetup(delta: Int) = editReadingSetup { draft ->
        draft.copy(step = ReadingSetupStep.entries[(draft.step.ordinal + delta).coerceIn(ReadingSetupStep.entries.indices)])
    }

    internal fun nameReadingSetup(name: String) = editReadingSetup { it.copy(name = name.take(ReaderPreferences.PROFILE_NAME_LIMIT)) }

    private fun editReadingSetup(change: (ReadingSetupDraft) -> ReadingSetupDraft) {
        _readingSetup.update { draft -> draft?.let { if (it.saving) it else change(it).copy(error = null) } }
    }

    internal fun cancelReadingSetup() {
        _readingSetup.update { it?.takeIf { draft -> draft.saving } }
    }

    internal fun finishReadingSetup() {
        val draft = _readingSetup.value ?: return
        if (draft.saving || draft.step != ReadingSetupStep.Review || draft.name.isBlank()) return
        val saving = draft.copy(saving = true, error = null)
        _readingSetup.value = saving
        viewModelScope.launch {
            val error = try {
                if (!preferences.saveReadingSetup(draft.name, draft.before, draft.chosen)) ReadingSetupError.Conflict
                else {
                    if (draft.chosen.colorScheme != draft.before.colorScheme) {
                        preferences.update { it.copy(schemeMode = SchemeMode.Manual) }
                    }
                    null
                }
            } catch (_: IOException) {
                ReadingSetupError.Save
            } catch (_: JSONException) {
                ReadingSetupError.Save
            } catch (_: IllegalArgumentException) {
                ReadingSetupError.NameOrLimit
            }
            _readingSetup.compareAndSet(saving, error?.let { saving.copy(saving = false, error = it) })
        }
    }

    private fun previewPrefs(stored: ReaderPrefs, draft: ReadingSetupDraft?): ReaderPrefs = draft?.preview(stored) ?: stored

    /** The owner's CSS as it was before the last changes, the latest first: a bad edit can be taken back. */
    val previousUserCss: StateFlow<List<String>> =
        preferences.previousUserCss.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private var reader: BookReader? = null
    private var speechLanguage = ""
    private var speechRequest: SpeechRequest? = null
    private var speechObserver: Job? = null
    private val _speech = MutableStateFlow<SpeechState?>(null)
    internal val speech = _speech.asStateFlow()
    private var file: File? = null
    private var viewport: Viewport? = null
    private var applied: Triple<Int, Int, EngineSettings>? = null

    // Opening, re-laying out and closing must not overlap one another.
    private val layout = Mutex()
    private val viewports = KnownViewports.of(application)
    private var spareJob: Job? = null
    private val history = ArrayDeque<String>()
    private var searching: Job? = null
    private var turnsWaiting = 0

    // A finger moves faster than the engine answers: only its latest place matters.
    // [from] is where the stretch starts when it is not where the selection was started.
    private data class SelectRequest(val x: Int, val y: Int, val extend: Boolean, val from: Point? = null)
    private val selectRequests = Channel<SelectRequest>(Channel.CONFLATED)
    private var watching: Job? = null

    /** The page the reader is looking at and since when, for the time spent on it. */
    private data class Looking(val bookId: String, val page: Int, val pageCount: Int, val since: Long)
    private var looking: Looking? = null

    /** The app was put away with the book open: the reader may have read on in it elsewhere meanwhile. */
    private var away = false

    init {
        viewModelScope.launch {
            // Not collectLatest: a book being opened must not be dropped halfway
            // because another preference arrived.
            val saved = preferences.prefs.onEach { storedPrefs = it }
            combine(saved, _readingSetup, ::previewPrefs).distinctUntilChanged().collect { visible ->
                // A copy about to be laid out with the settings before must not hold up the new layout.
                if (visible != _prefs.value) spareJob?.cancel()
                _prefs.value = visible
                sync()
            }
        }
        viewModelScope.launch {
            try {
                showFontChoices(readerFonts.load())
            } catch (_: IOException) {
                _state.update { it.copy(fontFaces = Engine.fontFaces(application)) }
                _fonts.update { it.copy(error = R.string.font_download_failed) }
            } finally {
                fontsReady.complete(Unit)
            }
        }
        viewModelScope.launch {
            for (request in selectRequests) select(request)
        }
    }

    internal fun chooseFontFolder(folder: Uri?) = changeFonts(R.string.font_folder_failed) {
        readerFonts.readFolder(folder)
    }

    internal fun downloadFont(family: String) = changeFonts(R.string.font_download_failed) {
        readerFonts.download(family)
    }

    internal suspend fun matchingFonts(choices: FontChoices, locale: Locale) =
        readerFonts.matchingFonts(choices, locale)

    private fun changeFonts(error: Int, change: suspend () -> FontChoices) {
        if (_fonts.value.working) return
        _fonts.update { it.copy(working = true, error = null) }
        viewModelScope.launch {
            try {
                fontsReady.await()
                showFontChoices(change())
                spareJob?.cancel()
                sync()
            } catch (_: IOException) {
                _fonts.update { it.copy(error = error) }
            } catch (_: SecurityException) {
                _fonts.update { it.copy(error = error) }
            } finally {
                _fonts.update { it.copy(working = false) }
            }
        }
    }

    private fun showFontChoices(choices: FontChoices) {
        _state.update { it.copy(fontFaces = choices.available) }
        _fonts.update { it.copy(choices = choices) }
    }

    private fun bookLayout(prefs: ReaderPrefs, viewport: Viewport): Triple<Int, Int, EngineSettings> {
        val face = availableFont(prefs.fontFace, _state.value.fontFaces)
        val (width, height, settings) = laidOut(prefs.copy(fontFace = face), viewport, coverage = shownGlyphCoverage)
        return Triple(width, height, settings.copy(fontFilesRevision = Engine.fontFilesRevision))
    }

    /** Shows [file]; the same file again changes nothing. */
    fun open(file: File) {
        if (this.file == file) return
        _bookEnd.value = null
        _readingSetup.value = null
        _glyphCoverage.value = 0
        stopSpeech()
        this.file = file
        viewModelScope.launch {
            closeBook()
            sync()
        }
    }

    /** Puts the book away; the screen is free to show another. */
    fun close() {
        _bookEnd.value = null
        _readingSetup.value = null
        _glyphCoverage.value = 0
        stopSpeech()
        file = null
        viewModelScope.launch {
            closeBook()
            SyncWork.soon(getApplication())
        }
    }

    /**
     * The reader goes to the place they got to elsewhere. It is a jump like
     * any other: Back returns to where they were.
     */
    fun acceptOffer() {
        val offer = _state.value.offer ?: return
        navigate { open ->
            val shown = _state.value.page ?: return@navigate
            if (library.pendingOffer(offer.bookId) != offer) return@navigate
            val from = open.position
            // A place that cannot be found in this copy of the book is gone to by how far into the book it is.
            val page = offer.xpointer?.let { open.goTo(it) } ?: open.goToPage((offer.progress * (shown.pageCount - 1)).roundToInt())
            if (open.position != from) jumpedFrom(from)
            show(page)
            library.settleOffer(offer)
        }
    }

    /** The reader stays where they are; the place from elsewhere is not offered again. */
    fun declineOffer() {
        val offer = _state.value.offer ?: return
        viewModelScope.launch { layout.withLock { library.settleOffer(offer, stay = true) } }
    }

    /** The app is put away: the page is looked at no more, and what was read is to be sent. */
    fun paused() {
        if (_state.value.book != null) away = true
        act { open -> open.saveCache() }
        viewModelScope.launch {
            stopLooking()
            SyncWork.soon(getApplication())
        }
    }

    /**
     * The app is back: the page shown is looked at again, and the server is
     * asked, as when the book was opened, about a later place and the marks
     * made elsewhere meanwhile.
     */
    fun resumed() {
        val book = _state.value.book ?: return
        if (away) {
            away = false
            viewModelScope.launch { bookOpened(book.id) }
        }
        val page = _state.value.page ?: return
        if (looking == null) looking = Looking(book.id, page.index, page.pageCount, clock())
    }

    /** The page is looked at no more: the time spent on it is counted. */
    private suspend fun stopLooking(now: Long = clock()) {
        val was = looking ?: return
        looking = null
        count(was, now)
    }

    /**
     * Counts the time spent on a page that is left. A page glanced at on the
     * way to another is not read, and one left open for long was not read all
     * that time; the bounds are those KOReader counts by.
     */
    private suspend fun count(was: Looking, now: Long) {
        val seconds = ((now - was.since) / 1000).toInt()
        if (seconds < MIN_PAGE_SECONDS) return
        // Counted once the page is left, it is written though the task or the model is dropped meanwhile.
        withContext(NonCancellable) {
            store.addPageRead(was.bookId, was.page + 1, was.pageCount, was.since / 1000, seconds.coerceAtMost(MAX_PAGE_SECONDS))
        }
    }

    private suspend fun closeBook() = layout.withLock {
        stopLooking()
        watching?.cancel()
        searching?.cancel()
        reader?.close()
        reader = null
        applied = null
        history.clear()
        _bookEnd.value = null
        _state.update { ReaderState(fontFaces = it.fontFaces) }
    }

    /** The screen reports the area it has for the page. */
    /**
     * Whether a rotation brought the screen to the very area it settled at
     * before in that orientation: the book may be laid out for it already, and
     * there is nothing to wait for. A size changing within one orientation, as
     * with a split screen or a keyboard, passes through others on the way.
     */
    fun isSettled(viewport: Viewport): Boolean {
        val shown = this.viewport ?: return false
        return (shown.width > shown.height) != (viewport.width > viewport.height) && viewports.isKnown(viewport)
    }

    fun setViewport(viewport: Viewport) {
        Log.d(TAG, "page area $viewport${if (this.viewport == viewport) ", as before" else ""}")
        if (this.viewport == viewport) return
        this.viewport = viewport
        // A copy about to be laid out for a size no longer next must not hold up the page for this one.
        spareJob?.cancel()
        viewModelScope.launch { sync() }
    }

    fun updatePrefs(change: (ReaderPrefs) -> ReaderPrefs) = updatePrefs(change, restartSpeech = false)

    /** The diagnostic build's glyph edge profile, painted through the ordinary colour-only path. */
    internal fun setGlyphCoverage(coverage: Int) {
        if (!Diagnostics.enabled) return
        val chosen = coverage.coerceIn(0, DIAGNOSTIC_GLYPH_PROFILES - 1)
        if (chosen == _glyphCoverage.value) return
        spareJob?.cancel()
        _glyphCoverage.value = chosen
        viewModelScope.launch { sync() }
    }

    internal fun restartSpeechWithCurrentSettings(change: (ReaderPrefs) -> ReaderPrefs) = updatePrefs(change, restartSpeech = true)

    private fun updatePrefs(change: (ReaderPrefs) -> ReaderPrefs, restartSpeech: Boolean) {
        val restart = restartSpeech && speechRequest != null && _speech.value != null
        if (restart) stopSpeech()
        viewModelScope.launch {
            preferences.update { old ->
                change(old).also { new ->
                    if (new.schemeMode != old.schemeMode) {
                        if (new.schemeMode == SchemeMode.Manual) lightSwitch.pause() else lightSwitch.resume()
                    }
                    Diagnostics.event("prefs.request") {
                        "aa=${old.antialiasing}>${new.antialiasing} hint=${old.hinting}>${new.hinting} " +
                            "font=${Diagnostics.token(new.fontFace)} size=${new.fontSize}"
                    }
                }
            }
            if (restart && speechRequest == null && _speech.value == null) {
                startSpeech(prefs = preferences.prefs.first())
            }
        }
    }

    private val lightSwitch = LightSensorSwitch(viewModelScope) { dark -> automaticScheme(SchemeMode.Light) { dark } }

    /** A reading of the light sensor, in lux. */
    fun onLight(lux: Float) = lightSwitch.onLux(lux)

    internal fun onClock(minute: Int) = automaticScheme(SchemeMode.Schedule) {
        Warmth.isOn(it.nightFromMinute, it.nightToMinute, minute)
    }

    private fun automaticScheme(mode: SchemeMode, isDark: (ReaderPrefs) -> Boolean) {
        if (_prefs.value.schemeMode != mode) return
        viewModelScope.launch {
            preferences.update { prefs ->
                if (prefs.schemeMode != mode) prefs
                else {
                    val scheme = if (isDark(prefs)) prefs.nightScheme else prefs.dayScheme
                    if (prefs.colorScheme == scheme) prefs else prefs.copy(colorScheme = scheme)
                }
            }
        }
    }

    /** One screen forward or back. */
    fun turn(screens: Int) {
        enqueueTurn(screens)
    }

    /** Do not apply an action from a retired page, or queue another accessibility turn in flight. */
    internal fun turnFromAccessibility(page: Page, screens: Int): Boolean {
        val canTurn = when (screens) {
            -1 -> page.index > 0
            1 -> true
            else -> false
        }
        return canTurn && _state.value.page === page && turnsWaiting == 0 && enqueueTurn(screens)
    }

    private fun enqueueTurn(screens: Int): Boolean {
        // Touches made while the book is laid out, or faster than pages come,
        // must not pile up and then fire all at once.
        val open = reader ?: return false
        val shown = _state.value
        if (shown.busy || _bookEnd.value != null || turnsWaiting >= MAX_TURNS_WAITING) return false
        val page = shown.page ?: return false
        if (screens == 1 && turnsWaiting == 0 && page.index + page.turnStep >= page.pageCount) {
            val book = shown.book ?: return false
            offerBookEnd(book)
            return true
        }
        val run = speechRequest?.takeIf {
            when (it.state.value.phase) {
                SpeechPhase.Starting, SpeechPhase.Playing, SpeechPhase.Paused -> true
                else -> false
            }
        }
        if (run != null) {
            if (turnsWaiting == 0 && page.index == turnTarget(page, screens)) return false
            enqueueSpeechTurn(open, run, screens)
            return true
        }
        turnsWaiting++
        // The reader is reading: the second copy waits for the next pause.
        prepareSpareLater(SPARE_AFTER_TURN_MILLIS)
        viewModelScope.launch {
            // A turn waits for its page, not for the place and the time on the page before to be written down.
            val page = try {
                open.turn(screens)
            } finally {
                turnsWaiting--
            }
            show(page, turned = screens.coerceIn(-1, 1))
        }
        return true
    }

    private fun offerBookEnd(book: Book) {
        val loading = BookEnd(book.id, book.status == ReadingStatus.Read, busy = true)
        _bookEnd.value = loading
        viewModelScope.launch {
            val books = library.books().first()
            val current = books.firstOrNull { it.id == book.id }
            val ready = current?.let { loading.copy(marked = it.status == ReadingStatus.Read, next = nextInSeries(it, books), busy = false) }
            if (_bookEnd.value === loading) _bookEnd.value = ready
        }
    }

    internal fun dismissBookEnd() {
        _bookEnd.value = null
    }

    internal fun markBookFinished() {
        val shown = _bookEnd.value ?: return
        if (shown.busy || shown.marked) return
        val saving = shown.copy(busy = true)
        _bookEnd.value = saving
        viewModelScope.launch {
            library.markFinished(shown.bookId)
            SyncWork.soon(getApplication())
            if (_bookEnd.value === saving) _bookEnd.value = shown.copy(marked = true)
        }
    }

    internal fun openNextBook(onOpen: (File) -> Unit) {
        val shown = _bookEnd.value ?: return
        val nextId = shown.next?.id ?: return
        if (shown.busy) return
        val opening = shown.copy(busy = true, openFailed = false)
        _bookEnd.value = opening
        viewModelScope.launch {
            val file = library.book(nextId)?.let { localCopy(getApplication(), library, it) }
            if (_bookEnd.value !== opening) return@launch
            _bookEnd.value = if (file == null) shown.copy(openFailed = true) else null
            if (file != null) onOpen(file)
        }
    }

    private fun turnTarget(page: Page, screens: Int): Int {
        val last = page.pageCount - 1
        return (page.index + screens * page.turnStep).coerceIn(0, last - last % page.turnStep)
    }

    private fun enqueueSpeechTurn(open: BookReader, run: SpeechRequest, screens: Int) {
        val target = CompletableDeferred<String?>()
        val bookFile = file
        turnsWaiting++
        prepareSpareLater(SPARE_AFTER_TURN_MILLIS)
        // Retire the old utterance before rendering can yield to its completion callback.
        run.seekAfterPageTurn(target)
        viewModelScope.launch {
            try {
                layout.withLock {
                    if (reader !== open || file != bookFile) return@withLock
                    val before = _state.value.page ?: return@withLock
                    val wanted = turnTarget(before, screens)
                    // A cancelled speech move can already have changed the native cursor. Turn
                    // relative to the last published page, not to that unseen position.
                    val page = if (wanted == before.index) before else open.goToPage(wanted)
                    if (reader !== open || file != bookFile) return@withLock
                    if (page !== before) show(page, turned = screens.coerceIn(-1, 1))
                    target.complete(page.xpointer)
                }
            } finally {
                turnsWaiting--
                target.complete(null)
            }
        }
    }

    /** Jumps to a place, remembering where the reader came from. */
    fun goTo(xpointer: String) = navigate { open ->
        val from = _state.value.page?.xpointer
        val page = open.goTo(xpointer) ?: return@navigate
        if (from != null && page.index != _state.value.page?.index) jumpedFrom(from)
        show(page)
    }

    /** Jumps to a share of the book, 0..1, as from the progress line. */
    fun goToProgress(share: Float) = navigate { open ->
        val shown = _state.value.page ?: return@navigate
        val target = (share * (shown.pageCount - 1)).toInt()
        if (target == shown.index) return@navigate
        jumpedFrom(shown.xpointer)
        show(open.goToPage(target))
    }

    /** Returns to where the last jump was made from. */
    fun goBack() = navigate { open ->
        val from = history.removeLastOrNull() ?: return@navigate
        saveHistory()
        show(open.goTo(from) ?: return@navigate)
    }

    /** Remembers a place a jump is made from, here and in the library, for Back after a restart too. */
    private suspend fun jumpedFrom(xpointer: String) {
        history.addLast(xpointer)
        while (history.size > Library.MAX_JUMPS) history.removeFirst()
        saveHistory()
    }

    private suspend fun saveHistory() {
        val book = _state.value.book ?: return
        library.saveJumps(book.id, history.toList())
    }

    /**
     * Sorts out a touch at a point of the page: a link, a quote, a selection to
     * drop, or nothing. Answers on the main thread whatever dispatcher the caller
     * runs on: the screen changes its state with the answer.
     */
    suspend fun tap(x: Int, y: Int): TapResult = withContext(Dispatchers.Main.immediate) { sortOut(x, y) }

    private suspend fun sortOut(x: Int, y: Int): TapResult {
        val open = reader ?: return TapResult.Handled
        if (_state.value.busy) return TapResult.Handled
        val current = _state.value
        if (current.selection != null || current.quoteTouch != null) {
            _state.update { it.copy(selection = null, quoteTouch = null) }
            return TapResult.Handled
        }
        val link = open.read { it.linkAt(x, y) }
        if (link != null) {
            link.footnoteText?.let {
                return if (reader === open && _state.value.page === current.page && !_state.value.busy) {
                    TapResult.Footnote(it)
                } else TapResult.Handled
            }
            val target = link.target ?: return TapResult.ExternalLink(link.href)
            goTo(target)
            return TapResult.Handled
        }
        val touched = open.read { document ->
            current.quotes.firstNotNullOfOrNull { quote ->
                val rects = document.rects(quote.start, quote.end)
                if (rects.any { it.contains(x, y) }) QuoteTouch(quote, rects) else null
            }
        }
        if (touched != null) {
            _state.update { it.copy(quoteTouch = touched) }
            return TapResult.Handled
        }
        return TapResult.Nothing
    }

    /** Starts a selection with the word at a point, or stretches it from where it started to a new point. */
    fun select(x: Int, y: Int, extend: Boolean) {
        selectRequests.trySend(SelectRequest(x, y, extend))
    }

    /**
     * Stretches the selection from a point to another, as a handle at one of its
     * ends is dragged: [from] is a point on the end that stays.
     */
    fun stretch(from: Point, x: Int, y: Int) {
        selectRequests.trySend(SelectRequest(x, y, extend = true, from = from))
    }

    private suspend fun select(request: SelectRequest) {
        val open = reader ?: return
        val (x, y, extend) = request
        val anchor = _state.value.selection?.takeIf { extend }
        val fromX = request.from?.x ?: anchor?.anchorX ?: x
        val fromY = request.from?.y ?: anchor?.anchorY ?: y
        val selection = open.read { document ->
            document.select(fromX, fromY, x, y)?.let { range ->
                Selection(range, document.rects(range.start, range.end), fromX, fromY)
            }
        }
        // Dragging over a gap keeps what was selected so far.
        if (selection != null || !extend) _state.update { it.copy(selection = selection, quoteTouch = null) }
    }

    fun clearSelection() = _state.update { it.copy(selection = null, quoteTouch = null) }

    internal suspend fun quoteExport(bookId: String): QuoteExport? = layout.withLock {
        val current = _state.value
        val book = current.book?.takeIf { it.id == bookId } ?: return@withLock null
        val open = reader ?: return@withLock null
        val anchors = (current.quotes.map(Quote::start) + current.bookmarks.map(Bookmark::xpointer)).distinct()
        val order = open.read { it.positionOrder(anchors) }
        val ranks = buildMap { order.forEachIndexed { rank, index -> put(anchors[index], rank) } }
        QuoteExport(book.copy(progress = current.page?.progress ?: book.progress), current.quotes, current.bookmarks, ranks)
    }

    /** When the passage of the font trial now shown came on the screen. */
    private var trialShownAt = 0L

    /**
     * Starts a font trial over passages of the open book from the page shown on, or from its start when
     * too little text follows. Each available font gets one passage, in random order.
     */
    fun startFontTrial() = act { open ->
        val faces = _state.value.fontFaces.shuffled()
        if (faces.isEmpty()) return@act
        val (text, language) = open.read { doc ->
            fun textFrom(page: Int): String {
                val last = minOf(page + TRIAL_PAGES, doc.pageCount - 1)
                val start = doc.xpointerOfPage(page) ?: return ""
                val end = doc.xpointerOfPage(last) ?: return ""
                return doc.textBetween(start, end).orEmpty()
            }
            val ahead = textFrom(doc.currentPage)
            val text = if (FontTrial.passages(ahead, faces.size).size >= faces.size) ahead else textFrom(0)
            text to doc.info().language
        }
        val passages = FontTrial.passages(text, faces.size)
        val trial = FontTrialState(faces.take(passages.size), passages)
        // Fewer than two passages compare nothing: the trial ends at once and says why.
        if (passages.size < 2) {
            _state.update { it.copy(fontTrial = trial.copy(faces = emptyList(), passages = emptyList())) }
            return@act
        }
        trialLanguage = language
        _state.update { it.copy(fontTrial = trial) }
        showTrialPassage(trial)
    }

    /** The reader has read the passage shown: its speed is noted and the next font comes. */
    fun nextFontTrial() = act {
        val trial = _state.value.fontTrial ?: return@act
        if (trial.done || trial.page == null) return@act
        val words = FontTrial.wordCount(trial.passages[trial.step])
        val speed = FontTrial.wordsPerMinute(words, clock() - trialShownAt)
        val next = trial.copy(step = trial.step + 1, page = null, results = trial.results + (trial.faces[trial.step] to speed))
        _state.update { it.copy(fontTrial = next) }
        if (!next.done) showTrialPassage(next)
    }

    fun closeFontTrial() = _state.update { it.copy(fontTrial = null) }

    private var trialLanguage = ""

    /** Sets the passage of [trial]'s step in its font, as a page of the book would be laid out, and shows it. */
    private suspend fun showTrialPassage(trial: FontTrialState) {
        val viewport = viewport ?: return
        val (width, height, settings) = bookLayout(_prefs.value.copy(twoPagesInLandscape = false), viewport)
        val file = File(getApplication<Application>().cacheDir, "font-trial.html")
        file.writeText(trialHtml(trial.passages[trial.step], trialLanguage))
        val reader = BookReader.open(
            getApplication(), file, width, height, settings.copy(fontFace = trial.faces[trial.step]),
            densityDpi = viewport.densityDpi,
        )
        val page = try {
            reader.current()
        } finally {
            reader.close()
        }
        _state.update { state ->
            // The trial may have been closed meanwhile.
            if (state.fontTrial?.step == trial.step) state.copy(fontTrial = state.fontTrial.copy(page = page)) else state
        }
        trialShownAt = clock()
    }

    /** Turns the selection into a quote of the given colour. */
    fun quoteSelection(color: Int, note: String? = null) = act {
        val current = _state.value
        val book = current.book ?: return@act
        val range = current.selection?.range ?: return@act
        library.addQuote(book.id, range.start, range.end, range.text, color, current.chapter?.title, note)
        _state.update { it.copy(selection = null) }
    }

    fun updateQuote(quote: Quote, note: String?, color: Int) = act {
        library.updateQuote(quote.id, note, color)
        _state.update { it.copy(quoteTouch = null) }
    }

    fun removeQuote(quote: Quote) = act {
        library.removeQuote(quote.id)
        _state.update { it.copy(quoteTouch = null) }
    }

    /** Gives the quote a star, or takes it off. */
    fun toggleStar(quote: Quote) = act {
        library.starQuote(quote.id, !quote.starred)
        _state.update { it.copy(quoteTouch = null) }
    }

    /** Marks the page shown, or takes its mark away. */
    fun toggleBookmark() = act { open ->
        val current = _state.value
        val book = current.book ?: return@act
        val page = current.page ?: return@act
        val existing = current.pageBookmark
        if (existing != null) {
            library.removeBookmark(existing.id)
        } else {
            val text = open.read { document ->
                val next = document.xpointerOfPage(page.index + 1)
                next?.let { document.textBetween(page.xpointer, it) }.orEmpty()
            }
            library.addBookmark(book.id, page.xpointer, text.trim().take(BOOKMARK_TEXT_LENGTH), current.chapter?.title)
        }
    }

    fun removeBookmark(bookmark: Bookmark) = act { library.removeBookmark(bookmark.id) }

    /** Looks a phrase up in the whole book; a new search drops the one running. */
    fun search(query: String) {
        searching?.cancel()
        val open = reader
        if (query.isBlank() || open == null) {
            _state.update { it.copy(search = SearchState()) }
            return
        }
        _state.update { it.copy(search = SearchState(query, running = true)) }
        searching = viewModelScope.launch {
            val hits = open.read { it.search(query.trim()) }
            _state.update { it.copy(search = SearchState(query, running = false, hits = hits)) }
        }
    }

    private fun act(block: suspend (BookReader) -> Unit) {
        val open = reader ?: return
        viewModelScope.launch { block(open) }
    }

    private fun navigate(block: suspend (BookReader) -> Unit) {
        stopSpeech()
        val bookFile = file
        act { open ->
            // A jump supersedes speech but must not be overwritten by a page turn already in flight.
            layout.withLock { if (reader === open && file == bookFile) block(open) }
        }
    }

    internal fun startSpeech(fromSelection: Boolean = false, prefs: ReaderPrefs = _prefs.value) {
        val open = reader ?: return
        val shown = state.value
        val book = shown.book ?: return
        if (shown.busy || turnsWaiting != 0) return
        val start = if (fromSelection) shown.selection?.range?.start ?: return else open.position
        stopSpeech()
        val external = prefs.readAloudEngine.takeIf { it == ReadAloudEngine.External }
            ?.takeIf { prefs.externalTtsUrl.isNotBlank() }
            ?.let { ExternalTtsConfig(prefs.externalTtsUrl.trim(), prefs.externalTtsKey.trim()) }
        lateinit var run: SpeechRequest
        run = SpeechRequest(
            language = speechLanguage,
            start = start,
            load = { at, limit ->
                if (speechRequest === run) open.read { it.readAloudSpan(at, limit) } else null
            },
            previous = { at ->
                if (speechRequest === run) open.read { it.previousReadAloudStart(at) } else null
            },
            moveTo = { at ->
                layout.withLock {
                    if (speechRequest !== run || reader !== open || state.value.book?.id != book.id) return@withLock false
                    val page = open.goTo(at) ?: return@withLock false
                    if (speechRequest !== run) return@withLock false
                    show(page, turned = state.value.turned.takeIf { state.value.page === page } ?: 0)
                    true
                }
            },
            mapTiming = { span, start, end ->
                if (speechRequest !== run) null else open.read { doc ->
                    doc.speechRange(span, start, end)?.let { SpeechChunk(it.start, it.end) }
                }
            },
            timingEnabled = _prefs.map { it.highlightSpokenText },
            externalTts = external,
        )
        speechRequest = run
        _speech.value = run.state.value
        speechObserver = viewModelScope.launch {
            run.state.collect { live ->
                if (speechRequest === run) _speech.value = live.takeUnless { it.phase == SpeechPhase.Ended }
            }
        }
        clearSelection()
        startSpeechService(getApplication(), run)
    }

    internal fun speechCommand(command: SpeechCommand, rate: Float = 1f) {
        if (command == SpeechCommand.Stop) stopSpeech()
        else speechRequest?.dispatch?.invoke(command, rate)
    }

    /** Reads geometry from the published page without moving the cursor or repainting the book. */
    internal suspend fun speechRects(page: Page, chunk: SpeechChunk): List<Rect> = layout.withLock {
        val open = reader ?: return@withLock emptyList()
        val run = speechRequest ?: return@withLock emptyList()
        fun current() = state.value.page === page && !state.value.busy && speechRequest === run &&
            run.state.value.let { it.phase == SpeechPhase.Playing && it.chunk == chunk } &&
            _prefs.value.highlightSpokenText
        if (!current()) return@withLock emptyList()
        val rects = open.read { doc ->
            if (doc.currentPage == page.index) doc.rects(chunk.start, chunk.end) else emptyList()
        }
        if (current()) rects else emptyList()
    }

    private fun stopSpeech() {
        val run = speechRequest
        speechRequest = null
        speechObserver?.cancel()
        speechObserver = null
        if (run != null) ReadAloudService.stop(run)
        _speech.value = null
    }

    /**
     * Brings the engine in line with what was asked for last: the file, the
     * viewport, the preferences. Requests that arrive while a book is opening
     * wait their turn and then see the book that is open.
     */
    private suspend fun sync() = layout.withLock {
        val file = file ?: return
        val viewport = viewport ?: return
        val open = reader
        try {
            if (open == null) openBook(file, viewport) else relayOut(open, viewport)
            if (reader != null) viewports.remember(viewport)
        } finally {
            _state.update { it.copy(busy = false) }
        }
        // Just opened or turned, the reader looks for their place before turning a page: the copy for
        // the screen turned back is laid out now, as a reader who turns the screen may soon turn it back.
        prepareSpareLater(SPARE_AFTER_LAYOUT_MILLIS)
    }

    /**
     * A second copy of the book is laid out for the screen turned the other
     * way, so that turning it shows the book at once. Laying it out holds the
     * engine for as long as a rotation would: it waits [after] milliseconds,
     * and starts waiting anew when the reader turns a page meanwhile.
     */
    private fun prepareSpareLater(after: Long) {
        spareJob?.cancel()
        spareJob = viewModelScope.launch {
            delay(after)
            val open = reader ?: return@launch
            val shown = viewport ?: return@launch
            val other = viewports.otherThan(shown) ?: return@launch
            val (width, height, settings) = bookLayout(_prefs.value, other)
            open.prepareSpare(Layout(settings, width, height))
        }
    }

    private suspend fun openBook(file: File, viewport: Viewport) {
        _state.update { it.copy(busy = true) }
        try {
            fontsReady.await()
            val saved = preferences.prefs.first().also { storedPrefs = it }
            val prefs = previewPrefs(saved, _readingSetup.value).also { _prefs.value = it }
            val target = bookLayout(prefs, viewport)
            val (width, height, settings) = target
            val open = BookReader.open(
                getApplication(), file, width, height, settings, densityDpi = viewport.densityDpi,
            )
            reader = open
            applied = target
            Diagnostics.event("reader.open") { traced(settings, width, height) }
            val info = open.read { it.info() }
            speechLanguage = info.language
            val book = library.open(file, info.title, info.authors)
            book.xpointer?.let { open.goTo(it) }
            history.addAll(book.jumpedFrom)
            val toc = open.read { it.toc() }
            val charsPerLine = open.read { it.charsPerLine() }
            _state.update { it.copy(book = book, toc = toc, failed = false, charsPerLine = charsPerLine) }
            watch(book)
            show(open.current())
            // Not waited for: the reader reads meanwhile, and is told if there is a later place.
            viewModelScope.launch { bookOpened(book.id) }
        } catch (e: IllegalArgumentException) {
            _state.update { it.copy(failed = true) }
        }
    }

    private suspend fun relayOut(open: BookReader, viewport: Viewport) {
        val target = bookLayout(_prefs.value, viewport)
        // Most preferences are about controls and leave the pages as they are.
        if (target == applied) return
        _state.update { it.copy(busy = true) }
        val started = System.nanoTime()
        val (width, height, settings) = target
        Diagnostics.event("reader.relayout") { traced(settings, width, height) }
        val page = open.apply(settings, width, height)
        applied = target
        _state.update { it.copy(selection = null, quoteTouch = null) }
        show(page)
        // The page is there: touches count from now on, not once the contents are counted too.
        _state.update { it.copy(busy = false) }
        Log.d(TAG, "new layout shown in ${(System.nanoTime() - started) / 1_000_000} ms")
        Diagnostics.event("reader.relayout.shown") {
            "bitmap=${EngineTrace.idOf(page.bitmap)} ms=${(System.nanoTime() - started) / 1_000_000}"
        }
        // Page numbers of the contents moved with the layout; the page is not kept waiting for them.
        val toc = open.read { it.toc() }
        val charsPerLine = open.read { it.charsPerLine() }
        _state.update { it.copy(toc = toc, charsPerLine = charsPerLine) }
    }

    /** Keeps the lists of the book's marks current and the quotes painted on the pages. */
    private fun watch(book: Book) {
        watching?.cancel()
        watching = viewModelScope.launch {
            launch {
                library.observeBook(book.id).collect { updated ->
                    _state.update { if (updated != null && it.book?.id == book.id) it.copy(book = updated) else it }
                }
            }
            launch {
                library.bookmarks(book.id).collectLatest { bookmarks ->
                    _state.update { it.copy(bookmarks = bookmarks) }
                    _state.value.page?.let { markBookmark(it) }
                }
            }
            launch {
                library.offerOf(book.id).collect { offer -> _state.update { it.copy(offer = offer) } }
            }
            launch {
                combine(library.observeUnsent(book.id), accounts.account()) { pending, account ->
                    when {
                        !pending || account == null -> null
                        accounts.tokensOf(account)?.refresh.isNullOrEmpty() -> ReaderSyncStatus.SignIn
                        else -> ReaderSyncStatus.Waiting
                    }
                }.collect { status ->
                    _state.update { if (it.book?.id == book.id) it.copy(syncStatus = status) else it }
                }
            }
            launch {
                library.quotes(book.id).collectLatest { quotes ->
                    _state.update { it.copy(quotes = quotes) }
                    val open = reader ?: return@collectLatest
                    show(open.setHighlights(quotes.map { Highlight(it.start, it.end, it.color) }), _state.value.turned)
                }
            }
        }
    }

    private suspend fun show(page: Page, turned: Int = 0) {
        // The page is looked at from the moment it is shown, not from when the place is written down.
        val now = clock()
        // The page and its bookmark appear together: the ribbon of the page
        // before must not stay on the new one for a moment.
        val bookmark = bookmarkOn(page)
        _state.update {
            it.copy(
                page = page, turned = turned, pageBookmark = bookmark, canGoBack = history.isNotEmpty(),
                selection = null, quoteTouch = null,
            )
        }
        Diagnostics.event("page.shown") { "bitmap=${EngineTrace.idOf(page.bitmap)} page=${page.index} turned=$turned" }
        val open = reader ?: return
        val book = _state.value.book ?: return
        // The page shown is looked at from here, before anything is written: the app put away while
        // the place or the page before is being written ends this page, not the one before.
        val was = looking
        val left = if (away) {
            null
        } else if (was == null || was.page != page.index || was.pageCount != page.pageCount) {
            looking = Looking(book.id, page.index, page.pageCount, now)
            was
        } else {
            null
        }
        val position = open.position
        // Both are written though the task that showed the page is dropped meanwhile.
        withContext(NonCancellable) {
            store.savePosition(book.id, position, page.progress)
            left?.let { count(it, now) }
        }
    }

    private suspend fun markBookmark(page: Page) {
        val bookmark = bookmarkOn(page)
        _state.update { if (it.page === page) it.copy(pageBookmark = bookmark) else it }
    }

    private suspend fun bookmarkOn(page: Page): Bookmark? {
        val open = reader ?: return null
        val bookmarks = _state.value.bookmarks
        if (bookmarks.isEmpty()) return null
        val screen = page.index until page.index + screenPages()
        return open.read { document -> bookmarks.firstOrNull { document.pageOf(it.xpointer) in screen } }
    }

    private fun screenPages(): Int = viewport?.let { if (twoUp(_prefs.value, it)) 2 else 1 } ?: 1

    /** How the glyphs of a layout are drawn, for the diagnostic trace. */
    private fun traced(settings: EngineSettings, width: Int, height: Int) =
        "aa=${settings.antialiasing} hint=${settings.hinting.engine} font=${Diagnostics.token(settings.fontFace)} " +
            "size=${settings.fontSize} w=$width h=$height"

    override fun onCleared() {
        stopSpeech()
        // Closing waits for the engine thread, which outlives this model.
        reader?.let { open -> GlobalScope.launch { open.close() } }
    }

    companion object {
        private const val BOOKMARK_TEXT_LENGTH = 120
        private const val MIN_PAGE_SECONDS = 5
        private const val MAX_PAGE_SECONDS = 120

        /**
         * Whether the reader may choose how glyphs are drawn: smoothing, hinting, ligatures and
         * sub-pixel placement. Off until #147 is fixed: switching smoothing on can end the app.
         * While off, the controls are not shown and the engine draws with its defaults, whatever
         * an earlier version stored; the stored choices are kept for when the controls return.
         */
        const val GLYPH_DRAWING_CHOSEN = false

        /** [GLYPH_DRAWING_CHOSEN], or the diagnostic build, which must switch smoothing to trace #147. */
        val glyphDrawingChosen: Boolean get() = GLYPH_DRAWING_CHOSEN || Diagnostics.enabled

        /** Glyph edge profiles in the diagnostic build: 0 identity, 1 sample-4, 2 sample-7. */
        internal const val DIAGNOSTIC_GLYPH_PROFILES = 3

        /** The time pages are timed by; the tests set their own. */
        internal var clock: () -> Long = System::currentTimeMillis

        /** Pages of the book read through for the passages of a font trial. */
        private const val TRIAL_PAGES = 40

        /** A passage as a page of its own, in the book's language for hyphenation. */
        internal fun trialHtml(passage: String, language: String): String {
            fun escaped(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            val paragraphs = passage.split('\n').joinToString("") { "<p>${escaped(it)}</p>" }
            return """<!DOCTYPE html><html lang="${escaped(language)}"><head><meta charset="utf-8"/></head><body>$paragraphs</body></html>"""
        }

        // One turn in flight and one behind it: enough for a quick double tap.
        private const val MAX_TURNS_WAITING = 2

        /** Two pages side by side only make sense on a screen wider than it is tall. */
        fun twoUp(prefs: ReaderPrefs, viewport: Viewport) =
            prefs.twoPagesInLandscape && viewport.width > viewport.height

        private const val TAG = "Perigee.Reader"

        // How long after a layout, and after a turned page, the second copy of the book is laid out.
        private const val SPARE_AFTER_LAYOUT_MILLIS = 300L
        private const val SPARE_AFTER_TURN_MILLIS = 3_000L

        // Margins in dp: at the sides, at the top and at the bottom of the screen; narrow and wide. They are
        // those measured in ReadEra on a 560 dpi phone: its wide margins widen the sides (30 px to 120 px) and
        // leave the top and bottom nearly as they were. Over seven pages its last line ended 75 to 161 px from
        // the bottom edge; with 12 dp there the last line here ended 49 to 141 px from it.
        private const val SIDE_NARROW = 8
        private const val SIDE_WIDE = 34
        private const val TOP_NARROW = 12
        private const val TOP_WIDE = 16
        private const val BOTTOM_NARROW = 20
        private const val BOTTOM_WIDE = 23
        private const val BELOW_STRIP_NARROW = 1
        private const val BELOW_STRIP_WIDE = 2

        /**
         * Page size and engine settings for the reader's preferences.
         *
         * The engine makes the gap between two pages as wide as one side margin,
         * which reads as too tight. With two pages the book is therefore laid out
         * with doubled side margins on a canvas wider than the screen, and the
         * screen crops the surplus off both edges: the gap doubles while the
         * outer margins stay as chosen.
         */
        fun laidOut(
            prefs: ReaderPrefs,
            viewport: Viewport,
            glyphDrawingChosen: Boolean = this.glyphDrawingChosen,
            coverage: Int = 0,
        ): Triple<Int, Int, EngineSettings> {
            fun px(dp: Int) = (dp * viewport.density).toInt()
            val drawing = if (glyphDrawingChosen) prefs else ReaderPrefs()
            val twoPages = twoUp(prefs, viewport)
            val side = px(if (prefs.pageMargins) SIDE_WIDE else SIDE_NARROW)
            val top = px(if (prefs.pageMargins) TOP_WIDE else TOP_NARROW)
            val overdraw = if (twoPages) side else 0
            val profile = coverage.coerceIn(0, DIAGNOSTIC_GLYPH_PROFILES - 1)
            val colors = colorsOf(prefs.colorScheme).let { if (profile == 0) it else it.copy(coverage = profile) }
            val settings = EngineSettings(
                fontFace = prefs.fontFace,
                overrideBookFont = prefs.overrideBookFont,
                bookStyleOverrides = prefs.bookStyleOverrides.fold(0) { flags, property -> flags or property.flag },
                fontSize = px(prefs.fontSize),
                fontWeight = prefs.fontWeight,
                antialiasing = drawing.antialiasing,
                hinting = when (drawing.hinting) {
                    Hinting.Auto -> HintingMode.Auto
                    Hinting.Native -> HintingMode.Native
                    Hinting.Off -> HintingMode.Off
                },
                ligatures = drawing.ligatures,
                fractionalPositioning = drawing.fractionalPositioning.coerceIn(ReaderPrefs.FRACTIONAL_STEPS),
                monospaceSizePercent = prefs.monospaceSizePercent
                    .coerceIn(ReaderPrefs.MONOSPACE_SIZES.first, ReaderPrefs.MONOSPACE_SIZES.last),
                footnotes = prefs.pageFootnotes,
                lineSpacingPercent = prefs.lineSpacingPercent,
                marginHorizontal = side + overdraw,
                // A strip left clear above the page, as under a camera cutout, is margin already: only what
                // it falls short of is added, and a little so that the text does not sit on its very edge.
                marginTop = maxOf(top - viewport.clearAbove, px(if (prefs.pageMargins) BELOW_STRIP_WIDE else BELOW_STRIP_NARROW)),
                marginBottom = px(if (prefs.pageMargins) BOTTOM_WIDE else BOTTOM_NARROW),
                textAlign = when (prefs.alignment) {
                    Alignment.Justify -> TextAlign.Justify
                    Alignment.Left -> TextAlign.Left
                    Alignment.Center -> TextAlign.Center
                    Alignment.Right -> TextAlign.Right
                },
                hyphenation = prefs.hyphenation,
                paragraphSpacingPercent = prefs.paragraphSpacingPercent,
                paragraphIndent = prefs.paragraphIndent,
                colors = colors,
                twoPages = twoPages,
                userCss = prefs.userCss,
                // The screen shows only `side` of the doubled margin: what hangs past it would be cut off.
                visibleMarginHorizontal = if (twoPages) side else null,
            )
            return Triple(viewport.width + 2 * overdraw, viewport.height, settings)
        }

        fun colorsOf(scheme: ColorScheme): PageColors = when (scheme) {
            ColorScheme.Day -> PageColors.Day
            ColorScheme.Night -> PageColors.Night
            ColorScheme.Oled -> PageColors.Oled
            ColorScheme.Sepia -> PageColors.Sepia
            ColorScheme.Paper -> PageColors.Paper
            ColorScheme.Psl -> PageColors.Psl
            ColorScheme.WarmNight -> PageColors.WarmNight
        }
    }
}
