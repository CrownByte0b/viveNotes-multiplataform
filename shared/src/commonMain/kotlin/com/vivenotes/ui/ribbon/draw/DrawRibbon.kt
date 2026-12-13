package com.vivenotes.ui.ribbon.draw

import com.vivenotes.localization.Strings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.ui.Alignment
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.vivenotes.data.EraserMode
import com.vivenotes.ui.components.HoverTooltip
import com.vivenotes.ui.components.ScaledDropdownMenu
import com.vivenotes.ui.icons.DocumentSymbols
import com.vivenotes.ui.icons.DrawSymbols
import com.vivenotes.ui.ribbon.*
import com.vivenotes.workspace.*

object DrawRibbonTags {
    const val PenTool = "workspace-pen-tool"
    fun pen(index: Int) = if (index == 0) PenTool else "$PenTool-$index"
    fun penKit(index: Int) = "draw-pen-kit-$index"
    fun control(tool: String) = "$tool-control"
    fun icon(tool: String) = "$tool-icon"
    const val HighlighterTool = "workspace-highlighter-tool"
    const val HighlighterKit = "draw-highlighter-kit"
    const val LaserTool = "draw-laser"
    const val EraserTool = "workspace-eraser-tool"
    const val EraserModePicker = "workspace-eraser-mode"
    fun eraserMode(mode: EraserMode) = "workspace-eraser-mode-${mode.name}"
    const val ObjectLasso = "workspace-object-lasso"
    const val LassoKit = "draw-lasso-kit"
    const val ShapeKit = "draw-shape-kit"
    const val RulerTool = "draw-ruler-tool"
    const val RulerKit = "draw-ruler-kit"
}

