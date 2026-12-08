package com.vivenotes.ui.canvas

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import com.vivenotes.data.LocalTextClipboard
import com.vivenotes.data.TextClipboard
import com.vivenotes.model.Block
import com.vivenotes.model.Outline
import com.vivenotes.model.PageDoc
import com.vivenotes.model.ink.ShapeKind
import com.vivenotes.model.ink.arms
import com.vivenotes.model.ink.seedSegments
import com.vivenotes.model.ink.vertices
import com.vivenotes.model.newId
import com.vivenotes.model.newTable
import com.vivenotes.richtext.TextSelection
import com.vivenotes.ui.ribbon.draw.TableMenuTags
import com.vivenotes.ui.ribbon.draw.TableTags
import com.vivenotes.ui.shell.WorkspaceScreen
import com.vivenotes.ui.shell.WorkspaceTestTags
import com.vivenotes.ui.theme.ViveNotesTheme
import com.vivenotes.workspace.RibbonTab
import com.vivenotes.workspace.ViewSettings
import com.vivenotes.workspace.WorkspaceState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A right-click on one of an object's handles opens the menu a right-click on the object opens.
 * Handles lie over their object or beside it, so before this the object never saw the press: the
 * move bar, the resize corners, a line's ends, an L's arms, a table's gutter bars and scale knob, a
 * curve's vertices, a selection's corners and a text box's bar and resize handle all did nothing.
 */
@OptIn(ExperimentalTestApi::class)
class HandleMenuTest {

    /** Each kind of shape handle, on the shape it belongs to; none of them moves or resizes it. */
    @Test
    fun aShapesHandlesOpenItsMenu() = runDesktopComposeUiTest(width = 1500, height = 1000) {
        val rectangle = shape(RECTANGLE, ShapeKind.Rectangle, 200f)
        val line = shape(LINE, ShapeKind.Line, 500f)
        val elbow = shape(ELBOW, ShapeKind.L, 800f)
        val state = showWorkspace(workspace(listOf(rectangle, line, elbow)))
        val handles = listOf(
            RECTANGLE to WorkspaceTestTags.objectCorner(RECTANGLE, 3),
            LINE to "workspace-shape-end-$LINE-true",
            ELBOW to elbow.arms().first().let { "workspace-shape-arm-$ELBOW-${it.segmentId}-${it.atEnd}" },
        )

        for ((id, handle) in handles) {
            runOnIdle { state.value = state.value.selectObject(id) }
            onNodeWithTag(handle).performMouseInput { rightClick(center) }
            onNodeWithTag(ObjectMenuTags.Copy).assertIsEnabled().performClick()
            runOnIdle {
                assertEquals(listOf(id), state.value.canvasClipboard.objects.map { it.id }, handle)
                assertEquals(listOf(rectangle, line, elbow), state.value.outlines(), "$handle moved nothing")
            }
        }
    }

    /** The bar, both gutter bars and the scale knob; a right-click on a gutter bar does not hold its row. */
    @Test
    fun aTablesHandlesOpenItsMenuWithoutHoldingARow() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val table = newTable(2, 2, 300f, 300f, inkOnly = true).copy(id = TABLE)
        val state = showWorkspace(workspace(listOf(table)).selectObject(TABLE))
        val handles = listOf(TableTags.Move, TableTags.columnHandle(TABLE, 1), TableTags.rowHandle(TABLE, 1),
            WorkspaceTestTags.objectCorner(TABLE, 3))

        for (handle in handles) {
            onNodeWithTag(handle).performMouseInput { rightClick(center) }
            onNodeWithTag(ObjectMenuTags.Cut).assertIsEnabled()
            onNodeWithTag(ObjectMenuTags.Copy).performClick()
            runOnIdle {
                assertEquals(listOf(TABLE), state.value.canvasClipboard.objects.map { it.id }, handle)
                assertEquals(listOf(table), state.value.outlines(), "$handle changed nothing")
                state.value = state.value.copy(canvasClipboard = state.value.canvasClipboard.copy(objects = emptyList()))
            }
        }
        onNodeWithTag(TableTags.rowHandle(TABLE, 1)).assertIsNotSelected()
        onNodeWithTag(TableTags.columnHandle(TABLE, 1)).assertIsNotSelected()

