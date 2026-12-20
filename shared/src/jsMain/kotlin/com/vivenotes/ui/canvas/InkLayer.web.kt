package com.vivenotes.ui.canvas

import com.vivenotes.workspace.InkSettings
import com.vivenotes.workspace.ShapeRecognitionSettings
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import com.vivenotes.data.InkEdit
import com.vivenotes.model.ink.InkPage
import com.vivenotes.workspace.InkTool

@Composable
internal actual fun PlatformInkLayer(
    page: InkPage?, canvasSize: DpSize, canvasInk: Color, visibleWindow: (() -> Rect)?,
    pageId: String, tool: InkTool?, titleFloorDp: Float, onEdit: (InkEdit, InkPage) -> Unit,
    zoom: Float,
    eraserMode: com.vivenotes.data.EraserMode,
    settings: InkSettings,
    selection: com.vivenotes.model.ink.InkSelection?,
    selectionOffset: androidx.compose.ui.geometry.Offset,
    penIndex: Int,
    ruler: com.vivenotes.model.ink.Ruler?,
    recognition: ShapeRecognitionSettings,
    onStraighten: (com.vivenotes.model.ink.StraightLine, com.vivenotes.workspace.InkPenSettings) -> Boolean,
    onShapeRecognized: (com.vivenotes.model.ink.ShapeCandidate, com.vivenotes.workspace.InkPenSettings) -> Boolean,
) { /* ByteInk has no Kotlin/JS build; the browser preview's ink is the Wasm target's. */ }
