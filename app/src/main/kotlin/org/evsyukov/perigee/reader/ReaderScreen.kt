package org.evsyukov.perigee.reader

import android.app.Activity
import android.content.Intent
import android.graphics.Point
import android.graphics.Rect
import android.text.format.DateFormat
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.io.File
import java.util.Date
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import org.evsyukov.perigee.R
import org.evsyukov.perigee.data.PageTurn
import org.evsyukov.perigee.data.ReaderPrefs
import org.evsyukov.perigee.data.RemotePosition
import org.evsyukov.perigee.data.SchemeMode
import org.evsyukov.perigee.data.TapScheme
import org.evsyukov.perigee.diagnostics.Diagnostics
import org.evsyukov.perigee.engine.EngineTrace
import org.evsyukov.perigee.engine.Page

/** What the reader opened on top of the page. */
private enum class Panel {
    None, Menu, Settings, Fonts, Contents, Search, BookStyles, Styles, ScreenControls, AppearanceProfiles, ReadAloud,
}

/** What a finger moving over the page turned out to be doing. */
private enum class Drag { Undecided, Brightness, Done }

/** What a touch on an empty part of the page does. */
internal enum class Zone { Forward, Back, Menu, DayNight, Bookmark, None }

/**
 * Where a touch landed, by the reader's turn scheme. The middle of the page
 * always opens the menu and the top corners keep their shortcuts, whichever
 * scheme turns the pages.
 */
internal fun zoneOf(x: Float, y: Float, size: IntSize, prefs: ReaderPrefs): Zone {
    val column = (x * 3 / size.width).toInt().coerceIn(0, 2)
    val row = (y * 3 / size.height).toInt().coerceIn(0, 2)
    val inTopStrip = y < size.height / 8f
    return when {
        inTopStrip && x < size.width / 4f && prefs.dayNightByCorner -> Zone.DayNight
        inTopStrip && x > size.width * 3 / 4f && prefs.bookmarkByCorner -> Zone.Bookmark
        column == 1 && row == 1 -> Zone.Menu
        else -> when (prefs.tapScheme) {
            TapScheme.LeftRight -> if (column == 0) Zone.Back else Zone.Forward
            TapScheme.TopBottom -> if (y < size.height / 2f) Zone.Back else Zone.Forward
            TapScheme.AnyForward -> Zone.Forward
            TapScheme.Off -> Zone.None
        }
    }
}

/** A finger that starts this close to the bottom of the page is going for the system's navigation, not the book. */
internal fun startsOnBottomEdge(y: Float, height: Int, edge: Float): Boolean = y >= height - edge

