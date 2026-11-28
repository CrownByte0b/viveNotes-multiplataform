package com.vivenotes.picturereading

import com.vivenotes.model.Outline
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * One cell of a table's grid: the row and column it starts at, how many of each it covers, and where
 * it is in the picture's pixels.
 */
data class TableCellBox(val row: Int, val column: Int, val rowSpan: Int, val columnSpan: Int, val box: PixelBox)

/**
 * A table's grid as the structure model wrote it (TB2): [rows] by [columns] slots, the [cells] that
 * fill them, and how many rows at the top it put in the table's head.
 */
data class TableStructure(val rows: Int, val columns: Int, val cells: List<TableCellBox>, val headerRows: Int)

/**
 * SLANet+'s answer as a grid: its HTML tokens in order, and one box per cell token (`<td></td>` or
 * `<td`) in the same order. A span stretches its cell over the slots to its right and below; the
 * next cell of a row starts in the first slot no earlier cell covers, as an HTML table's does.
 * Null when the tokens hold no cell.
 *
 * A cell whose box is missing (more cell tokens than boxes) still takes its slots, so the cells
 * after it keep their places; it is left out of [TableStructure.cells], and nothing is read into it.
 */
fun tableStructureOf(tokens: List<String>, boxes: List<PixelBox>): TableStructure? {
    class Span(val box: PixelBox?) {
        var columns = 1
        var rows = 1
    }
    val rows = ArrayList<MutableList<Span>>()
    val headed = HashSet<Int>()
    var inHead = false
    var next = 0
    tokens.forEach { token ->
        when {
            token == "<thead>" -> inHead = true
            token == "</thead>" -> inHead = false
            token == "<tr>" -> {
                if (inHead) headed += rows.size
                rows.add(ArrayList())
            }
            token == "<td></td>" || token == "<td" -> {
                if (rows.isEmpty()) rows.add(ArrayList())
                rows.last() += Span(boxes.getOrNull(next++))
            }
            token.startsWith(" colspan=") -> spanValue(token)?.let { value -> rows.lastOrNull()?.lastOrNull()?.columns = value }
            token.startsWith(" rowspan=") -> spanValue(token)?.let { value -> rows.lastOrNull()?.lastOrNull()?.rows = value }
        }
    }
    if (rows.none { it.isNotEmpty() }) return null
    val taken = HashSet<Pair<Int, Int>>()
    val cells = ArrayList<TableCellBox>()
    var rowCount = 0
    var columnCount = 0
    rows.forEachIndexed { row, spans ->
        var column = 0
        spans.forEach { span ->
            while (row to column in taken) column++
            for (r in row until row + span.rows) for (c in column until column + span.columns) taken += r to c
            span.box?.let { cells += TableCellBox(row, column, span.rows, span.columns, it) }
            rowCount = max(rowCount, row + span.rows)
            columnCount = max(columnCount, column + span.columns)
            column += span.columns
        }
    }
    val headerRows = generateSequence(0) { it + 1 }.takeWhile { it in headed }.count()
    return TableStructure(max(rowCount, rows.size), columnCount, cells, headerRows)
}

private fun spanValue(token: String): Int? =
    token.substringAfter('"').substringBefore('"').toIntOrNull()?.takeIf { it in 1..MAX_SPAN }

/** What a table region read as, with its grid. */
internal sealed interface TableReading {
    /** A table the page can hold. */
    data class Grid(val table: PictureElement.Table) : TableReading

    /**
     * Not a table after all: most of its rows are a sentence alone in one cell. A page of ruled
     * notes is a "table" to the layout model, and its structure is one wide column of lines.
     */
    data object Prose : TableReading

    /** A grid the page's table cannot hold: one column, nothing in it, or past the table's caps. */
    data object Unusable : TableReading
}

/**
 * A table region's [lines] read into [structure]'s cells (TB4).
 *
 * Each character goes to the cell its centre is in — the cell whose box holds it, or the nearest
 * cell when none does — by its edge along the line, so one detector line that runs across two cells
 * (a truth table's `T  F` read as one strip, or a column of letters read down the page) is shared
 * between them. A word of [WHOLE_WORD] or more characters with lower-case letters in it stays whole,
 * in the cell most of it is in: the structure model's boxes are a few pixels off, and a label that
 * runs past its cell's edge is not two cells' text ("Benz" | "ylbromide"). Numbers and capitals are
 * split by cell however long the run — a chalk multiplication grid reads "1618202224" across five
 * cells — and so is a line written down the page, a column of a truth table read as one strip. A line without edges goes
 * whole to the cell its centre is in. A cell's pieces are set in rows down the cell and left to
 * right, joined with spaces.
 *
 * A cell that covers several slots is written in its first; this app's table has no merged cells.
 * Rows and columns with nothing in them are dropped.
 */
