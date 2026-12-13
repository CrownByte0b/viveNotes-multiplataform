package com.vivenotes.ui.ribbon

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * How a ribbon fits the width it is given — a window tiled beside another one is often half a
 * screen. In order, the first that fits wins:
 *
 * 1. one row, every command with its label;
 * 2. one row, commands with an icon dropping their labels a group at a time from the end (the
 *    label becomes the tooltip, as on the icon-only Document tab);
 * 3. overflow: labels dropped, the first row keeping room at its end for the More commands toggle,
 *    and the groups that do not fit moved to further rows (the divider before each left out). A
 *    group of which three or more commands fit at a row's end starts there and goes on in the next
 *    row, so a row is not left half empty; smaller remainders move on whole. A row with room to
 *    spare gives it back to labels, first command first. The strip stays one row until the toggle shows the rest,
 *    inline, so their own menus work as they do in the first row.
 *
 * Nothing is left off the edge, which the scrolling strip used to do without a sign that there was
 * more.
 */
internal data class RibbonItemWidths(
    /** The command's width with its label. */
    val full: Int,
    /** Its width without the label; [full] for anything that cannot drop one. */
    val compact: Int = full,
    /** A [RibbonDivider]: the boundary between two groups of commands. */
    val divider: Boolean = false,
)

/** Where one item of a planned ribbon goes; items left out of the plan are not placed. */
internal data class RibbonSlot(val index: Int, val row: Int, val x: Int, val width: Int)

/** [overflow]: the commands take [rows] rows, the first ending in the More commands toggle. */
internal data class RibbonPlan(val rows: Int, val slots: List<RibbonSlot>, val overflow: Boolean = false)

/**
 * Plans a ribbon of [items] (dividers included) for [available] pixels between [startPadding] and
 * [endPadding], with [spacing] between neighbours; [overflowToggle] is the width the More commands
 * toggle needs at the first row's end when it comes to that. See [RibbonItemWidths] for the order
 * of fallbacks.
 */
internal fun planRibbon(
    items: List<RibbonItemWidths>,
    available: Int,
    spacing: Int,
    startPadding: Int = 0,
    endPadding: Int = 0,
    overflowToggle: Int = 0,
): RibbonPlan {
    if (items.isEmpty()) return RibbonPlan(1, emptyList())
    val room = available - startPadding - endPadding
    fun oneRow(widths: List<Int>): RibbonPlan {
        var x = startPadding
        val slots = widths.mapIndexed { index, width -> RibbonSlot(index, 0, x, width).also { x += width + spacing } }
        return RibbonPlan(1, slots)
    }
    fun rowWidth(widths: List<Int>): Int = widths.sum() + spacing * (widths.size - 1)

    val widths = items.map { it.full }.toMutableList()
    if (rowWidth(widths) <= room) return oneRow(widths)
    // Groups, as index ranges between dividers, collapsed from the last one back.
    val groups = groupsOf(items)
    for (group in groups.asReversed()) {
        group.forEach { widths[it] = items[it].compact }
        if (rowWidth(widths) <= room) return oneRow(widths)
    }
    return wrapped(items, groups, room, spacing, startPadding,
        firstRowRoom = room - overflowToggle - spacing)
}

/** The index ranges of the commands between dividers, dividers themselves excluded. */
private fun groupsOf(items: List<RibbonItemWidths>): List<List<Int>> {
    val groups = mutableListOf<List<Int>>()
    var current = mutableListOf<Int>()
    items.forEachIndexed { index, item ->
        if (item.divider) {
            if (current.isNotEmpty()) groups += current
            current = mutableListOf()
        } else current += index
    }
    if (current.isNotEmpty()) groups += current
    return groups
}

private fun wrapped(
    items: List<RibbonItemWidths>,
    groups: List<List<Int>>,
    rowRoom: Int,
    spacing: Int,
    startPadding: Int,
    firstRowRoom: Int,
): RibbonPlan {
    val slots = mutableListOf<RibbonSlot>()
    var row = 0
    var room = firstRowRoom
    var x = 0 // Used width of the current row, from its start.
    var rowHasItems = false
    // The divider that came before each group, placed only when the group joins a row already holding one.
    val dividerBefore = HashMap<Int, Int>()
    groups.forEachIndexed { g, group ->
        if (g == 0) return@forEachIndexed
        val divider = (groups[g - 1].last() + 1 until group.first()).firstOrNull { items[it].divider }
        if (divider != null) dividerBefore[g] = divider
    }
    fun newRow() {
        row++
        room = rowRoom
        x = 0
        rowHasItems = false
    }
    fun place(index: Int) {
        val width = items[index].compact
        if (rowHasItems) x += spacing
        slots += RibbonSlot(index, row, startPadding + x, width)
        x += width
        rowHasItems = true
    }
    // As many of [group]'s commands per row as fit, from where the current row has got to.
    fun placeSplitting(group: List<Int>) = group.forEach { index ->
        val needed = (if (rowHasItems) spacing else 0) + items[index].compact
        if (rowHasItems && x + needed > room) newRow()
        place(index)
    }
    groups.forEachIndexed { g, group ->
        val groupWidth = group.sumOf { items[it].compact } + spacing * (group.size - 1)
        val divider = dividerBefore[g]
        val dividerWidth = divider?.let { items[it].compact + spacing } ?: 0
        when {
            !rowHasItems -> placeSplitting(group)
            x + spacing + dividerWidth + groupWidth <= room -> {
                divider?.let(::place)
                group.forEach(::place)
            }
            // A large group starts where the row ends rather than leave the row half empty, if
            // enough of it fits there; a small one moves on whole.
            fitting(group, items, room - x - spacing - dividerWidth, spacing) >= MIN_SPLIT_COMMANDS -> {
                divider?.let(::place)
                placeSplitting(group)
            }
            else -> {
                newRow()
                placeSplitting(group)
            }
        }
    }
    return RibbonPlan(row + 1, relabelled(slots, items, firstRowRoom, rowRoom, spacing, startPadding), overflow = true)
}

