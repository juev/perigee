package org.evsyukov.perigee.verticalprobe

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.FragmentContainerView
import androidx.fragment.app.commitNow
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.readium.r2.navigator.epub.EpubNavigatorFactory
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.navigator.epub.EpubPreferences
import org.readium.r2.navigator.util.DirectionalNavigationAdapter
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.search.search
import org.readium.r2.shared.util.asset.AssetRetriever
import org.readium.r2.shared.util.getOrElse
import org.readium.r2.shared.util.http.DefaultHttpClient
import org.readium.r2.shared.util.toAbsoluteUrl
import org.readium.r2.shared.util.use
import org.readium.r2.streamer.PublicationOpener
import org.readium.r2.streamer.parser.epub.EpubParser

@OptIn(ExperimentalReadiumApi::class)
class ProbeActivity : AppCompatActivity() {
    private val store by lazy { getSharedPreferences("probe", MODE_PRIVATE) }
    private val http = DefaultHttpClient()
    private val retriever by lazy { AssetRetriever(contentResolver, http) }
    private val opener by lazy { PublicationOpener(EpubParser(http)) }
    private lateinit var container: FragmentContainerView
    private lateinit var status: TextView
    private var publication: Publication? = null
    private var navigator: EpubNavigatorFragment? = null
    private var currentUri: Uri? = null
    private var large = false
    private var forceVertical = false
    private var opening = false
    private val pick = registerForActivityResult(OpenDocument()) { uri ->
        if (uri != null) {
            val granted = runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }.isSuccess
            if (granted) open(uri) else show("Could not retain read access to this EPUB")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Reopen the document from its URI and locator instead of restoring a fragment without its publication.
        super.onCreate(null)
        container = FragmentContainerView(this).apply { id = View.generateViewId() }
        status = TextView(this).apply { text = "Use the public #260 EPUB fixtures" }
        val controls = LinearLayout(this)
        fun button(title: String, action: () -> Unit) {
            controls.addView(Button(this).apply { text = title; setOnClickListener { action() } })
        }
        button("Open EPUB") { if (!opening) pick.launch(arrayOf("application/epub+zip")) }
        button("Previous") { navigator?.goBackward(animated = false) }
        button("Next") { navigator?.goForward(animated = false) }
        button("Find") { search() }
        button("Text size") {
            large = !large
            applyPreferences()
        }
        button("Force vertical / Auto") {
            forceVertical = !forceVertical
            applyPreferences()
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(HorizontalScrollView(this@ProbeActivity).apply { addView(controls) })
            addView(status)
            addView(container, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        store.getString("book", null)?.let { open(Uri.parse(it)) }
    }

    private fun open(uri: Uri) {
        if (opening) return
        opening = true
        val url = uri.takeIf { it.scheme == "content" }?.toAbsoluteUrl()
        if (url == null) {
            opening = false
            show("Use the Android file picker to open a local EPUB")
            return
        }
        status.text = "Opening EPUB…"
        lifecycleScope.launch {
            try {
                val asset = retriever.retrieve(url).getOrElse { show("Could not read the EPUB"); return@launch }
                val book = opener.open(asset, allowUserInteraction = false).getOrElse {
                    asset.close()
                    show("Readium did not open this EPUB")
                    return@launch
                }
                val oldUri = currentUri ?: store.getString("book", null)?.let(Uri::parse)
                val initial = if (currentUri == uri) navigator?.currentLocator?.value else if (oldUri == uri) {
                    store.getString("locator", null)?.let { runCatching { Locator.fromJSON(JSONObject(it)) }.getOrNull() }
                } else null
                val manager = supportFragmentManager
                if (manager.isStateSaved) {
                    book.close()
                    show("Open the EPUB again with the app in the foreground")
                    return@launch
                }
                manager.fragmentFactory = EpubNavigatorFactory(book).createFragmentFactory(initialLocator = initial)
                val oldReader = navigator
                manager.commitNow {
                    oldReader?.let(::remove)
                    add(container.id, EpubNavigatorFragment::class.java, Bundle(), "navigator")
                }
                publication?.close()
                publication = book
                currentUri = uri
                large = false
                forceVertical = false
                val reader = manager.findFragmentByTag("navigator") as EpubNavigatorFragment
                navigator = reader
                reader.addInputListener(DirectionalNavigationAdapter(reader))
                store.edit().putString("book", uri.toString()).putString("locator", initial?.toJSON()?.toString()).apply()
                if (oldUri != null && oldUri != uri) runCatching {
                    contentResolver.releasePersistableUriPermission(oldUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                status.text = book.metadata.title ?: "EPUB open"
            } finally {
                opening = false
                status.text = publication?.metadata?.title ?: "Use the public #260 EPUB fixtures"
            }
        }
    }

    private fun applyPreferences() {
        navigator?.submitPreferences(EpubPreferences(fontSize = if (large) 1.5 else null, verticalText = true.takeIf { forceVertical }))
        publication?.let { status.text = "${it.metadata.title.orEmpty()} · ${if (forceVertical) "forced vertical" else "auto"}" }
    }

    private fun search() {
        val book = publication ?: return
        val reader = navigator ?: return
        val input = EditText(this).apply { isSingleLine = true }
        AlertDialog.Builder(this).setTitle("Find first match").setView(input).setNegativeButton("Cancel", null)
            .setPositiveButton("Find") { _, _ ->
                val term = input.text.toString().trim()
                if (term.isNotEmpty()) lifecycleScope.launch {
                    val matches = book.search(term) ?: return@launch show("Search unavailable")
                    matches.use {
                        val hit = it.next().getOrElse { return@launch show("Search failed") }?.locators?.firstOrNull()
                        if (reader !== navigator) return@launch
                        if (hit == null) show("No match") else if (!reader.go(hit)) show("Could not jump to match")
                    }
                }
            }.show()
    }

    private fun show(message: String) {
        if (!isFinishing && !isDestroyed) AlertDialog.Builder(this).setMessage(message).setPositiveButton("OK", null).show()
    }

    override fun onPause() {
        navigator?.currentLocator?.value?.let { store.edit().putString("locator", it.toJSON().toString()).apply() }
        super.onPause()
    }

    override fun onDestroy() {
        super.onDestroy()
        publication?.close()
    }
}
