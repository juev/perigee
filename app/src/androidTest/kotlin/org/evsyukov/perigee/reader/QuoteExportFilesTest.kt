package org.evsyukov.perigee.reader

import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QuoteExportFilesTest {
    @Test
    fun shareGrantsReadAccessToTheSameMarkdownTheDocumentWriterUses() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val markdown = "# Example\n\n> Цитата\n"
        val intent = shareQuoteExport(context, "Example.md", markdown)
        val uri = checkNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals("text/markdown", intent.type)
        assertEquals("${context.packageName}.quote-files", uri.authority)
        assertEquals("Example.md", uri.lastPathSegment)
        assertEquals(uri, intent.clipData?.getItemAt(0)?.uri)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        try {
            assertEquals(markdown, context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() })
            writeQuoteExport(context, uri, "# Shorter\n")
            assertEquals("# Shorter\n", context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() })
        } finally {
            context.contentResolver.delete(uri, null, null)
        }
    }
}
