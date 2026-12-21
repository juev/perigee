package org.evsyukov.perigee.reader

import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TrialArchiveTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val mimetype = "application/epub+zip"

    private fun container(opf: String = "OEBPS/content.opf") = """
        <?xml version="1.0"?>
        <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
          <rootfiles><rootfile full-path="$opf" media-type="application/oebps-package+xml"/></rootfiles>
        </container>
    """.trimIndent()

    private fun opf(
        manifest: String = """<item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/>""",
        spine: String = """<itemref idref="c1"/>""",
    ) = """
        <?xml version="1.0" encoding="UTF-8"?>
        <package xmlns="http://www.idpf.org/2007/opf" version="2.0" unique-identifier="id">
          <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
            <dc:title>Trial</dc:title><dc:language>en</dc:language><dc:identifier id="id">trial</dc:identifier>
          </metadata>
          <manifest>$manifest</manifest>
          <spine>$spine</spine>
        </package>
    """.trimIndent()

    private fun xhtml(body: String = "<p>Hello</p>") = """
        <?xml version="1.0" encoding="UTF-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml"><head><title>Trial</title></head><body>$body</body></html>
    """.trimIndent()

    private fun writeEpub(
        name: String = "book.epub",
        entries: List<Pair<String, ByteArray>> = listOf(
            "OEBPS/content.opf" to opf().toByteArray(),
            "OEBPS/c1.xhtml" to xhtml().toByteArray(),
        ),
        mimetypeContent: String = mimetype,
        storedMimetype: Boolean = true,
        mimetypeFirst: Boolean = true,
        containerXml: String = container(),
        extraEntries: List<Pair<String, ByteArray>> = emptyList(),
    ): File {
        val file = File(folder.root, name)
        ZipOutputStream(file.outputStream()).use { zip ->
            fun add(name: String, bytes: ByteArray, stored: Boolean = false) {
                val entry = ZipEntry(name)
                if (stored) {
                    entry.method = ZipEntry.STORED
                    entry.size = bytes.size.toLong()
                    entry.compressedSize = entry.size
                    entry.crc = CRC32().apply { update(bytes) }.value
                }
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
            if (mimetypeFirst) add("mimetype", mimetypeContent.toByteArray(), storedMimetype)
            add("META-INF/container.xml", containerXml.toByteArray())
            for ((entryName, bytes) in entries + extraEntries) add(entryName, bytes)
            if (!mimetypeFirst) add("mimetype", mimetypeContent.toByteArray(), storedMimetype)
        }
        return file
    }

    private fun rejected(file: File, limits: TrialArchive.Limits = TrialArchive.DEFAULT_LIMITS) {
        assertThrows(InvalidEpubException::class.java) { TrialArchive.validate(file, limits) }
    }

    @Test
    fun validEpubAndSharedTestFixtureAreAccepted() {
        TrialArchive.validate(writeEpub())
        val shared = TestBook.epub(File(folder.root, "shared.epub"), "Trial")
        TrialArchive.validate(shared)
    }

    @Test
    fun missingFileAndDirectoryAreRejected() {
        rejected(File(folder.root, "missing.epub"))
        rejected(folder.newFolder("not-a-file.epub"))
    }

    @Test
    fun mimetypeMustBeFirstStoredAndExact() {
        rejected(writeEpub(storedMimetype = false))
        rejected(writeEpub(mimetypeContent = "application/zip"))
        rejected(writeEpub(mimetypeFirst = false))
        val empty = File(folder.root, "empty.epub")
        ZipOutputStream(empty.outputStream()).close()
        rejected(empty)
    }

    @Test
    fun unsafeEntryNamesAreRejected() {
        for ((index, name) in listOf("../evil.xhtml", "/absolute.xhtml", "OEBPS\\evil.xhtml", "OEBPS//evil.xhtml", "OEBPS/./evil.xhtml", "C:evil.xhtml").withIndex()) {
            rejected(writeEpub("unsafe-$index.epub", extraEntries = listOf(name to "x".toByteArray())))
        }
    }

    @Test
    fun archiveBoundsAreEnforced() {
        val valid = writeEpub()
        rejected(valid, TrialArchive.Limits(maxArchiveBytes = 16))
        rejected(valid, TrialArchive.Limits(maxEntries = 3))
        rejected(valid, TrialArchive.Limits(maxEntryBytes = 16))
        rejected(valid, TrialArchive.Limits(maxTotalUncompressedBytes = 32))
        rejected(valid, TrialArchive.Limits(maxCompressionRatio = 1))
        rejected(valid, TrialArchive.Limits(maxNameLength = 5))
    }

    @Test
    fun scriptsInXhtmlAndSvgAreRejected() {
        rejected(writeEpub("script.epub", entries = listOf(
            "OEBPS/content.opf" to opf().toByteArray(),
            "OEBPS/c1.xhtml" to xhtml("<p>ok</p><script>alert(1)</script>").toByteArray(),
        )))
        rejected(writeEpub("upper.epub", entries = listOf(
            "OEBPS/content.opf" to opf().toByteArray(),
            "OEBPS/c1.xhtml" to xhtml("<p>ok</p><SCRIPT>alert(1)</SCRIPT>").toByteArray(),
        )))
        val svg = """
            <?xml version="1.0"?>
            <svg xmlns="http://www.w3.org/2000/svg"><script>alert(1)</script><rect width="1" height="1"/></svg>
        """.trimIndent()
        rejected(writeEpub("svg.epub", entries = listOf(
            "OEBPS/content.opf" to opf(
                manifest = """<item id="c1" href="c1.svg" media-type="image/svg+xml"/>""",
            ).toByteArray(),
            "OEBPS/c1.svg" to svg.toByteArray(),
        )))
    }

    @Test
    fun eventHandlersAndJavascriptUrlsAreRejected() {
        rejected(writeEpub("handler.epub", entries = listOf(
            "OEBPS/content.opf" to opf().toByteArray(),
            "OEBPS/c1.xhtml" to xhtml("""<p onclick="alert(1)">ok</p>""").toByteArray(),
        )))
        rejected(writeEpub("url.epub", entries = listOf(
            "OEBPS/content.opf" to opf().toByteArray(),
            "OEBPS/c1.xhtml" to xhtml("""<a href="java&#x0A;script:alert(1)">ok</a>""").toByteArray(),
        )))
        rejected(writeEpub("iframe.epub", entries = listOf(
            "OEBPS/content.opf" to opf().toByteArray(),
            "OEBPS/c1.xhtml" to xhtml("""<iframe src="https://example.invalid/"></iframe>""").toByteArray(),
        )))
    }

    @Test
    fun scriptManifestItemsAndRemoteResourcesAreRejected() {
        rejected(writeEpub("js.epub", entries = listOf(
            "OEBPS/content.opf" to opf(
                manifest = """<item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/><item id="s" href="s.js" media-type="application/javascript"/>""",
            ).toByteArray(),
            "OEBPS/c1.xhtml" to xhtml().toByteArray(),
            "OEBPS/s.js" to "alert(1)".toByteArray(),
        )))
        rejected(writeEpub("scripted.epub", entries = listOf(
            "OEBPS/content.opf" to opf(
                manifest = """<item id="c1" href="c1.xhtml" media-type="application/xhtml+xml" properties="scripted"/>""",
            ).toByteArray(),
            "OEBPS/c1.xhtml" to xhtml().toByteArray(),
        )))
        rejected(writeEpub("remote.epub", entries = listOf(
            "OEBPS/content.opf" to opf(
                manifest = """<item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/><item id="r" href="https://example.invalid/r.xhtml" media-type="application/xhtml+xml"/>""",
            ).toByteArray(),
            "OEBPS/c1.xhtml" to xhtml().toByteArray(),
        )))
        rejected(writeEpub("traversal.epub", entries = listOf(
            "OEBPS/content.opf" to opf(
                manifest = """<item id="c1" href="../../outside.xhtml" media-type="application/xhtml+xml"/>""",
            ).toByteArray(),
            "outside.xhtml" to xhtml().toByteArray(),
        )))
    }

    @Test
    fun malformedContainerPackageAndSpineAreRejected() {
        val extra = """<rootfile full-path="other.opf" media-type="application/oebps-package+xml"/>"""
        rejected(writeEpub("multi.epub", containerXml = container().replace("<rootfiles>", "<rootfiles>$extra")))
        rejected(writeEpub("namespace.epub", containerXml = container().replace("urn:oasis", "urn:other")))
        rejected(writeEpub("container.epub", containerXml = "<container><rootfiles>"))
        rejected(writeEpub("container-missing.epub", containerXml = """
            <container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles/></container>
        """.trimIndent()))
        rejected(writeEpub("package.epub", entries = listOf(
            "OEBPS/content.opf" to "<package><manifest/></package>".toByteArray(),
            "OEBPS/c1.xhtml" to xhtml().toByteArray(),
        )))
        rejected(writeEpub("spine-empty.epub", entries = listOf(
            "OEBPS/content.opf" to opf(spine = "").toByteArray(),
            "OEBPS/c1.xhtml" to xhtml().toByteArray(),
        )))
        rejected(writeEpub("spine-unknown.epub", entries = listOf(
            "OEBPS/content.opf" to opf(spine = """<itemref idref="nope"/>""").toByteArray(),
            "OEBPS/c1.xhtml" to xhtml().toByteArray(),
        )))
        rejected(writeEpub("missing-resource.epub", entries = listOf(
            "OEBPS/content.opf" to opf().toByteArray(),
        )))
    }

    @Test
    fun xmlEntitiesAndActiveStylesAreRejected() {
        val entity = """
            <?xml version="1.0"?>
            <!DOCTYPE html [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
            <html xmlns="http://www.w3.org/1999/xhtml"><body><p>&xxe;</p></body></html>
        """.trimIndent()
        rejected(writeEpub("entity.epub", entries = listOf(
            "OEBPS/content.opf" to opf().toByteArray(),
            "OEBPS/c1.xhtml" to entity.toByteArray(),
        )))
        rejected(writeEpub("css.epub", entries = listOf(
            "OEBPS/content.opf" to opf(
                manifest = """<item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/><item id="css" href="style.css" media-type="text/css"/>""",
            ).toByteArray(),
            "OEBPS/c1.xhtml" to xhtml().toByteArray(),
            "OEBPS/style.css" to "p { background: url(javascript:alert(1)); }".toByteArray(),
        )))
    }

    @Test
    fun validDoctypeAndOrdinaryMarkupAreAccepted() {
        val oldXhtml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE html PUBLIC "-//W3C//DTD XHTML 1.1//EN" "http://www.w3.org/TR/xhtml11/DTD/xhtml11.dtd">
            <html xmlns="http://www.w3.org/1999/xhtml"><head><title>Old</title></head><body><p>Plain text &amp; more.</p></body></html>
        """.trimIndent()
        val file = writeEpub("doctype.epub", entries = listOf(
            "OEBPS/content.opf" to opf().toByteArray(),
            "OEBPS/c1.xhtml" to oldXhtml.toByteArray(),
        ))
        TrialArchive.validate(file)
    }

    @Test
    fun directoryEntriesAreAllowedButStrayScriptFilesAreRejected() {
        TrialArchive.validate(writeEpub("directory.epub", extraEntries = listOf("OEBPS/" to ByteArray(0))))
        rejected(writeEpub("stray-js.epub", extraEntries = listOf("OEBPS/extra.js" to "alert(1)".toByteArray())))
    }

    @Test
    fun validationIsBoundedBeforeAnyMetadataRead() {
        val file = writeEpub()
        assertTrue(file.isFile)
        TrialArchive.validate(file)
        val before = file.length()
        file.writeBytes(ByteArray(0))
        rejected(file)
        assertTrue(before > 0)
    }
}
