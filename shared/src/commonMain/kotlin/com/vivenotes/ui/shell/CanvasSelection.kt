package com.vivenotes.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.Surface
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.vivenotes.localization.Strings
import com.vivenotes.model.Outline
import com.vivenotes.model.ink.LineType
import com.vivenotes.ui.canvas.CurveVertexMode
import com.vivenotes.ui.canvas.LocalObjectGrab
import com.vivenotes.ui.canvas.SelectionColorButton
import com.vivenotes.ui.canvas.SelectionGroupButton
import com.vivenotes.ui.canvas.detectObjectDrag
import com.vivenotes.ui.canvas.handleMenu
import com.vivenotes.ui.canvas.primeResizePointer
import com.vivenotes.ui.canvas.selectedCanvasBounds
import com.vivenotes.ui.components.TooltipIconButton
import com.vivenotes.ui.components.onSecondaryPress
import com.vivenotes.ui.icons.DocumentSymbols
import com.vivenotes.ui.icons.ObjectSymbols
import com.vivenotes.ui.ribbon.PictureConversionActions
import com.vivenotes.ui.ribbon.document.PictureObjectTools
import com.vivenotes.ui.ribbon.document.PictureToolkitConversion
import com.vivenotes.ui.ribbon.draw.*
import com.vivenotes.ui.ribbon.draw.ShapeObjectTools
import com.vivenotes.workspace.TableEdit
import com.vivenotes.workspace.WorkspaceState
import com.vivenotes.workspace.primeHeight
import com.vivenotes.workspace.primeWidth
import com.vivenotes.workspace.canGroupSelection
import com.vivenotes.workspace.selectionGrouped

@Composable
internal fun CanvasGroupSelection(
    state: WorkspaceState,
    workspaceState: State<WorkspaceState>,
    groupBounds: Rect?,
    measuredTextHeights: Map<String, Float>,
    canvasFocusRequester: FocusRequester,
    onMoveSelection: (Float, Float, Boolean) -> Unit,
    onResizeObjects: (Float, Float, Float, Float, Boolean) -> Unit,
    /** A right-click (a held finger) in the frame, at this page point: the menu of what it holds. */
    onSelectionMenu: (Offset) -> Unit = {},
) {
    val currentState by workspaceState
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val currentMoveSelection by rememberUpdatedState(onMoveSelection)
    val currentResizeObjects by rememberUpdatedState(onResizeObjects)
    val grab = LocalObjectGrab.current
    val currentSelectionMenu by rememberUpdatedState(onSelectionMenu)
    if (groupBounds != null && state.selectedInk == null) {
        val padding = 6.dp
        // The frame lies over what it holds, so a right-click on any of them lands here.
        val origin by rememberUpdatedState(Offset(groupBounds.left - padding.value, groupBounds.top - padding.value))
        val openMenu: (Offset) -> Unit = remember(density) {
            { position -> currentSelectionMenu(origin + position / density.density) }
        }
        val left = groupBounds.left.dp - padding
        val top = groupBounds.top.dp - padding
        val right = groupBounds.right.dp + padding
        val bottom = groupBounds.bottom.dp + padding
        val accent = MaterialTheme.colorScheme.primary
        Box(Modifier.offset(left, top).size(right - left, bottom - top)
            .drawBehind {
                val stroke = 1.5.dp.toPx()
                drawRect(accent, topLeft = Offset(stroke / 2f, stroke / 2f),
                    size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
                    style = Stroke(width = stroke))
            }
            .testTag(WorkspaceTestTags.GroupSelectionFrame)
            .onSecondaryPress(Unit, openMenu)
            .pointerInput(state.selectedPage?.id, state.selectedObjectIds, state.selectedTextOutlineIds,
                state.selectedObjectsLocked) {
                var firstChange = true
                detectObjectDrag(grab,
                    onDragStart = {
                        firstChange = true
                        focusManager.clearFocus()
                        canvasFocusRequester.requestFocus()
                    },
                    moves = { !currentState.selectedObjectsLocked },
                    onDrag = { change, drag ->
                        change.consume()
                        if (!currentState.selectedObjectsLocked) {
                            currentMoveSelection(
                                with(density) { drag.x.toDp().value },
                                with(density) { drag.y.toDp().value }, firstChange)
                            firstChange = false
                        }
                    },
                )
            })
        if (state.selectedTextOutlineIds.isEmpty() && !state.selectedObjectsLocked) {
            listOf(left to top, right to top, left to bottom, right to bottom)
                .forEachIndexed { index, (cx, cy) ->
                    Box(Modifier.offset(cx - 7.dp, cy - 7.dp).size(14.dp)
                        .zIndex(1f)
                        .background(MaterialTheme.colorScheme.surface, CircleShape)
                        .border(1.5.dp, accent, CircleShape)
                        .testTag(WorkspaceTestTags.groupCorner(index))
                        .semantics { contentDescription = Strings.resize_selection }
                        // A corner reaches past the frame, and lies over it: its right-click is the frame's.
                        .handleMenu(index, Offset((cx - 7.dp).value, (cy - 7.dp).value), onSelectionMenu)
                        .primeResizePointer(index)
                        .pointerInput(index, state.selectedObjectIds, state.selectedObjectsLocked) {
                            var total = Offset.Zero
                            var previousScaleX = 1f
                            var previousScaleY = 1f
                            var firstChange = true
                            var startBounds = groupBounds
                            detectDragGestures(
                                onDragStart = {
                                    total = Offset.Zero
                                    previousScaleX = 1f
                                    previousScaleY = 1f
                                    firstChange = true
                                    startBounds = selectedCanvasBounds(
                                        currentState.selectedPage?.document?.outlines.orEmpty(),
                                        currentState.selectedObjectIds, measuredTextHeights) ?: groupBounds
                                },
                                onDrag = { change, drag ->
                                    change.consume()
                                    total += drag
                                    val dx = with(density) { total.x.toDp().value }
                                    val dy = with(density) { total.y.toDp().value }
                                    val sx = (1f + dx / startBounds.width.coerceAtLeast(1f) *
                                        (if (index % 2 == 0) -1 else 1)).coerceAtLeast(0.05f)
                                    val sy = (1f + dy / startBounds.height.coerceAtLeast(1f) *
                                        (if (index < 2) -1 else 1)).coerceAtLeast(0.05f)
                                    currentResizeObjects(
                                        if (index % 2 == 0) startBounds.right else startBounds.left,
                                        if (index < 2) startBounds.bottom else startBounds.top,
                                        sx / previousScaleX, sy / previousScaleY, firstChange)
                                    previousScaleX = sx
                                    previousScaleY = sy
                                    firstChange = false
                                },
                            )
                        })
                }
        }
    }
}

