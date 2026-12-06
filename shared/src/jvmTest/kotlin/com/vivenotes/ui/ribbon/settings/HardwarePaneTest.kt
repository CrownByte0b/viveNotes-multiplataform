package com.vivenotes.ui.ribbon.settings

import com.vivenotes.workspace.InputSettings
import com.vivenotes.workspace.InkTool
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsOff
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import com.vivenotes.data.TextClipboard
import com.vivenotes.data.LocalTextClipboard
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.onChild
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import com.vivenotes.model.Mark
import com.vivenotes.richtext.TextSelection
import com.vivenotes.ui.components.ToolPaneTags
import com.vivenotes.ui.shell.WorkspaceScreen
import com.vivenotes.ui.shell.WorkspaceTestTags
import com.vivenotes.ui.theme.ViveNotesTheme
import com.vivenotes.workspace.KeyBindings
import com.vivenotes.workspace.KeyChord
import com.vivenotes.workspace.RibbonTab
import com.vivenotes.workspace.ShortcutAction
import com.vivenotes.workspace.ShortcutKey
import com.vivenotes.workspace.WorkspaceState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Settings → Hardware: the keyboard shortcuts it lists and rebinds, and that the workspace then
 * dispatches by those bindings, in the text box as well as on the canvas.
 */
@OptIn(ExperimentalTestApi::class)
class HardwarePaneTest {

    private var reported: KeyBindings? = null

    @Test
    fun hardwareDocksAPaneListingEveryShortcut() = runDesktopComposeUiTest(width = 1600, height = 900) {
        setWorkspace()
        onNodeWithTag(HardwareTags.Open).performClick()
        onNodeWithTag(HardwareTags.Open).assertIsSelected()
        onNodeWithTag(ToolPaneTags.Pane).assertExists()
        onNodeWithTag(HardwareTags.kind(HardwareKind.Keyboard)).assertIsSelected()
        onNodeWithTag(HardwareTags.kind(HardwareKind.Stylus)).assertIsNotSelected().assertIsEnabled()
        ShortcutAction.entries.forEach { action ->
            onNodeWithTag(HardwareTags.shortcut(action)).performScrollTo()
                .assertTextContains(action.label)
                .assertTextContains(KeyBindings.Default.primary(action)!!.label)
            onNodeWithTag(HardwareTags.reset(action)).assertDoesNotExist()
        }
        onNodeWithTag(HardwareTags.ResetAll).performScrollTo().assertIsNotEnabled()

        onNodeWithTag(HardwareTags.Open).performClick()
        onNodeWithTag(ToolPaneTags.Pane).assertDoesNotExist()
    }

    /**
     * Android's Stylus page: *Let a finger draw*, off until chosen. The choice reaches the host at
     * once, and with it on a finger writes with the pen instead of moving the page.
     */
    @Test
    fun stylusLetsAFingerDrawOnceChosen() = runDesktopComposeUiTest(width = 1600, height = 900) {
        var observed = WorkspaceState.demo().copy(activeTab = RibbonTab.Settings).toggleInkTool(InkTool.Pen)
        var saved: InputSettings? = null
        setContent {
            var state by remember { mutableStateOf(observed) }
            var input by remember { mutableStateOf(InputSettings()) }
            ViveNotesTheme(darkTheme = true) {
                WorkspaceScreen(state = state, onStateChange = { state = it(state); observed = state },
                    inputSettings = input, onInputSettingsChange = { input = it; saved = it })
            }
        }
        onNodeWithTag(HardwareTags.Open).performClick()
        onNodeWithTag(HardwareTags.kind(HardwareKind.Stylus)).performClick().assertIsSelected()
        onNodeWithTag(HardwareTags.Shortcuts).assertDoesNotExist()
        onNodeWithTag(HardwareTags.FingerDraws).assertIsOff()

        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput {
            down(Offset(300f, 500f)); repeat(6) { moveBy(Offset(15f, 0f), delayMillis = 20) }; up()
        }
        runOnIdle { assertTrue(observed.pendingInkEdits.isEmpty()) }

        onNodeWithTag(HardwareTags.FingerDraws).performClick().assertIsOn()
        runOnIdle { assertEquals(InputSettings(drawWithFinger = true), saved) }
        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput {
            down(Offset(300f, 500f)); repeat(6) { moveBy(Offset(15f, 0f), delayMillis = 20) }; up()
        }
        runOnIdle { assertEquals(1, observed.pendingInkEdits.size) }

        onNodeWithTag(HardwareTags.kind(HardwareKind.Keyboard)).performClick()
        onNodeWithTag(HardwareTags.Shortcuts).assertExists()
    }

