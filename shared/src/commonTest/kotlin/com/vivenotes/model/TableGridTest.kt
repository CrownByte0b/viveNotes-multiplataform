package com.vivenotes.model

import com.vivenotes.model.Outline.Table
import kotlin.test.*

/** The grid a drag on a table's scale corner sets: [scaledGrid] and the [withGrid] it writes through. */
class TableGridTest {
    private val table = newTable(3, 2, x = 40f, y = 90f, columnWidth = 100f, rowHeight = 30f).copy(id = "table")

    /** As the canvas draws it: the first row's text stands 50 dp above its 30 dp floor. */
    private val drawn = listOf(80f, 30f)

    @Test
    fun columnsTakeTheHorizontalScaleAndRowsTheVerticalScaleOfTheHeightTheyWereDrawnAt() {
        val scaled = table.scaledGrid(drawn, scaleX = 1.5f, scaleY = 1.25f)
        assertEquals(listOf(150f, 150f, 150f), scaled.columns)
        assertEquals(450f, scaled.width)
        assertEquals(listOf(100f, 37.5f), scaled.rows.map { it.minHeight })
        // The corner moves with the grid; the top-left corner and everything else stay as they were.
        assertEquals(table.x, scaled.x); assertEquals(table.y, scaled.y)
        assertEquals(table.rows.map { it.id }, scaled.rows.map { it.id })
        assertEquals(table.rows.map { it.cells }, scaled.rows.map { it.cells })
    }

    /** The regression: a row its text holds up grew only once its floor passed the text, then jumped. */
    @Test
    fun aRowHeldUpByItsTextGrowsFromTheFirstStepOfAVerticalDrag() {
        val nudged = table.scaledGrid(drawn, scaleX = 1f, scaleY = 1.05f)
        assertEquals(84f, nudged.rows[0].minHeight, 0.001f)
        // Scaling the floor instead left it at 31.5 dp, under the 80 dp of text: no visible change.
        assertEquals(31.5f, table.scaledAbout(table.x, table.y, 1f, 1.05f).rows[0].minHeight, 0.001f)
    }

    @Test
    fun itIsAbsoluteAgainstTheTableTheDragStartedFromSoStepsDoNotCompound() {
        val steps = listOf(1.1f, 1.3f, 1.6f, 2f).map { table.scaledGrid(drawn, it, it) }
        assertEquals(table.scaledGrid(drawn, 2f, 2f), steps.last())
        assertEquals(listOf(200f, 200f, 200f), steps.last().columns)
        assertEquals(listOf(160f, 60f), steps.last().rows.map { it.minHeight })
        // Back where the drag began, the grid is the one it found, its rows at the heights drawn.
        assertEquals(table.columns, table.scaledGrid(drawn, 1f, 1f).columns)
        assertEquals(drawn, table.scaledGrid(drawn, 1f, 1f).rows.map { it.minHeight })
    }

    @Test
    fun widthsAndFloorsStayWithinTheTableLimits() {
        val small = table.scaledGrid(drawn, scaleX = 0.1f, scaleY = 0.1f)
        assertEquals(List(3) { Table.MIN_COLUMN_WIDTH }, small.columns)
        assertEquals(List(2) { Table.MIN_ROW_HEIGHT }, small.rows.map { it.minHeight })
        assertEquals(small.columns.sum(), small.width)
        val large = table.scaledGrid(drawn, scaleX = 40f, scaleY = 40f)
        assertEquals(List(3) { Table.MAX_COLUMN_WIDTH }, large.columns)
        assertEquals(List(2) { Table.MAX_ROW_HEIGHT }, large.rows.map { it.minHeight })
    }

    @Test
    fun drawnHeightsForADifferentNumberOfRowsFallBackToTheFloors() {
        val scaled = table.scaledGrid(listOf(80f), scaleX = 1f, scaleY = 2f)
        assertEquals(listOf(60f, 60f), scaled.rows.map { it.minHeight })
    }

    @Test
    fun aGridThatDoesNotFitTheTableOrIsNotFiniteChangesNothing() {
        assertSame(table, table.withGrid(listOf(120f, 120f), listOf(40f, 40f)))
        assertSame(table, table.withGrid(listOf(120f, 120f, 120f), listOf(40f)))
        assertSame(table, table.withGrid(listOf(120f, Float.NaN, 120f), listOf(40f, 40f)))
        assertSame(table, table.withGrid(listOf(120f, 120f, 120f), listOf(40f, Float.POSITIVE_INFINITY)))
        assertSame(table, table.withGrid(table.columns, table.rows.map { it.minHeight }))
        val set = table.withGrid(listOf(60f, 70f, 80f), listOf(50f, 45f))
        assertEquals(listOf(60f, 70f, 80f), set.columns)
        assertEquals(210f, set.width)
        assertEquals(listOf(50f, 45f), set.rows.map { it.minHeight })
    }
}
