package com.vivenotes.ui.ribbon.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.vivenotes.ai.AiModelCatalog
import com.vivenotes.ai.AiModelInstallState
import com.vivenotes.ai.AiModelStore
import com.vivenotes.ai.AiModels
import com.vivenotes.ai.AiModelsState
import com.vivenotes.ai.ArtifactDownloader
import com.vivenotes.ai.BundledModelFiles
import com.vivenotes.ai.InMemoryAiModelPreferences
import com.vivenotes.diagnostics.DebugLog
import com.vivenotes.ai.FormulaEngine
import com.vivenotes.ai.GraphicsDevice
import com.vivenotes.ai.HardwareReport
import com.vivenotes.ai.ProcessorInfo
import com.vivenotes.ui.theme.LocalDesktopColors
import androidx.compose.material3.MaterialTheme
import com.vivenotes.ui.components.assertIsDeterminateWavyBar
import com.vivenotes.ui.components.assertIsIndeterminateWavyBar
import com.vivenotes.ui.components.assertIsIndeterminateWavyRing
import androidx.compose.ui.unit.dp
import com.vivenotes.ui.components.ToolPaneTags
import com.vivenotes.ui.shell.WorkspaceScreen
import com.vivenotes.ui.theme.ViveNotesTheme
import com.vivenotes.workspace.RibbonTab
import com.vivenotes.workspace.WorkspaceState
import com.vivenotes.search.ContentSearchService
import com.vivenotes.search.SearchIndexCounts
import com.vivenotes.search.SearchRequest
import com.vivenotes.search.SearchResults
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Settings → Models: Android's Integrated pane, docked like Hardware. Each formula model offers
 * what its install state allows; the automatically installed math engine has no management UI.
 */
@OptIn(ExperimentalTestApi::class)
class ModelsPaneTest {
    @get:Rule val temporary = TemporaryFolder()
    private val models = FakeModels()

    @Test
    fun modelsIsUnavailableWithoutRecognitionModels() = runDesktopComposeUiTest(width = 1600, height = 900) {
        setWorkspace(models = null)

        onNodeWithTag(ModelsTags.Open).assertIsNotEnabled()
    }

    @Test
    fun modelsDocksItsPaneAndUnderlinesWhileOpen() = runDesktopComposeUiTest(width = 1600, height = 900) {
        setWorkspace()

        onNodeWithTag(ModelsTags.Open).assertIsEnabled().assertIsNotSelected().performClick()

        onNodeWithTag(ModelsTags.Open).assertIsSelected()
        onNodeWithTag(ToolPaneTags.Pane).assertExists()
        FormulaEngine.entries.forEach { onNodeWithTag(ModelsTags.formula(it)).assertExists() }
        onNodeWithTag(ModelsTags.TextModel).assertExists()
        val tab = onNodeWithTag(ModelsTags.Open).captureToImage().toPixelMap()
        val underline = tab[tab.width / 2, tab.height - 2]
        assertTrue(abs(underline.red - 0f) < 0.03f && abs(underline.blue - 1f) < 0.03f, "underline painted $underline")

        onNodeWithTag(ToolPaneTags.Close).performClick()
        onNodeWithTag(ToolPaneTags.Pane).assertDoesNotExist()
        onNodeWithTag(ModelsTags.Open).assertIsNotSelected()
    }

    @Test
    fun modelsPaneDoesNotExposeMathEngineManagement() = runDesktopComposeUiTest(width = 1600, height = 900) {
        setWorkspace()
        openModels()

        onNodeWithText("Math engine").assertDoesNotExist()
        onNodeWithText("SymPy", substring = true).assertDoesNotExist()
        onNodeWithText("Install").assertDoesNotExist()
        onNodeWithText("Remove").assertDoesNotExist()
        FormulaEngine.entries.forEach { onNodeWithTag(ModelsTags.formula(it)).assertExists() }
        onNodeWithTag(ModelsTags.TextModel).assertExists()
    }

    @Test
    fun aModelNotInstalledOffersItsDownloadWithItsSize() = runDesktopComposeUiTest(width = 1600, height = 900) {
        setWorkspace()
        openModels()

        onNodeWithTag(ModelsTags.formula(FormulaEngine.UniMerNetSmall))
            .assertTextContains("UniMERNet Small")
            .assertTextContains("Best on algebra · 209 MB")
        onNodeWithTag(ModelsTags.formula(FormulaEngine.UniMerNetTiny))
            .assertTextContains("UniMERNet-T")
            .assertTextContains("Smaller download · 113 MB")
        onNodeWithTag(ModelsTags.formula(FormulaEngine.FormulaNetS))
            .assertTextContains("PP-FormulaNet-S")
            .assertTextContains("Reads matrices · 234 MB")
        onNodeWithTag(ModelsTags.download(FormulaEngine.FormulaNetS)).performClick()

        assertEquals(listOf(FormulaEngine.FormulaNetS), models.downloads)
    }

    /** Base is the fourth row of Math, after the models that read the handwriting corpus better. */
    @Test
    fun baseIsListedLastAndOffersDownloadUseAndDelete() = runDesktopComposeUiTest(width = 1600, height = 900) {
        val base = FormulaEngine.UniMerNetBase
        setWorkspace()
        openModels()

        onNodeWithTag(ModelsTags.formula(base))
            .assertTextContains("UniMERNet Base")
            .assertTextContains("Largest model · 332 MB")
        val tops = FormulaEngine.entries.map { onNodeWithTag(ModelsTags.formula(it)).fetchSemanticsNode().boundsInRoot.top }
        assertEquals(tops.sorted(), tops)
        assertEquals(base, FormulaEngine.entries.last())
        onNodeWithTag(ModelsTags.download(base)).performScrollTo().performClick()
        assertEquals(listOf(base), models.downloads)

        models.state.value = models.state.value.withFormula(base, AiModelInstallState.Installed)
            .withFormula(FormulaEngine.UniMerNetSmall, AiModelInstallState.Installed)
            .copy(formulaEngine = FormulaEngine.UniMerNetSmall)
        onNodeWithTag(ModelsTags.use(base)).performScrollTo().assertIsNotSelected().performClick()
        assertEquals(listOf(base), models.selections)
        models.state.value = models.state.value.copy(formulaEngine = base)
        onNodeWithTag(ModelsTags.use(base)).assertIsSelected().assertTextContains("In use")
        onNodeWithTag(ModelsTags.use(FormulaEngine.UniMerNetSmall)).assertIsNotSelected()
        onNodeWithTag(ModelsTags.delete(base)).performScrollTo().performClick()
        assertEquals(listOf(base), models.deletes)
    }

