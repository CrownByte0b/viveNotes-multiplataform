package com.vivenotes.ui.canvas

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import com.vivenotes.byteink.kit.ViveBrushes
import com.vivenotes.byteink.kit.ViveInkTool
import com.vivenotes.ink.desktopEdit
import com.vivenotes.ink.withDesktopEdit
import com.vivenotes.model.ink.InkPage
import com.vivenotes.model.ink.InkSample
import com.vivenotes.model.ink.VisibleInkStroke
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Android 6d04004's InkOverlay specs, against the desktop ink layer: highlighter ink goes down under
 * the pen ink, one flat layer per colour, darkening what lies under it on a light page and lightening
 * it on a dark one.
 */
@OptIn(ExperimentalTestApi::class)
class HighlighterLayersTest {

    /** Two strokes of one highlighter that cross make one flat band, not a darker patch. */
    @Test
    fun crossingHighlightersStayOneFlatBand() = runDesktopComposeUiTest(width = 600, height = 400) {
        show(page(highlighter("across", 100f to 200f, 500f to 200f), highlighter("down", 300f to 50f, 300f to 350f)))
        val pixels = capture()
        val alone = pixels[150, 200]
        assertTrue(alone.blue < 0.85f, "the highlighter was not drawn: $alone")
        assertColorsClose("the crossing darkened", alone, pixels[300, 200])
    }

    /**
     * A highlighter written after the page was opened sits in a scene of its own; crossing one that
     * was already there still makes one band, because a colour's layer spans every scene.
     */
    @Test
    fun aHighlighterWrittenLaterJoinsTheBandItCrosses() = runDesktopComposeUiTest(width = 600, height = 400) {
        val tool = ViveInkTool(ViveBrushes.HIGHLIGHTER, colorArgb = YELLOW, sizeDp = 40f, colorFollowsTheme = false)
        val later = tool.complete(Stroke(tool.brush, MutableStrokeInputBatch().apply {
            add(InputToolType.MOUSE, 300f, 50f, 0L); add(InputToolType.MOUSE, 300f, 350f, 40L)
        }.toImmutable()), "later", "page", 1, 2L).desktopEdit()
        show(page(highlighter("across", 100f to 200f, 500f to 200f)).withDesktopEdit(later))
        val pixels = capture()
        val alone = pixels[300, 300]
        assertTrue(alone.blue < 0.85f, "the later highlighter was not drawn: $alone")
        assertColorsClose("the crossing darkened", alone, pixels[300, 200])
        assertColorsClose("the bands differ", alone, pixels[150, 200])
    }

    /** Pen ink written before a highlighter keeps its colour: the highlighter goes under it. */
    @Test
    fun aHighlighterGoesUnderPenInkWrittenBeforeIt() = runDesktopComposeUiTest(width = 600, height = 400) {
        show(page(
            VisibleInkStroke("pen", ViveBrushes.MARKER, 1, 12f, 0xff000000.toInt(), false,
                listOf(InkSample(100f, 200f), InkSample(500f, 200f))),
            highlighter("over", 300f to 50f, 300f to 350f),
        ))
        assertDark("the highlighter tinted the pen ink", capture()[300, 200])
    }

    /**
     * What lies under the ink (a text box's glyphs, a picture) keeps its dark marks. The black square
     * stands in for them: it is drawn by a sibling under the ink layer, as the page is.
     */
    @Test
    fun aHighlighterKeepsWhatLiesUnderTheInkDark() = runDesktopComposeUiTest(width = 600, height = 400) {
        show(page(highlighter("over", 100f to 200f, 500f to 200f))) {
            Canvas(Modifier.fillMaxSize()) {
                drawRect(Color.Black, topLeft = Offset(250f, 150f), size = Size(100f, 100f))
            }
        }
        val pixels = capture()
        assertTrue(pixels[150, 200].blue < 0.85f, "the highlighter was not drawn beside it")
        assertDark("the highlighter tinted what lies under it", pixels[300, 200])
    }

    /** On a dark page a highlighter lightens. Darkening there would leave the page as it was. */
    @Test
    fun aHighlighterShowsOnADarkPage() = runDesktopComposeUiTest(width = 600, height = 400) {
        show(page(highlighter("over", 100f to 200f, 500f to 200f)), background = DARK, ink = Color.White)
        val pixel = capture()[300, 200]
        assertTrue(pixel.red > DARK.red + 0.2f, "the highlighter vanished on the dark page: $pixel")
    }

    private fun highlighter(id: String, vararg points: Pair<Float, Float>) =
        VisibleInkStroke(id, ViveBrushes.HIGHLIGHTER, 1, 40f, YELLOW, false, points.map { InkSample(it.first, it.second) })

    private fun page(vararg strokes: VisibleInkStroke) = InkPage("page", strokes.toList())

    /** [page] on a page of [background], whose own ink is [ink], with [underlay] drawn beneath the ink layer. */
    private fun ComposeUiTest.show(
        page: InkPage,
        background: Color = Color.White,
        ink: Color = Color.Black,
        underlay: @Composable () -> Unit = {},
    ) {
        setContent {
            Box(Modifier.size(600.dp, 400.dp).background(background).testTag(FRAME)) {
                underlay()
                InkLayer(page, DpSize(600.dp, 400.dp), ink)
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.capture() = onNodeWithTag(FRAME).captureToImage().toPixelMap()

    private fun assertDark(message: String, color: Color) =
        assertTrue(color.red < 0.15f && color.green < 0.15f && color.blue < 0.15f, "$message: $color")

    private fun assertColorsClose(message: String, expected: Color, actual: Color) = assertTrue(
        abs(expected.red - actual.red) < 0.02f && abs(expected.green - actual.green) < 0.02f &&
            abs(expected.blue - actual.blue) < 0.02f,
        "$message: $expected became $actual",
    )

    private companion object {
        const val FRAME = "highlighter-frame"
        const val YELLOW = 0x66ffeb3b
        val DARK = Color(0xff1e1e1e)
    }
}
