package com.vivenotes.picturereading

import com.vivenotes.ai.AiModelCatalog
import com.vivenotes.ai.AiModelInstallState
import com.vivenotes.ai.AiModelStore
import com.vivenotes.ai.FormulaEngine
import com.vivenotes.ai.LAYOUT_SIZE
import com.vivenotes.ai.OnnxInkRecognitionEngine
import com.vivenotes.ai.argbPixels
import com.vivenotes.ai.decodeLayoutRows
import com.vivenotes.ai.imageOf
import com.vivenotes.ai.preprocessLayout
import com.vivenotes.ai.raster
import com.vivenotes.ai.textTypeface
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.Color
import org.jetbrains.skia.Font
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint
import org.jetbrains.skia.PaintMode
import org.jetbrains.skia.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.FloatBuffer
import java.nio.file.Files

/**
 * The desktop side of Convert to text: masking, the layout graph's input and output, and reading
 * through the real engine. The bundled OCR always runs; the layout model runs when the development
 * profile has it (`devdb/ai_models`, Gradle's `vivenotes.test.formulaModels`), and skips otherwise.
 */
class DesktopPictureReaderTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun `a masked box takes the colour of the paper around it`() {
        val paper = 0xFFDDDDDD.toInt()
        val image = imageOf(100, 100) { x, y -> if (x in 40 until 60 && y in 40 until 60) 0xFF000000.toInt() else paper }

        val masked = masked(image, listOf(box(35, 35, 65, 65)))

