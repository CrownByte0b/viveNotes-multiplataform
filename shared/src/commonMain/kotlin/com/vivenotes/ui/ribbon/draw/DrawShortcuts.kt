package com.vivenotes.ui.ribbon.draw

import com.vivenotes.workspace.DrawPlacementTool
import com.vivenotes.workspace.InkTool
import com.vivenotes.workspace.RibbonTab
import com.vivenotes.workspace.ShortcutAction
import com.vivenotes.workspace.WorkspaceState

/**
 * Whether the Draw tab's tools can be picked up: on a page that can be written on once its ink has
 * loaded, and not while a notebook is being moved or the File pane is busy. The ribbon's buttons
 * and their keyboard shortcuts ask the same.
 */
internal val WorkspaceState.drawToolsEnabled: Boolean
    get() = selectedPage?.let { it.editable && it.inkReady } == true && !notebookTransfer.running && !filePane.busy

/**
 * The state after a Draw tool's shortcut, with the Draw tab showing so the tool in hand is the one
 * lit there; null when [action] is not a Draw tool or the tools cannot be picked up now.
 *
 * Android's stylus buttons are the reference (`NotesViewModel.pressStylusButton`, rules from
 * `StylusAction.toolFrom`): Pen / eraser reaches for the eraser with any pen in hand and back for
 * the last pen with anything else; Next pen walks the three pens and wraps, and from anything that
 * is not a pen picks up Pen 1. Every other key picks up its tool and keeps it when pressed again,
 * as a second click on its ribbon button keeps it, except the Ruler, which shows and hides as its
 * button does.
 */
internal fun WorkspaceState.pickUpDrawTool(action: ShortcutAction): WorkspaceState? {
    if (!action.isDrawTool || !drawToolsEnabled) return null
    val penInHand = inkTool == InkTool.Pen
    // Tab first: changing tabs puts down whatever was in hand.
    val shown = if (activeTab == RibbonTab.Draw) this else selectRibbonTab(RibbonTab.Draw)
    return when (action) {
        ShortcutAction.PenOrEraser -> if (penInHand) shown.holdInk(InkTool.Eraser) else shown.holdInk(InkTool.Pen, activePenIndex)
        ShortcutAction.NextPen -> shown.holdInk(InkTool.Pen, if (penInHand) (activePenIndex + 1) % PenCount else 0)
        ShortcutAction.Pen1 -> shown.holdInk(InkTool.Pen, 0)
        ShortcutAction.Pen2 -> shown.holdInk(InkTool.Pen, 1)
        ShortcutAction.Pen3 -> shown.holdInk(InkTool.Pen, 2)
        ShortcutAction.Highlighter -> shown.holdInk(InkTool.Highlighter)
        ShortcutAction.LaserPointer -> shown.holdInk(InkTool.Laser)
        ShortcutAction.Eraser -> shown.holdInk(InkTool.Eraser)
        ShortcutAction.Lasso -> if (shown.objectLassoArmed) shown else shown.toggleObjectLasso()
        ShortcutAction.InsertSpace -> shown.holdPlacement(DrawPlacementTool.InsertSpace)
        ShortcutAction.Shape -> if (shown.shapeToolArmed) shown else shown.toggleShapeTool()
        ShortcutAction.Table -> shown.holdPlacement(DrawPlacementTool.Table)
        ShortcutAction.Ruler -> shown.toggleRuler()
        else -> null
    }
}

/** The ink tool in hand; already held, nothing changes, so the ink selected with it stays. */
private fun WorkspaceState.holdInk(tool: InkTool, penIndex: Int = activePenIndex): WorkspaceState =
    if (inkTool == tool && (tool != InkTool.Pen || activePenIndex == penIndex)) this else selectInkTool(tool, penIndex)

private fun WorkspaceState.holdPlacement(tool: DrawPlacementTool): WorkspaceState =
    if (drawPlacement == tool) this else selectDrawPlacement(tool)

/** The Draw tab's pens, Android's `PenPreset.COUNT`. */
private const val PenCount = 3