        // The knob's inner quarter laps the last cell, but a handle is no cell: no row or column commands.
        onNodeWithTag(WorkspaceTestTags.objectCorner(TABLE, 3)).performMouseInput { rightClick(Offset(3f, 3f)) }
        onNodeWithTag(ObjectMenuTags.Cut).assertExists()
        onNodeWithTag(TableMenuTags.Insert).assertDoesNotExist()
        onNodeWithTag(TableMenuTags.DeleteRow).assertDoesNotExist()
    }

    /** A typed table's bar is the table's, not its cell's: it holds the table and gives the object menu. */
    @Test
    fun theBarOfATableBeingTypedInOpensTheTablesMenu() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val table = newTable(2, 2, 300f, 300f, inkOnly = false).copy(id = TABLE)
        val cell = table.rows.first().cells.first()
        val state = showWorkspace(workspace(listOf(table)).focusTextBox(cell.id))
        onNodeWithTag(TableTags.Move).assertExists()

        onNodeWithTag(TableTags.Move).performMouseInput { rightClick(center) }

        runOnIdle { assertEquals(setOf(TABLE), state.value.selectedObjectIds) }
        onNodeWithTag(ObjectMenuTags.Delete).performClick()
        runOnIdle { assertTrue(state.value.outlines().isEmpty()) }
    }

    @Test
    fun aSelectionsCornerOpensTheMenuOfAllOfIt() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val initial = workspace(listOf(shape(RECTANGLE, ShapeKind.Rectangle, 300f), shape(LINE, ShapeKind.Rectangle, 500f)))
            .selectObjectsInRect(250f, 300f, 700f, 500f)
        val state = showWorkspace(initial)

        onNodeWithTag(WorkspaceTestTags.groupCorner(3)).performMouseInput { rightClick(center) }

        onNodeWithTag(ObjectMenuTags.Delete).performClick()
        runOnIdle { assertTrue(state.value.outlines().isEmpty()) }
    }

    /** A curve's vertex handles sit over the view rather than the page; the menu still opens at the pointer. */
    @Test
    fun aCurvesVertexOpensItsMenuWhereItWasClickedWhenZoomed() = runDesktopComposeUiTest(width = 1500, height = 1000) {
        var next = 0
        val curve = Outline.Shape(id = CURVE, kind = ShapeKind.Curve,
            segments = seedSegments(ShapeKind.Curve, 160f, 280f, 400f, 420f) { "curve-${next++}" }).withRecomputedBounds()
        val state = showWorkspace(workspace(listOf(curve)).selectObject(CURVE), zoom = 1.5f)
        val vertex = onNodeWithTag(curveVertexTag(CURVE, 1))

        val clicked = vertex.clickInWindow(Offset(30f, 34f))

        onNodeWithTag(ObjectMenuTags.Cut).assertOpensAt(clicked)
        onNodeWithTag(ObjectMenuTags.Copy).performClick()
        runOnIdle {
            assertEquals(listOf(CURVE), state.value.canvasClipboard.objects.map { it.id })
            assertEquals(curve.vertices(), (state.value.outlines().single() as Outline.Shape).vertices())
        }
    }

    /** A handle on the page's own layer, scaled by the zoom: the menu opens under the pointer, not off it. */
    @Test
    fun aTablesKnobOpensTheMenuWhereItWasClickedWhenZoomed() = runDesktopComposeUiTest(width = 1400, height = 900) {
        // Near the page's left, so the zoomed table still ends inside the window.
        val table = newTable(2, 2, 40f, 200f, inkOnly = true).copy(id = TABLE)
        showWorkspace(workspace(listOf(table)).selectObject(TABLE), zoom = 1.5f)

        val clicked = onNodeWithTag(WorkspaceTestTags.objectCorner(TABLE, 3)).clickInWindow(Offset(10f, 12f))

        onNodeWithTag(ObjectMenuTags.Cut).assertOpensAt(clicked)
    }

    /** A drag with the right button held is the menu's, as it is on the object: nothing moves or scales. */
    @Test
    fun aRightButtonDragOnAHandleMovesAndResizesNothing() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val table = newTable(2, 2, 300f, 300f, inkOnly = true).copy(id = TABLE)
        // Its corner inside the window, which the panes leave about 900 px of page.
        val rectangle = shape(RECTANGLE, ShapeKind.Rectangle, 650f)
        val state = showWorkspace(workspace(listOf(table, rectangle)))
        val handles = listOf(
            TABLE to TableTags.Move,
            TABLE to WorkspaceTestTags.objectCorner(TABLE, 3),
            TABLE to TableTags.columnHandle(TABLE, 0),
            RECTANGLE to WorkspaceTestTags.objectCorner(RECTANGLE, 3),
        )

        for ((id, handle) in handles) {
            runOnIdle { state.value = state.value.selectObject(id) }
            onNodeWithTag(handle).performMouseInput {
                moveTo(center)
                press(MouseButton.Secondary)
                moveBy(Offset(60f, 40f))
                moveBy(Offset(60f, 40f))
                release(MouseButton.Secondary)
            }
            assertEquals(1, onAllNodesWithTag(ObjectMenuTags.Cut).fetchSemanticsNodes().size, "$handle opened the menu")
            runOnIdle { assertEquals(listOf(table, rectangle), state.value.outlines(), handle) }
            onNodeWithTag(ObjectMenuTags.Copy).performClick()
        }
    }

    /** The touch screen's right-click on a handle: a finger held still on the bar. */
    @Test
    fun aHeldFingerOnAHandleOpensTheMenu() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val table = newTable(2, 2, 300f, 300f, inkOnly = true).copy(id = TABLE)
        val state = showWorkspace(workspace(listOf(table)).selectObject(TABLE))

        // A gutter bar holds its row on a tap: the finger held there is the menu's, and holds nothing.
        onNodeWithTag(TableTags.rowHandle(TABLE, 0)).performTouchInput { longClick(center) }
        onNodeWithTag(ObjectMenuTags.Copy).performClick()
        onNodeWithTag(TableTags.rowHandle(TABLE, 0)).assertIsNotSelected()

        onNodeWithTag(TableTags.Move).performTouchInput { longClick(center) }

        onNodeWithTag(ObjectMenuTags.Delete).performClick()
        runOnIdle { assertTrue(state.value.outlines().isEmpty()) }
    }

    /** A box nobody is editing: its bar, shown on hover, opens the box's own menu. */
    @Test
    fun aTextBoxsBarOpensTheBoxsMenu() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val state = showWorkspace(workspace(listOf(box())))
        onNodeWithTag(WorkspaceTestTags.textBox(BOX)).performMouseInput { moveTo(center) }

        onNodeWithTag(WorkspaceTestTags.textMoveBar(BOX)).performMouseInput { rightClick(center) }

        onNodeWithTag(TextMenuTags.CopyBox).assertExists()
        onNodeWithTag(TextMenuTags.DeleteBox).performClick()
        runOnIdle { assertTrue(state.value.outlines().isEmpty()) }
    }

    /** The bar and the resize handle of the box being edited keep its selection, so Copy copies it. */
    @Test
    fun aTextBoxsHandlesKeepTheSelectionTheMenuActsOn() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val clipboard = FakeClipboard()
        val box = box()
        val state = showWorkspace(workspace(listOf(box)).focusTextBox(BOX).selectText(TextSelection(0, 4)), clipboard)

        for (handle in listOf(WorkspaceTestTags.textMoveBar(BOX), WorkspaceTestTags.textResizeHandle(BOX))) {
            clipboard.value = null
            onNodeWithTag(handle).performMouseInput { rightClick(center) }
            onNodeWithTag(TextMenuTags.Copy).assertIsEnabled().performClick()
            runOnIdle {
                assertEquals("Move", clipboard.value?.text, handle)
                assertEquals(BOX, state.value.focusedTextOutlineId)
                assertEquals(TextSelection(0, 4), state.value.editorSelection, handle)
                assertEquals(listOf(box), state.value.outlines(), "$handle moved nothing")
            }
        }
    }

    /** A box in a selection of several: its bar lies over the selection's frame, and opens the frame's menu. */
    @Test
    fun aSelectedTextBoxsBarOpensTheSelectionsMenu() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val initial = workspace(listOf(box(), shape(RECTANGLE, ShapeKind.Rectangle, 800f)))
            .selectObjectsInRect(250f, 300f, 1000f, 600f)
        assertEquals(setOf(BOX), initial.selectedTextOutlineIds)
        assertEquals(setOf(RECTANGLE), initial.selectedObjectIds)
        val state = showWorkspace(initial)

        onNodeWithTag(WorkspaceTestTags.textMoveBar(BOX)).performMouseInput { rightClick(center) }

        onNodeWithTag(TextMenuTags.CopyBox).assertDoesNotExist()
        onNodeWithTag(ObjectMenuTags.Delete).performClick()
        runOnIdle { assertTrue(state.value.outlines().isEmpty()) }
    }

    private fun SemanticsNodeInteraction.clickInWindow(at: Offset): Offset {
        val clicked = fetchSemanticsNode().positionInWindow + at
        performMouseInput { rightClick(at) }
        return clicked
    }

    /** The menu's first row starts by the pointer: below and right of it, as a menu opens from a point. */
    private fun SemanticsNodeInteraction.assertOpensAt(clicked: Offset): SemanticsNodeInteraction {
        val row = fetchSemanticsNode().boundsInWindow
        assertTrue(row.left - clicked.x in -1f..MENU_SLACK && row.top - clicked.y in -1f..MENU_SLACK,
            "the menu opened at ${row.topLeft}, the click was at $clicked")
        return this
    }

    private fun box() = Outline.Text(id = BOX, x = 300f, y = 400f, width = 400f, blocks = listOf(Block.of("Move me")))

    private fun shape(id: String, kind: ShapeKind, x: Float) = Outline.Shape(id = id, kind = kind,
        segments = seedSegments(kind, x, 350f, x + 120f, 430f, nextId = ::newId)).withRecomputedBounds()

    private fun workspace(outlines: List<Outline>): WorkspaceState {
        val base = WorkspaceState.demo().copy(activeTab = RibbonTab.Draw)
        return base.updatePage(base.selectedPageId) { it.copy(document = PageDoc(outlines = outlines)) }.clearCanvasFocus()
    }

    private fun WorkspaceState.outlines(): List<Outline> = selectedPage!!.document.outlines

    private fun ComposeUiTest.showWorkspace(
        initial: WorkspaceState,
        clipboard: TextClipboard = FakeClipboard(),
        zoom: Float = 1f,
    ): MutableState<WorkspaceState> {
        val state = mutableStateOf(initial)
        setContent {
            ViveNotesTheme {
                CompositionLocalProvider(LocalTextClipboard provides clipboard) {
                    WorkspaceScreen(state = state.value, onStateChange = { state.value = it(state.value) },
                        viewSettings = ViewSettings(zoom = zoom))
                }
            }
        }
        return state
    }

    private class FakeClipboard : TextClipboard {
        var value: AnnotatedString? = null
        override fun getText(): AnnotatedString? = value
        override fun setText(annotatedString: AnnotatedString) { value = annotatedString }
    }

    private companion object {
        const val RECTANGLE = "handle-rectangle"
        const val LINE = "handle-line"
        const val ELBOW = "handle-elbow"
        const val CURVE = "handle-curve"
        const val TABLE = "handle-table"
        const val BOX = "handle-box"
        /** The menu's own padding and its first row's inset, in pixels at the tests' density. */
        const val MENU_SLACK = 24f
    }
}
