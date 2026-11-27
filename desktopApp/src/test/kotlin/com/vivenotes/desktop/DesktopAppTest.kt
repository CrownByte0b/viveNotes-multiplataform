package com.vivenotes.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.vivenotes.ai.AiModelStore
import com.vivenotes.data.NotesLibrary
import com.vivenotes.diagnostics.DebugLog
import com.vivenotes.model.Outline
import com.vivenotes.ui.shell.WorkspaceTestTags
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Color
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertNotNull

/** The app as both window hosts compose it, over real notes in a scratch directory. */
@OptIn(ExperimentalTestApi::class)
class DesktopAppTest {
    private val directory = Files.createTempDirectory("vive-desktop-app-").toFile()

    @AfterTest
    fun deleteDirectory() {
        directory.deleteRecursively()
    }

    /**
     * Native Wayland's host composed the app by hand and left out Convert to text's reader, so its
     * picture toolkit offered no conversion while the standard window's did (2026-11-27).
     */
    @Test
    fun aSelectedPictureOffersConvertToTextWhenTheNotesHaveRecognitionModels() =
        runDesktopComposeUiTest(width = 1400, height = 900) {
            val notes = showNotes(AiModelStore(File(directory, AiModelStore.DIRECTORY)))
            selectNewPicture(notes)

            onNodeWithContentDescription(CONVERT).assertIsDisplayed()
            close(notes)
        }

    @Test
    fun withoutRecognitionModelsAPictureOffersNoConversion() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val notes = showNotes(models = null)
        selectNewPicture(notes)

        onNodeWithContentDescription(BACKGROUND).assertIsDisplayed()
        onAllNodesWithContentDescription(CONVERT).assertCountEquals(0)
        close(notes)
    }

    /** The notes on the composition's thread, as a window's UI thread holds them, once a page is open. */
    private fun ComposeUiTest.showNotes(models: AiModelStore?): DesktopNotes {
        val library = NotesLibrary.open(directory)
        lateinit var notes: DesktopNotes
        setContent {
            val scope = rememberCoroutineScope()
            notes = remember { DesktopNotes(library, scope, aiModels = models) }
            LaunchedEffect(notes) { notes.start() }
            DesktopApp(notes, window = null, log = DebugLog(), developmentBuild = false, updates = null,
                onDarkThemeChange = {})
        }
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag(WorkspaceTestTags.BodyEditor).fetchSemanticsNodes().isNotEmpty()
        }
        return notes
    }

    /** A picture stored as a chosen one is, placed on the open page and clicked. */
    private fun ComposeUiTest.selectNewPicture(notes: DesktopNotes) {
        val picture = assertNotNull(runBlocking { notes.pictures(null).import(png(400, 300)) })
        runOnIdle { notes.session.update { it.insertPicture(it.selectedPage!!.id, picture, 0f, 0f) } }
        val id = runOnIdle {
            notes.session.state.value!!.selectedPage!!.document.outlines.filterIsInstance<Outline.Image>().single().id
        }
        onNodeWithTag(WorkspaceTestTags.primeObject(id)).performClick()
    }

    private fun ComposeUiTest.close(notes: DesktopNotes) {
        var closed = false
        runOnIdle { notes.close { closed = true } }
        waitUntil(timeoutMillis = 10_000) { closed }
    }

    private fun png(width: Int, height: Int): ByteArray = Surface.makeRasterN32Premul(width, height).use { surface ->
        surface.canvas.clear(Color.WHITE)
        surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)!!.bytes
    }

    private companion object {
        const val CONVERT = "Convert to text"
        const val BACKGROUND = "Change background color"
    }
}
