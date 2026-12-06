package com.vivenotes.ui.ribbon.settings

import com.vivenotes.model.search.MatchSpan
import com.vivenotes.workspace.KeyBindings
import com.vivenotes.workspace.KeyChord
import com.vivenotes.workspace.ShortcutAction
import com.vivenotes.workspace.ShortcutKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Hardware pane's shortcut search: what it finds and in which order. */
class ShortcutSearchTest {

    private fun found(query: String, bindings: KeyBindings = KeyBindings.Default): List<ShortcutAction> =
        searchShortcuts(query, bindings)!!.map { it.action }

    @Test
    fun aBlankQueryListsTheGroups() {
        assertNull(searchShortcuts("", KeyBindings.Default))
        assertNull(searchShortcuts("   ", KeyBindings.Default))
    }

    /** Part of a name finds it, the closest name first: Eraser before Pen / eraser. */
    @Test
    fun aNameIsFoundFromAnyPartOfIt() {
        assertEquals(listOf(ShortcutAction.Eraser, ShortcutAction.PenOrEraser), found("eras"))
        assertEquals(listOf(ShortcutAction.ZoomIn, ShortcutAction.ZoomOut), found("zoom"))
        assertEquals(listOf(MatchSpan(0, 4)), searchShortcuts("eras", KeyBindings.Default)!!.first().nameSpans)
        assertEquals(listOf(MatchSpan(6, 10)), searchShortcuts("eras", KeyBindings.Default)!![1].nameSpans)
    }

    /** The pens named so come first, each by its number, then the names that only hold a pen. */
    @Test
    fun theShorterOfEqualNamesComesFirst() {
        assertEquals(listOf(ShortcutAction.Pen1, ShortcutAction.Pen2, ShortcutAction.Pen3,
            ShortcutAction.PenOrEraser, ShortcutAction.NextPen), found("pen"))
        assertEquals(ShortcutAction.Pen2, found("pen 2").first())
    }

    /** The notebook search's typo tolerance and in-word letters. */
    @Test
    fun aMistypedOrShortenedNameIsStillFound() {
        assertEquals(ShortcutAction.Highlighter, found("hilighter").first())
        assertEquals(ShortcutAction.Highlighter, found("hghltr").first())
        assertEquals(ShortcutAction.PastePlainText, found("plain txt").first())
        assertTrue(searchShortcuts("qqqq", KeyBindings.Default)!!.isEmpty())
    }

    /** A key typed alone, or a chord however it is joined, finds the shortcut on exactly it first. */
    @Test
    fun keysFindTheirShortcutFirst() {
        assertEquals(ShortcutAction.Eraser, found("e").first())
        assertEquals(ShortcutAction.Eraser, found("E").first())
        assertEquals(ShortcutAction.Pen1, found("1").first())
        listOf("ctrl+z", "ctrl z", "Ctrl-Z", "CTRL+Z").forEach { assertEquals(ShortcutAction.Undo, found(it).first(), it) }
        assertEquals(ShortcutAction.PastePlainText, found("ctrl+shift+v").first())
        assertEquals(ShortcutAction.ZoomIn, found("ctrl+=").first())
        // Printed "Ctrl+−" with the minus sign; typed with the hyphen key.
        assertEquals(ShortcutAction.ZoomOut, found("ctrl+-").first())
        assertEquals(ShortcutAction.ZoomOut, found("ctrl -").first())
        assertEquals(ShortcutAction.SelectTool, found("esc").first())
        assertEquals(ShortcutAction.Outdent, found("shift+tab").first())
        // Half typed, a chord still finds what starts with it.
        assertTrue(ShortcutAction.Undo in found("ctrl+"))
    }

    /** Only the keys shown: Redo's unlisted Ctrl+Shift+Z would list a row showing Ctrl+R. */
    @Test
    fun anUnlistedAlternateIsNotFound() {
        assertFalse(ShortcutAction.Redo in found("ctrl+shift+z"))
        assertEquals(ShortcutAction.Redo, found("ctrl+r").first())
    }

    /** A group's name lists its shortcuts: "draw" the Draw tab's tools, in the pane's order. */
    @Test
    fun aGroupsNameListsItsShortcuts() {
        assertEquals(ShortcutAction.entries.filter { it.isDrawTool }, found("draw"))
        assertEquals(ShortcutAction.groups.single { it.first == "Paragraph" }.second, found("paragraph"))
    }

    /** The keys in force: a changed key is found by its new keys, a disabled one by "Disabled". */
    @Test
    fun theSearchFollowsTheBindings() {
        val changed = KeyBindings.Default.rebind(ShortcutAction.Eraser, KeyChord(ShortcutKey.Q))
            .rebind(ShortcutAction.Highlighter, KeyChord(ShortcutKey.E))
            .rebind(ShortcutAction.Bold, null)
        assertEquals(ShortcutAction.Eraser, found("q", changed).first())
        assertEquals(ShortcutAction.Highlighter, found("e", changed).first())
        assertEquals(listOf(ShortcutAction.Bold), found("disabled", changed))
        assertTrue(searchShortcuts("disabled", KeyBindings.Default)!!.isEmpty())
    }
}
