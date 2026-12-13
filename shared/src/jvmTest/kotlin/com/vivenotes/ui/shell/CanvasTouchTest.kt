package com.vivenotes.ui.shell

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.InternalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.click
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import com.vivenotes.model.Outline
import com.vivenotes.ui.canvas.TouchpadPinch
import com.vivenotes.ui.ribbon.draw.DrawRibbonTags
import com.vivenotes.ui.theme.ViveNotesTheme
import com.vivenotes.workspace.InkTool
import com.vivenotes.workspace.InputSettings
import com.vivenotes.workspace.RibbonTab
import com.vivenotes.workspace.ViewSettings
import com.vivenotes.workspace.WorkspaceState
import kotlin.test.Test
import kotlin.test.assertNull
import com.vivenotes.model.newTable
import kotlin.test.assertEquals
import kotlin.math.pow
import kotlin.test.assertTrue

/** Android's touch on the page: pinch, pan and fling, and a finger that draws only when allowed. */
@OptIn(ExperimentalTestApi::class)
class CanvasTouchTest {

    @Test
    fun twoFingersZoomAboutThePointBetweenThem() = runDesktopComposeUiTest(width = 1400, height = 900) {
        var zoom = 1f
        setCanvas(withShape(), onView = { zoom = it.zoom })
        val before = bounds(WorkspaceTestTags.primeObject(SHAPE))
        val centre = before.centre() - canvasOrigin()

        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput {
            pinch(centre - Offset(60f, 0f), centre - Offset(120f, 0f),
                centre + Offset(60f, 0f), centre + Offset(120f, 0f), durationMillis = 400)
        }

        runOnIdle { assertTrue(zoom in 1.6f..2.05f, "the spread doubled the zoom: $zoom") }
        val after = bounds(WorkspaceTestTags.primeObject(SHAPE))
        assertEquals(zoom, after.width.value / before.width.value, 0.02f)
        // The page point that was between the fingers is still between them.
        assertEquals(before.centre().x, after.centre().x, 4f)
        assertEquals(before.centre().y, after.centre().y, 4f)
    }

    @Test
    fun twoFingersMovedTogetherPanThePageWithoutZooming() = runDesktopComposeUiTest(width = 1400, height = 900) {
        var zoom = 1f
        setCanvas(withShape(), onView = { zoom = it.zoom })
        val before = bounds(WorkspaceTestTags.primeObject(SHAPE))

        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput {
            down(0, Offset(400f, 500f))
            down(1, Offset(500f, 500f))
            // Both fingers in each report, as a touch screen's frame carries them.
            repeat(10) {
                updatePointerBy(0, Offset(0f, -12f))
                updatePointerBy(1, Offset(0f, -12f))
                move(delayMillis = 16)
            }
            up(0)
            up(1)
        }

        runOnIdle { assertEquals(1f, zoom) }
        val moved = before.top.value - bounds(WorkspaceTestTags.primeObject(SHAPE)).top.value
        assertTrue(moved in 90f..125f, "the page followed both fingers up: $moved")
    }

    @Test
    fun aTouchpadPinchZoomsAboutTheCursorAndLeavesNoInk() = runDesktopComposeUiTest(width = 1400, height = 900) {
        var observed = withShape().toggleInkTool(InkTool.Pen)
        var zoom = 1f
        setCanvas(observed, onState = { observed = it }, onView = { zoom = it.zoom })
        val before = bounds(WorkspaceTestTags.primeObject(SHAPE))
        // Not the window's middle, where the ribbon's zoom would anchor.
        val cursor = before.centre()

        touchpadPinch(cursor, List(10) { 2f.pow(0.1f) })

        runOnIdle {
            assertEquals(2f, zoom, 0.02f, "the spread doubled the zoom")
            assertTrue(observed.pendingInkEdits.isEmpty(), "a pinch is not a stroke")
        }
        val zoomed = bounds(WorkspaceTestTags.primeObject(SHAPE))
        assertEquals(zoom, zoomed.width.value / before.width.value, 0.02f)
        // The page point that was under the cursor is still under it.
        assertEquals(cursor.x, zoomed.centre().x, 4f)
        assertEquals(cursor.y, zoomed.centre().y, 4f)

        // Fingers drawn together zoom back out, about the same point.
        touchpadPinch(cursor, List(10) { 0.5f.pow(0.1f) })

        runOnIdle { assertEquals(1f, zoom, 0.02f, "the pinch in halved the zoom") }
        val restored = bounds(WorkspaceTestTags.primeObject(SHAPE))
        assertEquals(before.width.value, restored.width.value, 1f)
        assertEquals(cursor.x, restored.centre().x, 4f)
        assertEquals(cursor.y, restored.centre().y, 4f)
    }

