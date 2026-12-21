package org.evsyukov.perigee.reader

import android.content.Context
import android.graphics.Bitmap
import android.view.WindowManager
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.evsyukov.perigee.R
import org.evsyukov.perigee.data.Alignment as TextAlignment
import org.evsyukov.perigee.data.Book
import org.evsyukov.perigee.data.Bookmark
import org.evsyukov.perigee.data.Library
import org.evsyukov.perigee.data.Quote
import org.evsyukov.perigee.data.ReaderPreferences
import org.evsyukov.perigee.data.ReaderPrefs
import org.evsyukov.perigee.data.SchemeMode
import org.evsyukov.perigee.engine.Page
import org.evsyukov.perigee.engine.ReadAloudSpan
import org.evsyukov.perigee.engine.SearchHit
import org.evsyukov.perigee.engine.TextRange
import org.evsyukov.perigee.engine.TocEntry
import org.evsyukov.perigee.library.trialBookMatches
import org.evsyukov.perigee.library.validatedReadingCopy
import org.json.JSONObject
import org.json.JSONTokener

/** Only EPUB can enter the reader without a text conversion. */
internal fun isTrialEpub(file: File): Boolean =
    file.name.lowercase(Locale.ROOT).endsWith(".epub")

/** What the WebView trial reader reported for its current view. */
internal data class TrialTocEntry(val label: String, val href: String)

internal data class TrialSelection(val start: String, val end: String, val text: String)

internal data class TrialSearchResult(val cfi: String, val text: String)

internal data class TrialPageState(
    val ready: Boolean = false,
    val error: String? = null,
    val cfi: String? = null,
    val title: String? = null,
    val toc: List<TrialTocEntry> = emptyList(),
    val fraction: Float = 0f,
    val menu: Int = 0,
    val selection: TrialSelection? = null,
    val popupOpen: Boolean = false,
    val canGoBack: Boolean = false,
    val external: String? = null,
    val results: List<TrialSearchResult> = emptyList(),
    val searching: Boolean = false,
    val settingsResult: Int = 0,
)

/** Existing font choices and the files served to the trial page at `/fonts/<key>`. */
internal data class TrialFonts(
    val choices: FontChoices,
    val files: Map<String, File>,
    val paths: Map<String, String>,
)

private enum class TrialPanel {
    None, Menu, Settings, Fonts, Contents, Search, BookStyles, Styles, ScreenControls, AppearanceProfiles,
}

private class TrialWebSession {
    var readingCopy: File? = null
    val fontFiles = java.util.concurrent.ConcurrentHashMap<String, File>()
    var webView: WebView? = null
    var opened = false
    var lastSettings: String? = null
    var pendingSettings: String? = null
    var revision = 0
    var rejected: String? = null
    var pendingSince = 0L
    var lastMenu = 0
    var savedCfi: String? = null
    var savedFraction = -1f
    var handledExternal: String? = null
    var speechRequest: SpeechRequest? = null
    var speechObserver: Job? = null
}

/**
 * Stage 1 integrated reading screen: the existing Compose controls, preferences, fonts and
 * position store, with a WebView supplied by the foliate-js trial.
 */
