package com.vivenotes.picturereading

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The reading pipeline (PR1–PR8) over a recognizer answered from tables: what is read, in what
 * order, and what it becomes. Pictures, models and pixels are elsewhere; this is the logic between.
 */
class PictureReadingTest {

    private fun words(text: String) = TextPiece.Words(text)

    private fun PictureDocument.summary(): List<String> = elements.map { element ->
        when (element) {
            is PictureElement.Paragraph -> "${element.style}: ${element.plainText}"
            is PictureElement.Formula -> "Formula: ${element.latex}"
            is PictureElement.Figure -> "Figure"
            is PictureElement.Table -> "Table: " + element.cells.joinToString(" / ") { it.joinToString(" | ") }
        }
    }

    /** A lecture page as the layout model sees it: title, paragraph, equation, drawing, scanner footer. */
    @Test
    fun `a laid-out page reads in the model's order, each region as what it is`() = runBlocking {
        val recognizer = TableRecognizer(
            lineTexts = listOf(
                box(50, 20, 450, 70) to "Calculus of Variations",
                box(50, 120, 900, 160) to "The classical problem of the",
                box(50, 170, 700, 210) to "calculus of variations is",
                box(300, 260, 700, 320) to "J[x]=SLdt",
                box(100, 400, 300, 440) to "label in drawing",
                box(700, 950, 950, 990) to "Scanned by CamScanner",
            ),
            regions = listOf(
                detection("doc_title", 0.8f, box(40, 10, 460, 80), rank = 1),
                detection("text", 0.85f, box(40, 110, 910, 220), rank = 2),
                detection("display_formula", 0.6f, box(280, 250, 720, 330), rank = 3),
                detection("image", 0.7f, box(80, 350, 600, 600), rank = 4),
                detection("footer", 0.8f, box(690, 940, 960, 995), rank = 5),
            ),
            formula = { "J[x]=\\int L\\,dt" },
        )
        val progress = mutableListOf<PictureReadingProgress>()

        val document = readPicture(recognizer) { progress += it }

        assertEquals(listOf(
            "Title: Calculus of Variations",
            "Body: The classical problem of the calculus of variations is",
            "Formula: J[x]=\\int L\\,dt",
            "Figure",
        ), document.summary())
        // The drawing's label and the footer were never read; the formula's line was, to check it is one.
        assertEquals(listOf("Calculus of Variations", "The classical problem of the", "calculus of variations is", "J[x]=SLdt"),
            recognizer.read)
        assertEquals(listOf(box(80, 350, 600, 600)), recognizer.crops)
        assertTrue((document.elements[3] as PictureElement.Figure).png != null)
        assertEquals(listOf(
            PictureReadingProgress.Layout,
            PictureReadingProgress.Text(0, 4), PictureReadingProgress.Text(1, 4), PictureReadingProgress.Text(2, 4),
            PictureReadingProgress.Text(3, 4), PictureReadingProgress.Text(4, 4),
            PictureReadingProgress.Formulas(0, 1), PictureReadingProgress.Formulas(1, 1),
        ), progress)
    }

    /** g041's first line, which the layout model called a formula at 0.34 against text at 0.31. */
    @Test
    fun `a laid-out formula that reads as a sentence is a paragraph`() = runBlocking {
        val recognizer = TableRecognizer(
            lineTexts = listOf(box(180, 160, 2300, 400) to "To find dy/dx, we use the product Rule for"),
            regions = listOf(detection("display_formula", 0.34f, box(179, 161, 2316, 406), rank = 14)),
            width = 2932, height = 3920,
        )

        val document = readPicture(recognizer)

        assertEquals(listOf("Body: To find dy/dx, we use the product Rule for"), document.summary())
        assertTrue(recognizer.formulas.isEmpty())
    }

    /** Whiteboard 12: a drawing taken for a formula, read as the same few tokens until the decoder gave up. */
    @Test
    fun `a formula reading stuck in a loop is kept as a picture`() = runBlocking {
        val recognizer = TableRecognizer(
            lineTexts = listOf(box(300, 260, 700, 320) to "J[x]=SLdt"),
            regions = listOf(detection("display_formula", 0.6f, box(280, 250, 720, 330), rank = 3)),
            formula = { "\\frac{a}{b}" + " \\cos ^ { \\circ } \\theta".repeat(12) },
        )

        assertEquals(listOf("Figure"), readPicture(recognizer).summary())
    }

