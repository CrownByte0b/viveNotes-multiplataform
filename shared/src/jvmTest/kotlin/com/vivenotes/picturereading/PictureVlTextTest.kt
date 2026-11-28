package com.vivenotes.picturereading

import org.junit.Assert.assertEquals
import org.junit.Test

/** What PaddleOCR-VL writes, read (VL1): spotted lines, OTSL tables, wrapped formulas. */
class PictureVlTextTest {
    private fun corners(vararg values: Int) = values.joinToString("") { "<|LOC_$it|>" }

    @Test
    fun `a spotted line's corners come off the 1000 grid into the picture's pixels`() {
        val answer = "PIZZA!" + corners(462, 269, 643, 269, 643, 336, 462, 336) + "\n" +
            "no corners at all\n" + corners(1, 2, 3, 4, 5, 6, 7, 8) + "\n" + "half" + corners(1, 2, 3)

        val lines = spottedLines(answer, width = 2000, height = 1000)

        assertEquals(listOf("PIZZA!"), lines.map { it.text })
        val quad = lines.single().quad
        assertEquals(listOf(924f to 269f, 1286f to 269f, 1286f to 336f, 924f to 336f), quad.corners.map { it.x to it.y })
    }

    @Test
    fun `math written between dollars is written as a text box writes it, and the end token goes`() {
        val answer = "\$\\rightarrow\$ Whiteboard \$x\$ costs \\\$5, \$\$y\$\$" + corners(0, 0, 1000, 0, 1000, 10, 0, 10) + "</s>"

        assertEquals("\\(\\rightarrow\\) Whiteboard \\(x\\) costs \\\$5, \$\$y\$\$", spottedLines(answer, 100, 100).single().text)
    }

    @Test
    fun `otsl rows keep cells in their columns, spans as empty slots, and lose what is empty`() {
        assertEquals(listOf(listOf("p", "q"), listOf("T", "")),
            otslRows("<fcel>p<fcel>q<lcel><nl><fcel>T<ecel><ecel><nl><ecel><ecel><ecel><nl></s>"))
        assertEquals(listOf(listOf("a", "b"), listOf("c", "")), otslRows("<fcel>a<fcel>b<nl><fcel>c"))
        assertEquals(listOf(listOf("x", "\\(\\frac{1}{2}\\)")), otslRows("<fcel> x <fcel>\\(\\frac{1}{2}\\)<nl>"))
        assertEquals(emptyList<List<String>>(), otslRows("no table here"))
    }

    @Test
    fun `a formula answer loses the delimiters around it`() {
        assertEquals("x^{2}", unwrappedLatex("\\[x^{2}\\]"))
        assertEquals("a+b", unwrappedLatex("$$ a+b $$"))
        assertEquals("b", unwrappedLatex("\\( b \\)"))
        assertEquals("c", unwrappedLatex("\$c\$"))
        assertEquals("y=1", unwrappedLatex("y=1</s>"))
    }
}
