package com.vivenotes.picturereading

import com.vivenotes.data.ImportedPicture
import com.vivenotes.model.Align
import com.vivenotes.model.BlockType
import com.vivenotes.model.Mark
import com.vivenotes.model.Outline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A reading as objects on a page (PR9). */
class PictureOutlinesTest {
    private val marks = setOf(Mark.FontSize(18), Mark.FontFamily("Inter"))
    private val anywhere = box(0, 0, 10, 10)

    private fun paragraph(style: ParagraphStyle, vararg pieces: TextPiece) = PictureElement.Paragraph(style, pieces.toList(), anywhere)

    @Test
    fun `paragraphs share a text box and a formula on its own line is an equation between them`() {
        val figure = PictureElement.Figure(box(0, 0, 500, 300), byteArrayOf(1))
        val document = PictureDocument(1000, 1000, listOf(
            paragraph(ParagraphStyle.Title, TextPiece.Words("Lecture 6")),
            paragraph(ParagraphStyle.Body, TextPiece.Words("Let"), TextPiece.Math("f"), TextPiece.Words("be continuous")),
            PictureElement.Formula("x^{2}", anywhere),
            paragraph(ParagraphStyle.Bullet, TextPiece.Words("first")),
            figure,
        ))

        val outlines = document.toOutlines(marks, mapOf(figure to ImportedPicture("sha", 800, 480)),
            equationSize = { EquationSize(100f, 40f) })

        assertEquals(listOf(Outline.Text::class, Outline.Equation::class, Outline.Text::class, Outline.Image::class),
            outlines.map { it::class })
        val first = outlines[0] as Outline.Text
        assertEquals(listOf(BlockType.Heading1, BlockType.Paragraph), first.blocks.map { it.type })
        assertEquals(listOf("Lecture 6", "Let \\(f\\) be continuous"), first.blocks.map { it.text })
        assertTrue(first.blocks.all { block -> block.runs.all { it.marks == marks } })
        assertEquals(Outline.Text.DEFAULT_WIDTH, first.width)

        val equation = outlines[1] as Outline.Equation
        assertEquals("x^{2}", equation.latex)
        assertEquals(100f, equation.width)
        assertEquals(40f, equation.height)
        assertEquals((Outline.Text.DEFAULT_WIDTH - 100f) / 2f, equation.x)

        assertEquals(listOf(BlockType.Bullet), (outlines[2] as Outline.Text).blocks.map { it.type })

        val image = outlines[3] as Outline.Image
        assertEquals("sha", image.attachmentId)
        assertEquals(Outline.Text.DEFAULT_WIDTH / 2f, image.width)
        assertEquals(image.width * 480f / 800f, image.height)
    }

    @Test
    fun `an equation wider than the text is scaled to fit it`() {
        val document = PictureDocument(1000, 1000, listOf(PictureElement.Formula("a+b", anywhere)))

        val equation = document.toOutlines(marks, emptyMap(), { EquationSize(1440f, 80f) }).single() as Outline.Equation

        assertEquals(Outline.Text.DEFAULT_WIDTH, equation.width)
        assertEquals(40f, equation.height)
        assertEquals(0f, equation.x)
    }

    /** A reading the renderer cannot lay out stays as typed LaTeX, where it can be corrected. */
    @Test
    fun `a formula that cannot be laid out stays in the text as display LaTeX`() {
        val document = PictureDocument(1000, 1000, listOf(
            paragraph(ParagraphStyle.Body, TextPiece.Words("so")),
            PictureElement.Formula("\\frac{1}{", anywhere),
            paragraph(ParagraphStyle.Body, TextPiece.Words("then")),
        ))

        val text = document.toOutlines(marks, emptyMap(), { null }).single() as Outline.Text

        assertEquals(listOf("so", "\\[\\frac{1}{\\]", "then"), text.blocks.map { it.text })
        assertEquals(Align.Center, text.blocks[1].align)
    }

    @Test
    fun `a figure that was not stored is left out`() {
        val figure = PictureElement.Figure(box(0, 0, 500, 300), null)
        val document = PictureDocument(1000, 1000, listOf(paragraph(ParagraphStyle.Body, TextPiece.Words("x")), figure))

        val outlines = document.toOutlines(marks, emptyMap(), { null })

        assertEquals(listOf(Outline.Text::class), outlines.map { it::class })
    }

    @Test
    fun `a narrow figure is still wide enough to see`() {
        val figure = PictureElement.Figure(box(0, 0, 20, 20), byteArrayOf(1))
        val document = PictureDocument(1000, 1000, listOf(figure))

        val image = document.toOutlines(marks, mapOf(figure to ImportedPicture("a", 20, 20)), { null }).single() as Outline.Image

        assertEquals(120f, image.width)
        assertEquals(120f, image.height)
    }

    @Test
    fun `typed math is written with the delimiters the text box renders`() {
        assertEquals("a \\(x_{1}\\) b \\(y\\)",
            listOf(TextPiece.Words("a"), TextPiece.Math("x_{1}"), TextPiece.Words("b"), TextPiece.Math("y")).written())
        assertEquals("cells\tapart", listOf(TextPiece.Words("cells\tapart")).written())
    }
}