@Composable
internal fun TrialReaderScreen(
    file: File,
    onClose: () -> Unit,
    webViewFactory: (Context, File, Map<String, File>) -> WebView = ::trialWebView,
    fontLoader: suspend (Context) -> TrialFonts = { prepareTrialFonts(it) },
    speechStarter: (Context, SpeechRequest) -> Unit = { ctx, run -> ReadAloudService.start(ctx, run) },
    openExternal: (Context, String) -> Unit = { ctx, url -> openTrialExternalLink(ctx, url) },
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val preferences = remember { ReaderPreferences.get(appContext) }
    var storedPrefs by remember { mutableStateOf<ReaderPrefs?>(null) }
    LaunchedEffect(preferences) { preferences.prefs.collect { storedPrefs = it } }
    val prefs = storedPrefs ?: ReaderPrefs()
    val previousUserCss by preferences.previousUserCss.collectAsStateWithLifecycle(initialValue = emptyList())
    val library = remember { Library.get(appContext) }
    val readerFonts = remember { ReaderFonts(appContext) }
    val scope = rememberCoroutineScope()

    var panel by rememberSaveable { mutableStateOf(TrialPanel.None) }
    var fontSetup by remember { mutableStateOf<TrialFonts?>(null) }
    var picker by remember { mutableStateOf(FontPickerState()) }
    var book by remember(file) { mutableStateOf<Book?>(null) }
    var loadFailed by remember { mutableStateOf(false) }
    var pageState by remember { mutableStateOf(TrialPageState()) }
    var bookmarks by remember { mutableStateOf<List<Bookmark>>(emptyList()) }
    var quotes by remember { mutableStateOf<List<Quote>>(emptyList()) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchStarted by rememberSaveable { mutableStateOf(false) }
    var externalUrl by remember { mutableStateOf<String?>(null) }
    var speech by remember { mutableStateOf<SpeechState?>(null) }
    val session = remember(file) { TrialWebSession() }
    var failedSettings by remember(file) { mutableStateOf<String?>(null) }
    val settingsScroll = rememberScrollState()

    DisposableEffect(session) {
        onDispose {
            session.speechObserver?.cancel()
            session.speechObserver = null
            session.speechRequest?.let { ReadAloudService.stop(it) }
            session.speechRequest = null
            session.webView?.destroy()
            session.readingCopy?.delete()
            session.webView = null
        }
    }

    val onChange: ((ReaderPrefs) -> ReaderPrefs) -> Unit = { change ->
        scope.launch { preferences.update(change) }
    }

    fun changeFonts(error: Int, action: suspend () -> FontChoices) {
        if (picker.working) return
        val before = picker
        picker = picker.copy(working = true, error = null)
        scope.launch {
            try {
                action()
                val loaded = prepareTrialFonts(appContext, readerFonts)
                session.fontFiles.putAll(loaded.files)
                fontSetup = loaded
                picker = FontPickerState(choices = loaded.choices)
            } catch (_: IOException) {
                picker = before.copy(working = false, error = error)
            } catch (_: SecurityException) {
                picker = before.copy(working = false, error = error)
            } finally {
                if (picker.working) picker = picker.copy(working = false)
            }
        }
    }

    LaunchedEffect(file) {
        try {
            val loaded = withContext(Dispatchers.IO) { fontLoader(appContext) }
            session.fontFiles.putAll(loaded.files)
            fontSetup = loaded
            picker = FontPickerState(choices = loaded.choices)
        } catch (_: IOException) {
            val empty = TrialFonts(FontChoices(emptyList(), emptySet(), null, true), emptyMap(), emptyMap())
            fontSetup = empty
            picker = FontPickerState(choices = empty.choices, error = R.string.font_download_failed)
        } catch (_: SecurityException) {
            val empty = TrialFonts(FontChoices(emptyList(), emptySet(), null, true), emptyMap(), emptyMap())
            fontSetup = empty
            picker = FontPickerState(choices = empty.choices, error = R.string.font_download_failed)
        }
    }

    LaunchedEffect(file) {
        var converted: File? = null
        try {
            val opened = withContext(Dispatchers.IO) {
                val saved = library.books().first().firstOrNull { it.path == file.path || it.path == file.absolutePath }
                // Trial imports use SHA-256. Standalone fixtures can have a legacy partial-MD5 row.
                if (saved != null && saved.id.length == 64) {
                    val format = Library.formatOf(file.name)
                    if (format != saved.format || !trialBookMatches(file, saved.id, format)) {
                        throw IOException("Changed trial book")
                    }
                    if (!isTrialEpub(file)) {
                        converted = validatedReadingCopy(context.cacheDir, file, format, saved.title)
                    }
                } else {
                    TrialArchive.validate(file)
                }
                saved?.also { library.reopen(it) } ?: library.open(file, "", "")
            }
            session.readingCopy = converted
            converted = null
            book = opened
        } catch (_: IOException) {
            loadFailed = true
        } finally {
            converted?.delete()
        }
    }

    LaunchedEffect(book?.id) {
        val id = book?.id ?: return@LaunchedEffect
        launch { library.bookmarks(id).collect { bookmarks = it } }
        launch { library.quotes(id).collect { quotes = it } }
    }

    val available = fontSetup?.choices?.available.orEmpty()
    val face = availableFont(prefs.fontFace, available)
    val colors = ReaderViewModel.colorsOf(prefs.colorScheme, face)
    val paper = Color(0xFF000000 or colors.background.toLong())
    val ink = Color(0xFF000000 or colors.text.toLong())
    val minute by minuteOfDay()
    val (windowBrightness, _) = Dimming.split(prefs.brightness, prefs.dimBelowFlicker, MIN_BRIGHTNESS)
    TrialScreenBrightness(windowBrightness)
    ReaderSystemBars(
        menu = panel == TrialPanel.Menu,
        readingStatusBar = prefs.showReadingStatusBar && panel == TrialPanel.None,
        pageBackground = paper,
    )
    val pageInsets = readerPageInsets(prefs.showReadingStatusBar)

    val settingsJson = remember(prefs, fontSetup) {
        val fontPath = fontSetup?.paths?.get(face).orEmpty()
        trialSettingsJson(prefs, fontPath, face)
    }
    val currentSettings by rememberUpdatedState(settingsJson)

    fun updateAppearance(view: WebView, result: Int) {
        val now = android.os.SystemClock.elapsedRealtime()
        val pending = session.pendingSettings
        if (pending != null) {
            when (result) {
                session.revision -> {
                    session.lastSettings = pending
                    session.rejected = null
                    failedSettings = null
                }
                -session.revision -> {
                    failedSettings = pending.takeIf { session.rejected == it }
                    session.rejected = pending
                }
                else -> {
                    if (now - session.pendingSince < 10_000) return
                    // Keep observing a late result; never enqueue more work on a stalled renderer.
                    failedSettings = currentSettings
                    return
                }
            }
            session.pendingSettings = null
        }
        val desired = currentSettings
        if (failedSettings != desired) failedSettings = null
        if (session.rejected != desired) session.rejected = null
        if (failedSettings != null || session.lastSettings == desired) return
        val id = ++session.revision
        session.pendingSettings = desired
        session.pendingSince = now
        // A WebView evaluation callback cannot await a JavaScript Promise.
        val script = "window.trial.configure($desired).then(ok => window.trial.settingsResult = ok ? $id : -$id, " +
            "() => window.trial.settingsResult = -$id);"
        try {
            view.evaluateJavascript(script, null)
        } catch (_: RuntimeException) {
            session.pendingSettings = null
            if (session.rejected == desired) failedSettings = desired
            session.rejected = desired
        }
    }

    val lightSwitch = remember(scope) {
        LightSensorSwitch(scope) { dark ->
            scope.launch {
                preferences.update { p ->
                    if (p.schemeMode != SchemeMode.Light) p else {
                        val scheme = if (dark) p.nightScheme else p.dayScheme
                        if (p.colorScheme == scheme) p else p.copy(colorScheme = scheme)
                    }
                }
            }
        }
    }
    LightSensor(prefs.schemeMode == SchemeMode.Light, lightSwitch::onLux)
    LaunchedEffect(prefs.schemeMode) {
        if (prefs.schemeMode == SchemeMode.Light) lightSwitch.resume() else lightSwitch.pause()
    }
    LaunchedEffect(minute, prefs.schemeMode, prefs.dayScheme, prefs.nightScheme, prefs.nightFromMinute, prefs.nightToMinute) {
        if (prefs.schemeMode != SchemeMode.Schedule) return@LaunchedEffect
        val dark = Warmth.isOn(prefs.nightFromMinute, prefs.nightToMinute, minute)
        val scheme = if (dark) prefs.nightScheme else prefs.dayScheme
        if (prefs.colorScheme != scheme) {
            preferences.update { p ->
                if (p.schemeMode == SchemeMode.Schedule && p.colorScheme != scheme) p.copy(colorScheme = scheme) else p
            }
        }
    }

    val activity = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST) }
    LaunchedEffect(pageState.cfi) { activity.tryEmit(Unit) }
    ScreenOn(prefs.screenOnMinutes, activity)
    val hasLightSensor = remember { LightSensorSwitch.available(appContext) }

    fun evaluate(script: String) {
        val view = session.webView ?: return
        runCatching { view.evaluateJavascript(script, null) }
    }

    val pageBookmark = bookmarks.firstOrNull { bookmark ->
        !pageState.cfi.isNullOrBlank() && bookmark.xpointer == pageState.cfi
    }

    suspend fun visibleTrialText(): String? {
        val view = session.webView ?: return null
        return parseTrialString(evaluateSuspend(view, TRIAL_SPEECH_TEXT_SCRIPT))
    }

    fun clearSelection() {
        if (pageState.selection != null) pageState = pageState.copy(selection = null)
        evaluate(TRIAL_CLEAR_SELECTION_SCRIPT)
    }

    fun stopSpeech() {
        session.speechObserver?.cancel()
        session.speechObserver = null
        session.speechRequest?.let { ReadAloudService.stop(it) }
        session.speechRequest = null
        speech = null
    }

    fun startSpeechWith(text: String) {
        if (text.isBlank()) return
        stopSpeech()
        val language = book?.language?.takeIf { it.isNotBlank() } ?: Locale.getDefault().toLanguageTag()
        lateinit var run: SpeechRequest
        val previousOffsets = mutableMapOf<String, String>()
        run = SpeechRequest(
            language = language,
            start = "0",
            load = load@{ at, limit ->
                if (session.speechRequest !== run || limit <= 0) return@load null
                val start = at.toIntOrNull() ?: return@load null
                if (start !in text.indices || text[start].isLowSurrogate()) return@load null
                var end = start + minOf(limit, text.length - start)
                if (end < text.length && text[end].isLowSurrogate()) end--
                if (end == start) return@load null
                val next = end.toString().takeIf { end < text.length }
                if (next != null) previousOffsets[next] = at
                ReadAloudSpan(TextRange(at, end.toString(), text.substring(start, end)), next)
            },
            previous = { previousOffsets[it] },
            moveTo = { at -> at == "0" || at in previousOffsets || at == text.length.toString() },
            mapTiming = null,
            timingEnabled = flowOf(false),
            externalTts = null,
        )
        session.speechRequest = run
        speech = run.state.value
        session.speechObserver = scope.launch {
            run.state.collect { live ->
                if (session.speechRequest === run) speech = live.takeUnless { it.phase == SpeechPhase.Ended }
            }
        }
        speechStarter(appContext, run)
    }

    fun startSpeechFromSelection(selection: TrialSelection) {
        clearSelection()
        startSpeechWith(selection.text)
    }

    fun startSpeech() {
        scope.launch {
            val visible = visibleTrialText()
            if (!visible.isNullOrBlank()) startSpeechWith(visible)
        }
    }

    fun speechCommand(command: SpeechCommand, rate: Float = 1f) {
        if (command == SpeechCommand.Stop) stopSpeech() else session.speechRequest?.dispatch?.invoke(command, rate)
    }

    fun goToTarget(target: String) {
        if (target.isBlank()) return
        evaluate("if (window.trial) { window.trial.go(${JSONObject.quote(target)}); }")
    }

    fun goBack() = evaluate(TRIAL_FEATURES_BACK_SCRIPT)

    fun search(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            searchQuery = ""
            searchStarted = false
            evaluate(TRIAL_SEARCH_SCRIPT + "''); }")
            return
        }
        searchQuery = query
        searchStarted = true
        evaluate(TRIAL_SEARCH_SCRIPT + "${JSONObject.quote(trimmed)}); }")
    }

    fun toggleBookmark() {
        val owner = book ?: return
        val existing = pageBookmark
        scope.launch {
            if (existing != null) {
                library.removeBookmark(existing.id)
            } else {
                val cfi = pageState.cfi?.takeIf { it.isNotBlank() } ?: return@launch
                val text = visibleTrialText()?.trim().orEmpty().take(BOOKMARK_TEXT_LENGTH)
                library.addBookmark(owner.id, cfi, text, null)
            }
        }
    }

    fun addQuote(selection: TrialSelection, color: Int, note: String?) {
        val owner = book ?: return
        clearSelection()
        scope.launch {
            library.addQuote(owner.id, selection.start, selection.end, selection.text, color, null, note)
        }
    }

    suspend fun flushPosition() {
        val view = session.webView ?: return
        val id = book?.id ?: return
        val state = parseTrialState(evaluateSuspend(view, TRIAL_STATE_SCRIPT)) ?: return
        if (state.ready && !state.cfi.isNullOrBlank() && state.cfi != session.savedCfi) {
            library.savePosition(id, state.cfi, state.fraction)
        }
    }

    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) {
        scope.launch { flushPosition() }
    }

    fun close() {
        scope.launch {
            flushPosition()
            onClose()
        }
    }

    LaunchedEffect(file, book?.id, fontSetup != null, storedPrefs != null) {
        val openedBook = book ?: return@LaunchedEffect
        if (fontSetup == null || storedPrefs == null) return@LaunchedEffect
        val started = android.os.SystemClock.elapsedRealtime()
        while (isActive) {
            if (!pageState.ready && android.os.SystemClock.elapsedRealtime() - started > 30_000) {
                loadFailed = true
                break
            }
            val view = session.webView
            if (view == null) {
                delay(POLL_MILLIS)
                continue
            }
            val exists = evaluateSuspend(view, TRIAL_EXISTS_SCRIPT)?.trim() == "true"
            if (!exists) {
                delay(POLL_MILLIS)
                continue
            }
            if (!session.opened) {
                val cfi = openedBook.xpointer
                val script = "window.trial.open($currentSettings, ${cfi?.let(JSONObject::quote) ?: "null"});"
                runCatching { view.evaluateJavascript(script, null) }
                session.opened = true
                session.lastSettings = currentSettings
            } else {
                val state = parseTrialState(evaluateSuspend(view, TRIAL_STATE_SCRIPT))
                if (state != null) {
                    if (state.ready) updateAppearance(view, state.settingsResult)
                    if (pageState != state) pageState = state
                    val external = state.external
                    if (external == null) {
                        if (session.handledExternal != null) {
                            session.handledExternal = null
                            externalUrl = null
                        }
                    } else if (external != session.handledExternal) {
                        session.handledExternal = external
                        if (safeExternalUrl(external) != null) externalUrl = external
                        else evaluate(TRIAL_CLEAR_EXTERNAL_SCRIPT)
                    }
                    if (state.menu != session.lastMenu) {
                        val delta = state.menu - session.lastMenu
                        session.lastMenu = state.menu
                        if (delta > 0 && delta % 2 != 0) {
                            panel = when (panel) {
                                TrialPanel.None -> TrialPanel.Menu
                                TrialPanel.Menu -> TrialPanel.None
                                else -> panel
                            }
                        }
                    }
                    val cfi = state.cfi
                    if (state.ready && !cfi.isNullOrBlank() &&
                        (cfi != session.savedCfi || state.fraction != session.savedFraction)
                    ) {
                        try {
                            withContext(Dispatchers.IO) {
                                library.savePosition(openedBook.id, cfi, state.fraction)
                            }
                            session.savedCfi = cfi
                            session.savedFraction = state.fraction
                        } catch (_: IOException) {
                            // The next change or page will try again.
                        }
                    }
                }
            }
            delay(POLL_MILLIS)
        }
    }

    val displayBook = book?.let { b ->
        pageState.title?.takeIf { it.isNotBlank() }?.let { title -> b.copy(title = title) } ?: b
    }
    val syntheticPage = remember(pageState.cfi, pageState.fraction, colors) {
        Page(
            bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888),
            index = 0,
            pageCount = 1,
            xpointer = pageState.cfi.orEmpty(),
            progress = pageState.fraction,
            colors = colors,
        )
    }
    val tocEntries = remember(pageState.toc) {
        pageState.toc.map { entry -> TocEntry(entry.label, entry.href, depth = 1, page = 0) }
    }
    val searchState = remember(searchQuery, searchStarted, pageState.searching, pageState.results) {
        if (!searchStarted && searchQuery.isBlank()) SearchState()
        else SearchState(
            query = searchQuery,
            running = pageState.searching,
            hits = if (pageState.searching && pageState.results.isEmpty()) null else pageState.results.map { result ->
                SearchHit(TextRange(result.cfi, result.cfi, result.text), before = "", after = "", page = -1)
            },
        )
    }
    val readerState = ReaderState(
        book = displayBook,
        failed = pageState.error != null && !pageState.ready,
        busy = !pageState.ready,
        page = if (pageState.ready) syntheticPage else null,
        toc = tocEntries,
        fontFaces = available,
        bookmarks = bookmarks,
        quotes = quotes,
        pageBookmark = pageBookmark,
        selection = pageState.selection?.let { selected ->
            Selection(TextRange(selected.start, selected.end, selected.text), emptyList(), 0, 0)
        },
        canGoBack = pageState.canGoBack,
        search = searchState,
    )

    BackHandler {
        when {
            panel == TrialPanel.Styles -> panel = TrialPanel.BookStyles
            panel == TrialPanel.BookStyles || panel == TrialPanel.ScreenControls ||
                panel == TrialPanel.Fonts || panel == TrialPanel.AppearanceProfiles -> panel = TrialPanel.Settings
            panel != TrialPanel.None -> panel = TrialPanel.None
            pageState.popupOpen -> evaluate("window.trial.closePopup()")
            pageState.selection != null -> clearSelection()
            pageState.canGoBack -> goBack()
            else -> close()
        }
    }

    TrialVolumeKeys(prefs.volumeKeysTurnPages && !pageState.popupOpen && panel == TrialPanel.None) { forward ->
        if (session.opened) {
            evaluate("if (window.trial) { window.trial.${if (forward) "next" else "prev"}(); }")
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(paper)
            .testTag("trial-reader"),
    ) {
        if (storedPrefs != null && fontSetup != null && book != null && !loadFailed) {
            key(file) {
                AndroidView(
                    factory = { ctx ->
                        webViewFactory(ctx, session.readingCopy ?: file, session.fontFiles).also { view ->
                            session.webView = view
                        }
                    },
                    modifier = Modifier.fillMaxSize().padding(pageInsets).testTag("trial-webview"),
                )
            }
        }
        if (loadFailed) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.cannot_open), color = ink)
                TextButton(onClick = { close() }) { Text(stringResource(R.string.close_book)) }
            }
        } else if (pageState.error != null && !pageState.ready) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(pageState.error.orEmpty(), color = ink, modifier = Modifier.padding(horizontal = 24.dp))
                TextButton(onClick = { close() }) { Text(stringResource(R.string.close_book)) }
            }
        } else if (!pageState.ready) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).testTag("trial-busy"), color = ink.copy(alpha = 0.5f))
        }
        if (pageState.ready && failedSettings == settingsJson && panel == TrialPanel.None) {
            TextButton(
                onClick = {
                    session.pendingSettings = null
                    session.lastSettings = null
                    session.rejected = null
                    failedSettings = null
                },
                modifier = Modifier.align(Alignment.BottomCenter).background(paper).testTag("retry-appearance"),
            ) { Text(stringResource(R.string.settings_title) + ": " + stringResource(R.string.action_retry), color = ink) }
        }
        if (panel == TrialPanel.Menu && pageState.ready) {
            ReaderMenu(
                state = readerState.copy(toc = emptyList()),
                onClose = { close() },
                onSearch = { panel = TrialPanel.Search },
                onContents = { panel = TrialPanel.Contents },
                onSettings = {
                    scope.launch {
                        settingsScroll.scrollTo(0)
                        panel = TrialPanel.Settings
                    }
                },
                onToggleBookmark = { toggleBookmark() },
                onGoBack = { goBack() },
                onSeek = { share -> evaluate("if (window.trial) { window.trial.seek($share); }") },
                speech = speech,
                highlightSpokenText = prefs.highlightSpokenText,
                onHighlightSpokenText = { enabled -> onChange { it.copy(highlightSpokenText = enabled) } },
                onStartSpeech = { startSpeech() },
                onSpeech = { command, rate -> speechCommand(command, rate) },
            )
        }
        pageState.selection?.let { selection ->
            if (pageState.ready && panel == TrialPanel.None) {
                TrialSelectionBar(
                    selection = selection,
                    onQuote = { color, note -> addQuote(selection, color, note) },
                    onClear = { clearSelection() },
                    onSpeak = { startSpeechFromSelection(selection) },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
        RotationOnRequest(Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(24.dp))
    }

    when (panel) {
        TrialPanel.Settings -> SettingsSheet(
            prefs, face, null, settingsScroll,
            onFonts = { panel = TrialPanel.Fonts },
            onFontTrial = { panel = TrialPanel.None },
            onBookStyles = { panel = TrialPanel.BookStyles },
            onScreenControls = { panel = TrialPanel.ScreenControls },
            onAppearanceProfiles = { panel = TrialPanel.AppearanceProfiles },
            onReadingSetup = { panel = TrialPanel.None },
            onReadAloud = { panel = TrialPanel.None },
            onChange = onChange,
        ) { panel = TrialPanel.None }
        TrialPanel.BookStyles -> BookStylesSheet(
            prefs,
            onChange = onChange,
            onStyles = { panel = TrialPanel.Styles },
            onDismiss = { panel = TrialPanel.Settings },
        )
        TrialPanel.ScreenControls -> ScreenControlsSheet(
            prefs, hasLightSensor,
            onChange = onChange,
            onDismiss = { panel = TrialPanel.Settings },
        )
        TrialPanel.Fonts -> FontsSheet(
            picker, prefs.fontFace,
            onChoose = { chosen ->
                onChange { it.copy(fontFace = chosen) }
                panel = TrialPanel.Settings
            },
            onFolder = { folder -> changeFonts(R.string.font_folder_failed) { readerFonts.readFolder(folder) } },
            onDownload = { picker = picker.copy(error = R.string.font_download_failed) },
            matchingFonts = { choices, locale -> readerFonts.matchingFonts(choices, locale) },
            onDismiss = { panel = TrialPanel.Settings },
        )
        TrialPanel.AppearanceProfiles -> AppearanceProfilesSheet(
            preferences,
            available.isNotEmpty(),
            restore = { name ->
                val faces = available.toSet()
                check(faces.isNotEmpty())
                val scheme = preferences.prefs.first().colorScheme
                val missing = if (name == null) preferences.undoAppearanceProfile(faces)
                else preferences.applyAppearanceProfile(name, faces)
                if (preferences.prefs.first().colorScheme != scheme) {
                    preferences.update { it.copy(schemeMode = SchemeMode.Manual) }
                }
                missing
            },
        ) { panel = TrialPanel.Settings }
        TrialPanel.Contents -> ContentsSheet(
            state = readerState,
            onGoTo = { href ->
                panel = TrialPanel.None
                goToTarget(href)
            },
            onRemoveBookmark = { bookmark -> scope.launch { library.removeBookmark(bookmark.id) } },
            onRemoveQuote = { quote -> scope.launch { library.removeQuote(quote.id) } },
            prepareQuoteExport = {
                displayBook?.let { shown ->
                    QuoteExport(shown.copy(progress = pageState.fraction), quotes, bookmarks, emptyMap())
                }
            },
            onDismiss = { panel = TrialPanel.None },
        )
        TrialPanel.Search -> SearchSheet(
            search = searchState,
            onSearch = { query -> search(query) },
            onGoTo = { cfi ->
                panel = TrialPanel.None
                goToTarget(cfi)
            },
            onDismiss = { panel = TrialPanel.None },
        )
        TrialPanel.Styles -> StylesScreen(
            css = prefs.userCss,
            previous = previousUserCss.firstOrNull(),
            onSave = { css -> onChange { it.copy(userCss = css) } },
            onClose = { panel = TrialPanel.BookStyles },
        )
        TrialPanel.None, TrialPanel.Menu -> Unit
    }
    externalUrl?.let { url ->
        TrialExternalLinkDialog(
            url = url,
            onOpen = {
                externalUrl = null
                evaluate(TRIAL_CLEAR_EXTERNAL_SCRIPT)
                safeExternalUrl(url)?.let { safe -> openExternal(context, safe) }
            },
            onDismiss = {
                externalUrl = null
                evaluate(TRIAL_CLEAR_EXTERNAL_SCRIPT)
            },
        )
    }
}

@Composable
private fun TrialScreenBrightness(level: Float?) {
    val window = LocalActivity.current?.window
    DisposableEffect(window, level) {
        fun set(value: Float) {
            window?.let { it.attributes = it.attributes.apply { screenBrightness = value } }
        }
        set(level ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
        onDispose { set(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) }
    }
}

@Composable
private fun TrialVolumeKeys(enabled: Boolean, onTurn: (forward: Boolean) -> Unit) {
    val host = LocalActivity.current as? VolumeKeyHost
    val turn by rememberUpdatedState(onTurn)
    DisposableEffect(host, enabled) {
        host?.onVolumeKey = if (enabled) { down -> turn(down) } else null
        onDispose { host?.onVolumeKey = null }
    }
}

// ---------------------------------------------------------------- JS bridge helpers

internal fun trialSettingsJson(prefs: ReaderPrefs, fontPath: String, fontFace: String = prefs.fontFace): String {
    val colors = ReaderViewModel.colorsOf(prefs.colorScheme, fontFace)
    return JSONObject()
        .put("font", fontPath)
        .put("size", prefs.fontSize)
        .put("fg", cssColor(colors.text))
        .put("bg", cssColor(colors.background))
        .put("indent", if (prefs.paragraphIndent) PARAGRAPH_INDENT else 0.0)
        .put("linePercent", prefs.lineSpacingPercent)
        .put("spacing", prefs.paragraphSpacingPercent / 100.0)
        .put("margin", if (prefs.pageMargins) WIDE_MARGIN else NARROW_MARGIN)
        .put("align", alignmentCss(prefs.alignment))
        .put("hyphenate", prefs.hyphenation)
        .put("spread", prefs.twoPagesInLandscape)
        .put("footnotes", prefs.pageFootnotes)
        .put("css", prefs.userCss)
        .toString()
}

private fun cssColor(value: Int): String = String.format(Locale.ROOT, "#%06X", value and 0xFFFFFF)

private fun alignmentCss(alignment: TextAlignment): String = when (alignment) {
    TextAlignment.Justify -> "justify"
    TextAlignment.Left -> "left"
    TextAlignment.Center -> "center"
    TextAlignment.Right -> "right"
}

internal fun parseTrialState(raw: String?): TrialPageState? {
    if (raw.isNullOrBlank()) return null
    val decoded = runCatching { JSONTokener(raw).nextValue() }.getOrNull() ?: return null
    val json = when (decoded) {
        is JSONObject -> decoded
        is String -> runCatching { JSONObject(decoded) }.getOrNull()
        else -> null
    } ?: return null
    val toc = buildList {
        val array = json.optJSONArray("toc") ?: return@buildList
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val label = item.optString("label", "")
            val href = item.optString("href", "")
            if (href.isNotEmpty() || label.isNotEmpty()) add(TrialTocEntry(label, href))
        }
    }
    return TrialPageState(
        ready = json.optBoolean("ready", false),
        settingsResult = json.optInt("settingsResult", 0),
        error = json.optStringOrNull("error"),
        cfi = json.optStringOrNull("cfi"),
        title = json.optStringOrNull("title"),
        toc = toc,
        fraction = json.optDouble("fraction", 0.0).toFloat().takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f,
        menu = json.optInt("menu", 0),
        selection = json.optJSONObject("selection")?.let { selected ->
            val start = selected.optStringOrNull("start")
            val end = selected.optStringOrNull("end")
            val text = selected.optStringOrNull("text")
            if (start != null && end != null && text != null) TrialSelection(start, end, text) else null
        },
        popupOpen = json.optBoolean("popupOpen", false),
        canGoBack = json.optBoolean("canGoBack", false),
        external = json.optStringOrNull("external"),
        results = buildList {
            val array = json.optJSONArray("results") ?: return@buildList
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val cfi = item.optStringOrNull("cfi") ?: continue
                add(TrialSearchResult(cfi, item.optStringOrNull("text").orEmpty()))
            }
        },
        searching = json.optBoolean("searching", false),
    )
}

