package com.vivenotes.ui.ribbon

import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.vivenotes.ai.AiModelInstallState
import com.vivenotes.ai.AiModels
import com.vivenotes.ai.AiModelsState
import com.vivenotes.ai.FormulaEngine
import com.vivenotes.data.ImportedPicture
import com.vivenotes.data.PictureLibrary
import com.vivenotes.model.BlockType
import com.vivenotes.model.Mark
import com.vivenotes.model.Outline
import com.vivenotes.picturereading.ParagraphStyle
import com.vivenotes.picturereading.PictureDocument
import com.vivenotes.picturereading.PictureElement
import com.vivenotes.picturereading.PictureHighlights
import com.vivenotes.picturereading.PictureReader
import com.vivenotes.picturereading.PictureReadingProgress
import com.vivenotes.picturereading.PixelBox
import com.vivenotes.picturereading.TextEmphasis
import com.vivenotes.picturereading.TextPiece
import com.vivenotes.ui.ribbon.document.PictureObjectTags
import com.vivenotes.ui.shell.WorkspaceScreen
import com.vivenotes.ui.shell.WorkspaceTestTags
import com.vivenotes.ui.theme.ViveNotesTheme
import com.vivenotes.workspace.WorkspaceState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.skia.Color
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Convert to text as the user meets it: a picture clicked on the page, its toolkit's button, the
 * bar while it reads, and the text and formula it leaves under the picture — from a page where
 * nothing is selected yet.
 */
@OptIn(ExperimentalTestApi::class)
class PictureConversionUiTest {
    private val attachment = "a".repeat(64)
    private val start: WorkspaceState = WorkspaceState.demo().let { demo ->
        demo.insertPicture(demo.selectedPageId!!, ImportedPicture(attachment, 400, 300), 40f, 120f)
            .copy(selectedObjectIds = emptySet())
    }
    private val picture: Outline.Image = start.selectedPage!!.document.outlines.filterIsInstance<Outline.Image>().single()

    /** What the page held before: its empty body box and the picture. */
    private val before: List<Outline> = start.selectedPage!!.document.outlines

    private fun added(state: WorkspaceState): List<Outline> = state.selectedPage!!.document.outlines - before.toSet()

    private val reading = CompletableDeferred<Unit>()
    private var reads = 0

    /** What the picture reads as: a heading, a paragraph with a formula in it, and an equation. */
    private var read = { box: PixelBox ->
        PictureDocument(400, 300, listOf(
            PictureElement.Paragraph(ParagraphStyle.Heading, listOf(TextPiece.Words("Lecture six")), box),
            PictureElement.Paragraph(ParagraphStyle.Body,
                listOf(TextPiece.Words("Let"), TextPiece.Math("f"), TextPiece.Words("be smooth")), box),
            PictureElement.Formula("x^{2}+1", box),
        ))
    }
    private val reader = object : PictureReader {
        override suspend fun read(bytes: ByteArray, onProgress: (PictureReadingProgress) -> Unit): PictureDocument {
            reads++
            onProgress(PictureReadingProgress.Text(2, 5))
            reading.await()
            return read(box)
        }
    }
    private val box = PixelBox(0f, 0f, 10f, 10f)

    private fun ComposeUiTest.setWorkspace(models: AiModels?, onState: (WorkspaceState) -> Unit) {
        setContent {
            var state by remember { mutableStateOf(start) }
            ViveNotesTheme(darkTheme = true) {
                WorkspaceScreen(state = state, onStateChange = { state = it(state); onState(state) },
                    pictures = Pictures(), aiModels = models, pictureReader = reader)
            }
        }
    }

    @Test
    fun aClickedPictureConvertsToTextAndAFormulaPlacedUnderIt() = runDesktopComposeUiTest(width = 1400, height = 1000) {
        var observed = start
        setWorkspace(Models(AiModelInstallState.Installed)) { observed = it }

        onAllNodesWithTag(PictureConversionTags.Convert).assertCountEquals(0)
        onNodeWithTag(WorkspaceTestTags.primeObject(picture.id)).performClick()
        onNodeWithTag(PictureConversionTags.Convert).assertIsDisplayed().performClick()

        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PictureConversionTags.Bar).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag(PictureConversionTags.Bar).assert(hasAnyDescendant(hasText("Reading text: 2 of 5 lines", substring = true)))
        // The same button now stops the reading.
        onNodeWithTag(PictureConversionTags.Convert).assert(hasContentDescription("Stop converting"))

