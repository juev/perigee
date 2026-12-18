package org.evsyukov.perigee.reader

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import org.evsyukov.perigee.PlainHttpWarning
import org.evsyukov.perigee.R
import org.evsyukov.perigee.data.Alignment as TextAlignment
import org.evsyukov.perigee.data.BookStyleOverride
import org.evsyukov.perigee.data.Bookmark
import org.evsyukov.perigee.data.ColorScheme
import org.evsyukov.perigee.data.SchemeMode
import org.evsyukov.perigee.data.Hinting
import org.evsyukov.perigee.data.PageTurn
import org.evsyukov.perigee.data.Quote
import org.evsyukov.perigee.data.ReadAloudEngine
import org.evsyukov.perigee.data.ReaderPrefs
import org.evsyukov.perigee.data.ReaderPreferences
import org.evsyukov.perigee.data.TapScheme
import org.evsyukov.perigee.diagnostics.Diagnostics
import org.evsyukov.perigee.engine.EngineSettings
import org.evsyukov.perigee.isPlainHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

// ---------------------------------------------------------------- settings

/**
 * The sheet keeps to the lower part of the screen and leaves the page undimmed
 * above it, so each change shows while the settings are still open.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsSheet(
    prefs: ReaderPrefs,
    fontFace: String,
    charsPerLine: Int?,
    scroll: ScrollState,
    glyphCoverage: Int,
    onFonts: () -> Unit,
    onFontTrial: () -> Unit,
    onBookStyles: () -> Unit,
    onScreenControls: () -> Unit,
    onAppearanceProfiles: () -> Unit,
    onReadingSetup: () -> Unit,
    onReadAloud: () -> Unit,
    onChange: ((ReaderPrefs) -> ReaderPrefs) -> Unit,
    onGlyphCoverage: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        scrimColor = Color.Transparent,
        // The handle and the navigation bar's room are inside the height the sheet keeps to, below.
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        // The settings scroll inside the sheet rather than grow it over the page.
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = LocalConfiguration.current.screenHeightDp.dp * SETTINGS_SHARE)
                .testTag("settings-sheet"),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BottomSheetDefaults.DragHandle()
            Column(
                Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(scroll)
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 16.dp)
                    .testTag("settings"),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.titleMedium)
                Choice(
                    R.string.setting_color_scheme, prefs.colorScheme, ColorScheme.entries,
                    label = { stringResource(it.schemeLabel()) },
                ) { chosen -> onChange { it.withScheme(chosen) } }
                if (Diagnostics.enabled) {
                    GlyphCoverageChoice(glyphCoverage, onGlyphCoverage)
                }
                Column(Modifier.fillMaxWidth().clickable(onClick = onFonts).padding(vertical = 6.dp).testTag("fonts-open")) {
                    SettingLabel(R.string.setting_font)
                    Text(fontFace, style = MaterialTheme.typography.bodyLarge)
                }
                Stepper(
                    R.string.setting_font_size, prefs.fontSize.toString(), "font-size",
                    onLess = { onChange { it.copy(fontSize = (it.fontSize - 1).coerceIn(ReaderPrefs.FONT_SIZES)) } },
                    onMore = { onChange { it.copy(fontSize = (it.fontSize + 1).coerceIn(ReaderPrefs.FONT_SIZES)) } },
                )
                WeightSlider(prefs.fontWeight) { chosen -> onChange { it.copy(fontWeight = chosen) } }
                // How the letters are drawn; each of these lays the book out again, keeping the place.
                // Hidden until #147 is fixed, see ReaderViewModel.GLYPH_DRAWING_CHOSEN.
                if (ReaderViewModel.glyphDrawingChosen) {
                    Toggle(R.string.setting_antialiasing, prefs.antialiasing, "antialiasing") { on -> onChange { it.copy(antialiasing = on) } }
                    Choice(
                        R.string.setting_hinting, prefs.hinting, Hinting.entries, tag = "hinting",
                        label = {
                            stringResource(
                                when (it) {
                                    Hinting.Auto -> R.string.hinting_auto
                                    Hinting.Native -> R.string.hinting_native
                                    Hinting.Off -> R.string.hinting_off
                                },
                            )
                        },
                    ) { chosen -> onChange { it.copy(hinting = chosen) } }
                    Toggle(R.string.setting_ligatures, prefs.ligatures, "ligatures") { on -> onChange { it.copy(ligatures = on) } }
                    if (prefs.ligatures) {
                        Text(
                            stringResource(R.string.hint_ligatures),
                            Modifier.testTag("ligatures-hint"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Stepper(
                        R.string.setting_fractional, prefs.fractionalPositioning.toString(), "fractional",
                        onLess = { onChange { it.copy(fractionalPositioning = stepped(it.fractionalPositioning, -1, ReaderPrefs.FRACTIONAL_STEPS)) } },
                        onMore = { onChange { it.copy(fractionalPositioning = stepped(it.fractionalPositioning, 1, ReaderPrefs.FRACTIONAL_STEPS)) } },
                    )
                }
                LineSpacingChoice(prefs.lineSpacingPercent, "line-spacing") { chosen ->
                    onChange { it.copy(lineSpacingPercent = chosen) }
                }
                Choice(
                    R.string.setting_alignment, prefs.alignment, TextAlignment.entries,
                    label = {
                        stringResource(
                            when (it) {
                                TextAlignment.Justify -> R.string.align_justify
                                TextAlignment.Left -> R.string.align_left
                                TextAlignment.Center -> R.string.align_center
                                TextAlignment.Right -> R.string.align_right
                            },
                        )
                    },
                ) { chosen -> onChange { it.copy(alignment = chosen) } }
                Toggle(R.string.setting_hyphenation, prefs.hyphenation) { on -> onChange { it.copy(hyphenation = on) } }
                if (widensWordGaps(prefs)) {
                    Text(
                        stringResource(R.string.hint_justify_without_hyphenation),
                        Modifier.testTag("justify-hint"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Stepper(
                    R.string.setting_paragraph_spacing, stringResource(R.string.percent, prefs.paragraphSpacingPercent), "paragraph-spacing",
                    onLess = { onChange { it.copy(paragraphSpacingPercent = stepped(it.paragraphSpacingPercent, -1, ReaderPrefs.PARAGRAPH_SPACINGS)) } },
                    onMore = { onChange { it.copy(paragraphSpacingPercent = stepped(it.paragraphSpacingPercent, 1, ReaderPrefs.PARAGRAPH_SPACINGS)) } },
                )
                Toggle(R.string.setting_paragraph_indent, prefs.paragraphIndent) { on -> onChange { it.copy(paragraphIndent = on) } }
                if (charsPerLine != null) {
                    Text(
                        stringResource(R.string.chars_per_line, charsPerLine),
                        Modifier.testTag("chars-per-line"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorizontalDivider(Modifier.padding(top = 8.dp))
                Column {
                    SettingsLink(R.string.book_styles_title, "book-styles-open", onBookStyles)
                    SettingsLink(R.string.screen_controls_title, "screen-controls-open", onScreenControls)
                    SettingsLink(R.string.read_aloud, "read-aloud-settings-open", onReadAloud)
                    SettingsLink(R.string.appearance_profiles, "appearance-profiles-open", onAppearanceProfiles)
                    SettingsLink(R.string.reading_setup_title, "reading-setup-open", onReadingSetup)
                    SettingsLink(R.string.font_trial_open, "font-trial-open", onFontTrial)
                }
            }
        }
    }
}

@Composable
internal fun BookStylesSheet(
    prefs: ReaderPrefs,
    onChange: ((ReaderPrefs) -> ReaderPrefs) -> Unit,
    onStyles: () -> Unit,
    onDismiss: () -> Unit,
) {
    NestedSettingsSheet(R.string.book_styles_title, "book-styles-sheet", onDismiss) {
        Text(stringResource(R.string.book_styles_hint), style = MaterialTheme.typography.bodySmall)
        Toggle(R.string.setting_override_book_font, prefs.overrideBookFont, "override-book-font", nameSwitch = true) { on ->
            onChange { it.copy(overrideBookFont = on) }
        }
        for (property in BookStyleOverride.entries) {
            val label = when (property) {
                BookStyleOverride.FontSize -> R.string.setting_font_size
                BookStyleOverride.LineHeight -> R.string.book_styles_ignore_line_height
                BookStyleOverride.Margins -> R.string.book_styles_margins
                BookStyleOverride.Alignment -> R.string.book_styles_alignment
                BookStyleOverride.Colors -> R.string.book_styles_colors
                BookStyleOverride.LetterSpacing -> R.string.book_styles_letter_spacing
                BookStyleOverride.Hyphenation -> R.string.setting_hyphenation
            }
            Toggle(label, property in prefs.bookStyleOverrides, "book-style-${property.name}", nameSwitch = true) { on ->
                onChange {
                    val overrides = if (on) it.bookStyleOverrides + property else it.bookStyleOverrides - property
                    it.copy(bookStyleOverrides = overrides)
                }
            }
        }
        HorizontalDivider()
        Stepper(
            R.string.setting_code_size, stringResource(R.string.percent, prefs.monospaceSizePercent), "code-size",
            onLess = { onChange { it.copy(monospaceSizePercent = stepped(it.monospaceSizePercent, -1, ReaderPrefs.MONOSPACE_SIZES)) } },
            onMore = { onChange { it.copy(monospaceSizePercent = stepped(it.monospaceSizePercent, 1, ReaderPrefs.MONOSPACE_SIZES)) } },
        )
        Toggle(R.string.setting_page_footnotes, prefs.pageFootnotes, "page-footnotes") { on ->
            onChange { it.copy(pageFootnotes = on) }
        }
        SettingsLink(R.string.book_styles_custom_css, "styles-open", onStyles)
    }
}

@Composable
internal fun ScreenControlsSheet(
    prefs: ReaderPrefs,
    lightSensor: Boolean,
    onChange: ((ReaderPrefs) -> ReaderPrefs) -> Unit,
    onDismiss: () -> Unit,
) {
    NestedSettingsSheet(R.string.screen_controls_title, "screen-controls-sheet", onDismiss) {
        Choice(
            R.string.setting_page_turn, prefs.pageTurn, PageTurn.entries,
            label = { stringResource(if (it == PageTurn.Horizontal) R.string.page_turn_horizontal else R.string.page_turn_vertical) },
        ) { chosen -> onChange { it.copy(pageTurn = chosen) } }
        Toggle(R.string.setting_two_pages, prefs.twoPagesInLandscape, "two-pages") { on ->
            onChange { it.copy(twoPagesInLandscape = on) }
        }
        Text(
            stringResource(R.string.hint_two_pages),
            Modifier.testTag("two-pages-hint"),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Choice(
            R.string.setting_tap_scheme, prefs.tapScheme, TapScheme.entries,
            label = {
                stringResource(
                    when (it) {
                        TapScheme.LeftRight -> R.string.tap_scheme_left_right
                        TapScheme.TopBottom -> R.string.tap_scheme_top_bottom
                        TapScheme.AnyForward -> R.string.tap_scheme_any_forward
                        TapScheme.Off -> R.string.tap_scheme_off
                    },
                )
            },
        ) { chosen -> onChange { it.copy(tapScheme = chosen) } }
        Toggle(R.string.setting_volume_keys, prefs.volumeKeysTurnPages) { on -> onChange { it.copy(volumeKeysTurnPages = on) } }
        Toggle(R.string.setting_day_night_corner, prefs.dayNightByCorner) { on -> onChange { it.copy(dayNightByCorner = on) } }
        Toggle(R.string.setting_bookmark_corner, prefs.bookmarkByCorner) { on -> onChange { it.copy(bookmarkByCorner = on) } }
        HorizontalDivider()
        Toggle(R.string.setting_brightness_gesture, prefs.brightnessGesture) { on ->
            // Switching the gesture off hands brightness back to the system.
            onChange { it.copy(brightnessGesture = on, brightness = if (on) it.brightness else null) }
        }
        if (prefs.brightnessGesture) {
            Toggle(R.string.setting_dim_below_flicker, prefs.dimBelowFlicker) { on -> onChange { it.copy(dimBelowFlicker = on) } }
        }
        Choice(
            R.string.setting_scheme_mode, prefs.schemeMode,
            SchemeMode.entries.filter { it != SchemeMode.Light || lightSensor || it == prefs.schemeMode },
            label = {
                stringResource(
                    when (it) {
                        SchemeMode.Manual -> R.string.scheme_mode_manual
                        SchemeMode.Light -> R.string.scheme_mode_light
                        SchemeMode.Schedule -> R.string.scheme_mode_schedule
                    },
                )
            },
        ) { chosen -> onChange { it.copy(schemeMode = chosen) } }
        if (prefs.schemeMode == SchemeMode.Schedule) {
            Choice(R.string.setting_night_from, prefs.nightFromMinute, ReaderPrefs.WARM_TIMES, label = { clockTime(it) }) { chosen ->
                onChange { it.copy(nightFromMinute = chosen) }
            }
            Choice(R.string.setting_night_to, prefs.nightToMinute, ReaderPrefs.WARM_TIMES, label = { clockTime(it) }) { chosen ->
                onChange { it.copy(nightToMinute = chosen) }
            }
        }
        Toggle(R.string.setting_warm_filter, prefs.warmFilter) { on -> onChange { it.copy(warmFilter = on) } }
        if (prefs.warmFilter) {
            Choice(R.string.setting_warm_from, prefs.warmFromMinute, ReaderPrefs.WARM_TIMES, label = { clockTime(it) }) { chosen ->
                onChange { it.copy(warmFromMinute = chosen) }
            }
            Choice(R.string.setting_warm_to, prefs.warmToMinute, ReaderPrefs.WARM_TIMES, label = { clockTime(it) }) { chosen ->
                onChange { it.copy(warmToMinute = chosen) }
            }
            StepSlider(R.string.setting_warm_strength, prefs.warmStrength, ReaderPrefs.WARM_STRENGTHS, "warm-strength") { chosen ->
                onChange { it.copy(warmStrength = chosen) }
            }
        }
        Choice(
            R.string.setting_screen_on, prefs.screenOnMinutes, ReaderPrefs.SCREEN_ON_CHOICES,
            label = {
                when (it) {
                    ReaderPrefs.SCREEN_ON_SYSTEM -> stringResource(R.string.screen_on_system)
                    ReaderPrefs.SCREEN_ON_ALWAYS -> stringResource(R.string.screen_on_always)
                    else -> pluralStringResource(R.plurals.screen_on_minutes, it, it)
                }
            },
        ) { chosen -> onChange { it.copy(screenOnMinutes = chosen) } }
        Toggle(R.string.setting_show_reading_status_bar, prefs.showReadingStatusBar, "reading-status-bar-switch", nameSwitch = true) { on ->
            onChange { it.copy(showReadingStatusBar = on) }
        }
        Choice(
            R.string.setting_progress_line_width, prefs.progressLineWidth, ReaderPrefs.PROGRESS_LINE_WIDTHS.toList(),
            label = { stringResource(R.string.percent, it) }, tag = "progress-line-width",
        ) { chosen -> onChange { it.copy(progressLineWidth = chosen) } }
        Toggle(R.string.setting_show_progress_clock, prefs.showProgressClock, "progress-clock-switch", nameSwitch = true) { on ->
            onChange { it.copy(showProgressClock = on) }
        }
        HorizontalDivider()
        Toggle(R.string.reading_ruler, prefs.readingRuler, "reading-ruler-switch", nameSwitch = true) { on ->
            onChange { it.copy(readingRuler = on) }
        }
        if (prefs.readingRuler) {
            Text(stringResource(R.string.reading_ruler_hint), style = MaterialTheme.typography.bodySmall)
            Stepper(R.string.reading_ruler_position, stringResource(R.string.percent, prefs.rulerPosition), "reading-ruler-position",
                onLess = { onChange { it.copy(rulerPosition = (it.rulerPosition - ReaderPrefs.RULER_STEP).coerceIn(ReaderPrefs.RULER_POSITIONS)) } },
                onMore = { onChange { it.copy(rulerPosition = (it.rulerPosition + ReaderPrefs.RULER_STEP).coerceIn(ReaderPrefs.RULER_POSITIONS)) } },
            )
            Stepper(R.string.reading_ruler_height, stringResource(R.string.percent, prefs.rulerHeight), "reading-ruler-height",
                onLess = { onChange { it.copy(rulerHeight = (it.rulerHeight - ReaderPrefs.RULER_STEP).coerceIn(ReaderPrefs.RULER_HEIGHTS)) } },
                onMore = { onChange { it.copy(rulerHeight = (it.rulerHeight + ReaderPrefs.RULER_STEP).coerceIn(ReaderPrefs.RULER_HEIGHTS)) } },
            )
            Toggle(R.string.reading_ruler_dim, prefs.rulerDimOutside, "reading-ruler-dim", nameSwitch = true) { on ->
                onChange { it.copy(rulerDimOutside = on) }
            }
        }
    }
}

@Composable
private fun SettingsLink(label: Int, tag: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 56.dp)
            .testTag(tag)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NestedSettingsSheet(title: Int, tag: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        scrimColor = Color.Transparent,
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        Column(
            Modifier.fillMaxWidth()
                .heightIn(max = LocalConfiguration.current.screenHeightDp.dp * SETTINGS_SHARE)
                .navigationBarsPadding()
                .testTag(tag),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(start = 8.dp, end = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onDismiss, modifier = Modifier.testTag("settings-back")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
                }
                Text(stringResource(title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            }
            Column(
                Modifier.fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                content()
            }
        }
    }
}

/** The share of the screen height the settings take; the page shows above them. */
internal const val SETTINGS_SHARE = 0.5f

