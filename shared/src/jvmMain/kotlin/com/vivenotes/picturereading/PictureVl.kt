package com.vivenotes.picturereading

import com.vivenotes.ai.cropped
import com.vivenotes.diagnostics.DebugLog
import com.vivenotes.model.ocr.TextDetection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Base64
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.time.TimeSource

/** What PaddleOCR-VL answered, and whether it ran out of room first — a decoder caught repeating itself. */
class VlAnswer(val text: String, val capped: Boolean)

/** PaddleOCR-VL as the reading asks it: a picture and a task prompt in, its answer out. */
fun interface PictureVlModel {
    suspend fun ask(png: ByteArray, prompt: String, maxTokens: Int): VlAnswer
}

/**
 * PaddleOCR-VL behind a local server speaking the OpenAI chat API (VL4) — what `llama-server`
 * serves, and what PaddleOCR's own pipeline talks to: a picture and a task prompt in, the model's
 * text out. Trial wiring: the desktop uses it when `VIVE_PICTURE_VL_URL` names the server.
 *
 * [address] is the server's root (`http://127.0.0.1:8111`) or its `/v1`.
 */
class PictureVlClient(
    address: String,
    private val log: DebugLog = DebugLog(),
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build(),
) : PictureVlModel {
    private val root = address.trim().trimEnd('/').removeSuffix("/v1")

    /** Whether the server answers at all: asked before a picture is read through it. */
    suspend fun available(): Boolean = try {
        val request = HttpRequest.newBuilder(URI.create("$root/v1/models")).timeout(Duration.ofSeconds(2)).GET().build()
        http.sendAsync(request, HttpResponse.BodyHandlers.discarding()).await().statusCode() in 200..299
    } catch (_: IOException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }

    /** Whether the server has its model loaded: llama-server's health check answers 200 once it has. */
    suspend fun ready(): Boolean = try {
        val request = HttpRequest.newBuilder(URI.create("$root/health")).timeout(Duration.ofSeconds(2)).GET().build()
        http.sendAsync(request, HttpResponse.BodyHandlers.discarding()).await().statusCode() == 200
    } catch (_: IOException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }

    /**
     * [png] and [prompt] to the model, greedy, at most [maxTokens] tokens. Throws [IOException] when the
     * server cannot be reached or refuses; cancelling the caller abandons the request.
     */
    override suspend fun ask(png: ByteArray, prompt: String, maxTokens: Int): VlAnswer {
        val body = buildJsonObject {
            put("model", "paddleocr-vl")
            put("temperature", 0)
            put("max_tokens", maxTokens)
            putJsonArray("messages") {
                addJsonObject {
                    put("role", "user")
                    putJsonArray("content") {
                        addJsonObject {
                            put("type", "image_url")
                            putJsonObject("image_url") { put("url", "data:image/png;base64," + Base64.getEncoder().encodeToString(png)) }
                        }
                        addJsonObject {
                            put("type", "text")
                            put("text", prompt)
                        }
                    }
                }
            }
        }
        val request = HttpRequest.newBuilder(URI.create("$root/v1/chat/completions"))
            .timeout(Duration.ofMinutes(REQUEST_MINUTES))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
            .build()
        val response = http.sendAsync(request, HttpResponse.BodyHandlers.ofString()).await()
        if (response.statusCode() !in 200..299) throw IOException("picture model server answered ${response.statusCode()}")
        val choice = Json.parseToJsonElement(response.body()).jsonObject["choices"]?.jsonArray?.firstOrNull()?.jsonObject
            ?: throw IOException("picture model server gave no answer")
        val text = (choice["message"] as? JsonObject)?.get("content")?.jsonPrimitive?.content.orEmpty()
        val capped = choice["finish_reason"]?.jsonPrimitive?.content == "length"
        if (capped) log.event("picture") { "VL answer to ${prompt.trimEnd(':')} ran to its $maxTokens-token cap" }
        return VlAnswer(text, capped)
    }

    private companion object {
        const val REQUEST_MINUTES = 5L
    }
}

/**
 * Convert to text through PaddleOCR-VL (VL5): the layout model still says where the titles,
 * paragraphs, formulas, tables and figures are; PaddleOCR-VL reads them.
 *
 * - Lines: `Spotting:` on the whole picture, which read the whiteboards best (CER 0.181). An answer
 *   that ran out of tokens — a dense notebook photo, or the decoder repeating a printed sheet's lines —
 *   is read again in two overlapping halves, and a half that runs out again in halves of its own. A
 *   region with text that still has no line is spotted on its own. Lines found twice (overlapping
 *   calls, a repeating decoder) are kept once, the longer reading. Spotting region by region instead
 *   read the lines where layout regions overlap twice and cut those at a region's edge in two. A
 *   line's reading carries its inline formulas as `\(…\)`, so they are not masked or read apart.
 * - Tables: `Table Recognition:` on the table's region, cells and all. A table it cannot read as one
 *   is spotted as lines with the rest.
 * - Formulas: `Formula Recognition:` on the formula's crop.
 *
 * Up to [PARALLEL] requests at once: llama-server's default four slots.
 */
