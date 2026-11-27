package com.vivenotes.picturereading

import com.vivenotes.model.ocr.TextDetection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lines into regions, rows and formula crops (PR4, PR5, PR7), and the text-or-formula call (PR6). */
class PictureLinesTest {

    private fun region(kind: LayoutKind, box: PixelBox, rank: Int = 0, score: Float = 0.8f) = LayoutRegion(kind, score, box, rank)

    @Test
    fun `a line belongs to the formula before the paragraph around it`() {
        val paragraph = region(LayoutKind.Text, box(40, 890, 890, 1020))
        val formula = region(LayoutKind.DisplayFormula, box(280, 960, 600, 1020))
        val lines = listOf(line(0, 50, 900, 870, 950), line(1, 290, 965, 590, 1015))

        val owners = lineOwners(lines, listOf(paragraph, formula))

        assertSame(paragraph, owners[0])
        assertSame(formula, owners[1])
    }

    @Test
    fun `a line mostly outside every region belongs to none, and inline formulas own nothing`() {
        val paragraph = region(LayoutKind.Text, box(0, 0, 500, 100))
        val inline = region(LayoutKind.InlineFormula, box(100, 0, 300, 100))
        val lines = listOf(line(0, 400, 10, 900, 60), line(1, 120, 10, 280, 60))

        val owners = lineOwners(lines, listOf(paragraph, inline))

        assertNull(owners[0])
        assertSame(paragraph, owners[1])
    }

    @Test
    fun `the smaller of two regions of one kind owns the line`() {
        val outer = region(LayoutKind.Text, box(0, 0, 1000, 1000))
        val inner = region(LayoutKind.Text, box(0, 0, 500, 100))

        assertSame(inner, lineOwners(listOf(line(0, 10, 10, 400, 50)), listOf(outer, inner))[0])
    }

    @Test
    fun `fragments of one line make one row, read left to right`() {
        val rows = pictureRows(listOf(
            line(0, 600, 102, 900, 140),
            line(1, 10, 100, 500, 138),
            line(2, 10, 160, 800, 198),
        ))

        assertEquals(listOf(listOf(1, 0), listOf(2)), rows.map { row -> row.map { it.index } })
    }

    /** The prototype's rows grew with every fragment and swallowed the line below a tall one. */
    @Test
    fun `a tall fragment does not pull the next line into its row`() {
        val rows = pictureRows(listOf(
            line(0, 10, 100, 400, 140),
            line(1, 420, 95, 470, 175),
            line(2, 10, 150, 400, 190),
        ))

        assertEquals(listOf(listOf(0, 1), listOf(2)), rows.map { row -> row.map { it.index } })
    }

    @Test
    fun `two lines that overlap across are two rows even when their centres are close`() {
        val rows = pictureRows(listOf(line(0, 10, 100, 400, 140), line(1, 20, 110, 390, 150)))

        assertEquals(2, rows.size)
    }

    @Test
    fun `a slanted line keeps its fragments together`() {
        // A photographed line at about 2 degrees, cut in two by a wide gap.
        val left = PictureLine(0, TextDetection.Quad(listOf(TextDetection.Point(10f, 100f),
            TextDetection.Point(400f, 114f), TextDetection.Point(400f, 154f), TextDetection.Point(10f, 140f)), 0.9f))
        val right = PictureLine(1, TextDetection.Quad(listOf(TextDetection.Point(500f, 117f),
            TextDetection.Point(800f, 128f), TextDetection.Point(800f, 168f), TextDetection.Point(500f, 157f)), 0.9f))

        assertEquals(listOf(listOf(0, 1)), pictureRows(listOf(right, left)).map { row -> row.map { it.index } })
    }

    /** g027: `J[x] = ∫ L(t, x(t), ẋ(t)) dt` with t₂ above and t₁ below the integral, both cut off by the box. */
    @Test
    fun `a formula's crop takes its limits and the left-hand side beside it`() {
        val seed = box(268, 315, 907, 384)
        val upper = line(0, 330, 280, 370, 312)
        val lower = line(1, 320, 386, 360, 420)
        val leftSide = line(2, 160, 318, 255, 380)

        val (crop, taken) = formulaCrop(seed, emptyList(), listOf(upper, lower, leftSide))

        assertEquals(setOf(0, 1, 2), taken.map { it.index }.toSet())
        assertEquals(box(160, 280, 907, 420), crop)
    }

    /** g041: equations stacked a line apart. Growing into the next one reads two formulas as one. */
    @Test
    fun `a formula's crop never grows into the taller formula below it`() {
        val seed = box(500, 380, 2490, 630)
        val next = line(0, 10, 640, 2700, 1000)
        val wideAbove = line(1, 180, 300, 2300, 370)

        val (crop, taken) = formulaCrop(seed, emptyList(), listOf(next, wideAbove))

        assertTrue(taken.isEmpty())
        assertEquals(seed, crop)
    }

