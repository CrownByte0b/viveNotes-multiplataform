package com.vivenotes.ai

import com.vivenotes.picturereading.PixelBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.FloatBuffer

/** SLANet+'s tensor in and tokens out (TB1), against its `inference.yml` and PaddleX's decoder. */
class PictureTableInputTest {
    private val plane = TABLE_SIZE * TABLE_SIZE

    @Test
    fun `a table is scaled to fit keeping its shape, normalized in BGR order, and padded with zeros`() {
        val image = raster(976, 488) { canvas -> canvas.clear(0xFF3366CC.toInt()) }
        val input = image.use { preprocessTable(it) }

        assertEquals(0.5f, input.ratio)
        assertEquals(plane * 3, input.values.size)
        fun at(channel: Int, x: Int, y: Int) = input.values[channel * plane + y * TABLE_SIZE + x]
        val blue = (0xCC / 255f - 0.485f) / 0.229f
        val green = (0x66 / 255f - 0.456f) / 0.224f
        val red = (0x33 / 255f - 0.406f) / 0.225f
        // Blue first, with the first mean: PaddleOCR reads BGR and normalizes in the order written.
        listOf(0 to 0, TABLE_SIZE - 1 to 0, 0 to 243).forEach { (x, y) ->
            assertEquals(blue, at(0, x, y), 1e-3f)
            assertEquals(green, at(1, x, y), 1e-3f)
            assertEquals(red, at(2, x, y), 1e-3f)
        }
        // 976×488 shrinks to 488×244; the rows under it are padding, zero after normalizing.
        (0..2).forEach { channel ->
            assertEquals(0f, at(channel, 0, 244))
            assertEquals(0f, at(channel, TABLE_SIZE - 1, TABLE_SIZE - 1))
        }
    }

    @Test
    fun `a transparent table is read on white paper`() {
        val image = raster(100, 100) { canvas -> canvas.clear(0x00000000) }
        val input = image.use { preprocessTable(it) }

        assertEquals((1f - 0.485f) / 0.229f, input.values[0], 1e-3f)
    }

    @Test
    fun `the vocabulary is the graph's fifty tokens, cells folded into one at the end`() {
        assertEquals(50, TABLE_TOKENS.size)
        assertEquals("sos", TABLE_TOKENS.first())
        assertEquals("eos", TABLE_TOKENS.last())
        assertEquals("<td></td>", TABLE_TOKENS[48])
        assertEquals(7, TABLE_TOKENS.indexOf("<td"))
        assertTrue("<td>" !in TABLE_TOKENS)
    }

    @Test
    fun `decoding skips sos, stops at eos, and brings a cell's corners back through the shrink`() {
        val steps = listOf("sos", "<tr>", "<td></td>", "<td", " colspan=\"2\"", ">", "</td>", "</tr>", "eos", "<td></td>")
        val structure = FloatArray(steps.size * TABLE_TOKENS.size)
        steps.forEachIndexed { step, token -> structure[step * TABLE_TOKENS.size + TABLE_TOKENS.indexOf(token)] = 0.9f }
        val locations = FloatArray(steps.size * 8)
        floatArrayOf(0.1f, 0.2f, 0.3f, 0.2f, 0.3f, 0.4f, 0.1f, 0.4f).copyInto(locations, 2 * 8)
        floatArrayOf(0.5f, 0.0f, 0.9f, 0.0f, 0.9f, 0.1f, 0.5f, 0.1f).copyInto(locations, 3 * 8)

        val read = decodeTableTokens(FloatBuffer.wrap(structure), FloatBuffer.wrap(locations), steps.size, ratio = 0.5f)

        assertEquals(listOf("<tr>", "<td></td>", "<td", " colspan=\"2\"", ">", "</td>", "</tr>"), read.tokens)
        // Fractions of the padded 488 square, back through a shrink of a half: 976 pixels a unit.
        val unit = TABLE_SIZE / 0.5f
        assertEquals(2, read.boxes.size)
        assertBox(PixelBox(0.1f * unit, 0.2f * unit, 0.3f * unit, 0.4f * unit), read.boxes[0])
        assertBox(PixelBox(0.5f * unit, 0f, 0.9f * unit, 0.1f * unit), read.boxes[1])
    }

    private fun assertBox(expected: PixelBox, actual: PixelBox) {
        assertEquals(expected.left, actual.left, 1e-2f)
        assertEquals(expected.top, actual.top, 1e-2f)
        assertEquals(expected.right, actual.right, 1e-2f)
        assertEquals(expected.bottom, actual.bottom, 1e-2f)
    }
}