/** A book on the whole screen. */
@Composable
fun ReaderScreen(
    file: File,
    onClose: () -> Unit,
    viewModel: ReaderViewModel = viewModel(),
    onOpenNext: (File) -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val fonts by viewModel.fonts.collectAsStateWithLifecycle()
    val readingSetup by viewModel.readingSetup.collectAsStateWithLifecycle()
    val bookEnd by viewModel.bookEnd.collectAsStateWithLifecycle()
    val openNext by rememberUpdatedState(onOpenNext)
    val previousUserCss by viewModel.previousUserCss.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var panel by rememberSaveable { mutableStateOf(Panel.None) }
    var footnote by remember(file, state.page) { mutableStateOf<String?>(null) }
    val settingsScroll = rememberScrollState()
    val speech by viewModel.speech.collectAsStateWithLifecycle()
    LaunchedEffect(speech?.phase) {
        if (readingSetup == null && (speech?.phase == SpeechPhase.Failed || speech?.phase == SpeechPhase.NoVoice)) panel = Panel.Menu
    }

    LaunchedEffect(viewModel, file) { viewModel.open(file) }
    val close = {
        viewModel.close()
        onClose()
    }
    BackHandler {
        when {
            bookEnd != null -> viewModel.dismissBookEnd()
            readingSetup != null -> viewModel.cancelReadingSetup()
            state.selection != null || state.quoteTouch != null -> viewModel.clearSelection()
            panel == Panel.Styles -> panel = Panel.BookStyles
            panel == Panel.BookStyles || panel == Panel.ScreenControls -> panel = Panel.Settings
            panel != Panel.None -> panel = Panel.None
            state.canGoBack -> viewModel.goBack()
            else -> close()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.paused() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        viewModel.resumed()
        if (state.book != null) viewModel.onClock(currentMinuteOfDay())
    }
    val (windowBrightness, dim) = Dimming.split(prefs.brightness, prefs.dimBelowFlicker, MIN_BRIGHTNESS)
    ScreenBrightness(windowBrightness)
    LightSensor(prefs.schemeMode == SchemeMode.Light, viewModel::onLight)
    val lightSensor = remember { LightSensorSwitch.available(context) }
    // Each touch and each new page restart the time the screen stays on.
    val activity = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST) }
    LaunchedEffect(state.page) { activity.tryEmit(Unit) }
    ScreenOn(prefs.screenOnMinutes, activity)
    VolumeKeys(prefs.volumeKeysTurnPages && panel == Panel.None && bookEnd == null && footnote == null) { forward ->
        viewModel.turn(if (forward) 1 else -1)
    }

    // The page shown sets the colours around it: a new scheme reaches the strips and the page together.
    val colors = state.page?.colors ?: ReaderViewModel.colorsOf(prefs.colorScheme, availableFont(prefs.fontFace, state.fontFaces))
    val paper = Color(0xFF000000 or colors.background.toLong())
    val ink = Color(0xFF000000 or colors.text.toLong())
    // The warm filter tints the page and the strips around it, not the menus and sheets over them.
    val minute by minuteOfDay()
    LaunchedEffect(state.book?.id, minute, prefs.schemeMode, prefs.nightFromMinute, prefs.nightToMinute) {
        if (state.book != null) viewModel.onClock(minute)
    }
    val tint = Warmth.tintAt(prefs, minute)
    val warmPaper = if (tint == null) paper else Color(paper.red * tint.red, paper.green * tint.green, paper.blue * tint.blue)
    val background = lerp(warmPaper, Color.Black, dim)
    ReaderSystemBars(
        menu = panel == Panel.Menu,
        readingStatusBar = prefs.showReadingStatusBar && panel == Panel.None,
        pageBackground = background,
    )
    val configuration = LocalConfiguration.current
    val clock = if (prefs.showProgressClock) {
        remember(minute, context, configuration) { DateFormat.getTimeFormat(context).format(Date()) }
    } else null

    val pageInsets = readerPageInsets(prefs.showReadingStatusBar)
    val bottomEdge = maxOf(WindowInsets.systemGestures.getBottom(density).toFloat(), with(density) { BOTTOM_EDGE.toPx() })
    Box(
        Modifier
            .fillMaxSize()
            .background(background)
            // Sees every touch before the page does, and takes none of them.
            .pointerInput(activity) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial)
                        activity.tryEmit(Unit)
                    }
                }
            },
    ) {
        // The area the page gets; known once the screen is measured.
        var area by remember { mutableStateOf(IntSize.Zero) }
        val densityDpi = configuration.densityDpi
        val clearAbove = with(density) { pageInsets.calculateTopPadding().roundToPx() }
        LaunchedEffect(viewModel, area, density.density, clearAbove) {
            if (area != IntSize.Zero) {
                val viewport = Viewport(area.width, area.height, density.density, densityDpi, clearAbove)
                // The area settles over a few frames, as the cutout inset arrives or a rotation
                // finishes. Laying a book out takes a while: wait for the last size, unless this is
                // the size the screen settled at before, which the book may be laid out for already.
                if (!viewModel.isSettled(viewport)) delay(VIEWPORT_SETTLE_MILLIS)
                viewModel.setViewport(viewport)
            }
        }
        Box(
            Modifier
                .fillMaxSize()
                .padding(pageInsets)
                .clipToBounds()
                .drawWithContent {
                    drawContent()
                    if (tint != null) drawRect(tint, blendMode = BlendMode.Multiply)
                    // Darker than the backlight goes: the page and what is drawn on it, not the menus over it.
                    if (dim > 0f) drawRect(Color.Black.copy(alpha = dim))
                }
                .onSizeChanged { area = it },
        ) {
            val width = area.width

            val shown = state.page
            when {
                state.failed -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.cannot_open), color = ink)
                    TextButton(onClick = close) { Text(stringResource(R.string.close_book)) }
                }
                shown != null -> {
                    // With two pages the bitmap is wider than the screen and shown centred.
                    val offsetX = (shown.bitmap.width - width) / 2
                    val currentPrefs by rememberUpdatedState(prefs)
                    val currentBottomEdge by rememberUpdatedState(bottomEdge)
                    var fromBottomEdge by remember { mutableStateOf(false) }
                    val menuOpen by rememberUpdatedState(panel == Panel.Menu)
                    val showFootnote by rememberUpdatedState<(String) -> Unit> { text ->
                        if (viewModel.state.value.page === shown) footnote = text
                    }
                    val pageLabel = stringResource(R.string.page_description, shown.index + 1, shown.pageCount)
                    val hidden = abs(shown.bitmap.height - area.height) > area.height / 10
                    val reading = !hidden && !state.busy && panel == Panel.None && state.fontTrial == null &&
                        readingSetup == null && bookEnd == null && state.selection == null && state.quoteTouch == null &&
                        state.offer == null && footnote == null
                    val stillReading by rememberUpdatedState(reading)
                    val nextPage = stringResource(
                        if (shown.index + shown.turnStep < shown.pageCount) R.string.accessibility_next_page else R.string.book_end,
                    )
                    val previousPage = stringResource(R.string.accessibility_previous_page)
                    val openControls = stringResource(R.string.accessibility_open_reader_controls)
                    val chunk = speech?.takeIf {
                        prefs.highlightSpokenText && it.phase == SpeechPhase.Playing && !hidden && !state.busy
                    }?.chunk
                    var spokenRects by remember(viewModel, shown, chunk) { mutableStateOf(emptyList<Rect>()) }
                    LaunchedEffect(viewModel, shown, chunk) {
                        if (chunk != null) spokenRects = viewModel.speechRects(shown, chunk)
                    }
                    PageView(
                        page = shown,
                        turned = state.turned,
                        pageTurn = prefs.pageTurn,
                        // A page laid out for the other orientation is not shown cut to this one while the
                        // book is laid out again: the screen stays the colour of the page until it is.
                        hidden = hidden,
                        spokenRects = spokenRects,
                        speechTint = ink.copy(alpha = 0.18f),
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("page")
                            .drawWithContent {
                                drawContent()
                                if (!hidden && prefs.readingRuler && state.fontTrial == null) {
                                    val height = size.height * (prefs.rulerHeight / 100f)
                                    val top = (size.height - height) * (prefs.rulerPosition / 100f)
                                    if (prefs.rulerDimOutside) {
                                        val shade = Color.Black.copy(alpha = 0.20f)
                                        drawRect(shade, size = Size(size.width, top))
                                        val bottom = top + height
                                        drawRect(shade, Offset(0f, bottom), Size(size.width, (size.height - bottom).coerceAtLeast(0f)))
                                    }
                                    drawRect(ink.copy(alpha = 0.14f), Offset(0f, top), Size(size.width, height))
                                }
                            }
                            .semantics {
                                contentDescription = pageLabel
                                if (reading) {
                                    // An accessibility click goes directly to the menu, not to a
                                    // coordinate that could also be a link or a page-turn zone.
                                    onClick(label = openControls) {
                                        if (!stillReading || panel != Panel.None || viewModel.state.value.page !== shown) {
                                            false
                                        } else {
                                            panel = Panel.Menu
                                            true
                                        }
                                    }
                                    customActions = buildList {
                                        if (shown.index > 0) add(CustomAccessibilityAction(previousPage) {
                                            stillReading && viewModel.turnFromAccessibility(shown, -1)
                                        })
                                        add(CustomAccessibilityAction(nextPage) {
                                            stillReading && viewModel.turnFromAccessibility(shown, 1)
                                        })
                                    }
                                }
                            }
                            .pointerInput(offsetX) {
                                // Holding a finger starts a selection (below) and is not a touch:
                                // naming a long-press handler keeps it from ending as one.
                                detectTapGestures(onLongPress = {}) { tap ->
                                    scope.launch {
                                        when (val result = viewModel.tap(tap.x.toInt() + offsetX, tap.y.toInt())) {
                                            TapResult.Handled -> Unit
                                            is TapResult.ExternalLink -> openLink(context as? Activity, result.url)
                                            is TapResult.Footnote -> showFootnote(result.text)
                                            TapResult.Nothing -> when {
                                                menuOpen -> panel = Panel.None
                                                else -> when (zoneOf(tap.x, tap.y, size, currentPrefs)) {
                                                    Zone.Forward -> viewModel.turn(1)
                                                    Zone.Back -> viewModel.turn(-1)
                                                    Zone.Menu -> panel = Panel.Menu
                                                    Zone.DayNight -> viewModel.updatePrefs { it.toggledNight() }
                                                    Zone.Bookmark -> viewModel.toggleBookmark()
                                                    Zone.None -> Unit
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            .pointerInput(Unit) {
                                // Where the finger came down: once it counts as a drag it has moved on, far on a quick swipe.
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                    fromBottomEdge = startsOnBottomEdge(down.position.y, size.height, currentBottomEdge)
                                }
                            }
                            .pointerInput(Unit) {
                                var moved = Offset.Zero
                                var gesture = Drag.Undecided
                                var startedOnEdge = false
                                var startBrightness = 0f
                                detectDragGestures(
                                    onDragStart = { at ->
                                        moved = Offset.Zero
                                        // The system shows its bars by a swipe from there: the place in the book stays.
                                        gesture = if (fromBottomEdge) Drag.Done else Drag.Undecided
                                        startedOnEdge = at.x < size.width * EDGE_SHARE
                                        startBrightness = currentPrefs.brightness ?: 0.5f
                                    },
                                    onDrag = { _, amount ->
                                        moved += amount
                                        val vertical = abs(moved.y) > abs(moved.x)
                                        if (gesture == Drag.Undecided && maxOf(abs(moved.x), abs(moved.y)) > SWIPE.toPx()) {
                                            // One finger movement is one thing: the way it went first decides.
                                            val turnsVertically = currentPrefs.pageTurn == PageTurn.Vertical
                                            gesture = when {
                                                startedOnEdge && vertical && currentPrefs.brightnessGesture -> Drag.Brightness
                                                vertical == turnsVertically -> {
                                                    // The page turns as the finger passes the threshold, not when it lifts.
                                                    val along = if (turnsVertically) moved.y else moved.x
                                                    viewModel.turn(if (along < 0) 1 else -1)
                                                    Drag.Done
                                                }
                                                else -> Drag.Done
                                            }
                                        }
                                        if (gesture == Drag.Brightness) {
                                            // The whole height of the screen is the whole range.
                                            val level = (startBrightness - moved.y / size.height).coerceIn(MIN_BRIGHTNESS, 1f)
                                            viewModel.updatePrefs { it.copy(brightness = level) }
                                        }
                                    },
                                )
                            }
                            // Last, so it sees a moving finger before the swipes above: once a finger has been
                            // held, its movement stretches the selection and neither turns the page nor is lost.
                            .pointerInput(offsetX) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = { at -> viewModel.select(at.x.toInt() + offsetX, at.y.toInt(), extend = false) },
                                    onDrag = { change, _ ->
                                        viewModel.select(change.position.x.toInt() + offsetX, change.position.y.toInt(), extend = true)
                                    },
                                )
                            },
                    )
                    if (reading) {
                        ReadingSemantics(shown, area, offsetX, file.absolutePath)
                    }
                    Marks(state, offsetX, ink)
                    state.selection?.let { SelectionHandles(it, offsetX, viewModel::stretch) }
                    ReadingFooter(
                        progress = shown.progress,
                        chapters = state.toc.filter { it.depth == 1 }.map { it.page.toFloat() / shown.pageCount },
                        color = ink,
                        widthPercent = prefs.progressLineWidth,
                        clock = clock,
                        syncStatus = state.syncStatus.takeIf { reading },
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }
        }

        if (state.busy) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).testTag("busy"), color = ink.copy(alpha = 0.5f))
        }
        // Swap the menu and reading semantics together. Fading the menu attaches transparent
        // controls on entry and leaves outgoing controls in the tree after returning to the page.
        if (panel == Panel.Menu && state.page != null) {
            ReaderMenu(
                state = state,
                onClose = close,
                onSearch = { panel = Panel.Search },
                onContents = { panel = Panel.Contents },
                onSettings = {
                    scope.launch {
                        settingsScroll.scrollTo(0)
                        panel = Panel.Settings
                    }
                },
                onToggleBookmark = viewModel::toggleBookmark,
                onGoBack = viewModel::goBack,
                onSeek = viewModel::goToProgress,
                speech = speech,
                highlightSpokenText = prefs.highlightSpokenText,
                onHighlightSpokenText = { enabled -> viewModel.updatePrefs { it.copy(highlightSpokenText = enabled) } },
                onStartSpeech = { viewModel.startSpeech() },
                onSpeech = viewModel::speechCommand,
            )
        }
        SelectionBars(state, viewModel, Modifier.align(Alignment.BottomCenter))
        val offer = state.offer
        if (offer != null && panel == Panel.None && readingSetup == null && state.selection == null && state.page != null) {
            Offer(offer, viewModel::acceptOffer, viewModel::declineOffer, Modifier.align(Alignment.BottomCenter))
        }
        RotationOnRequest(Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(24.dp))
        state.fontTrial?.let { trial ->
            FontTrialPanel(
                trial, paper,
                onNext = viewModel::nextFontTrial,
                onUse = { face ->
                    viewModel.updatePrefs { it.copy(fontFace = face) }
                    viewModel.closeFontTrial()
                },
                onClose = viewModel::closeFontTrial,
            )
        }
        // The CSS editor needs the full screen and returns to Book formatting.
        if (panel == Panel.Styles) {
            StylesScreen(
                css = prefs.userCss,
                previous = previousUserCss.firstOrNull(),
                onSave = { css -> viewModel.updatePrefs { it.copy(userCss = css) } },
                onClose = { panel = Panel.BookStyles },
            )
        }
    }

    when (panel) {
        Panel.Settings -> SettingsSheet(
            prefs, availableFont(prefs.fontFace, state.fontFaces), state.charsPerLine, settingsScroll,
            onFonts = { panel = Panel.Fonts },
            onFontTrial = {
                panel = Panel.None
                viewModel.startFontTrial()
            },
            onBookStyles = { panel = Panel.BookStyles },
            onScreenControls = { panel = Panel.ScreenControls },
            onAppearanceProfiles = { panel = Panel.AppearanceProfiles },
            onReadingSetup = {
                viewModel.startReadingSetup()
                panel = Panel.None
            },
            onReadAloud = { panel = Panel.ReadAloud },
            onChange = viewModel::updatePrefs,
        ) { panel = Panel.None }
        Panel.BookStyles -> BookStylesSheet(
            prefs,
            onChange = viewModel::updatePrefs,
            onStyles = { panel = Panel.Styles },
            onDismiss = { panel = Panel.Settings },
        )
        Panel.ScreenControls -> ScreenControlsSheet(
            prefs, lightSensor,
            onChange = viewModel::updatePrefs,
            onDismiss = { panel = Panel.Settings },
        )
        Panel.Fonts -> FontsSheet(
            fonts, prefs.fontFace,
            onChoose = { face ->
                viewModel.updatePrefs { it.copy(fontFace = face) }
                panel = Panel.Settings
            },
            onFolder = viewModel::chooseFontFolder,
            onDownload = viewModel::downloadFont,
            matchingFonts = viewModel::matchingFonts,
            onDismiss = { panel = Panel.Settings },
        )
        Panel.ReadAloud -> ReadAloudSheet(
            prefs,
            onSpeechChange = viewModel::restartSpeechWithCurrentSettings,
            onChange = viewModel::updatePrefs,
        ) { panel = Panel.Settings }
        Panel.AppearanceProfiles -> AppearanceProfilesSheet(
            viewModel.appearancePreferences, state.fontFaces.isNotEmpty(), viewModel::restoreAppearance,
        ) { panel = Panel.Settings }
        Panel.Contents -> ContentsSheet(
            state = state,
            onGoTo = { xpointer ->
                panel = Panel.None
                viewModel.goTo(xpointer)
            },
            onRemoveBookmark = viewModel::removeBookmark,
            onRemoveQuote = viewModel::removeQuote,
            prepareQuoteExport = viewModel::quoteExport,
            onDismiss = { panel = Panel.None },
        )
        Panel.Search -> SearchSheet(
            search = state.search,
            onSearch = viewModel::search,
            onGoTo = { xpointer ->
                panel = Panel.None
                viewModel.goTo(xpointer)
            },
            onDismiss = { panel = Panel.None },
        )
        Panel.None, Panel.Menu, Panel.Styles -> Unit
    }
    footnote?.let { FootnoteDialog(it) { footnote = null } }
    bookEnd?.let { ending ->
        BookEndSheet(ending, viewModel::markBookFinished, { viewModel.openNextBook(openNext) }, viewModel::dismissBookEnd)
    }
    readingSetup?.let { draft ->
        ReadingSetupSheet(draft, prefs, viewModel::changeReadingSetup, viewModel::moveReadingSetup,
            viewModel::nameReadingSetup, viewModel::finishReadingSetup, viewModel::cancelReadingSetup)
    }
}