    /** g027: the integral's limits, boxed by the detector as tall as the formula and over its edges. */
    @Test
    fun `an integral's limits join it rather than standing as a paragraph`() = runBlocking {
        val recognizer = TableRecognizer(
            lineTexts = listOf(
                box(275, 319, 447, 368) to "JC=",
                box(472, 327, 903, 384) to "L (t,x(t), xct))dt",
                box(430, 271, 503, 350) to "E",
                box(386, 371, 451, 434) to "t1",
            ),
            regions = listOf(detection("display_formula", 0.35f, box(269, 315, 907, 384), rank = 58)),
            width = 1280, height = 1638,
            formula = { "J[x]=\\int_{t_{1}}^{t_{2}}L(t,x(t),\\dot{x}(t))\\,dt" },
        )

        val document = readPicture(recognizer)

        assertEquals(listOf("Formula: J[x]=\\int_{t_{1}}^{t_{2}}L(t,x(t),\\dot{x}(t))\\,dt"), document.summary())
        val crop = recognizer.formulas.single()
        assertTrue("$crop", crop.top <= 271f && crop.bottom >= 434f)
    }

    /** Whiteboard 03 without the layout model: a big title, then bullets, one broken across lines. */
    @Test
    fun `without a layout a page is read by its rows - headings, bullets and mended words`() = runBlocking {
        val recognizer = TableRecognizer(lineTexts = listOf(
            box(40, 20, 600, 90) to "SOME QUESTIONS",
            box(40, 120, 900, 160) to "• Can you train a vision",
            box(80, 170, 700, 210) to "model on a few refer-",
            box(80, 220, 500, 260) to "ence images?",
            box(40, 320, 800, 360) to "• What about abbreviations",
        ))

        val document = readPicture(recognizer)

        assertEquals(listOf(
            "Heading: SOME QUESTIONS",
            "Bullet: Can you train a vision model on a few reference images?",
            "Bullet: What about abbreviations",
        ), document.summary())
        assertTrue(recognizer.formulas.isEmpty())
    }

    /** g041: "To make life easier, we take logarithms:" and the equation below it, its exponent above. */
    @Test
    fun `an equation nothing laid out is read as a formula, with its exponent`() = runBlocking {
        val recognizer = TableRecognizer(lineTexts = listOf(
            box(40, 100, 900, 140) to "To make life easier, we take logarithms:",
            box(200, 200, 800, 280) to "logy = log(sin(x)) + log(1-10x)",
            box(700, 170, 740, 195) to "10",
        ), formula = { "\\log y=\\log(\\sin x)+\\log(1-10x)^{10}" })

        val document = readPicture(recognizer)

        assertEquals(listOf(
            "Body: To make life easier, we take logarithms:",
            "Formula: \\log y=\\log(\\sin x)+\\log(1-10x)^{10}",
        ), document.summary())
        val crop = recognizer.formulas.single()
        assertTrue("the exponent is in $crop", crop.top < 170f && crop.right >= 740f)
    }

    @Test
    fun `with no formula model an equation is read as words and a laid-out one is kept as a picture`() = runBlocking {
        val recognizer = TableRecognizer(
            lineTexts = listOf(
                box(40, 100, 900, 140) to "To make life easier, we take logarithms:",
                box(200, 200, 800, 280) to "logy = log(sin(x)) + log(1-10x)",
                box(300, 600, 700, 660) to "J[x]=SLdt",
            ),
            regions = listOf(detection("display_formula", 0.6f, box(280, 590, 720, 670), rank = 9)),
            formulasAvailable = false,
        )

        val document = readPicture(recognizer)

        assertEquals(listOf(
            "Body: To make life easier, we take logarithms:",
            "Body: logy = log(sin(x)) + log(1-10x)",
            "Figure",
        ), document.summary())
        assertTrue(recognizer.formulas.isEmpty())
        assertEquals(listOf(box(280, 590, 720, 670)), recognizer.crops)
    }

    @Test
    fun `a formula the model makes nothing of is kept as a picture`() = runBlocking {
        val recognizer = TableRecognizer(
            lineTexts = listOf(box(300, 260, 700, 320) to "J[x]=SLdt"),
            regions = listOf(detection("display_formula", 0.6f, box(280, 250, 720, 330), rank = 3)),
            formula = { "  " },
        )

        assertEquals(listOf("Figure"), readPicture(recognizer).summary())
    }

