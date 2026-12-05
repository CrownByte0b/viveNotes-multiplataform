package com.vivenotes.picturereading

import com.vivenotes.data.ImportedPicture
import com.vivenotes.model.Align
import com.vivenotes.model.Block
import com.vivenotes.model.BlockType
import com.vivenotes.model.Mark
import com.vivenotes.model.Outline
import com.vivenotes.model.Run
import com.vivenotes.model.newId
import com.vivenotes.model.newTable

/** A formula's size on the page, in dp, as the canvas will draw it. */
data class EquationSize(val width: Float, val height: Float)

/**
 * A picture's reading as objects for a page (PR9), each at x offset from the text's left edge and
 * y zero: the canvas measures them and they are stacked in this order.
 *
 * Paragraphs that follow one another share a text box, written in [marks] (the editor's default font
 * and size); words underlined on the page are underlined, and words highlighted there are
 * highlighted in the editor's highlighter ink nearest the marker's (EM7). Inline math is written
 * `\(…\)`, as typed LaTeX is, so a wrong reading is fixed by editing it and it renders when the box
 * is not being edited. A formula on its own line is an
 * equation object, centred on the text's width and never wider than it, where the equation toolkit
 * can edit, solve and graph it; one [equationSize] cannot lay out (null) stays in the text as `\[…\]`
 * for the same reason. A figure is the stored crop from [figures], as wide on the page as it was
 * across the picture; one that was not stored is left out. A table is a table object (TB5).
 */
fun PictureDocument.toOutlines(
    marks: Set<Mark>,
    figures: Map<PictureElement.Figure, ImportedPicture>,
    equationSize: (String) -> EquationSize?,
    textWidth: Float = Outline.Text.DEFAULT_WIDTH,
): List<Outline> {
    val outlines = ArrayList<Outline>()
    val blocks = ArrayList<Block>()
    fun closeText() {
        if (blocks.isEmpty()) return
        outlines += Outline.Text(id = newId(), width = textWidth, blocks = blocks.toList())
        blocks.clear()
    }
    elements.forEach { element ->
        when (element) {
            is PictureElement.Paragraph -> blocks += Block(
                id = newId(),
                type = when (element.style) {
                    ParagraphStyle.Title -> BlockType.Heading1
                    ParagraphStyle.Heading -> BlockType.Heading2
                    ParagraphStyle.Body -> BlockType.Paragraph
                    ParagraphStyle.Bullet -> BlockType.Bullet
                },
                runs = element.pieces.runs(marks),
            )
            is PictureElement.Formula -> {
                val size = equationSize(element.latex)
                if (size == null || !size.width.isFinite() || !size.height.isFinite() || size.width <= 0f || size.height <= 0f) {
                    blocks += Block(id = newId(), align = Align.Center, runs = listOf(Run("\\[${element.latex}\\]", marks)))
                } else {
                    closeText()
                    val scale = minOf(1f, textWidth / size.width)
                    val width = (size.width * scale).coerceAtLeast(Outline.Equation.MIN_SIZE)
                    val height = (size.height * scale).coerceAtLeast(Outline.Equation.MIN_SIZE)
                    outlines += Outline.Equation(id = newId(), x = ((textWidth - width) / 2f).coerceAtLeast(0f),
                        width = width, height = height, latex = element.latex)
                }
            }
            is PictureElement.Figure -> {
                val stored = figures[element] ?: return@forEach
                closeText()
                val share = if (width > 0) element.box.width / width else 1f
                val figureWidth = (textWidth * share).coerceIn(MIN_FIGURE_WIDTH.coerceAtMost(textWidth), textWidth)
                val figureHeight = figureWidth * stored.pixelHeight / stored.pixelWidth.coerceAtLeast(1)
                outlines += Outline.Image(id = newId(), attachmentId = stored.attachmentId, width = figureWidth,
                    height = figureHeight.coerceAtLeast(Outline.Image.MIN_SIZE))
            }
            is PictureElement.Table -> {
                closeText()
                outlines += element.toTable(marks, textWidth, width)
            }
        }
    }
    closeText()
    return outlines
}

