package org.evsyukov.perigee.reader

import android.content.Context
import android.content.res.AssetManager
import android.net.Uri
import android.webkit.ClientCertRequest
import android.webkit.HttpAuthHandler
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import org.evsyukov.perigee.BuildConfig

/** Origin and entry page the trial WebView loads. Nothing else is a network origin. */
internal const val TRIAL_ORIGIN = "https://trial.invalid"
internal const val TRIAL_INDEX_URL = "$TRIAL_ORIGIN/index.html"

/** Largest bundled trial asset served from app/src/foliate/assets. */
internal const val MAX_TRIAL_ASSET_BYTES = 8L * 1024 * 1024

/** Largest mapped font file served at `/fonts/<key>`. */
internal const val MAX_TRIAL_FONT_BYTES = 32L * 1024 * 1024

/**
 * Creates the restricted offline WebView for the foliate-js trial.
 *
 * The returned view starts loading [TRIAL_INDEX_URL] synchronously. It has no JavaScript bridge,
 * no file or content access, no network loads: only bundled trial assets, the validated book at
 * `/book.epub` and the files mapped by [fonts] at `/fonts/<key>` are served, all through a request
 * interceptor on [TRIAL_ORIGIN]. Top-level navigation is blocked; foliate-js's sandboxed `blob:`
 * subframes are allowed to load.
 *
 * Full validation runs on the IO dispatcher and again on the request thread before serving bytes.
 * @throws IllegalStateException when this is not a foliate trial build.
 */
fun trialWebView(context: Context, file: File, fonts: Map<String, File>): WebView {
    check(BuildConfig.FOLIATE_TRIAL) { "Foliate trial is not enabled in this build" }
    return buildTrialWebView(context, file, fonts, assets = { path ->
        try {
            context.assets.open(path, AssetManager.ACCESS_STREAMING)
        } catch (_: IOException) {
            null
        }
    })
}

/** Testable factory: the same view with an asset source supplied by the caller. */
internal fun buildTrialWebView(
    context: Context,
    file: File,
    fonts: Map<String, File>,
    assets: (String) -> InputStream?,
    maxAssetBytes: Long = MAX_TRIAL_ASSET_BYTES,
    maxFontBytes: Long = MAX_TRIAL_FONT_BYTES,
): WebView {
    if (!file.isFile) throw InvalidEpubException("Missing book")
    val server = TrialAssetServer(file, fonts, assets, maxAssetBytes, maxFontBytes)
    val web = WebView(context)
    applyTrialSettings(web.settings)
    web.webViewClient = TrialWebViewClient(server)
    web.webChromeClient = object : WebChromeClient() {
        override fun onJsAlert(view: WebView?, url: String?, message: String?, result: android.webkit.JsResult?): Boolean {
            result?.confirm()
            return true
        }

        override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: android.webkit.JsResult?): Boolean {
            result?.cancel()
            return true
        }

        override fun onJsPrompt(
            view: WebView?, url: String?, message: String?, defaultValue: String?, result: android.webkit.JsPromptResult?,
        ): Boolean {
            result?.cancel()
            return true
        }

        override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message?): Boolean = false

        override fun onPermissionRequest(request: PermissionRequest?) {
            request?.deny()
        }
    }
    web.setDownloadListener { _, _, _, _, _ -> }
    web.loadUrl(TRIAL_INDEX_URL)
    return web
}

@Suppress("DEPRECATION")
private fun applyTrialSettings(settings: WebSettings) {
    // foliate-js and its ES modules need JavaScript; book documents are sandboxed by paginator.js
    // and by the CSP on index.html. The page has no bridge to the app.
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    settings.databaseEnabled = false
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    settings.setAllowFileAccessFromFileURLs(false)
    settings.setAllowUniversalAccessFromFileURLs(false)
    settings.blockNetworkLoads = true
    settings.blockNetworkImage = false
    settings.javaScriptCanOpenWindowsAutomatically = false
    settings.setSupportMultipleWindows(false)
    settings.setGeolocationEnabled(false)
    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
    settings.mediaPlaybackRequiresUserGesture = true
    settings.loadsImagesAutomatically = true
    settings.cacheMode = WebSettings.LOAD_NO_CACHE
}

