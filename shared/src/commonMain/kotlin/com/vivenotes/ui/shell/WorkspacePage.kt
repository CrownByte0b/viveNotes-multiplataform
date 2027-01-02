package com.vivenotes.ui.shell

import com.vivenotes.diagnostics.DebugLog
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import com.vivenotes.data.rememberTextClipboard
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.KeyEvent
import com.vivenotes.data.PictureLibrary
import com.vivenotes.data.VideoThumbnailSource
import com.vivenotes.model.ink.InkSelection
import com.vivenotes.model.ink.ShapeCandidate
import com.vivenotes.model.search.ContentHit
import com.vivenotes.richtext.TextSelection
import com.vivenotes.ui.drop.rememberFileDropHandlers
import com.vivenotes.ui.ribbon.document.LinkEditorRequest
import com.vivenotes.workspace.updateGraphs
import com.vivenotes.workspace.fitGraphs
import com.vivenotes.workspace.zoomGraphs
import com.vivenotes.workspace.setGraphParameter
import com.vivenotes.ui.ribbon.draw.GraphToolkitActions
import com.vivenotes.ui.ribbon.draw.GraphMutations
import com.vivenotes.ui.ribbon.draw.EquationGraphs
import com.vivenotes.ui.ribbon.draw.GraphableFormulas
import com.vivenotes.ui.ribbon.draw.DrawMath
import com.vivenotes.workspace.InkPenSettings
import com.vivenotes.workspace.InputSettings
import com.vivenotes.workspace.ViewSettings
import com.vivenotes.workspace.ObjectCommand
import com.vivenotes.workspace.WorkspaceState
import com.vivenotes.workspace.applyPreparedSelectionGrouping
import com.vivenotes.workspace.runObjectCommand
import com.vivenotes.workspace.applyPreparedInkGeometry
import com.vivenotes.ui.canvas.LocalInkGeometryPublisher
import com.vivenotes.ui.canvas.LocalClipboardHtml
import com.vivenotes.ui.canvas.CanvasClipboardActions
import com.vivenotes.ui.canvas.CanvasPasteMeasurement
import com.vivenotes.ui.canvas.LocalWordSelectionActions
import com.vivenotes.ui.canvas.WordSelectionActions
import com.vivenotes.ui.canvas.TextClipboardActions
import com.vivenotes.workspace.addWordSelection
import com.vivenotes.workspace.activateTextSelection
import com.vivenotes.data.CanvasClipboardSource

