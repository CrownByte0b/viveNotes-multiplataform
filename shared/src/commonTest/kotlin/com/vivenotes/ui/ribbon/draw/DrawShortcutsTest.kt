package com.vivenotes.ui.ribbon.draw

import com.vivenotes.workspace.DrawPlacementTool
import com.vivenotes.workspace.FilePaneState
import com.vivenotes.workspace.InkTool
import com.vivenotes.workspace.NotebookTransferState
import com.vivenotes.workspace.PageContent
import com.vivenotes.workspace.RibbonTab
import com.vivenotes.workspace.ShortcutAction
import com.vivenotes.workspace.WorkspaceState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * What the Draw tab's shortcuts leave in hand (issue #34). Pen / eraser, Next pen, the named pens
 * and the fixed tools are ported from Android's `StylusButtonTest`, whose rules
 * (`StylusAction.toolFrom`) the keys follow; the rest is the desktop ribbon's.
 */
class DrawShortcutsTest {

    // --- the pen/eraser toggle, which is a rule and not a tool (Android) ----------------------

    @Test
    fun aPenInHandReachesForTheEraser() {
        assertEquals("Eraser", hand(press(ShortcutAction.PenOrEraser, from("Pen 1"))))
    }

    /** Any pen, not just the first — the button is about writing versus erasing. */
    @Test
    fun theSecondAndThirdPensAlsoReachForTheEraser() {
        assertEquals("Eraser", hand(press(ShortcutAction.PenOrEraser, from("Pen 2"))))
        assertEquals("Eraser", hand(press(ShortcutAction.PenOrEraser, from("Pen 3"))))
    }

    @Test
    fun anEraserInHandReachesBackForPenOneBeforeAnyOtherPen() {
        assertEquals("Pen 1", hand(press(ShortcutAction.PenOrEraser, from("Eraser"))))
    }

    /** Writing in pen 2, erasing, and pressing again carries on in pen 2 — not pen 1. */
    @Test
    fun anEraserInHandReachesBackForTheLastPen() {
        assertEquals("Pen 2", hand(press(ShortcutAction.PenOrEraser, from("Eraser", lastPen = 1))))
        assertEquals("Pen 3", hand(press(ShortcutAction.PenOrEraser, from("Eraser", lastPen = 2))))
    }

    /** Every other tool arms the last pen, the empty hand included. */
    @Test
    fun everyOtherToolArmsTheLastPen() {
        EveryTool.filterNot { it.startsWith("Pen") || it == "Eraser" }.forEach { tool ->
            assertEquals("Pen 1", hand(press(ShortcutAction.PenOrEraser, from(tool))), "from $tool")
            assertEquals("Pen 3", hand(press(ShortcutAction.PenOrEraser, from(tool, lastPen = 2))), "from $tool")
        }
    }

    /** Pressed twice from any pen, you are back where you started. */
    @Test
    fun theToggleTogglesRatherThanLatching() {
        (0 until 3).forEach { index ->
            val once = press(ShortcutAction.PenOrEraser, from("Pen ${index + 1}", lastPen = index))
            val twice = press(ShortcutAction.PenOrEraser, once)
            assertEquals("Eraser", hand(once))
            assertEquals("Pen ${index + 1}", hand(twice))
        }
    }

    // --- cycling the pens, the other rule (Android) --------------------------------------------

    @Test
    fun cyclingWalksThePensAndWraps() {
        assertEquals("Pen 2", hand(press(ShortcutAction.NextPen, from("Pen 1"))))
        assertEquals("Pen 3", hand(press(ShortcutAction.NextPen, from("Pen 2"))))
        assertEquals("Pen 1", hand(press(ShortcutAction.NextPen, from("Pen 3"))))
    }

    /** From anything that is not a pen, cycling picks the pen up rather than skipping to pen 2. */
    @Test
    fun cyclingFromAnythingElseArrivesAtPenOne() {
        EveryTool.filterNot { it.startsWith("Pen") }.forEach { tool ->
            assertEquals("Pen 1", hand(press(ShortcutAction.NextPen, from(tool, lastPen = 2))), "from $tool")
        }
    }

    // --- the fixed tools ---------------------------------------------------------------------------

    /** A named pen arms that pen from anywhere, including from itself (Android). */
    @Test
    fun aNamedPenArmsThatPen() {
        assertEquals("Pen 1", hand(press(ShortcutAction.Pen1, from("Eraser"))))
        assertEquals("Pen 2", hand(press(ShortcutAction.Pen2, from("Pen 2"))))
        assertEquals("Pen 3", hand(press(ShortcutAction.Pen3, from("Text"))))
    }

    /** Android's highlighter, eraser and lasso, and the desktop ribbon's other tools, from every tool. */
    @Test
    fun theFixedToolsAreReachedFromEveryTool() {
        mapOf(
            ShortcutAction.Highlighter to "Highlighter",
            ShortcutAction.Eraser to "Eraser",
            ShortcutAction.Lasso to "Lasso",
            ShortcutAction.LaserPointer to "Laser",
            ShortcutAction.InsertSpace to "InsertSpace",
            ShortcutAction.Shape to "Shape",
            ShortcutAction.Table to "Table",
        ).forEach { (action, expected) ->
            EveryTool.forEach { tool ->
                assertEquals(expected, hand(press(action, from(tool))), "$action from $tool")
            }
        }
    }

