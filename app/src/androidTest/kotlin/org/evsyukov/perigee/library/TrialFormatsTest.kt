package org.evsyukov.perigee.library

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Arrays
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.evsyukov.perigee.BuildConfig
import org.evsyukov.perigee.data.Covers
import org.evsyukov.perigee.data.Library
import org.evsyukov.perigee.reader.TestBook
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Stage 3 format inventory and import safety for the isolated Foliate trial.
 *
 * Exercises the actual picker/share/import path ([BookImport] and
 * [sharedFiles]), the folder-tree scan path ([LibraryScanner] and
 * [localCopy]), reopening/title handling ([readBook]) and the trial APK's
 * offline manifest. Only generated synthetic books are used.
 */
@RunWith(AndroidJUnit4::class)
class TrialFormatsTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val library = Library.inMemory(context)
    private lateinit var root: File
    private lateinit var covers: Covers
    private lateinit var dir: File
    private lateinit var sources: File
    private val sent = HashMap<Uri, Sent>()

    private class Sent(val name: String, val open: () -> InputStream?)

    @Before
    fun setUp() {
        assumeTrue(BuildConfig.FOLIATE_TRIAL)
        root = File(context.cacheDir, "trial-formats-${System.nanoTime()}").apply { mkdirs() }
        covers = Covers(File(root, "covers").apply { mkdirs() })
        dir = File(root, "books")
        sources = File(root, "sources").apply { mkdirs() }
        sent.clear()
    }

    @After
    fun tearDown() {
        if (::root.isInitialized) root.deleteRecursively()
    }

    private fun send(name: String, open: () -> InputStream?): Uri =
        Uri.parse("content://formats.example/files/${sent.size}").also { sent[it] = Sent(name, open) }

    private fun importer(into: File = dir) = BookImport(
        context, library, covers,
        describe = { _, _, _ -> error("trial import must not call native description") },
        dir = into,
        nameOf = { sent.getValue(it).name },
        open = { sent.getValue(it).open() },
    )

    private fun take(uri: Uri, into: File = dir): Imported = runBlocking { importer(into).take(uri) }

    private fun snapshots() = context.cacheDir.listFiles().orEmpty()
        .filter { it.isFile && it.name.startsWith("trial") }.map { it.name }.toSet()

    private fun books() = runBlocking { library.books().first() }

    private fun sha256(file: File): String = sha256(file.readBytes())

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun container(opf: String = "OEBPS/content.opf") = """
        <?xml version="1.0"?>
        <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
          <rootfiles><rootfile full-path="$opf" media-type="application/oebps-package+xml"/></rootfiles>
        </container>
    """.trimIndent()

    private fun opf(
        manifest: String,
        spine: String = """<itemref idref="c1"/>""",
    ) = """
        <?xml version="1.0" encoding="UTF-8"?>
        <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
          <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
            <dc:identifier id="id">urn:uuid:3370-formats-test</dc:identifier>
            <dc:title>Formats Test</dc:title>
            <dc:language>en</dc:language>
            <meta property="dcterms:modified">2020-01-01T00:00:00Z</meta>
          </metadata>
          <manifest>$manifest</manifest>
          <spine>$spine</spine>
        </package>
    """.trimIndent()

    private fun xhtml(body: String = "<p>Hello.</p>", head: String = "") = """
        <?xml version="1.0" encoding="UTF-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
        <head><title>Formats Test</title>$head</head>
        <body>$body</body>
        </html>
    """.trimIndent()

    private fun epubBytes(
        body: String = "<p>Hello.</p>",
        head: String = "",
        xhtmlOverride: String? = null,
        manifest: String = """<item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/>""",
        spine: String = """<itemref idref="c1"/>""",
        mimetype: String = "application/epub+zip",
        extraEntries: List<Pair<String, ByteArray>> = emptyList(),
    ): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun add(name: String, bytes: ByteArray, stored: Boolean = false) {
                val entry = ZipEntry(name)
                if (stored) {
                    entry.method = ZipEntry.STORED
                    entry.size = bytes.size.toLong()
                    entry.compressedSize = bytes.size.toLong()
                    entry.crc = CRC32().apply { update(bytes) }.value
                }
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
            add("mimetype", mimetype.toByteArray(), stored = true)
            add("META-INF/container.xml", container().toByteArray())
            add("OEBPS/content.opf", opf(manifest = manifest, spine = spine).toByteArray())
            add("OEBPS/c1.xhtml", (xhtmlOverride ?: xhtml(body, head)).toByteArray())
            for ((name, bytes) in extraEntries) add(name, bytes)
        }
        return out.toByteArray()
    }

    private fun hostile(): Map<String, ByteArray> = linkedMapOf(
        "script.epub" to epubBytes(body = "<p>ok</p><script>alert(1)</script>"),
        "uppercase-script.epub" to epubBytes(body = "<p>ok</p><SCRIPT>alert(1)</SCRIPT>"),
        "iframe.epub" to epubBytes(body = """<p>ok</p><iframe src="https://example.invalid/frame"></iframe>"""),
        "handler.epub" to epubBytes(body = """<p onclick="alert(1)">ok</p>"""),
        "javascript-url.epub" to epubBytes(body = """<p><a href="java&#x0A;script:alert(1)">ok</a></p>"""),
        "entity.epub" to epubBytes(
            xhtmlOverride = """
                <?xml version="1.0"?>
                <!DOCTYPE html [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
                <html xmlns="http://www.w3.org/1999/xhtml"><body><p>&xxe;</p></body></html>
            """.trimIndent(),
        ),
        "remote.epub" to epubBytes(
            manifest = """<item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/>""" +
                """<item id="r" href="https://example.invalid/r.xhtml" media-type="application/xhtml+xml"/>""",
        ),
        "traversal.epub" to epubBytes(extraEntries = listOf("../evil.xhtml" to "<p>evil</p>".toByteArray())),
        "refresh.epub" to epubBytes(
            head = """<meta http-equiv="refresh" content="0;url=https://example.invalid/"/>""",
        ),
        "bad-mimetype.epub" to epubBytes(mimetype = "application/zip"),
        "not-a-zip.epub" to "not an epub".toByteArray(),
    )

    @Test
    fun unknownExtensionIsRejectedBeforeOpeningAndTextKeepsTheSource() {
        val unknown = send("book.pdf") { error("unsupported provider opened") }
        assertEquals(Imported.Failed("book.pdf", ImportFailure.NotABook), take(unknown))
        val source = "Проверка форматов <script> & text".toByteArray()
        val uri = send("book.txt") { source.inputStream() }
        val first = take(uri) as Imported.Kept
        val copy = File(first.path)
        assertArrayEquals(source, copy.readBytes())
        assertTrue(trialBookMatches(copy, first.id, "txt"))
        assertFalse(trialBookMatches(copy, first.id, "html"))
        assertEquals(first.id, (take(uri) as Imported.Kept).id)
        assertEquals("txt", books().single().format)
        copy.appendText("changed")
        assertFalse(trialBookMatches(copy, first.id, "txt"))
        val recovered = take(uri) as Imported.Kept
        assertEquals(first.id, recovered.id)
        assertArrayEquals(source, File(recovered.path).readBytes())
    }

    @Test
    fun pickerAndShareRoutesValidateEpubKeepShaIdentityAndPreserveReadingData() = runBlocking {
        val source = TestBook.epub(File(sources, "sample.epub"), "Trial Format Title ${System.nanoTime()}")
        val bytes = source.readBytes()
        val expectedId = sha256(bytes)
        val pickerUri = send("sample.epub") { bytes.inputStream() }

        val first = take(pickerUri) as Imported.Kept
        assertEquals(expectedId, first.id)
        assertEquals("sample", first.title)
        assertEquals(File(dir, "$expectedId.epub").path, first.path)
        val book = books().single()
        assertEquals(listOf("sample", "epub"), listOf(book.title, book.format))
        assertEquals(expectedId, book.id)
        assertTrue("no native authors", book.authors.isEmpty())
        assertEquals("", book.language)
        assertEquals("", book.series)
        assertEquals("", book.description)
        assertFalse(book.hasCover)
        assertFalse(covers.file(expectedId).exists())
        assertEquals(0L, book.openedAt)
        assertArrayEquals(bytes, File(first.path).readBytes())

        library.reopen(book)
        library.savePosition(expectedId, "epubcfi(/6/2!/4/2/2:0)", 0.42f)
        library.addBookmark(expectedId, "epubcfi(/6/2!/4/2/2:1)", "marked words", null)
        library.addQuote(expectedId, "epubcfi(/6/2!/4/2/2:0)", "epubcfi(/6/2!/4/2/2:3)", "quoted words", 0xFFEE58, null)

        // The same bytes arriving through the share path under another name are
        // the same book and read from its existing copy.
        val shareUri = send("Renamed by sender.epub") { bytes.inputStream() }
        val again = runBlocking { takeIn(importer(), listOf(shareUri)) }.single() as Imported.Kept
        assertEquals(expectedId, again.id)
        assertEquals(first.path, again.path)
        assertEquals(listOf("$expectedId.epub"), dir.list().orEmpty().sorted())
        assertArrayEquals(bytes, File(first.path).readBytes())
        val kept = books().single()
        assertEquals("epubcfi(/6/2!/4/2/2:0)", kept.xpointer)
        assertEquals(0.42f, kept.progress, 0f)
        assertEquals("marked words", library.bookmarks(expectedId).first().single().text)
        assertEquals("quoted words", library.quotes(expectedId).first().single().text)
        assertTrue(kept.openedAt > 0)
        library.reopen(kept)
        val reopened = library.book(expectedId)!!
        assertEquals(expectedId, library.lastOpened()?.id)
        assertEquals("epubcfi(/6/2!/4/2/2:0)", reopened.xpointer)
    }

    @Test
    fun treeScanSkipsOversizedEpubWithoutCopyingOrRegistering() {
        val before = snapshots()
        val source = TestFolder(File(root, "large-tree"))
        val large = File(source.dir, "large.epub")
        RandomAccessFile(large, "rw").use { it.setLength(TRIAL_COPY_LIMIT + 1) }
        val folder = runBlocking { library.addFolder(source.uriOf(source.dir), "Large") }
        val scanner = LibraryScanner(
            context, library, covers, File(root, "large-notes"),
            describe = { _, _, _ -> error("native description") },
        )
        val result = runBlocking { scanner.scan(folder, source) }
        assertEquals(ScanResult(found = 0, lost = 0, unreadable = 1), result)
        assertTrue(books().isEmpty())
        assertTrue(
            "oversized tree scan leaves no trial snapshot",
            (snapshots() - before).isEmpty(),
        )
    }

    @Test
    fun shareIntentsFeedBothEpubAndFb2ToTheTrialImporter() {
        val valid = TestBook.epub(File(sources, "shared.epub"), "Shared Trial ${System.nanoTime()}").readBytes()
        val fb2 = TestBook.write(File(sources, "shared.fb2"), "Shared FB2 ${System.nanoTime()}").readBytes()
        val validUri = send("shared.epub") { valid.inputStream() }
        val fb2Uri = send("shared.fb2") { fb2.inputStream() }

        val one = Intent(Intent.ACTION_SEND).setType("application/epub+zip")
            .putExtra(Intent.EXTRA_STREAM, validUri)
        assertEquals(listOf(validUri), sharedFiles(one))

        val many = Intent(Intent.ACTION_SEND_MULTIPLE).setType("application/*")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(validUri, fb2Uri, validUri))
        assertEquals(listOf(validUri, fb2Uri), sharedFiles(many))

        val clip = Intent(Intent.ACTION_SEND).setType("application/octet-stream")
        clip.clipData = ClipData.newRawUri("", validUri)
        assertEquals(listOf(validUri), sharedFiles(clip))

        val view = Intent(Intent.ACTION_VIEW).setDataAndType(validUri, "application/epub+zip")
        assertEquals(listOf(validUri), sharedFiles(view))

        val text = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "https://example.org/a-book")
        assertEquals(emptyList<Uri>(), sharedFiles(text))

        val results = runBlocking { takeIn(importer(), sharedFiles(many)!!) }
        assertTrue(results[0] is Imported.Kept)
        assertEquals(sha256(valid), (results[0] as Imported.Kept).id)
        val fiction = File((results[1] as Imported.Kept).path)
        assertArrayEquals(fb2, fiction.readBytes())
        assertTrue(trialText(fiction, "fb2").contains("Chapter 3, paragraph 60"))
        assertEquals(setOf("epub", "fb2"), books().map { it.format }.toSet())
    }

    @Test
    fun hostileEpubsFailThroughThePickerAndLeaveNoCopyOrTrialTempFile() {
        val before = snapshots()
        for ((name, bytes) in hostile()) {
            val uri = send(name) { bytes.inputStream() }
            assertEquals(name, Imported.Failed(name, ImportFailure.Unreadable), take(uri))
        }
        assertTrue(dir.list().orEmpty().isEmpty())
        assertTrue(books().isEmpty())
        val after = snapshots()
        assertTrue("no trial snapshot left behind", (after - before).isEmpty())
    }

    @Test
    fun generatedFormatsReachThePrivateLibraryAndReimport() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val formats = Library.FORMATS - "epub"
        assertEquals(formats.map { "sample.$it" }.toSet(), assets.list("formats")!!.toSet())
        for (format in formats) {
            val name = "sample.$format"
            val uri = send(name) { assets.open("formats/$name") }
            val result = take(uri)
            assertTrue("$format: $result", result is Imported.Kept)
            val kept = result as Imported.Kept
            val file = File(kept.path)
            assertTrue(format, trialBookMatches(file, kept.id, format))
            val body = trialText(file, format)
            assertTrue(format, body.contains("PERIGEE-$format-0."))
            assertTrue(format, body.contains("PERIGEE-$format-199."))
            assertEquals(kept.id, (take(uri) as Imported.Kept).id)
        }
        assertEquals(formats.toSet(), books().map { it.format }.toSet())
    }

    @Test
    fun oversizedParagraphCountNeverEntersLibrary() {
        val uri = send("long.txt") { "y\n".repeat(100001).byteInputStream() }
        assertEquals(Imported.Failed("long.txt", ImportFailure.Unreadable), take(uri))
        assertTrue(books().isEmpty())
    }

    @Test
    fun replacingAnArchiveAtOneUriDoesNotMoveProgressOrUnpackTheOldCopy() = runBlocking {
        val tree = TestFolder(File(root, "stable-uri"))
        val original = TestBook.write(File(root, "book.fb2"), "Original")
        val file = TestFolder.zip(File(tree.dir, "document"), original)
        val folder = library.addFolder(tree.uriOf(tree.dir), "Trial")
        val scanner = LibraryScanner(context, library, covers, File(root, "notes"))
        suspend fun index(name: String) {
            val source = BookSource { listOf(SourceFile(tree.uriOf(file), name, file.length(), 1L)) }
            assertEquals(1, scanner.scan(folder, source)?.found)
        }
        index("book.fb2.zip")
        val old = books().single()
        val saved = File(dir.apply { mkdirs() }, "${old.id}.fb2.zip")
        file.copyTo(saved)
        library.setLocalCopy(old.id, saved)
        library.savePosition(old.id, "epubcfi(/6/2!/4/2/2:0)", 0.25f)
        val originalBytes = saved.readBytes()
        file.writeText("<html><body><p>Replacement text</p></body></html>")
        index("new.txt")
        assertArrayEquals(originalBytes, saved.readBytes())
        assertEquals("epubcfi(/6/2!/4/2/2:0)", library.book(old.id)?.xpointer)
        val replacement = library.filesIn(folder.id).single()
        assertNull(library.book(replacement.id)?.xpointer)
        index("new.html")
        val renamed = library.filesIn(folder.id).single()
        assertEquals("html", renamed.format)
        assertFalse(replacement.id == renamed.id)
    }

    @Test
    fun treeScanRejectsMalformedBooksAndKeepsValidEpub() {
        val source = TestFolder(File(root, "tree"))
        val valid = TestBook.epub(File(source.dir, "valid.epub"), "Tree Valid ${System.nanoTime()}")
        val expectedId = sha256(valid)
        File(source.dir, "hostile.epub").writeBytes(hostile().getValue("script.epub"))
        for (format in Library.FORMATS.filter { it != "epub" }) {
            File(source.dir, "probe.$format").writeBytes(ByteArray(32))
        }
        File(source.dir, "scan.pdf").writeBytes("%PDF-1.4".toByteArray())
        File(source.dir, "cover.jpg").writeBytes(ByteArray(32))
        val folder = runBlocking { library.addFolder(source.uriOf(source.dir), "Tree") }
        val scanner = LibraryScanner(
            context, library, Covers(File(root, "tree-covers")), File(root, "tree-notes"),
            describe = { _, _, _ -> error("trial tree scan must not call native description") },
        )

        val first = runBlocking { scanner.scan(folder, source) }
        assertEquals(ScanResult(found = 1, lost = 0, unreadable = 15), first)
        val book = books().single()
        assertEquals(expectedId, book.id)
        assertEquals(listOf("valid", "epub", ""), listOf(book.title, book.format, book.path))
        assertTrue(book.authors.isEmpty())
        assertFalse(book.hasCover)
        assertEquals("", book.description)

        // Unsupported/hostile files are not remembered as skipped: each scan
        // still reports them unreadable while the valid book is not re-read.
        val second = runBlocking { scanner.scan(folder, source) }
        assertEquals(ScanResult(found = 0, lost = 0, unreadable = 15), second)
        assertEquals(1, books().size)
    }

    @Test
    fun folderFirstCopyRejectsChangedBytesAndKeepsExistingCopyAsSnapshot() = runBlocking {
        val source = TestFolder(File(root, "changed-tree"))
        val originalFile = TestBook.epub(File(source.dir, "book.epub"), "Original Tree ${System.nanoTime()}")
        val original = originalFile.readBytes()
        val changed = TestBook.epub(File(root, "changed.epub"), "Changed Tree ${System.nanoTime()}").readBytes()
        val folder = library.addFolder(source.uriOf(source.dir), "Changed")
        val scanner = LibraryScanner(
            context, library, covers, File(root, "changed-notes"),
            describe = { _, _, _ -> error("native description") },
        )
        scanner.scan(folder, source)
        val book = books().single()
        val id = book.id
        val target = File(File(context.filesDir, "books").apply { mkdirs() }, "$id.epub")
        val partial = File(target.path + ".copy")
        target.delete()
        partial.delete()
        try {
            originalFile.writeBytes(changed)
            assertNull("changed bytes are refused on first copy", localCopy(context, library, book))
            assertFalse(target.exists())
            assertFalse(partial.exists())

            originalFile.writeBytes(original)
            val copy = checkNotNull(localCopy(context, library, book))
            assertEquals(target, copy)
            assertArrayEquals(original, copy.readBytes())
            assertEquals(copy.path, library.book(id)!!.path)

            // Once copied, the app reads its own snapshot; a later folder change
            // does not silently replace already-read bytes.
            originalFile.writeBytes(changed)
            val reopened = checkNotNull(localCopy(context, library, library.book(id)!!))
            assertEquals(target, reopened)
            assertArrayEquals(original, reopened.readBytes())
            reopened.writeBytes(changed)
            assertFalse("valid but different private EPUB must not inherit progress", trialBookMatches(reopened, id))
            reopened.writeBytes(original)
            assertTrue(trialBookMatches(reopened, id))
        } finally {
            target.delete()
            partial.delete()
        }
    }

    @Test
    fun oversizedCopiesAreRefusedAndKeptFilesBeyondTheLimitAreNotDescribed() = runBlocking {
        val before = snapshots()
        val uri = send("large.epub") {
            object : InputStream() {
                private var left = TRIAL_COPY_LIMIT + 1
                override fun read(): Int = if (left-- > 0) 0 else -1
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (left <= 0) return -1
                    val n = minOf(len.toLong(), left).toInt()
                    Arrays.fill(b, off, off + n, 0)
                    left -= n
                    return n
                }
            }
        }
        assertEquals(Imported.Failed("large.epub", ImportFailure.NotCopied), take(uri))
        assertTrue(dir.list().orEmpty().isEmpty())
        assertTrue(books().isEmpty())

        val large = File(root, "large-kept.epub")
        RandomAccessFile(large, "rw").use { it.setLength(TRIAL_COPY_LIMIT + 1) }
        assertFalse(
            describeKeptFile(
                context, library, covers, large,
                describe = { _, _, _ -> error("oversized file must not reach description") },
            ),
        )
        assertTrue(books().isEmpty())
        assertTrue(
            "oversized read leaves no trial snapshot",
            (snapshots() - before).isEmpty(),
        )

        // A download/OPDS caller may pass format=epub with a name that does not
        // end in .epub. The trial title must still be the filename stem.
        val named = TestBook.epub(File(root, "download.fb2"), "Unused Native Title")
        val descriptor = ParcelFileDescriptor.open(named, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            val said = readBook(
                context, covers, descriptor, "download.fb2", "epub",
                describe = { _, _, _ -> error("trial must not call native description") },
            )
            assertNotNull(said)
            assertEquals(listOf("download", "epub"), listOf(said!!.title, said.format))
            assertEquals(sha256(named), said.id)
            assertFalse(said.hasCover)
        } finally {
            descriptor.close()
        }
    }

    @Test
    fun trialBuildHasNoInternetPermissionOrSignInCallback() {
        assertEquals("org.evsyukov.perigee.foliatetrial", context.packageName)
        val manager = context.packageManager
        assertEquals(
            PackageManager.PERMISSION_DENIED,
            manager.checkPermission(android.Manifest.permission.INTERNET, context.packageName),
        )
        @Suppress("DEPRECATION")
        val info = manager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        assertFalse(info.requestedPermissions?.contains(android.Manifest.permission.INTERNET) == true)
        val callback = Intent(Intent.ACTION_VIEW, Uri.parse("bookorbit://oauth2-callback"))
            .setPackage(context.packageName)
        @Suppress("DEPRECATION")
        val handlers: List<ResolveInfo> = manager.queryIntentActivities(callback, PackageManager.MATCH_DEFAULT_ONLY)
        assertTrue("trial build must not take bookOrbit sign-in callbacks", handlers.isEmpty())
    }
}
