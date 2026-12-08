package com.vivenotes.ui.ribbon.draw

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.vivenotes.localization.Strings
import com.vivenotes.model.Outline
import com.vivenotes.model.scaledGrid
import com.vivenotes.ui.canvas.OBJECT_MOVE_BAR_DP
import com.vivenotes.ui.canvas.ObjectMoveBar
import com.vivenotes.ui.canvas.handleMenu
import com.vivenotes.ui.canvas.primeResizePointer
import com.vivenotes.ui.shell.WorkspaceTestTags
import com.vivenotes.workspace.TABLE_GUTTER
import com.vivenotes.workspace.WorkspaceState

/**
 * One row or one column of one table, held by a click on its gutter handle (Android `TableAxis`).
 *
 * Not part of the object selection: it is a place inside the one selected table, which is what the
 * toolkit's row and column verbs act on. Transient canvas state, never saved.
 */
internal sealed interface TableAxis {
    val tableId: String
    val index: Int

    data class Row(override val tableId: String, override val index: Int) : TableAxis
    data class Column(override val tableId: String, override val index: Int) : TableAxis
}

/** The hold while it still means something: its table alone is selected and still has that row or column. */
internal fun TableAxis?.heldIn(state: WorkspaceState): TableAxis? {
    val axis = this ?: return null
    if (state.selectedObjectIds != setOf(axis.tableId) || state.selectedInk != null ||
        state.selectedTextOutlineIds.isNotEmpty()) return null
    val table = state.selectedPrimeObjects.singleOrNull() as? Outline.Table ?: return null
    return axis.takeIf {
        when (it) {
            is TableAxis.Row -> it.index in table.rows.indices
            is TableAxis.Column -> it.index in table.columns.indices
        }
    }
}

/**
 * A selected table's handles, laid over the gutter its `(x, y)` reserves above and left of the grid.
 *
 * Each column has a bar in the top gutter and each row one in the left gutter: a click holds that
 * column or row (a second click lets go) and a drag sets its width or floor. A bar along the top, the
 * one a text box has, moves the table, and the grid's bottom-right corner scales it. A lock keeps the
 * row and column bars for holding but drops every drag, as on Android. A right-click on any of them
 * gives [onMenu] its page point: the table's menu, as a right-click on the table opens it.
 */
