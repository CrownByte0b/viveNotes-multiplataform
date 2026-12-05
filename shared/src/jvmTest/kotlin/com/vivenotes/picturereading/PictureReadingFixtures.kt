package com.vivenotes.picturereading

import com.vivenotes.model.ocr.TextDetection

/** An axis-aligned detector quad over [box], corners clockwise from the top-left. */
internal fun quad(box: PixelBox): TextDetection.Quad = TextDetection.Quad(
    listOf(
        TextDetection.Point(box.left, box.top), TextDetection.Point(box.right, box.top),
        TextDetection.Point(box.right, box.bottom), TextDetection.Point(box.left, box.bottom),
    ),
    0.9f,
)

internal fun box(left: Number, top: Number, right: Number, bottom: Number) =
    PixelBox(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())

internal fun line(index: Int, left: Number, top: Number, right: Number, bottom: Number) =
    PictureLine(index, quad(box(left, top, right, bottom)))

internal fun detection(label: String, score: Float, box: PixelBox, rank: Int): LayoutDetection {
    val id = LAYOUT_CLASSES.indexOfFirst { it.first == label }
    require(id >= 0) { "no class $label" }
    return LayoutDetection(id, score, box, rank)
}

/** Edges spread evenly over the text: each character as wide as the next. */
internal fun evenEdges(text: String): FloatArray = FloatArray(text.length + 1) { it.toFloat() / text.length.coerceAtLeast(1) }

/**
 * A recognizer answered from tables: the detector's lines and what each reads as, the layout rows,
 * what a formula crop reads as, the cells a table region reads as (none by default: a reader
 * that does not read tables whole), and how a line's characters were marked (none by default).
 * It records what it was asked for.
 */
internal class TableRecognizer(
    private val lineTexts: List<Pair<PixelBox, String>>,
    private val regions: List<LayoutDetection>? = null,
    override val formulasAvailable: Boolean = true,
    override val width: Int = 1000,
    override val height: Int = 1000,
    private val edges: (String) -> FloatArray = ::evenEdges,
    private val formula: (PixelBox) -> String = { "x^{2}" },
    private val cells: (PixelBox) -> List<List<String>>? = { null },
    override val inlineMathInText: Boolean = false,
    private val emphasis: (String) -> List<TextEmphasis>? = { null },
) : PictureRecognizer {
    val read = mutableListOf<String>()
    val tables = mutableListOf<PixelBox>()
    var masks: List<PixelBox> = emptyList()
    val formulas = mutableListOf<PixelBox>()
    val crops = mutableListOf<PixelBox>()

    override suspend fun layout(): List<LayoutDetection>? = regions

    override suspend fun lines(): List<TextDetection.Quad> = lineTexts.map { quad(it.first) }

    override suspend fun readLines(lines: List<PictureLine>, masks: List<PixelBox>, onRead: () -> Unit): List<LineText?> {
        this.masks = masks
        return lines.map { line ->
            onRead()
            val text = lineTexts[line.index].second
            read += text
            LineText(text, 0.9f, edges(text))
        }
    }

    override suspend fun emphasis(lines: List<PictureLine>, readings: List<LineText?>): List<List<TextEmphasis>?> =
        readings.map { reading -> reading?.let { emphasis(it.text) } }

    override suspend fun readFormula(box: PixelBox): String {
        formulas += box
        return formula(box)
    }

    override suspend fun tableCells(box: PixelBox): List<List<String>>? {
        tables += box
        return cells(box)
    }

    override suspend fun crop(box: PixelBox): ByteArray {
        crops += box
        return byteArrayOf(1, 2, 3)
    }
}

/**
 * [text]'s characters marked as [marked] says: each stretch, where it first appears in the text,
 * with its emphasis; the rest plain.
 */
internal fun marked(text: String, vararg marked: Pair<String, TextEmphasis>): List<TextEmphasis> {
    val emphasis = MutableList(text.length) { TextEmphasis.None }
    marked.forEach { (stretch, marks) ->
        val at = text.indexOf(stretch)
        require(at >= 0) { "no \"$stretch\" in \"$text\"" }
        for (index in at until at + stretch.length) emphasis[index] = marks
    }
    return emphasis
}