/** Speech settings apart from the much longer appearance and reading controls. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReadAloudSheet(
    prefs: ReaderPrefs,
    onSpeechChange: ((ReaderPrefs) -> ReaderPrefs) -> Unit,
    onChange: ((ReaderPrefs) -> ReaderPrefs) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp)
                .testTag("read-aloud-settings-sheet"),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(stringResource(R.string.read_aloud), style = MaterialTheme.typography.titleMedium)
            ReadAloudSection(prefs, onChange, onSpeechChange)
        }
    }
}

/** How Read aloud speaks: the device's own synthesis, or an OpenAI-format server found by probing. */
@Composable
private fun ReadAloudSection(
    prefs: ReaderPrefs,
    onChange: ((ReaderPrefs) -> ReaderPrefs) -> Unit,
    onSpeechChange: ((ReaderPrefs) -> ReaderPrefs) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Choice(
        R.string.speech_engine, prefs.readAloudEngine, ReadAloudEngine.entries, tag = "read-aloud-engine",
        label = {
            stringResource(if (it == ReadAloudEngine.Device) R.string.speech_engine_device else R.string.speech_engine_external)
        },
    ) { chosen ->
        val was = prefs.readAloudEngine
        if (chosen != was) onSpeechChange { it.copy(readAloudEngine = chosen) }
    }
    if (prefs.readAloudEngine != ReadAloudEngine.External) return
    var address by rememberSaveable { mutableStateOf(prefs.externalTtsUrl) }
    var key by remember { mutableStateOf(prefs.externalTtsKey) }
    var warning by remember { mutableStateOf(false) }
    fun commitAddress() {
        if (address.trim() == prefs.externalTtsUrl) return
        if (isPlainHttp(address)) warning = true else onChange { it.copy(externalTtsUrl = address.trim()) }
    }
    if (warning) {
        PlainHttpWarning(
            onSend = {
                warning = false
                onChange { it.copy(externalTtsUrl = address.trim()) }
            },
            onDismiss = { warning = false },
        )
    }
    OutlinedTextField(
        value = address,
        onValueChange = { address = it },
        singleLine = true,
        label = { Text(stringResource(R.string.external_tts_url)) },
        placeholder = { Text("https://…") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { commitAddress() }),
        modifier = Modifier.fillMaxWidth().testTag("external-tts-url").onFocusChanged { if (!it.hasFocus) commitAddress() },
    )
    OutlinedTextField(
        value = key,
        onValueChange = { key = it },
        singleLine = true,
        label = { Text(stringResource(R.string.external_tts_key)) },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onChange { it.copy(externalTtsKey = key.trim()) } }),
        modifier = Modifier.fillMaxWidth().testTag("external-tts-key").onFocusChanged { focus ->
            if (!focus.hasFocus && key.trim() != prefs.externalTtsKey) onChange { it.copy(externalTtsKey = key.trim()) }
        },
    )
    // The voices the server reported at detection time; empty while it has no list of its own.
    val voices = externalVoices(prefs)
    if (voices.isNotEmpty()) {
        Choice(
            R.string.speech_voice,
            prefs.externalTtsVoice.takeIf { it in voices }.orEmpty(),
            options = listOf("") + voices,
            tag = "external-tts-voice",
            label = { if (it.isBlank()) stringResource(R.string.speech_voice_auto) else it },
        ) { picked ->
            val was = prefs.externalTtsVoice
            if (picked != was) onSpeechChange { it.copy(externalTtsVoice = picked) }
        }
    } else if (prefs.externalTtsUrl.isNotBlank()) {
        // The server has not been probed yet: ask it for its voices without starting a session.
        var refreshing by remember { mutableStateOf(false) }
        var note by remember { mutableStateOf<SpeechNote?>(null) }
        TextButton(
            onClick = {
                refreshing = true
                note = null
                scope.launch {
                    val appPrefs = ReaderPreferences.get(context)
                    note = withContext(Dispatchers.IO) {
                        val session = ExternalTtsClient(
                            url = prefs.externalTtsUrl.trim(),
                            key = prefs.externalTtsKey.trim(),
                            cached = Detected.fromJson(prefs.externalTtsDetected),
                            chosenVoice = prefs.externalTtsVoice,
                            store = { json -> appPrefs.update { it.copy(externalTtsDetected = json) } },
                        )
                        session.detect()
                        session.failure
                    }
                    refreshing = false
                }
            },
            enabled = !refreshing,
            modifier = Modifier.testTag("external-tts-refresh"),
        ) { Text(stringResource(R.string.external_tts_refresh)) }
        note?.let {
            Text(
                stringResource(
                    when (it) {
                        SpeechNote.Unreachable -> R.string.speech_external_unreachable
                        SpeechNote.Unauthorized -> R.string.speech_external_unauthorized
                        SpeechNote.NotFound -> R.string.speech_external_not_found
                        SpeechNote.Synthesis -> R.string.speech_external_synthesis
                    },
                ),
                Modifier.testTag("external-tts-refresh-error"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
    Text(
        stringResource(R.string.external_tts_hint),
        Modifier.testTag("external-tts-hint"),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** The voice ids kept with the last successful detection, for the picker; an unreadable cache means none. */
private fun externalVoices(prefs: ReaderPrefs): List<String> = try {
    val list = JSONObject(prefs.externalTtsDetected).optJSONArray("voices") ?: return emptyList()
    List(list.length()) { i -> list.optString(i, "") }.filter { it.isNotBlank() }
} catch (_: JSONException) {
    emptyList()
}

/** The next or previous value of a stepped range, staying inside it. */
internal fun stepped(value: Int, direction: Int, range: IntProgression): Int =
    (value + direction * range.step).coerceIn(range.first, range.last)

/** Justified lines with no word broken at their end stretch the gaps between words. */
internal fun widensWordGaps(prefs: ReaderPrefs): Boolean =
    prefs.alignment == TextAlignment.Justify && !prefs.hyphenation

@Composable
private fun SettingLabel(label: Int) {
    Text(
        stringResource(label).uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** The diagnostic build's glyph edge profiles, A identity, B sample-4, C sample-7; painted in place. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GlyphCoverageChoice(value: Int, onChoose: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        SettingLabel(R.string.diagnostics_glyph_profile)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            for (coverage in 0 until ReaderViewModel.DIAGNOSTIC_GLYPH_PROFILES) {
                val label = ('A' + coverage).toString()
                val description = stringResource(R.string.diagnostics_glyph_profile_choice, label)
                FilterChip(
                    selected = value == coverage,
                    onClick = { onChoose(coverage) },
                    label = { Text(label) },
                    modifier = Modifier
                        .testTag("glyph-coverage-$coverage")
                        .semantics { contentDescription = description },
                )
            }
        }
    }
}

@Composable
internal fun lineSpacingLabel(value: Int): String =
    if (value == ReaderPrefs.COMPACT_LINE_SPACING) stringResource(R.string.line_spacing_compact)
    else stringResource(R.string.percent, value)

@Composable
internal fun LineSpacingChoice(value: Int, tag: String, onChoose: (Int) -> Unit) {
    Choice(R.string.setting_line_spacing, value, ReaderPrefs.LINE_SPACINGS, { lineSpacingLabel(it) }, tag, onChoose)
}

/** A labelled value that opens a list of the other values. */
@Composable
private fun <T> Choice(
    title: Int,
    value: T,
    options: List<T>,
    label: @Composable (T) -> String,
    tag: String? = null,
    onChoose: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { open = true }.padding(vertical = 6.dp).tagged(tag)) {
        SettingLabel(title)
        Box {
            Text(label(value), style = MaterialTheme.typography.bodyLarge)
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                for (option in options) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                label(option),
                                fontWeight = if (option == value) FontWeight.Bold else FontWeight.Normal,
                            )
                        },
                        onClick = {
                            open = false
                            onChoose(option)
                        },
                    )
                }
            }
        }
    }
}

