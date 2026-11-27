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

    /** A store holding the development profile's layout model, linked in; null when it has none. */
    private suspend fun seededStore(): AiModelStore? {
        val seed = System.getProperty("vivenotes.test.formulaModels")?.let(::File)
            ?.let { File(it, "${AiModelStore.PICTURE_LAYOUT_SLOT}/${AiModelCatalog.PICTURE_LAYOUT_MODEL.fileName}") }
        if (seed == null || seed.length() != AiModelCatalog.PICTURE_LAYOUT_MODEL.bytes) return null
        val root = temporary.newFolder()
        val slot = File(root, AiModelStore.PICTURE_LAYOUT_SLOT).apply { mkdirs() }
        val target = File(slot, AiModelCatalog.PICTURE_LAYOUT_MODEL.fileName).toPath()
        runCatching { Files.createLink(target, seed.toPath()) }.getOrElse { Files.copy(seed.toPath(), target) }
        val store = settledStore(root)
        check(store.state.value.pictureLayout == AiModelInstallState.Installed) { "the development profile's layout model failed verification" }
        return store
    }
}