    /** Print: "Let f be a function on" with f laid out as an inline formula. */
    @Test
    fun `an inline formula is masked out of its line and written back where it was`() = runBlocking {
        val inline = box(150, 15, 260, 55)
        val recognizer = TableRecognizer(
            lineTexts = listOf(box(10, 10, 990, 60) to "Let  be a function on"),
            regions = listOf(
                detection("text", 0.9f, box(0, 0, 1000, 100), rank = 1),
                detection("inline_formula", 0.8f, inline, rank = 2),
            ),
            formula = { "f" },
        )

        val document = readPicture(recognizer)

        assertEquals(listOf(inline), recognizer.masks)
        val paragraph = document.elements.single() as PictureElement.Paragraph
        assertEquals(listOf(words("Let"), TextPiece.Math("f"), words("be a function on")), paragraph.pieces)
    }

    @Test
    fun `an inline formula is not masked when there is nothing to read it with`() = runBlocking {
        val recognizer = TableRecognizer(
            lineTexts = listOf(box(10, 10, 990, 60) to "Let f be a function on"),
            regions = listOf(
                detection("text", 0.9f, box(0, 0, 1000, 100), rank = 1),
                detection("inline_formula", 0.8f, box(150, 15, 260, 55), rank = 2),
            ),
            formulasAvailable = false,
        )

        val document = readPicture(recognizer)

        assertTrue(recognizer.masks.isEmpty())
        assertEquals(listOf("Body: Let f be a function on"), document.summary())
    }

    /** A denominator the layout box cut off, read on its own as a formula row, is part of the equation. */
    @Test
    fun `a formula row a taller formula took is not a second formula`() = runBlocking {
        val recognizer = TableRecognizer(
            lineTexts = listOf(
                box(300, 200, 700, 280) to "dy =",
                box(320, 285, 420, 320) to "x+1",
            ),
            regions = listOf(detection("display_formula", 0.6f, box(290, 190, 710, 282), rank = 3)),
            formula = { "dy=\\frac{1}{x+1}" },
        )

        val document = readPicture(recognizer)

        assertEquals(listOf("Formula: dy=\\frac{1}{x+1}"), document.summary())
        assertEquals(1, recognizer.formulas.size)
        assertTrue(recognizer.formulas.single().bottom >= 320f)
    }

    /** g027: the paragraph region runs on over the equation it introduces. */
    @Test
    fun `an equation inside a paragraph region is taken out as a formula, in its place`() = runBlocking {
        val recognizer = TableRecognizer(
            lineTexts = listOf(
                box(46, 897, 600, 940) to "A first order necessary condition is",
                box(280, 965, 600, 1015) to "5J(x;h) =0 vh",
                box(46, 1040, 700, 1080) to "for every admissible variation",
            ),
            regions = listOf(detection("text", 0.46f, box(40, 890, 890, 1090), rank = 183)),
            width = 1280, height = 1638,
            formula = { "\\delta J(x;h)=0\\quad\\forall h" },
        )

        assertEquals(listOf(
            "Body: A first order necessary condition is",
            "Formula: \\delta J(x;h)=0\\quad\\forall h",
            "Body: for every admissible variation",
        ), readPicture(recognizer).summary())
    }

    /** The real app's g027: after re-encoding, the integral scored text a hair above formula. */
    @Test
    fun `a text region that is one equation is a formula, with its limit row`() = runBlocking {
        val recognizer = TableRecognizer(
            lineTexts = listOf(
                box(380, 268, 460, 300) to "42",
                box(230, 315, 900, 384) to "J[= L (t,x(t), x(t)) dt",
            ),
            regions = listOf(detection("text", 0.33f, box(220, 260, 910, 390), rank = 58)),
            width = 1280, height = 1638,
            formula = { "J[x]=\\int L\\,dt" },
        )

        val document = readPicture(recognizer)

        assertEquals(listOf("Formula: J[x]=\\int L\\,dt"), document.summary())
        assertTrue("${recognizer.formulas}", recognizer.formulas.single().top <= 268f)
    }

