package com.vivenotes.ui.ribbon

import androidx.compose.ui.geometry.Offset
import com.vivenotes.ai.AiModelInstallState
import com.vivenotes.ai.AiModels
import com.vivenotes.ai.AiModelsState
import com.vivenotes.ai.FormulaEngine
import com.vivenotes.data.ImportedPicture
import com.vivenotes.data.PictureLibrary
import com.vivenotes.localization.Strings
import com.vivenotes.model.BlockType
import com.vivenotes.model.Outline
import com.vivenotes.model.PageDoc
import com.vivenotes.picturereading.EquationSize
import com.vivenotes.picturereading.ParagraphStyle
import com.vivenotes.picturereading.PictureDocument
import com.vivenotes.picturereading.PictureElement
import com.vivenotes.picturereading.PictureReader
import com.vivenotes.picturereading.PictureReadingProgress
import com.vivenotes.picturereading.PictureUnreadableException
import com.vivenotes.picturereading.PixelBox
import com.vivenotes.picturereading.TextPiece
import com.vivenotes.ui.shell.CanvasPlacement
import com.vivenotes.ui.shell.CanvasScrollTarget
import com.vivenotes.workspace.WorkspaceState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Convert to text from the toolkit's press to the objects on the page (PR10, PR11), with the reader,
 * the models and the canvas's measuring answered by the test.
 */
class PictureConversionsTest {
    private val picture = Outline.Image(id = "photo", x = 100f, y = 200f, width = 320f, height = 240f, attachmentId = "sha")
    private var state = pageWith(listOf(picture))
    private val placement = CanvasPlacement()
    private val pictures = Pictures()
    private val models = Models()
    private var reads = 0
    private var readBytes: ByteArray? = null
    private var reading: suspend ((PictureReadingProgress) -> Unit) -> PictureDocument = { document(paragraph("Notes")) }
    private val reader = object : PictureReader {
        override suspend fun read(bytes: ByteArray, onProgress: (PictureReadingProgress) -> Unit): PictureDocument {
            reads++
            readBytes = bytes
            return reading(onProgress)
        }
    }

    private fun pageWith(outlines: List<Outline>): WorkspaceState {
        val demo = WorkspaceState.demo()
        return demo.copy(notebooks = demo.notebooks.map { notebook ->
            notebook.copy(sections = notebook.sections.map { section ->
                section.copy(pages = section.pages.map { page ->
                    if (page.id == demo.selectedPageId) page.copy(document = PageDoc(outlines = outlines)) else page
                })
            })
        })
    }

    private val outlines: List<Outline> get() = state.selectedPage!!.document.outlines

    private fun TestScope.conversions(models: AiModels? = this@PictureConversionsTest.models) = PictureConversions(
        reader, pictures, models, placement, this, { state }, { state = it(state) },
        measure = { EquationSize(100f, 40f) },
    )

    /** The canvas's measuring answer: every object [height] tall, the page's content ending at [contentBottom]. */
    private fun TestScope.canvasAnswers(height: Float, contentBottom: Float) = launch(start = CoroutineStart.UNDISPATCHED) {
        placement.contentBottom = { contentBottom }
        while (placement.pendingLayout == null) delay(1)
        val request = placement.pendingLayout!!
        placement.complete(request, request.outlines.associate { it.id to height })
    }

    private fun paragraph(text: String, style: ParagraphStyle = ParagraphStyle.Body) =
        PictureElement.Paragraph(style, listOf(TextPiece.Words(text)), PixelBox(0f, 0f, 10f, 10f))

    private fun document(vararg elements: PictureElement) = PictureDocument(1000, 800, elements.toList())

    @Test
    fun aPicturesTextLandsUnderItAsOneUndoStepSelectedAndInView() = runTest {
        reading = { document(paragraph("Title", ParagraphStyle.Heading), paragraph("Body text"),
            PictureElement.Formula("x^{2}", PixelBox(0f, 0f, 10f, 10f))) }
        val conversions = conversions()
        canvasAnswers(height = 50f, contentBottom = 440f)

        conversions.convert(picture)
        advanceUntilIdle()

        val added = outlines - picture
        val text = added.filterIsInstance<Outline.Text>().single()
        val equation = added.filterIsInstance<Outline.Equation>().single()
        assertEquals(listOf(BlockType.Heading2, BlockType.Paragraph), text.blocks.map { it.type })
        assertEquals(listOf("Title", "Body text"), text.blocks.map { it.text })
        assertEquals(100f, text.x)
        assertEquals(440f + PictureConversions.PLACEMENT_MARGIN, text.y)
        assertEquals("x^{2}", equation.latex)
        assertEquals(100f + (Outline.Text.DEFAULT_WIDTH - 100f) / 2f, equation.x)
        assertEquals(text.y + 50f + 24f, equation.y)
        assertEquals(setOf(text.id), state.selectedTextOutlineIds)
        assertEquals(setOf(equation.id), state.selectedObjectIds)
        assertEquals(CanvasScrollTarget(state.selectedPageId!!, text.y), placement.scrollTarget)
        assertNull(conversions.running.value)
        assertNull(conversions.message)

        state = state.undoStructure()

        assertEquals(listOf<Outline>(picture), outlines)
    }

