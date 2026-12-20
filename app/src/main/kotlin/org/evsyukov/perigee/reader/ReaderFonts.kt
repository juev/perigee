package org.evsyukov.perigee.reader

import android.content.Context
import android.content.Intent
import android.icu.text.UnicodeSet
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.evsyukov.perigee.BuildConfig
import org.evsyukov.perigee.engine.Engine

internal data class CatalogFont(val size: Long, val sha256: String, val url: URI) {
    val filename: String get() = "$sha256.ttf"
}

internal fun readFontCatalog(lines: Sequence<String>): Map<String, List<CatalogFont>> = lines
    .filter { it.isNotBlank() }
    .map { line ->
        val (family, size, hash, link) = line.split('\t', limit = 4)
        val url = URI(link)
        require(size.toLong() in 1..64L * 1024 * 1024 && hash.matches(Regex("[0-9a-f]{64}")) && url.scheme == "https")
        family to CatalogFont(size.toLong(), hash, url)
    }.groupBy({ it.first }, { it.second })

internal data class FontChoices(
    val available: List<String>,
    val downloadable: Set<String>,
    val folder: Uri?,
    val folderReadable: Boolean,
    val trialFiles: Map<String, File>? = null,
) {
    val allNames: List<String> get() = (available + downloadable).sorted()
    fun visibleNames(matches: FontMatches?, showAll: Boolean): List<String> =
        if (showAll) allNames else matches?.names.orEmpty()
}

internal data class FontPickerState(val choices: FontChoices? = null, val working: Boolean = false, val error: Int? = null)

internal fun availableFont(wanted: String, available: List<String>): String = when {
    wanted in available || available.isEmpty() -> wanted
    "Roboto" in available -> "Roboto"
    else -> "Literata"
}

/** Source permissions and copies live on this Android device. */
internal class ReaderFonts(private val context: Context) {
    private val saved = context.getSharedPreferences("reader-fonts", Context.MODE_PRIVATE)
    private val imported = context.filesDir.resolve("reader-fonts/folder")
    private val downloads = context.filesDir.resolve("reader-fonts/downloads")
    private val catalog by lazy {
        context.assets.open("font-catalog.tsv").bufferedReader().useLines(::readFontCatalog)
    }
    private val exemplars by lazy { fontTable("font-exemplars.tsv") }
    private val catalogCoverage by lazy { fontTable("font-catalog-coverage.tsv") }

    suspend fun load(): FontChoices = update {}

    suspend fun matchingFonts(choices: FontChoices, locale: Locale): FontMatches = withContext(Dispatchers.IO) {
        val names = choices.allNames
        // The offline trial only offers local files and has no native glyph coverage query.
        if (BuildConfig.FOLIATE_RELEASE) return@withContext matchingFontNames(names, null)
        val alphabet = fontAlphabet(locale, exemplars) ?: return@withContext matchingFontNames(names, null)
        val installed = Engine.fontFacesCovering(context, choices.available, alphabet)
        val downloadable = choices.downloadable.filter { name ->
            val regular = catalog.getValue(name).first()
            UnicodeSet(catalogCoverage.getValue(regular.sha256)).containsAll(alphabet)
        }
        matchingFontNames(names, installed + downloadable)
    }

    private fun fontTable(asset: String): Map<String, String> =
        context.assets.open(asset).bufferedReader().useLines { lines ->
            lines.associate { line -> line.substringBefore('\t') to line.substringAfter('\t') }
        }

    private suspend fun choices(): FontChoices {
        val folder = saved.getString("folder", null)?.let(Uri::parse)
        val allowed = folder == null || context.contentResolver.persistedUriPermissions.any { it.uri == folder && it.isReadPermission }
        val own = if (folder != null && allowed) folderFiles() else emptyList()
        val downloaded = catalog.values.flatMap { files -> installed(files) }
        if (BuildConfig.FOLIATE_RELEASE) {
            ensureBundledFonts()
            val files = scanFontFiles(context, own + downloaded)
            return FontChoices(files.keys.sorted(), emptySet(), folder, allowed, files)
        }
        val available = Engine.useUserFontFiles(context, downloaded + own)
        return FontChoices(available, catalog.keys - retiredFamilies - available.toSet(), folder, allowed)
    }

