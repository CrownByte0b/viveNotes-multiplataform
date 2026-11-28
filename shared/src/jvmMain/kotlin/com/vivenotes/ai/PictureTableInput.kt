package com.vivenotes.ai

import com.vivenotes.localization.Strings
import com.vivenotes.picturereading.PixelBox
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import java.nio.FloatBuffer
import kotlin.math.max

/** SLANet+'s input side: a table is scaled to fit it and padded to a square. */
internal const val TABLE_SIZE = 488

/** A table's tensor, and the scale it was shrunk by, which the cell boxes come back through. */
internal class TableInput(val values: FloatArray, val ratio: Float)

/** What SLANet+ wrote: its structure tokens in order, and a box per cell token in the table's pixels. */
class TableTokens(val tokens: List<String>, val boxes: List<PixelBox>)

/**
 * SLANet+'s input (its `inference.yml`): the table scaled so its longer side is 488, keeping its
 * shape; planes in BGR order, each `(value / 255 − mean) / deviation` with ImageNet's mean and
 * deviation taken in the order written — PaddleOCR decodes to BGR and normalizes its first channel,
 * blue, with 0.485 — and zero padding to 488×488 on the right and at the bottom, after the
 * normalizing.
 *
 * Shrunk through mipmaps: the prototype measured on an antialiased shrink, and a single bilinear
 * pass over a 2000-pixel table loses the hairline rulings the grid is read from.
 */
internal fun preprocessTable(image: Image): TableInput {
    require(image.width > 0 && image.height > 0) { Strings.recognition_image_is_empty }
    val ratio = TABLE_SIZE.toFloat() / max(image.width, image.height)
    val width = (image.width * ratio).toInt().coerceIn(1, TABLE_SIZE)
    val height = (image.height * ratio).toInt().coerceIn(1, TABLE_SIZE)
    val resized = raster(width, height) { canvas ->
        canvas.drawImageRect(
            image,
            Rect.makeWH(image.width.toFloat(), image.height.toFloat()),
            Rect.makeWH(width.toFloat(), height.toFloat()),
            FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR),
            null,
            true,
        )
    }
    val pixels = try {
        resized.argbPixels()
    } finally {
        resized.close()
    }
    val plane = TABLE_SIZE * TABLE_SIZE
    val values = FloatArray(plane * 3)
    for (y in 0 until height) {
        for (x in 0 until width) {
            val color = pixels[y * width + x]
            // A transparent picture is drawn on white, the paper it would be on.
            val alpha = (color ushr 24) / 255f
            fun channel(value: Int) = (value * alpha + 255f * (1f - alpha)) / 255f
            val at = y * TABLE_SIZE + x
            values[at] = (channel(blue(color)) - TABLE_MEAN[0]) / TABLE_DEVIATION[0]
            values[plane + at] = (channel(green(color)) - TABLE_MEAN[1]) / TABLE_DEVIATION[1]
            values[plane * 2 + at] = (channel(red(color)) - TABLE_MEAN[2]) / TABLE_DEVIATION[2]
        }
    }
    return TableInput(values, ratio)
}

/**
 * SLANet+'s vocabulary in the graph's order (its `TableLabelDecode` with
 * `merge_no_span_structure`): `sos`, the dictionary with `<td>` taken out and `<td></td>` put at its
 * end, and `eos`.
 */
internal val TABLE_TOKENS: List<String> = buildList {
    add("sos")
    addAll(listOf("<thead>", "</thead>", "<tbody>", "</tbody>", "<tr>", "</tr>", "<td", ">", "</td>"))
    (2..20).forEach { add(" colspan=\"$it\"") }
    (2..20).forEach { add(" rowspan=\"$it\"") }
    add("<td></td>")
    add("eos")
}

/**
 * The graph's two outputs as tokens and boxes: [structure] is `[steps, 50]` token probabilities,
 * [locations] `[steps, 8]` — a cell's four corners as fractions of the padded 488 square, which
 * PaddleX scales by the square's side and back through the shrink's [ratio]. Decoding stops at the
 * first `eos` after the first step; `sos` and `eos` are not tokens of the table.
 */
internal fun decodeTableTokens(structure: FloatBuffer, locations: FloatBuffer, steps: Int, ratio: Float): TableTokens {
    val classes = TABLE_TOKENS.size
    val probabilities = structure.asReadOnlyBuffer()
    val corners = locations.asReadOnlyBuffer()
    val tokens = ArrayList<String>()
    val boxes = ArrayList<PixelBox>()
    val row = FloatArray(classes)
    val box = FloatArray(TABLE_BOX_VALUES)
    for (step in 0 until steps) {
        probabilities.position(step * classes)
        probabilities.get(row)
        var best = 0
        for (index in 1 until classes) if (row[index] > row[best]) best = index
        val token = TABLE_TOKENS[best]
        if (step > 0 && token == "eos") break
        if (token == "sos" || token == "eos") continue
        tokens += token
        if (token == "<td></td>" || token == "<td") {
            corners.position(step * TABLE_BOX_VALUES)
            corners.get(box)
            val scale = TABLE_SIZE / ratio
            val xs = floatArrayOf(box[0], box[2], box[4], box[6]).map { it * scale }
            val ys = floatArrayOf(box[1], box[3], box[5], box[7]).map { it * scale }
            boxes += PixelBox(xs.min(), ys.min(), xs.max(), ys.max())
        }
    }
    return TableTokens(tokens, boxes)
}

private const val TABLE_BOX_VALUES = 8
private val TABLE_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
private val TABLE_DEVIATION = floatArrayOf(0.229f, 0.224f, 0.225f)