@Composable
internal fun DrawRibbon(
    state: WorkspaceState,
    onStateChange: ((WorkspaceState) -> WorkspaceState) -> Unit,
    onShapeSettingsChange: (ShapeToolSettings) -> Unit = {},
    onInkSettingsChange: (InkSettings) -> Unit = {},
    canvasInk: Color = Color.Black,
    calculatorAvailable: Boolean = false,
    calculatorOpen: Boolean = false,
    onToggleCalculator: () -> Unit = {},
) {
    var kit by remember(state.selectedPageId) { mutableStateOf<String?>(null) }
    val enabled = state.drawToolsEnabled
    fun settings(value: InkSettings) {
        val normalized = value.normalized()
        onStateChange { it.setInkSettings(normalized) }
        onInkSettingsChange(normalized)
    }
    fun ink(tool: InkTool, index: Int = state.activePenIndex, pane: String) {
        if (state.inkTool == tool && (tool != InkTool.Pen || state.activePenIndex == index)) kit = pane
        else { kit = null; onStateChange { it.selectInkTool(tool, index) } }
    }
    RibbonBar(spacing = 2.dp) {
        repeat(3) { index ->
            val pane = DrawRibbonTags.penKit(index)
            val pen = state.inkSettings.pen(index)
            // What tells the pens apart is the colour of each, and its shape: a calligraphy pen shows its
            // nib, wholly in its ink (Android 591f742), where the others colour only their tip.
            val calligraphy = pen.brush == InkBrush.Calligraphy
            SplitTool(Strings.pen_value(index + 1), if (calligraphy) DrawSymbols.CalligraphyPenUp else DrawSymbols.Pen,
                state.inkTool == InkTool.Pen && state.activePenIndex == index,
                enabled, DrawRibbonTags.pen(index), pane,
                onClick = { ink(InkTool.Pen, index, pane) },
                onKit = { onStateChange { it.selectInkTool(InkTool.Pen, index) }; kit = pane },
                tip = if (calligraphy) null else DrawSymbols.PenTip,
                inkColor = if (pen.colorFollowsTheme) canvasInk else Color(pen.colorArgb),
                inkGlyph = calligraphy) {
                DrawToolkitPopup(kit == pane, { kit = null }) { PenKit(index, state.inkSettings, canvasInk, ::settings) }
            }
        }
        SplitTool(Strings.highlighter, DrawSymbols.Highlighter, state.inkTool == InkTool.Highlighter,
            enabled, DrawRibbonTags.HighlighterTool, DrawRibbonTags.HighlighterKit,
            onClick = { ink(InkTool.Highlighter, pane = DrawRibbonTags.HighlighterKit) },
            onKit = { onStateChange { it.selectInkTool(InkTool.Highlighter) }; kit = DrawRibbonTags.HighlighterKit },
            tip = DrawSymbols.HighlighterTip, inkColor = Color(state.inkSettings.highlighter.colorArgb).copy(alpha = 1f)) {
            ScaledDropdownMenu(kit == DrawRibbonTags.HighlighterKit, { kit = null }) { HighlighterKit(state.inkSettings, ::settings) }
        }
        // The last of the things held like a pen, and the one that lays nothing down. A plain
        // button, like Insert Space: it leaves nothing behind to configure, so clicking it again
        // opens no settings.
        RibbonIcon(DrawSymbols.StylusLaserPointer, Strings.laser_pointer, state.inkTool == InkTool.Laser,
            enabled, DrawRibbonTags.LaserTool) { kit = null; onStateChange { it.selectInkTool(InkTool.Laser) } }
        SplitTool(Strings.eraser, DrawSymbols.Eraser, state.inkTool == InkTool.Eraser,
            enabled, DrawRibbonTags.EraserTool, DrawRibbonTags.EraserModePicker,
            onClick = { ink(InkTool.Eraser, pane = DrawRibbonTags.EraserModePicker) },
            onKit = { onStateChange { it.selectInkTool(InkTool.Eraser) }; kit = DrawRibbonTags.EraserModePicker }) {
            ScaledDropdownMenu(kit == DrawRibbonTags.EraserModePicker, { kit = null }) { EraserKit(state.inkSettings, ::settings) }
        }
        // Like the shape tool: a click picks the lasso up, a click on the lasso in hand opens what it
        // can pick up (Android's second tap), and so does its chevron.
        SplitTool(Strings.lasso, DrawSymbols.Lasso, state.objectLassoArmed, enabled, DrawRibbonTags.ObjectLasso, DrawRibbonTags.LassoKit,
            onClick = { if (state.objectLassoArmed) kit = DrawRibbonTags.LassoKit else { kit = null; onStateChange { it.toggleObjectLasso() } } },
            onKit = { if (!state.objectLassoArmed) onStateChange { it.toggleObjectLasso() }; kit = DrawRibbonTags.LassoKit }) {
            ScaledDropdownMenu(kit == DrawRibbonTags.LassoKit, { kit = null }) {
                LassoKit(state.inkSettings.lasso) { lasso ->
                    onStateChange { it.setLassoSettings(lasso) }
                    onInkSettingsChange(state.inkSettings.copy(lasso = lasso).normalized())
                }
            }
        }
        RibbonIcon(DrawSymbols.InsertSpace, Strings.insert_space, state.drawPlacement == DrawPlacementTool.InsertSpace,
            enabled, "draw-insert-space") { kit = null; onStateChange { it.selectDrawPlacement(DrawPlacementTool.InsertSpace) } }
        SplitTool(Strings.shape, DrawSymbols.Shape, state.shapeToolArmed, enabled, ShapeMenuTags.ShapeTool, DrawRibbonTags.ShapeKit,
            onClick = { if (state.shapeToolArmed) kit = DrawRibbonTags.ShapeKit else { kit = null; onStateChange { it.toggleShapeTool() } } },
            onKit = { if (!state.shapeToolArmed) onStateChange { it.toggleShapeTool() }; kit = DrawRibbonTags.ShapeKit }) {
            ShapeMenu(kit == DrawRibbonTags.ShapeKit, state.shapeSettings, { kit = null },
                palette = state.inkSettings.palette, canvasInk = canvasInk,
                onPaletteColor = { settings(state.inkSettings.copy(palette = state.inkSettings.palette.withColorInFront(it))) }) {
                onStateChange { state -> state.setShapeSettings(it) }; onShapeSettingsChange(it)
            }
        }
        SplitTool(Strings.table, DrawSymbols.Table, state.drawPlacement == DrawPlacementTool.Table, enabled, TableTags.Tool, TableTags.Kit,
            onClick = { if (state.drawPlacement == DrawPlacementTool.Table) kit = TableTags.Kit else {
                kit = null; onStateChange { it.selectDrawPlacement(DrawPlacementTool.Table) }
            } }, onKit = { onStateChange { it.selectDrawPlacement(DrawPlacementTool.Table) }; kit = TableTags.Kit }) {
            DrawToolkitPopup(kit == TableTags.Kit, { kit = null }) { TableKit(state.inkSettings, canvasInk, ::settings) }
        }
        SplitTool(Strings.equation, DocumentSymbols.Function, state.drawPlacement == DrawPlacementTool.Equation,
            enabled, EquationTags.Tool, EquationTags.Kit, onClick = { kit = EquationTags.Kit }, onKit = { kit = EquationTags.Kit }) {
            ScaledDropdownMenu(kit == EquationTags.Kit, { kit = null }) {
                EquationKit { equation -> kit = null; onStateChange { it.armEquation(equation) } }
            }
        }
        SplitTool(Strings.ruler, DrawSymbols.Ruler, state.rulerVisible, enabled, DrawRibbonTags.RulerTool, DrawRibbonTags.RulerKit,
            onClick = { kit = null; onStateChange { it.toggleRuler() } },
            onKit = { onStateChange { it.copy(rulerVisible = true) }; kit = DrawRibbonTags.RulerKit }) {
            ScaledDropdownMenu(kit == DrawRibbonTags.RulerKit, { kit = null }) { RulerKit(state.inkSettings, ::settings) }
        }
        if (calculatorAvailable) RibbonIcon(DrawSymbols.Calculator, Strings.calculator, calculatorOpen,
            enabled, "draw-calculator", onClick = { kit = null; onToggleCalculator() })
    }
}

