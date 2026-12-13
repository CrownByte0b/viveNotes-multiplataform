package com.vivenotes.workspace

import com.vivenotes.data.LassoSettings
import com.vivenotes.model.*
import com.vivenotes.model.ink.InkSample
import kotlin.test.*

/** Android 77b1894's `LassoSelectionFilterTest`, on the desktop's selection: what the lasso's switches let it pick up. */
class LassoFilterTest {
    private fun objects() = listOf(
        Outline.Shape("shape", x = 20f, y = 200f, width = 40f, height = 40f),
        newTable(2, 2, x = 100f, y = 200f).copy(id = "table"),
        Outline.Text("text", x = 400f, y = 200f, width = 120f, blocks = listOf(Block.of("Notes"))),
        Outline.Image("image", x = 550f, y = 200f, width = 50f, height = 50f, attachmentId = "picture"),
        Outline.Equation("equation", x = 650f, y = 200f, width = 60f, height = 40f, latex = "x"),
        Outline.Graph("graph", x = 750f, y = 200f, width = 100f, height = 100f, expression = "x"),
    )

    private fun workspace(outlines: List<Outline> = objects()): WorkspaceState {
        val state = WorkspaceState.demo()
        return state.updatePage(state.selectedPageId) { it.copy(document = PageDoc(outlines = outlines)) }
    }

    /** The lasso in hand with [settings], drawn round [left]..[right] x [top]..[bottom]. */
    private fun WorkspaceState.lasso(settings: LassoSettings = LassoSettings(), left: Float = 0f, top: Float = 180f,
                                     right: Float = 900f, bottom: Float = 450f): WorkspaceState =
        toggleObjectLasso().setLassoSettings(settings).selectObjectsInLasso(listOf(InkSample(left, top),
            InkSample(right, top), InkSample(right, bottom), InkSample(left, bottom), InkSample(left, top)))

    private val WorkspaceState.held get() = selectedObjectIds + selectedTextOutlineIds

    @Test
    fun defaultsSelectEveryKindAndEachSwitchExcludesOnlyItsCategory() {
        val all = setOf("shape", "table", "text", "image", "equation", "graph")
        assertEquals(all, workspace().lasso().held)
        assertEquals(all - "shape", workspace().lasso(LassoSettings(shapes = false)).held)
        assertEquals(all - "text", workspace().lasso(LassoSettings(text = false)).held)
        assertEquals(all - "table", workspace().lasso(LassoSettings(tables = false)).held)
        assertEquals(setOf("shape", "table", "text"), workspace().lasso(LassoSettings(objects = false)).held)
    }

    @Test
    fun everySwitchCanBeOff() {
        val none = workspace().lasso(LassoSettings(false, false, false, false, false))
        assertTrue(none.held.isEmpty())
        assertNull(none.selectedInk)
    }

    /** The switches are the lasso's: the pointer's rectangle and clicks pick up every kind. */
    @Test
    fun theSwitchesApplyOnlyWhileTheLassoIsInHand() {
        val off = workspace().setLassoSettings(LassoSettings(false, false, false, false, false))
        assertEquals(setOf("shape", "table", "image", "equation", "graph"), off.selectObjectsInRect(0f, 180f, 900f, 450f).selectedObjectIds)
        assertEquals(setOf("image"), off.selectObject("image").selectedObjectIds)
    }

    @Test
    fun aClickWithTheLassoSkipsAnExcludedKind() {
        val lasso = workspace().toggleObjectLasso().setLassoSettings(LassoSettings(objects = false))
        assertTrue(lasso.selectObject("image").held.isEmpty())
        assertEquals(setOf("shape"), lasso.selectObject("shape").selectedObjectIds)
    }

    @Test
    fun mixedGroupExpansionCannotBringExcludedKindsBack() {
        val grouped = workspace().selectObjectsInRect(0f, 180f, 900f, 450f).toggleSelectionGroup().selectPointer()
        val filter = LassoSettings(text = false, objects = false)
        // Round the shape alone: the group brings the table, which is allowed, and nothing else.
        val selected = grouped.lasso(filter, 15f, 195f, 65f, 245f)
        assertEquals(setOf("shape", "table"), selected.selectedObjectIds)
        assertTrue(selected.selectedTextOutlineIds.isEmpty())
        // A click on a member the same.
        assertEquals(setOf("shape", "table"), grouped.toggleObjectLasso().setLassoSettings(filter).selectObject("shape").held)
    }

    @Test
    fun anExcludedUnlockedObjectDoesNotPreventPickingUpALockedShape() {
        val outlines = objects().map { if (it.id == "shape") it.withLockGroup("locked") else it }
            .filter { it.id == "shape" || it.id == "image" }
            .map { if (it.id == "image") (it as Outline.Image).copy(x = 100f) else it }
        val selected = workspace(outlines).lasso(LassoSettings(objects = false), 0f, 180f, 300f, 300f)
        assertEquals(setOf("shape"), selected.selectedObjectIds)
        assertTrue(selected.selectedObjectsLocked)
    }

    /** A new filter applies to the next selection: one made with the old filter is put down. */
    @Test
    fun changingTheSwitchesPutsDownWhatTheLassoHolds() {
        val held = workspace().lasso()
        assertTrue(held.held.isNotEmpty())
        assertEquals(held.held, held.setLassoSettings(LassoSettings()).held, "an unchanged filter keeps it")
        val changed = held.setLassoSettings(LassoSettings(objects = false))
        assertTrue(changed.held.isEmpty())
        assertEquals(LassoSettings(objects = false), changed.inkSettings.lasso)
    }
}
