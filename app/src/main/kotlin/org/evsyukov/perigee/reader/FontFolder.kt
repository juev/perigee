package org.evsyukov.perigee.reader

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.evsyukov.perigee.library.TreeSource

private const val MAX_FONT_BYTES = 64L * 1024 * 1024
private val FONT_EXTENSIONS = setOf("ttf", "otf", "ttc")
private val SFNT_SIGNATURES = setOf(
    byteArrayOf(0x00, 0x01, 0x00, 0x00),
    "OTTO".toByteArray(Charsets.US_ASCII),
    "true".toByteArray(Charsets.US_ASCII),
    "typ1".toByteArray(Charsets.US_ASCII),
    "ttcf".toByteArray(Charsets.US_ASCII),
)

/** Makes bounded, content-addressed copies of the fonts beneath a picked folder. */
internal suspend fun fontsFromFolder(context: Context, tree: Uri, destination: File): List<File> {
    val resolver = context.contentResolver
    val documents = TreeSource(resolver, tree).files()
        .mapNotNull { source ->
            val extension = source.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            if (extension in FONT_EXTENSIONS) source to extension else null
        }
        .sortedBy { it.first.uri }
    Files.createDirectories(destination.toPath())
    val copied = sortedMapOf<String, File>()

    for ((source, extension) in documents) {
        currentCoroutineContext().ensureActive()
        if (source.size > MAX_FONT_BYTES) continue
        val uri = runCatching { Uri.parse(source.uri) }.getOrNull() ?: continue
        val temporary = Files.createTempFile(destination.toPath(), ".font-", ".tmp")
        try {
            val input = try {
                resolver.openInputStream(uri)
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            } catch (_: RuntimeException) {
                null
            } ?: continue

            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            val signature = ByteArray(4)
            var signatureBytes = 0
            input.use { font ->
                FileOutputStream(temporary.toFile()).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = font.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        if (read > MAX_FONT_BYTES - total) throw IOException("Font exceeds the size limit")
                        val toCopy = minOf(read, signature.size - signatureBytes)
                        if (toCopy > 0) {
                            buffer.copyInto(signature, signatureBytes, 0, toCopy)
                            signatureBytes += toCopy
                        }
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                        total += read
                    }
                }
            }
            if (signatureBytes != signature.size || SFNT_SIGNATURES.none { it.contentEquals(signature) }) continue

            val fileName = digest.digest().toHex() + "." + extension
            val target = destination.toPath().resolve(fileName)
            if (!Files.exists(target)) {
                try {
                    Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: java.nio.file.FileAlreadyExistsException) {
                    // A concurrent scan already installed this content-addressed font.
                }
            }
            if (Files.exists(target)) copied[fileName] = target.toFile()
        } catch (error: CancellationException) {
            throw error
        } catch (_: IOException) {
            // A broken or unreadable font does not block the rest of the folder.
        } catch (_: SecurityException) {
            // A document provider can revoke access between listing and reading.
        } catch (_: RuntimeException) {
            // Some document providers report an unreadable document with a runtime exception.
        } finally {
            Files.deleteIfExists(temporary)
        }
    }
    return copied.values.toList()
}

private fun ByteArray.toHex(): String = joinToString("") { byte -> "%02x".format(byte) }