@Composable
private fun FootnoteDialog(text: String, onDismiss: () -> Unit) {
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.8f).dp
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth().heightIn(max = maxHeight).testTag("footnote-dialog"),
            shape = MaterialTheme.shapes.large,
            tonalElevation = 6.dp,
        ) {
            Column(Modifier.padding(bottom = 20.dp)) {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.footnote_title), Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = onDismiss, modifier = Modifier.testTag("footnote-close")) {
                        Icon(Icons.Filled.Close, stringResource(R.string.footnote_close))
                    }
                }
                Text(text, Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp).testTag("footnote-text"), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** Asks whether to go to the place the reader got to somewhere else. */
@Composable
private fun Offer(offer: RemotePosition, onGo: () -> Unit, onStay: () -> Unit, modifier: Modifier) {
    Surface(
        modifier = modifier.padding(16.dp).navigationBarsPadding().testTag("offer"),
        shape = RoundedCornerShape(12.dp), tonalElevation = 6.dp, shadowElevation = 6.dp,
    ) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)) {
            val percent = (offer.progress * 100).roundToInt()
            Text(
                if (offer.device.isBlank()) {
                    stringResource(R.string.offer_text_unnamed, percent)
                } else {
                    stringResource(R.string.offer_text, percent, offer.device)
                },
            )
            Row(Modifier.align(Alignment.End)) {
                TextButton(onClick = onStay) { Text(stringResource(R.string.offer_stay)) }
                TextButton(onClick = onGo) { Text(stringResource(R.string.offer_go)) }
            }
        }
    }
}

