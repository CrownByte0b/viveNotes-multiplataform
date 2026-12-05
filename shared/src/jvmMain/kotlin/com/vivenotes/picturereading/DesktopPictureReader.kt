package com.vivenotes.picturereading

import com.vivenotes.ai.AiModelStore
import com.vivenotes.ai.OnnxInkRecognitionEngine
import com.vivenotes.ai.argbPixels
import com.vivenotes.ai.cropped
import com.vivenotes.ai.raster
import com.vivenotes.data.AttachmentStore
import com.vivenotes.data.decodePictureImage
import com.vivenotes.diagnostics.DebugLog
import com.vivenotes.model.ocr.TextDetection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.time.TimeSource

/**
 * Convert to text on the desktop, read through the process's one recognition engine (PR12): a
 * page's stored picture (longest side at most 2048), or an image file as it is on disk for Import ▸
 * Text from image.
 *
 * A picture larger than the store keeps is found on a copy at the store's size and read from its own
 * pixels ([ReadingImages]): layout and line detection see what they see on the stored picture, and
 * the lines, formulas and figures are cut from the full resolution.
 *
 * With [vl], which hands over PaddleOCR-VL ready to read — the installed package's server started by
 * [PictureVlRuntime], or a developer's own server — the layout model still finds the regions and
 * PaddleOCR-VL reads them ([VlPictureRecognizer]). When it hands over none, this computer's models
 * read the picture as if PaddleOCR-VL were not there.
 */
class DesktopPictureReader(
    private val engine: OnnxInkRecognitionEngine,
    private val models: AiModelStore,
    private val log: DebugLog = DebugLog(),
    private val vl: (suspend () -> PictureVlModel?)? = null,
) : PictureReader {
    override suspend fun read(bytes: ByteArray, onProgress: (PictureReadingProgress) -> Unit): PictureDocument {
        val started = TimeSource.Monotonic.markNow()
        val images = withContext(Dispatchers.Default) { decodeForReading(bytes) } ?: throw PictureUnreadableException()
        return images.use { picture ->
            val formulas = models.state.value.formulaReady
            log.event("picture") {
                val found = if (picture.finding === picture.pixels) "" else ", found on ${picture.finding.width}x${picture.finding.height}"
                "reading ${picture.pixels.width}x${picture.pixels.height}$found, formulas=$formulas"
            }
            val local = DesktopPictureRecognizer(picture.pixels, engine, formulas, picture.finding)
            val model = vl?.invoke()
            val recognizer = if (model != null) {
                log.event("picture") { "reading through PaddleOCR-VL" }
                VlPictureRecognizer(local, picture.pixels, model, log)
            } else {
                if (vl != null) log.event("picture") { "PaddleOCR-VL not available; reading on this computer" }
                local
            }
            val document = readPicture(recognizer, onProgress)
            log.event("picture") {
                val counts = document.elements.groupingBy { it::class.simpleName }.eachCount()
                val words = document.elements.filterIsInstance<PictureElement.Paragraph>()
                    .flatMap { it.pieces }.filterIsInstance<TextPiece.Words>()
                "read in ${started.elapsedNow().inWholeMilliseconds} ms: $counts, " +
                    "${words.count { it.emphasis.underline }} underlined and ${words.count { it.emphasis.highlight != null }} highlighted stretches"
            }
            document
        }
    }
}

/**
 * A picture decoded for reading: [pixels], what the lines, formulas and figures are cut from, and
 * [finding], the copy layout and line detection run on — the same image unless [pixels] is larger
 * than the attachment store keeps.
 */
internal class ReadingImages(val pixels: Image, val finding: Image) : AutoCloseable {
    override fun close() {
        if (finding !== pixels) finding.close()
        pixels.close()
    }
}

