package com.vivenotes.workspace

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KeyBindingsTest {
    private val ctrlZ = KeyChord(ShortcutKey.Z, ctrl = true)
    private val ctrlR = KeyChord(ShortcutKey.R, ctrl = true)
    private val ctrlShiftZ = KeyChord(ShortcutKey.Z, ctrl = true, shift = true)
    private val ctrlK = KeyChord(ShortcutKey.K, ctrl = true)
    private val ctrlC = KeyChord(ShortcutKey.C, ctrl = true)

    /** One chord, one command: the table's defaults must never have to choose between two. */
    @Test
    fun defaultChordsAreDistinctAndUsable() {
        val all = ShortcutAction.entries.flatMap { it.defaults }
        assertEquals(all.size, all.toSet().size, "a default chord runs two commands")
        assertTrue(ShortcutAction.entries.all { action -> action.defaults.all(action::accepts) })
        assertTrue(ShortcutAction.entries.all { it.defaults.isNotEmpty() })
    }

    /** Android's table, plus the desktop's own redo and the clipboard, select-all and Select tool keys. */
    @Test
    fun defaultsMatchAndroidAndTheDesktop() {
        val shown = ShortcutAction.entries.associateWith { KeyBindings.Default.primary(it)?.label }
        assertEquals("Ctrl+N", shown[ShortcutAction.NewPage])
        assertEquals("Ctrl+Z", shown[ShortcutAction.Undo])
        assertEquals("Ctrl+R", shown[ShortcutAction.Redo])
        assertEquals("Ctrl+=", shown[ShortcutAction.ZoomIn])
        assertEquals("Ctrl+−", shown[ShortcutAction.ZoomOut])
        assertEquals("Ctrl+0", shown[ShortcutAction.ActualSize])
        assertEquals("Ctrl+B", shown[ShortcutAction.Bold])
        assertEquals("Tab", shown[ShortcutAction.Indent])
        assertEquals("Shift+Tab", shown[ShortcutAction.Outdent])
        assertEquals("Ctrl+Enter", shown[ShortcutAction.ExitList])
        assertEquals(ShortcutAction.ExitList,
            KeyBindings.Default.actionFor(KeyChord(ShortcutKey.NumPadEnter, ctrl = true)))
        assertEquals("Ctrl+Shift+V", shown[ShortcutAction.PastePlainText])
        assertEquals("Esc", shown[ShortcutAction.SelectTool])
        assertEquals("I", shown[ShortcutAction.TextTool])
        assertEquals("Delete", shown[ShortcutAction.DeleteSelection])
        assertEquals(ShortcutAction.Redo, KeyBindings.Default.actionFor(ctrlShiftZ))
        assertEquals(ShortcutAction.ZoomIn,
            KeyBindings.Default.actionFor(KeyChord(ShortcutKey.NumPadAdd, ctrl = true)))
        assertEquals(listOf("Pages", "Edit", "View", "Tools", "Draw", "Formatting", "Paragraph"),
            ShortcutAction.groups.map { it.first })
    }

    /**
     * Issue #34: the Draw tab's tools on bare keys, for a tablet's express keys as much as for the
     * keyboard. They run only where a letter types nothing, a held key picks the tool up once, and
     * each can be given any key, a letter alone included.
     */
    @Test
    fun theDrawToolsHaveBareKeysThatRunOnlyWhereNothingTypes() {
        val draw = mapOf(
            ShortcutAction.PenOrEraser to "X", ShortcutAction.NextPen to "C",
            ShortcutAction.Pen1 to "1", ShortcutAction.Pen2 to "2", ShortcutAction.Pen3 to "3",
            ShortcutAction.Highlighter to "H", ShortcutAction.LaserPointer to "K", ShortcutAction.Eraser to "E",
            ShortcutAction.Lasso to "L", ShortcutAction.InsertSpace to "V", ShortcutAction.Shape to "S",
            ShortcutAction.Table to "G", ShortcutAction.Ruler to "R",
        )
        assertEquals(draw.keys.toList(), ShortcutAction.entries.filter { it.isDrawTool })
        assertEquals(draw.keys.toList(), ShortcutAction.groups.single { it.first == "Draw" }.second)
        assertEquals(listOf("Pen / eraser", "Next pen", "Pen 1", "Pen 2", "Pen 3", "Highlighter", "Laser pointer",
            "Eraser", "Lasso select", "Insert Space", "Shape", "Table", "Ruler"), draw.keys.map { it.label })
        draw.forEach { (action, key) ->
            val chord = KeyBindings.Default.primary(action)!!
            assertEquals(key, chord.label)
            assertEquals(ShortcutScope.OutsideText, action.scope)
            assertFalse(action.repeatable, "holding $key must not keep switching tools")
            assertEquals(ShortcutDecision.Run(action), KeyBindings.Default.decide(chord, ShortcutScope.OutsideText))
            assertEquals(ShortcutDecision.Swallow, KeyBindings.Default.decide(chord, ShortcutScope.OutsideText, repeat = true))
            ShortcutScope.entries.filter { it != ShortcutScope.OutsideText }.forEach { scope ->
                assertEquals(ShortcutDecision.Pass, KeyBindings.Default.decide(chord, scope), "$key at $scope")
            }
            assertTrue(action.accepts(KeyChord(ShortcutKey.Q)))
            assertTrue(action.accepts(KeyChord(ShortcutKey.F9)))
        }
        // The numpad's digits pick up the pens as well, with Num Lock on.
        assertEquals(ShortcutAction.Pen1, KeyBindings.Default.actionFor(KeyChord(ShortcutKey.NumPad1)))
        assertEquals(ShortcutAction.Pen2, KeyBindings.Default.actionFor(KeyChord(ShortcutKey.NumPad2)))
        assertEquals(ShortcutAction.Pen3, KeyBindings.Default.actionFor(KeyChord(ShortcutKey.NumPad3)))
        assertTrue(ShortcutAction.entries.filterNot { it.isDrawTool }.none { it.group == "Draw" })

        val stored = KeyBindings.of(mapOf(ShortcutAction.Eraser to listOf(KeyChord(ShortcutKey.X))))
        assertEquals(KeyChord(ShortcutKey.X), stored.primary(ShortcutAction.Eraser))
        assertNull(stored.primary(ShortcutAction.PenOrEraser), "X was taken from Pen / eraser")
    }

    @Test
    fun everyChordSurvivesItsStoredForm() {
        for (key in ShortcutKey.entries) {
            for (modifiers in 0 until 16) {
                val chord = KeyChord(key, ctrl = modifiers and 1 != 0, shift = modifiers and 2 != 0,
                    alt = modifiers and 4 != 0, meta = modifiers and 8 != 0)
                assertEquals(chord, KeyChord.decode(chord.encode()))
            }
        }
        assertEquals("Ctrl+Shift+Alt+Super+Equals",
            KeyChord(ShortcutKey.Equals, ctrl = true, shift = true, alt = true, meta = true).encode())
        listOf("", "Ctrl+", "Ctrl+Nope", "Hyper+A", "Ctrl+Ctrl+A", "ctrl+A", "=").forEach {
            assertNull(KeyChord.decode(it), "decoded \"$it\"")
        }
    }

    @Test
    fun onlyFunctionKeysTabEscAndDeleteStandAlone() {
        assertFalse(KeyChord(ShortcutKey.K).usable)
        assertFalse(KeyChord(ShortcutKey.K, shift = true).usable, "Shift+K types a capital")
        assertTrue(KeyChord(ShortcutKey.Delete).usable)
        assertTrue(KeyChord(ShortcutKey.K, alt = true).usable)
        assertTrue(KeyChord(ShortcutKey.K, meta = true).usable)
        assertTrue(KeyChord(ShortcutKey.F5).usable)
        assertTrue(KeyChord(ShortcutKey.F12, shift = true).usable)
        assertTrue(KeyChord(ShortcutKey.Tab).usable)
    }

    /** The Text box tool's I: a key that types is a shortcut only for what never runs where it types. */
    @Test
    fun onlyACommandThatNeverRunsInTextTakesAKeyThatTypes() {
        val t = KeyChord(ShortcutKey.T)
        assertTrue(ShortcutAction.TextTool.accepts(t))
        assertTrue(ShortcutAction.TextTool.accepts(KeyChord(ShortcutKey.T, shift = true)))
        assertTrue(ShortcutAction.TextTool.accepts(ctrlK))
        assertFalse(ShortcutAction.Bold.accepts(t))
        assertFalse(ShortcutAction.NewPage.accepts(t))
        assertFalse(ShortcutAction.SelectTool.accepts(t))
        assertEquals(ShortcutScope.OutsideText, ShortcutAction.TextTool.scope)
        assertEquals("Tools", ShortcutAction.TextTool.group)

        val stored = KeyBindings.of(mapOf(ShortcutAction.TextTool to listOf(t), ShortcutAction.Bold to listOf(KeyChord(ShortcutKey.Q))))
        assertEquals(t, stored.primary(ShortcutAction.TextTool))
        assertEquals(KeyChord(ShortcutKey.B, ctrl = true), stored.primary(ShortcutAction.Bold),
            "a bare letter for Bold is still no shortcut, so that change is ignored")
    }

    @Test
    fun theTextToolRunsOnlyWhereNothingTypes() {
        val i = KeyChord(ShortcutKey.I)
        val bindings = KeyBindings.Default
        assertEquals(ShortcutDecision.Run(ShortcutAction.TextTool), bindings.decide(i, ShortcutScope.OutsideText))
        assertEquals(ShortcutDecision.Swallow, bindings.decide(i, ShortcutScope.OutsideText, repeat = true),
            "holding I must not flick the tool on and off")
        assertEquals(ShortcutDecision.Pass, bindings.decide(i, ShortcutScope.Anywhere))
        assertEquals(ShortcutDecision.Pass, bindings.decide(i, ShortcutScope.Workspace))
        assertEquals(ShortcutDecision.Pass, bindings.decide(i, ShortcutScope.TextBox), "in a text box I is the letter")
        // Nothing else runs where a letter is a shortcut.
        assertEquals(ShortcutDecision.Pass, bindings.decide(ctrlZ, ShortcutScope.OutsideText))
        assertEquals(ShortcutDecision.Pass, bindings.decide(KeyChord(ShortcutKey.Escape), ShortcutScope.OutsideText))
    }

    /** Regression guard: the text field's own Ctrl+C must not come back when the Text box tool takes it. */
    @Test
    fun aTextBoxDefaultGivenToTheTextToolIsUsedUpInATextBox() {
        val textOnCopy = KeyBindings.Default.rebind(ShortcutAction.TextTool, ctrlC)
        assertEquals(ShortcutDecision.Swallow, textOnCopy.decide(ctrlC, ShortcutScope.TextBox))
        assertEquals(ShortcutDecision.Run(ShortcutAction.TextTool), textOnCopy.decide(ctrlC, ShortcutScope.OutsideText))
        assertNull(textOnCopy.actionFor(KeyChord(ShortcutKey.I)), "I runs nothing once the tool moved off it")
        assertEquals(ShortcutDecision.Pass, textOnCopy.decide(ctrlK, ShortcutScope.TextBox))
    }

    @Test
    fun rebindingTakesTheChordFromItsOwner() {
        val bindings = KeyBindings.Default.rebind(ShortcutAction.Undo, ctrlR)
        assertEquals(listOf(ctrlR), bindings.chords(ShortcutAction.Undo))
        // Redo keeps Android's Ctrl+Shift+Z, which is now what it shows.
        assertEquals(ctrlShiftZ, bindings.primary(ShortcutAction.Redo))
        assertTrue(bindings.isCustomized(ShortcutAction.Redo))
        // Ctrl+Z ran Undo alone, and now runs nothing.
        assertNull(bindings.actionFor(ctrlZ))
        assertEquals(ShortcutAction.Redo, KeyBindings.Default.conflict(ShortcutAction.Undo, ctrlR))
        assertNull(KeyBindings.Default.conflict(ShortcutAction.Redo, ctrlR))
        assertNull(KeyBindings.Default.conflict(ShortcutAction.Undo, ctrlK))
    }

    @Test
    fun aDisabledShortcutRunsNothingUntilReset() {
        val disabled = KeyBindings.Default.rebind(ShortcutAction.ZoomIn, null)
        assertNull(disabled.primary(ShortcutAction.ZoomIn))
        assertNull(disabled.actionFor(KeyChord(ShortcutKey.NumPadAdd, ctrl = true)))
        assertEquals(KeyBindings.Default, disabled.reset(ShortcutAction.ZoomIn))
    }

    @Test
    fun resetTakesTheDefaultsBackFromWhoeverHasThem() {
        val moved = KeyBindings.Default.rebind(ShortcutAction.Bold, ctrlZ)
        assertNull(moved.primary(ShortcutAction.Undo))
        val undoBack = moved.reset(ShortcutAction.Undo)
        assertEquals(ctrlZ, undoBack.primary(ShortcutAction.Undo))
        assertNull(undoBack.primary(ShortcutAction.Bold), "Bold loses the chord Undo took back")
        assertEquals(KeyBindings.Default, undoBack.reset(ShortcutAction.Bold))
        assertEquals(KeyBindings.Default, moved.resetAll())
        assertFalse(KeyBindings.Default.isCustomized)
    }

    @Test
    fun givingAShortcutItsOwnDefaultsIsNoChange() {
        val bindings = KeyBindings.Default.rebind(ShortcutAction.NewPage, KeyChord(ShortcutKey.N, ctrl = true))
        assertEquals(KeyBindings.Default, bindings)
        assertTrue(bindings.changes.isEmpty())
    }

    @Test
    fun storedChangesAreCleanedAsTheyAreRead() {
        val bindings = KeyBindings.of(mapOf(
            ShortcutAction.Undo to listOf(ctrlK),
            // Claimed twice: the later action in the table keeps it.
            ShortcutAction.Bold to listOf(ctrlK),
            ShortcutAction.Italic to listOf(KeyChord(ShortcutKey.I)),
            ShortcutAction.NewPage to listOf(KeyChord(ShortcutKey.N, ctrl = true)),
        ))
        assertEquals(ctrlK, bindings.primary(ShortcutAction.Bold))
        assertNull(bindings.primary(ShortcutAction.Undo))
        assertEquals(KeyChord(ShortcutKey.I, ctrl = true), bindings.primary(ShortcutAction.Italic),
            "a bare letter is not a shortcut, so that change is ignored")
        assertFalse(bindings.isCustomized(ShortcutAction.NewPage))
    }

    @Test
    fun eachDispatchPointRunsOnlyItsOwnCommands() {
        val bindings = KeyBindings.Default
        val esc = KeyChord(ShortcutKey.Escape)
        assertEquals(ShortcutDecision.Run(ShortcutAction.SelectTool), bindings.decide(esc, ShortcutScope.Anywhere))
        assertEquals(ShortcutDecision.Pass, bindings.decide(esc, ShortcutScope.Workspace))
        assertEquals(ShortcutDecision.Run(ShortcutAction.Undo), bindings.decide(ctrlZ, ShortcutScope.Workspace))
        assertEquals(ShortcutDecision.Run(ShortcutAction.DeleteSelection),
            bindings.decide(KeyChord(ShortcutKey.Delete), ShortcutScope.Workspace))
        assertEquals(ShortcutDecision.Pass,
            bindings.decide(KeyChord(ShortcutKey.Delete), ShortcutScope.TextBox))
        assertEquals(ShortcutDecision.Pass, bindings.decide(ctrlZ, ShortcutScope.Anywhere))
        // Desktop divergence from Android's Pass, where Ctrl+Z in a text box is the text's own undo:
        // the workspace's history holds the text and its formatting, which the text field's would lose.
        assertEquals(ShortcutDecision.Run(ShortcutAction.Undo), bindings.decide(ctrlZ, ShortcutScope.TextBox))
        assertEquals(ShortcutDecision.Run(ShortcutAction.Copy), bindings.decide(ctrlC, ShortcutScope.TextBox))
        // Desktop divergence from Android's Pass: the canvas copies its selected objects.
        assertEquals(ShortcutDecision.Run(ShortcutAction.Copy), bindings.decide(ctrlC, ShortcutScope.Workspace))
        assertEquals(ShortcutDecision.Pass, bindings.decide(ctrlK, ShortcutScope.TextBox))
    }

    /** Cut, Copy, Paste, Undo and Redo reach the canvas; the rest of the text box's commands stay in it. */
    @Test
    fun onlyTheClipboardAndHistoryTextBoxCommandsAlsoRunOnTheCanvas() {
        val bindings = KeyBindings.Default
        for (action in listOf(ShortcutAction.Cut, ShortcutAction.Copy, ShortcutAction.Paste,
            ShortcutAction.Undo, ShortcutAction.Redo)) {
            assertEquals(ShortcutDecision.Run(action), bindings.decide(bindings.primary(action)!!, ShortcutScope.Workspace))
            assertEquals(ShortcutDecision.Run(action), bindings.decide(bindings.primary(action)!!, ShortcutScope.TextBox))
        }
        for (action in ShortcutAction.entries.filter { it.scope == ShortcutScope.TextBox && !it.alsoOnCanvas }) {
            assertEquals(ShortcutDecision.Pass, bindings.decide(bindings.primary(action)!!, ShortcutScope.Workspace), action.name)
        }
        assertEquals(ShortcutDecision.Pass, bindings.decide(ctrlC, ShortcutScope.Anywhere))
        // A held Ctrl+X cuts once; a held Ctrl+V keeps pasting, as in a text box.
        assertEquals(ShortcutDecision.Swallow,
            bindings.decide(KeyChord(ShortcutKey.X, ctrl = true), ShortcutScope.Workspace, repeat = true))
        assertEquals(ShortcutDecision.Run(ShortcutAction.Paste),
            bindings.decide(KeyChord(ShortcutKey.V, ctrl = true), ShortcutScope.Workspace, repeat = true))
        // Rebound, Copy follows its new chord onto the canvas, and the old one copies nothing there.
        val ctrlShiftC = KeyChord(ShortcutKey.C, ctrl = true, shift = true)
        val moved = bindings.rebind(ShortcutAction.Copy, ctrlShiftC)
        assertEquals(ShortcutDecision.Run(ShortcutAction.Copy), moved.decide(ctrlShiftC, ShortcutScope.Workspace))
        assertEquals(ShortcutDecision.Pass, moved.decide(ctrlC, ShortcutScope.Workspace))
    }

    /** Regression guard: a moved text box command must not fall back to the text field's own copy. */
    @Test
    fun aTextBoxDefaultThatRunsNothingIsUsedUp() {
        val moved = KeyBindings.Default.rebind(ShortcutAction.Copy, KeyChord(ShortcutKey.C, ctrl = true, shift = true))
        assertEquals(ShortcutDecision.Swallow, moved.decide(ctrlC, ShortcutScope.TextBox))
        assertEquals(ShortcutDecision.Run(ShortcutAction.Copy),
            moved.decide(KeyChord(ShortcutKey.C, ctrl = true, shift = true), ShortcutScope.TextBox))
        assertEquals(ShortcutDecision.Pass, moved.decide(ctrlC, ShortcutScope.Workspace))
    }

    /** Regression guard: the text field's own undo would put text back without its formatting. */
    @Test
    fun aMovedUndoLeavesCtrlZToNoTextField() {
        val moved = KeyBindings.Default.rebind(ShortcutAction.Undo, ctrlK)
        assertEquals(ShortcutDecision.Swallow, moved.decide(ctrlZ, ShortcutScope.TextBox))
        assertEquals(ShortcutDecision.Run(ShortcutAction.Undo), moved.decide(ctrlK, ShortcutScope.TextBox))
        assertEquals(ShortcutDecision.Run(ShortcutAction.Undo), moved.decide(ctrlK, ShortcutScope.Workspace))
        val noRedo = KeyBindings.Default.rebind(ShortcutAction.Redo, null)
        assertEquals(ShortcutDecision.Swallow, noRedo.decide(ctrlShiftZ, ShortcutScope.TextBox))
    }

    @Test
    fun aWorkspaceCommandOnATextBoxDefaultRunsInTheTextBox() {
        val zoomOnCopy = KeyBindings.Default.rebind(ShortcutAction.ZoomIn, ctrlC)
        assertEquals(ShortcutDecision.Run(ShortcutAction.ZoomIn), zoomOnCopy.decide(ctrlC, ShortcutScope.TextBox))
        assertEquals(ShortcutDecision.Run(ShortcutAction.ZoomIn), zoomOnCopy.decide(ctrlC, ShortcutScope.Workspace))
        // Elsewhere a workspace command waits for the text field to leave the key.
        val zoomOnK = KeyBindings.Default.rebind(ShortcutAction.ZoomIn, ctrlK)
        assertEquals(ShortcutDecision.Pass, zoomOnK.decide(ctrlK, ShortcutScope.TextBox))
    }

    @Test
    fun heldKeysRepeatOnlyCommandsThatShould() {
        val bindings = KeyBindings.Default
        val newPage = KeyChord(ShortcutKey.N, ctrl = true)
        val zoomIn = KeyChord(ShortcutKey.Equals, ctrl = true)
        assertEquals(ShortcutDecision.Swallow, bindings.decide(newPage, ShortcutScope.Workspace, repeat = true))
        assertEquals(ShortcutDecision.Run(ShortcutAction.NewPage), bindings.decide(newPage, ShortcutScope.Workspace))
        assertEquals(ShortcutDecision.Run(ShortcutAction.ZoomIn),
            bindings.decide(zoomIn, ShortcutScope.Workspace, repeat = true))
    }
}
