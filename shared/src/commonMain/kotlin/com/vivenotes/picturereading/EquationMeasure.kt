package com.vivenotes.picturereading

import io.ratex.RaTeXEngine
import io.ratex.RaTeXFontLoader
import io.ratex.measure
import kotlinx.coroutines.CancellationException

/**
 * [latex] as an equation object draws it, in dp: RaTeX's layout at the 20 dp the Draw tab's equation
 * kit measures placed formulas at. Null when RaTeX cannot lay the formula out.
 */
suspend fun measureEquation(latex: String): EquationSize? = try {
    RaTeXFontLoader.ensureLoaded()
    val measured = RaTeXEngine.parse(latex).measure(EQUATION_FONT_DP)
    EquationSize(measured.widthPx, measured.totalHeightPx)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

/** `EquationKit`'s measuring size: equations are placed at what 20 dp of RaTeX makes of them. */
private const val EQUATION_FONT_DP = 20f