    /** One pane at a time, as on Android: Paper Size and Hardware replace each other. */
    @Test
    fun hardwareAndPaperSizeShareTheDock() = runDesktopComposeUiTest(width = 1600, height = 900) {
        setWorkspace()
        onNodeWithTag(HardwareTags.Open).performClick()
        onNodeWithTag(WorkspaceTestTags.ribbonTab(RibbonTab.View)).performClick()
        onNodeWithTag(com.vivenotes.ui.ribbon.view.ViewRibbonTags.PaperSize).performClick()
        onNodeWithTag(HardwareTags.Shortcuts).assertDoesNotExist()
        onNodeWithTag(ToolPaneTags.field("Size")).assertExists()
    }

    @Test
    fun pressingNewKeysChangesTheShortcutAndResetRestoresIt() = runDesktopComposeUiTest(width = 1600, height = 900) {
        setWorkspace()
        openHardware()
        onNodeWithTag(HardwareTags.shortcut(ShortcutAction.Undo)).performClick()
        onNodeWithTag(ShortcutDialogTags.Capture).assertExists()
        press(listOf(Key.CtrlLeft, Key.ShiftLeft, Key.U))

        onNodeWithTag(ShortcutDialogTags.Capture).assertDoesNotExist()
        val ctrlShiftU = KeyChord(ShortcutKey.U, ctrl = true, shift = true)
        runOnIdle { assertEquals(listOf(ctrlShiftU), reported!!.chords(ShortcutAction.Undo)) }
        onNodeWithTag(HardwareTags.shortcut(ShortcutAction.Undo)).assertTextContains("Ctrl+Shift+U")
        onNodeWithTag(HardwareTags.ResetAll).assertIsEnabled()

        onNodeWithTag(HardwareTags.reset(ShortcutAction.Undo)).performClick()
        runOnIdle { assertEquals(KeyBindings.Default, reported) }
        onNodeWithTag(HardwareTags.shortcut(ShortcutAction.Undo)).assertTextContains("Ctrl+Z")
        onNodeWithTag(HardwareTags.reset(ShortcutAction.Undo)).assertDoesNotExist()
    }

    @Test
    fun aChordInUseIsOnlyTakenOnceReplaceIsChosen() = runDesktopComposeUiTest(width = 1600, height = 900) {
        setWorkspace()
        openHardware()
        onNodeWithTag(HardwareTags.shortcut(ShortcutAction.Undo)).performClick()
        press(listOf(Key.CtrlLeft, Key.R))

        onNodeWithTag(ShortcutDialogTags.Captured, useUnmergedTree = true).onChild().assertTextContains("Ctrl+R")
        onNodeWithTag(ShortcutDialogTags.Message, useUnmergedTree = true).assertTextContains("Redo", substring = true)
        runOnIdle { assertNull(reported, "a chord in use was taken without asking") }
        onNodeWithTag(ShortcutDialogTags.Replace).performClick()

        onNodeWithTag(ShortcutDialogTags.Capture).assertDoesNotExist()
        onNodeWithTag(HardwareTags.shortcut(ShortcutAction.Undo)).assertTextContains("Ctrl+R")
        // Redo keeps Android's Ctrl+Shift+Z, and shows it.
        onNodeWithTag(HardwareTags.shortcut(ShortcutAction.Redo)).assertTextContains("Ctrl+Shift+Z")
        onNodeWithTag(HardwareTags.reset(ShortcutAction.Redo)).assertExists()
    }

