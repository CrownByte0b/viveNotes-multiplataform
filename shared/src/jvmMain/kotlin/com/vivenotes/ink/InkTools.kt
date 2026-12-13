package com.vivenotes.ink

import com.vivenotes.byteink.kit.AuthoredViveStroke
import com.vivenotes.byteink.kit.ViveInkTool
import com.vivenotes.workspace.InkPenSettings
import com.vivenotes.workspace.InkSettings
import com.vivenotes.workspace.InkTool

internal fun InkSettings.byteInkTool(tool: InkTool?, automaticArgb: Int, penIndex: Int = 0): ViveInkTool =
    inkToolStyle(tool, automaticArgb, penIndex).let { style ->
        ViveInkTool(
            familyId = style.familyId,
            sizeDp = style.sizeDp,
            colorArgb = style.colorArgb,
            colorFollowsTheme = style.colorFollowsTheme,
            stabilization = style.stabilization,
        )
    }

/**
 * A stroke an automatic [pen] drew in the page's ink colour, back in the pen's own colour for storage
 * (Android's `InkCodec.strokeForStorage`, 26615dd).
 *
 * The page ink is only how automatic ink looks on this canvas, and the painters re-derive it from the
 * flag. What is stored stays the automatic pen's pure black or white: the selection's colour picker
 * matches it against the palette, and a row whose flag is missing is recognised as automatic by that
 * colour alone. Strokes that do not follow the theme (fixed colours, the highlighter) are unchanged.
 */
internal fun AuthoredViveStroke.forStorage(pen: InkPenSettings): AuthoredViveStroke {
    val own = pen.normalized().colorArgb
    if (row.colorFollowsTheme != true || row.colorArgb == own) return this
    return AuthoredViveStroke(stroke.copy(stroke.brush.copyWithColorIntArgb(own)), row.copy(colorArgb = own))
}
