package org.evsyukov.perigee.data

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** A portable library archive. Extract only into a new private staging directory. */
internal object BackupArchive {
    const val MANIFEST = "manifest.json"
    const val DATABASE = "reading.db"
    const val PREFERENCES = "reader.preferences_pb"
    private val required = setOf(MANIFEST, DATABASE, PREFERENCES)
    private val coverName = Regex("covers/[a-f0-9]{32}\\.jpg")

    fun write(directory: File, output: OutputStream) {
        ZipOutputStream(output.buffered()).use { zip ->
            val entries = required + directory.resolve("covers").listFiles().orEmpty().map { "covers/${it.name}" }
            for (name in entries) {
                zip.putNextEntry(ZipEntry(name))
                directory.resolve(name).inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    fun extract(archive: File, directory: File) = ZipFile(archive).use { zip ->
        val entries = zip.entries().toList()
        val names = entries.mapTo(mutableSetOf()) { it.name }
        if (names.size != entries.size || !names.containsAll(required) ||
            entries.any { it.isDirectory || (it.name !in required && !coverName.matches(it.name)) }
        ) throw IOException("Unexpected backup entries")

        var space = directory.usableSpace
        for (entry in entries) {
            if (entry.size !in 0..space) throw IOException("Backup does not fit in staging storage")
            space -= entry.size
        }
        for (entry in entries) {
            val file = directory.resolve(entry.name)
            file.parentFile?.mkdirs()
            val crc = CRC32()
            CheckedInputStream(zip.getInputStream(entry), crc).use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var remaining = entry.size
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        remaining -= read
                        if (remaining < 0) throw IOException("Unexpected size for ${entry.name}")
                        output.write(buffer, 0, read)
                    }
                    if (remaining != 0L || crc.value != entry.crc) throw IOException("Damaged backup entry ${entry.name}")
                }
            }
        }
    }
}
