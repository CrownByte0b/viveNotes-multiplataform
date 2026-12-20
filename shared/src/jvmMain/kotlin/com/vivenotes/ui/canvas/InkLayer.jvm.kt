package com.vivenotes.ui.canvas

import com.vivenotes.workspace.InkSettings
import com.vivenotes.workspace.ShapeRecognitionSettings
import com.vivenotes.workspace.ShapeRecognitionGroup
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.runtime.SideEffect
import com.vivenotes.ink.HighlighterLayers
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.DpSize
import androidx.ink.brush.InputToolType
import androidx.ink.geometry.ImmutableAffineTransform
import com.vivenotes.byteink.compose.*
import com.vivenotes.data.automaticColorOr
import com.vivenotes.data.InkEdit
import com.vivenotes.data.EraserMode
import com.vivenotes.ink.DesktopPartialEraseGesture
import com.vivenotes.ink.DesktopInkSegment
import com.vivenotes.ink.DesktopInkSceneData
import com.vivenotes.ink.DesktopErasePreparer
import com.vivenotes.ink.PartialEraseRequest
import com.vivenotes.ink.PartialEraseObservation
import com.vivenotes.ink.desktopGeometry
import com.vivenotes.ink.desktopEdit
import com.vivenotes.ink.forStorage
import com.vivenotes.ink.byteInkTool
import com.vivenotes.ink.withDesktopEdit
import com.vivenotes.model.ink.InkPage
import com.vivenotes.model.newId
import com.vivenotes.workspace.InkTool
import java.util.Collections
import java.util.IdentityHashMap
import kotlinx.coroutines.delay
import com.vivenotes.model.ink.RulerPoint
import com.vivenotes.model.ink.Ruler
import com.vivenotes.model.ink.StraightenHold
import com.vivenotes.model.ink.ShapeCandidate
import com.vivenotes.model.ink.ShapeHold
import com.vivenotes.model.ink.ShapeKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest

internal val LocalInkPreparationDispatcher = staticCompositionLocalOf<CoroutineDispatcher> { Dispatchers.Default }

