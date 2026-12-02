package org.evsyukov.perigee.engine

/** Text and page colours as 0xRRGGBB. */
data class PageColors(val text: Int, val background: Int) {
    /** Dark pages get highlights painted over them instead of multiplied in. */
    val isDark: Boolean
        get() {
            val r = (background shr 16) and 0xFF
            val g = (background shr 8) and 0xFF
            val b = background and 0xFF
            return (r * 299 + g * 587 + b * 114) / 1000 < 128
        }

    companion object {
        val Day = PageColors(text = 0x000000, background = 0xFFFFFF)
        val Night = PageColors(text = 0xC8C8C8, background = 0x1E1E1E)
        val Oled = PageColors(text = 0xFFFFFF, background = 0x000000)
        val Sepia = PageColors(text = 0x644D32, background = 0xF0DEC7)
    }
}

enum class TextAlign(internal val css: String) {
    Justify("justify"), Left("left"), Center("center"), Right("right")
}

/** The engine's hinting modes, each with the number the engine knows it by. */
enum class HintingMode(val engine: Int) {
    /** FreeType's autohinter. */
    Auto(2),

    /** The font's own bytecode instructions. */
    Native(1),

    /** No hinting. */
    Off(0),
}

/**
 * How a book is laid out; the set of knobs follows ReadEra's reading settings.
 * Sizes are in device pixels.
 */
