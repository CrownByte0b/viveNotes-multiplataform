package com.vivenotes.ui.ribbon.draw

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.vivenotes.ui.shell.WorkspaceScreen
import com.vivenotes.ui.shell.WorkspaceTestTags
import com.vivenotes.ui.theme.ViveNotesTheme
import com.vivenotes.workspace.InkTool
import com.vivenotes.workspace.PageContent
import com.vivenotes.workspace.RibbonTab
import com.vivenotes.workspace.WorkspaceState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * Issue #34: the Draw tab's tools from the keyboard, or a tablet's express keys sending the same
 * keys. From a fresh launch with nothing clicked, as a person starts, and the ribbon lights what the
 * keys picked up.
 */
@OptIn(ExperimentalTestApi::class)
class DrawShortcutKeysTest {

    @Test
    fun eachDrawToolAnswersItsKeyFromAFreshLaunch() = runDesktopComposeUiTest(width = 1400, height = 900) {
        var observed = WorkspaceState.demo()
        setWorkspace { observed = it }
        runOnIdle { assertEquals(RibbonTab.Document, observed.activeTab) }

        press(Key.E)
        runOnIdle { assertEquals(RibbonTab.Draw, observed.activeTab, "E did not bring the Draw tab forward") }
        assertOnly(DrawRibbonTags.EraserTool)
        press(Key.Two)
        assertOnly(DrawRibbonTags.pen(1))
        // Pen / eraser: to the eraser and back to the pen last in hand, Pen 2.
        press(Key.X)
        assertOnly(DrawRibbonTags.EraserTool)
        press(Key.X)
        assertOnly(DrawRibbonTags.pen(1))
        // Next pen walks the pens and wraps.
        press(Key.C)
        assertOnly(DrawRibbonTags.pen(2))
        press(Key.C)
        assertOnly(DrawRibbonTags.pen(0))
        press(Key.NumPad3)
        assertOnly(DrawRibbonTags.pen(2))
        press(Key.One)
        assertOnly(DrawRibbonTags.pen(0))
        press(Key.H)
        assertOnly(DrawRibbonTags.HighlighterTool)
        press(Key.K)
        assertOnly(DrawRibbonTags.LaserTool)
        press(Key.L)
        assertOnly(DrawRibbonTags.ObjectLasso)
        press(Key.L)
        assertOnly(DrawRibbonTags.ObjectLasso)
        press(Key.V)
        assertOnly(InsertSpaceTag)
        press(Key.S)
        assertOnly(ShapeMenuTags.ShapeTool)
        press(Key.G)
        assertOnly(TableTags.Tool)

        // The Ruler shows and hides over the tool in hand.
        press(Key.R)
        onNodeWithTag(DrawRibbonTags.RulerTool).assertIsSelected()
        onNodeWithTag(TableTags.Tool).assertIsSelected()
        press(Key.R)
        onNodeWithTag(DrawRibbonTags.RulerTool).assertIsNotSelected()
        runOnIdle { assertFalse(observed.rulerVisible) }

        press(Key.Escape)
        runOnIdle {
            assertNull(observed.inkTool)
            assertNull(observed.drawPlacement)
        }
        Tools.forEach { onNodeWithTag(it).assertIsNotSelected() }
    }

    /**
     * Where a letter would be typed — a text box, the page title — it is the letter and the tool
     * stays as it was. Once the keyboard has left the field, the key picks the tool up again.
     */
    @Test
    fun inATextFieldTheKeysAreLetters() = runDesktopComposeUiTest(width = 1400, height = 900) {
        var observed = WorkspaceState.demo()
        setWorkspace { observed = it }

        onNodeWithTag(WorkspaceTestTags.BodyEditor).performClick()
        onNodeWithTag(WorkspaceTestTags.BodyEditor).assertIsFocused()
        listOf(Key.E, Key.X, Key.One, Key.L).forEach { press(it) }
        runOnIdle {
            assertNull(observed.inkTool, "a letter in a text box picked up a tool")
            assertFalse(observed.objectLassoArmed)
            assertEquals(RibbonTab.Document, observed.activeTab)
        }
        press(Key.Escape)
        press(Key.E)
        runOnIdle { assertEquals(InkTool.Eraser, observed.inkTool, "E after Esc left the text box did nothing") }
        // With a tool in hand the title takes no click: put it down first.
        press(Key.Escape)

        onNodeWithTag(WorkspaceTestTags.TitleEditor).performClick()
        onNodeWithTag(WorkspaceTestTags.TitleEditor).assertIsFocused()
        press(Key.H)
        runOnIdle { assertNull(observed.inkTool, "H in the page title picked up the highlighter") }

        onNodeWithTag(WorkspaceTestTags.PageCanvas).performMouseInput { click(Offset(700f, 600f)) }
        press(Key.H)
        runOnIdle { assertEquals(InkTool.Highlighter, observed.inkTool, "H on the page after the title did nothing") }
    }

    /** Where the Draw tab's buttons are off, its keys do nothing either, and the tab stays put. */
    @Test
    fun aPageThatCannotTakeInkIgnoresTheKeys() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val demo = WorkspaceState.demo()
        val unreadable = demo.updatePage(demo.selectedPageId) { it.copy(content = PageContent.Unreadable) }
        var observed = unreadable
        setWorkspace(unreadable) { observed = it }
        listOf(Key.E, Key.X, Key.One, Key.L, Key.R).forEach { press(it) }
        runOnIdle {
            assertNull(observed.inkTool)
            assertFalse(observed.objectLassoArmed)
            assertFalse(observed.rulerVisible)
            assertEquals(RibbonTab.Document, observed.activeTab)
        }
    }

    /** [tag] lit, and every other tool in the Draw ribbon not. */
    private fun ComposeUiTest.assertOnly(tag: String) {
        onNodeWithTag(tag).assertIsSelected()
        Tools.filter { it != tag }.forEach { onNodeWithTag(it).assertIsNotSelected() }
    }

    private fun ComposeUiTest.press(key: Key) = onRoot().performKeyInput { keyDown(key); keyUp(key) }

    private fun ComposeUiTest.setWorkspace(
        initial: WorkspaceState = WorkspaceState.demo(),
        onStateChange: (WorkspaceState) -> Unit = {},
    ) {
        setContent {
            var state by remember { mutableStateOf(initial) }
            ViveNotesTheme(darkTheme = true) {
                WorkspaceScreen(state = state, onStateChange = { state = it(state); onStateChange(state) })
            }
        }
    }

    private companion object {
        const val InsertSpaceTag = "draw-insert-space"
        val Tools = listOf(DrawRibbonTags.pen(0), DrawRibbonTags.pen(1), DrawRibbonTags.pen(2),
            DrawRibbonTags.HighlighterTool, DrawRibbonTags.LaserTool, DrawRibbonTags.EraserTool,
            DrawRibbonTags.ObjectLasso, InsertSpaceTag, ShapeMenuTags.ShapeTool, TableTags.Tool)
    }
}
