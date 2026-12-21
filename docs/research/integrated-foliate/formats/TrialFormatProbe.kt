// Standalone JVM probe for the actual TrialArchive validator. Not an Android test.
// Usage: java ... org.evsyukov.perigee.reader.TrialFormatProbe FIXTURE_DIR
package org.evsyukov.perigee.reader

import java.io.File
import java.security.MessageDigest

object TrialFormatProbe {
    private data class Expectation(
        val path: String,
        val outcome: String,
        val category: String,
        val reason: String,
        val sha256: String,
    )

    private fun digest(file: File): String {
        val value = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                value.update(buffer, 0, n)
            }
        }
        return value.digest().joinToString("") { "%02x".format(it) }
    }

    private fun categoryFor(message: String): String = when {
        message.contains("not a readable EPUB archive") ||
            message.contains("cannot open the EPUB archive") ||
            message.contains("cannot read the EPUB archive") ||
            message.contains("not a regular file") ||
            message.contains("archive does not start with a local file header") ||
            message.contains("cannot read archive entry") -> "unreadable-archive"
        message.contains("archive size is outside the allowed bounds") ||
            message.contains("too many archive entries") ||
            message.contains("archive entry is too large") ||
            message.contains("archive expands too far") ||
            message.contains("archive entry expands too far") ||
            message.contains("archive entry expands outside the allowed bounds") ||
            message.contains("archive document is too large") ||
            message.contains("XML document is too large") ||
            message.contains("style document is too large") -> "archive-bounds"
        message.contains("archive entry name is outside the allowed length") ||
            message.contains("archive entry name has control characters") ||
            message.contains("unsafe archive entry name") ||
            message.contains("unsafe archive entry path") ||
            message.contains("unsafe package document path") ||
            message.contains("unsafe manifest href") ||
            message.contains("manifest href escapes the archive") ||
            message.contains("empty manifest href") ||
            message.contains("external manifest resource") ||
            message.contains("bad percent escape in manifest href") ||
            message.contains("bad UTF-8 in manifest href") -> "unsafe-path"
        message.contains("mimetype") -> "mimetype"
        message.contains("script resource in archive") ||
            message.contains("script manifest item") ||
            message.contains("script spine item") -> "script"
        message.contains("active <") ||
            message.contains("event handler attribute") ||
            message.contains("active URL") ||
            message.contains("meta refresh is not allowed") ||
            message.contains("active style content") ||
            message.contains("active or remote manifest item") -> "active-content"
        message.contains("XML entity declarations") ||
            message.contains("malformed XML") ||
            message.contains("cannot read XML") ||
            message.contains("XML document has no root") -> "xml"
        message.contains("missing META-INF/container.xml") ||
            message.contains("container.xml is not a file") ||
            message.contains("expected a single package document") ||
            message.contains("invalid package declaration") ||
            message.contains("package document") ||
            message.contains("manifest is empty") ||
            message.contains("spine is empty") ||
            message.contains("spine points at an unknown manifest item") -> "package-structure"
        message.contains("manifest item is incomplete") ||
            message.contains("duplicate manifest id") ||
            message.contains("manifest resource is missing") ||
            message.contains("manifest resource is a directory") -> "manifest"
        message.contains("duplicate archive entry") ||
            message.contains("damaged archive entry") ||
            message.contains("archive entry size does not match its header") ||
            message.contains("archive entry has") ||
            message.contains("archive entry checksum failed") ||
            message.contains("unsupported compression method") ||
            message.contains("directory entry carries data") ||
            message.contains("empty archive") -> "archive-integrity"
        else -> "unclassified"
    }

    private fun readExpectations(file: File): List<Expectation> {
        val lines = file.readLines()
        require(lines.isNotEmpty() && lines.first() == "path\texpect\tcategory\treason\tsha256") {
            "unexpected expectations header in $file"
        }
        return lines.drop(1).filter { it.isNotBlank() }.map { line ->
            val parts = line.split("\t", limit = 5)
            require(parts.size == 5) { "bad expectation line: $line" }
            Expectation(parts[0], parts[1], parts[2], parts[3], parts[4])
        }
    }

    private fun run(root: File, expectation: Expectation): Boolean {
        val file = File(root, expectation.path)
        if (!file.isFile) {
            println("BAD ${expectation.path} missing fixture")
            return false
        }
        val actualSha = digest(file)
        val shaOk = actualSha == expectation.sha256
        val result = try {
            TrialArchive.validate(file)
            null
        } catch (e: InvalidEpubException) {
            e.message ?: "InvalidEpubException without message"
        } catch (e: Exception) {
            "UNEXPECTED:${e.javaClass.simpleName}:${e.message}"
        }
        val ok = when (expectation.outcome) {
            "accept" -> shaOk && result == null
            "reject" -> {
                val category = result?.let { categoryFor(it) } ?: "accepted"
                shaOk && result != null && !result.startsWith("UNEXPECTED:") &&
                    category == expectation.category && result.contains(expectation.reason)
            }
            else -> false
        }
        val detail = if (result == null) {
            "got=ACCEPT sha256=$actualSha"
        } else {
            "got=REJECT:$result actualCategory=${categoryFor(result)}"
        }
        val expected = if (expectation.outcome == "accept") {
            "expect=accept"
        } else {
            "expect=reject category=${expectation.category} reason=\"${expectation.reason}\""
        }
        val shaDetail = if (shaOk) "" else " BAD_SHA expected=${expectation.sha256}"
        println("${if (ok) "OK" else "BAD"} ${expectation.path} $expected $detail$shaDetail")
        return ok
    }

    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size == 1) { "usage: TrialFormatProbe FIXTURE_DIR" }
        val root = File(args[0])
        val expectationsFile = File(root, "expectations.tsv")
        if (!expectationsFile.isFile) {
            println("PROBE FAIL: missing ${expectationsFile.name}")
            kotlin.system.exitProcess(1)
        }
        val expectations = readExpectations(expectationsFile)
        var ok = true
        val expectedPaths = expectations.map { it.path }.toSet()
        for (directory in listOf("representative", "hostile", "changed", "size")) {
            val files = File(root, directory).listFiles().orEmpty()
                .filter { it.isFile }
                .sortedBy { it.name }
            for (file in files) {
                val relative = "$directory/${file.name}"
                if (relative !in expectedPaths) {
                    println("BAD $relative unexpected fixture without expectation")
                    ok = false
                }
            }
        }
        for (expectation in expectations) {
            ok = run(root, expectation) && ok
        }
        val summary = if (ok) {
            "PROBE PASS (${expectations.size} expectations)"
        } else {
            "PROBE FAIL"
        }
        println(summary)
        if (!ok) kotlin.system.exitProcess(1)
    }
}
