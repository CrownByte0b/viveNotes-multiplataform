package com.vivenotes.picturereading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A table's grid from the structure model's tokens (TB2), and a table region's lines read into it
 * (TB4). The cases are the ones the samples met: truth tables whose columns the detector read as one
 * strip, labels that run past their cell, a ruled notebook page the layout model called a table.
 */
class PictureTablesTest {

    // --- The grid from the tokens ---

    private fun cellBox(index: Int) = box(index * 10, 0, index * 10 + 9, 9)

    @Test
    fun `rows and cells in order make the grid, and the head's rows are counted`() {
        val tokens = listOf("<thead>", "<tr>", "<td></td>", "<td></td>", "<td></td>", "</tr>", "</thead>",
            "<tbody>", "<tr>", "<td></td>", "<td></td>", "<td></td>", "</tr>", "</tbody>")

        val structure = tableStructureOf(tokens, List(6, ::cellBox))!!

        assertEquals(2, structure.rows)
        assertEquals(3, structure.columns)
        assertEquals(1, structure.headerRows)
        assertEquals(listOf(0 to 0, 0 to 1, 0 to 2, 1 to 0, 1 to 1, 1 to 2), structure.cells.map { it.row to it.column })
        assertEquals(List(6, ::cellBox), structure.cells.map { it.box })
    }

    @Test
    fun `a span takes the slots to its right and below, and the next cell starts after them`() {
        val tokens = listOf(
            "<tr>", "<td", " colspan=\"2\"", ">", "</td>", "<td></td>", "</tr>",
            "<tr>", "<td", " rowspan=\"2\"", ">", "</td>", "<td></td>", "<td></td>", "</tr>",
            "<tr>", "<td></td>", "<td></td>", "</tr>",
        )

        val structure = tableStructureOf(tokens, List(7, ::cellBox))!!

        assertEquals(3, structure.rows)
        assertEquals(3, structure.columns)
        assertEquals(0, structure.headerRows)
        assertEquals(listOf(
            TableCellBox(0, 0, 1, 2, cellBox(0)), TableCellBox(0, 2, 1, 1, cellBox(1)),
            TableCellBox(1, 0, 2, 1, cellBox(2)), TableCellBox(1, 1, 1, 1, cellBox(3)), TableCellBox(1, 2, 1, 1, cellBox(4)),
            TableCellBox(2, 1, 1, 1, cellBox(5)), TableCellBox(2, 2, 1, 1, cellBox(6)),
        ), structure.cells)
    }

    @Test
    fun `a cell without a box keeps its slot so the cells after it keep theirs`() {
        val structure = tableStructureOf(listOf("<tr>", "<td></td>", "<td></td>", "<td></td>", "</tr>"), List(2, ::cellBox))!!

        assertEquals(3, structure.columns)
        assertEquals(listOf(0, 1), structure.cells.map { it.column })
    }

    @Test
    fun `tokens with no cell are no table`() {
        assertNull(tableStructureOf(emptyList(), emptyList()))
        assertNull(tableStructureOf(listOf("<tbody>", "<tr>", "</tr>", "</tbody>"), emptyList()))
    }

    @Test
    fun `a cell before any row starts one, and a span the model cannot write is ignored`() {
        val structure = tableStructureOf(listOf("<td", " colspan=\"x\"", ">", "</td>", "<td></td>"), List(2, ::cellBox))!!

        assertEquals(1, structure.rows)
        assertEquals(listOf(TableCellBox(0, 0, 1, 1, cellBox(0)), TableCellBox(0, 1, 1, 1, cellBox(1))), structure.cells)
    }

    // --- Lines into cells ---

    /** The table's region: three rows of 100, in two columns of 300 or three of 200. */
    private val region = box(0, 0, 600, 300)

