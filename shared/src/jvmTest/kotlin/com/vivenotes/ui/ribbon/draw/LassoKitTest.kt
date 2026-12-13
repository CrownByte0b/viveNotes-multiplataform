package com.vivenotes.ui.ribbon.draw

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.vivenotes.data.LassoSettings
import com.vivenotes.ui.theme.ViveNotesTheme
import com.vivenotes.workspace.InkSettings
import com.vivenotes.workspace.WorkspaceState
import kotlin.test.*

/** Android 77b1894's DrawTab lasso tests, for the desktop's Lasso split button and its kit. */
@OptIn(ExperimentalTestApi::class)
class LassoKitTest {
    private val kinds = listOf(LassoKitTags.Ink, LassoKitTags.Shapes, LassoKitTags.Text, LassoKitTags.Tables, LassoKitTags.Objects)

    private fun ComposeUiTest.ribbon(initial: WorkspaceState, saved: MutableList<InkSettings> = mutableListOf()) =
        mutableStateOf(initial).also { state ->
            setContent {
                ViveNotesTheme(darkTheme = true) {
                    DrawRibbon(state.value, { state.value = it(state.value) }, onInkSettingsChange = { saved += it })
                }
            }
        }

    /** Android's long press is the desktop's chevron: it picks the lasso up and opens its switches, all on. */
    @Test
    fun theChevronOpensTheFiltersAndPicksTheLassoUp() = runDesktopComposeUiTest(width = 1200, height = 800) {
        val state = ribbon(WorkspaceState.demo())
        onNodeWithTag(DrawRibbonTags.LassoKit).performClick()
        runOnIdle { assertTrue(state.value.objectLassoArmed) }
        kinds.forEach { onNodeWithTag(it).assertIsDisplayed().assertIsOn() }
        onNodeWithText("Objects: Formulas, images, graphs, and more").assertIsDisplayed()
    }

    @Test
    fun clickingTheLassoInHandOpensItsFilters() = runDesktopComposeUiTest(width = 1200, height = 800) {
        val state = ribbon(WorkspaceState.demo().toggleObjectLasso())
        onNodeWithTag(DrawRibbonTags.ObjectLasso).performClick()
        onNodeWithTag(LassoKitTags.Objects).assertIsDisplayed().assertIsOn()
        runOnIdle { assertTrue(state.value.objectLassoArmed) }
    }

    @Test
    fun theSwitchesKeepTheirOwnValuesLeaveTheMenuOpenAndAreSaved() = runDesktopComposeUiTest(width = 1200, height = 800) {
        val saved = mutableListOf<InkSettings>()
        val state = ribbon(WorkspaceState.demo().toggleObjectLasso(), saved)
        onNodeWithTag(DrawRibbonTags.ObjectLasso).performClick()

        onNodeWithTag(LassoKitTags.Objects).performClick().assertIsOff()
        runOnIdle { assertEquals(LassoSettings(objects = false), state.value.inkSettings.lasso) }
        onNodeWithTag(LassoKitTags.Ink).assertIsOn().performClick().assertIsOff()
        runOnIdle { assertEquals(LassoSettings(ink = false, objects = false), state.value.inkSettings.lasso) }
        onNodeWithTag(LassoKitTags.Shapes).assertIsOn().performClick().assertIsOff()
        onNodeWithTag(LassoKitTags.Text).assertIsOn().performClick().assertIsOff()
        onNodeWithTag(LassoKitTags.Tables).assertIsOn().performClick().assertIsOff()
        runOnIdle { assertEquals(LassoSettings(false, false, false, false, false), state.value.inkSettings.lasso) }
        onNodeWithTag(LassoKitTags.Objects).performClick().assertIsOn()
        runOnIdle {
            assertEquals(LassoSettings(false, false, false, false, true), state.value.inkSettings.lasso)
            assertEquals(state.value.inkSettings.lasso, saved.last().lasso)
            assertEquals(6, saved.size)
            // The rest of the Draw tab's settings went along unchanged.
            assertEquals(WorkspaceState.demo().inkSettings.copy(lasso = saved.last().lasso).normalized(), saved.last())
        }
    }
}