/** A value with a button on each side to make it smaller or larger. */
@Composable
internal fun Stepper(label: Int, value: String, tag: String, onLess: () -> Unit, onMore: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        SettingLabel(label)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val setting = stringResource(label)
            val less = stringResource(R.string.action_decrease_setting, setting)
            val more = stringResource(R.string.action_increase_setting, setting)
            OutlinedButton(onClick = onLess, Modifier.testTag("$tag-less").semantics { contentDescription = less }) { Text("−") }
            Text(
                value,
                Modifier.weight(1f).testTag(tag),
                style = MaterialTheme.typography.titleMedium,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            OutlinedButton(onClick = onMore, Modifier.testTag("$tag-more").semantics { contentDescription = more }) { Text("+") }
        }
    }
}

/** A minute of the day as the clock shows it. */
private fun clockTime(minute: Int): String = "%02d:%02d".format(minute / 60, minute % 60)

/** A slider over a few whole steps; the choice is made when the thumb is let go. */
@Composable
private fun StepSlider(label: Int, value: Int, steps: IntRange, tag: String, onChoose: (Int) -> Unit) {
    var position by remember(value) { mutableFloatStateOf(value.coerceIn(steps).toFloat()) }
    Column(Modifier.fillMaxWidth()) {
        SettingLabel(label)
        Slider(
            value = position,
            onValueChange = { position = it },
            onValueChangeFinished = { onChoose(position.roundToInt()) },
            valueRange = steps.first.toFloat()..steps.last.toFloat(),
            steps = steps.last - steps.first - 1,
            modifier = Modifier.testTag(tag),
        )
    }
}

