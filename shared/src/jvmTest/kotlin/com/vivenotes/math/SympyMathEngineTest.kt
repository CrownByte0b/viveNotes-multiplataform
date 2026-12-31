package com.vivenotes.math

import com.vivenotes.diagnostics.DebugLog
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Android's instrumented `SympyMathEngineTest`, case for case, against the desktop's engine: the
 * same `math_engine.py` in a real, uv-installed CPython 3.13 with SymPy 1.14, instead of Chaquopy's.
 */
class SympyMathEngineTest {
    private lateinit var engine: MathEngine

    @Before
    fun createEngine() {
        engine = MathRuntimeFixture.runtime().engine
    }

    /**
     * The placed graph's two trips through Python: the Graph result carries a function the canvas can
     * draw on its own, and a dragged root comes back as the exact polynomial with only that root moved.
     */
    @Test
    fun aGraphCanBePlacedAndItsRootMoved() = runBlocking {
        val graph = engine.execute("y=x^2-4", "graph").graph
        org.junit.Assert.assertEquals("((x^2)+(-4))", graph?.expression)
        org.junit.Assert.assertEquals("x^{2} - 4", graph?.functionLatex)
        org.junit.Assert.assertNotNull(com.vivenotes.graph.GraphExpression.parse(graph!!.expression!!))

        val moved = engine.mutateGraph(
            graph.expression!!,
            "x",
            """{"kind":"root","root":"2.0","to":"3.5"}""",
        )
        org.junit.Assert.assertNull(moved.error)
        org.junit.Assert.assertEquals("x^{2} - \\frac{3 x}{2} - 7", moved.latex)
    }

    @Test
    fun aFormulasOtherLettersArriveAsSlidersAndSurviveAMutation() = runBlocking {
        val graph = engine.execute("y = A\\sin(\\omega t + \\phi)", "graph").graph!!
        org.junit.Assert.assertEquals("t", graph.xLabel)
        org.junit.Assert.assertEquals(listOf("A", "omega", "phi"), graph.parameters.map { it.symbol })
        org.junit.Assert.assertEquals(listOf("A", "ω", "φ"), graph.parameters.map { it.label })
        // The parent function: A and ω at 1, the added φ at 0.
        org.junit.Assert.assertEquals(listOf(1.0, 1.0, 0.0), graph.parameters.map { it.value })
        val function = com.vivenotes.graph.GraphExpression.parse(graph.expression!!)!!.with(graph.parameters.map { it.value })!!
        org.junit.Assert.assertEquals(1.0, function.evaluate(Math.PI / 2), 1e-12)

        val shifted = engine.mutateGraph(
            graph.expression!!,
            "t",
            """{"kind":"shift","h":"0.5","k":"0"}""",
            graph.parameters.map { it.symbol },
        )
        org.junit.Assert.assertNull(shifted.error)
        org.junit.Assert.assertEquals("A \\sin{\\left(\\omega \\left(t - \\frac{1}{2}\\right) + \\phi \\right)}", shifted.latex)
    }

    @Test
    fun equationOffersOnlyRelevantActionsAndSolvesExactly() = runBlocking {
        val analysis = engine.analyze("x^2-4=0")

        assertNull(analysis.error)
        assertEquals("Equation", analysis.summary)
        assertEquals(listOf("x"), analysis.variables)
        assertTrue(analysis.actions.any { it.id == "solve" })
        assertTrue(analysis.actions.any { it.id == "graph" })
        assertTrue(analysis.actions.none { it.id == "integrate" })

        val result = engine.execute("x^2-4=0", "solve")
        assertNull(result.error)
        assertTrue(result.latex.orEmpty().contains("-2"))
        assertTrue(result.latex.orEmpty().contains("2"))
    }

    @Test
    fun aQuadraticPairOfRootsSolvesToOnePlusMinusRoot() = runBlocking {
        // A rational centre and an irrational spread — the shape the quadratic formula produces, and
        // the only shape that folds. Surd and imaginary spreads fold alike.
        val surds = engine.execute("x^2+10x+5=0", "solve")
        assertNull(surds.error)
        assertEquals("x = -5 \\pm 2 \\sqrt{5}", surds.latex)
        assertTrue(surds.message.orEmpty().contains("Two roots"))

        val imaginary = engine.execute("x^2+2x+5=0", "solve")
        assertEquals("x = -1 \\pm 2 i", imaginary.latex)

        val centredOnZero = engine.execute("x^2-5=0", "solve")
        assertEquals("x = \\pm \\sqrt{5}", centredOnZero.latex)
    }

