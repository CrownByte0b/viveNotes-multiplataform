package com.vivenotes.ui.ribbon.file

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.vivenotes.ai.AiModelInstallState
import com.vivenotes.ai.AiModels
import com.vivenotes.ai.AiModelsState
import com.vivenotes.ai.FormulaEngine
import com.vivenotes.data.DeletedItem
import com.vivenotes.data.ImportedPicture
import com.vivenotes.data.PictureLibrary
import com.vivenotes.model.Outline
import com.vivenotes.picturereading.ParagraphStyle
import com.vivenotes.picturereading.PictureDocument
import com.vivenotes.ui.ribbon.draw.TableTags
import com.vivenotes.picturereading.PictureElement
import com.vivenotes.picturereading.PictureReader
import com.vivenotes.picturereading.PictureReadingProgress
import com.vivenotes.picturereading.PixelBox
import com.vivenotes.picturereading.TextPiece
import com.vivenotes.ui.ribbon.PictureConversionTags
import com.vivenotes.ui.ribbon.document.DocumentRibbonTags
import com.vivenotes.ui.shell.WorkspaceScreen
import com.vivenotes.ui.theme.ViveNotesTheme
import com.vivenotes.workspace.FileActions
import com.vivenotes.workspace.FilePane
import com.vivenotes.workspace.RibbonTab
import com.vivenotes.workspace.WorkspaceState
import com.vivenotes.workspace.isUnwritten
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * File ▸ Import ▸ Text from image as the user meets it: the Import menu (and the Document tab's
 * Picture menu, which offers it too), the platform's chooser, the bar while the file reads, and its
 * text on the open page — the file's own bytes handed to the reader, never stored.
 */
@OptIn(ExperimentalTestApi::class)
class TextFromImageTest {
    private val photo = byteArrayOf(4, 0, 9, 6)
    private val box = PixelBox(0f, 0f, 10f, 10f)
    private val reading = CompletableDeferred<Unit>()
    private val readBytes = mutableListOf<ByteArray>()
    private val reader = object : PictureReader {
        override suspend fun read(bytes: ByteArray, onProgress: (PictureReadingProgress) -> Unit): PictureDocument {
            readBytes += bytes
            onProgress(PictureReadingProgress.Text(1, 3))
            reading.await()
            return PictureDocument(4096, 3072, listOf(
                PictureElement.Paragraph(ParagraphStyle.Heading, listOf(TextPiece.Words("Week nine")), box),
                PictureElement.Paragraph(ParagraphStyle.Body, listOf(TextPiece.Words("Read from the photo")), box),
            ))
        }
    }

    /** What the page's text boxes say, the empty body box Android never saves left out. */
    private fun written(state: WorkspaceState): List<String> = state.selectedPage!!.document.outlines
        .filterIsInstance<Outline.Text>().filterNot { it.isUnwritten() }.flatMap { box -> box.blocks.map { it.text } }

    private fun ComposeUiTest.setWorkspace(
        pictures: Pictures,
        initial: WorkspaceState = WorkspaceState.demo().copy(activeTab = RibbonTab.File),
        reader: PictureReader? = this@TextFromImageTest.reader,
        fileActions: FileActions? = null,
        onState: (WorkspaceState) -> Unit = {},
    ) {
        setContent {
            var state by remember { mutableStateOf(initial) }
            ViveNotesTheme(darkTheme = true) {
                WorkspaceScreen(state = state, onStateChange = { state = it(state); onState(state) },
                    pictures = pictures, aiModels = Models(), pictureReader = reader, fileActions = fileActions)
            }
        }
    }

    @Test
    fun theImportMenuReadsAnImageFilesTextOntoTheOpenPage() = runDesktopComposeUiTest(width = 2000, height = 1000) {
        val pictures = Pictures(photo)
        var observed = WorkspaceState.demo()
        setWorkspace(pictures) { observed = it }
        val before = written(WorkspaceState.demo())

        onNodeWithTag(FileRibbonTags.Import).assertIsEnabled().performClick()
        onNodeWithTag(FileRibbonTags.ImportTextFromImage).assertIsEnabled().performClick()

        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PictureConversionTags.Bar).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag(PictureConversionTags.Bar).assert(hasAnyDescendant(hasText("Reading text: 1 of 3 lines", substring = true)))
        assertEquals(1, pictures.choices)
        assertSame(photo, readBytes.single())
        // While it reads, a second image waits.
        onNodeWithTag(FileRibbonTags.Import).performClick()
        onNodeWithTag(FileRibbonTags.ImportTextFromImage).assertIsNotEnabled()
        onNodeWithTag(FileRibbonTags.Import).performClick()

