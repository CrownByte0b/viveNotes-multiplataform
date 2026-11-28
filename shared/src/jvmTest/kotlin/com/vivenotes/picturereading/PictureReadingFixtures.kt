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
 * what a formula crop reads as, and the grid a table region has (none by default: no table model).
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
    private val grid: (PixelBox) -> TableStructure? = { null },
    private val cells: (PixelBox) -> List<List<String>>? = { null },
    override val inlineMathInText: Boolean = false,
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

    override suspend fun readFormula(box: PixelBox): String {
        formulas += box
        return formula(box)
    }

    override suspend fun table(box: PixelBox): TableStructure? {
        tables += box
        return grid(box)
    }

    override suspend fun tableCells(box: PixelBox): List<List<String>>? = cells(box)

    override suspend fun crop(box: PixelBox): ByteArray {
        crops += box
        return byteArrayOf(1, 2, 3)
    }
}

/**
 * A grid of [rows] by [columns] cells tiling [box] evenly, as the structure model would give for a
 * plain ruled table, the first [headerRows] in its head.
 */
internal fun evenGrid(box: PixelBox, rows: Int, columns: Int, headerRows: Int = 0): TableStructure {
    val width = box.width / columns
    val height = box.height / rows
    return TableStructure(rows, columns, (0 until rows).flatMap { row ->
        (0 until columns).map { column ->
            TableCellBox(row, column, 1, 1, PixelBox(box.left + column * width, box.top + row * height,
                box.left + (column + 1) * width, box.top + (row + 1) * height))
        }
    }, headerRows)
}
