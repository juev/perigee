package org.evsyukov.perigee.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** What an installation kept from an older version reads as now. */
@RunWith(AndroidJUnit4::class)
class ReaderPreferencesTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val file = File(context.filesDir, "reader-test.preferences_pb").apply { delete() }
    private val fresh = File(context.filesDir, "reader-fresh-test.preferences_pb").apply { delete() }
    private val jobs = mutableListOf<Job>()

    @After
    fun stop() = runBlocking<Unit> {
        jobs.forEach { it.cancelAndJoin() }
        file.delete()
        fresh.delete()
    }

    /** A store over [file] for as long as its job lives; only one may be open on a file at a time. */
    private fun store(file: File): DataStore<Preferences> {
        val job = Job().also { jobs += it }
        return PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file }
    }

    /** The app's preferences are one per process over a store of their own; a test puts them over its store by the private constructor. */
    private fun preferences(store: DataStore<Preferences>): ReaderPreferences =
        ReaderPreferences::class.java.getDeclaredConstructor(DataStore::class.java)
            .apply { isAccessible = true }
            .newInstance(store)

    @Test
    fun aPreviousLightSwitchMigratesAndTheScheduleSurvivesReopeningTheStore() = runBlocking<Unit> {
        val old = store(file)
        old.edit { it[booleanPreferencesKey("scheme_by_light")] = true }
        val reader = preferences(old)
        assertEquals(SchemeMode.Light, reader.prefs.first().schemeMode)
        reader.update { it.copy(schemeMode = SchemeMode.Schedule, nightFromMinute = 20 * 60, nightToMinute = 6 * 60) }
        assertEquals(false, old.data.first()[booleanPreferencesKey("scheme_by_light")])
        jobs.removeAt(jobs.lastIndex).cancelAndJoin()
        val reopened = preferences(store(file)).prefs.first()
        assertEquals(SchemeMode.Schedule, reopened.schemeMode)
        assertEquals(20 * 60, reopened.nightFromMinute)
        assertEquals(6 * 60, reopened.nightToMinute)
    }

    @Test
    fun appearanceProfilesAndUndoSurviveStoreRecreation() = runBlocking<Unit> {
        val first = preferences(store(file))
        first.update { ReaderPrefs(fontSize = 32, pageFootnotes = false, userCss = "p { color: red; }") }
        first.saveAppearanceProfile("Крупный текст")
        first.update { ReaderPrefs(fontSize = 21, userCss = "p { color: blue; }") }
        jobs.removeAt(jobs.lastIndex).cancelAndJoin()
        val second = preferences(store(file))
        assertEquals(listOf("Крупный текст"), second.appearanceProfiles.first())
        assertEquals(21, second.prefs.first().fontSize)
        second.applyAppearanceProfile("Крупный текст", setOf(ReaderPrefs().fontFace))
        assertEquals(ReaderPrefs(fontSize = 32, pageFootnotes = false, userCss = "p { color: blue; }"), second.prefs.first())
        jobs.removeAt(jobs.lastIndex).cancelAndJoin()
        val third = preferences(store(file))
        assertTrue(third.canUndoAppearanceProfile.first())
        third.undoAppearanceProfile(setOf(ReaderPrefs().fontFace))
        assertEquals(ReaderPrefs(fontSize = 21, userCss = "p { color: blue; }"), third.prefs.first())
        assertFalse(third.canUndoAppearanceProfile.first())
    }

    @Test
    fun nativeWeightIsDefaultAndSavedNumericWeightsStayManual() = runBlocking<Unit> {
        val stored = store(file)
        val reader = preferences(stored)
        assertEquals(ReaderPrefs.AUTO_FONT_WEIGHT, reader.prefs.first().fontWeight)
        stored.edit { it[intPreferencesKey("font_weight")] = 400 }
        assertEquals(400, reader.prefs.first().fontWeight)
        reader.update { it.copy(fontWeight = ReaderPrefs.AUTO_FONT_WEIGHT) }
        reader.saveAppearanceProfile("Font default")
        reader.update { it.copy(fontWeight = 650) }
        reader.applyAppearanceProfile("Font default", setOf(ReaderPrefs().fontFace))
        assertEquals(ReaderPrefs.AUTO_FONT_WEIGHT, reader.prefs.first().fontWeight)
    }

    @Test
    fun theOldCombinedOverrideBecomesSeparateChoices() = runBlocking<Unit> {
        val stored = store(file)
        val reader = preferences(stored)
        assertTrue(reader.prefs.first().bookStyleOverrides.isEmpty())
        stored.edit {
            it[booleanPreferencesKey("use_reader_appearance")] = true
            it[booleanPreferencesKey("override_book_font")] = false
        }
        assertEquals(BookStyleOverride.entries.toSet(), reader.prefs.first().bookStyleOverrides)
        assertTrue("the old combined mode also forced the reader font", reader.prefs.first().overrideBookFont)
        val leading = setOf(BookStyleOverride.LineHeight)
        reader.update { it.copy(overrideBookFont = false, bookStyleOverrides = leading) }
        jobs.removeAt(jobs.lastIndex).cancelAndJoin()
        val reopened = preferences(store(file)).prefs.first()
        assertEquals(leading, reopened.bookStyleOverrides)
        assertFalse(reopened.overrideBookFont)
    }

    @Test
    fun aSchemeChosenByHandRemainsManualAcrossRestarts() = runBlocking<Unit> {
        val first = preferences(store(file))
        first.update { it.copy(schemeMode = SchemeMode.Light).toggledNight() }
        assertEquals(SchemeMode.Manual, first.prefs.first().schemeMode)
        jobs.removeAt(jobs.lastIndex).cancelAndJoin()
        val reopened = preferences(store(file)).prefs.first()
        assertEquals("another launch keeps the hand choice", SchemeMode.Manual, reopened.schemeMode)
        assertEquals(ColorScheme.Night, reopened.colorScheme)
    }

    @Test
    fun aProfileAndActiveValueFromTheRemovedContrastSettingAreIgnored() = runBlocking<Unit> {
        val stored = store(file)
        val reader = preferences(stored)
        reader.update { ReaderPrefs(fontSize = 31) }
        reader.saveAppearanceProfile("From 0.6.0-rc1")
        val key = stringPreferencesKey("appearance_profiles")
        val catalog = JSONObject(checkNotNull(stored.data.first()[key]))
        catalog.getJSONObject("profiles").getJSONObject("From 0.6.0-rc1").put("contrast", 4)
        stored.edit {
            it[key] = catalog.toString()
            it[intPreferencesKey("contrast")] = 4
        }

        reader.update { ReaderPrefs(fontSize = 18) }
        reader.applyAppearanceProfile("From 0.6.0-rc1", setOf(ReaderPrefs().fontFace))
        assertEquals("the rest of the old profile still applies", 31, reader.prefs.first().fontSize)

        reader.saveAppearanceProfile("Current")
        val written = JSONObject(checkNotNull(stored.data.first()[key]))
        assertFalse("a new profile no longer captures contrast",
            written.getJSONObject("profiles").getJSONObject("Current").has("contrast"))
    }

    @Test
    fun retiredWordEmphasisDoesNotAlterOtherPreferencesOrProfiles() = runBlocking<Unit> {
        val stored = store(file)
        val reader = preferences(stored)
        reader.update { ReaderPrefs(fontSize = 31, fontWeight = 650) }
        reader.saveAppearanceProfile("Legacy typography")
        val key = stringPreferencesKey("appearance_profiles")
        val catalog = JSONObject(checkNotNull(stored.data.first()[key]))
        catalog.getJSONObject("profiles").getJSONObject("Legacy typography").put("bold_word_starts", true)
        stored.edit {
            it[key] = catalog.toString()
            it[booleanPreferencesKey("bold_word_starts")] = true
        }

        assertEquals(ReaderPrefs(fontSize = 31, fontWeight = 650), reader.prefs.first())
        reader.update { it.copy(fontSize = 21, readingRuler = true) }
        jobs.removeAt(jobs.lastIndex).cancelAndJoin()
        val reopened = preferences(store(file))
        assertEquals(ReaderPrefs(fontSize = 21, fontWeight = 650, readingRuler = true), reopened.prefs.first())
        reopened.applyAppearanceProfile("Legacy typography", setOf(ReaderPrefs().fontFace))
        assertEquals(ReaderPrefs(fontSize = 31, fontWeight = 650, readingRuler = true), reopened.prefs.first())
    }

    @Test
    fun unknownProfileVersionCannotOverwriteTheCatalogOrActivePreferences() = runBlocking<Unit> {
        val stored = store(file)
        val key = stringPreferencesKey("appearance_profiles")
        val future = """{"version":2,"profiles":{"future":{}}}"""
        stored.edit {
            it[key] = future
            it[intPreferencesKey("font_size")] = 27
        }
        val reader = preferences(stored)
        assertNull(reader.appearanceProfiles.first())
        val result = runCatching { reader.saveAppearanceProfile("New") }
        assertTrue(result.isFailure)
        assertEquals(future, stored.data.first()[key])
        assertEquals(27, reader.prefs.first().fontSize)
    }

    @Test
    fun theBooksOwnFontsSwitchedOffByAnOlderVersionAreBackAndTheOtherSettingsKept() = runBlocking<Unit> {
        val installed = preferences(store(fresh)).prefs.first()
        assertEquals("a fresh install reads the defaults", ReaderPrefs(), installed)

        // As an older version left it: the reader had switched the book's own fonts off, the override off as
        // well, and set a line spacing of their own.
        val old = store(file)
        old.edit {
            it[booleanPreferencesKey("embedded_fonts")] = false
            it[booleanPreferencesKey("override_book_font")] = false
            it[intPreferencesKey("line_spacing")] = 150
        }
        val upgraded = preferences(old)
        val kept = installed.copy(overrideBookFont = false, lineSpacingPercent = 150)
        assertEquals("the old switch is not read, the rest is", kept, upgraded.prefs.first())

        // A setting changed since writes everything again; the old value does not come back with it.
        upgraded.update { it.copy(fontSize = it.fontSize + 1) }
        val changed = kept.copy(fontSize = kept.fontSize + 1)
        assertEquals(changed, upgraded.prefs.first())

        // The app started again: a new store reads the same file.
        jobs.removeAt(jobs.lastIndex).cancelAndJoin()
        val restarted = preferences(store(file)).prefs.first()
        assertEquals("after a restart as well", changed, restarted)
    }

    @Test
    fun placementDefaultsToPageFootnotesAndTheChoiceOutlivesARestart() = runBlocking<Unit> {
        assertTrue("a fresh install shows page footnotes", preferences(store(fresh)).prefs.first().pageFootnotes)

        val old = store(file)
        old.edit {
            it[intPreferencesKey("font_size")] = 24
            it[intPreferencesKey("line_spacing")] = 150
            it[stringPreferencesKey("user_css")] = "p { color: #333 }"
        }
        val upgraded = preferences(old)
        val kept = ReaderPrefs(fontSize = 24, lineSpacingPercent = 150, userCss = "p { color: #333 }")
        assertEquals("an older installation keeps its own settings", kept, upgraded.prefs.first())
        for (oldSize in listOf(false, true)) {
            old.edit { it[booleanPreferencesKey("full_size_footnotes")] = oldSize }
            assertEquals("legacy size doesn't select placement", kept, upgraded.prefs.first())
        }

        upgraded.update { it.copy(pageFootnotes = false) }
        assertEquals("the notes change, nothing else does", kept.copy(pageFootnotes = false), upgraded.prefs.first())

        // The app started again: a new store reads the same file.
        jobs.removeAt(jobs.lastIndex).cancelAndJoin()
        val restarted = preferences(store(file))
        assertEquals("popup mode after a restart", kept.copy(pageFootnotes = false), restarted.prefs.first())

        restarted.update { it.copy(pageFootnotes = true) }
        assertEquals(kept, restarted.prefs.first())
        jobs.removeAt(jobs.lastIndex).cancelAndJoin()
        assertEquals("page footnotes again after another restart", kept, preferences(store(file)).prefs.first())
    }

    @Test
    fun retiredPslReadsAsSepiaInSettingsProfilesAndUndo() = runBlocking<Unit> {
        val stored = store(file)
        val reader = preferences(stored)
        val faces = setOf(ReaderPrefs().fontFace)
        val catalogKey = stringPreferencesKey("appearance_profiles")
        val undoKey = stringPreferencesKey("appearance_profile_undo")
        reader.update { it.copy(fontSize = 31, nightScheme = ColorScheme.WarmNight) }
        reader.saveAppearanceProfile("Old")
        stored.edit {
            val catalog = JSONObject(checkNotNull(it[catalogKey]))
            val snapshot = catalog.getJSONObject("profiles").getJSONObject("Old")
            for (key in listOf("color_scheme", "day_scheme")) {
                it[stringPreferencesKey(key)] = "Psl"
                snapshot.put(key, "Psl")
            }
            it[catalogKey] = catalog.toString()
            it[undoKey] = JSONObject().put("version", 1).put("snapshot", snapshot).toString()
        }
        jobs.last().cancelAndJoin()
        val reopened = preferences(store(file))
        val expected = ReaderPrefs(fontSize = 31, nightScheme = ColorScheme.WarmNight).withScheme(ColorScheme.Sepia)
        assertEquals(expected, reopened.prefs.first())
        reopened.update { ReaderPrefs() }
        reopened.undoAppearanceProfile(faces)
        assertEquals(expected, reopened.prefs.first())
        reopened.update { ReaderPrefs() }
        reopened.applyAppearanceProfile("Old", faces)
        assertEquals(expected, reopened.prefs.first())
    }

    @Test
    fun anOldProfileRestoresAppearanceWithoutChangingFootnotePlacement() = runBlocking<Unit> {
        val stored = store(file)
        val reader = preferences(stored)
        val faces = setOf(ReaderPrefs().fontFace)
        val catalogKey = stringPreferencesKey("appearance_profiles")
        val profile = "Previous version"
        reader.update { it.copy(fontSize = 31) }
        reader.saveAppearanceProfile(profile)
        val catalog = JSONObject(checkNotNull(stored.data.first()[catalogKey]))
        catalog.getJSONObject("profiles").getJSONObject(profile).apply {
            remove("page_footnotes")
            put("full_size_footnotes", true)
        }
        stored.edit { it[catalogKey] = catalog.toString() }

        val current = ReaderPrefs(fontSize = 22, pageFootnotes = false, userCss = "p { color: inherit; }")
        reader.update { current }
        reader.applyAppearanceProfile(profile, faces)
        assertEquals(current.copy(fontSize = 31), reader.prefs.first())
        reader.update { it.copy(pageFootnotes = true) }
        reader.undoAppearanceProfile(faces)
        assertEquals(current, reader.prefs.first())

        reader.saveAppearanceProfile("Current")
        val snapshot = JSONObject(checkNotNull(stored.data.first()[catalogKey])).getJSONObject("profiles").getJSONObject("Current")
        assertEquals(false, snapshot.getBoolean("page_footnotes"))
        assertFalse(snapshot.has("full_size_footnotes"))
    }

    @Test
    fun theLargestSizeAndOnePageInLandscapeOutliveARestart() = runBlocking<Unit> {
        val defaults = preferences(store(fresh)).prefs.first()
        assertEquals("a fresh install reads at 18 dp", 18, defaults.fontSize)
        assertEquals("with two pages in landscape", true, defaults.twoPagesInLandscape)

        // A reader at 40 dp, the largest size before issue #154, with settings of their own.
        val old = store(file)
        old.edit {
            it[intPreferencesKey("font_size")] = 40
            it[intPreferencesKey("line_spacing")] = 150
            it[stringPreferencesKey("user_css")] = "p { color: #333 }"
        }
        val upgraded = preferences(old)
        val kept = ReaderPrefs(fontSize = 40, lineSpacingPercent = 150, userCss = "p { color: #333 }")
        assertEquals("the size and the rest are read as they were", kept, upgraded.prefs.first())

        upgraded.update { it.copy(fontSize = ReaderPrefs.FONT_SIZES.last, twoPagesInLandscape = false) }
        jobs.removeAt(jobs.lastIndex).cancelAndJoin()
        val restarted = preferences(store(file))
        assertEquals("48 dp and one page after a restart", kept.copy(fontSize = 48, twoPagesInLandscape = false), restarted.prefs.first())

        restarted.update { it.copy(fontSize = 40, twoPagesInLandscape = true) }
        jobs.removeAt(jobs.lastIndex).cancelAndJoin()
        assertEquals("and back, after another", kept, preferences(store(file)).prefs.first())
    }

    @Test
    fun theReadAloudEngineAndItsExternalServerSettingsOutliveARestart() = runBlocking<Unit> {
        val defaults = preferences(store(fresh)).prefs.first()
        assertEquals("a fresh install reads with the device's own speech", ReadAloudEngine.Device, defaults.readAloudEngine)
        assertEquals("with no server address", "", defaults.externalTtsUrl)
        assertEquals("no key", "", defaults.externalTtsKey)
        assertEquals("no voice picked", "", defaults.externalTtsVoice)
        assertEquals("and no detection cached", "", defaults.externalTtsDetected)

        val detected = """{"base":"https://tts.local","path":"/v1/audio/speech","model":"tts-1","voice":"alloy","kind":"raw","field":"","voices":["alloy","nova"]}"""
        preferences(store(file)).update {
            it.copy(
                readAloudEngine = ReadAloudEngine.External,
                externalTtsUrl = "http://tts.local:8000",
                externalTtsKey = "sk-test",
                externalTtsVoice = "nova",
                externalTtsDetected = detected,
            )
        }
        jobs.removeAt(jobs.lastIndex).cancelAndJoin()
        val restarted = preferences(store(file)).prefs.first()
        assertEquals(ReadAloudEngine.External, restarted.readAloudEngine)
        assertEquals("http://tts.local:8000", restarted.externalTtsUrl)
        assertEquals("sk-test", restarted.externalTtsKey)
        assertEquals("nova", restarted.externalTtsVoice)
        assertEquals(detected, restarted.externalTtsDetected)
    }
}