    @Test
    fun enterAlsoConfirmsReplacing() = runDesktopComposeUiTest(width = 1600, height = 900) {
        setWorkspace()
        openHardware()
        onNodeWithTag(HardwareTags.shortcut(ShortcutAction.Bold)).performScrollTo().performClick()
        press(listOf(Key.CtrlLeft, Key.I))
        press(listOf(Key.Enter))
        runOnIdle {
            assertEquals(KeyChord(ShortcutKey.I, ctrl = true), reported!!.primary(ShortcutAction.Bold))
            assertNull(reported!!.primary(ShortcutAction.Italic))
        }
        onNodeWithTag(HardwareTags.shortcut(ShortcutAction.Italic)).assertTextContains("Disabled")
    }

    @Test
    fun escCancelsAndBackspaceDisables() = runDesktopComposeUiTest(width = 1600, height = 900) {
        setWorkspace()
        openHardware()
        onNodeWithTag(HardwareTags.shortcut(ShortcutAction.NewPage)).performClick()
        press(listOf(Key.Escape))
        onNodeWithTag(ShortcutDialogTags.Capture).assertDoesNotExist()
        runOnIdle { assertNull(reported) }

        onNodeWithTag(HardwareTags.shortcut(ShortcutAction.NewPage)).performClick()
        press(listOf(Key.Backspace))
        onNodeWithTag(ShortcutDialogTags.Capture).assertDoesNotExist()
        runOnIdle { assertNull(reported!!.primary(ShortcutAction.NewPage)) }
        onNodeWithTag(HardwareTags.shortcut(ShortcutAction.NewPage)).assertTextContains("Disabled")
    }

    @Test
    fun aKeyThatTypesIsRefusedWithoutAModifier() = runDesktopComposeUiTest(width = 1600, height = 900) {
        setWorkspace()
        openHardware()
        onNodeWithTag(HardwareTags.shortcut(ShortcutAction.NewPage)).performClick()
        press(listOf(Key.ShiftLeft, Key.K))
        onNodeWithTag(ShortcutDialogTags.Capture).assertExists()
        onNodeWithTag(ShortcutDialogTags.Message, useUnmergedTree = true).assertTextContains("Add Ctrl, Alt or Super", substring = true)
        onNodeWithTag(ShortcutDialogTags.Replace).assertDoesNotExist()
        // A function key needs nothing else.
        press(listOf(Key.F6))
        onNodeWithTag(ShortcutDialogTags.Capture).assertDoesNotExist()
        runOnIdle { assertEquals(KeyChord(ShortcutKey.F6), reported!!.primary(ShortcutAction.NewPage)) }
    }

    /** The Text box tool may have a letter alone, which works on the canvas at once. */
    @Test
    fun theTextBoxToolTakesALetterAlone() = runDesktopComposeUiTest(width = 1600, height = 900) {
        var observed = WorkspaceState.demo()
        setWorkspace { observed = it }
        openHardware()
        onNodeWithTag(HardwareTags.shortcut(ShortcutAction.TextTool)).performScrollTo()
            .assertTextContains("Text box tool").assertTextContains("I").performClick()
        press(listOf(Key.T))
        onNodeWithTag(ShortcutDialogTags.Capture).assertDoesNotExist()
        runOnIdle { assertEquals(KeyChord(ShortcutKey.T), reported!!.primary(ShortcutAction.TextTool)) }
        onNodeWithTag(HardwareTags.shortcut(ShortcutAction.TextTool)).assertTextContains("T")

        onNodeWithTag(WorkspaceTestTags.PageCanvas).performMouseInput { click(Offset(700f, 500f)) }
        press(listOf(Key.I))
        runOnIdle { assertFalse(observed.textToolArmed, "I still armed the tool after it moved to T") }
        press(listOf(Key.T))
        runOnIdle { assertTrue(observed.textToolArmed) }
    }