        reading.complete(Unit)
        waitUntil(timeoutMillis = 10_000) { written(observed) == before + listOf("Week nine", "Read from the photo") }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PictureConversionTags.Bar).fetchSemanticsNodes().isEmpty() }
        assertEquals(0, pictures.imports, "the file itself is not stored")
        assertEquals(1, readBytes.size)
    }

    /** A photographed truth table lands as the page's table: cells that show what was read, and can be typed in. */
    @Test
    fun anImagesTableLandsOnThePageAsATableShowingItsCells() = runDesktopComposeUiTest(width = 2000, height = 1000) {
        val tableReader = object : PictureReader {
            override suspend fun read(bytes: ByteArray, onProgress: (PictureReadingProgress) -> Unit): PictureDocument =
                PictureDocument(1000, 800, listOf(PictureElement.Table(
                    cells = listOf(listOf("p", "q", "p→q"), listOf("T", "F", "F")),
                    columnWidths = listOf(100f, 100f, 200f),
                    headerRow = true,
                    box = PixelBox(100f, 100f, 900f, 400f),
                )))
        }
        var observed = WorkspaceState.demo()
        setWorkspace(Pictures(photo), reader = tableReader) { observed = it }

        onNodeWithTag(FileRibbonTags.Import).performClick()
        onNodeWithTag(FileRibbonTags.ImportTextFromImage).performClick()

        waitUntil(timeoutMillis = 10_000) {
            observed.selectedPage?.document?.outlines?.any { it is Outline.Table } == true
        }
        val table = observed.selectedPage!!.document.outlines.filterIsInstance<Outline.Table>().single()
        assertEquals(listOf(listOf("p", "q", "p→q"), listOf("T", "F", "F")), table.rows.map { row -> row.cells.map { it.plainText } })
        waitForIdle()
        table.rows.flatMap { it.cells }.forEach { cell ->
            onNodeWithTag(TableTags.cell(cell.id)).assertIsDisplayed().assert(hasText(cell.plainText))
        }
    }

    @Test
    fun aCancelledChooserReadsNothingAndTheMenuOffersItAgain() = runDesktopComposeUiTest(width = 2000, height = 1000) {
        val pictures = Pictures(null)
        setWorkspace(pictures)

        onNodeWithTag(FileRibbonTags.Import).performClick()
        onNodeWithTag(FileRibbonTags.ImportTextFromImage).performClick()
        waitUntil(timeoutMillis = 5_000) { pictures.choices == 1 }
        waitForIdle()

        onAllNodesWithTag(PictureConversionTags.Bar).assertCountEquals(0)
        assertEquals(0, readBytes.size)
        onNodeWithTag(FileRibbonTags.Import).performClick()
        onNodeWithTag(FileRibbonTags.ImportTextFromImage).assertIsEnabled()
    }

    /** The text has to land on a page, so without one open the command waits. */
    @Test
    fun withoutAnOpenPageAnImagesTextCannotBeImported() = runDesktopComposeUiTest(width = 2000, height = 1000) {
        val pictures = Pictures(photo)
        setWorkspace(pictures, initial = WorkspaceState(emptyList(), "", "", "", activeTab = RibbonTab.File))

        onNodeWithTag(FileRibbonTags.Import).assertIsEnabled().performClick()
        onNodeWithTag(FileRibbonTags.ImportTextFromImage).assertIsDisplayed().assertIsNotEnabled()
            .performTouchInput { click() }
        waitForIdle()

        assertEquals(0, pictures.choices)
    }

    /** Where nothing can read pictures the menu does not offer it, and with nothing else to bring in, no menu opens. */
    @Test
    fun withoutAReaderTheMenuHasNoTextFromImage() = runDesktopComposeUiTest(width = 2000, height = 1000) {
        setWorkspace(Pictures(photo), reader = null, fileActions = null)
        onNodeWithTag(FileRibbonTags.Import).assertIsNotEnabled()
    }

    @Test
    fun withoutAReaderTheNotebooksMenuHasNoTextFromImage() = runDesktopComposeUiTest(width = 2000, height = 1000) {
        setWorkspace(Pictures(photo), reader = null, fileActions = NotebookActions())

        onNodeWithTag(FileRibbonTags.Import).performClick()
        onNodeWithTag(FileRibbonTags.ImportFile).assertIsDisplayed()
        onAllNodesWithTag(FileRibbonTags.ImportTextFromImage).assertCountEquals(0)
    }

    /** The Document tab's Picture menu offers the same command: the chosen file's text, not the picture, on the page. */
    @Test
    fun thePictureMenuReadsAnImageFilesTextOntoTheOpenPage() = runDesktopComposeUiTest(width = 2000, height = 1000) {
        val pictures = Pictures(photo)
        var observed = WorkspaceState.demo()
        setWorkspace(pictures, initial = WorkspaceState.demo().copy(activeTab = RibbonTab.Document)) { observed = it }
        val before = written(WorkspaceState.demo())

        onNodeWithTag(DocumentRibbonTags.Picture).assertIsEnabled().performClick()
        onNodeWithTag(DocumentRibbonTags.PictureDevice).assertIsDisplayed()
        onNodeWithTag(DocumentRibbonTags.PictureTextFromImage).assertIsEnabled().performClick()

        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PictureConversionTags.Bar).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, pictures.choices)
        assertSame(photo, readBytes.single())
        // While it reads, a second image waits, here as in the File tab's menu.
        onNodeWithTag(DocumentRibbonTags.Picture).performClick()
        onNodeWithTag(DocumentRibbonTags.PictureTextFromImage).assertIsNotEnabled()
        onNodeWithTag(DocumentRibbonTags.PictureDevice).assertIsEnabled()

        reading.complete(Unit)
        waitUntil(timeoutMillis = 10_000) { written(observed) == before + listOf("Week nine", "Read from the photo") }
        assertEquals(0, pictures.imports, "the file itself is not stored")
    }

    @Test
    fun withoutAReaderThePictureMenuHasNoTextFromImage() = runDesktopComposeUiTest(width = 2000, height = 1000) {
        setWorkspace(Pictures(photo), initial = WorkspaceState.demo().copy(activeTab = RibbonTab.Document), reader = null)

        onNodeWithTag(DocumentRibbonTags.Picture).performClick()
        onNodeWithTag(DocumentRibbonTags.PictureDevice).assertIsDisplayed()
        onAllNodesWithTag(DocumentRibbonTags.PictureTextFromImage).assertCountEquals(0)
    }

    /** The chooser's answer ([chosen], or a cancel), how often it was opened, and what was stored. */
    private class Pictures(private val chosen: ByteArray?) : PictureLibrary {
        var choices = 0
        var imports = 0
        override suspend fun choose(): ImportedPicture? = null
        override suspend fun chooseOriginal(): ByteArray? {
            choices++
            return chosen
        }
        override suspend fun import(bytes: ByteArray): ImportedPicture? {
            imports++
            return null
        }
        override suspend fun bytes(attachmentId: String): ByteArray? = null
    }

    /** A workspace that can bring in notebooks, and no documents. */
    private class NotebookActions : FileActions {
        override fun openPane(pane: FilePane) = Unit
        override fun closePane() = Unit
        override fun selectRevision(id: String) = Unit
        override fun restoreRevision() = Unit
        override fun restoreDeletedItem(item: DeletedItem) = Unit
        override fun reopenNotebook(id: String) = Unit
        override fun closeNotebook() = Unit
        override fun deleteNotebook() = Unit
        override fun exportNotebook() = Unit
        override fun importNotebook() = Unit
        override fun dismissTransfer() = Unit
    }

    private class Models : AiModels {
        override val state: StateFlow<AiModelsState> =
            MutableStateFlow(AiModelsState(pictureLayout = AiModelInstallState.Installed))
        override fun download(engine: FormulaEngine) = Unit
        override fun delete(engine: FormulaEngine) = Unit
        override fun selectFormulaEngine(engine: FormulaEngine) = Unit
        override fun downloadPictureLayout() = Unit
    }
}