    @Test
    fun aTouchpadPinchOverTheRibbonLeavesThePageAlone() = runDesktopComposeUiTest(width = 1400, height = 900) {
        var zoom = 1f
        setCanvas(withShape(), onView = { zoom = it.zoom })
        val before = bounds(WorkspaceTestTags.primeObject(SHAPE))

        touchpadPinch(bounds(WorkspaceTestTags.RibbonBar).centre(), List(10) { 2f.pow(0.1f) })

        runOnIdle { assertEquals(1f, zoom) }
        assertEquals(before, bounds(WorkspaceTestTags.primeObject(SHAPE)))
    }

    @Test
    fun aFingerOnTheEmptyPageMovesItAndLetsItGlide() = runDesktopComposeUiTest(width = 1400, height = 900) {
        var observed = withShape()
        setCanvas(observed, onState = { observed = it })
        val start = bounds(WorkspaceTestTags.primeObject(SHAPE)).top.value

        // Slowly, coming to rest before lifting: the page moves exactly with the finger.
        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput {
            down(Offset(700f, 600f))
            repeat(10) { moveBy(Offset(0f, -10f), delayMillis = 30) }
            advanceEventTime(300)
            up()
        }
        // A scroll: the page starts once the finger has passed the slop, and follows from there.
        val dragged = start - bounds(WorkspaceTestTags.primeObject(SHAPE)).top.value
        assertEquals(100f - touchSlop, dragged, 3f)
        runOnIdle {
            assertTrue(observed.selectedObjectIds.isEmpty(), "a finger draws no marquee")
        }

        // Quickly: it keeps going after the finger leaves.
        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput {
            swipe(Offset(700f, 600f), Offset(700f, 500f), durationMillis = 100)
        }
        val flung = start - dragged - bounds(WorkspaceTestTags.primeObject(SHAPE)).top.value
        assertTrue(flung > 140f, "a fling glides past the finger's own 100 px: $flung")
    }

    @Test
    fun withAPenArmedAFingerMovesThePageAndLeavesNoInk() = runDesktopComposeUiTest(width = 1400, height = 900) {
        var observed = withShape().toggleInkTool(InkTool.Pen)
        setCanvas(observed, onState = { observed = it })
        val start = bounds(WorkspaceTestTags.primeObject(SHAPE)).top.value

        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput {
            down(Offset(700f, 600f))
            repeat(8) { moveBy(Offset(0f, -10f), delayMillis = 30) }
            advanceEventTime(300)
            up()
        }

        runOnIdle { assertTrue(observed.pendingInkEdits.isEmpty(), "the finger wrote nothing") }
        // Under a tool the page follows the finger from its first move, as Android's `panPage` does.
        assertEquals(80f, start - bounds(WorkspaceTestTags.primeObject(SHAPE)).top.value, 1f)
        // The mouse still writes with the pen.
        onNodeWithTag(WorkspaceTestTags.PageCanvas).performMouseInput {
            moveTo(Offset(600f, 500f)); press(); moveTo(Offset(700f, 520f)); release()
        }
        runOnIdle { assertEquals(1, observed.pendingInkEdits.size) }
    }

