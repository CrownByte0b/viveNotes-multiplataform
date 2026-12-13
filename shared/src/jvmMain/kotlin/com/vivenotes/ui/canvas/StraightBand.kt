package com.vivenotes.ui.canvas

import androidx.compose.ui.geometry.Offset
import androidx.ink.brush.Brush
import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import com.vivenotes.model.ink.StraightLineFit

/**
 * One straight highlighter stroke: a band from where the pen came down to where it is now (the
 * Android app's `StraightStrokeGesture`, 702a558). Page units throughout.
 *
 * Not drawn as a wet stroke, for the reason a shape is not: a wet stroke can only grow, and this one
 * swings about its start for as long as the pen is down. So the band is rebuilt from its two ends on
 * every move, drawn with the brush it will be stored with, and the stroke drawn last is the one handed
 * over on the lift: what was on screen is what is kept.
 *
 * Still ink, never a shape: a [Stroke] in the highlighter's brush that completes as a freehand one
 * does, so it erases, lassoes and undoes like one.
 */
internal class StraightBand(
    private val start: Offset,
    private val downTime: Long,
    private val toolType: InputToolType,
    /** The lowest page y ink may reach: the bottom of the title. */
    private val floorY: Float,
    private val brush: Brush,
) {
    /** The band as it stands. */
    var stroke: Stroke = build(start, downTime)
        private set

    /** Swings the band's free end to [end], levelled the way a held pen line is. */
    fun reach(end: Offset, time: Long) {
        stroke = build(end, time)
    }

    private fun build(end: Offset, time: Long): Stroke {
        val line = StraightLineFit.levelled(start.x, start.y, end.x, end.y)
        // Levelling pivots about the start, so near the page's edge it can carry the end a hair past it.
        val to = Offset(line.endX.coerceAtLeast(0f), line.endY.coerceAtLeast(floorY))
        val inputs = MutableStrokeInputBatch()
        inputs.add(toolType, start.x, start.y, 0L)
        // A tap leaves one input, which Ink draws as the nib's own footprint: the dot a freehand
        // highlighter tap leaves too. The end needs a later stamp than the start or the two are one
        // instant to the input model.
        if (to != start) inputs.add(toolType, to.x, to.y, (time - downTime).coerceAtLeast(1L))
        return Stroke(brush, inputs.toImmutable())
    }
}
