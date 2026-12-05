package com.vivenotes.picturereading

import kotlin.test.*

/**
 * The formula-reading regexes on every target. `RegexOption.DOT_MATCHES_ALL` is JVM-only and broke
 * the JS build of commonMain; these run on JVM, JS and Wasm, with line breaks inside the readings.
 */
class PictureFormulaTextTest {
    @Test
    fun equationNumberingIsTakenOffAcrossLineBreaks() {
        assertEquals("a=b", withoutNumbering("a=b \\eqno (1)\n(2)"))
        assertEquals("x", withoutNumbering("x \\leqno\r\nk"))
        assertEquals("\\delta ( x ; h ) = 0", withoutNumbering("\\delta ( x ; h ) = 0 \\eqno k"))
        assertEquals("a \\equiv b", withoutNumbering("a \\equiv b"))
    }

    /** The braces once made this regex a syntax error on JS, whose RegExp gets the `u` flag. */
    @Test
    fun tagsLabelsAndNoNumberCommandsAreTakenOff() {
        assertEquals("a=b", withoutNumbering("a=b \\tag{1}"))
        assertEquals("a=b", withoutNumbering("a=b \\tag*{(1)}"))
        assertEquals("x^{2}", withoutNumbering("\\label{eq:one} x^{2}"))
        assertEquals("x", withoutNumbering("x \\notag"))
        assertEquals("a \\equiv b \\notagged", withoutNumbering("a \\equiv b \\notagged"))
    }

    @Test
    fun aWholeFormulaMaySpanLines() {
        assertTrue(isWholeFormula("\\(x^{2}\\)"))
        assertTrue(isWholeFormula("  \\(a = b\n+ c\\)  "))
        assertTrue(isWholeFormula("\\(\\begin{aligned}\na &= b \\\\\nc &= d\n\\end{aligned}\\)"))
    }

    @Test
    fun textAroundOrBetweenFormulasIsNotOneFormula() {
        assertFalse(isWholeFormula("so \\(x\\) holds"))
        assertFalse(isWholeFormula("\\(x\\) and\n\\(y\\)"))
        assertFalse(isWholeFormula("\\(x\\)\ntext"))
        assertFalse(isWholeFormula("T F T"))
    }
}