    @Test
    fun smallOffersDownloadProgressRetryUseAndDelete() = runDesktopComposeUiTest(width = 1600, height = 900) {
        val small = FormulaEngine.UniMerNetSmall
        setWorkspace()
        openModels()
        onNodeWithTag(ModelsTags.download(small)).performClick()
        assertEquals(listOf(small), models.downloads)

        models.state.value = models.state.value.withFormula(small,
            AiModelInstallState.Downloading(104_517_967, 209_035_935))
        onNodeWithTag(ModelsTags.progress(small)).assertTextContains("Downloading 50%")
        onNodeWithTag(ModelsTags.download(small)).assertDoesNotExist()
        models.state.value = models.state.value.withFormula(small, AiModelInstallState.Verifying)
        onNodeWithTag(ModelsTags.progress(small)).assertTextContains("Verifying…")
        models.state.value = models.state.value.withFormula(small, AiModelInstallState.Failed("Download interrupted"))
        onNodeWithTag(ModelsTags.formula(small)).assertTextContains("Download interrupted")
        onNodeWithTag(ModelsTags.download(small)).assertTextContains("Retry").performClick()
        assertEquals(listOf(small, small), models.downloads)

        models.state.value = models.state.value.withFormula(small, AiModelInstallState.Installed)
            .withFormula(FormulaEngine.UniMerNetTiny, AiModelInstallState.Installed)
            .copy(formulaEngine = FormulaEngine.UniMerNetTiny)
        onNodeWithTag(ModelsTags.use(small)).assertIsNotSelected().performClick()
        assertEquals(listOf(small), models.selections)
        models.state.value = models.state.value.copy(formulaEngine = small)
        onNodeWithTag(ModelsTags.use(small)).assertIsSelected().assertTextContains("In use")
        onNodeWithTag(ModelsTags.use(FormulaEngine.UniMerNetTiny)).assertIsNotSelected()
        onNodeWithTag(ModelsTags.delete(small)).performClick()
        assertEquals(listOf(small), models.deletes)
    }

    @Test
    fun aDownloadShowsHowFarItHasGotThenItsVerification() = runDesktopComposeUiTest(width = 1600, height = 900) {
        setWorkspace()
        openModels()

        models.state.value = models.state.value.withFormula(FormulaEngine.UniMerNetTiny,
            AiModelInstallState.Downloading(downloadedBytes = 45_000_000, totalBytes = 113_330_067))
        onNodeWithTag(ModelsTags.progress(FormulaEngine.UniMerNetTiny)).assertTextContains("Downloading 40%")
        onNodeWithTag(ModelsTags.download(FormulaEngine.UniMerNetTiny)).assertDoesNotExist()

        models.state.value = models.state.value.withFormula(FormulaEngine.UniMerNetTiny, AiModelInstallState.Verifying)
        onNodeWithTag(ModelsTags.progress(FormulaEngine.UniMerNetTiny)).assertTextContains("Verifying…")
    }

    /**
     * A second Download pressed while a model downloads starts at once: both rows move, instead of
     * the second sitting at 0% until the first one's graphs are in. The real store, with every file
     * held halfway.
     */
    @Test
    fun twoModelsDownloadAtTheSameTime() = runDesktopComposeUiTest(width = 1600, height = 900) {
        val small = FormulaEngine.UniMerNetSmall
        val formulaNet = FormulaEngine.FormulaNetS
        val halfway = ArtifactDownloader { artifact, _, onBytes ->
            onBytes((artifact.bytes + 1) / 2)
            awaitCancellation()
        }
        AiModelStore(temporary.newFolder(), InMemoryAiModelPreferences(), Dispatchers.IO, BundledModelFiles.Classpath,
            DebugLog(), false, halfway).use { store ->
            waitUntil(timeoutMillis = 10_000) { store.state.value.formula(formulaNet) == AiModelInstallState.NotInstalled }
            setWorkspace(models = store)
            openModels()

            onNodeWithTag(ModelsTags.download(small)).performClick()
            onNodeWithTag(ModelsTags.download(formulaNet)).performClick()

            // Small's encoder and decoder are halfway; its tokenizer waits for one of them.
            val (encoder, decoder) = AiModelCatalog.formulaArtifacts(small)
            val smallPercent = ((encoder.bytes + 1) / 2 + (decoder.bytes + 1) / 2) * 100 / AiModelCatalog.downloadBytes(small)
            waitUntil(timeoutMillis = 5_000) {
                runCatching {
                    onNodeWithTag(ModelsTags.progress(small)).assertTextContains("Downloading $smallPercent%")
                    onNodeWithTag(ModelsTags.progress(formulaNet)).assertTextContains("Downloading 50%")
                }.isSuccess
            }
            onNodeWithTag(ModelsTags.download(small)).assertDoesNotExist()
            onNodeWithTag(ModelsTags.download(formulaNet)).assertDoesNotExist()
        }
    }

    @Test
    fun everyModelUsesExpressiveWavesForDownloadAndVerification() = runDesktopComposeUiTest(width = 1600, height = 900) {
        setWorkspace()
        openModels()
        for (engine in FormulaEngine.entries) {
            for (fraction in listOf(0f, 0.5f, 1f)) {
                models.state.value = models.state.value.withFormula(engine,
                    AiModelInstallState.Downloading((fraction * 1000).toLong(), 1000))
                onNodeWithTag(ModelsTags.progress(engine))
                    .assertTextContains("Downloading ${(fraction * 100).toInt()}%")
                onNodeWithTag(ModelsTags.progressIndicator(engine), useUnmergedTree = true)
                    .assertIsDeterminateWavyBar(fraction)
            }
            models.state.value = models.state.value.withFormula(engine, AiModelInstallState.Verifying)
            onNodeWithTag(ModelsTags.progress(engine)).assertTextContains("Verifying…")
            onNodeWithTag(ModelsTags.progressIndicator(engine), useUnmergedTree = true)
                .assertIsIndeterminateWavyBar()
        }
    }

    @Test
    fun aFailedDownloadSaysWhyAndCanBeRetried() = runDesktopComposeUiTest(width = 1600, height = 900) {
        models.state.value = models.state.value.withFormula(FormulaEngine.UniMerNetTiny,
            AiModelInstallState.Failed("Server returned HTTP 503"))
        setWorkspace()
        openModels()

        onNodeWithTag(ModelsTags.formula(FormulaEngine.UniMerNetTiny)).assertTextContains("Server returned HTTP 503")
        onNodeWithTag(ModelsTags.download(FormulaEngine.UniMerNetTiny)).assertTextContains("Retry").performClick()

        assertEquals(listOf(FormulaEngine.UniMerNetTiny), models.downloads)
    }