    @Test
    fun rootsNotWorthAPlusMinusStayAList() = runBlocking {
        // Rational roots: ± would turn 1 and 2 into the arithmetic puzzle 3/2 ± 1/2.
        val rational = engine.execute("x^2-3x+2=0", "solve")
        assertNull(rational.error)
        assertTrue(rational.latex.orEmpty().startsWith("\\left["))
        assertNull(rational.message)

        // An irrational centre: 0 and √2 share no half, and folding would invent a √2/2 that appears
        // in neither root.
        val unshared = engine.execute("x^2-\\sqrt{2}x=0", "solve")
        assertTrue(unshared.latex.orEmpty().startsWith("\\left["))

        // Three roots, one of them a conjugate pair: ± across three would misstate the answer.
        val cubic = engine.execute("x^3+1=0", "solve")
        assertTrue(cubic.latex.orEmpty().startsWith("\\left["))
    }

    @Test
    fun expressionCanIntegrateAndProduceNativeGraphSamples() = runBlocking {
        val analysis = engine.analyze("\\sin(x)")
        assertTrue(analysis.actions.any { it.id == "integrate" })
        assertTrue(analysis.actions.any { it.id == "differentiate" })

        val antiderivative = engine.execute("x^2", "integrate")
        assertNull(antiderivative.error)
        assertTrue(antiderivative.latex.orEmpty().contains("x^{3}"))
        assertTrue(antiderivative.latex.orEmpty().endsWith("+ C"))

        val graphResult = engine.execute("\\sin(x)", "graph")
        val graph = graphResult.graph
        assertNotNull(graph)
        assertEquals(321, graph!!.xValues.size)
        assertEquals(graph.xValues.size, graph.yValues.size)
        assertEquals("x", graph.xLabel)
        assertEquals("y", graph.yLabel)
        assertTrue(graph.yValues.any { it != null })
    }

    @Test
    fun formulaNetMatrixEnvironmentHasBoundedMatrixActions() = runBlocking {
        val latex = "\\begin{bmatrix}1 & 2 \\\\ 3 & 4\\end{bmatrix}"
        val analysis = engine.analyze(latex)

        assertNull(analysis.error)
        assertEquals("Matrix · 2 × 2", analysis.summary)
        assertTrue(analysis.actions.any { it.id == "matrix_rref" })
        assertTrue(analysis.actions.any { it.id == "matrix_normalize" })
        assertTrue(analysis.actions.any { it.id == "matrix_inverse" })

        val rref = engine.execute(latex, "matrix_rref")
        assertNull(rref.error)
        assertTrue(rref.latex.orEmpty().contains("1 & 0"))

        val normalized = engine.execute(latex, "matrix_normalize")
        assertNull(normalized.error)
        assertEquals("Normalized by the Frobenius norm", normalized.title)
    }

    @Test
    fun formulaNetLimitPlacementDirectivesDoNotBlockDefiniteIntegrals() = runBlocking {
        listOf("\\limits", "\\nolimits").forEach { directive ->
            val latex = "\\int $directive _ { 0 } ^ { 1 } x ^ { 2 } \\, d x"
            val analysis = engine.analyze(latex)

            assertNull("$directive prevented parsing: ${analysis.error}", analysis.error)
            assertEquals("Integral", analysis.summary)
            assertTrue(analysis.actions.any { it.id == "evaluate" })

            val result = engine.execute(latex, "evaluate")
            assertNull("$directive prevented evaluation: ${result.error}", result.error)
            assertTrue(result.latex.orEmpty().contains("\\frac{1}{3}"))
        }
    }