internal fun parseTrialString(raw: String?): String? {
    if (raw.isNullOrBlank() || raw.trim() == "null") return null
    return runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull()
}

private fun JSONObject.optStringOrNull(key: String): String? =
    if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

private suspend fun evaluateSuspend(view: WebView, script: String, timeoutMillis: Long = EVAL_TIMEOUT_MILLIS): String? =
    withTimeoutOrNull(timeoutMillis) {
        suspendCancellableCoroutine { continuation ->
            try {
                view.evaluateJavascript(script) { value ->
                    if (continuation.isActive) continuation.resume(value)
                }
            } catch (_: RuntimeException) {
                if (continuation.isActive) continuation.resume(null)
            }
        }
    }

private val TRIAL_EXISTS_SCRIPT =
    "!!(window.trial && typeof window.trial.open === 'function' && typeof window.trial.state === 'function')"

private val TRIAL_STATE_SCRIPT = """
    (function () {
      try {
        if (!window.trial || typeof window.trial.state !== 'function') return null;
        var s = window.trial.state();
        if (!s) return null;
        var menu = (typeof s.menu === 'number') ? s.menu
          : ((typeof window.trial.menu === 'number') ? window.trial.menu : 0);
        return JSON.stringify({
          ready: !!s.ready,
          settingsResult: window.trial.settingsResult || 0,
          error: s.error == null ? null : String(s.error),
          cfi: s.cfi == null ? null : String(s.cfi),
          title: s.title == null ? null : String(s.title),
          toc: Array.isArray(s.toc) ? s.toc.map(function (e) {
            return { label: String(e && e.label != null ? e.label : ''),
                     href: String(e && e.href != null ? e.href : '') };
          }) : [],
          fraction: typeof s.fraction === 'number' ? s.fraction : 0,
          menu: menu,
          selection: (function () {
            var sel = s.selection;
            if (!sel || typeof sel !== 'object') return null;
            return {
              start: String(sel.start == null ? '' : sel.start),
              end: String(sel.end == null ? '' : sel.end),
              text: String(sel.text == null ? '' : sel.text)
            };
          })(),
          popupOpen: !!s.popupOpen,
          canGoBack: !!s.canGoBack,
          external: s.external == null ? null : String(s.external),
          results: Array.isArray(s.results) ? s.results.map(function (e) {
            return { cfi: String(e && e.cfi != null ? e.cfi : ''),
                     text: String(e && e.text != null ? e.text : '') };
          }) : [],
          searching: !!s.searching
        });
      } catch (e) {
        return JSON.stringify({
          ready: false, error: String(e), cfi: null, title: null,
          toc: [], fraction: 0, menu: 0, selection: null, canGoBack: false,
          external: null, results: [], searching: false
        });
      }
    })()
""".trimIndent()