internal class VlPictureRecognizer(
    private val base: PictureRecognizer,
    private val image: Image,
    private val vl: PictureVlModel,
    private val log: DebugLog = DebugLog(),
) : PictureRecognizer {
    override val width: Int get() = base.width
    override val height: Int get() = base.height
    override val formulasAvailable: Boolean get() = true
    override val inlineMathInText: Boolean get() = true

    private var layoutRows: List<LayoutDetection>? = null
    private val unreadTables = ArrayList<PixelBox>()
    private var spotted: List<SpottedLine> = emptyList()
    private val requests = Semaphore(PARALLEL)

    override suspend fun layout(): List<LayoutDetection>? = base.layout().also { layoutRows = it }

    override suspend fun lines(): List<TextDetection.Quad> = coroutineScope {
        val started = TimeSource.Monotonic.markNow()
        val regions = layoutRows?.let { pictureRegions(it, width, height) }.orEmpty()
        val found = spotCovering(PixelBox(0f, 0f, width.toFloat(), height.toFloat()), depth = 0).toMutableList()
        // Regions with text the page's spotting left empty, and tables that could not be read whole.
        val holes = regions.filter { it.kind in SPOTTED_KINDS }.map { it.box }
            .filter { box -> found.none { line -> line.centerIn(box) } } + unreadTables
        holes.map { box -> async { spot(box, REGION_SPOTTING_TOKENS).lines.filter { it.centerIn(box) } } }
            .awaitAll().forEach { found += it }
        spotted = withoutRepeats(found)
        log.event("picture") {
            "VL spotted ${spotted.size} lines (${found.size - spotted.size} repeats dropped, ${holes.size} regions apart) in " +
                "${started.elapsedNow().inWholeMilliseconds} ms"
        }
        spotted.map { it.quad }
    }

    /** `Spotting:` over [box]; an answer that ran out of tokens is read again in two overlapping halves. */
    private suspend fun spotCovering(box: PixelBox, depth: Int): List<SpottedLine> {
        val answer = spot(box, PAGE_SPOTTING_TOKENS)
        if (!answer.capped || depth >= MAX_SPLITS || box.height < MIN_SPLIT_HEIGHT) return answer.lines
        val overlap = box.height * SPLIT_OVERLAP
        val middle = (box.top + box.bottom) / 2f
        val halves = listOf(
            PixelBox(box.left, box.top, box.right, middle + overlap),
            PixelBox(box.left, middle - overlap, box.right, box.bottom),
        )
        log.event("picture") { "VL spotting ran out of tokens; reading ${box.width.toInt()}x${box.height.toInt()} in halves" }
        return coroutineScope { halves.map { async { spotCovering(it, depth + 1) } }.awaitAll().flatten() } + answer.lines
    }

    override suspend fun readLines(lines: List<PictureLine>, masks: List<PixelBox>, onRead: () -> Unit): List<LineText?> =
        lines.map { line ->
            onRead()
            spotted.getOrNull(line.index)?.let { found ->
                LineText(found.text, 1f, FloatArray(found.text.length + 1) { it.toFloat() / found.text.length.coerceAtLeast(1) },
                    edgesMeasured = false)
            }
        }

    override suspend fun readFormula(box: PixelBox): String =
        ask(box, "Formula Recognition:", FORMULA_TOKENS)?.let { unwrappedLatex(it.text) }.orEmpty()

    override suspend fun tableCells(box: PixelBox): List<List<String>>? {
        val answer = ask(box, "Table Recognition:", TABLE_TOKENS)
        val rows = answer?.takeUnless { it.capped }?.let { otslRows(it.text) }
        log.event("picture") { "VL table: ${rows?.let { "${it.size}x${it.maxOfOrNull { row -> row.size } ?: 0}" } ?: "not read"}" }
        if (rows == null || rows.isEmpty() || rows.maxOf { it.size } < 2) {
            unreadTables += box
            return null
        }
        return rows
    }

    override suspend fun crop(box: PixelBox): ByteArray? = base.crop(box)

    /**
     * Measured on the picture's pixels around the spotted lines, as the local reading measures its own;
     * their boxes are PaddleOCR-VL's, which do not always sit on the letters.
     */
    override suspend fun emphasis(lines: List<PictureLine>, readings: List<LineText?>): List<List<TextEmphasis>?> =
        (base as? DesktopPictureRecognizer)?.emphasis(lines, readings, boxesFitLetters = false) ?: base.emphasis(lines, readings)

    private class Spotted(val lines: List<SpottedLine>, val capped: Boolean)

    /** `Spotting:` on [box], its lines brought back to the picture's pixels. */
    private suspend fun spot(box: PixelBox, maxTokens: Int): Spotted {
        val sent = ask(box, "Spotting:", maxTokens) ?: return Spotted(emptyList(), capped = false)
        val left = floor(box.left).coerceAtLeast(0f)
        val top = floor(box.top).coerceAtLeast(0f)
        val cropWidth = ceil(box.right).coerceAtMost(width.toFloat()) - left
        val cropHeight = ceil(box.bottom).coerceAtMost(height.toFloat()) - top
        val lines = spottedLines(sent.text, cropWidth.toInt().coerceAtLeast(1), cropHeight.toInt().coerceAtLeast(1)).map { line ->
            line.copy(quad = line.quad.copy(corners = line.quad.corners.map { TextDetection.Point(it.x + left, it.y + top) }))
        }
        return Spotted(lines, sent.capped)
    }

    /** [box] cut from the full pixels, shrunk to at most [SEND_SIDE], and asked [prompt]. */
    private suspend fun ask(box: PixelBox, prompt: String, maxTokens: Int): VlAnswer? {
        val png = withContext(Dispatchers.Default) { encode(box) } ?: return null
        return requests.withPermit { vl.ask(png, prompt, maxTokens) }
    }

    private fun encode(box: PixelBox): ByteArray? {
        val left = floor(box.left).toInt().coerceIn(0, image.width)
        val top = floor(box.top).toInt().coerceIn(0, image.height)
        val right = ceil(box.right).toInt().coerceIn(0, image.width)
        val bottom = ceil(box.bottom).toInt().coerceIn(0, image.height)
        if (right - left < 2 || bottom - top < 2) return null
        val cut = if (left == 0 && top == 0 && right == image.width && bottom == image.height) image
            else image.cropped(left, top, right - left, bottom - top)
        val scale = SEND_SIDE.toFloat() / max(cut.width, cut.height)
        val sent = if (scale < 1f) resampled(cut, scale) else cut
        try {
            return sent.encodeToData(EncodedImageFormat.PNG)?.use { it.bytes }
        } finally {
            if (sent !== cut) sent.close()
            if (cut !== image) cut.close()
        }
    }

    private fun SpottedLine.box(): PixelBox = PixelBox(quad.left, quad.top, quad.corners.maxOf { it.x }, quad.bottom)

    private fun SpottedLine.centerIn(box: PixelBox): Boolean {
        val own = box()
        return own.centerX in box.left..box.right && own.centerY in box.top..box.bottom
    }

    /**
     * Each line once: of two that mostly cover each other and read alike, the longer reading. Both,
     * because a handwritten line slants and its box overlaps the next line's: by place alone,
     * whiteboard 05 lost two real lines as repeats of their neighbours.
     */
    private fun withoutRepeats(lines: List<SpottedLine>): List<SpottedLine> {
        val kept = ArrayList<SpottedLine>()
        lines.sortedByDescending { it.text.length }.forEach { line ->
            val box = line.box()
            val repeat = kept.any { other ->
                val shared = box.intersection(other.box())
                shared >= REPEAT_SHARE * minOf(box.area, other.box().area).coerceAtLeast(1f) && readsAlike(line.text, other.text)
            }
            if (!repeat) kept += line
        }
        // Back in reading order down the picture, as the detector's lines come.
        return kept.sortedWith(compareBy<SpottedLine> { it.box().top }.thenBy { it.box().left })
    }

    /** One reading inside the other, or few enough edits apart for their length. */
    private fun readsAlike(a: String, b: String): Boolean {
        val x = a.lowercase().filterNot(Char::isWhitespace)
        val y = b.lowercase().filterNot(Char::isWhitespace)
        if (x.isEmpty() || y.isEmpty()) return false
        if (x in y || y in x) return true
        var previous = IntArray(y.length + 1) { it }
        for (i in 1..x.length) {
            val current = IntArray(y.length + 1)
            current[0] = i
            for (j in 1..y.length) current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + if (x[i - 1] == y[j - 1]) 0 else 1)
            previous = current
        }
        return previous[y.length] <= REPEAT_EDITS * maxOf(x.length, y.length)
    }

    private companion object {
        const val PARALLEL = 4
        const val REPEAT_EDITS = 0.3f
        const val MAX_SPLITS = 2
        const val MIN_SPLIT_HEIGHT = 256f
        const val SPLIT_OVERLAP = 0.06f
        const val REPEAT_SHARE = 0.5f
        const val SEND_SIDE = 2048
        const val REGION_SPOTTING_TOKENS = 2048
        const val PAGE_SPOTTING_TOKENS = 2048
        const val TABLE_TOKENS = 3072
        const val FORMULA_TOKENS = 1024
        val SPOTTED_KINDS = setOf(LayoutKind.Title, LayoutKind.Heading, LayoutKind.Text, LayoutKind.DisplayFormula)
    }
}