data class EngineSettings(
    val fontFace: String = DEFAULT_FONT_FACE,
    /** The size of Roboto: any other face is drawn with Roboto's x-height and line height at this size. */
    val fontSize: Int = 28,
    /** CSS weight of regular text: 400 is the font as designed, bold text gets heavier with it. */
    val fontWeight: Int = 400,
    /** Of Roboto's line height at [fontSize], in every face; a book that sets a line height keeps it. */
    val lineSpacingPercent: Int = 100,
    val marginHorizontal: Int = 24,
    val marginTop: Int = 24,
    val marginBottom: Int = 24,
    val textAlign: TextAlign = TextAlign.Justify,
    val hyphenation: Boolean = true,
    /** Gap between paragraphs in percent of the font size; null leaves it to the book. */
    val paragraphSpacingPercent: Int? = null,
    /** First-line indent on or off; null leaves it to the book. */
    val paragraphIndent: Boolean? = null,
    val colors: PageColors = PageColors.Day,
    /**
     * How dark the strokes of the letters are drawn, 0 as the font has them up to [CONTRASTS].last: the
     * engine's gamma on the glyphs' coverage. Letters keep their widths, so no line moves.
     */
    val contrast: Int = 0,
    /** Grey edges on the strokes, the engine's antialiasing mode 2; off is mode 0, black or white pixels only. On is what the app has always done. */
    val antialiasing: Boolean = true,
    /** How stems are snapped to the pixel grid; [HintingMode.Auto] is what the app has always done. */
    val hinting: HintingMode = HintingMode.Auto,
    /** Full shaping, kerning mode 3, for every book; off gives it only to the scripts that need it, as the app has always done. */
    val ligatures: Boolean = false,
    /** Glyphs placed on 1/2, 1/4 or 1/8 of a pixel by strength 1..3, read by the engine in full shaping only; 0, whole pixels, is what the app has always done. */
    val fractionalPositioning: Int = 0,
    /** Size of code and preformatted text in percent of the size the engine gives it; 100 is what the app has always done. */
    val monospaceSizePercent: Int = 100,
    /** Footnotes at the bottom of the page that refers to them. */
    val footnotes: Boolean = true,
    /**
     * Footnote text at the reader's [fontSize], whatever size the book gives its notes; off sets them
     * compact, at 80 % of the size they would have, as the app has always done.
     */
    val fullSizeFootnotes: Boolean = false,
    /** Two pages side by side; meant for landscape tablets. */
    val twoPages: Boolean = false,
    /** The opening third of words of five or more letters in the 600 weight, the rest in 300; the book is laid out again. */
    val boldWordStarts: Boolean = false,
    /**
     * The reader's face is drawn over a face the book names; off leaves the book the face its own
     * `font-family` asks for.
     */
    val overrideBookFont: Boolean = true,
    /**
     * CSS the owner wrote. The engine applies it after the app's rules, the book's and its inline styles:
     * a property one of its rules sets on an element wins there, `!important` or not; within it the cascade
     * is the usual one (issue #150).
     */
    val userCss: String = "",
    /**
     * How much of [marginHorizontal] the reader actually sees, when it is less than all of it: with two pages the app
     * lays the book out on a canvas wider than the screen, with doubled side margins, and the screen crops half of each
     * outer one (issue #154). Hanging punctuation and the hyphen of a broken word may then reach into the visible part
     * only. Null, as for one page, lets them use the whole margin, as the app has always done.
     */
    val visibleMarginHorizontal: Int? = null,
    /** A changed set of font files requires a new layout even when the selected family is the same. */
    val fontFilesRevision: Int = 0,
) {
    /** The engine's gamma for [contrast]. */
    internal val gamma: Double get() = GAMMAS[contrast.coerceIn(CONTRASTS)]

    /** Overrides appended to the format stylesheet, in the manner of KOReader style tweaks. */
    internal val extraCss: String
        get() = buildString {
            // The reader's face, over whatever the book asks for: a book's own `font-family` would
            // otherwise keep it, since the choice otherwise reaches only the document's root style and
            // every element that names a font asks the engine for that name first (issue #120). The
            // `!important` of a rule appended last beats the book's own rules and its inline styles.
            // Turned off, a book that names a face keeps it, and the choice covers only the rest.
            if (overrideBookFont) {
                append("* { font-family: ${quoted(fontFace)} !important; }\n")
                // Code keeps the look the format stylesheet gives it, `fb2.css`'s own monospace list.
                append("code, pre, tt, samp, kbd { font-family: \"Courier New\", \"Courier\", monospace !important; }\n")
            }
            append("body, p, li { text-align: ${textAlign.css} !important; }\n")
            paragraphSpacingPercent?.let {
                append("p { margin-top: 0 !important; margin-bottom: ${it / 100.0}em !important; }\n")
            }
            paragraphIndent?.let {
                append("p { text-indent: ${if (it) PARAGRAPH_INDENT else "0"} !important; }\n")
            }
            append(if (fullSizeFootnotes) FULL_SIZE_FOOTNOTE_CSS else FOOTNOTE_CSS)
            append(PART_TITLE_CSS)
            // A rule that matches nothing: it makes the stylesheet, and so the layout kept in the engine's
            // cache, differ with bold word starts on and off.
            if (boldWordStarts) append(".perigee-bold-word-starts { font-style: normal }\n")
            // The same for smoothing and hinting: they change the widths of the letters, but the engine leaves
            // both out of the hash it keeps a layout by, so a book laid out with other ones would be read back
            // from its cache, or kept on a change, with lines that no longer fit. The defaults add nothing.
            if (!antialiasing) append(".perigee-monochrome { font-style: normal }\n")
            if (hinting != HintingMode.Auto) append(".perigee-hinting-${hinting.engine} { font-style: normal }\n")
            // The same for the overhang allowed into the margin: the engine keeps it out of that hash as well.
            visibleMarginHorizontal?.let { append(".perigee-overhang-${overhangLimit} { font-style: normal }\n") }
        }

    /**
     * [userCss] as the owner wrote it, for the engine's sheet of the owner's (`owner_css.h`); empty when it
     * holds nothing but blanks, and the engine then has no such sheet. A change in it restyles the book.
     */
    internal val ownerCss: String get() = userCss.takeIf { it.isNotBlank() }.orEmpty()

    /** The overhang the engine allows into the side margins, in px; -1 for the whole margin. */
    internal val overhangLimit: Int get() = visibleMarginHorizontal?.coerceIn(0, maxOf(marginHorizontal, 0)) ?: -1

    companion object {
        const val DEFAULT_FONT_FACE = "Roboto"

        /** A face name as a CSS value: quoted, with the characters that would end the quoting escaped. */
        private fun quoted(face: String): String =
            "\"" + face.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

        /** Weights the engine can synthesize when the font file has no such cut. */
        val FONT_WEIGHTS = listOf(100, 200, 300, 400, 425, 450, 475, 500, 525, 550, 600, 650, 700, 800, 900, 950)

        /** Contrast steps; each is a gamma in [GAMMAS]. */
        val CONTRASTS = 0..4

        /** Gamma per contrast step. Above 1 the engine raises the coverage of glyph pixels, so strokes darken and thicken. */
        internal val GAMMAS = listOf(1.0, 1.2, 1.4, 1.6, 1.8)

        private const val PARAGRAPH_INDENT = "1.2em"

        // Which blocks are footnotes: the notes body of FB2 and the EPUB 3
        // structural semantics. A book that marks its notes in neither way keeps
        // them where the author put them.
        private val FOOTNOTES = listOf(
            "body[name=\"notes\"] section", "body[name=\"comments\"] section",
            "*[type~=\"footnote\"]", "*[type~=\"note\"]", "*[type~=\"endnote\"]", "*[type~=\"rearnote\"]",
            "*[role~=\"doc-footnote\"]", "*[role~=\"doc-endnote\"]",
        )

        // By default notes are set smaller than the text, as on paper, so that one of a few
        // lines fits under the text that cites it; the line height follows the
        // size. `-cr-only-if` keeps the size off inline matches such as the FB2
        // reference `<a type="note">`, which has its own size in fb2.css. Note
        // paragraphs get no paragraph spacing: the descendant selectors outrank
        // the bare `p` of the spacing setting.
        private val FOOTNOTE_CSS = footnoteCss("80%")

        // Notes at the size of the main text: the reader's size itself, `urem`, the engine's unit for the size
        // of the document's default font. A percentage or `em` would take whatever smaller size the book gives
        // the note's container or an ancestor of it, and `rem` the root of the book's own CSS, which a book may
        // scale (`html { font-size: 62.5% }`; crengine matches `html` to the fragment root of each EPUB file).
        // The blocks inside a note get the size as well, over the book's own rules for them; text inside those
        // blocks that the book sizes, as `sup` or `small`, keeps its size relative to them.
        private val FULL_SIZE_FOOTNOTE_CSS = footnoteCss("1urem") +
            FOOTNOTES.joinToString(", ") { "$it *" } +
            " { -cr-only-if: not-inline; font-size: 1urem !important; }\n"

        private fun footnoteCss(size: String) =
            FOOTNOTES.joinToString(", ") +
                " { -cr-hint: footnote-inpage; margin: 0 !important; -cr-only-if: not-inline; font-size: $size !important; }\n" +
                FOOTNOTES.joinToString(", ") { "$it p" } +
                " { margin-top: 0 !important; margin-bottom: 0 !important; }\n"

        /**
         * A part's title and the title of its first chapter stay on one page. `fb2.css` breaks the page
         * before every `title`, and in FB2 the part's title is followed by the section of its first chapter,
         * so the break before the chapter left the part title alone on a page of its own. Only a title that
         * opens a section right after another title loses its break; every other chapter still starts a page.
         */
        private const val PART_TITLE_CSS =
            "section title + section title { page-break-before: auto !important; }\n"
    }
}