private val TRIAL_SPEECH_TEXT_SCRIPT = """
    (function () {
      try {
        var f = window.trial && window.trial.features;
        if (!f || typeof f.speechText !== 'function') return '';
        return String(f.speechText() || '');
      } catch (e) {
        return '';
      }
    })()
""".trimIndent()

private const val TRIAL_CLEAR_SELECTION_SCRIPT =
    "if (window.trial && window.trial.features && typeof window.trial.features.clearSelection === 'function') { window.trial.features.clearSelection(); }"
private const val TRIAL_CLEAR_EXTERNAL_SCRIPT =
    "if (window.trial && window.trial.features && typeof window.trial.features.clearExternal === 'function') { window.trial.features.clearExternal(); }"
private const val TRIAL_FEATURES_BACK_SCRIPT =
    "if (window.trial && window.trial.features && typeof window.trial.features.back === 'function') { window.trial.features.back(); }"
private const val TRIAL_SEARCH_SCRIPT =
    "if (window.trial && window.trial.features && typeof window.trial.features.search === 'function') { window.trial.features.search("

private const val POLL_MILLIS = 200L
private const val EVAL_TIMEOUT_MILLIS = 1_500L
private const val MIN_BRIGHTNESS = 0.01f
private const val PARAGRAPH_INDENT = 1.2
private const val NARROW_MARGIN = 8
private const val WIDE_MARGIN = 34
private const val BOOKMARK_TEXT_LENGTH = 120