@Composable
internal fun TableChrome(
    table: Outline.Table,
    rows: List<Float>,
    held: TableAxis?,
    grabbable: Boolean,
    onHold: (TableAxis?) -> Unit,
    onColumnWidth: (column: Int, width: Float, first: Boolean) -> Unit,
    onRowMinHeight: (row: Int, minHeight: Float, first: Boolean) -> Unit,
    onMove: (dx: Float, dy: Float, first: Boolean) -> Unit,
    /** A step of a drag on the scale corner: the whole grid as that step has it (see [scaledGrid]). */
    onScale: (grid: Outline.Table, first: Boolean) -> Unit,
    onMenu: ((Offset) -> Unit)? = null,
) {
    val accent = MaterialTheme.colorScheme.primary
    val current by rememberUpdatedState(table)
    val currentRows by rememberUpdatedState(rows)
    val currentHeld by rememberUpdatedState(held)
    val currentMove by rememberUpdatedState(onMove)
    val currentScale by rememberUpdatedState(onScale)
    val gutter = TABLE_GUTTER.dp
    val gridHeight = rows.sum()

    if (grabbable) {
        // The bar a text box has, over the whole of the table's frame: its gutters and its grid.
        ObjectMoveBar(table.x, table.moveBarTop, TABLE_GUTTER + table.width, accent,
            TableTags.Move, Strings.move_table, table.id, onMenu) { dx, dy, first -> currentMove(dx, dy, first) }
    }

    var left = table.x + TABLE_GUTTER
    table.columns.forEachIndexed { index, width ->
        val axis = TableAxis.Column(table.id, index)
        AxisHandle(
            modifier = Modifier.offset(left.dp, table.y.dp).size(width.dp, gutter)
                .testTag(TableTags.columnHandle(table.id, index))
                .handleMenu(axis, Offset(left, table.y), onMenu),
            label = Strings.table_column_value(index + 1),
            horizontal = true,
            held = held == axis,
            accent = accent,
            onTap = { onHold(if (currentHeld == axis) null else axis) },
            size = { current.columns.getOrElse(index) { width } },
            onResize = if (!grabbable) null else { size, first -> onColumnWidth(index, size, first) },
        )
        left += width
    }

    var top = table.y + TABLE_GUTTER
    rows.forEachIndexed { index, height ->
        val axis = TableAxis.Row(table.id, index)
        AxisHandle(
            modifier = Modifier.offset(table.x.dp, top.dp).size(gutter, height.dp)
                .testTag(TableTags.rowHandle(table.id, index))
                .handleMenu(axis, Offset(table.x, top), onMenu),
            label = Strings.table_row_value(index + 1),
            horizontal = false,
            held = held == axis,
            accent = accent,
            onTap = { onHold(if (currentHeld == axis) null else axis) },
            // From the height the row is drawn at, which its text may hold above its floor.
            size = { currentRows.getOrElse(index) { height } },
            onResize = if (!grabbable) null else { size, first -> onRowMinHeight(index, size, first) },
        )
        top += height
    }

    // The grid's own outline, dashed like a shape's selection, inside the gutters.
    Box(Modifier.offset((table.x + TABLE_GUTTER).dp, (table.y + TABLE_GUTTER).dp)
        .size(table.width.dp, gridHeight.dp)
        .testTag(TableTags.SelectionOutline)
        .drawBehind {
            drawRect(accent, style = Stroke(width = 1.5.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))))
        })

    if (grabbable) {
        // One scale handle, at the grid's bottom right: the top and left edges carry the gutters.
        val surface = MaterialTheme.colorScheme.surface
        val knob = remember { HandlePlacement() }
        val knobAt = Offset(table.x + TABLE_GUTTER + table.width - 7f, table.y + TABLE_GUTTER + gridHeight - 7f)
        Box(Modifier.offset(knobAt.x.dp, knobAt.y.dp)
            .size(14.dp)
            .zIndex(1f)
            .clip(CircleShape)
            .background(surface)
            .drawBehind { drawCircle(accent, size.minDimension / 2f - 0.75.dp.toPx(), style = Stroke(1.5.dp.toPx())) }
            .testTag(WorkspaceTestTags.objectCorner(table.id, 3))
            .semantics { contentDescription = Strings.resize_value(Strings.table) }
            .handleMenu(table.id, knobAt, onMenu)
            .primeResizePointer(3)
            .onGloballyPositioned { knob.coordinates = it }
            .pointerInput(table.id) {
                awaitEachGesture {
                    // Already consumed: primeResizePointer claims the press first, for its cursor.
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val from = knob.onPage(down.position) ?: return@awaitEachGesture
                    down.consume()
                    // The grid as the drag found it, rows at the heights they were drawn: every step
                    // scales this, so no step compounds the last and the knob moving under the pointer
                    // is not read back as travel.
                    val original = current
                    val drawn = currentRows
                    val width = original.width.coerceAtLeast(1f)
                    val height = drawn.sum().coerceAtLeast(1f)
                    val slop = dragSlop(down.type)
                    var first = true
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        change.consume()
                        if (!change.pressed) break
                        val moved = (knob.onPage(change.position) ?: continue) - from
                        if (first && moved.getDistance() <= slop) continue
                        val sx = ((width + moved.x.toDp().value) / width).coerceAtLeast(MIN_SCALE)
                        val sy = ((height + moved.y.toDp().value) / height).coerceAtLeast(MIN_SCALE)
                        currentScale(original.scaledGrid(drawn, sx, sy), first)
                        first = false
                    }
                }
            })
    }
}

/**
 * Where a handle is laid out, so a drag on it is measured on the page rather than inside the handle.
 *
 * The scale corner moves with the size it sets, so a pointer read against the knob itself counts the
 * knob's own movement as travel and the table falls behind the pointer. The layer the chrome is laid
 * out in is the page, which no resize moves.
 */
private class HandlePlacement {
    var coordinates: LayoutCoordinates? = null

    /** [local], a point in the handle, in the page layer's pixels; null while the handle is detached. */
    fun onPage(local: Offset): Offset? {
        val handle = coordinates?.takeIf { it.isAttached } ?: return null
        val page = handle.parentLayoutCoordinates ?: return null
        return page.localPositionOf(handle, local)
    }
}

/**
 * How far a press on a handle travels before it is a drag. A mouse holds still while it clicks, so a
 * few dp tell its click from a drag; a finger or pen needs the platform's touch slop, which with a
 * mouse left a dead zone the pointer crossed before anything moved.
 */
