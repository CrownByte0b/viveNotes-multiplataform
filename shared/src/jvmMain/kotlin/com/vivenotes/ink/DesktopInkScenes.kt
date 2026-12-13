package com.vivenotes.ink

import com.vivenotes.byteink.compose.InkScene
import com.vivenotes.byteink.compose.InkSceneStroke
import com.vivenotes.byteink.kit.InkProjectionKey
import com.vivenotes.byteink.kit.PageStroke
import com.vivenotes.data.automaticColorOr
import com.vivenotes.model.PageStyle
import com.vivenotes.ui.shell.canvasPalette
import androidx.compose.ui.graphics.toArgb
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Only immutable scene values live with geometry; renderer paths and rasters remain UI-owned.
 *
 * Pen ink and highlighter ink are kept apart (Android 6d04004): [scene] holds every stroke but the
 * highlighters, in stroke order, and [highlighters] one scene per highlighter colour, each stroke
 * opaque, for the layers [HighlighterLayers] describes.
 */
internal class DesktopInkSceneData(projections: List<PageStroke>, canvasInk: Int) {
    internal val preparationThread: String = Thread.currentThread().name
    val scene: InkScene
    /** By colour as painted (alpha included), in the order each colour first appears. */
    val highlighters: Map<Int, InkScene>
    val byRow: Map<String, List<InkSceneStroke>>
    val byProjection: Map<InkProjectionKey, InkSceneStroke>
    private val sceneOf = IdentityHashMap<InkSceneStroke, InkScene>()

    init {
        val ink = ArrayList<Pair<PageStroke, InkSceneStroke>>()
        val highlights = LinkedHashMap<Int, MutableList<Pair<PageStroke, InkSceneStroke>>>()
        projections.forEach {
            val color = automaticColorOr(it.stroke.brush.colorIntArgb, it.colorFollowsTheme, canvasInk)
            if (it.isHighlighter) highlights.getOrPut(color, ::ArrayList) +=
                it to InkSceneStroke(it.stroke, it.strokeToPageTransform(), HighlighterLayers.opaque(color))
            else ink += it to InkSceneStroke(it.stroke, it.strokeToPageTransform(), color)
        }
        val occurrences = ArrayList<Pair<PageStroke, InkSceneStroke>>(projections.size)
        // A scene keeps its own copies of what it is given: the keys are the ones it holds.
        fun build(items: List<Pair<PageStroke, InkSceneStroke>>): InkScene = InkScene(items.map { it.second }).also { built ->
            items.forEachIndexed { index, (projection, _) ->
                val held = built.strokes[index]
                sceneOf[held] = built
                occurrences += projection to held
            }
        }
        scene = build(ink)
        highlighters = Collections.unmodifiableMap(LinkedHashMap(highlights.mapValues { build(it.value) }))
        byRow = Collections.unmodifiableMap(buildMap<String, MutableList<InkSceneStroke>> {
            occurrences.forEach { (projection, held) -> getOrPut(projection.id) { ArrayList() }.add(held) }
        }.mapValues { Collections.unmodifiableList(it.value) })
        byProjection = Collections.unmodifiableMap(occurrences.associate { (projection, held) -> projection.projectionKey to held })
    }

    /** Of [excluded], the occurrences [target] holds: each layer is handed only its own. */
    fun within(target: InkScene, excluded: Set<InkSceneStroke>): Set<InkSceneStroke> =
        if (excluded.isEmpty()) emptySet() else excluded.filterTo(Collections.newSetFromMap(IdentityHashMap())) { sceneOf[it] === target }
}

/** The page palette has two foregrounds, independent of zoom, density and paper colour. */
internal fun DesktopInkPage.prepareCanvasScenes() {
    val colors = listOf(canvasPalette(PageStyle(), false).ink.toArgb(), canvasPalette(PageStyle(), true).ink.toArgb())
    for (segment in segments()) if (segment.projections.isNotEmpty()) {
        for (color in colors) segment.sceneData(color)
    }
}
