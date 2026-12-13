package com.vivenotes.ui.shell

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.DpRect
import com.vivenotes.model.Outline
import com.vivenotes.ui.theme.ViveNotesTheme
import com.vivenotes.workspace.InkTool
import com.vivenotes.workspace.InputSettings
import com.vivenotes.workspace.WorkspaceState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Read mode (Android f4f5868 and its `ReadModeTest`), as the whole workspace assembles it: a click or
 * tap reaches nothing on the page, and a drag or the wheel moves it, whatever is in hand.
 *
 * The tests that expect nothing turn read mode off at the end and repeat the gesture, so a pass
 * cannot come from a click that simply missed what it was aimed at.
 */
@OptIn(ExperimentalTestApi::class)
class ReadModeTest {

    @Test
    fun enteringPutsAwayTheSelectionAndKeepsTheToolInHand() {
        val selected = withShape().selectObject(SHAPE).toggleInkTool(InkTool.Pen)
        val reading = selected.toggleReadMode()
        assertTrue(reading.readMode)
        assertTrue(reading.selectedObjectIds.isEmpty())
        assertNull(reading.selectedInk)
        assertNull(reading.focusedTextOutlineId)
        assertEquals(InkTool.Pen, reading.inkTool, "a tool picked up stays in hand")
        // Picking up another tool does not leave it: a stylus button picks up tools too.
        assertTrue(reading.toggleInkTool(InkTool.Highlighter).readMode)
        assertFalse(reading.toggleReadMode().readMode)
    }

    @Test
    fun theHeaderToggleSitsLeftOfAccountAndSaysWhichStateThePageIsIn() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val state = mutableStateOf(withShape().selectObject(SHAPE))
        setCanvas(state)
        val toggle = onNodeWithTag(WorkspaceTestTags.ReadMode)
        assertTrue(toggle.getBoundsInRoot().right <= onNodeWithTag(WorkspaceTestTags.Account).getBoundsInRoot().left)
        onNodeWithContentDescription("Read mode").assertIsDisplayed()
        toggle.assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
        onNodeWithTag(WorkspaceTestTags.ReadModeShield).assertDoesNotExist()

        toggle.performClick()

        runOnIdle {
            assertTrue(state.value.readMode)
            assertTrue(state.value.selectedObjectIds.isEmpty(), "the selection outlived read mode")
        }
        // The pressed chrome is invisible to a screen reader, so the label names the state.
        onNodeWithContentDescription("Read mode on, the page only scrolls").assertIsDisplayed()
        toggle.assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        onNodeWithTag(WorkspaceTestTags.ReadModeShield).assertExists()