/** The page bitmap; a turn slides the new page in from the side it comes from. */
@Composable
private fun PageView(
    page: Page,
    turned: Int,
    pageTurn: PageTurn,
    hidden: Boolean,
    spokenRects: List<Rect>,
    speechTint: Color,
    modifier: Modifier,
) {
    if (hidden) {
        Box(modifier)
        return
    }
    val density = LocalDensity.current
    AnimatedContent(
        targetState = page,
        modifier = modifier,
        transitionSpec = {
            when {
                // A jump or a redraw of the same page: nothing to slide.
                turned == 0 -> EnterTransition.None togetherWith ExitTransition.None
                pageTurn == PageTurn.Horizontal ->
                    slideInHorizontally(tween(TURN_MILLIS)) { it * turned } togetherWith
                        slideOutHorizontally(tween(TURN_MILLIS)) { -it * turned }
                else ->
                    slideInVertically(tween(TURN_MILLIS)) { it * turned } togetherWith
                        slideOutVertically(tween(TURN_MILLIS)) { -it * turned }
            }
        },
        label = "page",
    ) { shown ->
        // The diagnostic build's trace: the page's bitmap is in the composition from here, which is not to say
        // that a frame with it has reached the screen.
        if (Diagnostics.enabled) {
            DisposableEffect(shown.bitmap) {
                val id = EngineTrace.idOf(shown.bitmap)
                Diagnostics.event("compose.bind") { "bitmap=$id page=${shown.index}" }
                onDispose { Diagnostics.event("compose.dispose") { "bitmap=$id" } }
            }
        }
        Image(
            bitmap = shown.bitmap.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier
                .fillMaxHeight()
                .wrapContentWidth(unbounded = true)
                .requiredWidth(with(density) { shown.bitmap.width.toDp() })
                .drawWithContent {
                    drawContent()
                    // Use the bitmap's own coordinates and animation. Never tint the outgoing image.
                    if (shown === page && spokenRects.isNotEmpty()) clipRect {
                        spokenRects.forEach { rect ->
                            drawRect(
                                speechTint,
                                Offset(rect.left.toFloat(), rect.top.toFloat()),
                                Size(rect.width().toFloat(), rect.height().toFloat()),
                            )
                        }
                    }
                },
        )
    }
}