/**
 * [bytes] decoded for reading, or null when they are not a picture.
 *
 * Up to the store's size it is the picture itself, as before. A larger one — a photo straight off a
 * camera — is decoded once into a raster, so every line and formula is cut from decoded pixels,
 * shrunk only past [maxPixels], and found on a copy shrunk the way the store shrinks a picture it
 * keeps. Detection fits its input to 960 pixels in one bilinear pass; handed a 4096-pixel photo of
 * 16-pixel print, that pass skipped most of the ink and found two of its twenty lines, where the
 * store's copy gave eighteen.
 */
internal fun decodeForReading(bytes: ByteArray, maxPixels: Long = MAX_READ_PIXELS): ReadingImages? {
    val decoded = decodePictureImage(bytes) ?: return null
    if (max(decoded.width, decoded.height) <= AttachmentStore.MAX_DIMENSION) return ReadingImages(decoded, decoded)
    val pixels = decoded.use { encoded ->
        val pixelCount = encoded.width.toLong() * encoded.height
        val scale = if (pixelCount > maxPixels) sqrt(maxPixels.toDouble() / pixelCount).toFloat() else 1f
        resampled(encoded, scale)
    }
    val scale = AttachmentStore.MAX_DIMENSION.toFloat() / max(pixels.width, pixels.height)
    return ReadingImages(pixels, if (scale < 1f) resampled(pixels, scale) else pixels)
}

/**
 * [image] scaled by [scale] into a raster, with the attachment store's filter and rounding (its
 * `reencode`), or copied pixel for pixel at a scale of 1.
 */
internal fun resampled(image: Image, scale: Float): Image {
    val width = (image.width * scale).toInt().coerceAtLeast(1)
    val height = (image.height * scale).toInt().coerceAtLeast(1)
    return raster(width, height) { canvas ->
        if (width == image.width && height == image.height) canvas.drawImage(image, 0f, 0f)
        else canvas.drawImageRect(image, Rect.makeWH(image.width.toFloat(), image.height.toFloat()),
            Rect.makeWH(width.toFloat(), height.toFloat()), SamplingMode.MITCHELL, null, true)
    }
}

/**
 * The most pixels a picture is read at: a 50-megapixel camera's full-size photo (8160×6120) whole.
 * Past it the picture is shrunk to this many, which is still far more than any model takes in.
 */
internal const val MAX_READ_PIXELS = 8192L * 6144L

/**
 * One decoded picture's recognition, on [engine]: found on [finding] (the picture itself, or a
 * smaller copy of it) with what was found scaled back to [image], and read from [image].
 */
internal class DesktopPictureRecognizer(
    private val image: Image,
    private val engine: OnnxInkRecognitionEngine,
    override val formulasAvailable: Boolean,
    private val finding: Image = image,
) : PictureRecognizer {
    override val width: Int get() = image.width
    override val height: Int get() = image.height

    private val scaleX = image.width.toFloat() / finding.width
    private val scaleY = image.height.toFloat() / finding.height

    override suspend fun layout(): List<LayoutDetection>? = engine.detectLayout(finding)?.let { rows ->
        if (finding === image) rows
        else rows.map { row ->
            row.copy(box = PixelBox(row.box.left * scaleX, row.box.top * scaleY, row.box.right * scaleX, row.box.bottom * scaleY))
        }
    }

    override suspend fun lines(): List<TextDetection.Quad> = engine.detectTextLines(finding).let { quads ->
        if (finding === image) quads else quads.map { it.scaled(scaleX, scaleY) }
    }

    override suspend fun readLines(lines: List<PictureLine>, masks: List<PixelBox>, onRead: () -> Unit): List<LineText?> {
        if (lines.isEmpty()) return emptyList()
        val source = if (masks.isEmpty()) image else withContext(Dispatchers.Default) { masked(image, masks) }
        val lock = Any()
        return try {
            engine.readTextLines(source, lines.map { it.quad }) { synchronized(lock) { onRead() } }
        } finally {
            if (source !== image) source.close()
        }
    }

    override suspend fun readFormula(box: PixelBox): String {
        val crop = withContext(Dispatchers.Default) { cut(box) } ?: return ""
        return crop.use { engine.recognizeFormula(it).latex }
    }

    /** Measured on the full pixels, around each line in turn: a full-size photo is never read whole. */
    override suspend fun emphasis(lines: List<PictureLine>, readings: List<LineText?>): List<List<TextEmphasis>?> =
        emphasis(lines, readings, boxesFitLetters = true)

    /** As [emphasis], for lines whose boxes another reader drew ([boxesFitLetters] false for PaddleOCR-VL's). */
    suspend fun emphasis(lines: List<PictureLine>, readings: List<LineText?>, boxesFitLetters: Boolean): List<List<TextEmphasis>?> =
        withContext(Dispatchers.Default) {
            pictureEmphasis(lines, readings, pixels = image::patch, boxesFitLetters = boxesFitLetters, checkCancelled = { ensureActive() })
        }

    override suspend fun crop(box: PixelBox): ByteArray? = withContext(Dispatchers.Default) {
        cut(box)?.use { picture -> picture.encodeToData(EncodedImageFormat.PNG)?.use { it.bytes } }
    }

    private fun cut(box: PixelBox): Image? {
        val left = floor(box.left).toInt().coerceIn(0, image.width)
        val top = floor(box.top).toInt().coerceIn(0, image.height)
        val right = ceil(box.right).toInt().coerceIn(0, image.width)
        val bottom = ceil(box.bottom).toInt().coerceIn(0, image.height)
        if (right - left < 2 || bottom - top < 2) return null
        return image.cropped(left, top, right - left, bottom - top)
    }
}

