package org.evsyukov.perigee.reader

import java.nio.charset.CharacterCodingException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CssFileTest {
    @Test
    fun utf8CssKeepsLineEndingsAndTrailingNewline() {
        val css = "p {\r\n    margin: 0;\r\n}\r\n/* чтение */\r\n"

        assertEquals(css, decodeCss(css.toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun utf8BomIsRemovedBeforeTheCssText() {
        val css = "p { margin: 0; }\r\n"
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + css.toByteArray(Charsets.UTF_8)

        assertEquals(css, decodeCss(bytes))
    }

    @Test
    fun malformedUtf8IsRejected() {
        assertThrows(CharacterCodingException::class.java) { decodeCss(byteArrayOf(0xC3.toByte(), 0x28)) }
    }

    @Test
    fun importedCssCanBeCheckedBeforeItIsSaved() {
        val css = "p { margin: 0; }\r\n"

        assertTrue(CssText.balanced(decodeCss(css.toByteArray(Charsets.UTF_8))))
        assertTrue(!CssText.balanced(decodeCss("p {".toByteArray(Charsets.UTF_8))))
    }
}
