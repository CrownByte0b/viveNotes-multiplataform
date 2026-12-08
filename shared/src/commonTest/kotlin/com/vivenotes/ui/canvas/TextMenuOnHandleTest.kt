package com.vivenotes.ui.canvas

import androidx.compose.ui.geometry.Offset
import com.vivenotes.model.Block
import com.vivenotes.model.Outline
import com.vivenotes.model.PageDoc
import com.vivenotes.richtext.TextSelection
import com.vivenotes.workspace.WorkspaceState
import kotlin.test.Test
import kotlin.test.assertEquals

/** The text box menu a right-click on the box's bar or resize handle opens, which no caret is read from. */
class TextMenuOnHandleTest {
    private val box = Outline.Text(id = "box", x = 200f, y = 300f, width = 400f, blocks = listOf(Block.of("Hello world")))
    private val other = Outline.Text(id = "other", x = 200f, y = 600f, width = 400f, blocks = listOf(Block.of("Elsewhere")))
    private val at = Offset(40f, -8f)

    private fun page(): WorkspaceState {
        val demo = WorkspaceState.demo()
        return demo.updatePage(demo.selectedPageId) { it.copy(document = PageDoc(outlines = listOf(box, other))) }
            .clearCanvasFocus()
    }

    @Test
    fun theBoxBeingEditedKeepsItsSelection() {
        val request = textMenuOnHandle(box.id, at, page().focusTextBox(box.id).selectText(TextSelection(0, 5)))

        assertEquals(TextMenuRequest(box.id, at, TextSelection(0, 5)), request)
    }

    @Test
    fun theBoxBeingEditedKeepsItsCaret() {
        val request = textMenuOnHandle(box.id, at, page().focusTextBox(box.id).selectText(TextSelection(7)))

        assertEquals(TextSelection(7), request.selection)
    }

    /** Neither a box nobody edits nor one beside the box being edited takes that box's selection. */
    @Test
    fun aBoxNotBeingEditedOpensOnItsStart() {
        assertEquals(TextSelection(0), textMenuOnHandle(box.id, at, page()).selection)
        assertEquals(TextSelection(0),
            textMenuOnHandle(box.id, at, page().focusTextBox(other.id).selectText(TextSelection(2, 6))).selection)
    }
}
