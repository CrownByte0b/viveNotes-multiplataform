package com.vivenotes.ink

import androidx.compose.ui.graphics.toArgb
import com.vivenotes.model.PageStyle
import com.vivenotes.model.ink.InkPage
import com.vivenotes.model.ink.InkSample
import com.vivenotes.model.ink.VisibleInkStroke
import com.vivenotes.ui.shell.canvasPalette
import org.jetbrains.skia.BlendMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The rules [HighlighterLayers] puts highlighter ink down by, and how a page's scenes split for them. */
class HighlighterLayerRulesTest {

    @Test
    fun aLayerAppliesItsColoursAlphaOnceAndDarkensALightPageAndLightensADarkOne() {
        HighlighterLayers.layerPaint(0x66ffeb3b, darkPage = false).use { paint ->
            assertEquals(0x66, paint.alpha)
            assertEquals(BlendMode.DARKEN, paint.blendMode)
        }
        HighlighterLayers.layerPaint(0x66ffeb3b, darkPage = true).use { paint ->
            assertEquals(0x66, paint.alpha)
            assertEquals(BlendMode.LIGHTEN, paint.blendMode)
        }
        assertEquals(0xffffeb3b.toInt(), HighlighterLayers.opaque(0x66ffeb3b))
    }

    @Test
    fun aPageIsDarkWhenItsInkIsLight() {
        assertFalse(HighlighterLayers.darkPage(canvasPalette(PageStyle(), false).ink.toArgb()))
        assertTrue(HighlighterLayers.darkPage(canvasPalette(PageStyle(), true).ink.toArgb()))
    }

    /**
     * Pen ink stays in stroke order in the page's scene; highlighters leave it for a scene per colour,
     * opaque, in the order each colour first appears. Rows still find their strokes in either.
     */
    @Test
    fun highlightersLeaveThePenSceneForAnOpaqueSceneOfTheirColour() {
        val page = InkPage("page", listOf(
            stroke("yellow-1", "highlighter", YELLOW),
            stroke("pen", "marker", 0xff202020.toInt()),
            stroke("pink", "highlighter", PINK),
            stroke("yellow-2", "highlighter", YELLOW),
        ))
        val data = page.desktopGeometry().base.sceneData(0xff000000.toInt())
        assertEquals(listOf(0xff202020.toInt()), data.scene.strokes.map { it.colorArgb })
        assertEquals(listOf(YELLOW, PINK), data.highlighters.keys.toList())
        assertEquals(listOf(0xffffeb3b.toInt(), 0xffffeb3b.toInt()), data.highlighters.getValue(YELLOW).strokes.map { it.colorArgb })
        assertEquals(listOf(0xffff4081.toInt()), data.highlighters.getValue(PINK).strokes.map { it.colorArgb })
        val yellow = data.highlighters.getValue(YELLOW)
        assertSame(yellow.strokes[1], data.byRow.getValue("yellow-2").single())
        assertSame(data.scene.strokes.single(), data.byRow.getValue("pen").single())
        val excluded = setOf(data.byRow.getValue("pen").single(), data.byRow.getValue("yellow-1").single())
        assertEquals(setOf(data.scene.strokes.single()), data.within(data.scene, excluded))
        assertEquals(setOf(yellow.strokes[0]), data.within(yellow, excluded))
        assertTrue(data.within(data.highlighters.getValue(PINK), excluded).isEmpty())
    }

    private fun stroke(id: String, family: String, color: Int) = VisibleInkStroke(id, family, 1, 12f, color, false,
        listOf(InkSample(10f, 20f), InkSample(60f, 20f)))

    private companion object {
        const val YELLOW = 0x66ffeb3b
        const val PINK = 0x66ff4081
    }
}