@Composable
internal fun WorkspacePage(
    state: WorkspaceState,
    onStateChange: ((WorkspaceState) -> WorkspaceState) -> Unit,
    searchHit: ContentHit?,
    searchRevealTick: Int,
    searchQuery: String = "",
    searchImageHighlight: com.vivenotes.model.ocr.PictureHighlight? = null,
    pictureHighlights: () -> Map<String, com.vivenotes.model.ocr.PictureHighlight> = { emptyMap() },
    pictures: PictureLibrary?,
    thumbnails: VideoThumbnailSource?,
    canvasOrigin: CanvasOrigin,
    keyboardPaste: CanvasKeyboardPaste,
    canvasControl: CanvasViewControl,
    /** File ▸ Import ▸ File's view of the canvas; see [CanvasPlacement]. */
    placement: CanvasPlacement = remember { CanvasPlacement() },
    view: ViewSettings,
    input: InputSettings,
    canvasDark: Boolean,
    showMargins: Boolean,
    onZoomChange: (Float) -> Unit,
    /** The header's and the keyboard's undo, for two fingers tapped twice on the page. */
    onUndo: () -> Unit = {},
    onTextShortcut: (KeyEvent) -> Boolean,
    editorFocusRequester: FocusRequester,
    canvasFocusRequester: FocusRequester,
    modifier: Modifier,
    requestEditorFocus: () -> Unit,
    formulaReady: Boolean,
    drawMath: DrawMath?,
    onInkMath: (InkSelection) -> Unit,
    onShapeRecognized: (ShapeCandidate, InkPenSettings) -> Boolean = { _, _ -> false },
    onForceShapeRecognition: (InkSelection) -> Unit = {},
    applyEditorCommand: ((WorkspaceState) -> WorkspaceState) -> Unit,
    onLinkRequest: (LinkEditorRequest) -> Unit,
    debugLog: DebugLog = DebugLog(),
    /** Opens a graph's Sliders dialog, which belongs to the window. */
    onEditGraphSliders: (String) -> Unit = {},
    /** The equation toolkit's Math: the formula in the Math pane. Null where there is no pane. */
    onOpenEquationInMath: ((com.vivenotes.model.Outline.Equation) -> Unit)? = null,
    /** The picture toolkit's Convert to text; null where nothing reads pictures. */
    pictureConversion: com.vivenotes.ui.ribbon.PictureConversionActions? = null,
    /** Handwriting spell checking on the page; none, no underlines. */
    spelling: com.vivenotes.spelling.InkSpelling? = null,
) {
    val latestState by rememberUpdatedState(state)
    val latestOnStateChange by rememberUpdatedState(onStateChange)
    val selectionScope = rememberCoroutineScope()
    val graphMutations = remember(drawMath, selectionScope) { drawMath?.let { math ->
        GraphMutations(math.engine, selectionScope, { latestState }, { latestOnStateChange(it) }, debugLog)
    } }
    val equationGraphs = remember(drawMath, selectionScope) { drawMath?.let { math ->
        EquationGraphs(math.engine, selectionScope, { latestState }, { latestOnStateChange(it) }, debugLog)
    } }
    val graphActions = GraphToolkitActions(
        update = { change -> onStateChange { it.updateGraphs(it.selectedObjectIds, change) }; debugLog.event("graph") { "options updated" } },
        zoom = { factor -> onStateChange { it.zoomGraphs(it.selectedObjectIds, factor) }; debugLog.event("graph") { "window zoomed" } },
        fit = { onStateChange { it.fitGraphs(it.selectedObjectIds) }; debugLog.event("graph") { "window fitted" } },
        reset = { onStateChange { it.updateGraphs(it.selectedObjectIds) { graph -> graph.reset() } }; debugLog.event("graph") { "function reset" } },
        editSliders = { state.selectedObjectIds.singleOrNull()?.let(onEditGraphSliders) },
    )
    val density = LocalDensity.current
    val selectionWorker = remember(selectionScope) { CanvasSelectionWorker(selectionScope) }
    val selectionContext = CanvasSelectionContext(state.selectedPageId, state.objectLassoArmed,
        state.textToolArmed, state.shapeToolArmed, state.inkTool, state.drawPlacement,
        state.activePenIndex, view.zoom, input.drawWithFinger, density.density, density.fontScale)
    SideEffect { selectionWorker.updateContext(selectionContext) }
    DisposableEffect(selectionWorker) { onDispose { selectionWorker.close() } }
    val fileDrops = rememberFileDropHandlers(pictures, onStateChange, debugLog)
    val clipboardHtml = LocalClipboardHtml.current
    val clipboardManager = rememberTextClipboard()
    val latestEditorCommand by rememberUpdatedState(applyEditorCommand)
    val latestRequestFocus by rememberUpdatedState(requestEditorFocus)
    val wordActions = remember(clipboardManager, clipboardHtml) {
        WordSelectionActions({ latestState },
            add = { id, range ->
                latestOnStateChange { it.addWordSelection(id, range) }
                latestRequestFocus()
            },
            clear = { latestOnStateChange { it.copy(wordSelections = null) } },
            activate = { id, range -> latestOnStateChange { it.activateTextSelection(id, range) } },
            clipboard = TextClipboardActions(clipboardManager, { latestEditorCommand(it) }, clipboardHtml),
            edit = { latestEditorCommand(it) })
    }
    val canvasClipboard = remember(clipboardManager, clipboardHtml, pictures, selectionScope, debugLog) {
        CanvasClipboardActions({ latestState }, { latestOnStateChange(it) },
            clipboardManager, clipboardHtml, pictures, selectionScope, debugLog)
    }
    CompositionLocalProvider(com.vivenotes.ui.search.LocalPageSearchQuery provides searchQuery, LocalWordSelectionActions provides wordActions, LocalInkGeometryPublisher provides { source, prepared ->
        latestOnStateChange { it.applyPreparedInkGeometry(source, prepared) }
    }) {
    PageCanvas(
        onTwoFingerDoubleTap = onUndo,
        debugLog = debugLog,
        fileDrops = fileDrops,
        spelling = spelling,
        state = state,
        searchHit = searchHit,
        searchRevealTick = searchRevealTick,
        searchImageHighlight = searchImageHighlight,
        pictureHighlights = pictureHighlights,
        pictures = pictures,
        thumbnails = thumbnails,
        canvasOrigin = canvasOrigin,
        keyboardPaste = keyboardPaste,
        canvasClipboard = canvasClipboard,
        canvasControl = canvasControl,
        placement = placement,
        zoom = view.zoom,
        drawWithFinger = input.drawWithFinger,
        onZoomChange = onZoomChange,
        canvasDark = canvasDark,
        showMargins = showMargins,
        onTextShortcut = onTextShortcut,
        editorFocusRequester = editorFocusRequester,
        canvasFocusRequester = canvasFocusRequester,
        modifier = modifier,
        onTitleChange = { title -> onStateChange { it.updateSelectedPage(title = title) } },
        onFocusTextBox = { id ->
            onStateChange { current ->
                if (!current.textToolArmed && current.selectedPage?.document?.outlines?.any { it.id == id && it.groupId != null } == true)
                    current.selectObject(id) else current.focusTextBox(id)
            }
            if (!state.textToolArmed && state.selectedPage?.document?.outlines?.any { it.id == id && it.groupId != null } == true)
                canvasFocusRequester.requestFocus() else requestEditorFocus()
        },
        onClearCanvasFocus = { onStateChange { it.clearCanvasFocus() } },
        onInkEdit = { edit, rendered -> onStateChange { it.applyInkEdit(edit, rendered) } },
        onSelectInk = { selection -> onStateChange { it.selectInk(selection) } },
        onInkSelectionChange = { change -> onStateChange { it.applyInkSelectionChange(change) } },
        onSelectionGrouping = { before, prepared -> onStateChange { it.applyPreparedSelectionGrouping(before, prepared) } },
        inkMathAvailable = formulaReady,
        onInkMath = onInkMath,
        onInkRecolor = { source, argb, followsTheme, change -> onStateChange { current ->
            if (current.selectedInk !== source) current
            else if (change == null) current.colorSelectedObjects(argb, followsTheme)
            else current.applyInkSelectionChange(change, recolorOutlinesArgb = argb,
                recolorFollowsTheme = followsTheme)
        } },
        onPreparedPaste = { before, prepared -> onStateChange { it.applyPreparedCanvasPaste(before, prepared) } },
        onCreateShape = { sx, sy, ex, ey -> onStateChange { it.createShape(sx, sy, ex, ey) } },
        onStraightenStroke = { line, pen ->
            var accepted = false
            onStateChange {
                val next = if (it.selectedPageId == state.selectedPageId) it.createStraightLine(line, pen) else it
                accepted = next !== it
                next
            }
            accepted
        },
        onShapeRecognized = onShapeRecognized,
        onForceShapeRecognition = onForceShapeRecognition,
        onCreateTextBox = { x, y ->
            // Decided on what is on screen: a box placed there is the one that types next.
            val focusMoves = state.createTextBox(x, y).focusedTextOutlineId != state.focusedTextOutlineId
            onStateChange { it.createTextBox(x, y) }
            if (focusMoves) requestEditorFocus()
        },
        onPlaceEmptyTextBox = { id, x, y ->
            val focusMoves = state.focusedTextOutlineId != id
            onStateChange { it.placeEmptyTextBox(id, x, y) }
            if (focusMoves) requestEditorFocus()
        },
        onMoveTextBox = { id, dx, dy, history -> onStateChange { it.moveTextBox(id, dx, dy, history) } },
        onMoveSelection = { dx, dy, history -> onStateChange { it.moveSelectedObjects(dx, dy, history) } },
        onResizeTextBox = { id, width, height, history ->
            onStateChange { it.resizeTextBox(id, width, height, history) }
        },
        onDeleteTextBox = { id -> onStateChange { it.deleteTextBox(id) } },
        onPasteCanvas = { x, y -> onStateChange { it.pasteCanvasAt(x, y) } },
        onSelectObject = { id -> onStateChange { it.selectObject(id) } },
        onMoveObject = { id, dx, dy, history ->
            onStateChange { current ->
                val selected = if (id in current.selectedObjectIds) current else current.selectObject(id)
                selected.moveSelectedObjects(dx, dy, history)
            }
        },
        onResizeObjects = { ax, ay, sx, sy, history ->
            onStateChange { it.resizeSelectedObjects(ax, ay, sx, sy, history) }
        },
        onCopyObjects = {
            onStateChange { it.copySelectedObjects() }
            (clipboardHtml as? CanvasClipboardSource)?.markInternalCopy()
        },
        onDeleteObjects = { onStateChange { it.deleteSelectedObjects() } },
        onObjectCommand = { command, objectId ->
            debugLog.event("objects") { "menu ${command.name.lowercase()}" + if (objectId != null) " table" else "" }
            onStateChange { it.runObjectCommand(command, objectId) }
            // As the toolkit's Copy and Ctrl+X do: the system clipboard says the objects are ours now.
            if (command != ObjectCommand.Delete) (clipboardHtml as? CanvasClipboardSource)?.markInternalCopy()
        },
        onToggleObjectLock = { onStateChange { it.toggleObjectLock() } },
        onColorObjects = { argb, followsTheme -> onStateChange { it.colorSelectedObjects(argb, followsTheme) } },
        onShapeLineType = { type -> onStateChange { it.setSelectedShapeLineType(type) } },
        onShapeWidth = { width -> onStateChange { it.setSelectedShapeBorderWidth(width) } },
        onShapeFill = { argb -> onStateChange { it.setSelectedShapeFill(argb) } },
        onShapeKind = { kind -> onStateChange { it.setSelectedShapeKind(kind) } },
        onWaveFrequency = { id, frequency -> onStateChange { it.setWaveFrequency(id, frequency) } },
        onMoveShapeEnd = { id, atEnd, x, y, history ->
            onStateChange { it.moveShapeEnd(id, atEnd, x, y, history) }
        },
        onMoveShapeVertex = { id, index, x, y, history ->
            onStateChange { it.moveShapeVertex(id, index, x, y, history) }
            if (history) debugLog.event("shapes") { "curve vertex moved" }
        },
        onAddShapeVertex = { id, segmentId ->
            onStateChange { it.addShapeVertex(id, segmentId) }
            debugLog.event("shapes") { "curve vertex added" }
        },
        onRemoveShapeVertex = { id, segmentId, atEnd ->
            onStateChange { it.removeShapeVertex(id, segmentId, atEnd) }
            debugLog.event("shapes") { "curve vertex removed" }
        },
        onMoveShapeArm = { id, arm, along, history ->
            onStateChange { it.moveShapeArm(id, arm, along, history) }
        },
        onDrawObject = { x, y -> onStateChange { it.placeDrawObject(x, y) } },
        onSpaceInsertion = { insertion -> onStateChange { it.applySpaceInsertion(insertion) } },
        onTableEdit = { edit ->
            edit.logLine?.let { line -> debugLog.event("table") { line } }
            onStateChange { it.editTable(edit) }
        },
        graphActions = graphActions,
        graphRewrites = graphMutations?.pending.orEmpty(),
        onMutateGraph = { graph, drag -> graphMutations?.mutate(graph, drag) },
        onTraceGraph = { id, x -> onStateChange { it.updateGraphs(setOf(id)) { graph -> graph.copy(traceX = x) } }; debugLog.event("graph") { "tracer moved" } },
        onGraphArea = { id, area -> onStateChange { it.updateGraphs(setOf(id)) { graph -> graph.copy(area = area) } }; debugLog.event("graph") { "area bound moved" } },
        onGraphParameter = { id, index, value -> onStateChange { it.setGraphParameter(id, index, value) }; debugLog.event("graph") { "slider set" } },
        onEditGraphSliders = onEditGraphSliders,
        graphableFormulas = equationGraphs ?: GraphableFormulas.None,
        onGraphEquation = { equation -> equationGraphs?.graph(equation) },
        onOpenEquationInMath = onOpenEquationInMath.takeIf { drawMath != null },
        onEquationChange = { equation -> onStateChange { it.updateSelectedEquation(equation.latex, equation.width, equation.height) } },
        onImageBackground = { argb -> onStateChange { it.setSelectedImageBackground(argb) } },
        pictureConversion = pictureConversion,
        onSelectObjectsInLasso = { path, heights ->
            val captured = latestState
            if (captured.preparesCanvasLassoOffThread(path.size))
                selectionWorker.submit(captured, path, heights) { command -> latestOnStateChange(command) }
            else {
                selectionWorker.cancel()
                latestOnStateChange { it.selectObjectsInLasso(path, heights) }
            }
        },
        onSelectObjectsInRect = { l, t, r, b ->
            onStateChange { it.selectObjectsInRect(l, t, r, b) }
        },
        onToggleTodo = { outlineId, blockId -> onStateChange { it.toggleTodo(outlineId, blockId) } },
        onTextCommand = applyEditorCommand,
        onTextLinkRequest = { id, selection, target ->
            onLinkRequest(LinkEditorRequest(selection, target) { label, url, captured ->
                applyEditorCommand { current ->
                    current.focusTextBox(id).selectText(captured ?: selection).insertLink(label, url)
                }
            })
        },
        onOpenTextMenu = { id, selection ->
            onStateChange { it.activateTextSelection(id, selection) }
        },
        onEditTextAt = { id, selection ->
            onStateChange { current ->
                if (!current.textToolArmed && current.selectedPage?.document?.outlines?.any { it.id == id && it.groupId != null } == true)
                    current.selectObject(id)
                else (if (current.focusedTextOutlineId == id) current else current.focusTextBox(id)).selectText(selection)
            }
            if (!state.textToolArmed && state.selectedPage?.document?.outlines?.any { it.id == id && it.groupId != null } == true)
                canvasFocusRequester.requestFocus() else requestEditorFocus()
        },
        onBodyChange = { id, value ->
            onStateChange { current ->
                val focused = if (current.focusedTextOutlineId == id) current else current.focusTextBox(id)
                focused.editSelectedText(
                    value.text,
                    TextSelection(value.selection.start, value.selection.end),
                    value.composition?.let { TextSelection(it.start, it.end) },
                )
            }
        },
    )
    canvasClipboard.pendingLayout?.let { request ->
        CanvasPasteMeasurement(request, thumbnails) { canvasClipboard.completeLayout(request, it) }
    }
    // Measured here because only the canvas knows how its text wraps, as a paste's objects are; where
    // the content already on the page ends is a fact only it knows too.
    placement.pendingLayout?.let { request ->
        CanvasPasteMeasurement(request, thumbnails) { placement.complete(request, it) }
    }
    }
}
