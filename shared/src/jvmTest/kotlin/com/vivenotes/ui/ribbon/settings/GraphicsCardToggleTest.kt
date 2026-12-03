package com.vivenotes.ui.ribbon.settings

import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.vivenotes.ai.AiModelInstallState
import com.vivenotes.ai.AiModels
import com.vivenotes.ai.AiModelsState
import com.vivenotes.ai.FormulaEngine
import com.vivenotes.ui.theme.ViveNotesTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Settings' graphics card switch, from a launch without the runtime: on downloads it and shows on
 * while it downloads, off and on again only flip the choice, and the switch is absent where no
 * runtime is offered.
 */
@OptIn(ExperimentalTestApi::class)
class GraphicsCardToggleTest {
    /** The store's switch rules in small: on fetches a missing runtime, off keeps it. */
    private class Models(override val gpuRuntimeBytes: Long = 7_244_584) : AiModels {
        override val state = MutableStateFlow(
            AiModelsState(handwritingText = AiModelInstallState.Installed, gpuRuntime = AiModelInstallState.NotInstalled),
        )
        val switched = mutableListOf<Boolean>()
        var downloads = 0
        override fun useGraphicsCard(enabled: Boolean) {
            switched += enabled
            state.update { it.copy(graphicsCardEnabled = enabled) }
            if (enabled && state.value.gpuRuntime == AiModelInstallState.NotInstalled) downloadGpuRuntime()
        }
        override fun downloadGpuRuntime() {
            downloads++
            state.update { it.copy(gpuRuntime = AiModelInstallState.Downloading(0, gpuRuntimeBytes)) }
        }
        override fun download(engine: FormulaEngine) = Unit
        override fun delete(engine: FormulaEngine) = Unit
        override fun selectFormulaEngine(engine: FormulaEngine) = Unit
    }

    @Test
    fun theSwitchDownloadsTheRuntimeThenTurnsTheCardOffAndOn() = runDesktopComposeUiTest(width = 1100, height = 200) {
        val models = Models()
        setContent {
            ViveNotesTheme {
                SettingsRibbon(onInterface = {}, hardwareOpen = false, onHardware = {}, linkPreviews = false,
                    onLinkPreviewsChange = {}, onAbout = {}, modelsAvailable = true, aiModels = models)
            }
        }
        onNodeWithText("Graphics card").assertIsDisplayed()
        onNodeWithTag("settings-icon-graphics-card", useUnmergedTree = true).assertIsDisplayed()
        val toggle = onNodeWithTag(GRAPHICS_CARD_TAG).assertIsNotSelected()

        toggle.performClick().assertIsSelected()
        assertEquals(1, models.downloads)
        runOnIdle { models.state.update { it.copy(gpuRuntime = AiModelInstallState.Installed) } }
        toggle.assertIsSelected()

        toggle.performClick().assertIsNotSelected()
        toggle.performClick().assertIsSelected()
        assertEquals(listOf(true, false, true), models.switched)
        assertEquals(1, models.downloads, "the runtime is downloaded once")

        runOnIdle { models.state.update { it.copy(gpuRuntime = AiModelInstallState.Failed("offline")) } }
        toggle.assertIsNotSelected()
    }

    @Test
    fun theSwitchShowsOnlyWhereThereIsARuntimeToOffer() = runDesktopComposeUiTest(width = 1100, height = 200) {
        val offered = MutableStateFlow<AiModels?>(Models(gpuRuntimeBytes = 0))
        setContent {
            val models = offered.collectAsState().value
            ViveNotesTheme {
                SettingsRibbon(onInterface = {}, hardwareOpen = false, onHardware = {}, linkPreviews = false,
                    onLinkPreviewsChange = {}, onAbout = {}, modelsAvailable = models != null, aiModels = models)
            }
        }
        onNodeWithTag(GRAPHICS_CARD_TAG).assertDoesNotExist()
        runOnIdle { offered.value = null }
        onNodeWithTag(GRAPHICS_CARD_TAG).assertDoesNotExist()
        runOnIdle { offered.value = Models() }
        onNodeWithTag(GRAPHICS_CARD_TAG).assertIsDisplayed()
    }
}
