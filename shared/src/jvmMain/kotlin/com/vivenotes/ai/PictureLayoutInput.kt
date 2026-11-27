package com.vivenotes.ai

import com.vivenotes.localization.Strings
import com.vivenotes.picturereading.LayoutDetection
import com.vivenotes.picturereading.PixelBox
import org.jetbrains.skia.CubicResampler
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import java.nio.FloatBuffer

/** PP-DocLayoutV3's fixed input side. */
internal const val LAYOUT_SIZE = 800

/**
 * PP-DocLayoutV3's input (its `inference.yml`): the picture resized to 800×800 without keeping its
 * shape, with cubic interpolation, then RGB planes scaled to [0, 1] with no mean or deviation.
 *
 * Cubic because the config says so (`interp: 2`). Catmull-Rom is Skia's nearest cubic to OpenCV's.
 */
internal fun preprocessLayout(image: Image): FloatArray {
    require(image.width > 0 && image.height > 0) { Strings.recognition_image_is_empty }
    val resized = raster(LAYOUT_SIZE, LAYOUT_SIZE) { canvas ->
        canvas.drawImageRect(
            image,
            Rect.makeWH(image.width.toFloat(), image.height.toFloat()),
            Rect.makeWH(LAYOUT_SIZE.toFloat(), LAYOUT_SIZE.toFloat()),
            CubicResampler(0f, 0.5f),
            null,
            true,
        )
    }
    val pixels = try {
        resized.argbPixels()
    } finally {
        resized.close()
    }
    val plane = LAYOUT_SIZE * LAYOUT_SIZE
    val values = FloatArray(plane * 3)
    pixels.forEachIndexed { index, color ->
        // A transparent picture is drawn on white, the paper it would be on.
        val alpha = (color ushr 24) / 255f
        values[index] = (red(color) * alpha + 255f * (1f - alpha)) / 255f
        values[plane + index] = (green(color) * alpha + 255f * (1f - alpha)) / 255f
        values[plane * 2 + index] = (blue(color) * alpha + 255f * (1f - alpha)) / 255f
    }
    return values
}

/**
 * The graph's `[N, 7]` rows: class, score, left, top, right, bottom (source pixels), reading rank.
 * A row with a value that is not a number is skipped rather than trusted.
 */
internal fun decodeLayoutRows(buffer: FloatBuffer): List<LayoutDetection> {
    val values = buffer.asReadOnlyBuffer()
    val count = values.remaining() / LAYOUT_ROW
    val row = FloatArray(LAYOUT_ROW)
    return buildList {
        repeat(count) {
            values.get(row)
            if (row.all(Float::isFinite)) add(LayoutDetection(
                classId = row[0].toInt(),
                score = row[1],
                box = PixelBox(row[2], row[3], row[4], row[5]),
                rank = row[6].toInt(),
            ))
        }
    }
}

private const val LAYOUT_ROW = 7