    @Test
    fun everySpellingOfTheAbsoluteValueBarSolvesOverTheReals() = runBlocking {
        // The recognition models write the bar as \vert, which parse_latex read as a variable named
        // vert, and SymPy refused even the bare | form while its unknown was complex.
        listOf(
            "|x-3|=5",
            "\\vert x - 3 \\vert = 5",
            "\\lvert x-3\\rvert=5",
            "\\left|x-3\\right|=5",
            "\\left\\vert x-3\\right\\vert=5",
            "\\big|x-3\\big|=5",
        ).forEach { latex ->
            val analysis = engine.analyze(latex)
            assertNull("$latex did not parse: ${analysis.error}", analysis.error)
            assertEquals(listOf("x"), analysis.variables)

            val result = engine.execute(latex, "solve")
            assertNull("$latex did not solve: ${result.error}", result.error)
            assertTrue(result.latex.orEmpty().contains("x : -2"))
            assertTrue(result.latex.orEmpty().contains("x : 8"))
        }
    }

    @Test
    fun greekFunctionNamesEvaluateOnlyAtTheArityWhichMakesThemFunctions() = runBlocking {
        // parse_latex leaves every name outside its grammar as an undefined function, so before
        // greeks.py these evaluated to themselves and the Simplify button silently did nothing.
        assertEquals("24", engine.execute("\\Gamma(5)", "simplify").latex)
        assertEquals("\\sqrt{\\pi}", engine.execute("\\Gamma(\\frac{1}{2})", "simplify").latex)
        assertEquals("\\frac{1}{12}", engine.execute("\\beta(2,3)", "simplify").latex)

        // A lone Greek letter, and one applied at an arity where it is not that function, stay the
        // coefficient or unknown function the writer meant.
        assertEquals("\\beta", engine.execute("\\beta", "simplify").latex)
        assertTrue(engine.execute("\\beta(t)", "simplify").latex.orEmpty().contains("\\beta"))
    }

    @Test
    fun degreeMarksBecomeRadianMultiplesOrAreRefusedOutright() = runBlocking {
        // SymPy trigonometry is radians-only and the mark is outside the LaTeX grammar, so before
        // degrees.py "^\\circ" parsed as exponentiation by a variable named circ, and 30 degrees
        // was evaluated as 30 radians.
        assertEquals("\\frac{1}{2}", engine.execute("\\sin(30^\\circ)", "simplify").latex)
        assertEquals("\\frac{1}{2}", engine.execute("\\sin(30\u00B0)", "simplify").latex)
        assertEquals("1", engine.execute("\\tan(45^\\circ)", "simplify").latex)

        // FormulaNet emits one token at a time, so 36 reaches the engine as "3 6". Attaching the
        // mark to the trailing digit alone answered sin(3 * 6 degrees) = 0.309 for a written 36.
        assertEquals("0.587785252293", engine.execute("\\sin ( 3 6 ^ { \\circ } )", "decimal").latex)

        // A mark the rewrite cannot attach to a whole token fails closed. Rewriting it anyway would
        // drop the factor inside the subscript and answer a different question without saying so.
        assertNotNull(engine.analyze("\\theta_{2}^\\circ").error)
        assertNotNull(engine.analyze("\\theta _ { 2 } ^ { \\circ }").error)
    }

    @Test
    fun functionNamesOutsideTheGrammarAreNotReadAsProducts() = runBlocking {
        // parse_latex takes an unknown macro for a variable, so before function_names.py the
        // derivative of coth x was the letter coth, and an operator name was its letters.
        listOf(
            "\\operatorname{arctan} x" to "\\operatorname{atan}{\\left(x \\right)}",
            "\\operatorname{a r c t a n} x" to "\\operatorname{atan}{\\left(x \\right)}",
            "\\mathrm{arcsin} x" to "\\operatorname{asin}{\\left(x \\right)}",
            "\\arcsinh x" to "\\operatorname{asinh}{\\left(x \\right)}",
            "\\coth^{2} x" to "\\coth^{2}{\\left(x \\right)}",
            "\\coth^{-1} x" to "\\operatorname{acoth}{\\left(x \\right)}",
            "\\sech x" to "\\operatorname{sech}{\\left(x \\right)}",
            "\\cosec x" to "\\csc{\\left(x \\right)}",
        ).forEach { (latex, read) ->
            assertEquals(latex, read, engine.analyze(latex).normalizedLatex)
            // SymPy prints these names itself, so what the app shows has to read back.
            assertEquals(read, read, engine.analyze(read).normalizedLatex)
        }
        assertEquals(
            "- \\frac{1}{\\sinh^{2}{\\left(x \\right)}}",
            engine.execute("\\frac{d}{dx}\\coth x", "evaluate").latex,
        )

        // A name with no reading is refused. atan_2(y, x) would otherwise be read as atan(y).
        assertNotNull(engine.analyze("\\operatorname{lcm}(4,6)").error)
        assertNotNull(engine.analyze("\\operatorname{atan}_{2}(y,x)").error)
    }