private fun AwaitPointerEventScope.dragSlop(type: PointerType): Float =
    if (type == PointerType.Mouse) MOUSE_SLOP.toPx() else viewConfiguration.touchSlop

/**
 * One gutter bar: a click holds its row or column, a drag past the slop resizes it.
 *
 * One hand-written gesture rather than a tap detector beside a drag detector, which cannot share a
 * target — the tap arm claims the press the drag arm waits for (Android `pointerInputAxis`).
 * [onResize] receives [size] as it was when the drag began plus the travel since the press, in page
 * dp: the edge keeps the distance it had from the pointer, and a drag brought back to where it began
 * leaves the size it found.
 */
@Composable
private fun AxisHandle(
    modifier: Modifier,
    label: String,
    horizontal: Boolean,
    held: Boolean,
    accent: Color,
    onTap: () -> Unit,
    size: () -> Float,
    onResize: ((size: Float, first: Boolean) -> Unit)?,
) {
    val currentTap by rememberUpdatedState(onTap)
    val currentSize by rememberUpdatedState(size)
    val currentResize by rememberUpdatedState(onResize)
    val placement = remember { HandlePlacement() }
    Box(modifier
        .semantics {
            contentDescription = label
            selected = held
            onClick { currentTap(); true }
        }
        .onGloballyPositioned { placement.coordinates = it }
        .pointerInput(horizontal) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                val from = placement.onPage(down.position)
                val slop = dragSlop(down.type)
                var travelled = false
                var first = true
                var startSize = 0f
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    // Taken before it reached the bar: by the menu a held finger opened (handleMenu),
                    // or by a second finger's pinch. Either way neither a hold nor a resize.
                    if (change.isConsumed) break
                    change.consume()
                    if (!change.pressed) {
                        if (!travelled) currentTap()
                        break
                    }
                    val moved = (placement.onPage(change.position) ?: continue) - (from ?: continue)
                    if (!travelled && moved.getDistance() > slop) {
                        travelled = true
                        startSize = currentSize()
                    }
                    val resize = currentResize
                    if (travelled && resize != null) {
                        val along = (if (horizontal) moved.x else moved.y).toDp().value
                        if (along != 0f || !first) {
                            resize(startSize + along, first)
                            first = false
                        }
                    }
                }
            }
        }
        .padding(horizontal = if (horizontal) 1.dp else 4.dp, vertical = if (horizontal) 4.dp else 1.dp)
        .clip(RoundedCornerShape(3.dp))
        .background(accent.copy(alpha = if (held) 1f else 0.3f)),
        contentAlignment = if (horizontal) Alignment.CenterEnd else Alignment.BottomCenter) {
        Spacer(Modifier
            .then(if (horizontal) Modifier.width(3.dp).height(TABLE_GUTTER.dp - 6.dp)
                else Modifier.height(3.dp).width(TABLE_GUTTER.dp - 6.dp))
            .clip(RoundedCornerShape(2.dp))
            .background(HANDLE_KNOB))
    }
}

/** The move bar's top in page dp: on the top gutter, or over it where the page has no room above. */
internal val Outline.Table.moveBarTop: Float
    get() = (y - OBJECT_MOVE_BAR_DP).coerceAtLeast(0f)

/** Whether [table] shows its handles: alone in the selection, or being typed in. */
internal fun WorkspaceState.showsTableHandles(table: Outline.Table): Boolean =
    selectedInk == null && selectedTextOutlineIds.isEmpty() &&
        (selectedObjectIds == setOf(table.id) || table.locate(focusedTextOutlineId.orEmpty()) != null)

/** Whether page point [point] is on the move bar [table] shows; a locked table has none. */
internal fun WorkspaceState.tableMoveBarContains(table: Outline.Table, point: Offset): Boolean =
    table.lockGroup == null && showsTableHandles(table) &&
        point.x in table.x..(table.x + TABLE_GUTTER + table.width) &&
        point.y in table.moveBarTop..(table.moveBarTop + OBJECT_MOVE_BAR_DP)

/** The grab knob on a gutter bar, light in both themes because it sits on the bar's own blue. */
private val HANDLE_KNOB = Color(0xFFF2F0EF)

/** Never through zero: a table flipped inside out by a fast drag cannot be dragged back. */
private const val MIN_SCALE = 0.15f

/** A mouse's drag slop on a handle; see [dragSlop]. */
private val MOUSE_SLOP = 3.dp
