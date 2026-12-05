package com.vivenotes.picturereading

import com.vivenotes.data.ImportedPicture
import com.vivenotes.model.Align
import com.vivenotes.model.BlockType
import com.vivenotes.model.Mark
import com.vivenotes.model.Outline
import com.vivenotes.model.Run
import com.vivenotes.workspace.EditorDefaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    /** EM7: underlined and highlighted words keep their marks; the spaces between unlike pieces are plain. */
    @Test
    fun `words marked on the page are underlined and highlighted in the text box`() {
        val underlined = TextEmphasis(underline = true)
        val yellow = TextEmphasis(highlight = PictureHighlights.YELLOW)
        val document = PictureDocument(1000, 1000, listOf(
            paragraph(ParagraphStyle.Heading, TextPiece.Words("Human Brain", underlined)),
            paragraph(ParagraphStyle.Bullet, TextPiece.Words("Cerebellum:", yellow), TextPiece.Words("Coordination and  balance")),
            paragraph(ParagraphStyle.Body, TextPiece.Words("Let"), TextPiece.Math("f"), TextPiece.Words("be", underlined),
                TextPiece.Words("smooth", TextEmphasis(underline = true, highlight = PictureHighlights.PINK))),
        ))

        val blocks = (document.toOutlines(marks, emptyMap(), equationSize = { null }).single() as Outline.Text).blocks

        assertEquals(listOf(Run("Human Brain", marks + Mark.Underline)), blocks[0].runs)
        assertEquals(listOf(
            Run("Cerebellum:", marks + Mark.Highlight(PictureHighlights.YELLOW)),
            Run(" Coordination and balance", marks),
        ), blocks[1].runs)
        assertEquals(listOf(
            Run("Let \\(f\\) ", marks),
            Run("be", marks + Mark.Underline),
            Run(" ", marks),
            Run("smooth", marks + Mark.Underline + Mark.Highlight(PictureHighlights.PINK)),
        ), blocks[2].runs)
        assertEquals("Let \\(f\\) be smooth", blocks[2].text)
    }

    /** The marks a picture's highlights become are the editor's own highlighter inks. */
    @Test
    fun `every highlight read off a picture is one of the editor's highlighter inks`() {
        val inks = listOf(PictureHighlights.YELLOW, PictureHighlights.GREEN, PictureHighlights.BLUE,
            PictureHighlights.PINK, PictureHighlights.ORANGE, PictureHighlights.PURPLE)
        assertTrue(EditorDefaults.SUPPORTED_HIGHLIGHTS.containsAll(inks))
        assertEquals(inks.size, inks.toSet().size)
    }

    @Test
    fun `a table is a table object between text boxes, its columns in the picture's proportions`() {
        val table = PictureElement.Table(
            cells = listOf(listOf("p", "q"), listOf("T", "")),
            columnWidths = listOf(100f, 300f),
            headerRow = true,
            box = box(0, 0, 800, 200),
        )
        val document = PictureDocument(1000, 1000, listOf(
            paragraph(ParagraphStyle.Body, TextPiece.Words("Truth table")),
            table,
            paragraph(ParagraphStyle.Body, TextPiece.Words("after it")),
        ))

        val outlines = document.toOutlines(marks, emptyMap(), equationSize = { null })

        assertEquals(listOf(Outline.Text::class, Outline.Table::class, Outline.Text::class), outlines.map { it::class })
        val placed = outlines[1] as Outline.Table
        // Four fifths of the picture across: four fifths of the text's width, split one to three.
        val total = Outline.Text.DEFAULT_WIDTH * 0.8f
        assertEquals(listOf(total / 4f, total * 3f / 4f), placed.columns)
        assertEquals(total, placed.width)
        assertEquals(0f, placed.x)
        assertTrue(placed.headerRow)
        assertEquals(true, placed.borderFollowsTheme)
        assertFalse(placed.inkOnly)
        assertEquals(listOf(listOf("p", "q"), listOf("T", "")), placed.rows.map { row -> row.cells.map { it.plainText } })
        assertTrue(placed.rows.all { it.minHeight == Outline.Table.MIN_ROW_HEIGHT })
        assertTrue(placed.rows.flatMap { it.cells }.flatMap { it.blocks }.flatMap { it.runs }.all { it.marks == marks })
        assertEquals(placed.cellIds().size, placed.cellIds().toSet().size)
    }

    @Test
    fun `a table in a corner of the picture is half the text's width, no column under a table's least`() {
        val table = PictureElement.Table(listOf(listOf("a", "b")), columnWidths = listOf(5f, 95f), headerRow = false,
            box = box(0, 0, 100, 50))

        val placed = PictureDocument(1000, 1000, listOf(table)).toOutlines(marks, emptyMap(), { null }).single() as Outline.Table

        val total = Outline.Text.DEFAULT_WIDTH / 2f
        assertEquals(listOf(Outline.Table.MIN_COLUMN_WIDTH, total * 0.95f), placed.columns)
    }
}