/** The selection being made, the quote touched and the bookmark ribbon, drawn over the page. */
@Composable
private fun Marks(state: ReaderState, offsetX: Int, ink: Color) {
    val rects = state.selection?.rects ?: state.quoteTouch?.rects
    Canvas(Modifier.fillMaxSize()) {
        rects?.forEach { rect ->
            drawRect(
                color = SELECTION,
                topLeft = Offset((rect.left - offsetX).toFloat(), rect.top.toFloat()),
                size = Size(rect.width().toFloat(), rect.height().toFloat()),
            )
        }
        if (state.pageBookmark != null) {
            val ribbon = Size(12.dp.toPx(), 28.dp.toPx())
            drawRect(ink.copy(alpha = 0.6f), Offset(size.width - ribbon.width - 16.dp.toPx(), 0f), ribbon)
        }
    }
}

/** Handles under both ends of the selection: dragging one moves that end, and the other stays. */
@Composable
private fun SelectionHandles(selection: Selection, offsetX: Int, onStretch: (from: Point, x: Int, y: Int) -> Unit) {
    val first = selection.rects.firstOrNull() ?: return
    val last = selection.rects.last()
    // A drag outlives the selection it started with: each move makes a new one.
    val current by rememberUpdatedState(selection)
    SelectionHandle("selection-start", first.left - offsetX, first.bottom, offsetX, { current.startPoint }, { current.endPoint }, onStretch)
    SelectionHandle("selection-end", last.right - offsetX, last.bottom, offsetX, { current.endPoint }, { current.startPoint }, onStretch)
}