// ---------------------------------------------------------------- fonts

internal suspend fun prepareTrialFonts(context: Context, readerFonts: ReaderFonts = ReaderFonts(context)): TrialFonts =
    withContext(Dispatchers.IO) {
        val choices = try {
            readerFonts.load()
        } catch (_: IOException) {
            FontChoices(emptyList(), emptySet(), null, true)
        } catch (_: SecurityException) {
            FontChoices(emptyList(), emptySet(), null, true)
        }
        val families = choices.trialFiles ?: scanFontFiles(context)
        val files = LinkedHashMap<String, File>()
        val paths = LinkedHashMap<String, String>()
        for (face in choices.available) {
            val file = families[face] ?: continue
            val key = fontKey(face, file)
            files[key] = file
            paths[face] = "/fonts/$key"
        }
        // Only offer files the offline WebView can actually serve.
        TrialFonts(choices.copy(available = paths.keys.toList(), downloadable = emptySet()), files, paths)
    }

private data class FontCandidate(val file: File, val regular: Boolean)

internal fun scanFontFiles(context: Context, activeFiles: List<File>? = null): Map<String, File> {
    val files = mutableListOf<File>()
    File(context.filesDir, "crengine/fonts").listFiles()?.let { files += it }
    if (activeFiles != null) {
        files += activeFiles
    } else {
        File(context.filesDir, "reader-fonts/folder").listFiles()?.let { files += it }
        val downloads = File(context.filesDir, "reader-fonts/downloads")
        if (downloads.isDirectory) downloads.walkTopDown().filter { it.isFile }.forEach { files += it }
    }
    File("/system/fonts").listFiles()?.filter {
        it.isFile && (it.name.startsWith("Roboto") || it.name.startsWith("NotoSerif"))
    }?.let { files += it }

    val best = mutableMapOf<String, FontCandidate>()
    for (file in files.distinct()) {
        val extension = file.extension.lowercase(Locale.ROOT)
        if (extension !in FONT_EXTENSIONS) continue
        val names = readFontNames(file) ?: continue
        val family = names.family.trim()
        if (family.isEmpty()) continue
        val candidate = FontCandidate(file, isRegularFace(names.subfamily, file))
        val current = best[family]
        if (current == null || (candidate.regular && !current.regular)) best[family] = candidate
    }
    return best.mapValues { it.value.file }
}

