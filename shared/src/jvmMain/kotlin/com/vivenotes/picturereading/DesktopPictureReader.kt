package com.vivenotes.picturereading

import com.vivenotes.ai.AiModelStore
import com.vivenotes.ai.OnnxInkRecognitionEngine
import com.vivenotes.ai.argbPixels
import com.vivenotes.ai.cropped
import com.vivenotes.ai.raster
import com.vivenotes.data.decodePictureImage
import com.vivenotes.diagnostics.DebugLog
import com.vivenotes.model.ocr.TextDetection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.time.TimeSource

/**
 * Convert to text on the desktop: the stored picture decoded at the size the attachment store keeps
 * (longest side 2048), read through the process's one recognition engine (PR12).
 */
class DesktopPictureReader(
    private val engine: OnnxInkRecognitionEngine,
    private val models: AiModelStore,
    private val log: DebugLog = DebugLog(),
) : PictureReader {
    override suspend fun read(bytes: ByteArray, onProgress: (PictureReadingProgress) -> Unit): PictureDocument {
        val started = TimeSource.Monotonic.markNow()
        val image = withContext(Dispatchers.Default) { decodePictureImage(bytes) } ?: throw PictureUnreadableException()
        return image.use { picture ->
            val formulas = models.state.value.formulaReady
            log.event("picture") { "reading ${picture.width}x${picture.height}, formulas=$formulas" }
            val document = readPicture(DesktopPictureRecognizer(picture, engine, formulas), onProgress)
            log.event("picture") {
                val counts = document.elements.groupingBy { it::class.simpleName }.eachCount()
                "read in ${started.elapsedNow().inWholeMilliseconds} ms: $counts"
            }
            document
        }
    }
}

/** One decoded picture's recognition, on [engine]. */
internal class DesktopPictureRecognizer(
    private val image: Image,
    private val engine: OnnxInkRecognitionEngine,
    override val formulasAvailable: Boolean,
) : PictureRecognizer {
    override val width: Int get() = image.width
    override val height: Int get() = image.height

    override suspend fun layout(): List<LayoutDetection>? = engine.detectLayout(image)

    override suspend fun lines(): List<TextDetection.Quad> = engine.detectTextLines(image)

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
    val pixels = image.argbPixels()
    return raster(image.width, image.height) { canvas ->
        canvas.drawImage(image, 0f, 0f)
        Paint().use { paint ->
            masks.forEach { box ->
                paint.color = paperAround(pixels, image.width, image.height, box)
                canvas.drawRect(Rect.makeLTRB(box.left, box.top, box.right, box.bottom), paint)
            }
        }
    }
}

private fun paperAround(pixels: IntArray, width: Int, height: Int, box: PixelBox): Int {
    val ring = box.padded(MASK_RING, width, height)
    val left = floor(ring.left).toInt().coerceIn(0, width - 1)
    val top = floor(ring.top).toInt().coerceIn(0, height - 1)
    val right = (ceil(ring.right).toInt() - 1).coerceIn(0, width - 1)
    val bottom = (ceil(ring.bottom).toInt() - 1).coerceIn(0, height - 1)
    val samples = ArrayList<Int>()
    for (x in left..right) {
        samples += pixels[top * width + x]
        samples += pixels[bottom * width + x]
    }
    for (y in top..bottom) {
        samples += pixels[y * width + left]
        samples += pixels[y * width + right]
    }
    if (samples.isEmpty()) return WHITE
    fun channel(shift: Int) = samples.map { (it ushr shift) and 0xFF }.sorted()[samples.size / 2]
    return (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}

private const val MASK_RING = 3f
private const val WHITE = 0xFFFFFFFF.toInt()