@Composable
internal actual fun PlatformInkLayer(
    page: InkPage?, canvasSize: DpSize, canvasInk: Color, visibleWindow: (() -> Rect)?,
    pageId: String, tool: InkTool?, titleFloorDp: Float, onEdit: (InkEdit, InkPage) -> Unit,
    zoom: Float,
    eraserMode: EraserMode,
    settings: InkSettings,
    selection: com.vivenotes.model.ink.InkSelection?,
    selectionOffset: androidx.compose.ui.geometry.Offset,
    penIndex: Int,
    ruler: com.vivenotes.model.ink.Ruler?,
    recognition: ShapeRecognitionSettings,
    onStraighten: (com.vivenotes.model.ink.StraightLine, com.vivenotes.workspace.InkPenSettings) -> Boolean,
    onShapeRecognized: (ShapeCandidate, com.vivenotes.workspace.InkPenSettings) -> Boolean,
) {
    if (pageId.isEmpty()) return
    val snapshot = page ?: remember(pageId) { InkPage(pageId, emptyList()) }
    val native = remember(snapshot) { snapshot.desktopGeometry() }
    val preparationDispatcher = LocalInkPreparationDispatcher.current
    val erasePreparer = remember(pageId, preparationDispatcher) { DesktopErasePreparer(preparationDispatcher) }
    val geometryPublisher by rememberUpdatedState(LocalInkGeometryPublisher.current)
    val currentSnapshot by rememberUpdatedState(snapshot)
    val preparationDensity = LocalDensity.current
    var inkInputActive by remember(pageId) { mutableStateOf(false) }
    var pendingEraseCount by remember(pageId) { mutableIntStateOf(0) }
    LaunchedEffect(pageId, snapshot, selection, tool, eraserMode, zoom, titleFloorDp, preparationDensity, inkInputActive, pendingEraseCount) {
        if (geometryPublisher == null || selection != null || inkInputActive || pendingEraseCount != 0 ||
            !native.needsProjectionReclamation) return@LaunchedEffect
        val prepared = erasePreparer.reclaim(snapshot)
        coroutineContext.ensureActive()
        if (currentSnapshot === snapshot && !inkInputActive && pendingEraseCount == 0 && prepared !== snapshot)
            geometryPublisher?.invoke(snapshot, prepared)
    }
    if (tool == null && native.isEmpty) return
    val density = LocalDensity.current.density
    val diagnostics = LocalInkLayerDiagnostics.current
    val transform = remember(density) { ImmutableAffineTransform(density, 0f, 0f, 0f, density, 0f) }
    val renderer = remember(pageId) { InkPathRenderer() }
    val rasterCache = remember(pageId) { SegmentedInkRasterCache() }
    val additionsCache = remember(pageId) { InkSceneRasterCache() }
    // Per highlighter colour on the page, as the pen ink has: see HighlighterLayers.
    val highlightCaches = remember(pageId) { HashMap<Int, HighlightCaches>() }
    val controller = remember(pageId) { InkAuthoringController() }
    var frameRevision by remember(controller) { mutableLongStateOf(0L) }
    DisposableEffect(controller) { onDispose {
        controller.close()
        val log = com.vivenotes.data.PortedLogs.sink
        log.event("ink") { "viewport cache released ${rasterCache.work()}" }
        rasterCache.close()
        additionsCache.close()
        highlightCaches.values.forEach(HighlightCaches::close)
        highlightCaches.clear()
        diagnostics?.rasterReleased()
        renderer.clearCache()
    } }
    val pen = remember(tool, canvasInk, settings, penIndex) { settings.byteInkTool(tool, canvasInk.toArgb(), penIndex) }
    val currentPen by rememberUpdatedState(pen)
    val currentSettings by rememberUpdatedState(settings)
    val currentRecognition by rememberUpdatedState(recognition)
    val currentRuler by rememberUpdatedState(ruler)
    val currentStraighten by rememberUpdatedState(onStraighten)
    val currentShapeRecognized by rememberUpdatedState(onShapeRecognized)
    var holdCandidate by remember(controller) { mutableStateOf<HoldCandidate?>(null) }
    var holdRevision by remember(controller) { mutableIntStateOf(0) }
    /** The highlighter's straight band while the pen is down; see [StraightBand]. */
    var straightBand by remember(controller) { mutableStateOf<androidx.ink.strokes.Stroke?>(null) }
    LaunchedEffect(holdCandidate, holdRevision) {
        val candidate = holdCandidate ?: return@LaunchedEffect
        delay(1000)
        if (holdCandidate !== candidate || !controller.isDrawing) return@LaunchedEffect
        val titleFloor = titleFloorDp
        val line = candidate.straight?.line()
        if (line != null &&
            listOf(line.startX, line.startY, line.endX, line.endY).all { it.isFinite() && it >= 0f } &&
            minOf(line.startY, line.endY) >= titleFloor
        ) {
            if (candidate.commitLine(line)) {
                candidate.spendBoth()
                controller.cancel()
                frameRevision++
            }
            return@LaunchedEffect
        }
        val shape = candidate.shape?.candidate()
        if (shape != null &&
            listOf(shape.left, shape.top, shape.right, shape.bottom, shape.startX, shape.startY, shape.endX, shape.endY)
                .all { it.isFinite() && it >= 0f } &&
            minOf(shape.top, shape.startY, shape.endY) >= titleFloor &&
            candidate.commitShape(shape, candidate.pen)
        ) {
            candidate.spendBoth()
            controller.cancel()
            frameRevision++
        }
    }
    val currentPage by rememberUpdatedState(remember(snapshot, native) {
        if (snapshot.geometry === native) snapshot else snapshot.copy(geometry = native)
    })
    val currentNative by rememberUpdatedState(native)
    val currentCallback by rememberUpdatedState(onEdit)
    var erasing by remember(pageId, tool) { mutableStateOf(emptySet<String>()) }
    var eraserPoint by remember(pageId, tool) { mutableStateOf<Offset?>(null) }
    var eraseObservation by remember(pageId, tool, eraserMode, density, zoom, titleFloorDp) { mutableStateOf<PartialEraseObservation?>(null) }
    var erasePreview by remember(pageId, tool, eraserMode, density, zoom, titleFloorDp, snapshot) { mutableStateOf<InkPage?>(null) }
    LaunchedEffect(pageId, tool, eraserMode, density, zoom, titleFloorDp, snapshot) {
        snapshotFlow { eraseObservation }.collectLatest { observation ->
            if (observation == null) { erasePreview = null; return@collectLatest }
            withFrameNanos { }
            val request = observation.request()
            val result = erasePreparer.prepare(request)
            if (eraseObservation === observation && currentPage === request.page) erasePreview = result?.second
        }
    }
    val displayed = erasePreview?.desktopGeometry() ?: native
    val moving = (selection as? com.vivenotes.ink.DesktopInkSelection)?.takeIf {
        selectionOffset != Offset.Zero && it.page.geometry === native
    }
    fun exclusions(rows: Set<String>, entries: Map<String, List<InkSceneStroke>>,
                   byProjection: Map<com.vivenotes.byteink.kit.InkProjectionKey, InkSceneStroke>): Set<InkSceneStroke> =
        inkSceneExclusions(rows, entries, displayed.excludedProjections, byProjection, moving?.held?.projections.orEmpty())
    fun sceneData(segment: DesktopInkSegment, base: Boolean): DesktopInkSceneData =
        segment.sceneData(canvasInk.toArgb()) { diagnostics?.sceneBuilt(base) }
    val stableSceneData = remember(pageId, canvasInk) { IdentityHashMap<DesktopInkSegment, DesktopInkSceneData>() }
    val stableScenes = remember(displayed.base, displayed.retainedSegments, canvasInk) {
        val segments = listOf(displayed.base) + displayed.retainedSegments
        val kept = Collections.newSetFromMap(IdentityHashMap<DesktopInkSegment, Boolean>()).apply { addAll(segments) }
        stableSceneData.keys.retainAll(kept)
        segments.map { segment -> stableSceneData.getOrPut(segment) { sceneData(segment, segment === displayed.base) } }
    }
    val stableLayers = remember(stableScenes, displayed.excludedRows, displayed.excludedProjections, erasing, moving) {
        val rows = if (erasing.isEmpty()) displayed.excludedRows else displayed.excludedRows + erasing
        stableScenes.map { data -> InkSceneLayer(data.scene, data.within(data.scene, exclusions(rows, data.byRow, data.byProjection))) }
    }
    val additionsData = remember(displayed.additions, canvasInk) { sceneData(displayed.additions, false) }
    val additionsLayer = remember(additionsData, displayed.excludedRows, displayed.excludedProjections, erasing, moving) {
        val rows = if (erasing.isEmpty()) displayed.excludedRows else displayed.excludedRows + erasing
        InkSceneLayer(additionsData.scene, additionsData.within(additionsData.scene,
            exclusions(rows, additionsData.byRow, additionsData.byProjection)))
    }
    // Highlighters, by colour: each colour goes down once, under all the pen ink, whichever segment
    // its strokes are in. Its stable segments and its additions are cached apart, as the pen ink's
    // are, so writing a highlighter redraws only the additions.
    val stableHighlights = remember(stableScenes, displayed.excludedRows, displayed.excludedProjections, erasing, moving) {
        val rows = if (erasing.isEmpty()) displayed.excludedRows else displayed.excludedRows + erasing
        val byColor = LinkedHashMap<Int, MutableList<InkSceneLayer>>()
        stableScenes.forEach { data ->
            if (data.highlighters.isEmpty()) return@forEach
            val excluded = exclusions(rows, data.byRow, data.byProjection)
            data.highlighters.forEach { (color, scene) ->
                byColor.getOrPut(color, ::ArrayList) += InkSceneLayer(scene, data.within(scene, excluded))
            }
        }
        byColor
    }
    val additionHighlights = remember(additionsData, displayed.excludedRows, displayed.excludedProjections, erasing, moving) {
        if (additionsData.highlighters.isEmpty()) return@remember emptyMap()
        val rows = if (erasing.isEmpty()) displayed.excludedRows else displayed.excludedRows + erasing
        val excluded = exclusions(rows, additionsData.byRow, additionsData.byProjection)
        additionsData.highlighters.mapValues { (_, scene) -> InkSceneLayer(scene, additionsData.within(scene, excluded)) }
    }
    val highlightColors = remember(stableHighlights, additionHighlights) {
        LinkedHashSet<Int>().apply { addAll(stableHighlights.keys); addAll(additionHighlights.keys) }
    }
    // A colour that has left the page takes its rasters with it.
    SideEffect {
        val gone = highlightCaches.keys - highlightColors
        gone.forEach { highlightCaches.remove(it)?.close() }
    }
    val movingStrokes = remember(moving) {
        moving?.page?.desktopGeometry()?.selectedProjections(moving.held.projections).orEmpty()
    }
    fun cancelGesture() {
        if (controller.isDrawing) {
            controller.cancel()
            frameRevision++
        }
    }
    val timing = remember(controller) { InkGestureTiming() }
    LaunchedEffect(controller) {
        snapshotFlow { controller.isDrawing to controller.hasPendingInputs }.collect {
            while (controller.isUpdateNeeded()) {
                withFrameNanos {
                    if (controller.advance(timing.uptime())) {
                        diagnostics?.shapeAdvanced()
                        frameRevision++
                    }
                }
            }
        }
    }
    val input = if (tool == null) Modifier else if (tool == InkTool.Eraser)
        Modifier.pointerInput(pageId, tool, penIndex, eraserMode, settings.eraser.sizeDp, density, zoom, titleFloorDp) {
            coroutineScope {
                var anchor = currentPage
                var projected = anchor
                var generation = 0L
                fun refresh(): Boolean {
                    if (currentPage === anchor || currentPage === projected) {
                        anchor = currentPage
                        return true
                    }
                    anchor = currentPage
                    projected = anchor
                    generation++
                    return false
                }
                val completed = Channel<Triple<PartialEraseRequest, Long, (InkEdit, InkPage) -> Unit>>(Channel.UNLIMITED)
                var queueActive = true
                val worker = launch {
                    for ((request, capturedGeneration, callback) in completed) {
                        try {
                        refresh()
                        if (capturedGeneration != generation) continue
                        val rebased = request.onPage(projected)
                        val result = erasePreparer.prepare(rebased)
                        refresh()
                        if (capturedGeneration != generation) continue
                        result?.let { (edit, updated) ->
                            projected = updated
                            if (eraseObservation?.id != request.id) eraseObservation = eraseObservation?.onPage(updated)
                            callback(edit, updated)
                        }
                        if (eraseObservation?.id == request.id) { eraseObservation = null; erasePreview = null }
                        } finally { if (queueActive) pendingEraseCount-- }
                    }
                }
                try {
                    awaitEachInkGesture {
                        val down = awaitInkDown()
                        if ((down.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) ||
                            down.position.y < titleFloorDp * density) {
                            return@awaitEachInkGesture
                        }
                        refresh()
                        inkInputActive = true
                        val capturedGeneration = generation
                        val gesture = DesktopPartialEraseGesture(projected, density, settings.eraser.sizeDp, mode = eraserMode)
                        val callback = currentCallback
                        fun observe(sample: InkPointerSample, position: Offset) {
                            gesture.observe(sample)
                            eraserPoint = position
                        }
                        diagnostics?.inputObserved()
                        observe(down.inkSample(includePressure = false), down.position)
                        eraseObservation = gesture.observation(projected)
                        down.consume()
                        var finished = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                            if (change == null || change.isConsumed || !refresh() || generation != capturedGeneration ||
                                (down.type == PointerType.Touch && event.changes.count { it.pressed && it.type == PointerType.Touch } > 1)) break
                            diagnostics?.inputObserved(1 + change.historical.size)
                            change.historical.forEach { historical ->
                                observe(change.inkSample(historical.position, historical.uptimeMillis, false), historical.position)
                            }
                            observe(change.inkSample(includePressure = false), change.position)
                            eraseObservation = gesture.observation(projected)
                            finished = change.changedToUpIgnoreConsumed() ||
                                (down.type == PointerType.Mouse && !event.buttons.isPrimaryPressed)
                            change.consume()
                            if (finished) break
                        }
                        if (finished) {
                            val observation = gesture.observation(projected)
                            val request = observation.request()
                            eraseObservation = observation
                            pendingEraseCount++
                            if (completed.trySend(Triple(request, capturedGeneration, callback)).isFailure) pendingEraseCount--
                        } else { eraseObservation = null; erasePreview = null }
                        eraserPoint = null
                        inkInputActive = false
                    }
                } finally {
                    queueActive = false
                    completed.close()
                    worker.cancel()
                    inkInputActive = false
                    pendingEraseCount = 0
                    eraseObservation = null
                    erasePreview = null
                    eraserPoint = null
                }
            }
        }
    else Modifier.pointerInput(pageId, tool, penIndex, density, zoom, titleFloorDp, recognition) {
        try {
            awaitEachInkGesture {
                val down = awaitInkDown()
                if (down.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachInkGesture
                if (down.position.y < titleFloorDp * density) return@awaitEachInkGesture
                inkInputActive = true
                diagnostics?.inputObserved()
                val capturedTool = currentPen
                val capturedPreset = currentSettings.pen(penIndex)
                val capturedRecognition = currentRecognition
                val callback = currentCallback
                val straightCallback = currentStraighten
                val shapeCallback = currentShapeRecognized
                val capturedRuler = currentRuler?.takeIf {
                    it.engages(RulerPoint(down.position.x / density, down.position.y / density), Ruler.SNAP_TOLERANCE_DP)
                }
                val side = capturedRuler?.sideOf(RulerPoint(down.position.x / density, down.position.y / density))
                fun sample(change: PointerInputChange, point: Offset = change.position, time: Long = change.uptimeMillis,
                           pressure: Boolean = true): InkPointerSample {
                    val mapped = if (capturedRuler != null && side != null) {
                        val p = capturedRuler.snap(RulerPoint(point.x / density, point.y / density), side)
                        Offset(p.x.coerceAtLeast(0f) * density, p.y.coerceAtLeast(titleFloorDp) * density)
                    } else point
                    return change.inkSample(mapped, time, pressure)
                }
                // After the ruler, which has already made a ruled stroke straight along an edge the user
                // laid down on purpose.
                if (tool == InkTool.Highlighter && currentSettings.highlighter.straightLine && capturedRuler == null) {
                    val band = StraightBand(down.position / density, down.uptimeMillis, down.type.inkToolType(),
                        titleFloorDp, capturedTool.brush)
                    straightBand = band.stroke
                    down.consume()
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                            // A second finger while drawing is a pinch: the band is taken back.
                            if (change == null || change.isConsumed ||
                                (down.type == PointerType.Touch && event.changes.count { it.pressed && it.type == PointerType.Touch } > 1)) break
                            val finished = change.changedToUpIgnoreConsumed() ||
                                (down.type == PointerType.Mouse && !event.buttons.isPrimaryPressed)
                            diagnostics?.inputObserved(1 + change.historical.size)
                            band.reach(change.position / density, change.uptimeMillis)
                            straightBand = band.stroke
                            change.consume()
                            if (finished) {
                                // Handed over before the preview is dropped, so the frame that stops drawing the
                                // band is one that already has the stroke in it.
                                val edit = capturedTool.complete(band.stroke, newId(), pageId, 0, System.currentTimeMillis())
                                    .desktopEdit()
                                callback(edit, currentPage.withDesktopEdit(edit))
                                break
                            }
                        }
                    } finally { straightBand = null; inkInputActive = false }
                    return@awaitEachInkGesture
                }
                val slop = viewConfiguration.touchSlop / density
                val straightHold = if (tool == InkTool.Pen && capturedPreset.holdForStraightLine && capturedRuler == null)
                    StraightenHold(slop) else null
                val recognitionTemplates = ShapeRecognitionGroup.templatesForEnabledKinds(capturedRecognition.enabledKinds)
                val shapeKinds = if (capturedPreset.holdForStraightLine) recognitionTemplates
                    else recognitionTemplates - ShapeKind.Line
                val shapeEnabled = capturedRecognition.automatic && shapeKinds.isNotEmpty()
                val shapeHold = if (tool == InkTool.Pen && capturedPreset.holdForShape &&
                    shapeEnabled && capturedRuler == null
                ) ShapeHold(slop, shapeKinds) else null
                fun observeHold(point: Offset) {
                    val x = point.x / density
                    val y = point.y / density
                    val straightMoved = straightHold?.observe(x, y) == true
                    val shapeMoved = shapeHold?.observe(x, y) == true
                    if (straightMoved || shapeMoved) holdRevision++
                }
                holdCandidate = if (straightHold != null || shapeHold != null) HoldCandidate(
                    straight = straightHold,
                    shape = shapeHold,
                    pen = capturedPreset,
                    commitLine = { line -> straightCallback(line, capturedPreset) },
                    commitShape = { candidate, pen -> shapeCallback(candidate, pen) },
                ) else null
                observeHold(down.position)
                controller.begin(capturedTool.brush, sample(down), transform)
                diagnostics?.shapeAdvanced()
                frameRevision++
                timing.begin(down.uptimeMillis)
                down.consume()
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id }
                        if (change == null || change.isConsumed ||
                            (down.type == PointerType.Touch && event.changes.count { it.pressed && it.type == PointerType.Touch } > 1)) break
                        val finished = change.changedToUpIgnoreConsumed() ||
                            (down.type == PointerType.Mouse && !event.buttons.isPrimaryPressed)
                        if (straightHold?.spent != true && shapeHold?.spent != true) {
                            diagnostics?.inputObserved(1 + change.historical.size)
                            change.historical.forEach { historical ->
                                controller.append(sample(change, historical.position, historical.uptimeMillis, false))
                                observeHold(historical.position)
                            }
                            if (finished) {
                                holdCandidate = null
                                diagnostics?.shapeAdvanced()
                                controller.finish(sample(change))?.let { stroke ->
                                    // The pen in hand drew it, so the pen in hand decides the colour it is stored in.
                                    val edit = capturedTool.complete(stroke, newId(), pageId, 0, System.currentTimeMillis())
                                        .forStorage(capturedPreset).desktopEdit()
                                    callback(edit, currentPage.withDesktopEdit(edit))
                                }
                                frameRevision++
                            } else {
                                controller.append(sample(change))
                                observeHold(change.position)
                            }
                        }
                        change.consume()
                        if (finished) break
                    }
                } finally { inkInputActive = false; holdCandidate = null; cancelGesture() }
            }
        } finally { holdCandidate = null; cancelGesture() }
    }
    // Extent reports arbitrarily large document sizes while measuring the child unbounded.
    // Draw and input belong outside it so their coordinate space is the reported page, not that
    // child's zero-sized layout. This also avoids packing huge paired fixed constraints.
    Canvas(Modifier.testTag(INK_LAYER_TAG).then(input).drawBehind {
        val pathsBeforeBackground = renderer.pathBuildCount
        val viewport = visibleWindow?.invoke() ?: Rect(0f, 0f, size.width, size.height)
        var finishedDrawn = 0
        fun background(cache: InkSceneRasterCache, layer: InkScene, excluded: Set<InkSceneStroke>) {
            if (layer.strokes.isEmpty()) { cache.clearCache(); return }
            val before = cache.rasterBuildCount
            val drawn = cache.draw(drawContext.canvas, layer, renderer, viewport, transform, zoom, excluded)
            if (cache.rasterBuildCount != before) finishedDrawn += drawn
        }
        if (additionsLayer.scene.strokes.isEmpty()) additionsCache.clearCache()
        // Highlighters first, a layer per colour; the straight band previews in its colour's layer.
        val darkPage = HighlighterLayers.darkPage(canvasInk.toArgb())
        val band = straightBand
        val bandColor = band?.brush?.colorIntArgb
        fun highlightLayer(color: Int, body: () -> Unit) {
            val destination = drawContext.canvas.skiaCanvas
            HighlighterLayers.layerPaint(color, darkPage).use { paint ->
                val checkpoint = destination.saveLayer(viewport.left, viewport.top, viewport.right, viewport.bottom, paint)
                try { body() } finally { destination.restoreToCount(checkpoint) }
            }
        }
        highlightColors.forEach { color ->
            val caches = highlightCaches.getOrPut(color) { HighlightCaches() }
            highlightLayer(color) {
                val stable = stableHighlights[color]
                if (stable == null) caches.stable.clearCache()
                else finishedDrawn += caches.stable.draw(drawContext.canvas, stable, renderer, viewport, transform, zoom)
                val added = additionHighlights[color]
                if (added == null) caches.additions.clearCache() else background(caches.additions, added.scene, added.excluded)
                if (band != null && bandColor == color) drawInk(renderer, band, transform, HighlighterLayers.opaque(color))
            }
        }
        if (band != null && bandColor != null && bandColor !in highlightColors)
            highlightLayer(bandColor) { drawInk(renderer, band, transform, HighlighterLayers.opaque(bandColor)) }
        val stableDrawn = rasterCache.draw(drawContext.canvas, stableLayers, renderer, viewport, transform, zoom)
        finishedDrawn += stableDrawn
        background(additionsCache, additionsLayer.scene, additionsLayer.excluded)
        movingStrokes.forEach { projection ->
            drawInk(renderer, projection.stroke,
                ImmutableAffineTransform(projection.scaleX * density, 0f, (projection.offsetX + selectionOffset.x) * density,
                    0f, projection.scaleY * density, (projection.offsetY + selectionOffset.y) * density),
                automaticColorOr(projection.stroke.brush.colorIntArgb, projection.colorFollowsTheme, canvasInk.toArgb()))
        }
        val finishedPathBuilds = renderer.pathBuildCount - pathsBeforeBackground
        @Suppress("UNUSED_VARIABLE") val revision = frameRevision
        controller.liveStroke?.let { drawInk(renderer, it, controller.strokeToView) }
        eraserPoint?.let { drawCircle(canvasInk.copy(alpha = 0.5f), settings.eraser.sizeDp / 2f * density, it,
            style = Stroke(width = density)) }
        diagnostics?.viewportRasterDrawn(rasterCache.work())
        diagnostics?.drawn(renderer.pathBuildCount, rasterCache.rasterBuildCount + additionsCache.rasterBuildCount +
            highlightCaches.values.sumOf { it.rasterBuildCount }, finishedDrawn, finishedPathBuilds,
            rasterCache.retainedPixelBytes + additionsCache.retainedPixelBytes + highlightCaches.values.sumOf { it.retainedPixelBytes })
    }.documentExtent(canvasSize)) { }
}