        toggle.performClick()
        runOnIdle { assertFalse(state.value.readMode) }
        onNodeWithTag(WorkspaceTestTags.ReadModeShield).assertDoesNotExist()
    }

    @Test
    fun aClickOrTapOnAnObjectSelectsNothing() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val state = mutableStateOf(withShape().toggleReadMode())
        setCanvas(state)
        val shape = shapeCentre()

        onNodeWithTag(WorkspaceTestTags.PageCanvas).performMouseInput { click(shape) }
        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput { click(shape) }
        runOnIdle { assertTrue(state.value.selectedObjectIds.isEmpty(), "a click in read mode selected the shape") }

        leaveReadMode(state)
        onNodeWithTag(WorkspaceTestTags.PageCanvas).performMouseInput { click(shape) }
        runOnIdle { assertEquals(setOf(SHAPE), state.value.selectedObjectIds) }
    }

    @Test
    fun aClickOnBarePageOpensNoTextBoxWithTheTextToolArmed() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val state = mutableStateOf(withShape().toggleTextTool().toggleReadMode())
        setCanvas(state)
        val outlines = state.value.selectedPage!!.document.outlines

        onNodeWithTag(WorkspaceTestTags.PageCanvas).performMouseInput { click(BARE) }
        runOnIdle {
            assertNull(state.value.focusedTextOutlineId, "a click in read mode opened a text box")
            assertEquals(outlines, state.value.selectedPage!!.document.outlines)
        }

        leaveReadMode(state)
        onNodeWithTag(WorkspaceTestTags.PageCanvas).performMouseInput { click(BARE) }
        runOnIdle { assertNotNull(state.value.focusedTextOutlineId) }
    }

    @Test
    fun aDragOnAnObjectScrollsThePageAndMovesNothing() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val state = mutableStateOf(withShape().toggleReadMode())
        setCanvas(state)
        val document = state.value.selectedPage!!.document
        val start = bounds(WorkspaceTestTags.primeObject(SHAPE)).top.value

        // From the shape, straight up: a finger, then the mouse, which does not scroll on the desktop.
        val from = shapeCentre()
        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput {
            down(from)
            repeat(8) { moveBy(Offset(0f, -10f), delayMillis = 30) }
            advanceEventTime(300)
            up()
        }
        assertEquals(80f, start - bounds(WorkspaceTestTags.primeObject(SHAPE)).top.value, 1f, "the page did not follow the finger")
        val moved = shapeCentre()
        onNodeWithTag(WorkspaceTestTags.PageCanvas).performMouseInput {
            moveTo(moved); press(); moveTo(moved + Offset(120f, 40f)); release()
        }

        runOnIdle {
            assertEquals(document, state.value.selectedPage!!.document, "a drag in read mode moved the shape")
            assertTrue(state.value.selectedObjectIds.isEmpty())
        }
    }

    /**
     * With a pen in hand and a finger allowed to draw, the ink layer would own every touch. The page
     * scrolling under the same finger shows the ink layer was never asked; the mouse writes nothing.
     */
    @Test
    fun aFingerThatWouldDrawScrollsThePageInsteadAndTheMouseWritesNothing() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val state = mutableStateOf(withShape().toggleInkTool(InkTool.Pen).toggleReadMode())
        setCanvas(state, InputSettings(drawWithFinger = true))
        val start = bounds(WorkspaceTestTags.primeObject(SHAPE)).top.value

        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput {
            down(BARE)
            repeat(8) { moveBy(Offset(0f, -10f), delayMillis = 30) }
            advanceEventTime(300)
            up()
        }
        onNodeWithTag(WorkspaceTestTags.PageCanvas).performMouseInput {
            moveTo(Offset(600f, 500f)); press(); moveTo(Offset(700f, 520f)); release()
        }

        assertEquals(80f, start - bounds(WorkspaceTestTags.primeObject(SHAPE)).top.value, 1f)
        runOnIdle { assertTrue(state.value.pendingInkEdits.isEmpty(), "read mode let ink through") }

        leaveReadMode(state)
        onNodeWithTag(WorkspaceTestTags.PageCanvas).performMouseInput {
            moveTo(Offset(600f, 500f)); press(); moveTo(Offset(700f, 520f)); release()
        }
        runOnIdle { assertEquals(1, state.value.pendingInkEdits.size) }
    }

    @Test
    fun theWheelStillScrollsThePage() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val state = mutableStateOf(withShape().toggleReadMode())
        setCanvas(state)
        val start = bounds(WorkspaceTestTags.primeObject(SHAPE)).top.value

        onNodeWithTag(WorkspaceTestTags.PageCanvas).performMouseInput {
            moveTo(BARE)
            scroll(3f)
        }

        assertTrue(start - bounds(WorkspaceTestTags.primeObject(SHAPE)).top.value > 20f, "the wheel did not scroll the page")
    }

    /** Android PageViewTest.readModeIgnoresTheTwoFingerDoubleTap: nothing on the page changes. */
    @Test
    fun readModeIgnoresTheTwoFingerDoubleTap() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val deleted = withShape().selectObject(SHAPE).copySelectedObjects().deleteSelectedObjects()
        val state = mutableStateOf(deleted.toggleReadMode())
        setCanvas(state)

        twoFingerTaps(2)

        runOnIdle { assertFalse(state.value.selectedPage!!.document.outlines.any { it.id == SHAPE }, "read mode undid") }
        leaveReadMode(state)
        twoFingerTaps(2)
        runOnIdle { assertTrue(state.value.selectedPage!!.document.outlines.any { it.id == SHAPE }) }
    }

    private fun ComposeUiTest.twoFingerTaps(taps: Int) {
        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput {
            repeat(taps) { index ->
                if (index > 0) advanceEventTime(120L)
                down(0, Offset(centerX - 80f, centerY))
                advanceEventTime(15L)
                down(1, Offset(centerX + 80f, centerY))
                advanceEventTime(60L)
                up(0)
                advanceEventTime(10L)
                up(1)
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.leaveReadMode(state: MutableState<WorkspaceState>) {
        runOnIdle { state.value = state.value.toggleReadMode() }
        waitForIdle()
    }

    private fun ComposeUiTest.setCanvas(state: MutableState<WorkspaceState>, input: InputSettings = InputSettings()) {
        setContent {
            ViveNotesTheme(darkTheme = true) {
                WorkspaceScreen(state = state.value, onStateChange = { state.value = it(state.value) }, inputSettings = input)
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.bounds(tag: String): DpRect = onNodeWithTag(tag).getBoundsInRoot()

    /** The shape's middle, in the page canvas's own pixels (the tests run at density 1). */
    private fun ComposeUiTest.shapeCentre(): Offset {
        val shape = bounds(WorkspaceTestTags.primeObject(SHAPE))
        val canvas = bounds(WorkspaceTestTags.PageCanvas)
        return Offset((shape.left.value + shape.right.value) / 2 - canvas.left.value,
            (shape.top.value + shape.bottom.value) / 2 - canvas.top.value)
    }

    private fun withShape(): WorkspaceState {
        val base = WorkspaceState.demo()
        val id = base.selectedPageId
        val shape = Outline.Shape(id = SHAPE, x = 300f, y = 350f)
        return base.copy(notebooks = base.notebooks.map { notebook ->
            notebook.copy(sections = notebook.sections.map { section ->
                section.copy(pages = section.pages.map { page ->
                    if (page.id == id) page.copy(document = page.document.copy(
                        outlines = page.document.outlines + shape)) else page
                })
            })
        })
    }

    private companion object {
        const val SHAPE = "read-mode-shape"
        /** A point of the page with nothing on it. */
        val BARE = Offset(700f, 600f)
    }
}
