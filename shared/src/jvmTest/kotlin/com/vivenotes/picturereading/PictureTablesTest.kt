package com.vivenotes.picturereading

import com.vivenotes.model.Outline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A table its reader read whole (VL2) as a table the page can hold: PaddleOCR-VL's rows of cells,
 * pruned, sized and refused where the page's table cannot hold them. Without such a reader there is
 * no table to hold: a table region is read row by row (`PictureReadingTest`).
 */
class PictureTablesTest {
    private val region = box(40, 90, 710, 210)

    @Test
    fun `cells read whole are the table's, by row and column, in the region the layout found`() {
        val table = readTableCells(listOf(listOf("P", "Q", "P→Q"), listOf("T", "F", "F")), region)!!

        assertEquals(listOf(listOf("P", "Q", "P→Q"), listOf("T", "F", "F")), table.cells)
        assertEquals(region, table.box)
        assertFalse(table.headerRow)
    }

    @Test
    fun `short rows are filled out, and empty rows and columns are dropped`() {
        val table = readTableCells(listOf(
            listOf("", "Trial 1", ""),
            listOf("Mass of beaker"),
            listOf("", "", ""),
            listOf("Mass of hydrate", " 51.27 "),
        ), region)!!

        assertEquals(listOf(listOf("", "Trial 1"), listOf("Mass of beaker", ""), listOf("Mass of hydrate", "51.27")), table.cells)
    }

    @Test
    fun `columns are as wide as their longest cell asks, within limits`() {
        val table = readTableCells(listOf(listOf("x", "y = x - 5"), listOf("-4", "a reading far longer than any column should be")), region)!!

        assertEquals(listOf(3f, 30f), table.columnWidths)
    }

    @Test
    fun `one column, or nothing, is no table`() {
        assertNull(readTableCells(listOf(listOf("Title"), listOf("Reference")), region))
        assertNull(readTableCells(listOf(listOf("Only", ""), listOf("one", " ")), region))
        assertNull(readTableCells(emptyList(), region))
        assertNull(readTableCells(listOf(listOf("", ""), emptyList()), region))
    }

    @Test
    fun `cells past what the page's table can hold are no table`() {
        val wide = listOf(List(Outline.Table.MAX_COLUMNS + 1) { "$it" })
        val tall = List(Outline.Table.MAX_ROWS + 1) { listOf("a$it", "b$it") }

        assertNull(readTableCells(wide, region))
        assertNull(readTableCells(tall, region))
    }
}