    private fun read(
        structure: TableStructure,
        vararg lines: Pair<PixelBox, String>,
        edges: (String) -> FloatArray = ::evenEdges,
    ): TableReading {
        val pictureLines = lines.mapIndexed { index, (box, _) -> PictureLine(index, quad(box)) }
        val textOf = lines.withIndex().associate { (index, line) -> index to LineText(line.second, 0.9f, edges(line.second)) }
        return readTable(structure, region, pictureLines, textOf)
    }

    private fun TableReading.cells(): List<List<String>> = (this as TableReading.Grid).table.cells

    @Test
    fun `lines in their cells fill them, rows down and columns across`() {
        val reading = read(evenGrid(region, 3, 3, headerRows = 1),
            box(20, 30, 120, 70) to "p", box(220, 30, 320, 70) to "q", box(420, 30, 560, 70) to "p→q",
            box(20, 130, 120, 170) to "T", box(220, 130, 320, 170) to "F", box(420, 130, 560, 170) to "F",
            box(20, 230, 120, 270) to "F", box(220, 230, 320, 270) to "T", box(420, 230, 560, 270) to "T",
        )

        assertEquals(listOf(listOf("p", "q", "p→q"), listOf("T", "F", "F"), listOf("F", "T", "T")), reading.cells())
        val table = (reading as TableReading.Grid).table
        assertTrue(table.headerRow)
        assertEquals(listOf(200f, 200f, 200f), table.columnWidths)
        assertEquals(region, table.box)
    }

    /** A truth table's row read as one strip, `T     F`, across the rule between its cells. */
    @Test
    fun `a line across two cells is shared between them at its characters' edges`() {
        val reading = read(evenGrid(region, 3, 2),
            box(20, 30, 580, 70) to "T F",
            box(20, 130, 280, 170) to "a", box(320, 130, 580, 170) to "b",
        )

        assertEquals(listOf(listOf("T", "F"), listOf("a", "b")), reading.cells())
    }

    /** hand-09's columns of T and F, which the detector boxed whole and the recognizer read downwards. */
    @Test
    fun `a column of letters read down the page goes a letter to a row`() {
        val reading = read(evenGrid(region, 3, 2),
            box(80, 10, 120, 290) to "TFT",
            box(320, 30, 580, 70) to "x", box(320, 130, 580, 170) to "y", box(320, 230, 580, 270) to "z",
        )

        assertEquals(listOf(listOf("T", "x"), listOf("F", "y"), listOf("T", "z")), reading.cells())
    }

    @Test
    fun `a word that runs past its cell's edge stays whole, where most of it is`() {
        val reading = read(evenGrid(region, 3, 2),
            box(20, 130, 330, 170) to "Benzylbromide", box(340, 130, 580, 170) to "42mL",
            box(20, 30, 280, 70) to "Substance", box(320, 30, 580, 70) to "Qty",
        )

        assertEquals(listOf(listOf("Substance", "Qty"), listOf("Benzylbromide", "42mL")), reading.cells())
    }

    /** hand-07's chalk grid: the recognizer reads two cells' numbers as one, with no space between. */
    @Test
    fun `numbers run together across a rule are split by cell`() {
        val reading = read(evenGrid(region, 3, 2),
            box(200, 130, 400, 170) to "1618",
            box(20, 30, 280, 70) to "x2", box(320, 30, 580, 70) to "x3",
        )

        assertEquals(listOf(listOf("x2", "x3"), listOf("16", "18")), reading.cells())
    }

    @Test
    fun `a cell's lines are joined top to bottom with a broken word mended`() {
        val reading = read(evenGrid(region, 3, 2),
            box(20, 10, 280, 40) to "Mass of hy-", box(20, 50, 280, 80) to "drate",
            box(320, 30, 580, 70) to "1.0016",
        )

        assertEquals(listOf(listOf("Mass of hydrate", "1.0016")), reading.cells())
    }

    @Test
    fun `a line without character edges goes whole to the cell its centre is in`() {
        val reading = read(evenGrid(region, 3, 2),
            box(20, 30, 280, 70) to "Questioned", box(320, 130, 580, 170) to "Known",
            edges = { FloatArray(0) },
        )

        assertEquals(listOf(listOf("Questioned", ""), listOf("", "Known")), reading.cells())
    }

