package org.evsyukov.perigee.reader

import android.app.LocaleManager
import android.content.Context
import android.content.res.Resources
import android.icu.text.UnicodeSet
import android.icu.util.ULocale
import android.os.Build
import java.text.Normalizer
import java.util.Locale

internal data class FontMatches(val names: List<String>, val noneCompatible: Boolean)

internal fun matchingFontNames(names: List<String>, compatible: Set<String>?): FontMatches {
    val matches = compatible?.let { names.filter(it::contains) } ?: names
    val noneCompatible = matches.isEmpty() && names.isNotEmpty()
    return FontMatches(if (noneCompatible) names else matches, noneCompatible)
}

internal fun systemFontLocale(context: Context): Locale {
    val managed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        context.getSystemService(LocaleManager::class.java)?.systemLocales?.get(0)
    } else null
    return managed ?: Resources.getSystem().configuration.locales[0] ?: Locale.ROOT
}

internal fun fontAlphabet(locale: Locale, exemplars: Map<String, String>): String? {
    val tag = locale.stripExtensions().toLanguageTag()
    val likely = ULocale.addLikelySubtags(ULocale.forLocale(locale))
    val script = "${likely.language}-${likely.script}"
    val exemplar = exemplars[tag] ?: exemplars["$script-${likely.country}"] ?: exemplars[script]
        ?: exemplars[locale.language] ?: return null
    val letters = mutableSetOf<Int>()
    for (sample in UnicodeSet(exemplars[exemplar] ?: exemplar)) {
        for (text in listOf(sample, sample.uppercase(locale))) {
            Normalizer.normalize(text, Normalizer.Form.NFC).codePoints().forEach { point ->
                when (Character.getType(point)) {
                    Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(),
                    Character.ENCLOSING_MARK.toInt() -> letters.add(point)
                    else -> if (Character.isLetter(point)) letters.add(point)
                }
            }
        }
    }
    return buildString { letters.forEach { appendCodePoint(it) } }.takeIf { it.isNotEmpty() }
}
