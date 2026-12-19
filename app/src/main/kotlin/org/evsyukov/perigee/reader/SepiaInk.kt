package org.evsyukov.perigee.reader

import org.evsyukov.perigee.engine.PageColors

// Calibrated offline in docs/research/sepia-ink; size changes keep the same ink.
internal fun sepiaColors(fontFace: String): PageColors {
    val ink = when (fontFace) {
        "Alegreya" -> 0x362411
        "Andika" -> 0x4D3C28
        "Charis SIL" -> 0x493824
        "Comfortaa" -> 0x352310
        "Droid Serif" -> 0x54432F
        "Inter" -> 0x594733
        "Literata" -> 0x5B4935
        "Lora" -> 0x3C2B17
        "Merriweather" -> 0x644D32
        "Noto Sans JP" -> 0x604E3A
        "Noto Sans KR" -> 0x644D32
        "Noto Sans Mongolian" -> 0x53412E
        "Noto Sans SC" -> 0x644D32
        "Noto Sans TC" -> 0x644D32
        "Noto Serif" -> 0x5B4A36
        "OpenDyslexic" -> 0x3C2A17
        "PT Sans" -> 0x453420
        "PT Serif" -> 0x4B3A26
        "Piaro Serif" -> 0x483623
        "Piazzolla" -> 0x3C2A17
        "Roboto" -> 0x574532
        "Roboto Condensed" -> 0x5C4A36
        "Roboto Mono" -> 0x3D2C19
        "Roboto Slab" -> 0x644D32
        "Source Sans 3" -> 0x483723
        "Source Serif 4" -> 0x43321F
        "Tinos" -> 0x352310
        else -> return PageColors.Sepia
    }
    return PageColors.Sepia.copy(text = ink)
}
