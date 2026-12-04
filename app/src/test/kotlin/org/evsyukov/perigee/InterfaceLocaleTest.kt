package org.evsyukov.perigee

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class InterfaceLocaleTest {
    @Test
    fun simplifiedChineseResourcesResolveInChinaAndSingapore() {
        for (tag in listOf("zh-Hans", "zh-CN", "zh-SG")) {
            val resources = resourcesFor(tag)
            assertEquals(tag, "书库", resources.getString(R.string.library_title))
            assertEquals(tag, "阅读设置", resources.getString(R.string.settings_title))
            assertEquals(tag, "第 2 页，共 10 页", resources.getString(R.string.page_description, 2, 10))
            assertEquals(tag, "您在另一台设备上读到了本书的 25%。要跳转过去吗？", resources.getString(R.string.offer_text_unnamed, 25))
            for (count in listOf(0, 1, 2)) {
                assertEquals(tag, "$count 本书", resources.getQuantityString(R.plurals.books_count, count, count))
            }
        }
    }

    @Test
    fun traditionalChineseFallsBackWithoutChangingEnglishOrRussian() {
        assertEquals("Library", resourcesFor("zh-TW").getString(R.string.library_title))
        assertEquals("Library", resourcesFor("en").getString(R.string.library_title))
        assertEquals("Библиотека", resourcesFor("ru").getString(R.string.library_title))
    }

    @Test
    fun newTranslationsResolveForTheirTargetMarkets() {
        val expected = mapOf(
            "hi-IN" to listOf("पुस्तकालय", "पृष्ठ 2 / 10", "1 किताब", "2 किताबें"),
            "pt-BR" to listOf("Biblioteca", "Página 2 de 10", "1 livro", "2 livros"),
            "id-ID" to listOf("Perpustakaan", "Halaman 2 dari 10", "1 buku", "2 buku"),
            "es-MX" to listOf("Biblioteca", "Página 2 de 10", "1 libro", "2 libros"),
            "es-419" to listOf("Biblioteca", "Página 2 de 10", "1 libro", "2 libros"),
        )
        for ((tag, text) in expected) {
            val resources = resourcesFor(tag)
            assertEquals(tag, text, listOf(
                resources.getString(R.string.library_title),
                resources.getString(R.string.page_description, 2, 10),
                resources.getQuantityString(R.plurals.books_count, 1, 1),
                resources.getQuantityString(R.plurals.books_count, 2, 2),
            ))
        }
    }

    @Test
    fun indonesianReadingStatusMatchesTheLibraryAndProfile() {
        val resources = resourcesFor("id-ID")
        for (label in listOf(R.string.shelf_reading, R.string.server_status_reading, R.string.server_profile_in_progress)) {
            assertEquals("Sedang dibaca", resources.getString(label))
        }
    }

    private fun resourcesFor(tag: String): android.content.res.Resources {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val configuration = Configuration(context.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags(tag))
        }
        return context.createConfigurationContext(configuration).resources
    }
}