    @Test
    fun `empty rows and columns are dropped, and the head goes with its row`() {
        val reading = read(evenGrid(region, 3, 3, headerRows = 1),
            box(20, 130, 120, 170) to "a", box(420, 130, 560, 170) to "b",
            box(20, 230, 120, 270) to "c", box(420, 230, 560, 270) to "d",
        ) as TableReading.Grid

        assertEquals(listOf(listOf("a", "b"), listOf("c", "d")), reading.table.cells)
        assertFalse(reading.table.headerRow)
        assertEquals(2, reading.table.columnWidths.size)
    }

    @Test
    fun `columns are as wide as their cells were in the picture`() {
        val narrow = 120f
        val structure = TableStructure(2, 2, listOf(
            TableCellBox(0, 0, 1, 1, box(0, 0, narrow, 100)), TableCellBox(0, 1, 1, 1, box(narrow, 0, 600, 100)),
            TableCellBox(1, 0, 1, 2, box(0, 100, 600, 200)),
        ), headerRows = 0)

        val reading = read(structure, box(10, 30, 100, 70) to "x", box(200, 30, 500, 70) to "the value of y")

        assertEquals(listOf(narrow, 480f), (reading as TableReading.Grid).table.columnWidths)
    }

    @Test
    fun `one column is no table`() {
        val reading = read(evenGrid(region, 3, 2), box(20, 30, 280, 70) to "a", box(20, 130, 280, 170) to "b")

        assertEquals(TableReading.Unusable, reading)
    }

    /** hand-14: a page of ruled lab notes, each of its lines in a cell as wide as the page. */
    @Test
    fun `a grid whose rows are mostly a long line alone is a page of notes`() {
        val structure = TableStructure(3, 2, listOf(
            TableCellBox(0, 0, 1, 2, box(0, 0, 600, 100)), TableCellBox(1, 0, 1, 2, box(0, 100, 600, 200)),
            TableCellBox(2, 0, 1, 1, box(0, 200, 300, 300)), TableCellBox(2, 1, 1, 1, box(300, 200, 600, 300)),
        ), headerRows = 0)
        val reading = read(structure,
            box(20, 30, 590, 70) to "Title: Synthesis of Diethylbenzylphosphonate",
            box(20, 130, 590, 170) to "MW: 171.03 MW: 228.22 (E.0-35)",
            box(20, 230, 280, 270) to "Qty", box(320, 230, 580, 270) to "14mL",
        )

        assertEquals(TableReading.Prose, reading)
    }

    @Test
    fun `a worksheet's blank column does not make its table a page`() {
        val reading = read(evenGrid(region, 3, 2),
            box(20, 30, 280, 70) to "x", box(320, 30, 580, 70) to "y",
            box(20, 130, 280, 170) to "-2", box(20, 230, 280, 270) to "-1",
        )

        assertEquals(listOf(listOf("x", "y"), listOf("-2", ""), listOf("-1", "")), reading.cells())
    }

    /** hand-09: a whiteboard's truth table in a grid of two rows, its columns stacked in single cells. */
    @Test
    fun `a grid whose cells hold three lines or more has missed its rows`() {
        val structure = evenGrid(box(0, 0, 600, 300), 1, 2)
        val stacked = (0 until 3).flatMap { row ->
            listOf(box(20, 10 + row * 90, 280, 60 + row * 90) to "T", box(320, 10 + row * 90, 580, 60 + row * 90) to "F")
        }

        assertEquals(TableReading.Unusable, read(structure, *stacked.toTypedArray()))
    }

    @Test
    fun `a grid wider than a table can be is not used`() {
        val structure = evenGrid(box(0, 0, 1300, 100), 1, 13)
        val lines = (0 until 13).map { column -> box(column * 100 + 20, 30, column * 100 + 80, 70) to "$column" }

        assertEquals(TableReading.Unusable, read(structure, *lines.toTypedArray()))
    }
}
