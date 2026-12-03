package org.evsyukov.perigee.engine

import android.content.Context
import android.os.ParcelFileDescriptor
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Process-wide crengine state: fonts, hyphenation dictionaries, document cache.
 * The engine reads its data from real files, so bundled assets are unpacked once.
 */
object Engine {
    private const val ASSET_ROOT = "crengine"
    private const val CACHE_BYTES = 64L * 1024 * 1024

    /** Where the fonts that come with the app lie, under the unpacked assets. */
    private const val FONT_DIR = "fonts"

    /** Prefer Android's Noto Serif for missing glyphs when the device supplies it. */
    internal const val FALLBACK_FACE = "Noto Serif"

    // The engine walks a book's markup by recursion. A badly made book nests
    // elements hundreds deep, which overflows the megabyte a thread gets by
    // default; this is what a main thread has, where the engine usually runs.
    private const val STACK_BYTES = 8L * 1024 * 1024

    /**
     * crengine is not thread-safe and keeps process-wide state (its string
     * allocator, the font manager), so every call into it, for every open book,
     * runs on this one thread. That also keeps layout off the main thread.
     */
    internal val thread: CoroutineDispatcher =
        Executors.newSingleThreadExecutor { Thread(null, it, "crengine", STACK_BYTES) }.asCoroutineDispatcher()

    private var dataDir: File? = null
    private val readingFaces = sortedSetOf<String>()
    private var userFiles = emptySet<String>()
    private var userFaces = emptyList<String>()
    @Volatile
    var fontFilesRevision: Int = 0
        private set

    /** DOM version given to newly opened books. */
    val domVersion: Int get() = NativeEngine.domVersion()

    /** Families offered for reading, including downloaded and folder fonts. */
    suspend fun fontFaces(context: Context): List<String> = withContext(thread) { facesOnEngineThread(context) }

    /** Families whose regular face contains every code point, without fallback substitution. */
    suspend fun fontFacesCovering(context: Context, families: List<String>, alphabet: String): Set<String> = withContext(thread) {
        init(context)
        NativeEngine.fontFacesCovering(families.toTypedArray(), alphabet.codePoints().toArray()).toSet()
    }

    suspend fun useUserFontFiles(context: Context, files: List<File>): List<String> = withContext(thread) {
        init(context)
        val active = files.map { it.absolutePath }.toSet()
        if (active != userFiles) {
            userFaces = NativeEngine.changeFontFiles(
                (userFiles - active).toTypedArray(), (active - userFiles).toTypedArray(), active.toTypedArray(),
            ).toList()
            userFiles = active
            fontFilesRevision++
        }
        facesOnEngineThread(context)
    }

    /**
     * Adds font files, such as the ones shipped with the app or picked by the
     * reader, and returns the families now offered. Unreadable files are skipped.
     */
    suspend fun registerFonts(context: Context, files: List<File>): List<String> = withContext(thread) {
        init(context)
        addReadingFonts(files)
        readingFaces.toList()
    }

    /**
     * Reads title, authors, series and cover from a book file, for a list of
     * books. The file is read through its descriptor, so it may be a document
     * that has no path. [name] is the file name: some formats are told by it.
     * Null when the engine cannot read the file.
     */
    suspend fun describe(context: Context, file: ParcelFileDescriptor, name: String): BookDescription? =
        withContext(thread) {
            init(context)
            val (texts, cover) = NativeEngine.describe(file.fd, name) ?: return@withContext null
            val said = (texts as Array<*>).map { it as String }
            val (title, authors, language, series, seriesNumber) = said
            BookDescription(
                title, authorNames(authors), language, series, seriesNumber, description = said[5], cover as ByteArray?,
            )
        }

    /** The engine names authors one to a line and may leave a gap where a name has no middle part. */
    internal fun authorNames(lines: String): List<String> =
        lines.split('\n').map { it.trim().replace(SPACES, " ") }.filter { it.isNotEmpty() }

    private val SPACES = Regex("\\s+")

    /** The families a missing glyph is looked for in, in order. */
    internal suspend fun fallbackFaces(context: Context): List<String> = withContext(thread) {
        init(context)
        NativeEngine.fallbackFontFaces().split('|').filter { it.isNotEmpty() }
    }

    internal fun facesOnEngineThread(context: Context): List<String> {
        init(context)
        return (readingFaces + userFaces).sorted()
    }

    @Synchronized
    internal fun init(context: Context): File {
        dataDir?.let { return it }
        val app = context.applicationContext
        val dir = unpackAssets(app)
        val cache = File(app.cacheDir, "crengine").apply { mkdirs() }
        NativeEngine.init(File(dir, "hyph").path + "/", cache.path, CACHE_BYTES)
        // First, so that a family the device has as well is the app's: the same for every reader.
        addReadingFonts(File(dir, FONT_DIR).listFiles { f -> f.extension == "ttf" }.orEmpty().sortedBy { it.name })
        val system = SystemFonts.find()
        val core = (system.reading + system.scripts).filter(SystemFonts::isReadingFace)
        addReadingFonts(core)
        // The monospace faces used by book CSS and the script fallbacks stay out of the picker.
        val before = NativeEngine.fontFaces().toSet()
        val fallback = (system.scripts + system.reading.filter(SystemFonts::isMonospace)).filterNot { it in core }
        NativeEngine.registerFonts(fallback.map { it.path }.toTypedArray())
        val scripts = NativeEngine.fontFaces().filterNot { it in before }
        val first = listOf(FALLBACK_FACE).filter { it in before }
        NativeEngine.setFallbackFontFaces((first + scripts + "Literata").joinToString("|"))
        dataDir = dir
        return dir
    }

    /** The families a set of files brings are the ones the engine did not list before. */
    private fun addReadingFonts(files: List<File>) {
        val before = NativeEngine.fontFaces().toSet()
        NativeEngine.registerFonts(files.map { it.path }.toTypedArray())
        readingFaces += NativeEngine.fontFaces().filterNot { it in before }
    }

    internal fun stylesheetFor(file: File): File {
        val dir = checkNotNull(dataDir) { "Engine.init was not called" }
        val name = when (file.name.lowercase().removeSuffix(".zip").substringAfterLast('.')) {
            "fb2", "fb3", "txt" -> "fb2.css"
            else -> "epub.css"
        }
        return File(dir, name)
    }

    private fun unpackAssets(context: Context): File {
        val version = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        val dir = File(context.filesDir, ASSET_ROOT)
        val stamp = File(dir, ".version")
        if (stamp.exists() && stamp.readText() == version.toString()) return dir
        dir.deleteRecursively()
        copyAssetDir(context, ASSET_ROOT, dir)
        stamp.writeText(version.toString())
        return dir
    }

    private fun copyAssetDir(context: Context, assetPath: String, target: File) {
        val children = context.assets.list(assetPath).orEmpty()
        if (children.isEmpty()) {
            context.assets.open(assetPath).use { input ->
                target.outputStream().use { input.copyTo(it) }
            }
            return
        }
        target.mkdirs()
        for (child in children) copyAssetDir(context, "$assetPath/$child", File(target, child))
    }
}