    @Test
    fun `with no formula model a paragraph region keeps its equation as words`() = runBlocking {
        val recognizer = TableRecognizer(
            lineTexts = listOf(
                box(46, 897, 600, 940) to "A first order necessary condition is",
                box(280, 965, 600, 1015) to "5J(x;h) =0 vh",
            ),
            regions = listOf(detection("text", 0.46f, box(40, 890, 890, 1030), rank = 183)),
            formulasAvailable = false,
        )

        assertEquals(listOf("Body: A first order necessary condition is 5J(x;h) =0 vh"), readPicture(recognizer).summary())
    }

    @Test
    fun `a table is read row by row with its cells apart`() = runBlocking {
        val recognizer = TableRecognizer(
            lineTexts = listOf(
                box(50, 100, 300, 140) to "CITY",
                box(400, 100, 700, 140) to "COUNTRY",
                box(50, 160, 300, 200) to "Dublin",
                box(400, 160, 700, 200) to "Ireland",
            ),
            regions = listOf(detection("table", 0.7f, box(40, 90, 710, 210), rank = 4)),
        )

        assertEquals(listOf("Body: CITY\tCOUNTRY", "Body: Dublin\tIreland"), readPicture(recognizer).summary())
    }

    /** hand-15's x | y table: the layout model calls each "-4-5 = -9" cell a display formula. */
    @Test
    fun `a table with a grid is a table, and holds the regions inside it`() = runBlocking {
        val tableBox = box(100, 200, 700, 400)
        val recognizer = TableRecognizer(
            lineTexts = listOf(
                box(100, 100, 600, 140) to "Table of values",
                box(120, 220, 380, 260) to "x", box(420, 220, 680, 260) to "y = x-5",
                box(120, 320, 380, 360) to "-4", box(420, 320, 680, 360) to "-4-5 = -9",
                box(100, 500, 600, 540) to "Each row is a point",
            ),
            regions = listOf(
                detection("paragraph_title", 0.7f, box(90, 90, 610, 150), rank = 1),
                detection("table", 0.6f, tableBox, rank = 2),
                detection("display_formula", 0.45f, box(410, 310, 690, 370), rank = 3),
                detection("text", 0.8f, box(90, 490, 610, 550), rank = 4),
            ),
            grid = { evenGrid(it, 2, 2, headerRows = 1) },
        )

        val document = readPicture(recognizer)

        assertEquals(listOf(
            "Heading: Table of values",
            "Table: x | y = x-5 / -4 | -4-5 = -9",
            "Body: Each row is a point",
        ), document.summary())
        assertEquals(listOf(tableBox), recognizer.tables)
        assertTrue("read ${recognizer.formulas}", recognizer.formulas.isEmpty())
        assertTrue((document.elements[1] as PictureElement.Table).headerRow)
    }

    /** hand-14: the layout model called a ruled page of lab notes a table, and its grid shows it is not. */
    @Test
    fun `a table whose grid reads as a page of notes is read as paragraphs`() = runBlocking {
        val page = box(0, 0, 1000, 400)
        val recognizer = TableRecognizer(
            lineTexts = listOf(
                box(20, 20, 900, 60) to "Title: Synthesis of Diethylbenzylphosphonate",
                box(20, 70, 900, 110) to "Reference: SOP No 135 Purification",
                box(20, 300, 900, 340) to "Apparatus: round flask, magnetic stirrer",
            ),
            regions = listOf(detection("table", 0.84f, page, rank = 1)),
            grid = { evenGrid(it, 3, 1) },
        )

        assertEquals(listOf(
            "Body: Title: Synthesis of Diethylbenzylphosphonate Reference: SOP No 135 Purification",
            "Body: Apparatus: round flask, magnetic stirrer",
        ), readPicture(recognizer).summary())
    }

    @Test
    fun `a table whose grid cannot be held is read row by row with its cells apart`() = runBlocking {
        val recognizer = TableRecognizer(
            lineTexts = listOf(
                box(50, 100, 300, 140) to "CITY",
                box(400, 100, 700, 140) to "COUNTRY",
                box(50, 160, 300, 200) to "Dublin",
                box(400, 160, 700, 200) to "Ireland",
            ),
            regions = listOf(detection("table", 0.7f, box(40, 90, 710, 210), rank = 4)),
            grid = { evenGrid(it, 2, 1) },
        )

        assertEquals(listOf("Body: CITY\tCOUNTRY", "Body: Dublin\tIreland"), readPicture(recognizer).summary())
    }

