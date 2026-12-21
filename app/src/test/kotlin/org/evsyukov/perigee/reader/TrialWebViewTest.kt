package org.evsyukov.perigee.reader

import android.app.Application
import android.net.Uri
import android.webkit.WebResourceRequest
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import org.evsyukov.perigee.BuildConfig
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowWebView
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class TrialWebViewTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context: Application = ApplicationProvider.getApplicationContext()

    private val index =
        "<!doctype html><html><body><script>window.x = '<script>';</script>" +
            "<script type=\"module\" src=\"/reader.js\"></script></body></html>"
    private val assets = mapOf(
        "index.html" to index.toByteArray(),
        "reader.js" to "export const trial = {};".toByteArray(),
        "vendor/view.js" to "export const view = {};".toByteArray(),
        "vendor/vendor/zip.js" to "export const zip = {};".toByteArray(),
    )

    private fun source(): (String) -> InputStream? = { path ->
        assets[path]?.let(::ByteArrayInputStream)
    }

    private fun book(name: String = "book.epub"): File = TestBook.epub(File(folder.root, name), "Trial")

    private fun font(name: String, bytes: ByteArray = ByteArray(16) { it.toByte() }): File =
        File(folder.root, name).apply { writeBytes(bytes) }

    private fun request(url: String, main: Boolean = false, method: String = "GET"): WebResourceRequest =
        object : WebResourceRequest {
            override fun getUrl(): Uri = Uri.parse(url)
            override fun isForMainFrame(): Boolean = main
            override fun isRedirect(): Boolean = false
            override fun hasGesture(): Boolean = false
            override fun getMethod(): String = method
            override fun getRequestHeaders(): MutableMap<String, String> = mutableMapOf()
        }

    private fun status(response: android.webkit.WebResourceResponse): Int = response.statusCode

    private fun body(response: android.webkit.WebResourceResponse): ByteArray =
        response.data?.use { it.readBytes() } ?: ByteArray(0)

    @Test
    fun indexIsServedWithNonceAndRestrictivePolicy() {
        val server = TrialAssetServer(book(), emptyMap(), source())
        val response = server.responseFor(TRIAL_INDEX_URL, "GET")
        assertEquals(200, status(response))
        assertEquals("text/html", response.mimeType)
        val html = body(response).decodeToString()
        val csp = response.responseHeaders?.get("Content-Security-Policy") ?: error("missing CSP")
        val scriptDirective = csp.substringAfter("script-src").substringBefore(';')
        assertFalse(scriptDirective.contains("unsafe-inline"))
        assertTrue(scriptDirective.contains("https://trial.invalid"))
        val nonce = Regex("'nonce-([^']+)'").find(scriptDirective)?.groupValues?.get(1) ?: error("missing nonce")
        assertEquals(2, Regex("nonce=\"$nonce\"").findAll(html).count())
        assertTrue(html.contains("window.x = '<script>';"))
        assertTrue(response.responseHeaders?.get("X-Content-Type-Options") == "nosniff")
    }

    @Test
    fun moduleAssetsAndVendorModulesAreServedFromBundledAssets() {
        val server = TrialAssetServer(book(), emptyMap(), source())
        val module = server.responseFor("$TRIAL_ORIGIN/reader.js", "GET")
        assertEquals(200, status(module))
        assertEquals("text/javascript", module.mimeType)
        assertTrue(body(module).decodeToString().contains("export const trial"))
        val view = server.responseFor("$TRIAL_ORIGIN/vendor/view.js", "GET")
        assertEquals(200, status(view))
        assertEquals("text/javascript", view.mimeType)
        val vendor = server.responseFor("$TRIAL_ORIGIN/vendor/vendor/zip.js", "GET")
        assertEquals(200, status(vendor))
        assertEquals("text/javascript", vendor.mimeType)
        assertEquals(404, status(server.responseFor("$TRIAL_ORIGIN/trial.css", "GET")))
        assertEquals(404, status(server.responseFor("$TRIAL_ORIGIN/vendor/../index.html", "GET")))
        assertEquals(404, status(server.responseFor("$TRIAL_ORIGIN/vendor/other/zip.js", "GET")))
    }

    @Test
    fun bookEpubServesTheValidatedBytes() {
        val file = book()
        val expected = file.readBytes()
        val server = TrialAssetServer(file, emptyMap(), source())
        val response = server.responseFor("$TRIAL_ORIGIN/book.epub", "GET")
        assertEquals(200, status(response))
        assertEquals("application/epub+zip", response.mimeType)
        assertArrayEquals(expected, body(response))
    }

    @Test
    fun invalidOrChangedBookIsDenied() {
        val invalid = File(folder.root, "broken.epub").apply { writeBytes("invalid".toByteArray()) }
        val server = TrialAssetServer(invalid, emptyMap(), source())
        val denied = server.responseFor("$TRIAL_ORIGIN/book.epub", "GET")
        assertTrue(status(denied) >= 400)
        assertTrue(body(denied).isEmpty())

        val file = book("changed.epub")
        val live = TrialAssetServer(file, emptyMap(), source())
        assertEquals(200, status(live.responseFor("$TRIAL_ORIGIN/book.epub", "GET")))
        file.writeBytes("no longer an epub".toByteArray())
        assertTrue(status(live.responseFor("$TRIAL_ORIGIN/book.epub", "GET")) >= 400)
    }

    @Test
    fun onlyMappedFontsAreServedWithinTheSizeBound() {
        val ttf = font("Latin.ttf", ByteArray(32) { 1 })
        val odt = font("Space Font.otf", ByteArray(24) { 2 })
        val fonts = mapOf("f-abcdef.ttf" to ttf, "space key.otf" to odt)
        val server = TrialAssetServer(book(), fonts, source())

        val first = server.responseFor("$TRIAL_ORIGIN/fonts/f-abcdef.ttf", "GET")
        assertEquals(200, status(first))
        assertEquals("font/ttf", first.mimeType)
        assertArrayEquals(ttf.readBytes(), body(first))

        val encoded = server.responseFor("$TRIAL_ORIGIN/fonts/space%20key.otf", "GET")
        assertEquals(200, status(encoded))
        assertEquals("font/otf", encoded.mimeType)
        assertArrayEquals(odt.readBytes(), body(encoded))

        assertTrue(status(server.responseFor("$TRIAL_ORIGIN/fonts/unmapped.ttf", "GET")) >= 400)
        assertTrue(status(server.responseFor("$TRIAL_ORIGIN/fonts/f-abcdef.ttf/extra", "GET")) >= 400)
        assertTrue(status(server.responseFor("$TRIAL_ORIGIN/fonts/..%2fsecret", "GET")) >= 400)
        assertTrue(status(server.responseFor("$TRIAL_ORIGIN/fonts/", "GET")) >= 400)

        val bounded = TrialAssetServer(book(), fonts, source(), maxFontBytes = 20)
        assertEquals(413, status(bounded.responseFor("$TRIAL_ORIGIN/fonts/f-abcdef.ttf", "GET")))
        assertTrue(body(bounded.responseFor("$TRIAL_ORIGIN/fonts/f-abcdef.ttf", "GET")).isEmpty())
    }

    @Test
    fun allOtherPathsAndNetworkOriginsAreDenied() {
        val server = TrialAssetServer(book(), emptyMap(), source())
        val denied = listOf(
            "https://evil.invalid/index.html",
            "http://trial.invalid/index.html",
            "https://trial.invalid:444/index.html",
            "https://user@trial.invalid/index.html",
            "https://trial.invalid/secret.txt",
            "https://trial.invalid/index.html?x=1",
            "https://trial.invalid/index.html#fragment",
            "file:///etc/passwd",
            "content://books/1",
            "javascript:alert(1)",
            "data:text/html,<script>alert(1)</script>",
            "https://trial.invalid/../etc/passwd",
            "https://trial.invalid//index.html",
            "https://trial.invalid/%2e%2e/index.html",
            "https://trial.invalid/index.html/",
            "https://trial.invalid/vendor/x/../../index.html",
        )
        for (url in denied) {
            val response = server.responseFor(url, "GET")
            assertTrue("$url should be denied", status(response) >= 400)
            assertTrue("$url should have no body", body(response).isEmpty())
        }
        assertEquals(405, status(server.responseFor(TRIAL_INDEX_URL, "POST")))
        assertEquals(405, status(server.responseFor("$TRIAL_ORIGIN/book.epub", "DELETE")))
        assertEquals(404, status(server.responseFor("$TRIAL_ORIGIN/book.epub.exe", "GET")))
    }

    @Test
    fun factoryLoadsIndexSynchronouslyWithRestrictedSettingsAndNoBridge() {
        val file = book()
        val web = buildTrialWebView(context, file, mapOf("f-1.ttf" to font("f-1.ttf")), source())
        val shadow = shadowOf(web)
        assertEquals(TRIAL_INDEX_URL, shadow.lastLoadedUrl)
        assertNotNull(shadow.webViewClient)

        val settings = web.settings
        assertTrue(settings.javaScriptEnabled)
        assertTrue(settings.domStorageEnabled)
        assertFalse(settings.databaseEnabled)
        assertFalse(settings.allowFileAccess)
        assertFalse(settings.allowContentAccess)
        assertFalse(settings.allowFileAccessFromFileURLs)
        assertFalse(settings.allowUniversalAccessFromFileURLs)
        assertTrue(settings.blockNetworkLoads)
        assertFalse(settings.javaScriptCanOpenWindowsAutomatically)
        assertFalse(settings.supportMultipleWindows())
        assertEquals(android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW, settings.mixedContentMode)
        assertEquals(android.webkit.WebSettings.LOAD_NO_CACHE, settings.cacheMode)
        assertTrue(settings.mediaPlaybackRequiresUserGesture)

        val field = ShadowWebView::class.java.getDeclaredField("javascriptInterfaces")
        field.isAccessible = true
        assertTrue((field.get(shadow) as Map<*, *>).isEmpty())
        assertNull(shadow.getJavascriptInterface("trial"))
    }

    @Test
    fun clientDeniesNavigationExceptBlobSubframesAndGatesRequests() {
        val file = book()
        val expected = file.readBytes()
        val web = buildTrialWebView(context, file, emptyMap(), source())
        val client = shadowOf(web).webViewClient

        assertTrue(client.shouldOverrideUrlLoading(web, request(TRIAL_INDEX_URL, main = true)))
        assertTrue(client.shouldOverrideUrlLoading(web, request("https://evil.invalid/", main = true)))
        assertTrue(client.shouldOverrideUrlLoading(web, request("https://trial.invalid/book.epub", main = true)))
        assertTrue(client.shouldOverrideUrlLoading(web, request("blob:https://trial.invalid/id", main = true)))
        assertTrue(client.shouldOverrideUrlLoading(web, request("https://trial.invalid/reader.js", main = false)))
        assertFalse(client.shouldOverrideUrlLoading(web, request("blob:https://trial.invalid/id", main = false)))

        val intercepted = client.shouldInterceptRequest(web, request("$TRIAL_ORIGIN/book.epub", method = "GET"))
        assertNotNull(intercepted)
        val bookResponse = intercepted!!
        assertEquals(200, status(bookResponse))
        assertArrayEquals(expected, body(bookResponse))

        val blob = client.shouldInterceptRequest(web, request("blob:https://trial.invalid/id", main = false))
        assertNull(blob)

        val denied = client.shouldInterceptRequest(web, request("https://evil.invalid/book.epub", method = "GET"))
        assertNotNull(denied)
        val deniedResponse = denied!!
        assertTrue(status(deniedResponse) >= 400)
        assertTrue(body(deniedResponse).isEmpty())

        val legacy = client.shouldInterceptRequest(web, "https://evil.invalid/")
        assertNotNull(legacy)
        assertTrue(status(legacy!!) >= 400)
        assertNull(client.shouldInterceptRequest(web, "blob:https://trial.invalid/id"))
    }

    @Test
    fun publicFactoryIsOnlyAvailableInTheTrialBuild() {
        val file = book()
        if (BuildConfig.FOLIATE_TRIAL) {
            assertThrows(InvalidEpubException::class.java) {
                trialWebView(context, File(folder.root, "missing.epub"), emptyMap())
            }
        } else {
            assertThrows(IllegalStateException::class.java) {
                trialWebView(context, file, emptyMap())
            }
        }
    }
}