        val pixels = masked.argbPixels()
        assertEquals(paper, pixels[50 * 100 + 50])
        assertEquals(paper, pixels[41 * 100 + 41])
        masked.close()
        image.close()
    }

    @Test
    fun `layout rows decode as class, score, box and rank, and a broken row is skipped`() {
        val rows = floatArrayOf(
            22f, 0.86f, 58.6f, 426.9f, 1243.9f, 545.3f, 67f,
            5f, Float.NaN, 0f, 0f, 1f, 1f, 3f,
            5f, 0.48f, 206f, 1398f, 885f, 1488f, 264f,
        )

        val decoded = decodeLayoutRows(FloatBuffer.wrap(rows))

        assertEquals(listOf(
            LayoutDetection(22, 0.86f, PixelBox(58.6f, 426.9f, 1243.9f, 545.3f), 67),
            LayoutDetection(5, 0.48f, PixelBox(206f, 1398f, 885f, 1488f), 264),
        ), decoded)
    }

    @Test
    fun `the layout input is an 800 square of RGB planes, with transparency as white paper`() {
        val image = imageOf(40, 20) { x, _ -> if (x < 20) 0xFFFF0000.toInt() else 0x00000000 }

        val values = preprocessLayout(image)

        val plane = LAYOUT_SIZE * LAYOUT_SIZE
        assertEquals(plane * 3, values.size)
        val red = 400 * LAYOUT_SIZE + 100
        assertEquals(1f, values[red], 0.01f)
        assertEquals(0f, values[plane + red], 0.01f)
        assertEquals(0f, values[plane * 2 + red], 0.01f)
        val clear = 400 * LAYOUT_SIZE + 700
        assertEquals(1f, values[clear], 0.01f)
        assertEquals(1f, values[plane + clear], 0.01f)
        assertEquals(1f, values[plane * 2 + clear], 0.01f)
        image.close()
    }

    @Test
    fun `bytes that are no picture are refused`() = runBlocking {
        val models = settledStore()
        val engine = OnnxInkRecognitionEngine(models)
        try {
            val failure = runCatching { DesktopPictureReader(engine, models).read("not a picture".toByteArray()) }.exceptionOrNull()
            assertTrue("$failure", failure is PictureUnreadableException)
        } finally {
            engine.close()
            models.close()
        }
    }

    /** No layout model: the bundled recognizer's lines alone make a heading and a paragraph. */
    @Test
    fun `printed lines are read into a heading and a paragraph by the bundled recognizer`() = runBlocking {
        val models = settledStore()
        assertNull(models.installedPictureLayoutFile())
        val engine = OnnxInkRecognitionEngine(models)
        val image = page()
        try {
            val document = withTimeout(60_000) { readPicture(DesktopPictureRecognizer(image, engine, formulasAvailable = false)) }

            val paragraphs = document.elements.filterIsInstance<PictureElement.Paragraph>()
            assertEquals(document.elements.toString(), 2, paragraphs.size)
            assertEquals(ParagraphStyle.Heading, paragraphs[0].style)
            assertTrue(paragraphs[0].plainText, paragraphs[0].plainText.contains("Reading", ignoreCase = true))
            assertEquals(ParagraphStyle.Body, paragraphs[1].style)
            val body = paragraphs[1].plainText
            assertTrue(body, body.contains("classical problem", ignoreCase = true))
            assertTrue(body, body.contains("variations", ignoreCase = true))
            assertTrue(body, body.contains("minimizing", ignoreCase = true))
        } finally {
            image.close()
            engine.close()
            models.close()
        }
    }

    /**
     * EM1–EM8 end to end: the bundled recognizer reads a page whose title is underlined and whose
     * paragraph has words highlighted, and the marks come back on those words.
     */
    @Test
    fun `an underlined title and highlighted words keep their marks through the bundled recognizer`() = runBlocking {
        val models = settledStore()
        val engine = OnnxInkRecognitionEngine(models)
        val image = markedPage()
        try {
            val document = withTimeout(60_000) { readPicture(DesktopPictureRecognizer(image, engine, formulasAvailable = false)) }

            val paragraphs = document.elements.filterIsInstance<PictureElement.Paragraph>()
            assertEquals(document.elements.toString(), 2, paragraphs.size)
            val title = paragraphs[0].pieces.filterIsInstance<TextPiece.Words>()
            assertTrue(title.toString(), title.isNotEmpty() && title.all { it.emphasis == TextEmphasis(underline = true) })
            val body = paragraphs[1].pieces.filterIsInstance<TextPiece.Words>()
            val highlighted = body.filter { it.emphasis.highlight == PictureHighlights.YELLOW }
            assertEquals(body.toString(), 1, highlighted.size)
            assertTrue(body.toString(), highlighted.single().text.contains("variations", ignoreCase = true))
            assertTrue(body.toString(), body.first().text.startsWith("The classical", ignoreCase = true) && body.first().emphasis == TextEmphasis.None)
            assertTrue(body.toString(), body.none { it.emphasis.underline })
        } finally {
            image.close()
            engine.close()
            models.close()
        }
    }

    /**
     * EM9: PaddleOCR-VL's lines — boxes off their letters, text without character edges — are measured
     * on the picture's own pixels, and the marks land on the words that carry them.
     */
    @Test
    fun `PaddleOCR-VL's lines are measured for marks on the picture's pixels`() = runBlocking {
        val models = settledStore()
        val engine = OnnxInkRecognitionEngine(models)
        val image = markedPage()
        // Each line's box, the letters' own pushed up by a fifth of its height, on the 0–1000 grid.
        fun spotted(text: String, box: PixelBox): String {
            val shift = box.height * 0.2f
            val x0 = (box.left * 1000 / image.width).toInt()
            val x1 = (box.right * 1000 / image.width).toInt()
            val y0 = ((box.top - shift) * 1000 / image.height).toInt()
            val y1 = ((box.bottom - shift) * 1000 / image.height).toInt()
            return text + listOf(x0, y0, x1, y0, x1, y1, x0, y1).joinToString("") { "<|LOC_$it|>" }
        }
        val model = PictureVlModel { _, prompt, _ ->
            VlAnswer(if (prompt == "Spotting:") markedLines().joinToString("\n") { (text, box) -> spotted(text, box) } else "", false)
        }
        try {
            val local = DesktopPictureRecognizer(image, engine, formulasAvailable = false)
            val document = withTimeout(60_000) { readPicture(VlPictureRecognizer(local, image, model)) }

            val pieces = document.elements.filterIsInstance<PictureElement.Paragraph>().flatMap { it.pieces }.filterIsInstance<TextPiece.Words>()
            assertEquals(pieces.toString(), listOf(
                TextPiece.Words("Reading Pictures", TextEmphasis(underline = true)),
                TextPiece.Words("The classical problem of the"),
                TextPiece.Words("calculus of variations", TextEmphasis(highlight = PictureHighlights.YELLOW)),
                TextPiece.Words("is that of finding a function on an interval minimizing"),
            ), pieces)
        } finally {
            image.close()
            engine.close()
            models.close()
        }
    }

    /** With the layout model: its regions come back inside the picture, and the page reads the same. */
    @Test
    fun `the layout model finds the page's title and paragraph`() = runBlocking {
        val models = seededStore() ?: return@runBlocking assumeTrue("no layout model in the development profile", false)
        val engine = OnnxInkRecognitionEngine(models)
        val image = page()
        try {
            val rows = withTimeout(60_000) { engine.detectLayout(image) }
            assertNotNull(rows)
            val regions = pictureRegions(rows!!, image.width, image.height)
            assertTrue("$regions", regions.any { it.kind == LayoutKind.Text })
            assertTrue("$regions", regions.any { it.kind == LayoutKind.Title || it.kind == LayoutKind.Heading })
            assertTrue(regions.all { it.box.right <= image.width && it.box.bottom <= image.height })

            val document = withTimeout(60_000) { readPicture(DesktopPictureRecognizer(image, engine, formulasAvailable = false)) }
            val paragraphs = document.elements.filterIsInstance<PictureElement.Paragraph>()
            assertTrue("${document.elements}", paragraphs.first().style in setOf(ParagraphStyle.Title, ParagraphStyle.Heading))
            assertTrue("${document.elements}", paragraphs.any { it.style == ParagraphStyle.Body &&
                it.plainText.contains("classical problem", ignoreCase = true) })
        } finally {
            image.close()
            engine.close()
            models.close()
        }
    }

    /**
     * A printed ruled table on this computer's models alone: the layout model finds it, and with no
     * table model (SLANet+ is gone; PaddleOCR-VL reads tables whole) it is read row by row, each
     * row's cells apart.
     */
    @Test
    fun `a ruled table the layout model finds is read row by row with its cells apart`() = runBlocking {
        val models = seededStore() ?: return@runBlocking assumeTrue("no layout model in the development profile", false)
        val engine = OnnxInkRecognitionEngine(models)
        val image = ruledTable()
        try {
            val regions = pictureRegions(withTimeout(60_000) { engine.detectLayout(image) }!!, image.width, image.height)
            assertTrue("$regions", regions.any { it.kind == LayoutKind.Table && it.box.shareInside(TABLE_AREA) > 0.5f })

            val document = withTimeout(60_000) { readPicture(DesktopPictureRecognizer(image, engine, formulasAvailable = false)) }
            assertTrue("${document.elements}", document.elements.none { it is PictureElement.Table })
            val rows = document.elements.filterIsInstance<PictureElement.Paragraph>()
                .map { it.plainText.lowercase().replace(" ", "").split('\t') }
                .filter { it.size == TABLE_TEXT.first().size }
            assertEquals("${document.elements}", TABLE_TEXT.size, rows.size)
            // The names and masses are read exactly; the symbols only for being there: the bundled
            // recognizer reads a lone "H" as "工" and "Li" as "u" wherever they stand.
            TABLE_TEXT.forEachIndexed { row, expected ->
                assertEquals("$rows", expected[0].lowercase(), rows[row][0])
                assertTrue("$rows", rows[row][1].isNotBlank())
                assertEquals("$rows", expected[2].lowercase(), rows[row][2])
            }
            assertEquals("symbol", rows[0][1])
        } finally {
            image.close()
            engine.close()
            models.close()
        }
    }

    @Test
    fun `a picture the store could keep is found and read as it is`() {
        val images = decodeForReading(png(raster(2048, 600) { it.clear(Color.WHITE) }))!!
        images.use {
            assertTrue(it.finding === it.pixels)
            assertEquals(2048 to 600, it.pixels.width to it.pixels.height)
        }
    }

    /** Import ▸ Text from image: a photo past the store's size keeps its pixels, and is found on the store's copy. */
    @Test
    fun `a larger photo is read at its own size and found on a copy at the store's`() {
        val photo = raster(4096, 1000) { canvas ->
            canvas.clear(Color.WHITE)
            Paint().use { paint ->
                paint.color = Color.BLACK
                canvas.drawRect(org.jetbrains.skia.Rect.makeXYWH(4001f, 0f, 1f, 1000f), paint)
            }
        }
        val images = decodeForReading(png(photo))!!
        images.use {
            assertEquals(4096 to 1000, it.pixels.width to it.pixels.height)
            // The store's own rounding: 1000 × 2048 / 4096.
            assertEquals(2048 to 500, it.finding.width to it.finding.height)
            val column = it.pixels.argbPixels(4000, 500, 3, 1)
            assertEquals(listOf(WHITE, BLACK, WHITE), column.toList())
        }
    }

    @Test
    fun `a photo past the pixel budget is shrunk to it before it is read`() {
        val images = decodeForReading(png(raster(4000, 1000) { it.clear(Color.WHITE) }), maxPixels = 1_000_000)!!
        images.use {
            assertEquals(2000 to 500, it.pixels.width to it.pixels.height)
            assertTrue("within the store's size it is found on itself", it.finding === it.pixels)
        }
    }

    /**
     * Regression: a 4096-pixel photo of 16-pixel print handed to detection whole was fitted to its
     * 960 pixels in one bilinear pass, which skipped most of the ink: two of its twenty lines were
     * found, where the store's copy (shrunk to 2048 first, as the store shrinks) gave eighteen. Found
     * on that copy, it reads.
     */
    @Test
    fun `small print on a large photo is found on the store's copy and read`() = runBlocking {
        val models = settledStore()
        val engine = OnnxInkRecognitionEngine(models)
        try {
            val document = withTimeout(60_000) { DesktopPictureReader(engine, models).read(smallPrint()) }
            val read = document.elements.filterIsInstance<PictureElement.Paragraph>()
                .joinToString(" ") { it.plainText }.lowercase().split(Regex("[^a-z]+")).toMutableList()
            val words = SMALL_PRINT.flatMap { it.split(' ') }.map { it.trim('.', ',').lowercase() }
            val found = words.count { read.remove(it) }
            assertTrue("read $found of ${words.size} words", found >= words.size / 2)
        } finally {
            engine.close()
            models.close()
        }
    }

    @Test
    fun `what is found on the copy comes back in the photo's own pixels`() = runBlocking {
        val models = settledStore()
        val engine = OnnxInkRecognitionEngine(models)
        val images = decodeForReading(smallPrint())!!
        try {
            val recognizer = DesktopPictureRecognizer(images.pixels, engine, false, images.finding)
            assertEquals(4096 to 3072, recognizer.width to recognizer.height)

            val lines = withTimeout(60_000) { recognizer.lines() }

            assertEquals(engine.detectTextLines(images.finding).map { it.scaled(2f, 2f) }, lines)
            assertTrue("${lines.size} lines", lines.size >= SMALL_PRINT.size / 2)
            // Room for the detector's padding above the first line's ascenders: Windows finds that
            // line, and its box starts 20 px above the baseline (Linux misses it).
            val band = SMALL_PRINT_TOP - 2 * SMALL_PRINT_SIZE..SMALL_PRINT_TOP + SMALL_PRINT.size * SMALL_PRINT_SIZE * 1.6f + SMALL_PRINT_SIZE
            assertTrue("$lines", lines.all { it.top in band && it.bottom in band && it.left >= 250f })
        } finally {
            images.close()
            engine.close()
            models.close()
        }
    }

    /** A 4096×3072 photo of twenty lines in 16-pixel Inter, the app's own font, so it renders alike everywhere. */
    private fun smallPrint(): ByteArray {
        val typeface = org.jetbrains.skia.FontMgr.default.makeFromFile("src/commonMain/composeResources/font/inter.ttf")
        val photo = raster(4096, 3072) { canvas ->
            canvas.clear(Color.WHITE)
            Paint().use { paint ->
                paint.color = Color.BLACK
                paint.isAntiAlias = true
                val font = Font(typeface, SMALL_PRINT_SIZE)
                SMALL_PRINT.forEachIndexed { index, text ->
                    canvas.drawString(text, 300f, SMALL_PRINT_TOP + index * SMALL_PRINT_SIZE * 1.6f, font, paint)
                }
            }
        }
        return png(photo)
    }

    private fun png(image: Image): ByteArray = image.use {
        it.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)!!.use { data -> data.bytes }
    }

    /** A printed page: a title at 60 px, then a paragraph of three lines at 34 px. */
    private fun page(): Image {
        val typeface = textTypeface()
        val paint = Paint().apply {
            color = Color.BLACK
            isAntiAlias = true
        }
        return raster(1200, 520) { canvas ->
            canvas.clear(Color.WHITE)
            canvas.drawString("Reading Pictures", 60f, 110f, Font(typeface, 60f), paint)
            val body = Font(typeface, 34f)
            listOf(
                "The classical problem of the calculus of variations is",
                "that of finding a function on an interval minimizing",
                "a functional of the form shown below.",
            ).forEachIndexed { index, text -> canvas.drawString(text, 60f, 230f + index * 56f, body, paint) }
        }
    }

    /** The marked page's lines: each text, its font, and its baseline, from x = 60. */
    private fun markedText(): List<Triple<String, Font, Float>> {
        val typeface = textTypeface()
        return listOf(
            Triple("Reading Pictures", Font(typeface, 60f), 110f),
            Triple("The classical problem of the calculus of variations is", Font(typeface, 34f), 230f),
            Triple("that of finding a function on an interval minimizing", Font(typeface, 34f), 286f),
        )
    }

    /** The marked page's lines and the boxes round their letters, from the capitals' tops to the descenders'. */
    private fun markedLines(): List<Pair<String, PixelBox>> = markedText().map { (text, font, baseline) ->
        text to PixelBox(58f, baseline - font.metrics.capHeight - 4f, 62f + font.measureTextWidth(text), baseline + font.metrics.descent + 2f)
    }

    /** [markedText] printed: the title underlined in pen, "calculus of variations" gone over with a yellow highlighter. */
    private fun markedPage(): Image {
        val paint = Paint().apply {
            color = Color.BLACK
            isAntiAlias = true
        }
        val (heading, first, second) = markedText()
        val highlightFrom = 60f + first.second.measureTextWidth(first.first.substringBefore("calculus"))
        val highlightTo = highlightFrom + first.second.measureTextWidth("calculus of variations")
        return raster(1200, 420) { canvas ->
            canvas.clear(Color.WHITE)
            canvas.drawRect(Rect(highlightFrom - 6f, first.third - 27f, highlightTo + 6f, first.third + 6f), Paint().apply { color = 0xFFFFF176.toInt() })
            canvas.drawLine(56f, heading.third + 18f, 64f + heading.second.measureTextWidth(heading.first), heading.third + 18f, Paint().apply {
                color = 0xFF202040.toInt()
                mode = PaintMode.STROKE
                strokeWidth = 3.5f
                isAntiAlias = true
            })
            listOf(heading, first, second).forEach { (text, font, baseline) -> canvas.drawString(text, 60f, baseline, font, paint) }
        }
    }

    /** A caption, then a printed table ruled in black: [TABLE_TEXT] in [TABLE_AREA]. */
    private fun ruledTable(): Image {
        val typeface = textTypeface()
        val paint = Paint().apply {
            color = Color.BLACK
            isAntiAlias = true
        }
        val rule = Paint().apply {
            color = Color.BLACK
            strokeWidth = 3f
        }
        val rows = TABLE_TEXT.size
        val columns = TABLE_TEXT.first().size
        val cellWidth = TABLE_AREA.width / columns
        val cellHeight = TABLE_AREA.height / rows
        return raster(1000, 700) { canvas ->
            canvas.clear(Color.WHITE)
            canvas.drawString("Atomic masses of the lightest elements", 60f, 90f, Font(typeface, 40f), paint)
            (0..rows).forEach { row ->
                val y = TABLE_AREA.top + row * cellHeight
                canvas.drawLine(TABLE_AREA.left, y, TABLE_AREA.right, y, rule)
            }
            (0..columns).forEach { column ->
                val x = TABLE_AREA.left + column * cellWidth
                canvas.drawLine(x, TABLE_AREA.top, x, TABLE_AREA.bottom, rule)
            }
            val font = Font(typeface, 34f)
            TABLE_TEXT.forEachIndexed { row, cells ->
                cells.forEachIndexed { column, text ->
                    canvas.drawString(text, TABLE_AREA.left + column * cellWidth + 24f,
                        TABLE_AREA.top + row * cellHeight + cellHeight / 2f + 12f, font, paint)
                }
            }
        }
    }

    private suspend fun settledStore(root: File = temporary.newFolder(AiModelStore.DIRECTORY)): AiModelStore {
        val store = AiModelStore(root)
        withTimeout(60_000) {
            store.state.first { state ->
                state.handwritingText !is AiModelInstallState.Verifying &&
                    state.pictureLayout !is AiModelInstallState.Verifying &&
                    FormulaEngine.entries.none { state.formula(it) is AiModelInstallState.Verifying }
            }
        }
        return store
    }

    /** A store holding the development profile's picture models, linked in; null when it lacks one. */
    private suspend fun seededStore(): AiModelStore? {
        val profile = System.getProperty("vivenotes.test.formulaModels")?.let(::File) ?: return null
        val seeds = AiModelCatalog.pictureLayoutArtifacts.map { artifact ->
            File(profile, "${AiModelStore.PICTURE_LAYOUT_SLOT}/${artifact.fileName}").takeIf { it.length() == artifact.bytes }
                ?: return null
        }
        val root = temporary.newFolder()
        val slot = File(root, AiModelStore.PICTURE_LAYOUT_SLOT).apply { mkdirs() }
        seeds.forEach { seed ->
            val target = File(slot, seed.name).toPath()
            runCatching { Files.createLink(target, seed.toPath()) }.getOrElse { Files.copy(seed.toPath(), target) }
        }
        val store = settledStore(root)
        check(store.state.value.pictureLayout == AiModelInstallState.Installed) { "the development profile's picture models failed verification" }
        return store
    }
}

private val TABLE_AREA = PixelBox(60f, 160f, 940f, 620f)
private val TABLE_TEXT = listOf(
    listOf("Element", "Symbol", "Mass"),
    listOf("Hydrogen", "H", "1.008"),
    listOf("Helium", "He", "4.0026"),
    listOf("Lithium", "Li", "6.94"),
)

private const val WHITE = 0xFFFFFFFF.toInt()
private const val BLACK = 0xFF000000.toInt()

private const val SMALL_PRINT_SIZE = 16f
private const val SMALL_PRINT_TOP = 400f
private val SMALL_PRINT = (1..5).flatMap {
    listOf(
        "The classical problem of the calculus of variations is that of finding",
        "a function on an interval minimizing a functional of the form shown",
        "below, where the integrand depends on the function and its derivative.",
        "Euler and Lagrange found the equation every such minimizer satisfies.",
    )
}