    @Test
    fun sizedDelimitersAreThePlainDelimiters() = runBlocking {
        // \bigl was read as the name of a function, and \bigr as a factor.
        listOf(
            "\\tan\\bigl(\\frac{\\pi}{4}\\bigr)",
            "\\tan\\Bigl(\\frac{\\pi}{4}\\Bigr)",
            "\\displaystyle\\tan\\big(\\frac{\\pi}{4}\\big)",
        ).forEach { latex ->
            val result = engine.execute(latex, "simplify")
            assertNull("$latex: ${result.error}", result.error)
            assertEquals(latex, "1", result.latex)
        }
    }

    @Test
    fun anUprightLetterIsThatLetter() = runBlocking {
        // \mathrm was a variable named mathrm, which multiplied every integral written this way.
        assertEquals(
            "\\frac{1}{3}",
            engine.execute("\\int_0^1 x^2\\,\\mathrm{d}x", "evaluate").latex,
        )
        assertEquals("2 x", engine.execute("\\frac{\\mathrm{d}}{\\mathrm{d}x} x^2", "evaluate").latex)
        assertEquals("e^{x}", engine.analyze("\\mathrm{e}^{x}").normalizedLatex)
    }

    /** What ≈ swaps in: every number evaluated, and nothing where that would read the same. */
    @Test
    fun resultsCarryADecimalFormOnlyWhereItSaysSomethingNew() = runBlocking {
        assertEquals("0.583333333333", engine.execute("\\frac{1}{3}+\\frac{1}{4}", "simplify").decimal)
        assertNull(engine.execute("12 \\times 4", "simplify").decimal)
        // Whole floats go back to integers, so a polynomial is not offered as "2.0 x".
        assertNull(engine.execute("x^2+2x", "expand").decimal)
        // A folded pair stays folded, so its message still describes what is shown.
        assertEquals("x = -5 \\pm 4.472135955", engine.execute("x^2+10x+5=0", "solve").decimal)
        assertEquals("0.333333333333 x^{3} + x^{2} + C", engine.execute("x^2+2x", "integrate").decimal)
        // The Decimal action's answer is already one.
        assertNull(engine.execute("\\sqrt{2}", "decimal").decimal)
    }

    @Test
    fun malformedLatexAndUnlistedOperationsFailClosed() = runBlocking {
        assertNotNull(engine.analyze("x -").error)
        assertNotNull(engine.execute("x^2", "matrix_inverse").error)
    }

    /** The calculator's one call answers exactly as analyze and then execute would. */
    @Test
    fun calculateRunsTheFirstPreferredActionThatApplies() = runBlocking {
        val preferred = listOf("solve", "evaluate", "simplify")

        assertEquals(engine.execute("x^2-4=0", "solve"), engine.calculate("x^2-4=0", preferred))
        assertEquals(
            engine.execute("\\int_0^1 x^2 dx", "evaluate"),
            engine.calculate("\\int_0^1 x^2 dx", preferred),
        )
        assertEquals(engine.execute("12 \\times 4", "simplify"), engine.calculate("12 \\times 4", preferred))
        // A matrix offers only its own actions.
        assertNull(engine.calculate("\\begin{bmatrix} 1 & 7 \\\\ 3 & 6 \\end{bmatrix}", preferred))
        assertNotNull(engine.calculate("x -", preferred)?.error)
    }

    /** Desktop only: a formula is the user's note, so the opt-in debug log never repeats one. */
    @Test
    fun formulasNeverReachTheDebugLog() = runBlocking {
        val lines = mutableListOf<String>()
        MathRuntimeFixture.runtime().newEngine(DebugLog(enabled = true) { lines += it }).use { logged ->
            logged.warmUp()
            logged.analyze("\\frac{zeta}{4} + 917")
            logged.analyze("\\theta_{2}^\\circ")
        }
        assertTrue("nothing was logged", lines.isNotEmpty())
        assertFalse(lines.toString(), lines.any { it.contains("zeta") || it.contains("917") || it.contains("theta") })
    }
}