    @Test
    fun aPicturesTableLandsAsATableObjectUnderItsTextAndOneUndoTakesBothAway() = runTest {
        reading = { document(paragraph("Truth table"), PictureElement.Table(
            cells = listOf(listOf("p", "q", "p→q"), listOf("T", "F", "F")),
            columnWidths = listOf(100f, 100f, 200f),
            headerRow = true,
            box = PixelBox(100f, 100f, 900f, 400f),
        )) }
        val conversions = conversions()
        canvasAnswers(height = 50f, contentBottom = 440f)

        conversions.convert(picture)
        advanceUntilIdle()

        val added = outlines - picture
        val text = added.filterIsInstance<Outline.Text>().single()
        val table = added.filterIsInstance<Outline.Table>().single()
        assertEquals(listOf("Truth table"), text.blocks.map { it.text })
        assertEquals(listOf(listOf("p", "q", "p→q"), listOf("T", "F", "F")), table.rows.map { row -> row.cells.map { it.plainText } })
        assertTrue(table.headerRow)
        assertFalse(table.inkOnly)
        assertEquals(100f, table.x)
        assertEquals(text.y + 50f + 24f, table.y)
        assertEquals(setOf(table.id), state.selectedObjectIds)
        assertNull(conversions.message)

        state = state.undoStructure()

        assertEquals(listOf<Outline>(picture), outlines)
    }

    @Test
    fun contentBelowThePicturePutsTheTextUnderEverything() = runTest {
        val conversions = conversions()
        canvasAnswers(height = 50f, contentBottom = 900f)

        conversions.convert(picture)
        advanceUntilIdle()

        assertEquals(900f + PictureConversions.PLACEMENT_MARGIN, (outlines - picture).single().y)
    }

    @Test
    fun aPictureWithNothingToReadSaysSo() = runTest {
        reading = { document() }
        val conversions = conversions()

        conversions.convert(picture)
        advanceUntilIdle()

        assertEquals(Strings.no_text_or_formulas_were_found_in_this_picture, conversions.message)
        assertEquals(listOf<Outline>(picture), outlines)
    }

    @Test
    fun aPictureThatCannotBeDecodedSaysSo() = runTest {
        reading = { throw PictureUnreadableException() }
        val conversions = conversions()

        conversions.convert(picture)
        advanceUntilIdle()

        assertEquals(Strings.this_picture_could_not_be_read, conversions.message)
        assertNull(conversions.running.value)
    }

    @Test
    fun aMissingFileIsAPictureThatCannotBeRead() = runTest {
        pictures.files.clear()
        val conversions = conversions()

        conversions.convert(picture)
        advanceUntilIdle()

        assertEquals(Strings.this_picture_could_not_be_read, conversions.message)
        assertEquals(0, reads)
    }

    @Test
    fun aPictureDeletedWhileItWasReadGetsNothingPlaced() = runTest {
        val release = CompletableDeferred<Unit>()
        reading = { release.await(); document(paragraph("late")) }
        val conversions = conversions()

        conversions.convert(picture)
        advanceUntilIdle()
        state = pageWith(emptyList())
        release.complete(Unit)
        advanceUntilIdle()

        assertEquals(Strings.the_page_changed_before_the_text_could_be_placed, conversions.message)
        assertTrue(outlines.isEmpty())
    }

    @Test
    fun progressIsShownAndStopPlacesNothing() = runTest {
        reading = { progress ->
            progress(PictureReadingProgress.Text(3, 12))
            awaitCancellation()
        }
        val conversions = conversions()

        conversions.convert(picture)
        advanceUntilIdle()

        assertEquals(PictureConversion(picture.id, state.selectedPageId!!,
            ConversionStage.Reading(PictureReadingProgress.Text(3, 12))), conversions.running.value)
        assertEquals("Reading text: 3 of 12 lines", conversions.running.value!!.stage.label())
        assertEquals(0.25f, conversions.running.value!!.stage.fraction())

        conversions.stop()
        advanceUntilIdle()

        assertNull(conversions.running.value)
        assertNull(conversions.message)
        assertEquals(listOf<Outline>(picture), outlines)
    }

    @Test
    fun aSecondPressWhileConvertingStartsNothing() = runTest {
        reading = { awaitCancellation() }
        val conversions = conversions()

        conversions.convert(picture)
        conversions.convert(picture)
        advanceUntilIdle()

        assertEquals(1, reads)
        conversions.stop()
    }

