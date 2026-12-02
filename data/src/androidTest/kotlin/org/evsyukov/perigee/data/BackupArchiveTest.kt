package org.evsyukov.perigee.data

import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackupArchiveTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun keepsEveryPortableFile() {
        val source = folder.newFolder()
        val cover = "covers/${"ab".repeat(16)}.jpg"
        val files = required + cover
        for (name in files) {
            source.resolve(name).apply {
                parentFile?.mkdirs()
                writeText(name)
            }
        }
        val archive = folder.newFile()
        BackupArchive.write(source, archive.outputStream())
        val target = folder.newFolder()
        BackupArchive.extract(archive, target)
        assertEquals(files.toSet(), target.walkTopDown().filter(File::isFile).map { it.relativeTo(target).invariantSeparatorsPath }.toSet())
        for (name in files) assertEquals(name, target.resolve(name).readText())
    }

    @Test
    fun rejectsForeignUnexpectedAndTraversingEntriesBeforeExtracting() {
        for (entries in listOf(listOf("foreign.txt"), required + "books/first.epub", required + "covers/../other.jpg")) {
            val archive = zip(entries)
            val target = folder.newFolder()
            assertThrows(IOException::class.java) { BackupArchive.extract(archive, target) }
            assertEquals(emptyList<String>(), target.list().orEmpty().toList())
            assertFalse(target.resolve("other.jpg").exists())
        }
    }

    @Test
    fun rejectsTruncatedArchive() {
        val archive = zip(required)
        archive.writeBytes(archive.readBytes().dropLast(30).toByteArray())
        assertThrows(IOException::class.java) { BackupArchive.extract(archive, folder.newFolder()) }
    }

    private fun zip(names: List<String>): File = folder.newFile().also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            for (name in names) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(name.toByteArray())
                zip.closeEntry()
            }
        }
    }

    private val required = listOf(BackupArchive.MANIFEST, BackupArchive.DATABASE, BackupArchive.PREFERENCES)
}
