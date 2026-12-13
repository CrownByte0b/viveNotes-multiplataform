package com.vivenotes.ui.canvas

import androidx.compose.ui.geometry.Offset
import androidx.ink.brush.InputToolType
import com.vivenotes.ink.byteInkTool
import com.vivenotes.workspace.InkSettings
import com.vivenotes.workspace.InkTool
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals

/** Android 702a558's `StraightStrokeGesture` specification, for the desktop's [StraightBand]. */
class StraightBandTest {
    private val brush = InkSettings().byteInkTool(InkTool.Highlighter, 0xff000000.toInt()).brush

    /**
     * A straight band swings about where the pen came down and is kept from there to where it is now,
     * whatever the hand did in between, levelled when it ends up nearly horizontal.
     */
    @Test
    fun aStraightBandRunsFromThePressToWhereThePenIs() {
        val band = StraightBand(Offset(60f, 200f), downTime = 1_000L, InputToolType.STYLUS, floorY = 0f, brush)
        assertEquals(1, band.stroke.inputs.size, "a tap is the nib's footprint")

        band.reach(Offset(200f, 320f), 1_050L)
        assertEquals(200f, band.stroke.inputs.get(1).x, 0.001f)
        assertEquals(320f, band.stroke.inputs.get(1).y, 0.001f)

        band.reach(Offset(400f, 210f), 1_200L)
        val inputs = band.stroke.inputs
        assertEquals(2, inputs.size)
        assertEquals(60f, inputs.get(0).x, 0.001f)
        assertEquals(200f, inputs.get(0).y, 0.001f)
        assertEquals(200f, inputs.get(1).y, 0.001f)
        assertEquals(hypot(340f, 10f), inputs.get(1).x - 60f, 0.01f)
        assertEquals(200L, inputs.get(1).elapsedTimeMillis)
        assertEquals(brush, band.stroke.brush)
    }

    /** Levelling pivots about the start, so the free end is kept below the title. */
    @Test
    fun theFreeEndStaysBelowTheTitle() {
        val band = StraightBand(Offset(10f, 52f), downTime = 0L, InputToolType.MOUSE, floorY = 50f, brush)
        band.reach(Offset(300f, 20f), 0L)
        assertEquals(50f, band.stroke.inputs.get(1).y, 0.001f)
        assertEquals(1L, band.stroke.inputs.get(1).elapsedTimeMillis, "the end is a later instant than the start")
    }
}