private class InkGestureTiming {
    private var eventUptime = 0L
    private var startNanos = 0L
    fun begin(uptime: Long) { eventUptime = uptime; startNanos = System.nanoTime() }
    fun uptime(): Long = eventUptime + (System.nanoTime() - startNanos) / 1_000_000L
}

private fun PointerInputChange.inkSample(
    point: Offset = position, uptime: Long = uptimeMillis, includePressure: Boolean = true,
): InkPointerSample {
    return InkPointerSample(point.x, point.y, uptime, type.inkToolType(), measuredPenPressure(includePressure))
}

private fun PointerType.inkToolType(): InputToolType = when (this) {
    PointerType.Mouse -> InputToolType.MOUSE
    PointerType.Touch -> InputToolType.TOUCH
    PointerType.Stylus, PointerType.Eraser -> InputToolType.STYLUS
    else -> InputToolType.UNKNOWN
}

private class HoldCandidate(
    val straight: StraightenHold?,
    val shape: ShapeHold?,
    val pen: com.vivenotes.workspace.InkPenSettings,
    val commitLine: (com.vivenotes.model.ink.StraightLine) -> Boolean,
    val commitShape: (ShapeCandidate, com.vivenotes.workspace.InkPenSettings) -> Boolean,
) {
    fun spendBoth() {
        straight?.spend()
        shape?.spend()
    }
}

/** One highlighter colour's rasters: its stable segments, and its additions, as the pen ink has. */
private class HighlightCaches : AutoCloseable {
    // Fewer views than the pen ink keeps (three to its four), in a smaller budget: a page may hold
    // several highlighter colours, each a raster of its own. Three still make a return to either of
    // the last two views free; while the view moves, the cache draws vectors anyway.
    val stable = SegmentedInkRasterCache(maxViews = 3, pixelBudgetBytes = 32L * 1024 * 1024)
    val additions = InkSceneRasterCache()
    val rasterBuildCount: Long get() = stable.rasterBuildCount + additions.rasterBuildCount
    val retainedPixelBytes: Long get() = stable.retainedPixelBytes + additions.retainedPixelBytes
    override fun close() { stable.close(); additions.close() }
}