/**
 * One handle, hanging under the line at [x], [y] of the screen. [own] is the
 * end it moves, [other] the end that stays; both are read as the drag starts.
 */
@Composable
private fun SelectionHandle(
    tag: String, x: Int, y: Int, offsetX: Int,
    own: () -> Point?, other: () -> Point?,
    onStretch: (from: Point, x: Int, y: Int) -> Unit,
) {
    var place by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val shift by rememberUpdatedState(offsetX)
    Canvas(
        Modifier
            .offset { IntOffset(x - HANDLE_SIZE.roundToPx() / 2, y) }
            .size(HANDLE_SIZE)
            .onGloballyPositioned { place = it }
            .testTag(tag)
            .pointerInput(Unit) {
                // The handle moves as the selection follows it: where the finger is is taken on the page, not on the handle.
                fun onPage(at: Offset) = (place?.positionInParent() ?: Offset.Zero) + at + Offset(shift.toFloat(), 0f)
                var from: Point? = null
                var grab = Offset.Zero
                detectDragGestures(
                    onDragStart = { at ->
                        from = other()
                        // The finger holds the handle below the line; the end keeps as far from the finger.
                        grab = own()?.let { Offset(it.x.toFloat(), it.y.toFloat()) - onPage(at) } ?: Offset.Zero
                    },
                    onDragEnd = { from = null },
                    onDragCancel = { from = null },
                    onDrag = { change, _ ->
                        change.consume()
                        val to = onPage(change.position) + grab
                        from?.let { onStretch(it, to.x.roundToInt(), to.y.roundToInt()) }
                    },
                )
            },
    ) {
        val middle = size.width / 2
        val radius = HANDLE_RADIUS.toPx()
        drawLine(HANDLE, Offset(middle, 0f), Offset(middle, HANDLE_STEM.toPx()), 2.dp.toPx())
        drawCircle(HANDLE, radius, Offset(middle, HANDLE_STEM.toPx() + radius))
    }
}

