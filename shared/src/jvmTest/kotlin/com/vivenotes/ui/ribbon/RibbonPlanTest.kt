package com.vivenotes.ui.ribbon

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RibbonPlanTest {
    private val divider = RibbonItemWidths(full = 7, divider = true)
    private fun command(full: Int, compact: Int = full) = RibbonItemWidths(full, compact)

    // Three groups: two labelled commands | one labelled command | two icons.
    private val items = listOf(
        command(120, 40), command(100, 40), divider,
        command(150, 40), divider,
        command(40), command(40),
    )
    private val fullWidth = 120 + 100 + 7 + 150 + 7 + 40 + 40 + 6 * 6

    @Test
    fun aRibbonThatFitsKeepsEveryLabelOnOneRow() {
        val plan = planRibbon(items, fullWidth, spacing = 6)

        assertEquals(1, plan.rows)
        assertFalse(plan.overflow)
        assertEquals(items.map { it.full }, plan.slots.map { it.width })
        assertEquals(listOf(0, 126, 232, 245, 401, 414, 460), plan.slots.map { it.x })
    }

    @Test
    fun labelsGiveWayAGroupAtATimeFromTheEnd() {
        // 110 px short: the last group has no labels to drop, the middle one gives back 110.
        val plan = planRibbon(items, fullWidth - 110, spacing = 6)

        assertEquals(1, plan.rows)
        assertEquals(listOf(120, 100, 7, 40, 7, 40, 40), plan.slots.map { it.width })

        val tighter = planRibbon(items, fullWidth - 111, spacing = 6)
        assertEquals(listOf(40, 40, 7, 40, 7, 40, 40), tighter.slots.map { it.width })
    }

    @Test
    fun paddingCountsAgainstTheRoom() {
        val plan = planRibbon(items, fullWidth + 24, spacing = 6, startPadding = 12, endPadding = 12)
        assertEquals(items.map { it.full }, plan.slots.map { it.width })
        assertEquals(12, plan.slots.first().x)
        val squeezed = planRibbon(items, fullWidth + 23, spacing = 6, startPadding = 12, endPadding = 12)
        assertEquals(40, squeezed.slots[3].width)
    }

    @Test
    fun whatStillDoesNotFitMovesWholeGroupsBehindTheToggle() {
        // Compact: 40 40 | 40 | 40 40 → 40+6+40 +6+7+6+ 40 +6+7+6+ 40+6+40 = 290.
        val plan = planRibbon(items, available = 200, spacing = 6, overflowToggle = 40)

        assertTrue(plan.overflow)
        assertEquals(2, plan.rows)
        val firstRow = plan.slots.filter { it.row == 0 }.map { it.index }
        val secondRow = plan.slots.filter { it.row == 1 }.map { it.index }
        // Row one: 40+6+40+6+7+6+40 = 145, plus 6 + the 40 px toggle = 191 ≤ 200.
        assertEquals(listOf(0, 1, 2, 3), firstRow)
        // The divider before the moved group is left out; the group starts its row.
        assertEquals(listOf(5, 6), secondRow)
        assertEquals(0, plan.slots.first { it.index == 5 }.x)
        // No row has the 60+ px a label needs back, so every command stays an icon.
        assertTrue(plan.slots.all { it.width == items[it.index].compact })
    }

    @Test
    fun aLargeGroupStartsWhereTheRowEndsInsteadOfLeavingItHalfEmpty() {
        val formatting = listOf(command(40), divider) + List(6) { command(40) }
        // Row one has room for the toggle and 40+6+7+6 + three commands (3×40 + 2×6) = 191 px.
        val plan = planRibbon(formatting, available = 237, spacing = 6, overflowToggle = 40)

        assertTrue(plan.overflow)
        assertEquals(listOf(0, 1, 2, 3, 4), plan.slots.filter { it.row == 0 }.map { it.index })
        assertEquals(listOf(5, 6, 7), plan.slots.filter { it.row == 1 }.map { it.index })

        // One pixel less is room for only two of them: the group moves on whole.
        val tighter = planRibbon(formatting, available = 236, spacing = 6, overflowToggle = 40)
        assertEquals(listOf(0), tighter.slots.filter { it.row == 0 }.map { it.index })
        assertEquals(listOf(2, 3, 4, 5, 6), tighter.slots.filter { it.row == 1 }.map { it.index })
        assertEquals(listOf(7), tighter.slots.filter { it.row == 2 }.map { it.index })
    }

    @Test
    fun overflowRowsWithRoomToSpareGetTheirLabelsBack() {
        val labelled = listOf(command(40), command(40), command(40), divider, command(90, 40), command(90, 40))
        // Compact: 40+6+40+6+40 +6+7+6+ 40+6+40 = 237 > 200, so the last group moves to row two,
        // where 200 px hold both labels (90+6+90 = 186).
        val plan = planRibbon(labelled, available = 200, spacing = 6, overflowToggle = 40)

        assertTrue(plan.overflow)
        val second = plan.slots.filter { it.row == 1 }
        assertEquals(listOf(4, 5), second.map { it.index })
        assertEquals(listOf(90, 90), second.map { it.width })
        assertEquals(listOf(0, 96), second.map { it.x })
        // 180 px: row two has 94 px spare, one label's 50 px and not a second's.
        val narrower = planRibbon(labelled, available = 180, spacing = 6, overflowToggle = 40)
        assertEquals(listOf(90, 40), narrower.slots.filter { it.index >= 4 }.map { it.width })
    }

    @Test
    fun theToggleTakesItsRoomFromTheFirstRowOnly() {
        // Without the toggle's 40 px the first row could hold the middle group too.
        val plan = planRibbon(items, available = 190, spacing = 6, overflowToggle = 40)

        assertEquals(listOf(0, 1), plan.slots.filter { it.row == 0 }.map { it.index })
        assertEquals(listOf(3, 4, 5, 6), plan.slots.filter { it.row == 1 }.map { it.index })
    }

    @Test
    fun aGroupWiderThanARowIsSplitBetweenItsCommands() {
        val wide = listOf(command(40), divider) + List(6) { command(40) }
        val plan = planRibbon(wide, available = 140, spacing = 6, overflowToggle = 40)

        assertTrue(plan.overflow)
        val rows = plan.slots.groupBy({ it.row }, { it.index })
        assertEquals(listOf(0), rows[0])
        assertEquals(listOf(2, 3, 4), rows[1])
        assertEquals(listOf(5, 6, 7), rows[2])
        assertTrue(plan.slots.all { it.x + it.width <= 140 })
    }

    @Test
    fun nothingIsPlacedPastTheRoomItWasGiven() {
        for (available in 120..fullWidth step 7) {
            val plan = planRibbon(items, available, spacing = 6, startPadding = 12, endPadding = 12, overflowToggle = 40)
            val room = if (plan.overflow) available - 12 - 46 else available - 12
            plan.slots.filter { it.row == 0 }.forEach { slot ->
                assertTrue(slot.x + slot.width <= room, "item ${slot.index} at $available: ${slot.x}+${slot.width} > $room")
            }
            assertEquals(items.indices.filterNot { index -> items[index].divider }.toSet(),
                plan.slots.map { it.index }.filterNot { items[it].divider }.toSet(), "every command placed at $available")
        }
    }
}
