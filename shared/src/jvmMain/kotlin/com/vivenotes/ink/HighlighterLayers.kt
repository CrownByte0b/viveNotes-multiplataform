package com.vivenotes.ink

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.vivenotes.byteink.kit.PageStroke
import com.vivenotes.byteink.kit.ViveBrushes
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.Paint

/**
 * How highlighter ink is put down: under every other stroke, one layer per colour (Android 6d04004).
 *
 * Drawn stroke by stroke in creation order, as pen ink is, two highlighter strokes darkened where they
 * crossed, and a highlighter tinted any pen ink written before it. Here each colour's strokes are drawn
 * opaque into one layer and the colour's alpha is applied once, when the layer is put down, so
 * crossings stay a single flat band. The layers go down before the rest of the ink, so pen ink keeps
 * its own colour whichever came first.
 *
 * A layer is put down with darken rather than plain alpha, so whatever already lies under the ink
 * (text, pictures, ruling) keeps its dark marks instead of being tinted. Darken on a dark page would
 * keep the page and hide the highlight, so there it is lighten.
 *
 * The wet stroke takes no part: it is drawn over everything while the pen is down, and settles under
 * the ink when it is finished. The straight band previews in its colour's layer.
 */
internal object HighlighterLayers {

    /** A layer's paint: the colour's alpha, put down with darken, or lighten on a [darkPage]. The caller closes it. */
    fun layerPaint(colorArgb: Int, darkPage: Boolean): Paint = Paint().apply {
        alpha = colorArgb ushr 24
        blendMode = if (darkPage) BlendMode.LIGHTEN else BlendMode.DARKEN
    }

    /** What a stroke is drawn with inside its layer: its colour, the alpha left to the layer. */
    fun opaque(colorArgb: Int): Int = colorArgb or OPAQUE

    /** Whether a page whose ink is [inkArgb] is a dark one: light ink is written on dark paper. */
    fun darkPage(inkArgb: Int): Boolean = Color(inkArgb).luminance() > 0.5f

    private const val OPAQUE = 0xFF000000.toInt()
}

/** Whether this stroke is highlighter ink, and so goes down in [HighlighterLayers]. */
internal val PageStroke.isHighlighter: Boolean
    get() = brushFamily == ViveBrushes.HIGHLIGHTER