    /**
     * Issue #34: a Draw tool listed under Draw takes whatever key a tablet's express key sends, a
     * letter alone included, and the canvas answers the new key at once and the old one no more.
     */
    @Test
    fun aDrawToolTakesTheKeyAnExpressKeySends() = runDesktopComposeUiTest(width = 1600, height = 900) {
        var observed = WorkspaceState.demo()
        setWorkspace { observed = it }
        openHardware()
        onNodeWithTag(HardwareTags.shortcut(ShortcutAction.Eraser)).performScrollTo()
            .assertTextContains("Eraser").assertTextContains("E").performClick()
        press(listOf(Key.Q))
        onNodeWithTag(ShortcutDialogTags.Capture).assertDoesNotExist()
        runOnIdle { assertEquals(KeyChord(ShortcutKey.Q), reported!!.primary(ShortcutAction.Eraser)) }
        onNodeWithTag(HardwareTags.shortcut(ShortcutAction.Eraser)).assertTextContains("Q")

        onNodeWithTag(WorkspaceTestTags.PageCanvas).performMouseInput { click(Offset(700f, 500f)) }
        press(listOf(Key.E))
        runOnIdle { assertNull(observed.inkTool, "E still picked up the eraser after it moved to Q") }
        press(listOf(Key.Q))
        runOnIdle {
            assertEquals(InkTool.Eraser, observed.inkTool)
            assertEquals(RibbonTab.Draw, observed.activeTab)
        }
    }

    /**
     * The search narrows the list to what the query finds, best first, each result naming its group;
     * clearing it brings the groups back, and a query that finds nothing says so.
     */
    @Test
    fun theSearchFiltersAndRanksTheShortcuts() = runDesktopComposeUiTest(width = 1600, height = 900) {
        setWorkspace()
        openHardware()
        onNodeWithTag(HardwareTags.ClearSearch).assertDoesNotExist()
        onNodeWithTag(HardwareTags.Search).performTextInput("eras")

        val eraser = onNodeWithTag(HardwareTags.shortcut(ShortcutAction.Eraser))
            .assertTextContains("Eraser").assertTextContains("Draw").assertTextContains("E")
        val penOrEraser = onNodeWithTag(HardwareTags.shortcut(ShortcutAction.PenOrEraser)).assertTextContains("Pen / eraser")
        assertTrue(eraser.fetchSemanticsNode().boundsInRoot.top < penOrEraser.fetchSemanticsNode().boundsInRoot.top,
            "Eraser is the closer match and comes first")
        ShortcutAction.entries.filter { it != ShortcutAction.Eraser && it != ShortcutAction.PenOrEraser }.forEach {
            onNodeWithTag(HardwareTags.shortcut(it)).assertDoesNotExist()
        }

        // A key typed as printed finds its shortcut first.
        onNodeWithTag(HardwareTags.ClearSearch).performClick()
        onNodeWithTag(HardwareTags.Search).assertTextEquals("")
        onNodeWithTag(HardwareTags.Search).performTextInput("ctrl z")
        val undo = onNodeWithTag(HardwareTags.shortcut(ShortcutAction.Undo)).assertTextContains("Ctrl+Z")
        onNodeWithTag(HardwareTags.shortcut(ShortcutAction.ZoomIn)).assertExists()
        assertTrue(undo.fetchSemanticsNode().boundsInRoot.top <
            onNodeWithTag(HardwareTags.shortcut(ShortcutAction.ZoomIn)).fetchSemanticsNode().boundsInRoot.top)

        onNodeWithTag(HardwareTags.ClearSearch).performClick()
        onNodeWithTag(HardwareTags.ClearSearch).assertDoesNotExist()
        ShortcutAction.entries.forEach { onNodeWithTag(HardwareTags.shortcut(it)).assertExists() }
        onNodeWithTag(HardwareTags.NoMatches).assertDoesNotExist()

        onNodeWithTag(HardwareTags.Search).performTextInput("qqqq")
        onNodeWithTag(HardwareTags.NoMatches).assertTextEquals("No matches")
        ShortcutAction.entries.forEach { onNodeWithTag(HardwareTags.shortcut(it)).assertDoesNotExist() }
    }