/** Boldness: the slider walks the weights the engine can render. */
@Composable
private fun WeightSlider(weight: Int, onChoose: (Int) -> Unit) {
    val weights = EngineSettings.FONT_WEIGHTS
    val automatic = weight == ReaderPrefs.AUTO_FONT_WEIGHT
    var position by remember(weight) {
        mutableFloatStateOf(weights.indexOf(if (automatic) 400 else weight).coerceAtLeast(0).toFloat())
    }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                SettingLabel(R.string.setting_font_weight)
                if (automatic) {
                    Text(stringResource(R.string.font_weight_auto), style = MaterialTheme.typography.bodySmall)
                }
            }
            TextButton(
                onClick = { onChoose(ReaderPrefs.AUTO_FONT_WEIGHT) },
                enabled = !automatic,
                modifier = Modifier.testTag("font-weight-reset"),
            ) {
                Text(stringResource(R.string.action_reset_font_weight))
            }
        }
        Slider(
            value = position,
            onValueChange = { position = it },
            // The book is re-laid out once, when the thumb is let go.
            onValueChangeFinished = { onChoose(weights[position.roundToInt()]) },
            valueRange = 0f..(weights.size - 1).toFloat(),
            steps = weights.size - 2,
            modifier = Modifier.testTag("font-weight"),
        )
    }
}