        reading.complete(Unit)
        waitUntil(timeoutMillis = 10_000) { added(observed).size == 2 }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PictureConversionTags.Bar).fetchSemanticsNodes().isEmpty() }

        val outlines = added(observed)
        val text = outlines.filterIsInstance<Outline.Text>().single()
        val equation = outlines.filterIsInstance<Outline.Equation>().single()
        assertEquals(listOf(BlockType.Heading2, BlockType.Paragraph), text.blocks.map { it.type })
        assertEquals("Let \\(f\\) be smooth", text.blocks[1].text)
        assertEquals("x^{2}+1", equation.latex)
        assertEquals(picture.x, text.x)
        assertTrue(text.y >= picture.y + picture.height, "the text lands under the picture")
        assertTrue(equation.y > text.y, "the formula follows the text")
        assertEquals(1, reads)
    }

    /** EM7: words underlined and highlighted on the picture come out underlined and highlighted in the text box. */
    @Test
    fun aConvertedPictureKeepsItsUnderlinesAndHighlights() = runDesktopComposeUiTest(width = 1400, height = 1000) {
        read = { box ->
            PictureDocument(400, 300, listOf(
                PictureElement.Paragraph(ParagraphStyle.Heading, listOf(TextPiece.Words("Human Brain", TextEmphasis(underline = true))), box),
                PictureElement.Paragraph(ParagraphStyle.Bullet, listOf(
                    TextPiece.Words("Cerebellum:", TextEmphasis(highlight = PictureHighlights.YELLOW)),
                    TextPiece.Words("Coordination and balance"),
                ), box),
            ))
        }
        var observed = start
        setWorkspace(Models(AiModelInstallState.Installed)) { observed = it }

        onNodeWithTag(WorkspaceTestTags.primeObject(picture.id)).performClick()
        onNodeWithTag(PictureConversionTags.Convert).assertIsDisplayed().performClick()
        reading.complete(Unit)
        waitUntil(timeoutMillis = 10_000) { added(observed).size == 1 }

        val text = added(observed).filterIsInstance<Outline.Text>().single()
        assertEquals(listOf(BlockType.Heading2, BlockType.Bullet), text.blocks.map { it.type })
        assertEquals(listOf("Human Brain"), text.blocks[0].runs.filter { Mark.Underline in it.marks }.map { it.text })
        assertEquals(listOf("Cerebellum:"), text.blocks[1].runs.filter { Mark.Highlight(PictureHighlights.YELLOW) in it.marks }.map { it.text })
        assertTrue(text.blocks[1].runs.none { Mark.Underline in it.marks }, "the bullet's words are not underlined")
        // The text box shows them: the words are on the page under the picture.
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Human Brain", substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun withoutTheLayoutModelTheConversionAsksFirst() = runDesktopComposeUiTest(width = 1400, height = 1000) {
        var observed = start
        val models = Models(AiModelInstallState.NotInstalled)
        setWorkspace(models) { observed = it }
        reading.complete(Unit)

        onNodeWithTag(WorkspaceTestTags.primeObject(picture.id)).performClick()
        onNodeWithTag(PictureConversionTags.Convert).performClick()
        onNodeWithTag(PictureConversionTags.Question).assertIsDisplayed()
        onNodeWithTag(PictureConversionTags.CancelQuestion).performClick()
        waitForIdle()
        onAllNodesWithTag(PictureConversionTags.Question).assertCountEquals(0)
        assertEquals(0, reads)

        onNodeWithTag(WorkspaceTestTags.primeObject(picture.id)).performClick()
        onNodeWithTag(PictureConversionTags.Convert).performClick()
        onNodeWithTag(PictureConversionTags.WithoutLayout).performClick()

        waitUntil(timeoutMillis = 10_000) { added(observed).size == 2 }
        onAllNodesWithTag(PictureConversionTags.Message).assertCountEquals(0)
        assertEquals(0, models.downloads)
        assertEquals(1, reads)
    }

    /** Each answer reads on one line: a wrapped "Download and convert" stood taller than the rest. */
    @Test
    fun theQuestionsAnswersEachFitOnOneLine() = runDesktopComposeUiTest(width = 1400, height = 1000) {
        setWorkspace(Models(AiModelInstallState.NotInstalled)) { }

        onNodeWithTag(WorkspaceTestTags.primeObject(picture.id)).performClick()
        onNodeWithTag(PictureConversionTags.Convert).performClick()
        onNodeWithTag(PictureConversionTags.Question).assertIsDisplayed()
        for (tag in listOf(PictureConversionTags.CancelQuestion, PictureConversionTags.WithoutLayout,
            PictureConversionTags.Download)) {
            onNodeWithTag(tag).assertIsDisplayed().assertHeightIsEqualTo(ButtonDefaults.MinHeight)
        }
    }

    @Test
    fun withoutAReaderThePictureToolkitHasNoConvert() = runDesktopComposeUiTest(width = 1400, height = 1000) {
        setContent {
            var state by remember { mutableStateOf(start) }
            ViveNotesTheme(darkTheme = true) {
                WorkspaceScreen(state = state, onStateChange = { state = it(state) }, pictures = Pictures())
            }
        }

        onNodeWithTag(WorkspaceTestTags.primeObject(picture.id)).performClick()
        onNodeWithTag(PictureObjectTags.Background).assertIsDisplayed()
        onAllNodesWithTag(PictureConversionTags.Convert).assertCountEquals(0)
    }

    private fun pngOf(width: Int, height: Int): ByteArray = Surface.makeRasterN32Premul(width, height).use { surface ->
        surface.canvas.clear(Color.WHITE)
        surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)!!.bytes
    }

    private inner class Pictures : PictureLibrary {
        override suspend fun choose(): ImportedPicture? = null
        override suspend fun import(bytes: ByteArray): ImportedPicture? = null
        override suspend fun bytes(attachmentId: String): ByteArray? = if (attachmentId == attachment) pngOf(400, 300) else null
    }

    private class Models(layout: AiModelInstallState) : AiModels {
        override val state: StateFlow<AiModelsState> = MutableStateFlow(AiModelsState(pictureLayout = layout))
        var downloads = 0
        override fun download(engine: FormulaEngine) = Unit
        override fun delete(engine: FormulaEngine) = Unit
        override fun selectFormulaEngine(engine: FormulaEngine) = Unit
        override fun downloadPictureLayout() {
            downloads++
        }
    }
}