    @Test
    fun `a formula's crop leaves lines further away than its limits would be`() {
        val seed = box(300, 300, 700, 360)
        val far = line(0, 400, 200, 440, 230)

        assertTrue(formulaCrop(seed, emptyList(), listOf(far)).second.isEmpty())
    }

    /** g027 as the detector boxed it: t₂ over the formula's top edge, t₁ over its bottom, both as tall as it. */
    @Test
    fun `limits lapping over the formula's edges are taken even when as tall as it`() {
        val seed = box(269, 315, 907, 384)
        val upper = line(0, 430, 271, 503, 350)
        val lower = line(1, 386, 371, 451, 434)

        val (crop, taken) = formulaCrop(seed, emptyList(), listOf(upper, lower))

        assertEquals(setOf(0, 1), taken.map { it.index }.toSet())
        assertEquals(box(269, 271, 907, 434), crop)
    }

    @Test
    fun `sentences read as prose, formulas and labels do not`() {
        assertTrue(readsAsProse("To find dy/dx, we use the product Rule for"))
        assertFalse(readsAsProse("y = 1/x tan(1/x) log(1/x) as follows:"))
        assertFalse(readsAsProse("dy ="))
        assertFalse(readsAsProse("for all x"))
    }

    @Test
    fun `a decoder stuck in a loop is told from a long formula`() {
        assertTrue(isLoopingLatex("\\frac{a}{b}" + " \\! ".repeat(40)))
        assertTrue(isLoopingLatex("\\cos ^ { \\circ } \\theta ".repeat(8)))
        assertFalse(isLoopingLatex("\\frac { d y } { d x } = \\log ( x ) [ \\frac { \\tan ( \\frac { 1 } { x } ) } { x ^ { 2 } } " +
            "+ \\frac { \\sec ^ { 2 } ( \\frac { 1 } { x } ) } { x ^ { 3 } } ] - \\frac { \\tan ( \\frac { 1 } { x } ) } { x ^ { 2 } }"))
        assertFalse(isLoopingLatex("x^{2}"))
    }

    /** The real app's g027: `δJ(x;h) = 0 ∀h` came back as `… = 0 \eqno k`, which RaTeX cannot lay out. */
    @Test
    fun `equation numbering is taken off a reading`() {
        assertEquals("\\delta ( x ; h ) = 0", withoutNumbering("\\delta ( x ; h ) = 0 \\eqno k"))
        assertEquals("a=b", withoutNumbering("a=b \\tag{1}"))
        assertEquals("a=b", withoutNumbering("a=b \\tag*{(1)}"))
        assertEquals("x^{2}", withoutNumbering("\\label{eq:one} x^{2}"))
        assertEquals("x", withoutNumbering("x \\nonumber"))
        assertEquals("", withoutNumbering("\\leqno (3) y"))
        // Commands that merely start the same way are formulas, not numbers.
        assertEquals("a \\equiv b \\notagged", withoutNumbering("a \\equiv b \\notagged"))
    }

    @Test
    fun `prose with symbols in it is words`() {
        assertFalse(isFormulaRow("To make life easier, we take logarithms:", 1f))
        assertFalse(isFormulaRow("Can you train a vision model / multimodal model on", 1f))
        assertFalse(isFormulaRow("Lecture 6. ENEE664 Spg 04", 1f))
        assertFalse(isFormulaRow("Whiteboard → Handwriting", 1f))
        assertFalse(isFormulaRow("A1 → JOB", 1f))
    }

    @Test
    fun `an equation is a formula, even with a function name or a word in it`() {
        assertTrue(isFormulaRow("y=sin(x tanx)(1)(1-x2-x4)10", 1f))
        assertTrue(isFormulaRow("δJ(x;h) = 0 ∀h", 1f))
        assertTrue(isFormulaRow("logy = log(sin(x)) + log(1-10x-x2)", 1f))
        assertTrue(isFormulaRow("x → 0", 1f))
        assertTrue(isFormulaRow("x = 2 then", 1f))
    }

    @Test
    fun `a tall row with a symbol is a formula, a short reading never is`() {
        // A fraction reads as stacked pieces the recognizer makes little of; its height gives it away.
        assertTrue(isFormulaRow("dx Total (", 2f))
        assertFalse(isFormulaRow("dx Total (", 1f))
        assertTrue(isFormulaRow("dy dx 1", 1f))
        assertFalse(isFormulaRow("t2", 1f))
        assertFalse(isFormulaRow("", 3f))
    }
}
