package com.vivenotes.picturereading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PP-DocLayoutV3's rows decided into regions (PR3). The cases are the ones the prototype met on
 * handwritten notes: a query offered as two classes, display formulas at 0.3–0.4 with text close
 * behind, two nested boxes for one formula, and a formula inside its paragraph.
 */
class PictureLayoutTest {

    @Test
    fun `a query offered as two classes keeps its better one`() {
        val regions = pictureRegions(listOf(
            detection("doc_title", 0.44f, box(674, 58, 1256, 141), rank = 23),
            detection("header", 0.59f, box(674, 58, 1256, 141), rank = 23),
        ), 1280, 1638)

        assertEquals(listOf(LayoutKind.Text), regions.map { it.kind })
        assertEquals(0.59f, regions.single().score)
    }

    @Test
    fun `each kind is believed at its own threshold`() {
        val regions = pictureRegions(listOf(
            detection("text", 0.31f, box(0, 0, 100, 20), rank = 1),
            detection("text", 0.29f, box(0, 30, 100, 50), rank = 2),
            detection("inline_formula", 0.45f, box(0, 60, 40, 80), rank = 3),
            detection("inline_formula", 0.55f, box(0, 90, 40, 110), rank = 4),
            detection("image", 0.35f, box(0, 120, 100, 220), rank = 5),
            detection("image", 0.45f, box(0, 230, 100, 330), rank = 6),
            detection("display_formula", 0.32f, box(0, 340, 100, 380), rank = 7),
        ), 1000, 1000)

        assertEquals(listOf(1, 4, 6, 7), regions.map { it.rank })
        assertEquals(listOf(LayoutKind.Text, LayoutKind.InlineFormula, LayoutKind.Figure, LayoutKind.DisplayFormula),
            regions.map { it.kind })
    }

    /** g041: one two-line equation as two nearly equal boxes, the larger slightly surer. */
    @Test
    fun `a formula that repeats a surer one goes`() {
        val regions = pictureRegions(listOf(
            detection("display_formula", 0.435f, box(0, 2361, 2528, 2732), rank = 195),
            detection("display_formula", 0.441f, box(0, 2355, 2545, 3016), rank = 199),
        ), 2932, 3920)

        assertEquals(listOf(199), regions.map { it.rank })
    }

    /** g027: "δJ(x;h) = 0" is a formula inside the paragraph that introduces it. */
    @Test
    fun `a formula inside a paragraph is kept with the paragraph`() {
        val regions = pictureRegions(listOf(
            detection("text", 0.46f, box(46, 897, 882, 1019), rank = 183),
            detection("display_formula", 0.31f, box(283, 965, 590, 1018), rank = 186),
        ), 1280, 1638)

        assertEquals(listOf(LayoutKind.Text, LayoutKind.DisplayFormula), regions.map { it.kind })
    }

    @Test
    fun `regions come in the model's reading order and inside the picture`() {
        val regions = pictureRegions(listOf(
            detection("text", 0.8f, box(-5, 400, 900, 500), rank = 67),
            detection("paragraph_title", 0.7f, box(10, -2, 500, 60), rank = 2),
            detection("text", 0.9f, box(10, 100, 1100, 300), rank = 33),
        ), 1000, 1000)

        assertEquals(listOf(2, 33, 67), regions.map { it.rank })
        assertEquals(box(10, 0, 500, 60), regions[0].box)
        assertEquals(box(10, 100, 1000, 300), regions[1].box)
        assertEquals(box(0, 400, 900, 500), regions[2].box)
        assertEquals(LayoutKind.Heading, regions[0].kind)
    }

    @Test
    fun `unknown classes, impossible scores and slivers are ignored`() {
        val regions = pictureRegions(listOf(
            LayoutDetection(99, 0.9f, box(0, 0, 100, 100), rank = 1),
            LayoutDetection(-1, 0.9f, box(0, 0, 100, 100), rank = 2),
            detection("text", Float.NaN, box(0, 0, 100, 100), rank = 3),
            detection("text", 0.9f, box(10, 10, 11, 100), rank = 4),
            detection("text", 0.9f, box(10, 10, 100, 100), rank = 5),
        ), 1000, 1000)

        assertEquals(listOf(5), regions.map { it.rank })
    }

    /** A footer in a notebook photo is "Scanned by CamScanner": its region stays, so its lines go nowhere. */
    @Test
    fun `page numbers, footers and logos are kept as dropped regions`() {
        val regions = pictureRegions(listOf(
            detection("footer", 0.84f, box(762, 1743, 1155, 1787), rank = 294),
            detection("number", 0.57f, box(597, 1559, 651, 1598), rank = 281),
            detection("header_image", 0.6f, box(0, 0, 200, 100), rank = 1),
        ), 1280, 1811)

        assertTrue(regions.all { it.kind == LayoutKind.Dropped })
        assertEquals(3, regions.size)
    }

    /** Whiteboard 16: the whole board taken for one image would give the picture back and read none of it. */
    @Test
    fun `a figure covering most of the picture is no figure`() {
        val regions = pictureRegions(listOf(
            detection("image", 0.7f, box(100, 100, 3900, 2900), rank = 1),
            detection("chart", 0.7f, box(100, 100, 1500, 1200), rank = 2),
        ), 4096, 3072)

        assertEquals(listOf(2), regions.map { it.rank })
    }

    @Test
    fun `every class has a kind, in the graph's order`() {
        assertEquals(25, LAYOUT_CLASSES.size)
        assertEquals("display_formula" to LayoutKind.DisplayFormula, LAYOUT_CLASSES[5])
        assertEquals("inline_formula" to LayoutKind.InlineFormula, LAYOUT_CLASSES[15])
        assertEquals("text" to LayoutKind.Text, LAYOUT_CLASSES[22])
    }

    /** hand-13: a worksheet's table at 0.38 around its caption at 0.78. */
    @Test
    fun `a table is not a repeat of a surer paragraph inside it, but a paragraph inside a surer table is`() {
        val regions = pictureRegions(listOf(
            detection("table", 0.38f, box(0, 0, 800, 600), rank = 1),
            detection("text", 0.78f, box(20, 20, 700, 120), rank = 2),
            detection("table", 0.9f, box(0, 700, 800, 900), rank = 3),
            detection("text", 0.5f, box(20, 720, 700, 800), rank = 4),
        ), 1000, 1000)

        assertEquals(listOf(1, 2, 3), regions.map { it.rank })
    }
}