private fun fontKey(face: String, file: File): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(face.toByteArray(Charsets.UTF_8))
    val hash = digest.take(6).joinToString("") { "%02x".format(it) }
    val extension = file.extension.lowercase(Locale.ROOT).ifEmpty { "ttf" }.filter { it.isLetterOrDigit() }
    return "f-$hash.$extension"
}

private fun isRegularFace(subfamily: String, file: File): Boolean {
    val style = subfamily.lowercase(Locale.ROOT)
    if (listOf("italic", "oblique", "bold", "black", "heavy", "light", "thin", "medium", "semibold").any { it in style }) {
        return false
    }
    if (style == "regular" || style == "normal" || style == "book" || style == "roman" || style.isEmpty()) return true
    val name = file.nameWithoutExtension
    return name.endsWith("Regular") || name.endsWith("Variable")
}

private data class FontNames(val family: String, val subfamily: String)

/**
 * Reads the family and subfamily names from an OpenType/TrueType file (including the first
 * face of a collection) without loading the whole font. Unreadable or malformed files give null.
 */
private fun readFontNames(file: File): FontNames? = try {
    RandomAccessFile(file, "r").use { raf ->
        if (raf.length() < 12) return null
        val header = ByteArray(4)
        raf.readFully(header)
        if (String(header, Charsets.US_ASCII) == "ttcf") {
            raf.readInt() // version
            raf.readInt() // number of fonts
            val offset = raf.readInt().toLong() and 0xFFFFFFFFL
            if (offset < 0 || offset >= raf.length()) return null
            raf.seek(offset)
            raf.readFully(header)
        }
        val numTables = raf.readUnsignedShort()
        if (numTables <= 0 || numTables > 512) return null
        raf.skipBytes(6) // searchRange, entrySelector, rangeShift
        var nameOffset = -1L
        var nameLength = 0
        repeat(numTables) {
            val tag = ByteArray(4)
            raf.readFully(tag)
            raf.readInt() // checksum
            val tableOffset = raf.readInt().toLong() and 0xFFFFFFFFL
            val tableLength = raf.readInt().toLong() and 0xFFFFFFFFL
            if (String(tag, Charsets.US_ASCII) == "name") {
                if (tableLength in 1..MAX_NAME_TABLE_BYTES.toLong()) {
                    nameOffset = tableOffset
                    nameLength = tableLength.toInt()
                }
            }
        }
        if (nameOffset < 0 || nameLength <= 6 || nameLength > MAX_NAME_TABLE_BYTES) return null
        if (nameOffset + nameLength > raf.length()) return null
        raf.seek(nameOffset)
        val table = ByteArray(nameLength)
        raf.readFully(table)
        val count = table.u16(2)
        val storage = table.u16(4)
        var bestFamily: String? = null
        var bestFamilyScore = -1
        var bestSubfamily: String? = null
        var bestSubfamilyScore = -1
        for (index in 0 until count.coerceAtMost(256)) {
            val base = 6 + index * 12
            if (base + 12 > table.size) break
            val platform = table.u16(base)
            val encoding = table.u16(base + 2)
            val language = table.u16(base + 4)
            val nameId = table.u16(base + 6)
            val length = table.u16(base + 8)
            val start = storage + table.u16(base + 10)
            if (nameId != 1 && nameId != 16 && nameId != 2 && nameId != 17) continue
            if (length <= 0 || start < 0 || start + length > table.size) continue
            val text = decodeName(table, start, length, platform, encoding).trim()
            if (text.isEmpty()) continue
            val family = nameId == 16 || nameId == 1
            val score = (if (nameId == 16 || nameId == 17) 100 else 80) +
                (if (platform == 3) 30 else if (platform == 0) 20 else 0) +
                (if (language == 0x409 || platform == 0) 10 else 0)
            if (family) {
                if (score > bestFamilyScore) {
                    bestFamily = text
                    bestFamilyScore = score
                }
            } else if (score > bestSubfamilyScore) {
                bestSubfamily = text
                bestSubfamilyScore = score
            }
        }
        val family = bestFamily ?: return null
        FontNames(family, bestSubfamily.orEmpty())
    }
} catch (_: IOException) {
    null
} catch (_: RuntimeException) {
    null
}

private fun ByteArray.u16(offset: Int): Int =
    ((this[offset].toInt() and 0xFF) shl 8) or (this[offset + 1].toInt() and 0xFF)

private fun decodeName(table: ByteArray, start: Int, length: Int, platform: Int, encoding: Int): String {
    val charset = when {
        platform == 3 || platform == 0 -> Charsets.UTF_16BE
        platform == 1 -> Charsets.ISO_8859_1
        else -> Charsets.UTF_8
    }
    val usable = if (charset == Charsets.UTF_16BE && length % 2 != 0) length - 1 else length
    if (usable <= 0) return ""
    return String(table, start, usable, charset).trim('\u0000', ' ', '\t', '\r', '\n')
}

private val FONT_EXTENSIONS = setOf("ttf", "otf", "ttc")
private const val MAX_NAME_TABLE_BYTES = 1_000_000