/** The request gate for the trial origin. Every request is answered here; nothing reaches the network. */
internal class TrialAssetServer(
    private val archive: File,
    fonts: Map<String, File>,
    private val assets: (String) -> InputStream?,
    private val maxAssetBytes: Long = MAX_TRIAL_ASSET_BYTES,
    private val maxFontBytes: Long = MAX_TRIAL_FONT_BYTES,
) {
    private val fonts: Map<String, File> = fonts
    private val nonce: String = newNonce()

    internal fun responseFor(url: String?, method: String?): WebResourceResponse {
        if (url == null) return forbidden()
        val uri = try {
            Uri.parse(url)
        } catch (_: RuntimeException) {
            null
        } ?: return forbidden()
        if (!isTrialOrigin(uri)) return forbidden()
        if (uri.query != null || uri.fragment != null) return forbidden()
        val path = uri.encodedPath ?: return forbidden()
        if (path.isEmpty() || !path.startsWith('/') || path.contains('\\') ||
            path.any { it.code < 0x20 || it.code == 0x7f }
        ) return forbidden()

        return when {
            path == "/index.html" -> {
                if (!allowsRead(method)) return methodNotAllowed()
                serveIndex()
            }
            path == "/book.epub" -> {
                if (!allowsRead(method)) return methodNotAllowed()
                serveBook()
            }
            path.startsWith("/fonts/") -> {
                if (!allowsRead(method)) return methodNotAllowed()
                serveFont(path.removePrefix("/fonts/"))
            }
            JS_ASSET.matches(path.removePrefix("/")) -> {
                if (!allowsRead(method)) return methodNotAllowed()
                serveAsset(path.removePrefix("/"), "text/javascript")
            }
            else -> notFound()
        }
    }

    internal fun denied(): WebResourceResponse = forbidden()

    private fun isTrialOrigin(uri: Uri): Boolean {
        if (uri.scheme?.equals("https", ignoreCase = true) != true) return false
        if (uri.host?.equals("trial.invalid", ignoreCase = true) != true) return false
        if (uri.port != -1 && uri.port != 443) return false
        if (uri.userInfo != null) return false
        if (uri.encodedAuthority?.contains('@') == true) return false
        return true
    }

    private fun allowsRead(method: String?): Boolean =
        method == null || method.equals("GET", ignoreCase = true) || method.equals("HEAD", ignoreCase = true)

    private fun serveIndex(): WebResourceResponse {
        val bytes = try {
            loadAsset("index.html")
        } catch (_: TooLarge) {
            return tooLarge()
        }
        if (bytes == null) return notFound()
        val html = String(bytes, Charsets.UTF_8)
        val marked = injectNonce(html, nonce)
        val response = marked.toByteArray(Charsets.UTF_8)
        val headers = commonHeaders() + mapOf(
            "Content-Security-Policy" to CSP_PREFIX + nonce + CSP_SUFFIX,
        )
        return WebResourceResponse(
            "text/html", "utf-8", 200, "OK", headers, ByteArrayInputStream(response),
        )
    }

    private fun serveAsset(path: String, mime: String): WebResourceResponse {
        val bytes = try {
            loadAsset(path)
        } catch (_: TooLarge) {
            return tooLarge()
        }
        if (bytes == null) return notFound()
        return WebResourceResponse(mime, "utf-8", 200, "OK", commonHeaders(), ByteArrayInputStream(bytes))
    }

    private fun serveBook(): WebResourceResponse {
        if (!archive.isFile) return forbidden()
        try {
            TrialArchive.validate(archive)
        } catch (_: IOException) {
            return forbidden()
        } catch (_: IllegalArgumentException) {
            return forbidden()
        }
        val length = archive.length()
        if (length <= 0 || length > TrialArchive.MAX_ARCHIVE_BYTES) return forbidden()
        val input = try {
            BoundedFileInputStream(FileInputStream(archive), length)
        } catch (_: IOException) {
            return forbidden()
        }
        return WebResourceResponse(
            "application/epub+zip", null, 200, "OK", commonHeaders(), input,
        )
    }

    private fun serveFont(rawKey: String): WebResourceResponse {
        if (rawKey.isEmpty() || rawKey.length > 512 || rawKey.contains('/') || rawKey.contains('\\') ||
            rawKey.any { it.code < 0x20 || it.code == 0x7f }
        ) return notFound()
        val key = try {
            Uri.decode(rawKey)
        } catch (_: RuntimeException) {
            return forbidden()
        } ?: return forbidden()
        if (key.isEmpty() || key == "." || key == ".." || key.length > 512 ||
            key.contains('/') || key.contains('\\') || key.any { it.code < 0x20 || it.code == 0x7f }
        ) return forbidden()
        val file = fonts[key] ?: return notFound()
        if (!file.isFile) return notFound()
        val length = file.length()
        if (length <= 0 || length > maxFontBytes) return tooLarge()
        val input = try {
            BoundedFileInputStream(FileInputStream(file), length)
        } catch (_: IOException) {
            return notFound()
        }
        return WebResourceResponse(
            fontMime(file.name), null, 200, "OK", commonHeaders(), input,
        )
    }

    private fun loadAsset(path: String): ByteArray? {
        val input = try {
            assets(path)
        } catch (_: IOException) {
            null
        } ?: return null
        return try {
            input.use { readBounded(it, maxAssetBytes) }
        } catch (e: TooLarge) {
            throw e
        } catch (_: IOException) {
            null
        }
    }

    private fun readBounded(input: InputStream, limit: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > limit) throw TooLarge()
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private fun fontMime(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
        "ttf" -> "font/ttf"
        "otf" -> "font/otf"
        "woff" -> "font/woff"
        "woff2" -> "font/woff2"
        "ttc" -> "font/collection"
        else -> "application/octet-stream"
    }

    private fun commonHeaders(): Map<String, String> = mapOf(
        "X-Content-Type-Options" to "nosniff",
        "Cache-Control" to "no-store",
    )

    private fun forbidden(): WebResourceResponse = textResponse(403, "Forbidden")

    private fun notFound(): WebResourceResponse = textResponse(404, "Not Found")

    private fun methodNotAllowed(): WebResourceResponse = textResponse(405, "Method Not Allowed")

    private fun tooLarge(): WebResourceResponse = textResponse(413, "Payload Too Large")

    private fun textResponse(status: Int, reason: String): WebResourceResponse =
        WebResourceResponse(
            "text/plain", "utf-8", status, reason, commonHeaders(),
            ByteArrayInputStream(ByteArray(0)),
        )

    private class TooLarge : IOException()

    private class BoundedFileInputStream(file: FileInputStream, private var remaining: Long) : FilterInputStream(file) {
        override fun read(): Int {
            if (remaining <= 0) return -1
            val value = super.read()
            if (value >= 0) remaining--
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (remaining <= 0) return -1
            val limit = minOf(length.toLong(), remaining).toInt()
            val read = super.read(buffer, offset, limit)
            if (read > 0) remaining -= read
            return read
        }
    }

    private companion object {
        val JS_ASSET = Regex("^(?:vendor/)*[A-Za-z0-9][A-Za-z0-9._-]*\\.js$")

        const val CSP_PREFIX =
            "default-src 'none'; " +
                "script-src 'nonce-"
        const val CSP_SUFFIX =
            "' 'unsafe-eval' https://trial.invalid; " +
                "style-src 'self' 'unsafe-inline' blob: data:; " +
                "img-src 'self' data: blob:; " +
                "font-src 'self' data: blob:; " +
                "media-src 'self' data: blob:; " +
                "connect-src 'self'; " +
                "frame-src blob:; child-src blob:; " +
                "worker-src 'none'; object-src 'none'; " +
                "base-uri 'none'; form-action 'none'; frame-ancestors 'none'"

        val NONCE_ATTRIBUTE = Regex("(?i)\\snonce\\s*=\\s*(?:\"[^\"]*\"|'[^']*'|[^\\s>]+)")

        fun newNonce(): String {
            val bytes = ByteArray(18)
            SecureRandom().nextBytes(bytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }

        /** Adds the CSP nonce to index.html's script tags without touching script bodies. */
        fun injectNonce(html: String, nonce: String): String {
            val out = StringBuilder(html.length + 96)
            var i = 0
            while (i < html.length) {
                if (html.regionMatches(i, "<script", 0, 7, ignoreCase = true)) {
                    val after = if (i + 7 < html.length) html[i + 7] else ' '
                    if (after.isWhitespace() || after == '>' || after == '/') {
                        val close = html.indexOf('>', i + 7)
                        if (close < 0) {
                            out.append(html, i, html.length)
                            break
                        }
                        var tag = html.substring(i, close).replace(NONCE_ATTRIBUTE, "")
                        if (tag.trimEnd().endsWith("/")) {
                            val slash = tag.lastIndexOf('/')
                            tag = tag.substring(0, slash).trimEnd() + " nonce=\"$nonce\"/>"
                        } else {
                            tag = tag.trimEnd() + " nonce=\"$nonce\""
                        }
                        out.append(tag).append('>')
                        i = close + 1
                        val end = html.indexOf("</script", i, ignoreCase = true)
                        if (end < 0) {
                            out.append(html, i, html.length)
                            break
                        }
                        out.append(html, i, end)
                        i = end
                        continue
                    }
                }
                out.append(html[i])
                i++
            }
            return out.toString()
        }
    }
}

/** Blocks navigation away from the trial page and denies credentials, certificates and bridges. */
internal class TrialWebViewClient(private val server: TrialAssetServer) : WebViewClient() {
    override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
        if (request == null) return server.denied()
        val uri = request.url
        // foliate-js renders each chapter in a sandboxed blob iframe. Let WebView resolve that
        // in-memory URL itself; no other scheme or host avoids the request gate.
        if (uri?.scheme?.equals("blob", ignoreCase = true) == true && !request.isForMainFrame) return null
        return server.responseFor(uri?.toString(), request.method)
    }

    @Deprecated("Deprecated in Java")
    override fun shouldInterceptRequest(view: WebView?, url: String?): WebResourceResponse? {
        if (url?.startsWith("blob:", ignoreCase = true) == true) return null
        return server.responseFor(url, "GET")
    }

    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
        if (request == null) return true
        val uri = request.url
        // A blob subframe belongs to the book; every main-frame navigation and every other
        // subframe is blocked before it can leave the trial page.
        return request.isForMainFrame || uri?.scheme?.equals("blob", ignoreCase = true) != true
    }

    @Deprecated("Deprecated in Java")
    override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean = true

    override fun onReceivedHttpAuthRequest(view: WebView?, handler: HttpAuthHandler?, host: String?, realm: String?) {
        handler?.cancel()
    }

    override fun onReceivedClientCertRequest(view: WebView?, request: ClientCertRequest?) {
        request?.cancel()
    }

    override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: android.net.http.SslError?) {
        handler?.cancel()
    }
}