internal fun readTable(
    structure: TableStructure,
    region: PixelBox,
    lines: List<PictureLine>,
    textOf: Map<Int, LineText>,
): TableReading {
    val cells = structure.cells
    if (cells.isEmpty()) return TableReading.Unusable
    val pieces = HashMap<TableCellBox, MutableList<CellPiece>>()
    lines.forEach { line ->
        val reading = textOf[line.index] ?: return@forEach
        val text = reading.text
        if (text.isBlank()) return@forEach
        val corners = line.quad.readingCorners
        val startX = (corners[0].x + corners[3].x) / 2f
        val startY = (corners[0].y + corners[3].y) / 2f
        val endX = (corners[1].x + corners[2].x) / 2f
        val endY = (corners[1].y + corners[2].y) / 2f
        fun along(fraction: Float) = startX + (endX - startX) * fraction to startY + (endY - startY) * fraction
        val edges = reading.edges
        if (edges.size != text.length + 1) {
            val (x, y) = along(0.5f)
            pieces.getOrPut(cellAt(cells, x, y)) { ArrayList() } += CellPiece(text.trim(), x, y, line.lineHeight)
            return@forEach
        }
        val owners = arrayOfNulls<TableCellBox>(text.length)
        val points = arrayOfNulls<Pair<Float, Float>>(text.length)
        text.forEachIndexed { index, character ->
            if (character.isWhitespace()) return@forEachIndexed
            val point = along((edges[index] + edges[index + 1]) / 2f)
            points[index] = point
            owners[index] = cellAt(cells, point.first, point.second)
        }
        if (line.quad.width >= line.quad.height) {
            WORD_RUN.findAll(text).filter { word ->
                word.value.length >= WHOLE_WORD && word.value.count { it.isLowerCase() } >= WORD_LOWER_CASE
            }.forEach { word ->
                val majority = word.range.mapNotNull { owners[it] }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
                word.range.forEach { owners[it] = majority }
            }
        }
        // Runs of characters in one cell; a space goes with the run it is in and never starts one.
        var cell: TableCellBox? = null
        val run = StringBuilder()
        var runX = 0f
        var runY = 0f
        fun flush() {
            val owner = cell ?: return
            val written = run.toString().trim()
            if (written.isNotEmpty()) pieces.getOrPut(owner) { ArrayList() } += CellPiece(written, runX, runY, line.lineHeight)
            run.clear()
        }
        text.forEachIndexed { index, character ->
            if (character.isWhitespace()) {
                run.append(character)
                return@forEachIndexed
            }
            val (x, y) = points[index]!!
            val here = owners[index]
            if (here !== cell) {
                flush()
                cell = here
                runX = x
                runY = y
            }
            run.append(character)
        }
        flush()
    }

    val grid = Array(structure.rows) { arrayOfNulls<String>(structure.columns) }
    pieces.forEach { (cell, inCell) ->
        if (cell.row < structure.rows && cell.column < structure.columns) grid[cell.row][cell.column] = cellText(inCell)
    }
    // Cells three lines deep, many of them, are rows the grid did not find: a whiteboard's whole
    // truth table in a structure of two rows.
    val stacked = pieces.values.count { inCell -> cellRows(inCell).size >= STACKED_ROWS }
    if (stacked * STACKED_SHARE > pieces.size) return TableReading.Unusable
    val keptRows = (0 until structure.rows).filter { row -> grid[row].any { !it.isNullOrBlank() } }
    val keptColumns = (0 until structure.columns).filter { column -> keptRows.any { !grid[it][column].isNullOrBlank() } }
    if (keptRows.isEmpty()) return TableReading.Unusable
    val text = keptRows.map { row -> keptColumns.map { column -> grid[row][column].orEmpty() } }

    // A sentence, or any long line, alone on its row is a line of notes rather than a cell; a
    // table of them is a ruled page.
    val proseRows = text.count { row ->
        row.count(String::isNotBlank) == 1 && row.first(String::isNotBlank).let { alone ->
            readsAsProse(alone) || alone.count { !it.isWhitespace() } >= LONG_LINE
        }
    }
    if (proseRows * 2 > text.size) return TableReading.Prose
    if (keptColumns.size < MIN_COLUMNS) return TableReading.Unusable
    if (keptColumns.size > Outline.Table.MAX_COLUMNS || keptRows.size > Outline.Table.MAX_ROWS ||
        keptColumns.size * keptRows.size > Outline.Table.MAX_CELLS) return TableReading.Unusable

    val widths = keptColumns.map { column ->
        cells.filter { it.column == column && it.columnSpan == 1 }.map { it.box.width }.medianOrNull()
            ?: (region.width / structure.columns.coerceAtLeast(1))
    }
    val bounds = cells.map { it.box }.reduce(PixelBox::union)
    return TableReading.Grid(PictureElement.Table(
        cells = text,
        columnWidths = widths,
        headerRow = keptRows.first() < structure.headerRows,
        box = bounds,
    ))
}