@Composable
internal fun Toggle(label: Int, checked: Boolean, tag: String? = null, nameSwitch: Boolean = false, onChange: (Boolean) -> Unit) {
    val title = stringResource(label)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).padding(end = 12.dp))
        Switch(checked = checked, onCheckedChange = onChange, modifier = Modifier.tagged(tag).then(
            if (nameSwitch) Modifier.semantics { contentDescription = title } else Modifier,
        ))
    }
}

/** A test tag, for the rows that have one. */
private fun Modifier.tagged(tag: String?): Modifier = if (tag == null) this else testTag(tag)

// ---------------------------------------------------------------- contents

/** Contents, bookmarks and quotes of the book, each a list that jumps to its place. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ContentsSheet(
    state: ReaderState,
    onGoTo: (String) -> Unit,
    onRemoveBookmark: (Bookmark) -> Unit,
    onRemoveQuote: (Quote) -> Unit,
    prepareQuoteExport: suspend (String) -> QuoteExport?,
    onDismiss: () -> Unit,
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            PrimaryTabRow(selectedTabIndex = tab) {
                listOf(R.string.tab_contents, R.string.tab_bookmarks, R.string.tab_quotes).forEachIndexed { index, title ->
                    Tab(selected = tab == index, onClick = { tab = index }, text = { Text(stringResource(title)) })
                }
            }
            when (tab) {
                0 -> ContentsList(state, onGoTo)
                1 -> MarksList(
                    state.bookmarks, R.string.empty_bookmarks, key = { it.id },
                    onClick = { onGoTo(it.xpointer) }, onRemove = onRemoveBookmark,
                ) { bookmark ->
                    bookmark.chapter?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
                    Text(bookmark.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                else -> {
                    state.book?.let { QuoteExportActions(it, prepareQuoteExport) }
                    MarksList(
                        state.quotes, R.string.empty_quotes, key = { it.id },
                        onClick = { onGoTo(it.start) }, onRemove = onRemoveQuote,
                    ) { quote ->
                        quote.chapter?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(10.dp).clip(CircleShape).background(Color(0xFF000000 or quote.color.toLong())))
                            if (quote.starred) {
                                Icon(
                                    Icons.Filled.Star, stringResource(R.string.quote_starred), Modifier.padding(start = 4.dp).size(14.dp),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Text(quote.text, Modifier.padding(start = 8.dp), maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                        quote.note?.let { Text(it, fontStyle = FontStyle.Italic, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ContentsList(state: ReaderState, onGoTo: (String) -> Unit) {
    if (state.toc.isEmpty()) {
        Empty(R.string.empty_contents)
    } else {
        val current = state.chapter
        // The list opens at the chapter being read.
        val listState = rememberLazyListState(state.toc.indexOf(current).coerceAtLeast(0))
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp).testTag("contents"), state = listState) {
            items(state.toc) { entry ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onGoTo(entry.xpointer) }
                        .padding(start = (20 + 16 * (entry.depth - 1)).dp, end = 20.dp, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        entry.title,
                        Modifier.weight(1f),
                        fontWeight = if (entry == current) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text((entry.page + 1).toString(), Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun <T : Any> MarksList(
    marks: List<T>,
    empty: Int,
    key: (T) -> Any,
    onClick: (T) -> Unit,
    onRemove: (T) -> Unit,
    content: @Composable (T) -> Unit,
) {
    if (marks.isEmpty()) {
        Empty(empty)
    } else {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp)) {
            items(marks, key = key) { mark ->
                Row(
                    Modifier.fillMaxWidth().clickable { onClick(mark) }.padding(start = 20.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) { content(mark) }
                    IconButton(onClick = { onRemove(mark) }) { Icon(Icons.Filled.Delete, stringResource(R.string.action_delete)) }
                }
            }
        }
    }
}

@Composable
private fun Empty(message: Int) {
    Text(
        stringResource(message),
        Modifier.fillMaxWidth().padding(24.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

// ---------------------------------------------------------------- search

/** A phrase to find and the places it occurs, each with the words around it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SearchSheet(
    search: SearchState,
    onSearch: (String) -> Unit,
    onGoTo: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf(search.query) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().testTag("search-field"),
                placeholder = { Text(stringResource(R.string.search_hint)) },
                singleLine = true,
                trailingIcon = {
                    IconButton(onClick = { onSearch(query) }) { Icon(Icons.Filled.Search, stringResource(R.string.action_search)) }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearch(query) }),
            )
            val hits = search.hits
            when {
                search.running -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                hits == null -> Unit
                hits.isEmpty() -> Empty(R.string.search_nothing)
                else -> {
                    Text(
                        stringResource(R.string.search_found, hits.size),
                        Modifier.padding(vertical = 8.dp),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp).testTag("search-results")) {
                        items(hits) { hit ->
                            Row(
                                Modifier.fillMaxWidth().clickable { onGoTo(hit.range.start) }.padding(vertical = 10.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Text(
                                    buildAnnotatedString {
                                        append(hit.before)
                                        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(hit.range.text) }
                                        append(hit.after)
                                    },
                                    Modifier.weight(1f),
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    stringResource(R.string.search_page, hit.page + 1),
                                    Modifier.width(64.dp).padding(start = 8.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
