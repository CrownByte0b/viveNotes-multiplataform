package com.vivenotes.ui.shell

import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.background
import androidx.compose.foundation.ScrollState
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.collectAsState
import com.vivenotes.spelling.SpellingIssue
import com.vivenotes.spelling.at
import com.vivenotes.ui.spelling.InkSpellingMarks
import com.vivenotes.ui.spelling.SpellingBackdrop
import com.vivenotes.ui.spelling.SpellingGuide
import com.vivenotes.ui.spelling.SpellingGuideBubble
import com.vivenotes.ui.spelling.SpellingSuggestionMenu
import com.vivenotes.ui.spelling.recordSpellingBackdrop
import androidx.compose.runtime.produceState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.areAnyPressed
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import com.vivenotes.data.rememberTextClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.dp
import com.vivenotes.data.PictureLibrary
import com.vivenotes.data.VideoThumbnailSource
import com.vivenotes.localization.Strings
import com.vivenotes.model.Outline
import com.vivenotes.model.PageDoc
import kotlinx.coroutines.withTimeoutOrNull
import com.vivenotes.model.ink.InkSample
import com.vivenotes.model.ink.InkSelection
import com.vivenotes.model.ink.InkSelectionChange
import com.vivenotes.model.ink.LineType
import com.vivenotes.model.ink.Ruler
import com.vivenotes.model.ink.RulerPoint
import com.vivenotes.model.ink.ShapeArm
import com.vivenotes.model.ink.ShapeCandidate
import com.vivenotes.model.ink.ShapeKind
import com.vivenotes.model.ink.vertexNear
import com.vivenotes.ui.canvas.CurveVertexMode
import com.vivenotes.ui.canvas.CurveVertexEdit
import com.vivenotes.ui.canvas.CurveVertexHandles
import com.vivenotes.ui.canvas.CurveVertexInsertionOverlay
import com.vivenotes.model.ink.StraightLine
import com.vivenotes.model.search.ContentHit
import com.vivenotes.model.search.ContentKind
import com.vivenotes.richtext.LinkTarget
import com.vivenotes.richtext.TextSelection
import com.vivenotes.ui.canvas.ApplyCanvasCursorWhilePressed
import com.vivenotes.ui.canvas.CanvasCursor
import com.vivenotes.ui.canvas.CanvasPointer
import com.vivenotes.ui.canvas.LocalStylusHover
import com.vivenotes.ui.canvas.StylusIndicator
import com.vivenotes.ui.canvas.drawStylusIndicator
import com.vivenotes.ui.canvas.stylusIndicatorAt
import com.vivenotes.ui.canvas.stylusReplacesCursor
import com.vivenotes.ui.canvas.CanvasTouchActions
import com.vivenotes.ui.canvas.FingerRole
import com.vivenotes.ui.canvas.TouchpadPinch
import com.vivenotes.ui.canvas.touchpadPinch
import com.vivenotes.ui.canvas.InkLayer
import com.vivenotes.ui.canvas.InkSelectionFrame
import com.vivenotes.ui.canvas.InkSelectionToolkit
import com.vivenotes.ui.canvas.InsertCursorBadge
import com.vivenotes.ui.canvas.LocalClipboardHtml
import com.vivenotes.ui.canvas.LocalObjectGrab
import com.vivenotes.ui.canvas.ObjectContextMenu
import com.vivenotes.ui.canvas.ObjectGrab
import com.vivenotes.ui.canvas.PageExtent
import com.vivenotes.ui.canvas.PreviewLayout
import com.vivenotes.ui.canvas.RichTextColors
import com.vivenotes.ui.canvas.RulerLayer
import com.vivenotes.ui.canvas.LaserLayer
import com.vivenotes.ui.canvas.TextCaretKeys
import com.vivenotes.ui.canvas.TextClipboardActions
import com.vivenotes.ui.canvas.CanvasClipboardActions
import com.vivenotes.ui.canvas.CanvasPasteProgress
import com.vivenotes.ui.components.ContextMenu
import com.vivenotes.ui.components.ContextMenuItem
import com.vivenotes.ui.icons.DocumentSymbols
import com.vivenotes.ui.keyboard.LocalKeyBindings
import com.vivenotes.workspace.ShortcutAction
import com.vivenotes.ui.canvas.canvasPointerIcon
import com.vivenotes.ui.canvas.canvasTouchGestures
import com.vivenotes.ui.canvas.detectTwoFingerDoubleTap
import com.vivenotes.ui.canvas.contentEdge
import com.vivenotes.ui.canvas.detectRulerGestures
import com.vivenotes.ui.canvas.documentExtent
import com.vivenotes.ui.canvas.followPointer
import com.vivenotes.ui.canvas.pendingInsert
import com.vivenotes.ui.canvas.selectedCanvasBounds
import com.vivenotes.ui.components.HoverTooltip
import com.vivenotes.ui.drop.FileDropHandler
import com.vivenotes.ui.drop.FileDropHighlight
import com.vivenotes.ui.drop.rememberPageFileDrop
import com.vivenotes.ui.ribbon.draw.*
import com.vivenotes.workspace.CanvasViewport
import com.vivenotes.workspace.InkPenSettings
import com.vivenotes.workspace.InkTool
import com.vivenotes.workspace.ObjectCommand
import com.vivenotes.workspace.PageContent
import com.vivenotes.workspace.RulerKind
import com.vivenotes.workspace.TableEdit
import com.vivenotes.workspace.WorkspaceState
import com.vivenotes.workspace.canGroupSelection
import com.vivenotes.workspace.selectionGrouped
import com.vivenotes.workspace.toggleSelectionGroup
import com.vivenotes.workspace.isPrimeObject
import com.vivenotes.workspace.isUnwritten
import com.vivenotes.workspace.movedBy
import com.vivenotes.workspace.primeHeight
import com.vivenotes.workspace.primeWidth
import com.vivenotes.workspace.titleFloor
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.vivenotes.diagnostics.DebugLog

