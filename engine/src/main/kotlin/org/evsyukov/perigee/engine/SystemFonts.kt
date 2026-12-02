package org.evsyukov.perigee.engine

import android.util.Xml
import java.io.File
import org.xmlpull.v1.XmlPullParser

/**
 * Fonts that come with the device. Android names the families an app may ask
 * for ("serif", "sans-serif", …) and keeps unnamed families for individual scripts.
 */
internal class SystemFonts(val reading: List<File>, val scripts: List<File>) {
    companion object {
        private val FONT_DIR = File("/system/fonts")
        private val FONT_CONFIG = File("/system/etc/fonts.xml")
        private val READING_FILE = Regex("(Roboto|NotoSerif)(-?(Regular|Thin|Light|Medium|Bold|Black|Italic|BoldItalic|MediumItalic|LightItalic|BlackItalic|ThinItalic|VF))?")

        fun isReadingFace(file: File): Boolean = READING_FILE.matches(file.nameWithoutExtension)

        fun isMonospace(file: File): Boolean = file.name.startsWith("DroidSansMono") ||
            file.name.startsWith("RobotoMono") || file.name.startsWith("NotoSansMono")

        fun find(): SystemFonts {
            val all = FONT_DIR.listFiles { f -> f.extension.lowercase() in setOf("ttf", "otf", "ttc") }
                .orEmpty()
                .sortedBy { it.name }
            val named = runCatching { FONT_CONFIG.inputStream().use(::namedFamilyFiles) }.getOrDefault(emptySet())
            // When the system configuration is unavailable, the filename allowlist still governs the picker.
            val (reading, scripts) = all.partition { it.name in named }
            return SystemFonts(reading, scripts)
        }

        /** File names of the fonts listed under `<family name="…">`. */
        fun namedFamilyFiles(config: java.io.InputStream): Set<String> {
            val parser = Xml.newPullParser().apply { setInput(config, null) }
            val files = mutableSetOf<String>()
            var inNamedFamily = false
            var inFont = false
            val name = StringBuilder()
            while (true) {
                when (parser.next()) {
                    XmlPullParser.END_DOCUMENT -> return files
                    XmlPullParser.START_TAG -> when (parser.name) {
                        "family" -> inNamedFamily = parser.getAttributeValue(null, "name") != null
                        "font" -> {
                            inFont = inNamedFamily
                            name.clear()
                        }
                        // <axis> and other children of <font> carry no file name.
                        else -> Unit
                    }
                    XmlPullParser.TEXT -> if (inFont) name.append(parser.text)
                    XmlPullParser.END_TAG -> when (parser.name) {
                        "family" -> inNamedFamily = false
                        "font" -> {
                            if (inFont && name.isNotBlank()) files += name.trim().toString()
                            inFont = false
                        }
                        else -> Unit
                    }
                    else -> Unit
                }
            }
        }
    }
}