@Composable
private fun SplitTool(label: String, icon: ImageVector, selected: Boolean, enabled: Boolean, tag: String, kitTag: String,
                      onClick: () -> Unit, onKit: () -> Unit, tip: ImageVector? = null, inkColor: Color = Color.Unspecified,
                      /** Paint all of [icon] in [inkColor] while enabled, rather than only its [tip]. */
                      inkGlyph: Boolean = false,
                      popup: @Composable () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val tint = when {
        !enabled -> ribbonStyle.disabledText
        selected -> ribbonStyle.activeText
        hovered -> ribbonStyle.hoverText
        else -> ribbonStyle.normalText
    }
    Box {
        Row(Modifier.height(46.dp)
            .background(if (hovered && enabled) ribbonStyle.hover else Color.Transparent)
            .ribbonActiveIndicator(selected)
            .hoverable(interaction, enabled = enabled)
            .testTag(DrawRibbonTags.control(tag)), verticalAlignment = Alignment.CenterVertically) {
            HoverTooltip(label) {
                Box(Modifier.size(width = 36.dp, height = 46.dp)
                    .clickable(interactionSource = interaction, indication = null, enabled = enabled,
                        role = Role.Button, onClick = onClick)
                    .testTag(tag).semantics { contentDescription = label; this.selected = selected }
                    .padding(end = 2.dp), contentAlignment = Alignment.CenterEnd) {
                    Box(Modifier.size(18.dp).testTag(DrawRibbonTags.icon(tag))) {
                        if (tip != null) Icon(tip, null, Modifier.fillMaxSize(), tint = inkColor)
                        Icon(icon, null, Modifier.fillMaxSize(), tint = if (inkGlyph && enabled) inkColor else tint)
                    }
                }
            }
            HoverTooltip(Strings.value_settings(label)) {
                Box(Modifier.size(width = 18.dp, height = 46.dp)
                    .clickable(interactionSource = interaction, indication = null, enabled = enabled,
                        role = Role.DropdownList, onClick = onKit)
                    .testTag(kitTag).semantics { contentDescription = Strings.value_settings(label) },
                    contentAlignment = Alignment.Center) {
                    Icon(DocumentSymbols.ArrowDropDown, null, Modifier.size(14.dp), tint = tint)
                }
            }
        }
        popup()
    }
}