@Composable
internal fun PageCanvas(
    state: WorkspaceState,
    searchHit: ContentHit?,
    searchRevealTick: Int,
    searchImageHighlight: com.vivenotes.model.ocr.PictureHighlight? = null,
    pictureHighlights: () -> Map<String, com.vivenotes.model.ocr.PictureHighlight> = { emptyMap() },
    pictures: PictureLibrary?,
    thumbnails: VideoThumbnailSource?,
    canvasOrigin: CanvasOrigin,
    keyboardPaste: CanvasKeyboardPaste,
    canvasClipboard: CanvasClipboardActions,
    canvasControl: CanvasViewControl,
    /** What an import placed from outside the canvas reads from it, and where it asks it to scroll. */
    placement: CanvasPlacement = remember { CanvasPlacement() },
    zoom: Float,
    /** Settings → Hardware: a finger uses the armed drawing tool rather than moving the page. */
    drawWithFinger: Boolean,
    onZoomChange: (Float) -> Unit,
    /** Two fingers tapped twice anywhere on the page: the page's undo. See [detectTwoFingerDoubleTap]. */
    onTwoFingerDoubleTap: () -> Unit = {},
    canvasDark: Boolean,
    showMargins: Boolean,
    /** A key in the text box being edited: true when a shortcut used it. */
    onTextShortcut: (KeyEvent) -> Boolean,
    editorFocusRequester: FocusRequester,
    canvasFocusRequester: FocusRequester,
    onTitleChange: (String) -> Unit,
    onFocusTextBox: (String) -> Unit,
    onClearCanvasFocus: () -> Unit,
    onInkEdit: (com.vivenotes.data.InkEdit, com.vivenotes.model.ink.InkPage) -> Unit,
    onSelectInk: (InkSelection) -> Unit,
    onInkSelectionChange: (InkSelectionChange) -> Unit,
    onSelectionGrouping: (WorkspaceState, WorkspaceState) -> Unit,
    inkMathAvailable: Boolean,
    onInkMath: (InkSelection) -> Unit,
    onInkRecolor: (InkSelection, Int, Boolean, InkSelectionChange?) -> Unit,
    onPreparedPaste: (WorkspaceState, WorkspaceState) -> Unit,
    onCreateShape: (Float, Float, Float, Float) -> Unit,
    onStraightenStroke: (StraightLine, InkPenSettings) -> Boolean = { _, _ -> false },
    onShapeRecognized: (ShapeCandidate, InkPenSettings) -> Boolean = { _, _ -> false },
    onForceShapeRecognition: (InkSelection) -> Unit = {},
    onCreateTextBox: (Float, Float) -> Unit,
    onPlaceEmptyTextBox: (String, Float, Float) -> Unit,
    onMoveTextBox: (String, Float, Float, Boolean) -> Unit,
    onMoveSelection: (Float, Float, Boolean) -> Unit,
    onResizeTextBox: (String, Float?, Float?, Boolean) -> Unit,
    onDeleteTextBox: (String) -> Unit,
    onPasteCanvas: (Float, Float) -> Unit,
    onSelectObject: (String) -> Unit,
    onMoveObject: (String, Float, Float, Boolean) -> Unit,
    onResizeObjects: (Float, Float, Float, Float, Boolean) -> Unit,
    onCopyObjects: () -> Unit,
    onDeleteObjects: () -> Unit,
    /** The prime object right-click menu's commands: on what is selected, or on this one object. */
    onObjectCommand: (ObjectCommand, String?) -> Unit = { _, _ -> },
    onToggleObjectLock: () -> Unit,
    onColorObjects: (Int, Boolean) -> Unit,
    onShapeLineType: (LineType) -> Unit,
    onShapeWidth: (Int) -> Unit,
    onShapeFill: (Int?) -> Unit,
    onShapeKind: (ShapeKind) -> Unit = {},
    onWaveFrequency: (String, Int) -> Unit = { _, _ -> },
    onMoveShapeEnd: (String, Boolean, Float, Float, Boolean) -> Unit,
    onMoveShapeArm: (String, ShapeArm, Float, Boolean) -> Unit,
    onMoveShapeVertex: (String, Int, Float, Float, Boolean) -> Unit = { _, _, _, _, _ -> },
    onAddShapeVertex: (String, String) -> Unit = { _, _ -> },
    onRemoveShapeVertex: (String, String, Boolean) -> Unit = { _, _, _ -> },
    onSelectObjectsInRect: (Float, Float, Float, Float) -> Unit,
    onSelectObjectsInLasso: (List<InkSample>, Map<String, Float>) -> Unit = { _, _ -> },
    onDrawObject: (Float, Float) -> Unit = { _, _ -> },
    onSpaceInsertion: (SpaceInsertion) -> Unit = {},
    onTableEdit: (TableEdit) -> Unit = {},
    graphActions: GraphToolkitActions? = null,
    graphRewrites: Map<String, GraphRewritePreview> = emptyMap(),
    onMutateGraph: (Outline.Graph, com.vivenotes.graph.GraphDrag) -> Unit = { _, _ -> },
    onTraceGraph: (String, Double) -> Unit = { _, _ -> },
    onGraphArea: (String, com.vivenotes.model.GraphInterval) -> Unit = { _, _ -> },
    onGraphParameter: (String, Int, Double) -> Unit = { _, _, _ -> },
    onEditGraphSliders: (String) -> Unit = {},
    graphableFormulas: GraphableFormulas = GraphableFormulas.None,
    onGraphEquation: (Outline.Equation) -> Unit = {},
    onOpenEquationInMath: ((Outline.Equation) -> Unit)? = null,
    onEquationChange: (com.vivenotes.workspace.PendingDrawEquation) -> Unit = {},
    onImageBackground: (Int?) -> Unit = {},
    /** The picture toolkit's Convert to text; null where nothing reads pictures. */
    pictureConversion: com.vivenotes.ui.ribbon.PictureConversionActions? = null,
    onToggleTodo: (outlineId: String, blockId: String) -> Unit,
    /** Applies a text command and gives the keyboard back to the text box. */
    onTextCommand: ((WorkspaceState) -> WorkspaceState) -> Unit,
    onTextLinkRequest: (String, TextSelection, LinkTarget) -> Unit,
    /** A right-click in a text box: edit that box, with this range selected. */
    onOpenTextMenu: (String, TextSelection) -> Unit,
    /** Edit a text box with this range selected, and give it the keyboard. */
    onEditTextAt: (String, TextSelection) -> Unit,
    onBodyChange: (String, TextFieldValue) -> Unit,
    /** What the page takes when files are dropped on it from outside the app; none, no drops. */
    fileDrops: List<FileDropHandler> = emptyList(),
    /** Handwriting spell checking: the red underlines, a word's suggestions and the spelling guide. */
    spelling: com.vivenotes.spelling.InkSpelling? = null,
    debugLog: DebugLog = DebugLog(),
    modifier: Modifier = Modifier,
) {
    val page = state.selectedPage
    val interaction = rememberCanvasInteractionState(page, state, zoom)
    val selectedCurve = (state.selectedPrimeObjects.singleOrNull() as? Outline.Shape)?.takeIf {
        it.kind.isCurvePath && !it.kind.isWave && it.lockGroup == null && state.selectedInk == null &&
            state.selectedTextOutlineIds.isEmpty() && page?.editable == true &&
            !state.notebookTransfer.running && !state.filePane.busy && state.inkTool == null &&
            !state.textToolArmed && state.drawPlacement == null
    }
    LaunchedEffect(selectedCurve?.id) {
        if (selectedCurve == null) { interaction.curveVertexEdit = null; interaction.curveVertexPreview = null }
    }
    LaunchedEffect(selectedCurve?.id, selectedCurve?.segments?.size) {
        if (selectedCurve == null || selectedCurve.segments.size <= 1 &&
            interaction.curveVertexEdit?.mode == CurveVertexMode.Remove) interaction.curveVertexEdit = null
        if (selectedCurve == null) interaction.curveVertexPreview = null
    }
    val currentEditTextAt by rememberUpdatedState(onEditTextAt)
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val horizontalScroll = rememberScrollState()
    val verticalScroll = rememberScrollState()
    // Zoom is this device's View setting, kept across pages; read through this in pointer handlers,
    // which outlive the composition that created them.
    val zoomState = rememberUpdatedState(zoom)
    val currentTwoFingerDoubleTap by rememberUpdatedState(onTwoFingerDoubleTap)
    // Read mode: the page only scrolls and zooms. [ReadModeShield] covers what is inside the page;
    // the handlers on this node, an ancestor of the shield, stand down through this.
    val readMode = state.readMode
    val currentReadMode by rememberUpdatedState(readMode)
    // Handwriting spelling: the open page's flagged words, the word whose menu is open, and the
    // spelling chosen for one, which stays where the word was while it is erased and written again.
    val spellingEnabled = spelling?.enabled?.collectAsState()?.value == true
    val spellingIssues = spelling?.issues?.collectAsState()?.value.orEmpty()
        .takeIf { spellingEnabled }.orEmpty().filter { it.pageId == page?.id }
    val spellingIssuesState = rememberUpdatedState(spellingIssues)
    var spellingMenu by remember(page?.id, spellingEnabled, readMode) { mutableStateOf<SpellingIssue?>(null) }
    // The pointer handlers outlive a spelling switch, which makes the state above anew: they open a
    // word through this, so it lands in the menu state this composition shows.
    val openSpellingMenu by rememberUpdatedState<(SpellingIssue) -> Unit> { spellingMenu = it }
    LaunchedEffect(spellingIssues) { if (spellingMenu != null && spellingMenu !in spellingIssues) spellingMenu = null }
    var spellingGuide by remember(page?.id, spellingEnabled) { mutableStateOf<SpellingGuide?>(null) }
    // Read mode shows the page as written: no underlines, and the guide waits for writing to resume.
    val shownGuide = spellingGuide.takeUnless { readMode }
    // While the menu or the guide is up, the canvas keeps what it draws for them to blur, as Android
    // records its page and ink: the page and its ink are one layer here.
    var canvasInWindow by remember { mutableStateOf(IntRect.Zero) }
    val canvasBackground = MaterialTheme.colorScheme.background
    val spellingBackdrop = if (spelling != null && (spellingMenu != null || shownGuide != null)) {
        val layer = rememberGraphicsLayer()
        remember(layer, canvasBackground) { SpellingBackdrop(layer, canvasBackground) { canvasInWindow } }
    } else null
    // Only with nothing selected, as on Android: a click then acts on the selection first.
    /**
     * The underlined word at page [point]. A tap is the selection's while anything is selected; a
     * right-click [overSelectedInk] still opens the word, because a left click on it selects its ink.
     */
    fun spellingAt(point: Offset, snapshot: WorkspaceState, overSelectedInk: Boolean = false): SpellingIssue? =
        if (currentReadMode || snapshot.selectedObjectIds.isNotEmpty() || snapshot.selectedTextOutlineIds.isNotEmpty() ||
            (!overSelectedInk && snapshot.selectedInk != null)) null
        else spellingIssuesState.value.at(point.x, point.y, 5f / zoomState.value)
    val visiblePageWindow: () -> Rect = remember(horizontalScroll, verticalScroll, zoomState, interaction.viewportPxState, density) {
        {
            val scale = zoomState.value * density.density
            val left = horizontalScroll.value / scale
            val top = verticalScroll.value / scale
            Rect(left, top, left + interaction.viewportPx.width / scale, top + interaction.viewportPx.height / scale)
        }
    }
    val pictureAssets = rememberViewportPictureAssets(page?.id, page?.document?.outlines.orEmpty(), pictures,
        visiblePageWindow, density.density * zoom)
    val currentZoomChange by rememberUpdatedState(onZoomChange)
    val zoomTracking = remember { ZoomTracking(zoom) }
    val ruler = if (state.rulerVisible && interaction.viewportPx.width > 0 && interaction.viewportPx.height > 0) {
        val center = interaction.rulerPlacement ?: Ruler(
            (horizontalScroll.value + interaction.viewportPx.width / 2f) / zoom / density.density,
            (verticalScroll.value + interaction.viewportPx.height / 2f) / zoom / density.density,
            0f, state.inkSettings.ruler.kind, state.inkSettings.ruler.diameterDp.toFloat())
        center.copy(kind = state.inkSettings.ruler.kind, sizeDp = if (state.inkSettings.ruler.kind == RulerKind.Straight)
            kotlin.math.hypot(interaction.viewportPx.width.toFloat(), interaction.viewportPx.height.toFloat()) / zoom / density.density * 2f
            else state.inkSettings.ruler.diameterDp.toFloat())
    } else null
    SideEffect { if (interaction.rulerPlacement == null && ruler != null) interaction.rulerPlacement = ruler }
    val currentRulerState = rememberUpdatedState(ruler)
    val currentRuler by currentRulerState
    val inkMoveScope = rememberCoroutineScope()
    val currentSelectInk by rememberUpdatedState(onSelectInk)
    val currentInkSelectionChange by rememberUpdatedState(onInkSelectionChange)
    val currentSelectionGrouping by rememberUpdatedState(onSelectionGrouping)
    val currentInkRecolor by rememberUpdatedState(onInkRecolor)
    val currentPreparedPaste by rememberUpdatedState(onPreparedPaste)
    fun finishInkMove(selection: InkSelection, offset: Offset) {
        if (interaction.inkMoveBusy) return
        interaction.inkMoveBusy = true
        inkMoveScope.launch {
            try {
                val change = withContext(Dispatchers.Default) { selection.move(offset.x, offset.y) }
                if (change != null) currentInkSelectionChange(change)
            } finally { interaction.inkDragOffset = Offset.Zero; interaction.inkMoveBusy = false }
        }
    }
    val currentSpaceInsertion by rememberUpdatedState(onSpaceInsertion)
    val currentDrawObject by rememberUpdatedState(onDrawObject)
    val objectGrab = remember(page?.id) { ObjectGrab() }
    val heldCursor = when {
        interaction.panActive -> CanvasCursor.AllScroll
        objectGrab.held -> CanvasCursor.Grabbing
        else -> null
    }
    ApplyCanvasCursorWhilePressed(heldCursor)
    val canvasPointer = remember { CanvasPointer() }
    // A stylus over the page with a Draw tool shows the tool's width at its tip instead of a cursor.
    val stylusHover = LocalStylusHover.current
    // No tool reaches the page in read mode, so no tool's width is shown on it either.
    val stylusCircleDp = StylusIndicator.diameterDp(state).takeUnless { readMode }
    val stylusErases = state.inkTool == InkTool.Eraser
    val stylusCursor = stylusReplacesCursor(canvasPointer, stylusHover, stylusCircleDp != null)
    val currentCreate by rememberUpdatedState(onCreateTextBox)
    val currentPlaceEmptyTextBox by rememberUpdatedState(onPlaceEmptyTextBox)
    val currentCreateShape by rememberUpdatedState(onCreateShape)
    val currentClearCanvasFocus by rememberUpdatedState(onClearCanvasFocus)
    val currentPaste by rememberUpdatedState(onPasteCanvas)
    val currentSelectObjects by rememberUpdatedState(onSelectObjectsInRect)
    val currentSelectObject by rememberUpdatedState(onSelectObject)
    val currentLassoSelect by rememberUpdatedState(onSelectObjectsInLasso)
    val currentMoveSelection by rememberUpdatedState(onMoveSelection)
    val currentDrawWithFingerState = rememberUpdatedState(drawWithFinger)
    val currentDrawWithFinger by currentDrawWithFingerState
    val flingDecay = rememberSplineBasedDecay<Float>()
    val touchScope = rememberCoroutineScope()
    val touchViewport = remember(page?.id, flingDecay) {
        CanvasTouchViewport(horizontalScroll, verticalScroll, zoom = { zoomTracking.applied },
            onZoom = { next ->
                // The pinch scrolls for its own zoom: recorded as applied, the ribbon's anchoring
                // below stands down when it arrives.
                zoomTracking.applied = next
                interaction.pendingViewport = null
                currentZoomChange(next)
            }, scope = touchScope, decay = flingDecay)
    }
    val currentStateValue = rememberUpdatedState(state)
    val currentState by currentStateValue
    fun groupSelection() {
        if (interaction.inkMoveBusy) return
        val before = currentState
        interaction.inkMoveBusy = true
        inkMoveScope.launch {
            try {
                val prepared = withContext(Dispatchers.Default) { before.toggleSelectionGroup() }
                currentSelectionGrouping(before, prepared)
            } finally { interaction.inkMoveBusy = false }
        }
    }
    val measuredTextHeights = remember(page?.id) { mutableStateMapOf<String, Float>() }
    val textMeasurementCache = remember(state.selectedNotebookId) { TextMeasurementCache() }
    val notebookPages = remember(state.notebooks, state.selectedNotebookId) {
        state.notebooks.firstOrNull { it.id == state.selectedNotebookId }?.sections
            ?.flatMap { it.pages }?.mapTo(HashSet()) { it.id }.orEmpty()
    }
    SideEffect { textMeasurementCache.retainPages(notebookPages) }
    val textLayouts = remember(page?.id) { mutableStateMapOf<String, TextLayoutResult>() }
    // How each box's preview is laid out, while it is drawn in place of the box's editor.
    val previewLayouts = remember(page?.id) { mutableMapOf<String, PreviewLayout>() }
    val titleFocus = remember { FocusRequester() }
    LaunchedEffect(page?.title) {
        val title = page?.title.orEmpty()
        if (interaction.titleValue.text != title) interaction.titleValue = TextFieldValue(title,
            TextRange(interaction.titleValue.selection.start.coerceAtMost(title.length), interaction.titleValue.selection.end.coerceAtMost(title.length)))
    }
    val imageSearchFocus = remember(page?.id) { mutableStateOf<com.vivenotes.ui.search.ImageSearchFocus?>(null) }
    LaunchedEffect(searchHit, searchImageHighlight, searchRevealTick, page?.id, page?.content) {
        imageSearchFocus.value = null
        if (searchHit?.unit?.pageId == page?.id && searchImageHighlight != null && page?.editable == true) {
            imageSearchFocus.value = com.vivenotes.ui.search.ImageSearchFocus(searchHit!!.unit.boxId, searchImageHighlight)
            kotlinx.coroutines.delay(1800)
            imageSearchFocus.value = null
        }
    }
    LaunchedEffect(searchHit, searchRevealTick, page?.id, page?.inkReady) {
        interaction.searchInkBounds = null
        val hit = searchHit
        if (hit?.unit?.pageId == page?.id && hit?.unit?.kind == ContentKind.Ink && page?.inkReady == true &&
            page.ink?.strokes?.any { it.id in hit.unit.inkStrokeIds } == true) {
            interaction.searchInkBounds = hit.unit.inkBounds
            kotlinx.coroutines.delay(1500)
            interaction.searchInkBounds = null
        }
    }
    LaunchedEffect(searchHit, searchImageHighlight, searchRevealTick, page?.id, page?.content) {
        val hit = searchHit ?: return@LaunchedEffect
        if (hit.unit.pageId != page?.id || page.editable != true) return@LaunchedEffect
        withFrameNanos { }
        withFrameNanos { }
        val outline = page.document.outlines.firstOrNull { it.id == (hit.unit.tableId ?: hit.unit.boxId) }
        val textLayout = textLayouts[hit.unit.boxId]
        val lineY = if (textLayout != null && hit.unit.kind == ContentKind.Text &&
            hit.editorStart < textLayout.layoutInput.text.length)
            textLayout.getBoundingBox(hit.editorStart).top / density.density else 0f
        val picture = (outline as? Outline.Image)?.takeIf { hit.unit.kind == ContentKind.Image }
        if (picture != null && searchImageHighlight != null) {
            val scale = density.density * zoom
            val target = com.vivenotes.ui.search.pictureSearchScrollTarget(picture, searchImageHighlight,
                visiblePageWindow(), Offset(horizontalScroll.maxValue / scale, verticalScroll.maxValue / scale))
            horizontalScroll.scrollTo((target.x * scale).roundToInt())
            verticalScroll.scrollTo((target.y * scale).roundToInt())
        } else {
            horizontalScroll.scrollTo((((hit.unit.inkBounds?.left ?: outline?.x ?: 0f) - 24f).coerceAtLeast(0f) * density.density * zoom).roundToInt())
            verticalScroll.scrollTo((((hit.unit.inkBounds?.top ?: outline?.y ?: 0f) + lineY - 40f).coerceAtLeast(0f) * density.density * zoom).roundToInt())
        }
        if (hit.unit.kind == ContentKind.Title && !page.document.style.hideTitle) {
            interaction.titleValue = TextFieldValue(page.title, TextRange(hit.editorStart.coerceIn(0, page.title.length),
                hit.editorEnd.coerceIn(0, page.title.length)))
            titleFocus.requestFocus()
        }
    }
    // Something landed from outside the canvas — a document's pages, which go under what is already
    // here and so usually below the window, where nothing on screen would say that they arrived. Left
    // alone when it is already where the eye is, so importing onto a fresh page does not move the title.
    val scrollTarget = placement.scrollTarget
    LaunchedEffect(scrollTarget, page?.id) {
        val target = scrollTarget ?: return@LaunchedEffect
        if (target.pageId != page?.id) return@LaunchedEffect
        val top = target.y * zoomState.value * density.density
        val windowHeight = interaction.viewportPx.height
        if (top < verticalScroll.value || top > verticalScroll.value + windowHeight * SCROLL_TARGET_COMFORTABLE) {
            val destination = (top - with(density) { SCROLL_TARGET_MARGIN.toPx() }).roundToInt().coerceAtLeast(0)
            // The objects arrive a frame or two before the canvas has grown to hold them, and a scroll
            // asked for sooner stops at the page's old end.
            withTimeoutOrNull(SCROLL_RANGE_WAIT_MS) { snapshotFlow { verticalScroll.maxValue }.first { it >= destination } }
            verticalScroll.animateScrollTo(destination)
        }
        placement.onScrollTargetHandled()
    }
    val textClipboard = TextClipboardActions(rememberTextClipboard(), onTextCommand, LocalClipboardHtml.current)
    val caretKeys = remember(page?.id) { TextCaretKeys() }
    /** Up, Down or End in the text box being edited, when [TextCaretKeys] moves the caret for it. */
    fun moveCaret(id: String, event: KeyEvent): Boolean {
        val snapshot = currentState
        if (snapshot.focusedTextOutlineId != id || snapshot.editorComposition != null) return false
        val layout = textLayouts[id] ?: return false
        val buffer = snapshot.richTextFor(id) ?: return false
        val moved = caretKeys.move(event, layout, buffer.text, buffer.selection) ?: return false
        currentEditTextAt(id, moved)
        return true
    }
    // The text box whose field holds the keyboard. Esc and a tap on the page end the editing but
    // not the field's focus, and the field would go on taking keys — Ctrl+Z as its own text undo,
    // and typing — so once its box is no longer the one being edited, the canvas takes the focus.
    LaunchedEffect(interaction.keyboardTextBox, state.focusedTextOutlineId) {
        val holder = interaction.keyboardTextBox ?: return@LaunchedEffect
        if (holder == currentState.focusedTextOutlineId) return@LaunchedEffect
        withFrameNanos { }
        if (interaction.keyboardTextBox == holder && holder != currentState.focusedTextOutlineId) {
            canvasFocusRequester.requestFocus()
        }
    }

    LaunchedEffect(zoom) {
        val previous = zoomTracking.applied
        zoomTracking.applied = zoom
        // The wheel asks for its own cursor-anchored scroll, and a pinch has scrolled already. A
        // change from the ribbon keeps the middle of the window still, except on an axis scrolled
        // to its start, whose page edge stays in view — zooming at the top of a page must not
        // scroll its title away. Page Width also brings the page's left edge to the window's.
        val requested = interaction.pendingViewport?.takeIf { it.zoom == zoom } ?: if (previous == zoom) null else {
            val alignLeft = canvasControl.alignLeftOnNextZoom
            val scrollX = horizontalScroll.value.toFloat()
            val scrollY = verticalScroll.value.toFloat()
            val anchored = CanvasViewport(previous, scrollX, scrollY).zoomTo(zoom,
                if (alignLeft || scrollX == 0f) 0f else interaction.viewportPx.width / 2f,
                if (scrollY == 0f) 0f else interaction.viewportPx.height / 2f)
            if (alignLeft) anchored.copy(scrollX = 0f) else anchored
        }
        canvasControl.alignLeftOnNextZoom = false
        requested ?: return@LaunchedEffect
        withFrameNanos { }
        horizontalScroll.scrollTo(requested.scrollX.roundToInt())
        verticalScroll.scrollTo(requested.scrollY.roundToInt())
        if (interaction.pendingViewport == requested) interaction.pendingViewport = null
    }

    // How far the canvas has been extended to meet the user, in whole screenfuls: a high-water
    // mark, so scrolling back never shrinks the canvas from under the scroll position, and quantised
    // so it changes about once a screenful rather than once a frame.
    LaunchedEffect(page?.id, interaction.viewportPx, zoom) {
        snapshotFlow {
            val across = interaction.viewportPx.width / zoom
            val down = interaction.viewportPx.height / zoom
            val x = if (across > 0f) ((horizontalScroll.value / zoom + across) / across).toInt() else 0
            val y = if (down > 0f) ((verticalScroll.value / zoom + down) / down).toInt() else 0
            x to y
        }.collect { (x, y) ->
            if (x > interaction.reachedX) interaction.reachedX = x
            if (y > interaction.reachedY) interaction.reachedY = y
        }
    }

    LaunchedEffect(page?.id, interaction.panActive) {
        if (!interaction.panActive) return@LaunchedEffect
        var previousFrame = withFrameNanos { it }
        while (interaction.panActive) {
            if (CanvasViewport.autoScrollResting(interaction.panPointer.x - interaction.panAnchor.x, interaction.panPointer.y - interaction.panAnchor.y)) {
                snapshotFlow { interaction.panPointer }.first {
                    !CanvasViewport.autoScrollResting(it.x - interaction.panAnchor.x, it.y - interaction.panAnchor.y)
                }
                previousFrame = withFrameNanos { it }
            }
            val frame = withFrameNanos { it }
            val elapsed = ((frame - previousFrame) / 1_000_000_000f).coerceIn(0f, 0.05f)
            previousFrame = frame
            val offset = interaction.panPointer - interaction.panAnchor
            val before = CanvasViewport(zoomState.value,
                horizontalScroll.value.toFloat(), verticalScroll.value.toFloat())
            val next = before.autoScrollBy(offset.x, offset.y, elapsed,
                horizontalScroll.maxValue.toFloat(), verticalScroll.maxValue.toFloat())
            horizontalScroll.dispatchRawDelta(next.scrollX - before.scrollX)
            verticalScroll.dispatchRawDelta(next.scrollY - before.scrollY)
        }
    }

    fun toPage(point: Offset): Offset = with(density) {
        Offset(
            ((point.x + horizontalScroll.value) / zoomState.value).toDp().value,
            ((point.y + verticalScroll.value) / zoomState.value).toDp().value,
        )
    }
    SideEffect { canvasOrigin.read = { toPage(Offset.Zero) } }
    val fileDrop = rememberPageFileDrop(debugLog)
    SideEffect {
        fileDrop.pageId = page?.takeIf { it.editable && !readMode }?.id
        fileDrop.handlers = fileDrops
        fileDrop.toPage = ::toPage
    }

    // A held row or column lasts while its table alone stays selected and still has it.
    val heldTable = interaction.heldTableAxis.heldIn(state)
    if (interaction.heldTableAxis != null && heldTable == null) SideEffect { interaction.heldTableAxis = null }

    // The page's size and edge, from everything on it: whether a chosen sheet still holds the
    // content decides whether it bounds the page or is only drawn as a guide.
    val inkEdge = remember(page?.ink) { page?.ink?.contentEdge() ?: Offset.Zero }
    /** How far down what is on [document] reaches, as drawn: text at the heights it wrapped to. */
    fun contentBottomOf(document: PageDoc, inkBottom: Float): Float = maxOf(inkBottom, document.outlines.maxOfOrNull { outline ->
        outline.y + if (outline is Outline.Text) measuredTextHeights[outline.id]
            ?: maxOf(150f, outline.minHeight) else measuredTextHeights[outline.id] ?: outline.primeHeight()
    } ?: 0f)
    val extent = page?.document?.let { document ->
        remember(document, inkEdge, measuredTextHeights) { derivedStateOf {
        PageExtent.of(
            document.style,
            contentRight = maxOf(inkEdge.x, document.outlines.maxOfOrNull { it.x + it.primeWidth() } ?: 0f),
            contentBottom = contentBottomOf(document, inkEdge.y),
        )
        } }.value
    }
    val currentExtentState = rememberUpdatedState(extent)
    val currentExtent by currentExtentState
    val currentInkEdge by rememberUpdatedState(inkEdge)
    SideEffect {
        canvasControl.viewportWidthDp = interaction.viewportPx.width / density.density
        canvasControl.pageWidthDp = extent?.page?.width?.value ?: 0f
        // Read when asked, not composed: nothing on screen depends on them.
        placement.visibleOrigin = { toPage(Offset.Zero) }
        placement.visibleWidth = { interaction.viewportPx.width / zoomState.value / density.density }
        placement.contentBottom = {
            currentState.selectedPage?.takeIf { it.id == page?.id }?.document?.let { contentBottomOf(it, currentInkEdge.y) }
        }
    }

    /** The canvas clipboard at page [point]; ink is laid out off the main thread, one paste at a time. */
    fun pasteCanvas(point: Offset) {
        if (!canvasClipboard.useInternal()) {
            canvasClipboard.pasteExternal(point.x, point.y)
            return
        }
        val before = currentState
        val clipboard = before.canvasClipboard
        debugLog.event("objects") { "paste ${clipboard.outlines.size} objects" + if (clipboard.ink != null) " with ink" else "" }
        if (before.canvasClipboard.ink == null) currentPaste(point.x, point.y)
        else if (!interaction.inkMoveBusy) {
            interaction.inkMoveBusy = true
            inkMoveScope.launch {
                try {
                    val prepared = withContext(Dispatchers.Default) { before.pasteCanvasAt(point.x, point.y) }
                    currentPreparedPaste(before, prepared)
                } finally { interaction.inkMoveBusy = false }
            }
        }
    }
    SideEffect {
        keyboardPaste.paste = paste@{
            val snapshot = currentState
            val style = snapshot.selectedPage?.takeIf { it.editable }?.document?.style ?: return@paste false
            if (!canvasClipboard.canPaste()) return@paste false
            val extent = currentExtent ?: return@paste false
            interaction.pastePoint = null
            pasteCanvas(keyboardPastePoint(canvasPointer.position?.let(::toPage), toPage(Offset.Zero), style) { x, y ->
                extent.canPlaceAt(style, x, y)
            })
            true
        }
    }

    /**
     * The prime object menu at page [point]: on object [objectId], which a right-click selects as a
     * click would unless it is already selected, or with null on the selection, whose frame it was in.
     * [tableCell] is the row and column of the cell the point is in, when the object is a table.
     */
    fun openObjectMenu(objectId: String?, point: Offset, tableCell: Pair<Int, Int>? = null) {
        focusManager.clearFocus()
        canvasFocusRequester.requestFocus()
        if (objectId != null && objectId !in currentState.selectedObjectIds) onSelectObject(objectId)
        interaction.pastePoint = null
        // Left as it is when the menu closes, so the cell's rows do not go before the menu has.
        interaction.objectMenuCell = tableCell
        interaction.objectMenu = point
    }

    fun showsMoveBar(box: Outline.Text, snapshot: WorkspaceState): Boolean =
        snapshot.textBoxMoveBarMode(box).shows(hovered = interaction.hoveredTextBox == box.id)

    fun hitsContent(point: Offset, snapshot: WorkspaceState): Boolean =
        snapshot.selectedPage?.ink?.let { ink -> ink.geometry?.selectAt(ink, point.x, point.y) != null } == true ||
        snapshot.selectedPage?.document?.outlines?.any { outline ->
            val height = if (outline is Outline.Text) measuredTextHeights[outline.id]
                ?: maxOf(150f, outline.minHeight) else measuredTextHeights[outline.id] ?: outline.primeHeight()
            // Room for the resize handle, which an unwritten box does not have.
            val margin = if (outline is Outline.Text && snapshot.focusedTextOutlineId == outline.id &&
                !outline.isUnwritten()) 16f else 0f
            val chromeTop = if (outline is Outline.Text && showsMoveBar(outline, snapshot)) TEXT_BOX_MOVE_BAR_DP
                else if (outline.id in snapshot.selectedObjectIds) 52f
                else if (outline is Outline.Table && snapshot.showsTableHandles(outline)) TEXT_BOX_MOVE_BAR_DP else 0f
            point.x >= outline.x - margin && point.x <= outline.x + outline.primeWidth() + margin &&
                point.y >= outline.y - chromeTop &&
                point.y <= outline.y + height + margin
        } == true

    /**
     * The object a click at page [point] lands on: the topmost prime object whose box holds it, in the
     * order the page draws them, which is what an object's own click answers to.
     */
    fun primeObjectAt(point: Offset, snapshot: WorkspaceState): Outline? =
        snapshot.selectedPage?.document?.outlines?.lastOrNull { outline ->
            outline.isPrimeObject() &&
                point.x >= outline.x && point.x <= outline.x + outline.primeWidth() &&
                point.y >= outline.y && point.y <= outline.y + (measuredTextHeights[outline.id] ?: outline.primeHeight())
        }

    fun hitsSelectedTransform(point: Offset, snapshot: WorkspaceState): Boolean {
        val outlines = snapshot.selectedPage?.document?.outlines ?: return false
        val group = selectedCanvasBounds(outlines,
            snapshot.selectedObjectIds + snapshot.selectedTextOutlineIds, measuredTextHeights, snapshot.selectedInk)
        val groupBody = group != null && point.x in (group.left - 6f)..(group.right + 6f) &&
            point.y in (group.top - 6f)..(group.bottom + 6f)
        val groupCorner = group != null && snapshot.selectedInk == null && snapshot.selectedTextOutlineIds.isEmpty() &&
            !snapshot.selectedObjectsLocked && listOf(
                Offset(group.left - 6f, group.top - 6f), Offset(group.right + 6f, group.top - 6f),
                Offset(group.left - 6f, group.bottom + 6f), Offset(group.right + 6f, group.bottom + 6f),
            ).any { (point - it).getDistance() <= 14f }
        val moveBar = outlines.any { outline ->
            outline is Outline.Text && outline.moveBarContains(point) && showsMoveBar(outline, snapshot) ||
                outline is Outline.Table && snapshot.tableMoveBarContains(outline, point)
        }
        val primeBounds = outlines.any { outline ->
            val margin = if (outline is Outline.Shape && outline.segments.isNotEmpty())
                maxOf(10f, outline.borderWidth / 2f + 9f) else 10f
            val height = measuredTextHeights[outline.id] ?: outline.primeHeight()
            outline.id in snapshot.selectedObjectIds && outline.isPrimeObject() &&
                point.x in (outline.x - margin)..(outline.x + outline.primeWidth() + margin) &&
                point.y in (outline.y - margin)..(outline.y + height + margin)
        }
        val vertexHandle = (snapshot.selectedPrimeObjects.singleOrNull() as? Outline.Shape)
            ?.takeIf { snapshot.selectedInk == null && snapshot.selectedTextOutlineIds.isEmpty() && it.lockGroup == null }
            ?.vertexNear(point.x, point.y, 24f / zoomState.value) != null
        return groupBody || groupCorner || moveBar || primeBounds || vertexHandle
    }

    /** The selected objects' toolbar, which sits just above their frame. */
    fun hitsSelectionToolbar(point: Offset, snapshot: WorkspaceState, reach: Float): Boolean {
        if (snapshot.selectedInk != null) return interaction.inkToolkitBoundsInView?.contains(Offset(
            point.x * zoomState.value * density.density - horizontalScroll.value,
            point.y * zoomState.value * density.density - verticalScroll.value)) == true
        val bounds = selectedCanvasBounds(snapshot.selectedPage?.document?.outlines.orEmpty(),
            snapshot.selectedObjectIds + snapshot.selectedTextOutlineIds, measuredTextHeights, snapshot.selectedInk) ?: return false
        return point.x in bounds.left..(bounds.left + 400f) && point.y in (bounds.top - reach)..bounds.top
    }

    // Android's split: a drawing tool has a finger only when fingers may draw; otherwise the finger
    // moves the page, except on the controls of what is selected.
    fun fingerRole(position: Offset): FingerRole {
        val snapshot = currentState
        val point = toPage(position)
        val toolArmed = snapshot.inkTool != null || snapshot.shapeToolArmed || snapshot.objectLassoArmed || snapshot.drawPlacement != null
        return when {
            interaction.curveVertexEdit != null -> FingerRole.Content
            currentRuler?.grabs(RulerPoint(point.x, point.y)) == true -> FingerRole.Content
            // Every other finger moves the page, and nothing under it is asked.
            currentReadMode -> FingerRole.Pan
            // What the free hand picked up under a drawing tool: the ink layer is over it, so the page
            // moves it. Not ink, which moves through its own preview, nor what is locked in place.
            snapshot.inkTool != null && snapshot.selectedInk == null && !snapshot.selectedObjectsLocked &&
                primeObjectAt(point, snapshot)?.id?.let { it in snapshot.selectedObjectIds } == true -> FingerRole.Hold
            hitsSelectedTransform(point, snapshot) || hitsSelectionToolbar(point, snapshot, reach = 80f) ->
                FingerRole.Content
            toolArmed && currentDrawWithFinger -> FingerRole.Tool
            toolArmed -> FingerRole.Pan
            hitsContent(point, snapshot) -> FingerRole.Content
            else -> FingerRole.PanAfterSlop
        }
    }
    val touchActions = rememberUpdatedState(object : CanvasTouchActions {
        override fun roleAt(position: Offset) = fingerRole(position)
        override fun pan(dx: Float, dy: Float) = touchViewport.pan(dx, dy)
        override fun fling(vx: Float, vy: Float) = touchViewport.fling(vx, vy)
        override fun stopFling() = touchViewport.stopFling()
        override fun pinch(focus: Offset, pan: Offset, zoomChange: Float) =
            touchViewport.pinch(focus, pan, zoomChange)
        override fun tap(position: Offset) {
            // The free hand's tap while the other holds a drawing tool (Android 3e0f885, 6d1ce88). It
            // does the two things a click does with nothing armed: opens the word under it, or picks
            // up the object under it, and on bare page puts down whatever was held. Never the third:
            // it opens no text box.
            val snapshot = currentState
            if (currentReadMode || snapshot.objectLassoArmed || snapshot.shapeToolArmed || snapshot.drawPlacement != null) return
            val point = toPage(position)
            spellingAt(point, snapshot)?.let { spellingMenu = it; return }
            focusManager.clearFocus()
            canvasFocusRequester.requestFocus()
            val target = primeObjectAt(point, snapshot)
            if (target != null) { if (target.id !in snapshot.selectedObjectIds) currentSelectObject(target.id) }
            else if (snapshot.hasObjectSelection || snapshot.focusedTextOutlineId != null) currentClearCanvasFocus()
        }
        override fun moveSelection(dx: Float, dy: Float, first: Boolean) {
            val scale = zoomState.value * density.density
            currentMoveSelection(dx / scale, dy / scale, first)
        }
        override fun doubleTap(position: Offset) {
            if (currentReadMode) return
            val snapshot = currentState
            val point = toPage(position)
            val style = snapshot.selectedPage?.document?.style ?: return
            if (canvasClipboard.canPaste() && !hitsContent(point, snapshot) &&
                !hitsSelectedTransform(point, snapshot) && !hitsSelectionToolbar(point, snapshot, reach = 80f) &&
                currentExtent?.canPlaceAt(style, point.x, point.y) == true) {
                interaction.pastePoint = point
            }
        }
    })

    Box(
        modifier
            .testTag(WorkspaceTestTags.PageCanvas)
            .then(fileDrop.modifier)
            .onSizeChanged { interaction.viewportPx = it }
            .onGloballyPositioned { canvasInWindow = IntRect(it.positionInWindow().round(), it.size) }
            .background(canvasBackground)
            .drawWithContent {
                drawContent()
                if (interaction.panActive) {
                    val c = interaction.panAnchor
                    val radius = 14.dp.toPx()
                    val ink = Color(0xFF30343B)
                    drawCircle(Color(0xFFF7F7F7), radius, c)
                    drawCircle(ink, radius, c, style = Stroke(width = 1.5.dp.toPx()))
                    drawCircle(ink, 2.dp.toPx(), c)
                    val arm = 6.dp.toPx()
                    val tip = 10.dp.toPx()
                    val wing = 2.5.dp.toPx()
                    for ((dx, dy) in listOf(0 to -1, 1 to 0, 0 to 1, -1 to 0)) {
                        val start = Offset(c.x + dx * arm, c.y + dy * arm)
                        val end = Offset(c.x + dx * tip, c.y + dy * tip)
                        drawLine(ink, start, end, 1.5.dp.toPx())
                        drawLine(ink, end, Offset(end.x - dx * wing - dy * wing,
                            end.y - dy * wing + dx * wing), 1.5.dp.toPx())
                        drawLine(ink, end, Offset(end.x - dx * wing + dy * wing,
                            end.y - dy * wing - dx * wing), 1.5.dp.toPx())
                    }
                }
                // Read while drawing, so a moving pen redraws only this.
                if (stylusCircleDp != null) canvasPointer.stylusIndicatorAt(stylusHover, stylusErases)?.let { center ->
                    drawStylusIndicator(center, stylusCircleDp * zoomState.value * this.density)
                }
            }
            .pointerHoverIcon(heldCursor?.let { canvasPointerIcon(it) }
                ?: if (stylusCursor) canvasPointerIcon(CanvasCursor.None) else PointerIcon.Default,
                overrideDescendants = heldCursor != null || stylusCursor)
            // Where the mouse is, for the badge beside it that shows what a click will insert.
            .followPointer(canvasPointer)
            .followTextBoxHover(page?.id, interaction.hoveredTextBoxState) { position ->
                if (currentReadMode) null
                else currentState.textBoxUnderMouse(toPage(position), interaction.hoveredTextBox, measuredTextHeights)
            }
            // Ahead of the page's own handlers: on the initial pass, the first modifier is asked first.
            // Keyed by the placement it writes, which is new for each page and each time the ruler is
            // shown: a handler started earlier would keep moving the placement of a ruler now gone.
            .pointerInput(interaction.rulerPlacementState) {
                val placement = interaction.rulerPlacementState
                detectRulerGestures({ currentRuler }, ::toPage) { placement.value = it }
            }
            // Before the touch gestures, which under a tool take every finger from its press.
            // Not in read mode, where nothing on the page changes.
            .pointerInput(Unit) { detectTwoFingerDoubleTap { if (!currentReadMode) currentTwoFingerDoubleTap() } }
            .canvasTouchGestures(touchActions)
            .pointerInput(page?.id) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val pinch = event.touchpadPinch
                        if (pinch != null) {
                            // A touchpad pinch zooms as two fingers on the screen do, but about the
                            // cursor, which stays put while the fingers move: the page point under
                            // it stays under it, as for Ctrl+wheel.
                            val change = event.changes.firstOrNull() ?: continue
                            when (pinch.phase) {
                                TouchpadPinch.Phase.Begin -> touchActions.value.stopFling()
                                TouchpadPinch.Phase.Update ->
                                    touchActions.value.pinch(change.position, Offset.Zero, pinch.zoomChange)
                                TouchpadPinch.Phase.End -> Unit
                            }
                            event.changes.forEach { it.consume() }
                        } else if (event.type == PointerEventType.Scroll && event.keyboardModifiers.isCtrlPressed) {
                            val change = event.changes.firstOrNull() ?: continue
                            val delta = if (change.scrollDelta.y != 0f) change.scrollDelta.y
                                else change.scrollDelta.x
                            val base = interaction.pendingViewport ?: CanvasViewport(zoomState.value,
                                horizontalScroll.value.toFloat(), verticalScroll.value.toFloat())
                            val next = base.wheel(delta, change.position.x, change.position.y)
                            if (next.zoom != base.zoom) {
                                interaction.pendingViewport = next
                                currentZoomChange(next.zoom)
                            }
                            event.changes.forEach { it.consume() }
                        }
                    }
                }
            }
            .pointerInput(page?.id) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull() ?: continue
                        if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed && !change.isConsumed) {
                            val point = toPage(change.position)
                            val snapshot = currentState
                            // A right-click on an underlined word offers its suggestions; consumed
                            // here, so a selection frame under it does not open its menu as well.
                            val word = spellingAt(point, snapshot, overSelectedInk = true)
                            if (word != null) {
                                focusManager.clearFocus()
                                canvasFocusRequester.requestFocus()
                                interaction.objectMenu = null
                                interaction.pastePoint = null
                                openSpellingMenu(word)
                                event.changes.forEach { it.consume() }
                                continue
                            }
                            val style = snapshot.selectedPage?.document?.style
                            if (style != null && !currentReadMode && !hitsContent(point, snapshot) &&
                                !hitsSelectedTransform(point, snapshot) &&
                                currentExtent?.canPlaceAt(style, point.x, point.y) == true) {
                                currentClearCanvasFocus()
                                focusManager.clearFocus()
                                canvasFocusRequester.requestFocus()
                                interaction.objectMenu = null
                                interaction.pastePoint = point.takeIf { canvasClipboard.canPaste() }
                                event.changes.forEach { it.consume() }
                                continue
                            }
                        }
                        // However a drag ended, an object is no longer held once every button is up.
                        if (event.type == PointerEventType.Release && !event.buttons.areAnyPressed) objectGrab.releaseAll()
                        if (interaction.panActive) {
                            if (event.type == PointerEventType.Move) interaction.panPointer = change.position
                            if (event.type == PointerEventType.Release && !event.buttons.isTertiaryPressed) {
                                interaction.panActive = false
                            }
                            event.changes.forEach { it.consume() }
                        } else if (event.type == PointerEventType.Press && event.buttons.isTertiaryPressed) {
                            interaction.panAnchor = change.position
                            interaction.panPointer = change.position
                            interaction.panActive = true
                            event.changes.forEach { it.consume() }
                        }
                    }
                }
            }
            .pointerInput(page?.id, zoom, state.inkTool, state.objectLassoArmed, state.textToolArmed, state.shapeToolArmed, state.drawPlacement, readMode) {
                // Clicks select, create and move; in read mode a click does nothing on the page.
                if (readMode) return@pointerInput
                detectCanvasSelectionGestures(
                    workspaceState = currentStateValue,
                    rulerState = currentRulerState,
                    fingerState = currentDrawWithFingerState,
                    extentState = currentExtentState,
                    inkMoveBusyState = interaction.inkMoveBusyState,
                    objectGrab = objectGrab,
                    drafts = CanvasGestureDrafts(interaction.spaceDraftState, interaction.shapeDraftState, interaction.lassoPath, interaction.lassoState, interaction.inkDragOffsetState, interaction.pastePointState),
                    density = density,
                    zoom = zoom,
                    focusManager = focusManager,
                    canvasFocusRequester = canvasFocusRequester,
                    inkMoveScope = inkMoveScope,
                    measuredTextHeights = measuredTextHeights,
                    toPage = ::toPage,
                    hitsContent = ::hitsContent,
                    emptyTextBoxAt = { point, snapshot -> snapshot.emptyTextBoxAt(point, measuredTextHeights) },
                    hitsSelectedTransform = ::hitsSelectedTransform,
                    hitsSelectionToolbar = ::hitsSelectionToolbar,
                    currentSelectInk = { currentSelectInk(it) },
                    finishInkMove = ::finishInkMove,
                    currentSpaceInsertion = { currentSpaceInsertion(it) },
                    currentCreateShape = { sx, sy, ex, ey -> currentCreateShape(sx, sy, ex, ey) },
                    currentLassoSelect = { path, heights -> currentLassoSelect(path, heights) },
                    currentSelectObjects = { l, t, r, b -> currentSelectObjects(l, t, r, b) },
                    currentDrawObject = { x, y -> currentDrawObject(x, y) },
                    currentCreate = { x, y -> currentCreate(x, y) },
                    currentPlaceEmptyTextBox = { id, x, y -> currentPlaceEmptyTextBox(id, x, y) },
                    currentClearCanvasFocus = { currentClearCanvasFocus() },
                    canPaste = { canvasClipboard.canPaste() },
                    spellingAt = ::spellingAt,
                    openSpelling = { openSpellingMenu(it) },
                )
            },
    ) {
        if (page == null) {
            Text(Strings.choose_a_page_to_begin, modifier = Modifier.align(Alignment.Center))
            return@Box
        }
        // A body still being read: for that instant there is nothing to draw and nothing to edit.
        if (page.content == PageContent.Unloaded) return@Box
        // Drags of what is on the page report here, for the grabbing cursor.
        CompositionLocalProvider(LocalObjectGrab provides objectGrab) {
        Box(Modifier.fillMaxSize().recordSpellingBackdrop(spellingBackdrop?.layer).horizontalScroll(horizontalScroll)
            .verticalScroll(verticalScroll)) {
            val pageExtent = extent ?: return@Box
            // The window onto the page, in page dp: what the viewport shows at this zoom.
            val window = with(density) { DpSize((interaction.viewportPx.width / zoom).toDp(), (interaction.viewportPx.height / zoom).toDp()) }
            val canvasSize = pageExtent.canvasSize(window, interaction.reachedX, interaction.reachedY, density, zoom)
            // Read while drawing, so scrolling redraws the ruling and recomposes nothing.
            val visibleWindow: () -> Rect = {
                val left = horizontalScroll.value / zoom
                val top = verticalScroll.value / zoom
                Rect(left, top, left + interaction.viewportPx.width / zoom, top + interaction.viewportPx.height / zoom)
            }
            val palette = canvasPalette(page.document.style, canvasDark)
            val darkPage = palette.background.luminance() < 0.45f
            val shapeInk = palette.ink
            val richColors = RichTextColors(
                // Android's `EditorStyle.accentColor`, for bullets, to-do boxes and quote stripes.
                accent = Color(0xFF4CAF50),
                link = if (darkPage) Color(0xFF8AB4F8) else Color(0xFF1A5FB4),
                codeBackground = palette.ink.copy(alpha = 0.1f),
            )
            ZoomedCanvas(zoom) {
                Box(Modifier.documentExtent(canvasSize).testTag(WorkspaceTestTags.CanvasExtent)) {
                    val groupBounds = selectedCanvasBounds(page.document.outlines,
                        state.selectedObjectIds + state.selectedTextOutlineIds, measuredTextHeights, state.selectedInk)
                    CanvasPaper(page.document.style, palette, pageExtent, canvasSize, zoom, visibleWindow,
                        showMargins, interaction.lasso, interaction.lassoPath)
                    CanvasDrafts(
                        state = state,
                        spaceDraft = interaction.spaceDraft,
                        shapeDraft = interaction.shapeDraft,
                        canvasSize = canvasSize,
                        visibleWindow = visibleWindow,
                        shapeInk = shapeInk
                    )
                    CanvasPageTitle(
                        page = page,
                        palette = palette,
                        titleState = interaction.titleValueState,
                        titleFocus = titleFocus,
                        onTitleChange = onTitleChange,
                        onClearCanvasFocus = onClearCanvasFocus
                    )
                    val previewOutlines = interaction.curveVertexPreview?.let { preview ->
                        page.document.outlines.map { if (it.id == preview.id) preview else it }
                    } ?: page.document.outlines
                    val displayedOutlines = if (interaction.inkDragOffset == Offset.Zero) previewOutlines else previewOutlines.map { outline ->
                        if (outline.id !in state.selectedObjectIds && outline.id !in state.selectedTextOutlineIds) outline
                        else if (outline is Outline.Text) outline.copy(x = outline.x + interaction.inkDragOffset.x, y = outline.y + interaction.inkDragOffset.y)
                        else outline.movedBy(interaction.inkDragOffset.x, interaction.inkDragOffset.y)
                    }
                    CanvasTextBoxes(
                        state = state,
                        viewport = visiblePageWindow,
                        searchTarget = searchHit?.unit?.boxId,
                        workspaceState = currentStateValue,
                        displayedOutlines = displayedOutlines,
                        measuredTextHeights = measuredTextHeights,
                        measurementCache = textMeasurementCache,
                        debugLog = debugLog,
                        textLayouts = textLayouts,
                        previewLayouts = previewLayouts,
                        menuState = interaction.textMenuState,
                        keyboardFocusState = interaction.keyboardTextBoxState,
                        hoveredTextBox = interaction.hoveredTextBoxState,
                        richColors = richColors,
                        palette = palette,
                        thumbnails = thumbnails,
                        textClipboard = textClipboard,
                        editorFocusRequester = editorFocusRequester,
                        onMoveTextBox = onMoveTextBox,
                        onResizeTextBox = onResizeTextBox,
                        onMoveSelection = onMoveSelection,
                        onCopyObjects = onCopyObjects,
                        onDeleteObjects = onDeleteObjects,
                        onOpenTextMenu = onOpenTextMenu,
                        onEditTextAt = onEditTextAt,
                        onToggleTodo = onToggleTodo,
                        onTextShortcut = onTextShortcut,
                        onMoveCaret = ::moveCaret,
                        onBodyChange = onBodyChange,
                        onFocusTextBox = onFocusTextBox,
                        onTextCommand = onTextCommand,
                        onTextLinkRequest = onTextLinkRequest,
                        onDeleteTextBox = onDeleteTextBox,
                        // The frame CanvasGroupSelection draws, which a selected box's bar lies over.
                        onSelectionMenu = if (groupBounds == null || state.selectedInk != null) null
                            else { point -> openObjectMenu(null, point) },
                    )
                    CanvasPrimeObjects(
                        viewport = visiblePageWindow,
                        searchTarget = searchHit?.unit?.tableId ?: searchHit?.unit?.boxId,
                        heldTable = heldTable,
                        onHoldTable = { axis ->
                            focusManager.clearFocus()
                            canvasFocusRequester.requestFocus()
                            interaction.heldTableAxis = axis
                            if (axis != null && currentState.selectedObjectIds != setOf(axis.tableId)) onSelectObject(axis.tableId)
                        },
                        onTableEdit = onTableEdit,
                        state = state,
                        workspaceState = currentStateValue,
                        displayedOutlines = displayedOutlines,
                        groupBounds = groupBounds,
                        measuredTextHeights = measuredTextHeights,
                        richColors = richColors,
                        shapeInk = shapeInk,
                        pictures = pictures,
                        pictureAssets = pictureAssets,
                        pictureHighlights = pictureHighlights,
                        searchImageFocus = imageSearchFocus.value,
                        paperColor = palette.background,
                        graphRewrites = graphRewrites,
                        onMutateGraph = onMutateGraph,
                        onTraceGraph = onTraceGraph,
                        onGraphArea = onGraphArea,
                        onGraphParameter = onGraphParameter,
                        onEditGraphSliders = onEditGraphSliders,
                        editorFocusRequester = editorFocusRequester,
                        canvasFocusRequester = canvasFocusRequester,
                        onMoveObject = onMoveObject,
                        onSelectObject = onSelectObject,
                        onResizeObjects = onResizeObjects,
                        onFocusTextBox = onFocusTextBox,
                        onBodyChange = onBodyChange,
                        onTextShortcut = onTextShortcut,
                        onMoveShapeEnd = onMoveShapeEnd,
                        onMoveShapeArm = onMoveShapeArm,
                        onObjectMenu = ::openObjectMenu,
                        onObjectCommand = onObjectCommand,
                    )
                    val inkEnabled = page.editable && page.inkReady && !state.notebookTransfer.running && !state.filePane.busy &&
                        !readMode
                    InkLayer(page.ink, canvasSize, shapeInk, visibleWindow, page.id,
                        state.inkTool.takeIf { inkEnabled && it != InkTool.Laser }, page.document.style.titleFloor, onInkEdit, zoom,
                        state.eraserMode, state.inkSettings, state.selectedInk, interaction.inkDragOffset, state.activePenIndex,
                        ruler, recognition = state.recognitionSettings, onStraightenStroke) { candidate, pen ->
                        val accepted = onShapeRecognized(candidate, pen)
                        if (accepted) {
                            interaction.awaitingRecognitionStyle =
                                com.vivenotes.ui.ribbon.draw.shapeStyleVariants(candidate.kind).isNotEmpty()
                            interaction.objectMenu = null
                        }
                        accepted
                    }
                    interaction.searchInkBounds?.let { bounds ->
                        Box(Modifier.offset(bounds.left.dp, bounds.top.dp)
                            .size((bounds.right - bounds.left).coerceAtLeast(1f).dp,
                                (bounds.bottom - bounds.top).coerceAtLeast(1f).dp)
                            .background(com.vivenotes.ui.search.SearchHighlightColor.copy(alpha = .24f))
                            .border(1.5.dp, com.vivenotes.ui.search.SearchHighlightColor.copy(alpha = .72f))
                            .testTag(com.vivenotes.ui.search.SearchTags.InkHighlight))
                    }
                    if (!readMode) InkSpellingMarks(spellingIssues, zoom) { spellingMenu = it }
                    ruler?.let { RulerLayer(it, canvasSize, palette.ink, zoom) { value -> interaction.rulerPlacement = value } }
                    // Light rather than an object: it lands on the ruler as readily as on the page.
                    LaserLayer(canvasSize, zoom, active = inkEnabled && state.inkTool == InkTool.Laser)
                    state.selectedInk?.let { selectedInk ->
                        if (groupBounds != null) InkSelectionFrame(selectedInk, groupBounds, interaction.inkDragOffset,
                            enabled = page.editable && page.inkReady && !state.notebookTransfer.running && !state.filePane.busy && !interaction.inkMoveBusy,
                            zoom = zoom, onFocus = { focusManager.clearFocus(); canvasFocusRequester.requestFocus() },
                            onOffset = { interaction.inkDragOffset = it }, onMove = ::finishInkMove)
                    }
                    CanvasGroupSelection(
                        state = state,
                        workspaceState = currentStateValue,
                        groupBounds = groupBounds,
                        measuredTextHeights = measuredTextHeights,
                        canvasFocusRequester = canvasFocusRequester,
                        onMoveSelection = onMoveSelection,
                        onResizeObjects = onResizeObjects,
                        onSelectionMenu = { point -> openObjectMenu(null, point) },
                    )
                    if (selectedCurve == null) CanvasObjectToolkit(
                        state = state,
                        groupBounds = groupBounds,
                        measuredTextHeights = measuredTextHeights,
                        shapeInk = shapeInk,
                        heldTable = heldTable,
                        onColorObjects = onColorObjects,
                        onTableEdit = onTableEdit,
                        onReleaseTable = { interaction.heldTableAxis = null },
                        onEquationChange = onEquationChange,
                        graphActions = graphActions,
                        graphableFormulas = graphableFormulas,
                        onGraphEquation = onGraphEquation,
                        onOpenEquationInMath = onOpenEquationInMath,
                        onShapeLineType = onShapeLineType,
                        onShapeWidth = onShapeWidth,
                        onShapeFill = onShapeFill,
                        onImageBackground = onImageBackground,
                        onCopyObjects = onCopyObjects,
                        onToggleObjectLock = onToggleObjectLock,
                        onGroupSelection = ::groupSelection,
                        groupingEnabled = !interaction.inkMoveBusy,
                        pictureConversion = pictureConversion,
                        onDeleteObjects = onDeleteObjects
                    )
                }
            }
        }
        }
        // Over the page and everything in it, under the chrome that follows. Composed after them, so it
        // is hit first, and it does not share: hit testing stops here.
        if (readMode) ReadModeShield(horizontalScroll, verticalScroll, Modifier.matchParentSize())
        selectedCurve?.let { curve ->
            val drawn = interaction.curveVertexPreview?.takeIf { it.id == curve.id } ?: curve
            val pageToView: (Offset) -> Offset = { point ->
                point * (zoom * density.density) - Offset(horizontalScroll.value.toFloat(), verticalScroll.value.toFloat())
            }
            if (interaction.curveVertexEdit == null) CurveVertexHandles(drawn, pageToView,
                zoom * density.density, onPreview = { interaction.curveVertexPreview = it },
                onMove = { id, index, x, y -> onMoveShapeVertex(id, index, x, y, true) },
                onMenu = { point -> openObjectMenu(curve.id, point) })
            CurveVertexInsertionOverlay(curve = curve,
                visible = interaction.curveVertexEdit?.shapeId == curve.id,
                mode = interaction.curveVertexEdit?.mode ?: CurveVertexMode.Add,
                pageToView = pageToView,
                onInsert = { segmentId ->
                    interaction.curveVertexEdit = null
                    onAddShapeVertex(curve.id, segmentId)
                },
                onRemove = { segmentId, atEnd ->
                    interaction.curveVertexEdit = null
                    onRemoveShapeVertex(curve.id, segmentId, atEnd)
                }, onDismiss = { interaction.curveVertexEdit = null })
            CanvasObjectToolkit(state = state, groupBounds = null, measuredTextHeights = measuredTextHeights,
                shapeInk = canvasPalette(page.document.style, canvasDark).ink, heldTable = null,
                onColorObjects = onColorObjects, onTableEdit = onTableEdit, onReleaseTable = {},
                onEquationChange = onEquationChange, onShapeLineType = onShapeLineType,
                onShapeWidth = onShapeWidth, onShapeFill = onShapeFill, onImageBackground = onImageBackground,
                onCopyObjects = onCopyObjects, onToggleObjectLock = onToggleObjectLock, onDeleteObjects = onDeleteObjects,
                curveVertexMode = interaction.curveVertexEdit?.mode,
                onCurveVertexMode = { mode ->
                    val next = CurveVertexEdit(curve.id, mode)
                    interaction.curveVertexEdit = if (interaction.curveVertexEdit == next) null else next
                }, shapePreview = drawn, pageToView = pageToView)
        }
        state.selectedInk?.let { selection ->
            val bounds = selectedCanvasBounds(page.document.outlines, state.selectedObjectIds + state.selectedTextOutlineIds,
                measuredTextHeights, selection) ?: return@let
            CanvasInkToolkitPosition(bounds, interaction.inkDragOffset, zoom * density.density,
                horizontalScroll, verticalScroll) { viewBounds ->
            val ink = canvasPalette(page.document.style, canvasDark).ink
            InkSelectionToolkit(selection, viewBounds, interaction.viewportPx, ink,
                enabled = page.editable && page.inkReady && !state.notebookTransfer.running && !state.filePane.busy && !interaction.inkMoveBusy,
                showColor = state.selectedTextOutlineIds.isEmpty(), onBoundsChange = { interaction.inkToolkitBoundsInView = it },
                showGroup = state.canGroupSelection, grouped = state.selectionGrouped,
                showMath = state.inkAndLinesSelection && inkMathAvailable,
                onMath = { onInkMath(selection) },
                onGroup = ::groupSelection,
                onCopy = onCopyObjects, onDelete = onDeleteObjects, onColor = { argb, followsTheme ->
                    if (!interaction.inkMoveBusy) {
                        interaction.inkMoveBusy = true
                        inkMoveScope.launch {
                            try {
                                val change = withContext(Dispatchers.Default) { selection.recolor(argb, followsTheme) }
                                currentInkRecolor(selection, argb, followsTheme, change)
                            } finally { interaction.inkMoveBusy = false }
                        }
                    }
                },
                showForceRecognition = true,
                onForceRecognition = { onForceShapeRecognition(selection) })
            }
        }
        // Where pastes from another app will land on this page, while they are read and downloaded.
        canvasClipboard.pendingPastes.filter { it.pageId == page.id }.forEach { pending ->
            key(pending.at) { CanvasPasteProgress(pending.at, zoom * density.density, horizontalScroll, verticalScroll) }
        }
        ContextMenu(
            anchor = interaction.pastePoint?.let { point ->
                Offset(point.x * zoom * density.density - horizontalScroll.value,
                    point.y * zoom * density.density - verticalScroll.value)
            },
            onDismiss = { interaction.pastePoint = null },
        ) {
            ContextMenuItem(label = Strings.paste, icon = DocumentSymbols.ContentPaste,
                shortcut = LocalKeyBindings.current.primary(ShortcutAction.Paste)?.label,
                enabled = canvasClipboard.canPaste(),
                onClick = {
                    interaction.pastePoint?.let(::pasteCanvas)
                    interaction.pastePoint = null
                }, modifier = Modifier.testTag(WorkspaceTestTags.CanvasPaste))
        }
        // A recognized shape arrives as a normal selection one composition later. Open its style menu
        // then; any other command that changes the selection leaves the flag untouched.
        if (interaction.awaitingRecognitionStyle) {
            val freshId = state.selectedObjectIds.singleOrNull()
            LaunchedEffect(freshId, page.id) {
                interaction.awaitingRecognitionStyle = false
                if (freshId != null) interaction.recognitionStyleShapeId = freshId
            }
        }
        val styleShape = state.selectedPrimeObjects.firstOrNull { it.id == interaction.recognitionStyleShapeId }
            as? Outline.Shape
        if (styleShape == null && interaction.recognitionStyleShapeId != null) {
            SideEffect { interaction.recognitionStyleShapeId = null }
        }
        val styleAnchor = styleShape?.let { shape ->
            Offset((shape.x + shape.width / 2f) * zoom * density.density - horizontalScroll.value,
                (shape.y + shape.height / 2f) * zoom * density.density - verticalScroll.value)
        }
        ShapeStylePopup(
            anchor = styleAnchor,
            kind = styleShape?.kind,
            enabled = page.editable,
            onPick = { kind ->
                interaction.recognitionStyleShapeId = null
                onShapeKind(kind)
            },
            onDismiss = { interaction.recognitionStyleShapeId = null },
            waveFrequency = styleShape?.waveFrequency ?: 1,
            onWaveFrequency = styleShape?.id?.let { id -> { frequency -> onWaveFrequency(id, frequency) } },
        )
        // Nothing left to act on — an undo, or the objects gone in a sync — closes it for good, so a
        // later selection does not bring it back.
        if (interaction.objectMenu != null && !state.hasObjectSelection) SideEffect { interaction.objectMenu = null }
        // One table right-clicked on a cell — a locked one, or one that holds only ink, whose cells
        // have no menu of their own — also offers that cell's row and column commands.
        val menuTable = (state.selectedPrimeObjects.singleOrNull() as? Outline.Table)?.takeIf {
            state.selectedObjectIds.size == 1 && state.selectedTextOutlineIds.isEmpty() && state.selectedInk == null
        }
        val menuCell = interaction.objectMenuCell
        val menuShape = (state.selectedPrimeObjects.singleOrNull() as? Outline.Shape)?.takeIf {
            state.selectedObjectIds.size == 1 && state.selectedTextOutlineIds.isEmpty() && state.selectedInk == null
        }
        ObjectContextMenu(
            own = if (menuTable == null &&
                (menuShape == null || com.vivenotes.ui.ribbon.draw.shapeStyleVariants(menuShape.kind).isEmpty())
            ) null else { {
                if (menuTable != null && menuCell != null) {
                    TableGridMenuItems(menuTable, menuCell.first, menuCell.second, page.editable) { edit ->
                        interaction.objectMenu = null
                        onTableEdit(edit)
                    }
                }
                if (menuShape != null) {
                    ShapeStyleMenuItems(menuShape.kind, page.editable,
                        onPick = { kind ->
                            interaction.objectMenu = null
                            onShapeKind(kind)
                        },
                        waveFrequency = menuShape.waveFrequency,
                        onWaveFrequency = { frequency ->
                            interaction.objectMenu = null
                            onWaveFrequency(menuShape.id, frequency)
                        })
                }
            } },
            anchor = interaction.objectMenu?.takeIf { state.hasObjectSelection }?.let { point ->
                Offset(point.x * zoom * density.density - horizontalScroll.value,
                    point.y * zoom * density.density - verticalScroll.value)
            },
            editable = page.editable,
            onCommand = { command ->
                interaction.objectMenu = null
                onObjectCommand(command, null)
            },
            onDismiss = { interaction.objectMenu = null },
        )
        if (spelling != null) {
            fun inView(x: Float, y: Float): Offset {
                val scale = zoomState.value * density.density
                return Offset(x * scale - horizontalScroll.value, y * scale - verticalScroll.value)
            }
            fun forget(issue: SpellingIssue) {
                spellingMenu = null
                if (spellingGuide?.word == issue.word) spellingGuide = null
            }
            spellingMenu?.let { issue ->
                key(issue) {
                    val choices by produceState<List<String>?>(null, issue) { value = spelling.suggestions(issue) }
                    val w = issue.word
                    SpellingSuggestionMenu(
                        // The word down to its underline, as Android's tap target reaches.
                        word = Rect(inView(w.left, w.top), inView(w.right, issue.underline + 5f / zoomState.value)),
                        choices = choices,
                        onDismiss = { spellingMenu = null },
                        onChoose = { choice ->
                            spellingMenu = null
                            spellingGuide = SpellingGuide(w, choice)
                            debugLog.event("spelling") { "suggestion chosen" }
                        },
                        onIgnore = { forget(issue); spelling.dismiss(issue, all = false) },
                        onAdd = { forget(issue); spelling.dismiss(issue, all = true) },
                        backdrop = spellingBackdrop,
                    )
                }
            }
            shownGuide?.let { guide ->
                SpellingGuideBubble(guide, wordInView = { word ->
                    Rect(inView(word.left, word.top), inView(word.right, word.bottom))
                }, backdrop = spellingBackdrop, onDismiss = { spellingGuide = null })
            }
        }
        if (state.selectedInk == null) SideEffect { interaction.inkToolkitBoundsInView = null }
        if (page.content == PageContent.Unreadable) {
            StatusBanner(
                UnreadablePageMessage,
                Modifier.align(Alignment.TopCenter).testTag(WorkspaceTestTags.UnreadablePage),
            )
        }
        // The zoom readout is also the quickest way back: a click returns to 100%. The Box holds the
        // corner: TooltipBox does not put its modifier on its outermost layout, so align is lost there.
        Box(Modifier.align(Alignment.BottomEnd).padding(12.dp)) {
            HoverTooltip(ResetZoomLabel, position = TooltipAnchorPosition.Above) {
                Surface(
                    onClick = { currentZoomChange(1f) },
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = MaterialTheme.shapes.small,
                    tonalElevation = 2.dp,
                    modifier = Modifier
                        .testTag(WorkspaceTestTags.ZoomIndicator)
                        .semantics {
                            contentDescription = ResetZoomLabel
                            stateDescription = Strings.canvas_zoom_value_percent((zoom * 100).roundToInt())
                        },
                ) {
                    Text(Strings.value((zoom * 100).roundToInt()),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
                }
            }
        }
        // Last, so it is drawn over everything on the page; a held cursor stands alone.
        InsertCursorBadge(if (heldCursor != null || readMode) null else state.pendingInsert(), canvasPointer, Modifier.matchParentSize())
        FileDropHighlight(fileDrop.hovering, Modifier.matchParentSize())
    }
}