    @Test
    fun withoutTheLayoutModelItAsksAndCancelReadsNothing() = runTest {
        models.layout(AiModelInstallState.NotInstalled)
        val conversions = conversions()

        conversions.convert(picture)

        assertSame(picture, (conversions.asking as ConversionSource.PagePicture).picture)
        assertNull(conversions.running.value)
        conversions.answer(null)
        advanceUntilIdle()

        assertNull(conversions.asking)
        assertEquals(0, reads)
        assertEquals(0, models.downloads)
    }

    @Test
    fun readingWithoutTheLayoutModelStillPlacesText() = runTest {
        models.layout(AiModelInstallState.NotInstalled)
        val conversions = conversions()
        canvasAnswers(height = 50f, contentBottom = 440f)

        conversions.convert(picture)
        conversions.answer(false)
        advanceUntilIdle()

        assertEquals(1, reads)
        assertEquals(0, models.downloads)
        assertEquals("Notes", (outlines - picture).filterIsInstance<Outline.Text>().single().blocks.single().text)
    }

    @Test
    fun downloadingTheLayoutModelShowsItsProgressThenReads() = runTest {
        models.layout(AiModelInstallState.NotInstalled)
        val conversions = conversions()

        conversions.convert(picture)
        conversions.answer(true)
        advanceUntilIdle()

        assertEquals(1, models.downloads)
        assertEquals(ConversionStage.Downloading(0f), conversions.running.value?.stage)
        models.layout(AiModelInstallState.Downloading(50, 100))
        advanceUntilIdle()
        assertEquals(ConversionStage.Downloading(0.5f), conversions.running.value?.stage)
        assertEquals(0, reads)

        // Answered only once there is something to measure: its polling would keep the test from idling.
        canvasAnswers(height = 50f, contentBottom = 440f)
        models.layout(AiModelInstallState.Installed)
        advanceUntilIdle()

        assertEquals(1, reads)
        assertEquals(2, outlines.size)
        assertNull(conversions.running.value)
    }

    @Test
    fun aFailedLayoutDownloadSaysSoAndReadsNothing() = runTest {
        models.layout(AiModelInstallState.NotInstalled)
        val conversions = conversions()

        conversions.convert(picture)
        conversions.answer(true)
        advanceUntilIdle()
        models.layout(AiModelInstallState.Downloading(10, 100))
        advanceUntilIdle()
        models.layout(AiModelInstallState.Failed("offline"))
        advanceUntilIdle()

        assertEquals(Strings.layout_model_download_failed, conversions.message)
        assertEquals(0, reads)
        assertNull(conversions.running.value)
    }

    @Test
    fun aDownloadAlreadyUnderWayIsWaitedForWithoutAsking() = runTest {
        models.layout(AiModelInstallState.Downloading(1, 100))
        val conversions = conversions()

        conversions.convert(picture)
        advanceUntilIdle()

        assertNull(conversions.asking)
        assertEquals(ConversionStage.Downloading(0.01f), conversions.running.value?.stage)
        conversions.stop()
        advanceUntilIdle()
        assertEquals(0, models.downloads)
    }

    /** An image file as Import ▸ Text from image hands it over: the file's bytes, nothing stored. */
    private val photo = byteArrayOf(9, 8, 7, 6)

    @Test
    fun anImageFilesTextLandsUnderThePagesContentWhereAnImportWouldAndOneUndoTakesItAway() = runTest {
        placement.visibleOrigin = { Offset(30f, 60f) }
        reading = { document(paragraph("Board"), PictureElement.Formula("e^{i\\pi}", PixelBox(0f, 0f, 10f, 10f))) }
        val conversions = conversions()
        canvasAnswers(height = 50f, contentBottom = 440f)

        conversions.convertImage(photo)
        assertNull(conversions.running.value!!.pictureId)
        advanceUntilIdle()

        assertSame(photo, readBytes)
        assertEquals(0, pictures.imports)
        val added = outlines - picture
        val text = added.filterIsInstance<Outline.Text>().single()
        assertEquals(listOf("Board"), text.blocks.map { it.text })
        assertEquals(30f + IMPORT_MARGIN, text.x)
        assertEquals(440f + IMPORT_MARGIN, text.y)
        assertEquals("e^{i\\pi}", added.filterIsInstance<Outline.Equation>().single().latex)
        assertEquals(CanvasScrollTarget(state.selectedPageId!!, text.y), placement.scrollTarget)
        assertNull(conversions.running.value)
        assertNull(conversions.message)

        state = state.undoStructure()

        assertEquals(listOf<Outline>(picture), outlines)
    }