    /**
     * Letters typed into the search are the query, not the Draw tab's keys, and a row the search
     * found changes its shortcut as it does in its group.
     */
    @Test
    fun keysTypedInTheSearchAreTheQuery() = runDesktopComposeUiTest(width = 1600, height = 900) {
        // As setWorkspace opens it: a key that ran nothing leaves it so.
        var observed = WorkspaceState.demo().copy(activeTab = RibbonTab.Settings)
        setWorkspace { observed = it }
        openHardware()
        onNodeWithTag(HardwareTags.Search).performClick().assertIsFocused()
        press(listOf(Key.L))
        press(listOf(Key.A))
        press(listOf(Key.S))
        runOnIdle {
            assertNull(observed.inkTool, "a letter typed in the search picked up a tool")
            assertFalse(observed.objectLassoArmed, "L typed in the search armed the lasso")
            assertEquals(RibbonTab.Settings, observed.activeTab)
        }
        // The test's key presses carry no typed character, so the query itself is entered as text.
        onNodeWithTag(HardwareTags.Search).performTextInput("las")
        onNodeWithTag(HardwareTags.shortcut(ShortcutAction.Lasso)).assertExists()
        onNodeWithTag(HardwareTags.shortcut(ShortcutAction.Undo)).assertDoesNotExist()

        onNodeWithTag(HardwareTags.shortcut(ShortcutAction.LaserPointer)).assertTextContains("K").performClick()
        onNodeWithTag(ShortcutDialogTags.Capture).assertExists()
        press(listOf(Key.F9))
        onNodeWithTag(ShortcutDialogTags.Capture).assertDoesNotExist()
        runOnIdle { assertEquals(KeyChord(ShortcutKey.F9), reported!!.primary(ShortcutAction.LaserPointer)) }
        onNodeWithTag(HardwareTags.shortcut(ShortcutAction.LaserPointer)).assertTextContains("F9")
        onNodeWithTag(HardwareTags.reset(ShortcutAction.LaserPointer)).assertExists()
    }

    @Test
    fun resetAllAsksAndThenRestoresEveryDefault() = runDesktopComposeUiTest(width = 1600, height = 900) {
        val custom = KeyBindings.Default.rebind(ShortcutAction.Undo, KeyChord(ShortcutKey.U, ctrl = true))
            .rebind(ShortcutAction.Bold, null)
        setWorkspace(bindings = custom)
        openHardware()
        onNodeWithTag(HardwareTags.ResetAll).performScrollTo().performClick()
        onNodeWithTag(ShortcutDialogTags.CancelResetAll).performClick()
        onNodeWithTag(ShortcutDialogTags.ResetAll).assertDoesNotExist()
        runOnIdle { assertNull(reported) }

        onNodeWithTag(HardwareTags.ResetAll).performClick()
        onNodeWithTag(ShortcutDialogTags.ConfirmResetAll).performClick()
        runOnIdle { assertEquals(KeyBindings.Default, reported) }
        onNodeWithTag(HardwareTags.shortcut(ShortcutAction.Bold)).performScrollTo().assertTextContains("Ctrl+B")
        onNodeWithTag(HardwareTags.ResetAll).assertIsNotEnabled()
    }