/**
 * [image] with every box painted in the colour of the paper just outside it: the median of the
 * pixels on a ring around the box. A formula masked this way reads as a gap, the gap its LaTeX goes
 * back into.
 */
internal fun masked(image: Image, masks: List<PixelBox>): Image {
    val paper = masks.map { paperAround(image, it) }
    return raster(image.width, image.height) { canvas ->
        canvas.drawImage(image, 0f, 0f)
        Paint().use { paint ->
            masks.forEachIndexed { index, box ->
                paint.color = paper[index]
                canvas.drawRect(Rect.makeLTRB(box.left, box.top, box.right, box.bottom), paint)
            }
        }
    }
}

/** Only the ring's own rectangle is read: a full-size photo's every pixel would be hundreds of megabytes. */
private fun paperAround(image: Image, box: PixelBox): Int {
    val ring = box.padded(MASK_RING, image.width, image.height)
    val left = floor(ring.left).toInt().coerceIn(0, image.width - 1)
    val top = floor(ring.top).toInt().coerceIn(0, image.height - 1)
    val right = (ceil(ring.right).toInt() - 1).coerceIn(left, image.width - 1)
    val bottom = (ceil(ring.bottom).toInt() - 1).coerceIn(top, image.height - 1)
    val width = right - left + 1
    val height = bottom - top + 1
    val pixels = image.argbPixels(left, top, width, height)
    val samples = ArrayList<Int>()
    for (x in 0 until width) {
        samples += pixels[x]
        samples += pixels[(height - 1) * width + x]
    }
    for (y in 0 until height) {
        samples += pixels[y * width]
        samples += pixels[y * width + width - 1]
    }
    if (samples.isEmpty()) return WHITE
    fun channel(shift: Int) = samples.map { (it ushr shift) and 0xFF }.sorted()[samples.size / 2]
    return (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}

private const val MASK_RING = 3f
private const val WHITE = 0xFFFFFFFF.toInt()

/** The pixels of [box], cut to the picture; null when none of it is on the picture. */
internal fun Image.patch(box: PixelBox): PixelPatch? {
    val left = floor(box.left).toInt().coerceIn(0, width)
    val top = floor(box.top).toInt().coerceIn(0, height)
    val right = ceil(box.right).toInt().coerceIn(0, width)
    val bottom = ceil(box.bottom).toInt().coerceIn(0, height)
    if (right - left < 1 || bottom - top < 1) return null
    return PixelPatch(left, top, right - left, bottom - top, argbPixels(left, top, right - left, bottom - top))
}