@Composable
private fun ReadingFooter(
    progress: Float,
    chapters: List<Float>,
    color: Color,
    widthPercent: Int,
    clock: String?,
    syncStatus: ReaderSyncStatus?,
    modifier: Modifier,
) {
    // Fit the clock and sync icon in the existing narrow bottom margin.
    Row(
        modifier.padding(horizontal = 8.dp).fillMaxWidth(widthPercent / 100f).height(20.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Box(Modifier.weight(1f).fillMaxHeight()) {
            val lineBottom = if (clock == null) 3.dp else 7.dp
            Canvas(Modifier.matchParentSize().testTag("reading-progress-track")) {
                val y = size.height - lineBottom.toPx()
                val start = Offset(0f, y)
                drawLine(color.copy(alpha = 0.3f), start, Offset(size.width, y), 1.dp.toPx())
                drawLine(color.copy(alpha = 0.75f), start, Offset(size.width * progress, y), 2.5.dp.toPx())
                for (chapter in chapters) {
                    drawCircle(color.copy(alpha = 0.6f), 1.5.dp.toPx(), Offset(size.width * chapter, y))
                }
            }
            if (syncStatus != null) {
                SyncStatusIcon(
                    syncStatus,
                    modifier = Modifier.align(Alignment.BottomEnd)
                        .padding(bottom = if (clock == null) 5.dp else 8.dp)
                        .size(if (clock == null) 14.dp else 10.dp),
                    tint = color,
                )
            }
        }
        if (clock != null) {
            Box(Modifier.padding(start = 6.dp).height(14.dp), contentAlignment = Alignment.Center) {
                BasicText(
                    clock,
                    modifier = Modifier.testTag("reading-progress-clock"),
                    style = TextStyle(color = color),
                    maxLines = 1,
                    softWrap = false,
                    autoSize = TextAutoSize.StepBased(minFontSize = 5.sp, maxFontSize = 11.sp),
                )
            }
        }
    }
}

@Composable
internal fun readerPageInsets(showStatusBar: Boolean): PaddingValues {
    // The page keeps clear of the camera cutout, and by the same amount on the
    // opposite side, so the text stays centred; the strips stay page-coloured.
    val cutout = WindowInsets.displayCutout.asPaddingValues()
    // Keep the viewport steady when the menu or a sheet changes bar visibility.
    @OptIn(ExperimentalLayoutApi::class)
    val statusTop = if (showStatusBar) {
        WindowInsets.statusBarsIgnoringVisibility.asPaddingValues().calculateTopPadding()
    } else 0.dp
    val topInset = maxOf(cutout.calculateTopPadding(), statusTop)
    val direction = LocalLayoutDirection.current
    val sideInset = maxOf(cutout.calculateLeftPadding(direction), cutout.calculateRightPadding(direction))
    return PaddingValues(start = sideInset, end = sideInset, top = topInset, bottom = cutout.calculateBottomPadding())
}

@Suppress("DEPRECATION")
@Composable
internal fun ReaderSystemBars(menu: Boolean, readingStatusBar: Boolean, pageBackground: Color) {
    val window = LocalActivity.current?.window
    DisposableEffect(window) {
        val controller = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        val scrim = window?.isNavigationBarContrastEnforced
        // Deprecated since Android 15, which draws no scrim under the status bar; older systems still do.
        val statusScrim = window?.isStatusBarContrastEnforced
        val lightStatus = controller?.isAppearanceLightStatusBars
        val lightNavigation = controller?.isAppearanceLightNavigationBars
        window?.isNavigationBarContrastEnforced = false
        window?.isStatusBarContrastEnforced = false
        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
            lightStatus?.let { controller.isAppearanceLightStatusBars = it }
            lightNavigation?.let { controller.isAppearanceLightNavigationBars = it }
            scrim?.let { window.isNavigationBarContrastEnforced = it }
            statusScrim?.let { window.isStatusBarContrastEnforced = it }
        }
    }
    DisposableEffect(window, menu, readingStatusBar) {
        val controller = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        when {
            menu -> controller?.show(WindowInsetsCompat.Type.systemBars())
            readingStatusBar -> {
                controller?.show(WindowInsetsCompat.Type.statusBars())
                controller?.hide(WindowInsetsCompat.Type.navigationBars())
            }
            else -> controller?.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { }
    }
    val lightMenu = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    SideEffect {
        window?.let { WindowCompat.getInsetsController(it, it.decorView) }?.apply {
            isAppearanceLightStatusBars = if (readingStatusBar) pageBackground.luminance() > 0.5f else lightMenu
            isAppearanceLightNavigationBars = lightMenu
        }
    }
}

/** Applies the brightness the reader set by gesture; null hands it back to the system. */
@Composable
private fun ScreenBrightness(level: Float?) {
    val window = LocalActivity.current?.window
    DisposableEffect(window, level) {
        fun set(value: Float) {
            window?.attributes = window?.attributes?.apply { screenBrightness = value }
        }
        set(level ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
        onDispose { set(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) }
    }
}

/** Lets the volume keys turn pages while the book is on screen. */
@Composable
private fun VolumeKeys(enabled: Boolean, onTurn: (forward: Boolean) -> Unit) {
    val host = LocalActivity.current as? VolumeKeyHost
    val turn by rememberUpdatedState(onTurn)
    DisposableEffect(host, enabled) {
        host?.onVolumeKey = if (enabled) { down -> turn(down) } else null
        onDispose { host?.onVolumeKey = null }
    }
}

/** An activity that can hand its volume keys to the screen. */
interface VolumeKeyHost {
    /** Called with true for volume down, false for volume up; null leaves the keys to the system. */
    var onVolumeKey: ((down: Boolean) -> Unit)?
}

private fun openLink(activity: Activity?, url: String) {
    // No app may be able to open the address; the book stays as it is then.
    runCatching { activity?.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }
}

private val SWIPE = 48.dp
private val BOTTOM_EDGE = 32.dp
private const val VIEWPORT_SETTLE_MILLIS = 100L
private const val EDGE_SHARE = 0.15f
private const val MIN_BRIGHTNESS = 0.01f
private const val TURN_MILLIS = 180
private val SELECTION = Color(0x553D8BFD)
private val HANDLE = Color(0xFF3D8BFD)
private val HANDLE_SIZE = 40.dp
private val HANDLE_STEM = 6.dp
private val HANDLE_RADIUS = 8.dp