    /** The bargain every other tool strikes: a finger that may not draw moves the page instead. */
    @Test
    fun withTheLaserArmedADisallowedFingerPansRatherThanPointing() = runDesktopComposeUiTest(width = 1400, height = 900) {
        var observed = withShape().selectInkTool(InkTool.Laser)
        setCanvas(observed, onState = { observed = it })
        val start = bounds(WorkspaceTestTags.primeObject(SHAPE)).top.value
        val history = observed.structuralUndo.size

        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput {
            down(Offset(700f, 600f))
            repeat(8) { moveBy(Offset(0f, -10f), delayMillis = 30) }
            advanceEventTime(300)
            up()
        }

        assertEquals(80f, start - bounds(WorkspaceTestTags.primeObject(SHAPE)).top.value, 1f)
        runOnIdle {
            assertTrue(observed.pendingInkEdits.isEmpty(), "the finger wrote")
            assertEquals(history, observed.structuralUndo.size)
        }
    }

    /** And one that may draw points, which must not also scroll, write or erase anything. */
    @Test
    fun withTheLaserArmedAFingerThatMayDrawPointsWithoutPanningOrMarking() = runDesktopComposeUiTest(width = 1400, height = 900) {
        var observed = withShape().selectInkTool(InkTool.Laser)
        setCanvas(observed, input = InputSettings(drawWithFinger = true), onState = { observed = it })
        val start = bounds(WorkspaceTestTags.primeObject(SHAPE)).top.value
        val history = observed.structuralUndo.size
        val document = observed.selectedPage!!.document

        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput {
            down(Offset(700f, 600f))
            repeat(8) { moveBy(Offset(0f, -10f), delayMillis = 30) }
            up()
        }
        // The mouse points as well, and lays nothing down either.
        onNodeWithTag(WorkspaceTestTags.PageCanvas).performMouseInput {
            moveTo(Offset(600f, 500f)); press(); moveTo(Offset(700f, 520f)); release()
        }

        assertEquals(start, bounds(WorkspaceTestTags.primeObject(SHAPE)).top.value, 0.5f, "pointing scrolled the page")
        runOnIdle {
            assertTrue(observed.pendingInkEdits.isEmpty(), "the laser laid down ink")
            assertEquals(history, observed.structuralUndo.size, "the laser left a history step")
            assertEquals(document, observed.selectedPage!!.document)
            assertEquals(InkTool.Laser, observed.inkTool)
        }
    }

    @Test
    fun twoFingerTapsOnEmptyCanvasStillOfferPaste() = checkFingerDoubleTapOffersPaste(lasso = false)

    @Test
    fun twoFingerTapsWithLassoAndFingerDrawingEnabledStillOfferPaste() = checkFingerDoubleTapOffersPaste(lasso = true)

    private fun checkFingerDoubleTapOffersPaste(lasso: Boolean) = runDesktopComposeUiTest(width = 1400, height = 900) {
        val copied = withShape().selectObject(SHAPE).copySelectedObjects().copy(objectLassoArmed = lasso)
        var observed = copied
        setCanvas(copied, input = InputSettings(drawWithFinger = true), onState = { observed = it })
        onNodeWithTag(WorkspaceTestTags.CanvasPaste).assertDoesNotExist()

        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput {
            click(Offset(700f, 600f))
            advanceEventTime(120)
            click(Offset(702f, 601f))
        }

        onNodeWithTag(WorkspaceTestTags.CanvasPaste).performClick()
        runOnIdle {
            assertEquals(copied.selectedPage!!.document.outlines.size + 1, observed.selectedPage!!.document.outlines.size)
            assertEquals(copied.structuralUndo.size + 1, observed.structuralUndo.size)
        }
    }