    @Test
    fun aRebindingTakesEffectInTheWorkspaceAtOnce() = runDesktopComposeUiTest(width = 1600, height = 900) {
        setWorkspace()
        openHardware()
        onNodeWithTag(HardwareTags.shortcut(ShortcutAction.ZoomIn)).performScrollTo().performClick()
        press(listOf(Key.CtrlLeft, Key.K))

        onNodeWithTag(WorkspaceTestTags.PageCanvas).performMouseInput { click(Offset(700f, 500f)) }
        press(listOf(Key.CtrlLeft, Key.Equals))
        assertZoom(100)
        press(listOf(Key.CtrlLeft, Key.K))
        assertZoom(125)
    }

    @Test
    fun textBoxShortcutsFollowTheirBindings() = runDesktopComposeUiTest(width = 1600, height = 900) {
        val clipboard = FakeClipboard()
        val ctrlShiftC = KeyChord(ShortcutKey.C, ctrl = true, shift = true)
        var observed = WorkspaceState.demo()
        setWorkspace(initial = WorkspaceState.demo().copy(activeTab = RibbonTab.Document),
            bindings = KeyBindings.Default.rebind(ShortcutAction.Copy, ctrlShiftC),
            clipboard = clipboard) { observed = it }
        onNodeWithTag(WorkspaceTestTags.BodyEditor).performTextInputSelection(TextRange(0, 6))
        val selected = runOnIdle { observed.selectedText }
        assertTrue(selected.isNotEmpty())

        // Copy moved off Ctrl+C, and the text field's own copy must not take the key back.
        press(listOf(Key.CtrlLeft, Key.C))
        runOnIdle { assertNull(clipboard.value) }
        press(listOf(Key.CtrlLeft, Key.ShiftLeft, Key.C))
        runOnIdle { assertEquals(selected, clipboard.value?.text) }

        press(listOf(Key.CtrlLeft, Key.B))
        runOnIdle { assertTrue(Mark.Bold in observed.richText!!.select(TextSelection(0, 6)).activeMarks) }

        // The right-click menu names the keys in force.
        onNodeWithTag(WorkspaceTestTags.BodyEditor).performMouseInput { rightClick(Offset(15f, 10f)) }
        waitForIdle()
        assertTrue(onAllNodes(hasText("Ctrl+Shift+C") and hasAnyAncestor(isPopup())).fetchSemanticsNodes().isNotEmpty())
    }

    private fun ComposeUiTest.assertZoom(percent: Int) {
        onNodeWithTag(WorkspaceTestTags.ZoomIndicator)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Canvas zoom $percent percent"))
    }

    private fun ComposeUiTest.openHardware() {
        onNodeWithTag(HardwareTags.Open).performClick()
        onNodeWithTag(HardwareTags.Shortcuts).assertExists()
    }

    /** Holds [keys] down in order and lets them go in reverse, as fingers do. */
    private fun ComposeUiTest.press(keys: List<Key>) {
        onRoot().performKeyInput {
            keys.forEach { keyDown(it) }
            keys.reversed().forEach { keyUp(it) }
        }
    }

    private fun ComposeUiTest.setWorkspace(
        initial: WorkspaceState = WorkspaceState.demo().copy(activeTab = RibbonTab.Settings),
        bindings: KeyBindings = KeyBindings.Default,
        clipboard: TextClipboard? = null,
        onStateChange: (WorkspaceState) -> Unit = {},
    ) {
        setContent {
            var state by remember { mutableStateOf(initial) }
            val content = @androidx.compose.runtime.Composable {
                WorkspaceScreen(state = state, onStateChange = { state = it(state); onStateChange(state) },
                    keyBindings = bindings, onKeyBindingsChange = { reported = it })
            }
            ViveNotesTheme(darkTheme = true) {
                if (clipboard == null) content()
                else CompositionLocalProvider(LocalTextClipboard provides clipboard) { content() }
            }
        }
    }

    private class FakeClipboard : TextClipboard {
        var value: AnnotatedString? = null
        override fun getText(): AnnotatedString? = value
        override fun setText(annotatedString: AnnotatedString) { value = annotatedString }
    }
}