private class ZoomTracking(var applied: Float)

internal class CanvasOrigin {
    var read: () -> Offset = { Offset.Zero }
}

@Composable
private fun CanvasInkToolkitPosition(
    bounds: Rect, offset: Offset, scale: Float, horizontal: ScrollState, vertical: ScrollState,
    content: @Composable (Rect) -> Unit,
) {
    content(Rect(
        (bounds.left + offset.x) * scale - horizontal.value,
        (bounds.top + offset.y) * scale - vertical.value,
        (bounds.right + offset.x) * scale - horizontal.value,
        (bounds.bottom + offset.y) * scale - vertical.value,
    ))
}

/**
 * Read mode's cover: one empty layer over the whole page that scrolls it and does nothing else
 * (Android f4f5868's `ReadModeShield`).
 *
 * A cover rather than a flag handed to each layer, because there is no single place a press is
 * decided inside the page: pictures, formulas, shapes and tables claim their own, a text box is a
 * text field, and the ink layer owns the page while a tool is armed. Hit testing stops at the topmost
 * sibling that does not share, so none of them is asked. The page's own handlers are on its
 * outermost node, an ancestor of this, and stand down in read mode themselves; touch panning and
 * pinching, Ctrl+wheel and touchpad zoom, the middle-button drag and the ruler are among them and
 * keep working.
 *
 * Its scrolling drives the same states the page's own `verticalScroll` and `horizontalScroll` do,
 * so the wheel moves the page as it would without it, and a pen drag moves it as a finger's does.
 */
@Composable
private fun ReadModeShield(horizontal: ScrollState, vertical: ScrollState, modifier: Modifier) {
    val layoutDirection = LocalLayoutDirection.current
    Box(
        modifier
            .testTag(WorkspaceTestTags.ReadModeShield)
            .scrollable(vertical, Orientation.Vertical,
                reverseDirection = ScrollableDefaults.reverseDirection(layoutDirection, Orientation.Vertical, false))
            .scrollable(horizontal, Orientation.Horizontal,
                reverseDirection = ScrollableDefaults.reverseDirection(layoutDirection, Orientation.Horizontal, false)),
    )
}