    /**
     * Pressed again, a key keeps its tool, as a second click on its ribbon button does: the Lasso and
     * Shape buttons would put theirs down, but a key that did would leave a tablet's express key
     * guessing. Nothing changes, so a selection made with the tool stays.
     */
    @Test
    fun pressingAToolsKeyAgainKeepsItAndChangesNothing() {
        mapOf(
            ShortcutAction.Pen2 to "Pen 2", ShortcutAction.Highlighter to "Highlighter",
            ShortcutAction.LaserPointer to "Laser", ShortcutAction.Eraser to "Eraser",
            ShortcutAction.Lasso to "Lasso", ShortcutAction.InsertSpace to "InsertSpace",
            ShortcutAction.Shape to "Shape", ShortcutAction.Table to "Table",
        ).forEach { (action, tool) ->
            val held = from(tool)
            assertSame(held, held.pickUpDrawTool(action), "$action with $tool in hand")
        }
    }

    /** The Ruler shows and hides as its button does, and the pen stays in hand under it. */
    @Test
    fun theRulerShowsAndHidesWithThePenStillInHand() {
        val shown = press(ShortcutAction.Ruler, from("Pen 2"))
        assertTrue(shown.rulerVisible)
        assertEquals("Pen 2", hand(shown))
        val hidden = press(ShortcutAction.Ruler, shown)
        assertFalse(hidden.rulerVisible)
        assertEquals("Pen 2", hand(hidden))
    }

    /** From another tab the Draw tab comes forward, so the tool in hand is the one lit, as on Android. */
    @Test
    fun aKeyFromAnotherTabShowsTheDrawTab() {
        RibbonTab.entries.filter { it != RibbonTab.Draw }.forEach { tab ->
            val start = WorkspaceState.demo().selectRibbonTab(tab).let { if (tab == RibbonTab.Document) it.toggleTextTool() else it }
            val eraser = press(ShortcutAction.Eraser, start)
            assertEquals(RibbonTab.Draw, eraser.activeTab, "from $tab")
            assertEquals("Eraser", hand(eraser), "from $tab")
            assertFalse(eraser.textToolArmed)
        }
        val ruler = press(ShortcutAction.Ruler, WorkspaceState.demo())
        assertEquals(RibbonTab.Draw, ruler.activeTab)
        assertTrue(ruler.rulerVisible)
    }

    /** Where the ribbon's buttons are off, the keys do nothing and leave the key to others. */
    @Test
    fun nothingIsPickedUpWhereTheDrawTabsToolsAreOff() {
        val ready = from("Pen 1")
        val unreadable = ready.updatePageContent(PageContent.Unreadable)
        val loading = ready.updatePage(ready.selectedPageId) { it.copy(inkReady = false) }
        val moving = ready.copy(notebookTransfer = NotebookTransferState(running = true))
        val busy = ready.copy(filePane = FilePaneState(busy = true))
        listOf(unreadable, loading, moving, busy).forEach { state ->
            assertFalse(state.drawToolsEnabled)
            ShortcutAction.entries.filter { it.isDrawTool }.forEach { action ->
                assertNull(state.pickUpDrawTool(action), "$action")
            }
        }
        assertTrue(ready.drawToolsEnabled)
    }

    @Test
    fun everyDrawShortcutPicksSomethingUpAndNoOtherShortcutDoes() {
        ShortcutAction.entries.forEach { action ->
            val after = from("None").pickUpDrawTool(action)
            if (action.isDrawTool) assertTrue(after != null && (hand(after) != "None" || after.rulerVisible), "$action")
            else assertNull(after, "$action is not a Draw tool")
        }
    }

    private fun press(action: ShortcutAction, state: WorkspaceState): WorkspaceState =
        requireNotNull(state.pickUpDrawTool(action)) { "$action picked nothing up" }

    private fun WorkspaceState.updatePageContent(content: PageContent) = updatePage(selectedPageId) { it.copy(content = content) }

    private companion object {
        /** One of each, so a rule that forgets a tool fails here rather than on the tablet. */
        val EveryTool = listOf("Pen 1", "Pen 2", "Pen 3", "Highlighter", "Laser", "Eraser", "Shape", "Table",
            "InsertSpace", "Lasso", "Text", "None")

        /** The Draw tab with [tool] in hand, Pen [lastPen] + 1 the last pen held. */
        fun from(tool: String, lastPen: Int = 0): WorkspaceState {
            val draw = WorkspaceState.demo().selectRibbonTab(RibbonTab.Draw).selectInkTool(InkTool.Pen, lastPen).selectPointer()
            val held = when (tool) {
                "Pen 1", "Pen 2", "Pen 3" -> draw.selectInkTool(InkTool.Pen, tool.last().digitToInt() - 1)
                "Highlighter" -> draw.selectInkTool(InkTool.Highlighter)
                "Laser" -> draw.selectInkTool(InkTool.Laser)
                "Eraser" -> draw.selectInkTool(InkTool.Eraser)
                "Shape" -> draw.toggleShapeTool()
                "Table" -> draw.selectDrawPlacement(DrawPlacementTool.Table)
                "InsertSpace" -> draw.selectDrawPlacement(DrawPlacementTool.InsertSpace)
                "Lasso" -> draw.toggleObjectLasso()
                "Text" -> draw.toggleTextTool()
                else -> draw
            }
            check(hand(held) == tool) { "could not hold $tool: ${hand(held)}" }
            return held
        }

        /** The tool in hand, named as [EveryTool] names it. */
        fun hand(state: WorkspaceState): String = with(state) {
            when {
                inkTool == InkTool.Pen -> "Pen ${activePenIndex + 1}"
                inkTool != null -> inkTool!!.name
                objectLassoArmed -> "Lasso"
                shapeToolArmed -> "Shape"
                drawPlacement != null -> drawPlacement!!.name
                textToolArmed -> "Text"
                else -> "None"
            }
        }
    }
}