    @Test
    fun `a table whose grid fails is read row by row, and the rest of the picture still is`() = runBlocking {
        val recognizer = TableRecognizer(
            lineTexts = listOf(
                box(50, 20, 450, 60) to "Capitals",
                box(50, 100, 300, 140) to "Dublin",
                box(400, 100, 700, 140) to "Ireland",
            ),
            regions = listOf(
                detection("paragraph_title", 0.8f, box(40, 10, 460, 70), rank = 1),
                detection("table", 0.7f, box(40, 90, 710, 150), rank = 2),
            ),
            grid = { throw IllegalStateException("the table graph would not run") },
        )

        assertEquals(listOf("Heading: Capitals", "Body: Dublin\tIreland"), readPicture(recognizer).summary())
    }

    @Test
    fun `cancelling while a table's grid is found stops the reading`() {
        val recognizer = TableRecognizer(
            lineTexts = listOf(box(50, 100, 300, 140) to "Dublin"),
            regions = listOf(detection("table", 0.7f, box(40, 90, 710, 150), rank = 1)),
            grid = { throw CancellationException("stopped") },
        )

        val failure = runCatching { runBlocking { readPicture(recognizer) } }.exceptionOrNull()

        assertTrue("$failure", failure is CancellationException)
    }

    /** VL2: PaddleOCR-VL reads a table's cells itself; no grid is asked for. */
    @Test
    fun `a table its reader reads whole is a table, its columns sized by their text`() = runBlocking {
        val recognizer = TableRecognizer(
            lineTexts = listOf(box(50, 100, 300, 140) to "Mass of beaker", box(400, 100, 700, 140) to "50.68g"),
            regions = listOf(detection("table", 0.9f, box(40, 90, 710, 210), rank = 1)),
            cells = { listOf(listOf("", "Trial 1"), listOf("Mass of beaker and hydrate", "51.27"), listOf("", "")) },
        )

        val document = readPicture(recognizer)

        assertEquals(listOf("Table:  | Trial 1 / Mass of beaker and hydrate | 51.27"), document.summary())
        val table = document.elements.single() as PictureElement.Table
        assertEquals(listOf(26f, 7f), table.columnWidths)
        assertTrue("asked for a grid: ${recognizer.tables}", recognizer.tables.isEmpty())
    }

    /** VL3: a reading that carries its math needs no masks, no inline formulas, and no symbol count. */
    @Test
    fun `a reader that writes math in its text has nothing masked, and only a line of math alone is a formula`() = runBlocking {
        val recognizer = TableRecognizer(
            lineTexts = listOf(
                box(50, 100, 700, 140) to "Let \\(f\\) be continuous on \\([a, b]\\)",
                box(50, 300, 400, 340) to "T T F T",
                box(50, 400, 400, 440) to "\\(x^{2}+1=0\\)",
            ),
            regions = listOf(
                detection("text", 0.8f, box(40, 90, 710, 150), rank = 1),
                detection("inline_formula", 0.7f, box(160, 100, 200, 140), rank = 2),
            ),
            inlineMathInText = true,
            formula = { "x^{2}+1=0" },
        )

        val document = readPicture(recognizer)

        assertEquals(listOf(
            "Body: Let \\(f\\) be continuous on \\([a, b]\\)",
            "Body: T T F T",
            "Formula: x^{2}+1=0",
        ), document.summary())
        assertTrue("masked ${recognizer.masks}", recognizer.masks.isEmpty())
        assertEquals(1, recognizer.formulas.size)
    }

    @Test
    fun `a picture with no lines is read as nothing`() = runBlocking {
        val document = readPicture(TableRecognizer(lineTexts = emptyList(), regions = emptyList()))

        assertTrue(document.isEmpty)
    }

    @Test
    fun `cancelling stops a reading`() {
        val recognizer = object : PictureRecognizer by TableRecognizer(lineTexts = listOf(box(0, 0, 100, 20) to "a")) {
            override suspend fun lines() = throw CancellationException("stopped")
        }

        val failure = runCatching { runBlocking { readPicture(recognizer) } }.exceptionOrNull()

        assertTrue("$failure", failure is CancellationException)
    }
}
