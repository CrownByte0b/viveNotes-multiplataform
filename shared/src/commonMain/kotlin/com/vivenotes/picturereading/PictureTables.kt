package com.vivenotes.picturereading

import com.vivenotes.model.Outline

/**
 * A table its reader read whole (VL2) as a table the page can hold: empty rows and columns dropped,
 * one column or past the table's caps refused (null). A reader that reads cells gives no column
 * widths, so each column is as wide as its longest cell's text asks, within limits.
 */
internal fun readTableCells(cells: List<List<String>>, box: PixelBox): PictureElement.Table? {
    val width = cells.maxOfOrNull { it.size } ?: 0
    val rows = cells.map { it + List(width - it.size) { "" } }.filter { row -> row.any(String::isNotBlank) }
    val kept = (0 until width).filter { column -> rows.any { it[column].isNotBlank() } }
    if (rows.isEmpty() || kept.size < MIN_COLUMNS) return null
    if (kept.size > Outline.Table.MAX_COLUMNS || rows.size > Outline.Table.MAX_ROWS ||
        kept.size * rows.size > Outline.Table.MAX_CELLS) return null
    val text = rows.map { row -> kept.map { row[it].trim() } }
    val widths = kept.indices.map { column ->
        text.maxOf { it[column].length }.coerceIn(READ_COLUMN_MIN_CHARACTERS, READ_COLUMN_MAX_CHARACTERS).toFloat()
    }
    return PictureElement.Table(cells = text, columnWidths = widths, headerRow = false, box = box)
}

private const val MIN_COLUMNS = 2

/** A read table's columns are sized by their longest cell, as if each character were as wide, between these. */
private const val READ_COLUMN_MIN_CHARACTERS = 3
private const val READ_COLUMN_MAX_CHARACTERS = 30