    /** Without the engine, the bundled font assets are put where font discovery looks for them. */
    private fun ensureBundledFonts() {
        val names = try {
            context.assets.list("crengine/fonts").orEmpty().filter { it.isNotBlank() }
        } catch (_: IOException) {
            emptyList()
        }
        if (names.isEmpty()) return
        val dest = File(context.filesDir, "crengine/fonts")
        val stamp = File(context.filesDir, "reader-fonts/bundled-fonts.version")
        val version = try {
            context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString()
        } catch (_: RuntimeException) {
            return
        }
        val current = try {
            if (stamp.isFile) stamp.readText() else null
        } catch (_: IOException) {
            null
        }
        if (current == version && names.all { File(dest, it).let { file -> file.isFile && file.length() > 0 } }) {
            return
        }
        dest.mkdirs()
        var complete = true
        for (name in names) {
            val target = File(dest, name)
            try {
                context.assets.open("crengine/fonts/$name").use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
            } catch (_: IOException) {
                target.delete()
                complete = false
            }
        }
        if (complete) {
            try {
                stamp.parentFile?.mkdirs()
                stamp.writeText(version)
            } catch (_: IOException) {
                // The fonts are already in place; the next start copies them again.
            }
        }
    }

    suspend fun readFolder(folder: Uri?): FontChoices = update {
        val files = if (folder == null) emptyList() else {
            context.contentResolver.takePersistableUriPermission(folder, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            fontsFromFolder(context, folder, imported)
        }
        val names = files.mapTo(mutableSetOf()) { it.name }
        if (!saved.edit().putString("folder", folder?.toString()).putStringSet("files", names).commit()) {
            throw IOException("Could not save the selected folder")
        }
    }

    suspend fun download(family: String): FontChoices = update {
        val entries = catalog.getValue(family)
        if (installed(entries).isNotEmpty()) return@update
        Files.createDirectories(downloads.toPath())
        val stage = Files.createTempDirectory(downloads.toPath(), ".download-").toFile()
        try {
            for (entry in entries) {
                val connection = entry.url.toURL().openConnection() as HttpURLConnection
                try {
                    connection.connectTimeout = 10_000
                    connection.readTimeout = 15_000
                    connection.instanceFollowRedirects = false
                    if (connection.responseCode != HttpURLConnection.HTTP_OK) throw IOException("Font download failed")
                    connection.inputStream.use { input -> verifyFontDownload(entry, input, stage.resolve(entry.filename)) }
                } finally {
                    connection.disconnect()
                }
            }
            Files.move(stage.toPath(), downloads.resolve(entries.first().sha256).toPath(), StandardCopyOption.ATOMIC_MOVE)
        } finally {
            stage.deleteRecursively()
        }
    }

    private suspend fun update(action: suspend () -> Unit): FontChoices = withContext(Dispatchers.IO) {
        filesMutex.withLock {
            action()
            val result = choices()
            val active = folderFiles().mapTo(mutableSetOf()) { it.name }
            imported.listFiles().orEmpty().filterNot { it.name in active }.forEach { it.delete() }
            result
        }
    }

    private fun folderFiles(): List<File> = saved.getStringSet("files", emptySet()).orEmpty().sorted().map {
        imported.resolve(it)
    }.filter(File::isFile)

    private fun installed(entries: List<CatalogFont>): List<File> {
        val folder = downloads.resolve(entries.first().sha256)
        val files = entries.map { folder.resolve(it.filename) }
        return files.takeIf { entries.zip(it).all { (entry, file) -> file.isFile && file.length() == entry.size } }.orEmpty()
    }

    private companion object {
        /** Keep their catalog entries so copies already downloaded still work offline. */
        val retiredFamilies = setOf("Roboto Condensed", "Roboto Mono", "Roboto Slab")
        val filesMutex = Mutex()
    }
}

internal fun fontFolderName(folder: Uri): String = DocumentsContract.getTreeDocumentId(folder).substringAfter(':').ifBlank { "/" }

internal suspend fun verifyFontDownload(entry: CatalogFont, input: java.io.InputStream, target: File) {
    val digest = MessageDigest.getInstance("SHA-256")
    val bytes = DigestInputStream(input, digest)
    target.outputStream().use { output ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = bytes.read(buffer)
            if (read < 0) break
            total += read
            if (total > entry.size) throw IOException("Font is larger than expected")
            output.write(buffer, 0, read)
        }
        if (total != entry.size || digest.digest().toHexString() != entry.sha256) {
            throw IOException("Font does not match the catalog")
        }
    }
}