/**
 * A table read from a picture as the page's table (TB5): as wide on the page as it was across the
 * picture, but at least [MIN_TABLE_SHARE] of the text's width and never wider; its columns in the
 * picture's proportions, none narrower or wider than a table allows. Each cell is one paragraph in
 * [marks], as a text box's is, and every row starts at the smallest floor, so it is as tall as its
 * text. The head row is the table's own header, and the borders follow the theme as an imported
 * document's do.
 */
private fun PictureElement.Table.toTable(marks: Set<Mark>, textWidth: Float, pictureWidth: Int): Outline.Table {
    val share = if (pictureWidth > 0) box.width / pictureWidth else 1f
    val total = (textWidth * share).coerceIn(textWidth * MIN_TABLE_SHARE, textWidth)
    val measured = columnWidths.sum().takeIf { it > 0f }
    val widths = columnWidths.map { width ->
        (if (measured == null) total / columnWidths.size else total * width / measured)
            .coerceIn(Outline.Table.MIN_COLUMN_WIDTH, Outline.Table.MAX_COLUMN_WIDTH)
    }
    val table = newTable(columns = widths.size, rows = cells.size, rowHeight = Outline.Table.MIN_ROW_HEIGHT,
        headerRow = headerRow, borderFollowsTheme = true)
    return table.copy(
        columns = widths,
        rows = table.rows.mapIndexed { r, row ->
            row.copy(cells = row.cells.mapIndexed { c, cell ->
                val text = cells.getOrNull(r)?.getOrNull(c).orEmpty()
                cell.copy(blocks = listOf(if (text.isEmpty()) Block.empty() else Block(id = newId(), runs = listOf(Run(text, marks)))))
            })
        },
    ).withRecomputedWidth()
}

/**
 * A paragraph's pieces as runs of [marks] (EM7): [written]'s text, with each stretch of words marked
 * as it was on the page — underlined, highlighted — and the spaces between differently marked pieces
 * plain. A space between two marked alike is theirs: [joinRows] and [emphasisedWords] have already
 * made such words one piece.
 */
internal fun List<TextPiece>.runs(marks: Set<Mark>): List<Run> {
    val runs = ArrayList<Run>()
    fun add(text: String, own: Set<Mark>) {
        if (text.isEmpty()) return
        val last = runs.lastOrNull()
        if (last != null && last.marks == own) runs[runs.lastIndex] = last.copy(text = last.text + text)
        else runs += Run(text, own)
    }
    forEach { piece ->
        val text = when (piece) {
            is TextPiece.Words -> piece.text.replace(SPACES, " ").trim()
            is TextPiece.Math -> "\\(${piece.latex}\\)"
        }
        if (text.isEmpty()) return@forEach
        if (runs.isNotEmpty()) add(" ", marks)
        val emphasis = (piece as? TextPiece.Words)?.emphasis ?: TextEmphasis.None
        add(text, marks + listOfNotNull(Mark.Underline.takeIf { emphasis.underline }, emphasis.highlight?.let(Mark::Highlight)))
    }
    return runs.ifEmpty { listOf(Run("", marks)) }
}

/** A paragraph's pieces as typed text: words as read, inline formulas in `\(…\)`, single-spaced. */
internal fun List<TextPiece>.written(): String = joinToString(" ") { piece ->
    when (piece) {
        is TextPiece.Words -> piece.text
        is TextPiece.Math -> "\\(${piece.latex}\\)"
    }
}.replace(SPACES, " ").trim()

private val SPACES = Regex("[ ]{2,}")

/** A figure narrower than this on the page could not be seen for what it is. */
private const val MIN_FIGURE_WIDTH = 120f

/**
 * The narrowest a table is placed, as a share of the text's width: a truth table in a corner of a
 * whiteboard photo would otherwise come out with columns too narrow for its heads.
 */
private const val MIN_TABLE_SHARE = 0.5f