    @Test
    fun withAPenArmedTwoQuickFingerTapsOfferPaste() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val copied = withShape().selectObject(SHAPE).copySelectedObjects()
        setCanvas(copied.toggleInkTool(InkTool.Pen))
        onNodeWithTag(WorkspaceTestTags.CanvasPaste).assertDoesNotExist()

        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput {
            click(Offset(700f, 600f))
            advanceEventTime(120)
            click(Offset(702f, 601f))
        }

        onNodeWithTag(WorkspaceTestTags.CanvasPaste).assertExists()
    }

    // --- the free hand points (Android 3e0f885, 6d1ce88) ---------------------------------------------
    //
    // "If am drawing with stylus i should be able to tap on an image or table or any object to select
    // it and then tap on an empty space to deselect."

    @Test
    fun aFingerTapSelectsAnObjectWhileAPenIsInHandAndATapOnBarePagePutsItDown() = runDesktopComposeUiTest(width = 1400, height = 900) {
        var observed = withShape().toggleInkTool(InkTool.Pen)
        setCanvas(observed, onState = { observed = it })
        val shape = bounds(WorkspaceTestTags.primeObject(SHAPE)).centre() - canvasOrigin()

        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput { click(shape) }
        runOnIdle {
            assertEquals(setOf(SHAPE), observed.selectedObjectIds)
            assertEquals(InkTool.Pen, observed.inkTool, "pointing put the pen down")
            assertTrue(observed.pendingInkEdits.isEmpty(), "pointing at the page drew on it")
        }

        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput { click(Offset(700f, 600f)) }
        runOnIdle {
            assertTrue(observed.selectedObjectIds.isEmpty())
            assertNull(observed.focusedTextOutlineId, "a tap on bare page opened a text box with a pen in hand")
            assertTrue(observed.pendingInkEdits.isEmpty())
        }
    }

    @Test
    fun aPointingFingerTakesTheTableItLandsIn() = runDesktopComposeUiTest(width = 1400, height = 900) {
        var observed = withShape(newTable(2, 2, x = 500f, y = 300f).copy(id = TABLE)).selectInkTool(InkTool.Highlighter)
        setCanvas(observed, onState = { observed = it })
        val table = bounds(WorkspaceTestTags.primeObject(TABLE)).centre() - canvasOrigin()

        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput { click(table) }

        runOnIdle {
            assertEquals(setOf(TABLE), observed.selectedObjectIds)
            assertTrue(observed.pendingInkEdits.isEmpty())
        }
    }

    /** The other half of telling them apart: moving the page over an object picks nothing up. */
    @Test
    fun aFingerDragAcrossAnObjectMovesThePageAndSelectsNothing() = runDesktopComposeUiTest(width = 1400, height = 900) {
        var observed = withShape().toggleInkTool(InkTool.Pen)
        setCanvas(observed, onState = { observed = it })
        val document = observed.selectedPage!!.document
        val start = bounds(WorkspaceTestTags.primeObject(SHAPE)).top.value

        scrollFrom(bounds(WorkspaceTestTags.primeObject(SHAPE)).centre() - canvasOrigin())

        assertEquals(80f, start - bounds(WorkspaceTestTags.primeObject(SHAPE)).top.value, 1f)
        runOnIdle {
            assertTrue(observed.selectedObjectIds.isEmpty())
            assertEquals(document, observed.selectedPage!!.document, "panning the page dragged the shape under the finger")
        }
    }

    /** A finger that draws puts a dot down with its tap, so the same tap must not also select. */
    @Test
    fun aFingerThatMayDrawDoesNotPoint() = runDesktopComposeUiTest(width = 1400, height = 900) {
        var observed = withShape().toggleInkTool(InkTool.Pen)
        setCanvas(observed, input = InputSettings(drawWithFinger = true), onState = { observed = it })
        val shape = bounds(WorkspaceTestTags.primeObject(SHAPE)).centre() - canvasOrigin()

        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput { click(shape) }

        runOnIdle { assertTrue(observed.selectedObjectIds.isEmpty(), "a drawing finger's tap was also read as pointing") }
    }

    /** What the free hand picked up it can then drag, while the pen stays in the other. */
    @Test
    fun whatAFingerTapPickedUpTheFingerCanDrag() = runDesktopComposeUiTest(width = 1400, height = 900) {
        var observed = withShape().toggleInkTool(InkTool.Pen)
        setCanvas(observed, onState = { observed = it })
        val before = observed.selectedPage!!.document.outlines.first { it.id == SHAPE }
        val shape = bounds(WorkspaceTestTags.primeObject(SHAPE)).centre() - canvasOrigin()
        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput { click(shape) }
        runOnIdle { assertEquals(setOf(SHAPE), observed.selectedObjectIds) }

        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput {
            down(shape)
            repeat(10) { moveBy(Offset(12f, 6f), delayMillis = 20) }
            up()
        }

        runOnIdle {
            val after = observed.selectedPage!!.document.outlines.first { it.id == SHAPE }
            assertTrue(after.x - before.x > 60f && after.y - before.y > 30f, "the shape stayed at ${after.x},${after.y}")
            assertEquals(InkTool.Pen, observed.inkTool)
            assertTrue(observed.pendingInkEdits.isEmpty())
        }
    }

    // --- two-finger double tap (Android 3c99091) ---------------------------------------------------

    /**
     * Two fingers tapped about the middle of the page, [taps] times, [gapMillis] apart. The fingers
     * land a few milliseconds apart, as real ones do.
     */
    private fun ComposeUiTest.twoFingerTaps(taps: Int, gapMillis: Long = 120L) {
        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput {
            repeat(taps) { index ->
                if (index > 0) advanceEventTime(gapMillis)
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

    /** The shape copied, then deleted: one step to undo, and something on the clipboard to paste. */
    private fun deletedShape(): WorkspaceState = withShape().selectObject(SHAPE).copySelectedObjects().deleteSelectedObjects()

    private fun WorkspaceState.hasShape() = selectedPage!!.document.outlines.any { it.id == SHAPE }

    /**
     * The gesture is the page's undo, and nothing under the fingers acts on it: under a pen, a finger's
     * tap would look for a misspelt word and two would offer to paste the clipboard.
     */
    @Test
    fun twoFingersTappedTwiceUndoAndNothingUnderThemActs() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val deleted = deletedShape().toggleInkTool(InkTool.Pen)
        assertTrue(!deleted.hasShape() && deleted.structuralUndo.isNotEmpty())
        var observed = deleted
        setCanvas(deleted, onState = { observed = it })

        twoFingerTaps(2)

        runOnIdle {
            assertTrue(observed.hasShape(), "a two-finger double tap is the page's undo")
            assertEquals(deleted.structuralUndo.size - 1, observed.structuralUndo.size, "one undo")
            assertEquals(InkTool.Pen, observed.inkTool)
        }
        onNodeWithTag(WorkspaceTestTags.CanvasPaste).assertDoesNotExist()
    }

    /** With nothing armed, a finger's tap on bare page is the page's own; two fingers' are not. */
    @Test
    fun twoFingersTappedTwiceWithNothingArmedOnlyUndo() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val deleted = deletedShape()
        var observed = deleted
        setCanvas(deleted, onState = { observed = it })

        twoFingerTaps(2)

        runOnIdle {
            assertEquals(deleted.selectedPage!!.document.outlines.map { it.id }.toSet() + SHAPE,
                observed.selectedPage!!.document.outlines.map { it.id }.toSet(), "the shape is back and nothing else was made")
        }
        onNodeWithTag(WorkspaceTestTags.CanvasPaste).assertDoesNotExist()
    }

    @Test
    fun oneTwoFingerTapDoesNothing() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val deleted = deletedShape().toggleInkTool(InkTool.Pen)
        var observed = deleted
        setCanvas(deleted, onState = { observed = it })

        twoFingerTaps(1)

        runOnIdle { assertTrue(!observed.hasShape(), "a single two-finger tap undid") }
    }

    @Test
    fun twoFingerTapsTooFarApartAreNotADoubleTap() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val deleted = deletedShape()
        var observed = deleted
        setCanvas(deleted, onState = { observed = it })

        twoFingerTaps(2, gapMillis = 600L)

        runOnIdle { assertTrue(!observed.hasShape(), "taps 600 ms apart undid") }
    }

    /** A pinch is not a tap, so a pinch and then a tap is not a double tap either. */
    @Test
    fun aPinchFollowedByATwoFingerTapIsNotAnUndo() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val deleted = deletedShape()
        var observed = deleted
        var zoom = 1f
        setCanvas(deleted, onState = { observed = it }, onView = { zoom = it.zoom })

        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput {
            pinch(center - Offset(60f, 0f), center - Offset(120f, 0f),
                center + Offset(60f, 0f), center + Offset(120f, 0f), durationMillis = 300)
        }
        twoFingerTaps(1)

        runOnIdle {
            assertTrue(!observed.hasShape(), "a pinch and a tap undid")
            assertTrue(zoom > 1.2f, "the pinch did not zoom: $zoom")
        }
    }

    @Test
    fun whenFingersMayDrawAFingerWritesAndASecondFingerTurnsItIntoAPinch() =
        runDesktopComposeUiTest(width = 1400, height = 900) {
            var observed = withShape().toggleInkTool(InkTool.Pen)
            var zoom = 1f
            setCanvas(observed, input = InputSettings(drawWithFinger = true),
                onState = { observed = it }, onView = { zoom = it.zoom })
            val start = bounds(WorkspaceTestTags.primeObject(SHAPE)).top.value

            onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput {
                down(Offset(600f, 600f))
                repeat(8) { moveBy(Offset(12f, -6f), delayMillis = 20) }
                up()
            }
            runOnIdle { assertEquals(1, observed.pendingInkEdits.size, "the finger wrote a stroke") }
            assertEquals(start, bounds(WorkspaceTestTags.primeObject(SHAPE)).top.value, 0.5f)

            onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput {
                down(0, Offset(600f, 600f))
                repeat(4) { moveBy(0, Offset(8f, 0f), delayMillis = 20) }
                down(1, Offset(760f, 600f))
                repeat(10) {
                    moveBy(0, Offset(-10f, 0f), delayMillis = 16)
                    moveBy(1, Offset(10f, 0f), delayMillis = 0)
                }
                up(0)
                up(1)
            }
            runOnIdle {
                assertEquals(1, observed.pendingInkEdits.size, "the stroke a pinch took over was dropped")
                assertTrue(zoom > 1.1f, "the two fingers zoomed: $zoom")
            }
        }

    @Test
    fun theObjectLassoFollowsTheFingerSetting() = runDesktopComposeUiTest(width = 1400, height = 900) {
        var observed = withShape().copy(activeTab = RibbonTab.Draw)
        var input by mutableStateOf(InputSettings())
        setContent {
            var state by remember { mutableStateOf(observed) }
            ViveNotesTheme(darkTheme = true) {
                WorkspaceScreen(state = state, onStateChange = { state = it(state); observed = state },
                    inputSettings = input)
            }
        }
        onNodeWithTag(DrawRibbonTags.ObjectLasso).performClick()
        val shape = bounds(WorkspaceTestTags.primeObject(SHAPE))
        val from = Offset(shape.left.value - 40f, shape.top.value - 30f) - canvasOrigin()
        val to = Offset(shape.right.value + 40f, shape.bottom.value + 30f) - canvasOrigin()

        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput { swipe(from, to, durationMillis = 400) }
        runOnIdle { assertTrue(observed.selectedObjectIds.isEmpty(), "a finger moved the page instead") }

        input = InputSettings(drawWithFinger = true)
        val moved = bounds(WorkspaceTestTags.primeObject(SHAPE))
        val from2 = Offset(moved.left.value - 40f, moved.top.value - 30f) - canvasOrigin()
        val to2 = Offset(moved.right.value + 40f, moved.bottom.value + 30f) - canvasOrigin()
        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput {
            down(from2)
            moveTo(Offset(to2.x, from2.y), delayMillis = 100)
            moveTo(to2, delayMillis = 100)
            moveTo(Offset(from2.x, to2.y), delayMillis = 100)
            moveTo(from2, delayMillis = 100)
            up()
        }
        runOnIdle { assertEquals(setOf(SHAPE), observed.selectedObjectIds) }
    }

    private var touchSlop = 0f

    // The ruler is shown from the ribbon once the page is in use, as it is in practice: the page's
    // gestures have already started (Compose starts them on the first pointer event), and the
    // ruler's placement is made after them.
    @Test
    fun aFingerSlidesARulerShownAfterThePageOpenedAndItsOldPlaceScrollsAgain() =
        runDesktopComposeUiTest(width = 1400, height = 900) {
            setCanvas(withShape().toggleInkTool(InkTool.Pen).copy(activeTab = RibbonTab.Draw))
            showRulerOnAPageInUse()
            val beside = rulerCentre() + Offset(250f, 0f)
            val start = bounds(WorkspaceTestTags.primeObject(SHAPE)).top.value

            onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput {
                down(beside)
                repeat(10) { moveBy(Offset(0f, 20f), delayMillis = 16) }
                up()
            }
            assertEquals(start, bounds(WorkspaceTestTags.primeObject(SHAPE)).top.value, 0.5f, "the ruler took the drag")

            // The band is now 200 px lower, so the finger lands on the page and scrolls it.
            scrollFrom(beside)
            assertEquals(80f, start - bounds(WorkspaceTestTags.primeObject(SHAPE)).top.value, 1f)
        }

    @Test
    fun aFingerTapOnTheDialTurnsARulerShownAfterThePageOpened() = runDesktopComposeUiTest(width = 1400, height = 900) {
        setCanvas(withShape().toggleInkTool(InkTool.Pen).copy(activeTab = RibbonTab.Draw))
        showRulerOnAPageInUse()
        val centre = rulerCentre()
        val start = bounds(WorkspaceTestTags.primeObject(SHAPE)).top.value

        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput { click(centre) }

        // Turned an eighth, the band no longer lies under this point on its old line: the page scrolls.
        scrollFrom(centre + Offset(250f, 0f))
        assertEquals(80f, start - bounds(WorkspaceTestTags.primeObject(SHAPE)).top.value, 1f)
    }

    /** A finger scrolls the page first, then the ribbon shows the ruler. */
    private fun ComposeUiTest.showRulerOnAPageInUse() {
        scrollFrom(rulerCentre())
        onNodeWithTag(DrawRibbonTags.RulerTool).performClick()
    }

    /** A new ruler is centred in the page's viewport, which is the canvas node itself. */
    private fun ComposeUiTest.rulerCentre(): Offset = bounds(WorkspaceTestTags.PageCanvas).let {
        Offset(it.width.value / 2, it.height.value / 2)
    }

    /** An 80 px finger scroll; under an armed pen the page follows from the first move. */
    private fun ComposeUiTest.scrollFrom(point: Offset) {
        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput {
            down(point)
            repeat(8) { moveBy(Offset(0f, -10f), delayMillis = 30) }
            advanceEventTime(300)
            up()
        }
    }

    @Test
    fun aSecondFingerCancelsAShapeEvenBeforeThePinchMoves() = runDesktopComposeUiTest(width = 1400, height = 900) {
        var observed = withShape().toggleShapeTool()
        val original = observed.selectedPage!!.document
        setCanvas(observed, input = InputSettings(drawWithFinger = true), onState = { observed = it })
        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput {
            down(0, Offset(650f, 550f))
            moveBy(0, Offset(80f, 40f), delayMillis = 100)
            down(1, Offset(850f, 550f))
            up(1)
            up(0)
        }
        runOnIdle { assertEquals(original, observed.selectedPage!!.document, "the interrupted shape was discarded") }
    }

    @Test
    fun aSecondFingerCancelsALassoWithoutSelectingAnything() = runDesktopComposeUiTest(width = 1400, height = 900) {
        var observed = withShape().copy(objectLassoArmed = true)
        setCanvas(observed, input = InputSettings(drawWithFinger = true), onState = { observed = it })
        val shape = bounds(WorkspaceTestTags.primeObject(SHAPE))
        val start = Offset(shape.left.value - 30f, shape.top.value - 30f) - canvasOrigin()
        val end = Offset(shape.right.value + 30f, shape.bottom.value + 30f) - canvasOrigin()
        onNodeWithTag(WorkspaceTestTags.PageCanvas).performTouchInput {
            down(0, start)
            moveTo(0, Offset(end.x, start.y), delayMillis = 50)
            moveTo(0, end, delayMillis = 50)
            down(1, end + Offset(50f, 0f))
            up(1)
            moveTo(0, Offset(start.x, end.y), delayMillis = 50)
            moveTo(0, start, delayMillis = 50)
            up(0)
        }
        runOnIdle { assertTrue(observed.selectedObjectIds.isEmpty(), "the interrupted lasso was discarded") }
    }

    private fun ComposeUiTest.setCanvas(
        initial: WorkspaceState,
        input: InputSettings = InputSettings(),
        onState: (WorkspaceState) -> Unit = {},
        onView: (ViewSettings) -> Unit = {},
    ) {
        setContent {
            touchSlop = LocalViewConfiguration.current.touchSlop
            var state by remember { mutableStateOf(initial) }
            var view by remember { mutableStateOf(ViewSettings()) }
            ViveNotesTheme(darkTheme = true) {
                WorkspaceScreen(state = state, onStateChange = { state = it(state); onState(state) },
                    viewSettings = view, onViewSettingsChange = { view = it; onView(it) },
                    inputSettings = input)
            }
        }
    }

    /**
     * A touchpad pinch at [cursor], as the desktop app hands one to the scene: scrolls by nothing that
     * carry it, one step a frame, as a touchpad reports them.
     */
    @OptIn(InternalTestApi::class, InternalComposeUiApi::class)
    private fun DesktopComposeUiTest.touchpadPinch(cursor: Offset, steps: List<Float>) {
        fun send(pinch: TouchpadPinch) {
            runOnUiThread { scene.sendPointerEvent(PointerEventType.Scroll, cursor, nativeEvent = pinch) }
            waitForIdle()
        }
        send(TouchpadPinch(TouchpadPinch.Phase.Begin))
        steps.forEach { send(TouchpadPinch(TouchpadPinch.Phase.Update, it)) }
        send(TouchpadPinch(TouchpadPinch.Phase.End))
    }

    private fun ComposeUiTest.bounds(tag: String): DpRect = onNodeWithTag(tag).getBoundsInRoot()

    private fun ComposeUiTest.canvasOrigin(): Offset = bounds(WorkspaceTestTags.PageCanvas).let {
        Offset(it.left.value, it.top.value)
    }

    private fun DpRect.centre() = Offset((left.value + right.value) / 2, (top.value + bottom.value) / 2)

    private fun withShape(vararg more: Outline): WorkspaceState {
        val base = WorkspaceState.demo()
        val id = base.selectedPageId
        val shape = Outline.Shape(id = SHAPE, x = 300f, y = 350f)
        return base.copy(notebooks = base.notebooks.map { notebook ->
            notebook.copy(sections = notebook.sections.map { section ->
                section.copy(pages = section.pages.map { page ->
                    if (page.id == id) page.copy(document = page.document.copy(
                        outlines = page.document.outlines + shape + more)) else page
                })
            })
        })
    }

    private companion object {
        const val SHAPE = "touch-shape"
        const val TABLE = "touch-table"
    }
}
