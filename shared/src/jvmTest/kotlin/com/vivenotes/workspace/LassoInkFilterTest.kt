package com.vivenotes.workspace

import com.vivenotes.data.LassoSettings
import com.vivenotes.ink.InkPageReader
import com.vivenotes.ink.selectionLine
import com.vivenotes.model.Outline
import com.vivenotes.model.PageDoc
import com.vivenotes.model.ink.InkSample
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Android 77b1894: the lasso's Ink switch, on real ink, directly and through a mixed group. */
class LassoInkFilterTest {
    private val base = WorkspaceState.demo()
    private val pageId = base.selectedPageId

    /** Ink 10..110 at y 200, grouped with a shape at 20..60 x 300..340. */
    private fun workspace(settings: LassoSettings): WorkspaceState {
        val ink = InkPageReader.read(pageId, listOf(selectionLine(pageId = pageId, group = "mixed")), emptyList(), emptyList())
        val shape = Outline.Shape("shape", x = 20f, y = 300f, width = 40f, height = 40f, groupId = "mixed")
        return base.updatePage(pageId) { it.copy(document = PageDoc(outlines = listOf(shape)), ink = ink) }
            .toggleObjectLasso().setLassoSettings(settings)
    }

    private fun WorkspaceState.lasso(left: Float, top: Float, right: Float, bottom: Float) = selectObjectsInLasso(listOf(
        InkSample(left, top), InkSample(right, top), InkSample(right, bottom), InkSample(left, bottom), InkSample(left, top)))

    @Test
    fun theInkSwitchKeepsInkOutOfALoopRoundIt() {
        assertNotNull(workspace(LassoSettings()).lasso(0f, 180f, 130f, 220f).selectedInk)
        assertNull(workspace(LassoSettings(ink = false)).lasso(0f, 180f, 130f, 220f).selectedInk)
    }

    @Test
    fun disabledInkCannotReenterThroughAMixedGroup() {
        val withInk = workspace(LassoSettings()).lasso(10f, 290f, 70f, 350f)
        assertEquals(setOf("shape"), withInk.selectedObjectIds)
        assertNotNull(withInk.selectedInk, "the group brings its ink along")

        val without = workspace(LassoSettings(ink = false)).lasso(10f, 290f, 70f, 350f)
        assertEquals(setOf("shape"), without.selectedObjectIds)
        assertNull(without.selectedInk)
    }
}
