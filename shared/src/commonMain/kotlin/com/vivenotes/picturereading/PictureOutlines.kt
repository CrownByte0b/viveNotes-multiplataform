package com.vivenotes.picturereading

import com.vivenotes.data.ImportedPicture
import com.vivenotes.model.Align
import com.vivenotes.model.Block
import com.vivenotes.model.BlockType
import com.vivenotes.model.Mark
import com.vivenotes.model.Outline
import com.vivenotes.model.Run
import com.vivenotes.model.newId

/** A formula's size on the page, in dp, as the canvas will draw it. */
data class EquationSize(val width: Float, val height: Float)

/**
 * A picture's reading as objects for a page (PR9), each at x offset from the text's left edge and
 * y zero: the canvas measures them and they are stacked in this order.
 *
 * Paragraphs that follow one another share a text box, written in [marks] (the editor's default font
 * and size). Inline math is written `\(…\)`, as typed LaTeX is, so a wrong reading is fixed by
 * editing it and it renders when the box is not being edited. A formula on its own line is an
 * equation object, centred on the text's width and never wider than it, where the equation toolkit
 * can edit, solve and graph it; one [equationSize] cannot lay out (null) stays in the text as `\[…\]`
 * for the same reason. A figure is the stored crop from [figures], as wide on the page as it was
 * across the picture; one that was not stored is left out.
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
                runs = listOf(Run(element.pieces.written(), marks)),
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
        }
    }
    closeText()
    return outlines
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