    /** The two installed rows are one choice: the model in use says so, the other offers Use. */
    @Test
    fun installedModelsOfferUseAndDelete() = runDesktopComposeUiTest(width = 1600, height = 900) {
        models.state.value = AiModelsState(
            handwritingText = AiModelInstallState.Installed,
            formulaLatex = AiModelInstallState.Installed,
            uniMerNet = AiModelInstallState.Installed,
            formulaEngine = FormulaEngine.UniMerNetTiny,
        )
        setWorkspace()
        openModels()

        onNodeWithTag(ModelsTags.use(FormulaEngine.UniMerNetTiny)).assertIsSelected().assertTextContains("In use")
        onNodeWithTag(ModelsTags.use(FormulaEngine.FormulaNetS)).assertIsNotSelected().assertTextContains("Use")
        // The choice made is in the accent colour, and the other is a button you can see. Material's
        // outlined button drew a hairline and a grey label here, which read as disabled.
        assertPaints(ModelsTags.use(FormulaEngine.UniMerNetTiny), Color(0xFF007FFF))
        // Tight, because the group's own background is only a shade lighter than the button's fill.
        assertPaints(ModelsTags.use(FormulaEngine.FormulaNetS), Color(0xFF333333), tolerance = 0.015f)
        assertPaints(ModelsTags.use(FormulaEngine.FormulaNetS), Color(0xFFE6E6E6))
        onNodeWithTag(ModelsTags.use(FormulaEngine.FormulaNetS))
            .performClick()
        assertEquals(listOf(FormulaEngine.FormulaNetS), models.selections)
        // Pressing the model in use again changes nothing.
        onNodeWithTag(ModelsTags.use(FormulaEngine.UniMerNetTiny)).performClick()
        assertEquals(listOf(FormulaEngine.FormulaNetS), models.selections)

        onNodeWithTag(ModelsTags.delete(FormulaEngine.UniMerNetTiny)).performClick()
        assertEquals(listOf(FormulaEngine.UniMerNetTiny), models.deletes)
    }

    @Test
    fun theBundledOcrSaysWhatItIs() = runDesktopComposeUiTest(width = 1600, height = 900) {
        setWorkspace()
        openModels()

        onNodeWithTag(ModelsTags.TextModel)
            .assertTextContains("PP-OCRv6 Small")
            .assertTextContains("Handwriting and pictures · 31.1 MB · built in")

        models.state.value = models.state.value.copy(handwritingText = AiModelInstallState.Failed("Bundled OCR model is unavailable"))
        onNodeWithTag(ModelsTags.TextModel).assertTextContains("Bundled OCR model is unavailable")
    }

    @Test
    fun paddleOcrVlIsOfferedWithItsSizeShowsItsDownloadAndCanBeDeleted() = runDesktopComposeUiTest(width = 1600, height = 900) {
        models.readerBytes = 1_855_000_000L
        models.state.value = models.state.value.copy(pictureReader = AiModelInstallState.NotInstalled)
        setWorkspace()
        openModels()

        onNodeWithTag(ModelsTags.PictureReader).performScrollTo()
            .assertTextContains("PaddleOCR-VL")
            .assertTextContains("Reads handwriting, tables and formulas on the graphics card · 1855 MB")
        onNodeWithTag(ModelsTags.PictureReaderDownload).performClick()
        assertEquals(1, models.readerDownloads)

        models.state.value = models.state.value.copy(pictureReader = AiModelInstallState.Downloading(927_500_000L, 1_855_000_000L))
        onNodeWithTag(ModelsTags.PictureReaderProgress).assertTextContains("50", substring = true)

        models.state.value = models.state.value.copy(pictureReader = AiModelInstallState.Installed)
        onNodeWithTag(ModelsTags.PictureReaderDelete).performScrollTo().performClick()
        assertEquals(1, models.readerDeletes)
    }

    /**
     * On integrated graphics alone PaddleOCR-VL is not downloadable: its row reads the hardware and
     * says what the model needs in place of Download. A computer with a card of its own is offered
     * it, and an installed one can be deleted without a reading.
     */
    @Test
    fun paddleOcrVlIsOnlyDownloadableWithAGraphicsCardOfItsOwn() = runDesktopComposeUiTest(width = 1600, height = 900) {
        models.readerBytes = readerBytes
        models.report = irisLaptop
        models.state.value = models.state.value.copy(pictureReader = AiModelInstallState.NotInstalled)
        setWorkspace()
        openModels()

        onNodeWithTag(ModelsTags.PictureReaderNeeds, useUnmergedTree = true).performScrollTo().assertTextContains(
            "Needs a graphics card with 6 GB of its own memory, in a computer with 8 GB of memory and 4 threads")
        onNodeWithTag(ModelsTags.PictureReaderDownload).assertDoesNotExist()
        assertEquals(1, models.readings)

        // A download that failed before, on this computer: no Retry either.
        models.state.update { it.copy(pictureReader = AiModelInstallState.Failed("offline")) }
        onNodeWithTag(ModelsTags.PictureReader).assertTextContains("offline")
        onNodeWithTag(ModelsTags.PictureReaderDownload).assertDoesNotExist()
        onNodeWithTag(ModelsTags.PictureReaderNeeds, useUnmergedTree = true).assertExists()

        // Installed after all (from before this check): it can still be deleted.
        models.state.update { it.copy(pictureReader = AiModelInstallState.Installed) }
        onNodeWithTag(ModelsTags.PictureReaderDelete).performScrollTo().performClick()
        assertEquals(1, models.readerDeletes)
        assertEquals(1, models.readings, "an installed model needs no reading")
    }

    @Test
    fun aComputerWithAGraphicsCardOfItsOwnIsOfferedPaddleOcrVl() = runDesktopComposeUiTest(width = 1600, height = 900) {
        models.readerBytes = readerBytes
        models.report = desktop
        models.state.value = models.state.value.copy(pictureReader = AiModelInstallState.NotInstalled)
        setWorkspace()
        openModels()

        onNodeWithTag(ModelsTags.PictureReaderDownload).performScrollTo().performClick()
        assertEquals(1, models.readerDownloads)
        onNodeWithTag(ModelsTags.PictureReaderNeeds, useUnmergedTree = true).assertDoesNotExist()
    }