/**
 * A table its reader read whole (VL2) as a table the page can hold: empty rows and columns dropped,
 * one column or past the table's caps refused. A reader that reads cells gives no column widths, so
 * each column is as wide as its longest cell's text asks, within limits.
 */
internal fun readTableCells(cells: List<List<String>>, box: PixelBox): TableReading {
    val width = cells.maxOfOrNull { it.size } ?: 0
    val rows = cells.map { it + List(width - it.size) { "" } }.filter { row -> row.any(String::isNotBlank) }
    val kept = (0 until width).filter { column -> rows.any { it[column].isNotBlank() } }
    if (rows.isEmpty() || kept.size < MIN_COLUMNS) return TableReading.Unusable
    if (kept.size > Outline.Table.MAX_COLUMNS || rows.size > Outline.Table.MAX_ROWS ||
        kept.size * rows.size > Outline.Table.MAX_CELLS) return TableReading.Unusable
    val text = rows.map { row -> kept.map { row[it].trim() } }
    val widths = kept.indices.map { column ->
        text.maxOf { it[column].length }.coerceIn(READ_COLUMN_MIN_CHARACTERS, READ_COLUMN_MAX_CHARACTERS).toFloat()
    }
    return TableReading.Grid(PictureElement.Table(cells = text, columnWidths = widths, headerRow = false, box = box))
}

/** A run of one line's characters in one cell: what it says, where it starts, and how tall its line is. */
private class CellPiece(val text: String, val x: Float, val y: Float, val height: Float)

/** A cell's pieces in rows down the cell by their centres. */
private fun cellRows(pieces: List<CellPiece>): List<List<CellPiece>> {
    val rows = ArrayList<MutableList<CellPiece>>()
    pieces.sortedBy { it.y }.forEach { piece ->
        val row = rows.lastOrNull()?.takeIf { row ->
            val first = row.first()
            abs(piece.y - first.y) <= ROW_TOLERANCE * min(piece.height, first.height)
        }
        if (row == null) rows += mutableListOf(piece) else row += piece
    }
    return rows
}

/** A cell's pieces as its text: rows down the cell, each left to right. */
private fun cellText(pieces: List<CellPiece>): String {
    val written = cellRows(pieces).map { row -> listOf<TextPiece>(TextPiece.Words(row.sortedBy { it.x }.joinToString(" ") { it.text })) }
    return joinRows(written).joinToString(" ") { (it as TextPiece.Words).text }.trim()
}

/** The cell whose box holds the point, the smallest if several do; otherwise the nearest. */
private fun cellAt(cells: List<TableCellBox>, x: Float, y: Float): TableCellBox =
    cells.filter { x >= it.box.left && x <= it.box.right && y >= it.box.top && y <= it.box.bottom }
        .minByOrNull { it.box.area }
        ?: cells.minBy { cell ->
            val dx = max(max(cell.box.left - x, x - cell.box.right), 0f)
            val dy = max(max(cell.box.top - y, y - cell.box.bottom), 0f)
            dx * dx + dy * dy
        }

private fun List<Float>.medianOrNull(): Float? = if (isEmpty()) null else sorted()[size / 2]

/** The structure model writes spans of up to 20. */
private const val MAX_SPAN = 20
private const val MIN_COLUMNS = 2

/** A read table's columns are sized by their longest cell, as if each character were as wide, between these. */
private const val READ_COLUMN_MIN_CHARACTERS = 3
private const val READ_COLUMN_MAX_CHARACTERS = 30

/** A word this long along a line stays in one cell; a shorter one (`TF`, `00`) may be two cells' letters. */
private const val WHOLE_WORD = 4
private const val WORD_LOWER_CASE = 2
private val WORD_RUN = Regex("\\S+")

/** A line this long alone on its row, in non-space characters, is notes rather than a cell. */
private const val LONG_LINE = 15

/** A cell this many lines deep is stacked; a grid with more than a third of its cells so has missed rows. */
private const val STACKED_ROWS = 3
private const val STACKED_SHARE = 3
private const val ROW_TOLERANCE = 0.5f