/**
 * The base object toolkit (Android `ObjectTooltip`): a dark pill centred above the selection, or
 * below it when there is no room above, with colour, a divider, copy and lock, then the kind's own
 * actions, then delete.
 */
@Composable
internal fun CanvasObjectToolkit(
    state: WorkspaceState,
    groupBounds: Rect?,
    measuredTextHeights: Map<String, Float>,
    shapeInk: Color,
    heldTable: TableAxis?,
    onColorObjects: (Int, Boolean) -> Unit,
    onTableEdit: (TableEdit) -> Unit,
    onReleaseTable: () -> Unit,
    graphActions: GraphToolkitActions? = null,
    onEquationChange: (com.vivenotes.workspace.PendingDrawEquation) -> Unit,
    onShapeLineType: (LineType) -> Unit,
    onShapeWidth: (Int) -> Unit,
    onShapeFill: (Int?) -> Unit,
    onImageBackground: (Int?) -> Unit,
    onCopyObjects: () -> Unit,
    onToggleObjectLock: () -> Unit,
    onDeleteObjects: () -> Unit,
    /** Which formulas can be graphed, and placing one's graph below it: the equation's Graph button. */
    graphableFormulas: GraphableFormulas = GraphableFormulas.None,
    onGraphEquation: (Outline.Equation) -> Unit = {},
    /** Opens an equation in the Math pane. Null where there is no pane to open, and no button. */
    onOpenEquationInMath: ((Outline.Equation) -> Unit)? = null,
    onGroupSelection: () -> Unit = {},
    groupingEnabled: Boolean = true,
    /** Convert to text, where something can read pictures. */
    pictureConversion: PictureConversionActions? = null,
    curveVertexMode: CurveVertexMode? = null,
    onCurveVertexMode: ((CurveVertexMode) -> Unit)? = null,
    shapePreview: Outline.Shape? = null,
    pageToView: ((Offset) -> Offset)? = null,
) {
    if ((state.selectedObjectIds.isNotEmpty() || state.canGroupSelection && state.selectedTextOutlineIds.isNotEmpty()) &&
        state.selectedInk == null) {
        val selected = (state.selectedPrimeObjects.firstOrNull() ?: state.selectedPage?.document?.outlines
            ?.firstOrNull { it.id in state.selectedTextOutlineIds })?.let { original ->
                shapePreview?.takeIf { it.id == original.id } ?: original
            }
        if (selected != null) {
            // A table alone in the selection wears its move bar above its frame; the toolkit clears it.
            val barRoom = if (groupBounds == null && selected is Outline.Table && selected.lockGroup == null &&
                state.showsTableHandles(selected)) selected.y - selected.moveBarTop else 0f
            val bounds = groupBounds ?: Rect(selected.x, selected.y - barRoom, selected.x + selected.primeWidth(),
                selected.y + (measuredTextHeights[selected.id] ?: selected.primeHeight()))
            var toolkitSize by remember { mutableStateOf(IntSize.Zero) }
            Surface(color = Color(0xFF202124), contentColor = Color(0xFFE8EAED),
                shape = RoundedCornerShape(20.dp), shadowElevation = 8.dp,
                modifier = Modifier
                    .offset {
                        val gap = 12.dp.roundToPx()
                        val top = pageToView?.invoke(Offset(bounds.center.x, bounds.top))
                            ?: Offset(bounds.center.x.dp.toPx(), bounds.top.dp.toPx())
                        val bottom = pageToView?.invoke(Offset(bounds.center.x, bounds.bottom))
                            ?: Offset(bounds.center.x.dp.toPx(), bounds.bottom.dp.toPx())
                        val above = top.y.toInt() - toolkitSize.height - gap
                        IntOffset((top.x.toInt() - toolkitSize.width / 2).coerceAtLeast(0),
                            if (above >= 0) above else bottom.y.toInt() + gap)
                    }
                    .onSizeChanged { toolkitSize = it }
                    .testTag(WorkspaceTestTags.ObjectToolkit)) {
                Row(Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    val colorSource = state.selectedColorableObject
                    if (colorSource != null) {
                        val swatch = when (colorSource) {
                            is Outline.Shape -> Color(com.vivenotes.data.automaticColorOr(
                                colorSource.borderArgb, colorSource.borderFollowsTheme, shapeInk.toArgb()))
                            is Outline.Table -> Color(com.vivenotes.data.automaticColorOr(
                                colorSource.borderArgb, colorSource.borderFollowsTheme, shapeInk.toArgb()))
                            is Outline.Graph -> colorSource.colorArgb?.let(::Color) ?: Color(0xFF3B82F6)
                            is Outline.Equation -> colorSource.colorArgb?.let(::Color) ?: shapeInk
                            else -> Color.Black
                        }
                        SelectionColorButton(swatch, shapeInk, onColorObjects)
                        Spacer(Modifier.padding(horizontal = 4.dp).width(1.dp).height(22.dp)
                            .background(Color(0xFF5F6368)).testTag(WorkspaceTestTags.ObjectColorDivider))
                    }
                    TooltipIconButton(Strings.copy_selection, onClick = onCopyObjects, tooltipPosition = TooltipAnchorPosition.Above,
                        modifier = Modifier.size(32.dp).testTag(WorkspaceTestTags.ObjectCopy)) {
                        Icon(DocumentSymbols.ContentCopy, contentDescription = null,
                            modifier = Modifier.size(18.dp))
                    }
                    if (state.canLockSelectedObjects) {
                        TooltipIconButton(if (state.selectedObjectsLocked) Strings.unlock_selection else Strings.lock_selection,
                            onClick = onToggleObjectLock, tooltipPosition = TooltipAnchorPosition.Above,
                            modifier = Modifier.size(32.dp).testTag(WorkspaceTestTags.ObjectLock)) {
                            Icon(if (state.selectedObjectsLocked) ObjectSymbols.Lock
                                else ObjectSymbols.LockOpen,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp))
                        }
                    }
                    if (state.canGroupSelection) SelectionGroupButton(state.selectionGrouped,
                        groupingEnabled && state.selectedPage?.editable == true && state.selectedPage?.inkReady == true &&
                            !state.notebookTransfer.running && !state.filePane.busy, onGroupSelection)
                    if (state.selectedObjectIds.size == 1 && state.selectedTextOutlineIds.isEmpty()) {
                        if (selected is Outline.Table) TableObjectTools(selected, heldTable, onTableEdit, onReleaseTable)
                        // One formula, one graph — and one formula in the pane: several held
                        // equations have neither a single curve nor a single source to show.
                        if (selected is Outline.Equation) EquationObjectTools(selected, onEquationChange,
                            graphableFormulas, onGraphEquation, onOpenEquationInMath)
                    }
                    if (selected is Outline.Shape && state.selectedObjectIds.size == 1 &&
                        state.selectedTextOutlineIds.isEmpty()) {
                        ShapeObjectTools(selected, onShapeLineType, onShapeWidth, onShapeFill, curveVertexMode, onCurveVertexMode)
                    }
                    graphActions?.let { actions ->
                        GraphActions(state.selectedPrimeObjects.filterIsInstance<Outline.Graph>(), actions)
                    }
                    state.selectedImages.takeIf { it.isNotEmpty() }?.let { images ->
                        // One picture, on a page that takes what it reads, while no other is being read.
                        val single = images.singleOrNull()?.takeIf {
                            state.selectedObjectIds.size == 1 && state.selectedTextOutlineIds.isEmpty() &&
                                state.selectedPage?.editable == true
                        }
                        val conversion = if (single == null || pictureConversion == null) null
                            else pictureConversion.convertingPictureId.let { converting ->
                                if (pictureConversion.running && converting != single.id) null
                                else PictureToolkitConversion(converting == single.id,
                                    onConvert = { pictureConversion.convert(single) }, onStop = pictureConversion.stop)
                            }
                        PictureObjectTools(images.map { it.backgroundArgb }.distinct().singleOrNull(), onImageBackground, conversion)
                    }
                    TooltipIconButton(Strings.delete_selection, onClick = onDeleteObjects, tooltipPosition = TooltipAnchorPosition.Above,
                        modifier = Modifier.size(32.dp).testTag(WorkspaceTestTags.ObjectDelete)) {
                        Icon(ObjectSymbols.Delete, contentDescription = null,
                            tint = Color(0xFFFFA8A8),
                            modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}