/** The fewest commands of a group that may stay at a row's end while the rest go on to the next row. */
private const val MIN_SPLIT_COMMANDS = 3

/** How many of [group]'s first commands fit in [room]. */
private fun fitting(group: List<Int>, items: List<RibbonItemWidths>, room: Int, spacing: Int): Int {
    var used = 0
    group.forEachIndexed { n, index ->
        used += items[index].compact + if (n > 0) spacing else 0
        if (used > room) return n
    }
    return group.size
}

/** Gives each row's spare room back to labels, first command first, and repacks the row. */
private fun relabelled(
    slots: List<RibbonSlot>,
    items: List<RibbonItemWidths>,
    firstRowRoom: Int,
    rowRoom: Int,
    spacing: Int,
    startPadding: Int,
): List<RibbonSlot> = slots.groupBy { it.row }.entries.sortedBy { it.key }.flatMap { (row, rowSlots) ->
    val room = if (row == 0) firstRowRoom else rowRoom
    var spare = room - (rowSlots.sumOf { it.width } + spacing * (rowSlots.size - 1))
    var x = startPadding
    rowSlots.map { slot ->
        val extra = items[slot.index].full - slot.width
        val width = if (extra in 1..spare) slot.width + extra else slot.width
        spare -= width - slot.width
        slot.copy(x = x, width = width).also { x += width + spacing }
    }
}

/** Marks a ribbon child as the divider between two groups; see [planRibbon]. */
internal object RibbonGroupDivider

/** Marks the More commands toggle, which [AdaptiveRibbonRow] places only when the commands overflow. */
internal object RibbonOverflowToggle

/**
 * Lays [content] out by [planRibbon]: each child is asked for its widths with and without its label
 * (its max and min intrinsic widths, which [RibbonCommand] answers that way and fixed-size controls
 * answer alike), then measured at the width the plan gives it. Rows are [rowHeight] tall; past the
 * first they are placed only while [expanded]. The child marked [RibbonOverflowToggle] is placed at
 * the first row's end when the commands overflow, and left out otherwise; [onOverflowChange] reports
 * which, so the caller can keep the unplaced toggle out of the semantics tree.
 */
@Composable
internal fun AdaptiveRibbonRow(
    modifier: Modifier = Modifier,
    rowHeight: Dp = 46.dp,
    spacing: Dp = 6.dp,
    startPadding: Dp = 12.dp,
    endPadding: Dp = 12.dp,
    expanded: Boolean = false,
    onOverflowChange: (Boolean) -> Unit = {},
    content: @Composable () -> Unit,
) {
    val currentOverflowChange = rememberUpdatedState(onOverflowChange)
    val policy = remember(rowHeight, spacing, startPadding, endPadding, expanded) { MeasurePolicy { all, constraints ->
        val rowPx = rowHeight.roundToPx()
        val spacingPx = spacing.roundToPx()
        val startPx = startPadding.roundToPx()
        val endPx = endPadding.roundToPx()
        val toggle = all.firstOrNull { it.layoutId == RibbonOverflowToggle }
        val measurables = all.filter { it !== toggle }
        val items = measurables.map { measurable ->
            val full = measurable.maxIntrinsicWidth(rowPx)
            RibbonItemWidths(
                full = full,
                compact = measurable.minIntrinsicWidth(rowPx).coerceAtMost(full),
                divider = measurable.layoutId == RibbonGroupDivider,
            )
        }
        val available = if (constraints.hasBoundedWidth) constraints.maxWidth
            else startPx + endPx + items.sumOf { it.full } + spacingPx * (items.size - 1).coerceAtLeast(0)
        val toggleWidth = toggle?.maxIntrinsicWidth(rowPx) ?: 0
        val plan = planRibbon(items, available, spacingPx, startPx, endPx, toggleWidth)
        currentOverflowChange.value(plan.overflow)
        val shownRows = if (plan.overflow && !expanded) 1 else plan.rows
        val placed = plan.slots.filter { it.row < shownRows }.map { slot ->
            slot to measurables[slot.index].measure(Constraints(maxWidth = slot.width, maxHeight = rowPx))
        }
        val togglePlaceable = if (plan.overflow) toggle?.measure(Constraints(maxWidth = toggleWidth, maxHeight = rowPx)) else null
        val height = (rowPx * shownRows).coerceIn(constraints.minHeight, constraints.maxHeight)
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else available
        layout(width, height) {
            placed.forEach { (slot, placeable) ->
                placeable.placeRelative(slot.x + (slot.width - placeable.width) / 2,
                    slot.row * rowPx + (rowPx - placeable.height) / 2)
            }
            togglePlaceable?.placeRelative(width - endPx - togglePlaceable.width, (rowPx - togglePlaceable.height) / 2)
        }
    } }
    Layout(content = content, modifier = modifier, measurePolicy = policy)
}

/** The modifier [RibbonDivider] carries so [AdaptiveRibbonRow] can tell groups apart. */
internal fun Modifier.ribbonGroupDivider(): Modifier = layoutId(RibbonGroupDivider)