    @Test
    fun anImageFilesTextOnAnEmptyPageStartsWhereTheUserIsLooking() = runTest {
        state = pageWith(emptyList())
        placement.visibleOrigin = { Offset(30f, 600f) }
        val conversions = conversions()
        canvasAnswers(height = 50f, contentBottom = 0f)

        conversions.convertImage(photo)
        advanceUntilIdle()

        val text = outlines.single()
        assertEquals(30f + IMPORT_MARGIN, text.x)
        assertEquals(600f + IMPORT_MARGIN, text.y)
    }

    @Test
    fun anImageFilesFiguresAreStoredButTheFileIsNot() = runTest {
        reading = { document(paragraph("Plot"), PictureElement.Figure(PixelBox(0f, 0f, 10f, 10f), byteArrayOf(1, 1))) }
        val conversions = conversions()
        canvasAnswers(height = 50f, contentBottom = 440f)

        conversions.convertImage(photo)
        advanceUntilIdle()

        assertEquals(1, pictures.imports)
        assertEquals("crop-2", (outlines - picture).filterIsInstance<Outline.Image>().single().attachmentId)
    }

    @Test
    fun anImageFileWaitsOnTheLayoutQuestionAndReadsWithoutIt() = runTest {
        models.layout(AiModelInstallState.NotInstalled)
        val conversions = conversions()

        conversions.convertImage(photo)

        assertSame(photo, (conversions.asking as ConversionSource.ImageFile).bytes)
        assertEquals(0, reads)
        canvasAnswers(height = 50f, contentBottom = 440f)
        conversions.answer(false)
        advanceUntilIdle()

        assertSame(photo, readBytes)
        assertEquals(0, models.downloads)
        assertEquals(listOf("Notes"), (outlines - picture).filterIsInstance<Outline.Text>().single().blocks.map { it.text })
    }

    @Test
    fun anImageFileWhileAPictureIsReadStartsNothing() = runTest {
        reading = { awaitCancellation() }
        val conversions = conversions()

        conversions.convert(picture)
        advanceUntilIdle()
        conversions.convertImage(photo)
        advanceUntilIdle()

        assertEquals(1, reads)
        assertEquals(picture.id, conversions.running.value?.pictureId)
        conversions.stop()
    }

    @Test
    fun anImageFileWhosePageWasLeftWhileItWasReadGetsNothingPlaced() = runTest {
        val release = CompletableDeferred<Unit>()
        reading = { release.await(); document(paragraph("late")) }
        val conversions = conversions()

        conversions.convertImage(photo)
        advanceUntilIdle()
        state = state.selectPage(state.selectedSection!!.pages.first { it.id != state.selectedPageId }.id)
        release.complete(Unit)
        advanceUntilIdle()

        assertEquals(Strings.the_page_changed_before_the_text_could_be_placed, conversions.message)
        assertTrue(state.notebooks.flatMap { it.sections }.flatMap { it.pages }.none { page ->
            page.document.outlines.any { it is Outline.Text && it.blocks.any { block -> block.text == "late" } }
        })
    }

    @Test
    fun anImageFileChosenAfterItsPageWentSaysSoAndReadsNothing() = runTest {
        state = state.copy(selectedPageId = "")
        val conversions = conversions()

        conversions.convertImage(photo)
        advanceUntilIdle()

        assertEquals(Strings.the_page_changed_before_the_text_could_be_placed, conversions.message)
        assertEquals(0, reads)
        assertNull(conversions.running.value)
    }

    @Test
    fun anImageFileThatIsNotAPictureSaysSo() = runTest {
        reading = { throw PictureUnreadableException() }
        val conversions = conversions()

        conversions.convertImage(photo)
        advanceUntilIdle()

        assertEquals(Strings.this_picture_could_not_be_read, conversions.message)
        assertEquals(listOf<Outline>(picture), outlines)
    }

    /** Holds the one picture this test reads, and stores figure crops as pictures of 400×200. */
    private class Pictures : PictureLibrary {
        val files = mutableMapOf("sha" to byteArrayOf(1, 2, 3))
        var imports = 0
        override suspend fun choose(): ImportedPicture? = null
        override suspend fun import(bytes: ByteArray): ImportedPicture {
            imports++
            return ImportedPicture("crop-${bytes.size}", 400, 200)
        }
        override suspend fun bytes(attachmentId: String): ByteArray? = files[attachmentId]
    }

    /** Models whose layout state the test sets, counting the downloads asked for. */
    private class Models : AiModels {
        private val flow = MutableStateFlow(AiModelsState(pictureLayout = AiModelInstallState.Installed))
        override val state: StateFlow<AiModelsState> = flow
        var downloads = 0

        fun layout(install: AiModelInstallState) {
            flow.value = flow.value.copy(pictureLayout = install)
        }

        override fun download(engine: FormulaEngine) = Unit
        override fun delete(engine: FormulaEngine) = Unit
        override fun selectFormulaEngine(engine: FormulaEngine) = Unit
        override fun downloadPictureLayout() {
            downloads++
        }
    }
}