    /** Until the reading is in, the row offers nothing, so no download starts before it is vetted. */
    @Test
    fun paddleOcrVlsDownloadWaitsForTheReading() = runDesktopComposeUiTest(width = 1600, height = 900) {
        val gate = CompletableDeferred<Unit>()
        models.readingGate = gate
        models.readerBytes = readerBytes
        models.report = desktop
        models.state.value = models.state.value.copy(pictureReader = AiModelInstallState.NotInstalled)
        setWorkspace()
        openModels()

        onNodeWithTag(ModelsTags.PictureReader).performScrollTo().assertTextContains("PaddleOCR-VL")
        onNodeWithTag(ModelsTags.PictureReaderDownload).assertDoesNotExist()
        onNodeWithTag(ModelsTags.PictureReaderNeeds, useUnmergedTree = true).assertDoesNotExist()
        gate.complete(Unit)
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(ModelsTags.PictureReaderDownload).fetchSemanticsNodes().isNotEmpty() }
    }

    /**
     * Deleting PaddleOCR-VL on integrated graphics: the row was downloadable while installed, and
     * must not offer Download until the new reading says whether the computer runs it.
     */
    @Test
    fun afterADeleteTheDownloadWaitsForANewReading() = runDesktopComposeUiTest(width = 1600, height = 900) {
        val gate = CompletableDeferred<Unit>()
        models.readingGate = gate
        models.readerBytes = readerBytes
        models.report = irisLaptop
        models.state.value = models.state.value.copy(pictureReader = AiModelInstallState.Installed)
        setWorkspace()
        openModels()
        onNodeWithTag(ModelsTags.PictureReaderDelete).performScrollTo().assertIsDisplayed()

        models.state.update { it.copy(pictureReader = AiModelInstallState.NotInstalled) }
        onNodeWithTag(ModelsTags.PictureReader).assertTextContains("PaddleOCR-VL")
        onNodeWithTag(ModelsTags.PictureReaderDelete).assertDoesNotExist()
        onNodeWithTag(ModelsTags.PictureReaderDownload).assertDoesNotExist()
        gate.complete(Unit)
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ModelsTags.PictureReaderNeeds, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ModelsTags.PictureReaderDownload).assertDoesNotExist()
        assertEquals(1, models.readings)
    }

    @Test
    fun withoutPaddleOcrVlToOfferThereIsNoRowAndNoMultimodalGroup() = runDesktopComposeUiTest(width = 1600, height = 900) {
        setWorkspace()
        openModels()

        onNodeWithTag(ModelsTags.PictureLayout).assertExists()
        onAllNodesWithTag(ModelsTags.PictureReader).assertCountEquals(0)
        onNodeWithText("Multimodal").assertDoesNotExist()
    }

    /** The layout model sits with the bundled OCR it works with, alone now that SLANet+ is gone. */
    @Test
    fun theLayoutModelIsInTheOcrGroupBelowTheBundledOcr() = runDesktopComposeUiTest(width = 1600, height = 900) {
        models.state.value = models.state.value.copy(pictureLayout = AiModelInstallState.NotInstalled)
        setWorkspace()
        openModels()

        onNodeWithTag(ModelsTags.PictureLayout).performScrollTo()
            .assertTextContains("PP-DocLayoutV3")
            .assertTextContains("Finds titles, paragraphs, formulas and tables · 131 MB")
        onNodeWithText("SLANet+", substring = true).assertDoesNotExist()
        onNodeWithText("Pictures").assertDoesNotExist()
        onNodeWithText("Text").assertDoesNotExist()
        val ocr = top { onNodeWithText("OCR") }
        val bundled = top { onNodeWithTag(ModelsTags.TextModel) }
        val layout = top { onNodeWithTag(ModelsTags.PictureLayout) }
        val math = top { onNodeWithText("Math") }
        assertTrue(math < ocr && ocr < bundled && bundled < layout, "math $math, OCR $ocr, bundled $bundled, layout $layout")

        onNodeWithTag(ModelsTags.PictureLayoutDownload).performClick()
        assertEquals(1, models.layoutDownloads)
        models.state.value = models.state.value.copy(pictureLayout = AiModelInstallState.Installed)
        onNodeWithTag(ModelsTags.PictureLayoutDelete).performScrollTo().performClick()
        assertEquals(1, models.layoutDeletes)
    }

    /** PaddleOCR-VL reads pictures whole, so it is a group of its own after OCR's. */
    @Test
    fun paddleOcrVlIsInAMultimodalGroupAfterOcr() = runDesktopComposeUiTest(width = 1600, height = 900) {
        models.readerBytes = 1_855_000_000L
        models.state.value = models.state.value.copy(pictureReader = AiModelInstallState.NotInstalled)
        setWorkspace()
        openModels()

        onNodeWithTag(ModelsTags.PictureReader).performScrollTo()
        val layout = top { onNodeWithTag(ModelsTags.PictureLayout) }
        val multimodal = top { onNodeWithText("Multimodal") }
        val reader = top { onNodeWithTag(ModelsTags.PictureReader) }
        assertTrue(layout < multimodal && multimodal < reader, "layout $layout, Multimodal $multimodal, reader $reader")
    }

    /** Search's stored readings, after the model groups: how many of each, and Clear for each kind. */
    @Test
    fun searchCountsItsStoredReadingsAndClearsEachKind() = runDesktopComposeUiTest(width = 1600, height = 900) {
        val search = FakeSearch(SearchIndexCounts(handwritingPages = 3, pictures = 1))
        setWorkspace(search = search)
        openModels()

        onNodeWithTag(ModelsTags.PictureIndex).performScrollTo()
        onNodeWithTag(ModelsTags.HandwritingIndex).assertTextContains("Handwriting").assertTextContains("3 pages read")
        onNodeWithTag(ModelsTags.PictureIndex).assertTextContains("Text in pictures").assertTextContains("1 picture read")
        val layout = top { onNodeWithTag(ModelsTags.PictureLayout) }
        val handwriting = top { onNodeWithTag(ModelsTags.HandwritingIndex) }
        val pictures = top { onNodeWithTag(ModelsTags.PictureIndex) }
        assertTrue(layout < handwriting && handwriting < pictures, "layout $layout, handwriting $handwriting, pictures $pictures")
        assertClearBesideTitle(ModelsTags.HandwritingIndex, ModelsTags.HandwritingIndexClear)
        assertClearBesideTitle(ModelsTags.PictureIndex, ModelsTags.PictureIndexClear)

        onNodeWithTag(ModelsTags.HandwritingIndexClear).assertIsEnabled().performClick()
        waitUntil(timeoutMillis = 5_000) { search.handwritingClears == 1 }
        onNodeWithTag(ModelsTags.HandwritingIndex).assertTextContains("0 pages read")
        onNodeWithTag(ModelsTags.HandwritingIndexClear).assertIsNotEnabled()
        assertEquals(0, search.pictureClears)
        onNodeWithTag(ModelsTags.PictureIndex).assertTextContains("1 picture read")

        onNodeWithTag(ModelsTags.PictureIndexClear).assertIsEnabled().performClick()
        waitUntil(timeoutMillis = 5_000) { search.pictureClears == 1 }
        onNodeWithTag(ModelsTags.PictureIndex).assertTextContains("0 pictures read")
        onNodeWithTag(ModelsTags.PictureIndexClear).assertIsNotEnabled()
        assertEquals(1, search.handwritingClears)
    }

    /** A second press while the first clear is still deleting does nothing. */
    @Test
    fun clearIsUnavailableWhileClearingAndWithNothingStored() = runDesktopComposeUiTest(width = 1600, height = 900) {
        val search = FakeSearch(SearchIndexCounts(handwritingPages = 0, pictures = 2))
        val gate = CompletableDeferred<Unit>()
        search.gate = gate
        setWorkspace(search = search)
        openModels()

        onNodeWithTag(ModelsTags.PictureIndex).performScrollTo()
        onNodeWithTag(ModelsTags.HandwritingIndexClear).assertIsNotEnabled()
        onNodeWithTag(ModelsTags.PictureIndexClear).assertIsEnabled().performClick()
        onNodeWithTag(ModelsTags.PictureIndexClear).assertIsNotEnabled()
        onNodeWithTag(ModelsTags.PictureIndex).assertTextContains("2 pictures read")
        gate.complete(Unit)
        waitUntil(timeoutMillis = 5_000) { search.pictureClears == 1 }
        onNodeWithTag(ModelsTags.PictureIndex).assertTextContains("0 pictures read")
    }

    @Test
    fun withoutSearchThereIsNoSearchGroup() = runDesktopComposeUiTest(width = 1600, height = 900) {
        setWorkspace()
        openModels()

        onNodeWithTag(ModelsTags.HandwritingIndex).assertDoesNotExist()
        onNodeWithTag(ModelsTags.PictureIndex).assertDoesNotExist()
    }

    /** Every package checked: UniMERNet-T installed and in use, PaddleOCR-VL offered and not installed. */
    private val installedTiny = AiModelsState(
        handwritingText = AiModelInstallState.Installed,
        formulaLatex = AiModelInstallState.NotInstalled,
        uniMerNet = AiModelInstallState.Installed,
        uniMerNetSmall = AiModelInstallState.NotInstalled,
        uniMerNetBase = AiModelInstallState.NotInstalled,
        formulaEngine = FormulaEngine.UniMerNetTiny,
        pictureLayout = AiModelInstallState.NotInstalled,
        pictureReader = AiModelInstallState.NotInstalled,
    )

    private val mib = 1024L * 1024

    /** PaddleOCR-VL's Linux download: model, projector and runtime. */
    private val readerBytes = 935_769_056L + 881_770_560L + 37_325_308L

    /** This machine as its reading came out: 32 GB, a Ryzen, an RTX 4080 SUPER beside the Ryzen's iGPU. */
    private val desktop = HardwareReport(
        memoryBytes = 32_724_000_000L,
        processor = ProcessorInfo("AMD Ryzen 9 7900X 12-Core Processor", cores = 12, threads = 24),
        graphics = listOf(GraphicsDevice("AMD Raphael", 512 * mib),
            GraphicsDevice("NVIDIA GeForce RTX 4080 SUPER", 16_376 * mib, discrete = true)),
    )

    /** A laptop with integrated graphics alone: 16 GB, eight threads, Intel Iris Xe. */
    private val irisLaptop = HardwareReport(
        memoryBytes = 16_480_000_000L,
        processor = ProcessorInfo("11th Gen Intel(R) Core(TM) i7-1195G7 @ 2.90GHz", cores = 4, threads = 8),
        graphics = listOf(GraphicsDevice("Intel Iris Xe Graphics", null)),
    )

    /** A small laptop: 8 GB, two threads, integrated graphics only. */
    private val laptop = HardwareReport(
        memoryBytes = 8L * 1024 * mib,
        processor = ProcessorInfo("Intel(R) Celeron(R) N4020 CPU @ 1.10GHz", cores = 2, threads = 2),
        graphics = listOf(GraphicsDevice("Intel UHD Graphics 600", null)),
    )

    private fun ComposeUiTest.pressBest() {
        onNodeWithTag(ModelsTags.BestModel).performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(BestModelTags.Dialog).fetchSemanticsNodes().isNotEmpty() }
    }

    /**
     * Opening Models reads nothing where there is no PaddleOCR-VL download to vet: the button waits
     * only for the launch to check the packages, and the hardware is read when it is pressed.
     */
    @Test
    fun theHardwareIsReadOnlyWhenTheButtonIsPressed() = runDesktopComposeUiTest(width = 1600, height = 900) {
        models.report = desktop
        models.state.value = installedTiny.copy(uniMerNetSmall = AiModelInstallState.Verifying)
        setWorkspace()
        openModels()

        onNodeWithTag(ModelsTags.BestModel).assertIsNotEnabled().assertTextContains("Give me the best")
        val tops = listOf(top { onNodeWithTag(ModelsTags.BestModel) },
            top { onNodeWithTag(ModelsTags.formula(FormulaEngine.UniMerNetSmall)) })
        assertEquals(tops.sorted(), tops)
        models.state.value = installedTiny
        onNodeWithTag(ModelsTags.BestModel).assertIsEnabled()
        assertEquals(0, models.readings)

        pressBest()
        assertEquals(1, models.readings)
    }

    /**
     * This machine: what it has, then PaddleOCR-VL alone, on the GeForce rather than the Ryzen's
     * graphics; OK downloads it and leaves the Math model as it is.
     */
    @Test
    fun aDesktopWithAGraphicsCardIsOfferedPaddleOcrVlAlone() = runDesktopComposeUiTest(width = 1600, height = 900) {
        models.report = desktop
        models.readerBytes = readerBytes
        models.state.value = installedTiny
        setWorkspace()
        openModels()

        pressBest()

        onNodeWithText("Best for this computer", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag(BestModelTags.MemoryRow).assertTextContains("Memory").assertTextContains("30.5 GB")
        onNodeWithTag(BestModelTags.ProcessorRow).assertTextContains("AMD Ryzen 9 7900X 12-Core Processor")
            .assertTextContains("12 cores · 24 threads")
        onNodeWithTag(BestModelTags.GraphicsRow).assertTextContains("NVIDIA GeForce RTX 4080 SUPER · 16 GB")
            .assertTextContains("AMD Raphael · 512 MB")
        onNodeWithTag(BestModelTags.MathCard).assertDoesNotExist()
        onNodeWithTag(BestModelTags.PictureReaderCard)
            .assertTextContains("Multimodal")
            .assertTextContains("PaddleOCR-VL")
            .assertTextContains("1.0 B")
            .assertTextContains("Parameters")
            .assertTextContains("BF16")
            .assertTextContains("Weights")
            .assertTextContains("≈ 5.4 GB")
            .assertTextContains("Graphics memory")
            .assertTextContains("Runs on NVIDIA GeForce RTX 4080 SUPER")
            .assertTextContains("Download · 1855 MB")
        onNodeWithTag(BestModelTags.PictureReaderNote, useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag(BestModelTags.Summary, useUnmergedTree = true).assertTextContains("OK downloads 1855 MB.")
        onNodeWithTag(BestModelTags.Ok).performClick()

        assertEquals(1, models.readerDownloads)
        assertEquals(emptyList(), models.accepted, "the Math model stays as it is")
        onNodeWithTag(BestModelTags.Dialog).assertDoesNotExist()
    }

    /** Where the platform has no PaddleOCR-VL, the same desktop runs UniMERNet Base well: Base alone. */
    @Test
    fun withoutPaddleOcrVlTheDesktopIsOfferedBase() = runDesktopComposeUiTest(width = 1600, height = 900) {
        models.report = desktop
        models.state.value = installedTiny
        setWorkspace()
        openModels()

        pressBest()
        onNodeWithTag(BestModelTags.MathCard)
            .assertTextContains("Math")
            .assertTextContains("UniMERNet Base")
            .assertTextContains("Largest model · 332 MB")
            .assertTextContains("325 M")
            .assertTextContains("INT8")
            .assertTextContains("≈ 754 MB")
            .assertTextContains("Download · 332 MB")
        onNodeWithTag(BestModelTags.PictureReaderCard).assertDoesNotExist()
        onNodeWithTag(BestModelTags.PictureReaderNote, useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag(BestModelTags.Summary, useUnmergedTree = true).assertTextContains("OK downloads 332 MB.")
        onNodeWithTag(BestModelTags.Ok).performClick()

        assertEquals(listOf(FormulaEngine.UniMerNetBase), models.accepted)
    }

    /**
     * A laptop with integrated graphics alone runs Base well too, and is told what PaddleOCR-VL
     * would run well on instead of being offered it.
     */
    @Test
    fun aLaptopWithIntegratedGraphicsIsOfferedBaseAndToldWhatPaddleOcrVlNeeds() = runDesktopComposeUiTest(width = 1600, height = 900) {
        models.report = irisLaptop
        models.readerBytes = readerBytes
        models.state.value = installedTiny
        setWorkspace()
        openModels()

        pressBest()
        onNodeWithTag(BestModelTags.MathCard).assertTextContains("UniMERNet Base")
        onNodeWithTag(BestModelTags.PictureReaderCard).assertDoesNotExist()
        onNodeWithTag(BestModelTags.PictureReaderNote, useUnmergedTree = true).assertTextContains(
            "PaddleOCR-VL is not recommended: it runs well on a graphics card with 8 GB of its own memory, " +
                "in a computer with 16 GB of memory and 8 threads.")
    }

    /** A small laptop: UniMERNet-T, and a line on why not PaddleOCR-VL. Cancel changes nothing. */
    @Test
    fun aSmallLaptopIsOfferedTinyAndCancelChangesNothing() = runDesktopComposeUiTest(width = 1600, height = 900) {
        models.report = laptop
        models.readerBytes = readerBytes
        models.state.value = installedTiny.copy(uniMerNet = AiModelInstallState.NotInstalled)
        setWorkspace()
        openModels()

        pressBest()
        onNodeWithTag(BestModelTags.ProcessorRow).assertTextContains("2 cores · 2 threads")
        onNodeWithTag(BestModelTags.GraphicsRow).assertTextContains("Intel UHD Graphics 600")
        onNodeWithTag(BestModelTags.MathCard)
            .assertTextContains("UniMERNet-T")
            .assertTextContains("Smaller download · 113 MB")
            .assertTextContains("107 M")
            .assertTextContains("≈ 270 MB")
        onNodeWithTag(BestModelTags.PictureReaderCard).assertDoesNotExist()
        onNodeWithTag(BestModelTags.PictureReaderNote, useUnmergedTree = true)
            .assertTextContains("PaddleOCR-VL is not recommended: it runs well on a graphics card with 8 GB of its own memory, " +
                "in a computer with 16 GB of memory and 8 threads.")
        onNodeWithTag(BestModelTags.Summary, useUnmergedTree = true).assertTextContains("OK downloads 113 MB.")
        onNodeWithTag(BestModelTags.Cancel).performClick()

        assertEquals(emptyList(), models.accepted)
        assertEquals(0, models.readerDownloads)
        onNodeWithTag(BestModelTags.Dialog).assertDoesNotExist()
    }

    /** With the recommended model already in use there is nothing to accept, only OK, which has the keyboard. */
    @Test
    fun theRecommendedModelInUseNeedsOnlyOk() = runDesktopComposeUiTest(width = 1600, height = 900) {
        models.report = desktop
        models.readerBytes = readerBytes
        models.state.value = installedTiny.copy(pictureReader = AiModelInstallState.Installed)
        setWorkspace()
        openModels()

        pressBest()
        onNodeWithTag(BestModelTags.PictureReaderCard).assertTextContains("In use")
        onNodeWithTag(BestModelTags.MathCard).assertDoesNotExist()
        onNodeWithTag(BestModelTags.Summary, useUnmergedTree = true).assertTextContains("The recommended model is already in use.")
        onNodeWithTag(BestModelTags.Cancel).assertDoesNotExist()
        onNodeWithTag(BestModelTags.Ok).assertIsFocused().performClick()

        assertEquals(emptyList(), models.accepted)
        assertEquals(0, models.readerDownloads)
        onNodeWithTag(BestModelTags.Dialog).assertDoesNotExist()
    }

    /**
     * The best Math model installed but not in use, on a platform without PaddleOCR-VL: OK only
     * switches, and nothing is said about a model the platform does not have.
     */
    @Test
    fun anInstalledModelIsSwitchedToWithoutADownload() = runDesktopComposeUiTest(width = 1600, height = 900) {
        models.report = desktop
        models.state.value = installedTiny.copy(uniMerNetBase = AiModelInstallState.Installed)
        setWorkspace()
        openModels()

        pressBest()
        onNodeWithTag(BestModelTags.MathCard).assertTextContains("UniMERNet Base").assertTextContains("Installed")
        onNodeWithTag(BestModelTags.PictureReaderCard).assertDoesNotExist()
        onNodeWithTag(BestModelTags.PictureReaderNote, useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag(BestModelTags.Summary, useUnmergedTree = true).assertTextContains("OK switches Math to UniMERNet Base.")
        onNodeWithTag(BestModelTags.Ok).performClick()

        assertEquals(listOf(FormulaEngine.UniMerNetBase), models.accepted)
        assertEquals(0, models.readerDownloads)
    }

    /** The WebGPU runtime's Linux download, which the graphics card switch fetches. */
    private val gpuBytes = 7_244_584L

    /**
     * The graphics card switch sits under the hardware list, above the recommendations, and no longer
     * in the Settings ribbon. From a launch without the runtime, on downloads it and shows on while
     * it downloads; off and on again only flip the choice; a failed download shows off and on
     * retries it. A press takes effect at once: OK and Cancel neither need nor undo it.
     */
    @Test
    fun theGraphicsCardSwitchSitsUnderTheHardwareAndFetchesItsRuntimeOnce() = runDesktopComposeUiTest(width = 1600, height = 900) {
        models.report = desktop
        models.readerBytes = readerBytes
        models.gpuBytes = gpuBytes
        models.state.value = installedTiny.copy(gpuRuntime = AiModelInstallState.NotInstalled)
        setWorkspace()
        onNodeWithTag("settings-graphics-card").assertDoesNotExist()
        onNodeWithText("Graphics card").assertDoesNotExist()
        openModels()
        pressBest()

        val switch = onNodeWithTag(BestModelTags.GraphicsCardSwitch).assertIsDisplayed().assertIsOff()
            .assertTextContains("Use the graphics card")
            .assertTextContains("Make models run on GPU. Turning it on downloads 7.2 MB.")
        onNodeWithTag(BestModelTags.GraphicsCardWarning, useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText("Not recommended on this system", substring = true).assertDoesNotExist()
        val hardware = onNodeWithTag(BestModelTags.Hardware, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val row = switch.fetchSemanticsNode().boundsInRoot
        val card = onNodeWithTag(BestModelTags.PictureReaderCard).fetchSemanticsNode().boundsInRoot
        assertTrue(row.top >= hardware.bottom && row.bottom <= card.top, "switch $row, hardware $hardware, card $card")
        assertEquals(hardware.left, row.left, 0.5f)
        assertEquals(hardware.right, row.right, 0.5f)

        switch.performClick().assertIsOn().assertTextContains("Downloading 0%")
        assertEquals(1, models.gpuDownloads)
        runOnIdle { models.state.update { it.copy(gpuRuntime = AiModelInstallState.Downloading(gpuBytes / 2, gpuBytes)) } }
        switch.assertIsOn().assertTextContains("Downloading 50%")
        runOnIdle { models.state.update { it.copy(gpuRuntime = AiModelInstallState.Installed) } }
        switch.assertIsOn().assertTextContains("Make models run on GPU")

        switch.performClick().assertIsOff()
        switch.performClick().assertIsOn()
        assertEquals(listOf(true, false, true), models.switched)
        assertEquals(1, models.gpuDownloads, "the runtime is downloaded once")

        runOnIdle { models.state.update { it.copy(gpuRuntime = AiModelInstallState.Failed("offline")) } }
        switch.assertIsOff().assertTextContains("Download failed")
        switch.performClick().assertIsOn()
        assertEquals(2, models.gpuDownloads, "on retries a failed download")

        onNodeWithTag(BestModelTags.Summary, useUnmergedTree = true).assertTextContains("OK downloads 1855 MB.")
        onNodeWithTag(BestModelTags.Cancel).performClick()
        onNodeWithTag(BestModelTags.Dialog).assertDoesNotExist()
        assertEquals(0, models.readerDownloads)
        assertTrue(models.state.value.graphicsCardEnabled, "Cancel keeps the switch as pressed")
    }

    /**
     * Without a graphics card of its own — integrated graphics only, or none found — the switch warns
     * that it is not recommended on this system, and still works: on fetches the runtime and turns
     * on, off turns it off, and the warning stays. The warning paints the theme's error colour in
     * both themes.
     */
    @Test
    fun withoutACardOfItsOwnTheSwitchWarnsAndStillWorks() {
        val noGraphics = irisLaptop.copy(graphics = emptyList())
        for ((report, dark) in listOf(irisLaptop to false, noGraphics to true)) runDesktopComposeUiTest(width = 1600, height = 900) {
            models.report = report
            models.gpuBytes = gpuBytes
            models.state.value = installedTiny.copy(gpuRuntime = AiModelInstallState.NotInstalled, graphicsCardEnabled = false)
            models.switched.clear()
            models.gpuDownloads = 0
            var error = Color.Unspecified
            setWorkspace(dark = dark) { error = MaterialTheme.colorScheme.error }
            openModels()
            pressBest()

            val switch = onNodeWithTag(BestModelTags.GraphicsCardSwitch).assertIsDisplayed().assertIsOff().assertIsEnabled()
                .assertTextContains("Make models run on GPU. Turning it on downloads 7.2 MB.")
                .assertTextContains("Not recommended on this system")
            onNodeWithTag(BestModelTags.GraphicsCardWarning, useUnmergedTree = true).assertIsDisplayed()
            assertPaints(BestModelTags.GraphicsCardWarning, error, unmerged = true)

            switch.performClick().assertIsOn().assertTextContains("Not recommended on this system")
            assertEquals(1, models.gpuDownloads, "on still fetches the runtime")
            switch.performClick().assertIsOff()
            assertEquals(listOf(true, false), models.switched)
        }
    }

    /** The switch shows only where the platform has a graphics card runtime to offer. */
    @Test
    fun theGraphicsCardSwitchShowsOnlyWhereThereIsARuntimeToOffer() = runDesktopComposeUiTest(width = 1600, height = 900) {
        models.report = desktop
        models.state.value = installedTiny.copy(gpuRuntime = AiModelInstallState.NotInstalled)
        setWorkspace()
        openModels()
        pressBest()

        onNodeWithTag(BestModelTags.Hardware, useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag(BestModelTags.GraphicsCardSwitch).assertDoesNotExist()
        onNodeWithText("Use the graphics card").assertDoesNotExist()
        onNodeWithText("Make models run on GPU").assertDoesNotExist()
    }

    /** The keyboard starts on Cancel, since OK downloads, and Escape closes without accepting. */
    @Test
    fun escapeClosesTheOfferFromCancel() = runDesktopComposeUiTest(width = 1600, height = 900) {
        models.report = desktop
        models.state.value = installedTiny
        setWorkspace()
        openModels()

        pressBest()
        onNodeWithTag(BestModelTags.Cancel).assertIsFocused().performKeyInput { pressKey(Key.Escape) }

        onNodeWithTag(BestModelTags.Dialog).assertDoesNotExist()
        assertEquals(emptyList(), models.accepted)
    }

    /** While a reading runs the button shows a wave and waits, so a second press cannot ask twice. */
    @Test
    fun theButtonWaitsForTheReading() = runDesktopComposeUiTest(width = 1600, height = 900) {
        val gate = CompletableDeferred<Unit>()
        models.readingGate = gate
        models.report = laptop
        models.state.value = installedTiny
        setWorkspace()
        openModels()

        onNodeWithTag(ModelsTags.BestModel).performClick()
        onNodeWithTag(ModelsTags.BestModel).assertIsNotEnabled()
        onNodeWithTag(ModelsTags.BestModelReading, useUnmergedTree = true).assertIsIndeterminateWavyRing(16.dp)
        onNodeWithTag(BestModelTags.Dialog).assertDoesNotExist()
        gate.complete(Unit)
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(BestModelTags.Dialog).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag(ModelsTags.BestModel).assertIsEnabled()
        onNodeWithTag(ModelsTags.BestModelReading, useUnmergedTree = true).assertDoesNotExist()
        assertEquals(1, models.readings)
    }

    /**
     * The hardware list and the model cards each stand apart from the dialog in both themes: light
     * paints the dialog white, so a list in the lowest container would vanish into it.
     */
    @Test
    fun theListAndCardsStandApartFromTheDialogInBothThemes() {
        for (dark in listOf(true, false)) runDesktopComposeUiTest(width = 1600, height = 900) {
            models.report = desktop
            models.readerBytes = readerBytes
            models.gpuBytes = gpuBytes
            models.state.value = installedTiny
            var list = Color.Unspecified
            var card = Color.Unspecified
            var dialog = Color.Unspecified
            setWorkspace(dark = dark) {
                list = MaterialTheme.colorScheme.surfaceContainerHighest
                card = MaterialTheme.colorScheme.primaryContainer
                dialog = LocalDesktopColors.current.dialog
            }
            openModels()
            pressBest()

            assertTrue(list != dialog && card != dialog, "dark=$dark: list $list, card $card, dialog $dialog")
            assertBackground(BestModelTags.MemoryRow, list)
            assertBackground(BestModelTags.GraphicsCardSwitch, list)
            assertBackground(BestModelTags.PictureReaderCard, card)

            onNodeWithTag(BestModelTags.Cancel).performClick()
            models.readerBytes = 0L
            pressBest()
            assertBackground(BestModelTags.MathCard, card)
        }
    }

    /** Where a node's top is in the window, for the order of the pane's groups and rows. */
    private fun ComposeUiTest.top(node: ComposeUiTest.() -> SemanticsNodeInteraction): Float =
        node().fetchSemanticsNode().boundsInRoot.top

    /**
     * A stored-reading row is one line: Clear sits at its end, level with the title and count,
     * not on a line of its own below them, so the row is no taller than a settings row.
     */
    private fun ComposeUiTest.assertClearBesideTitle(rowTag: String, clearTag: String) {
        val row = onNodeWithTag(rowTag).fetchSemanticsNode().boundsInRoot
        val clear = onNodeWithTag(clearTag).fetchSemanticsNode().boundsInRoot
        assertTrue(clear.top >= row.top && clear.bottom <= row.bottom, "Clear $clear outside row $row")
        assertTrue(abs(clear.center.y - row.center.y) <= 2f, "Clear $clear not centred in row $row")
        assertTrue(clear.right > row.center.x, "Clear $clear not at the row's end, row $row")
        assertTrue(row.height <= 60f, "row $row is taller than one line")
    }

    private fun ComposeUiTest.assertPaints(tag: String, expected: Color, tolerance: Float = 0.05f, unmerged: Boolean = false) {
        val pixels = onNodeWithTag(tag, useUnmergedTree = unmerged).captureToImage().toPixelMap()
        assertTrue((0 until pixels.width).any { x ->
            (0 until pixels.height).any { y ->
                val pixel = pixels[x, y]
                abs(pixel.red - expected.red) < tolerance && abs(pixel.green - expected.green) < tolerance &&
                    abs(pixel.blue - expected.blue) < tolerance
            }
        }, "$tag should paint $expected")
    }

    /**
     * The colour inside a node's right padding, halfway down: where only its background paints, away
     * from the text, whose anti-aliased edges hold every grey, and from the rounded corners.
     */
    private fun ComposeUiTest.assertBackground(tag: String, expected: Color, tolerance: Float = 0.02f) {
        val pixels = onNodeWithTag(tag).captureToImage().toPixelMap()
        val pixel = pixels[pixels.width - 4, pixels.height / 2]
        assertTrue(abs(pixel.red - expected.red) < tolerance && abs(pixel.green - expected.green) < tolerance &&
            abs(pixel.blue - expected.blue) < tolerance, "$tag background $pixel, expected $expected")
    }

    private fun ComposeUiTest.openModels() {
        onNodeWithTag(ModelsTags.Open).performClick()
        onNodeWithTag(ToolPaneTags.Pane).assertExists()
    }

    private fun ComposeUiTest.setWorkspace(
        models: AiModels? = this@ModelsPaneTest.models,
        search: ContentSearchService? = null,
        dark: Boolean = true,
        /** Reads the theme the workspace paints with, from inside it. */
        theme: @androidx.compose.runtime.Composable () -> Unit = {},
    ) {
        setContent {
            var state by remember { mutableStateOf(WorkspaceState.demo().copy(activeTab = RibbonTab.Settings)) }
            ViveNotesTheme(darkTheme = dark) {
                WorkspaceScreen(state = state, onStateChange = { state = it(state) },
                    aiModels = models, search = search)
                ViveNotesTheme(darkTheme = dark) { theme() }
            }
        }
    }

    private class FakeSearch(initial: SearchIndexCounts) : ContentSearchService {
        val counts = MutableStateFlow(initial)
        var gate: CompletableDeferred<Unit>? = null
        @Volatile var handwritingClears = 0
        @Volatile var pictureClears = 0
        override fun search(request: SearchRequest): Flow<SearchResults> = flowOf(SearchResults())
        override fun indexCounts(): Flow<SearchIndexCounts> = counts
        override suspend fun clearHandwriting() {
            gate?.await()
            counts.update { it.copy(handwritingPages = 0) }
            handwritingClears++
        }
        override suspend fun clearPictureText() {
            gate?.await()
            counts.update { it.copy(pictures = 0) }
            pictureClears++
        }
    }

    private class FakeModels : AiModels {
        override val state = MutableStateFlow(
            AiModelsState(
                handwritingText = AiModelInstallState.Installed,
                formulaLatex = AiModelInstallState.NotInstalled,
                uniMerNet = AiModelInstallState.NotInstalled,
                uniMerNetSmall = AiModelInstallState.NotInstalled,
                uniMerNetBase = AiModelInstallState.NotInstalled,
            ),
        )
        val downloads = mutableListOf<FormulaEngine>()
        val deletes = mutableListOf<FormulaEngine>()
        val selections = mutableListOf<FormulaEngine>()
        val accepted = mutableListOf<FormulaEngine>()
        @Volatile var readings = 0
        var readingGate: CompletableDeferred<Unit>? = null
        var report: HardwareReport? = null
        var readerBytes = 0L
        var readerDownloads = 0
        var readerDeletes = 0
        var layoutDownloads = 0
        var layoutDeletes = 0
        override val pictureReaderBytes: Long get() = readerBytes
        override fun downloadPictureLayout() { layoutDownloads++ }
        override fun deletePictureLayout() { layoutDeletes++ }
        override fun downloadPictureReader() { readerDownloads++ }
        override fun deletePictureReader() { readerDeletes++ }
        override fun download(engine: FormulaEngine) { downloads += engine }
        override fun delete(engine: FormulaEngine) { deletes += engine }
        override fun selectFormulaEngine(engine: FormulaEngine) { selections += engine }
        override suspend fun readHardware(): HardwareReport? {
            readingGate?.await()
            readings++
            return report
        }
        override fun installAndUse(engine: FormulaEngine) { accepted += engine }

        /** The store's switch rules in small: on fetches a missing or failed runtime, off keeps it. */
        var gpuBytes = 0L
        val switched = mutableListOf<Boolean>()
        var gpuDownloads = 0
        override val gpuRuntimeBytes: Long get() = gpuBytes
        override fun useGraphicsCard(enabled: Boolean) {
            switched += enabled
            state.update { it.copy(graphicsCardEnabled = enabled) }
            val runtime = state.value.gpuRuntime
            if (enabled && (runtime == AiModelInstallState.NotInstalled || runtime is AiModelInstallState.Failed)) {
                downloadGpuRuntime()
            }
        }
        override fun downloadGpuRuntime() {
            gpuDownloads++
            state.update { it.copy(gpuRuntime = AiModelInstallState.Downloading(0, gpuBytes)) }
        }
    }
}
