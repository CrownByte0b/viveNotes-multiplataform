package com.vivenotes.picturereading

import com.vivenotes.ai.raster
import com.vivenotes.ai.textTypeface
import kotlinx.coroutines.CancellationException
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Data
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.Paint
import org.jetbrains.skia.PaintMode
import org.jetbrains.skia.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Underlines and highlights told on drawn pages (EM1–EM9): printed lines on paper, marked as a pen
 * or a highlighter marks them, beside the strokes a page has that are no underline — a ruled line,
 * a box, a filled label's border, the next line's letters.
 */
class PictureEmphasisTest {
    private val font = Font(textTypeface(), SIZE)
    private val capHeight = font.metrics.capHeight
    private val descent = font.metrics.descent

    /** A printed line: [text] from [x] along its [baseline], in [font] (the system's sans-serif unless told). */
    private inner class Printed(val text: String, val x: Float, val baseline: Float, val font: Font = this@PictureEmphasisTest.font) {
        val width = font.measureTextWidth(text)

        /** The box a text detector draws: from just over the capitals to the descenders' feet. */
        val box = PixelBox(x - 2f, baseline - font.metrics.capHeight - 0.12f * SIZE, x + width + 2f, baseline + font.metrics.descent + 1f)

        /** Each character's edges along the line, where the font put them. */
        val edges = FloatArray(text.length + 1) { font.measureTextWidth(text.substring(0, it)) / width }

        fun left(word: String) = x + font.measureTextWidth(text.substring(0, text.indexOf(word).also { require(it >= 0) }))
        fun right(word: String) = left(word) + font.measureTextWidth(word)
    }

    private fun pen(colour: Int = PEN, width: Float = 2.5f) = Paint().apply {
        color = colour
        mode = PaintMode.STROKE
        strokeWidth = width
        isAntiAlias = true
    }
    private fun fill(colour: Int) = Paint().apply { color = colour }
    private val ink = Paint().apply { color = INK; isAntiAlias = true }

    /** A highlighter's stroke over [word]: through the letters' middle, a little past both ends. */
    private fun Canvas.highlight(line: Printed, word: String, colour: Int) = drawRect(
        Rect(line.left(word) - 0.15f * SIZE, line.baseline - capHeight * 0.95f, line.right(word) + 0.15f * SIZE, line.baseline + descent * 0.6f),
        fill(colour),
    )

    /** A pen's line under [word], below its descenders. */
    private fun Canvas.underline(line: Printed, word: String, drop: Float = 0.32f, paint: Paint = pen()) =
        drawLine(line.left(word) - 2f, line.baseline + drop * SIZE, line.right(word) + 2f, line.baseline + drop * SIZE, paint)

    /**
     * [lines] printed in [letters] on [paper] — [under] drawn first, as a highlighter's ink lies under
     * the print, and [over] after, as a pen's — and read as [pictureEmphasis] reads them: each line's
     * words, cut where their marks change.
     */
    private fun read(
        vararg lines: Printed,
        paper: Int = WHITE,
        letters: Int = INK,
        width: Int = 1000,
        height: Int = 400,
        under: Canvas.() -> Unit = {},
        over: Canvas.() -> Unit = {},
    ): List<List<TextPiece.Words>> = raster(width, height) { canvas ->
        canvas.clear(paper)
        canvas.under()
        val print = Paint().apply { color = letters; isAntiAlias = true }
        lines.forEach { canvas.drawString(it.text, it.x, it.baseline, it.font, print) }
        canvas.over()
    }.use { image ->
        val marks = pictureEmphasis(
            lines.mapIndexed { index, line -> PictureLine(index, quad(line.box)) },
            lines.map { LineText(it.text, 0.9f, it.edges) },
            pixels = image::patch,
        )
        lines.indices.map { emphasisedWords(lines[it].text, marks[it]) }
    }

    private fun words(text: String, underline: Boolean = false, highlight: Int? = null) =
        TextPiece.Words(text, TextEmphasis(underline, highlight))

    // --- Highlights ---

    @Test
    fun `a word under a highlighter reads as highlighted in that ink, the words beside it plain`() {
        val line = Printed("Major regions of the brain", 40f, 120f)

        val (words) = read(line, under = { highlight(line, "regions", 0xFFFFF176.toInt()) })

        assertEquals(listOf(words("Major"), words("regions", highlight = PictureHighlights.YELLOW), words("of the brain")), words)
    }

    @Test
    fun `each highlighter ink reads as the editor's ink nearest it`() {
        val inks = listOf(
            0xFFFF8AB0.toInt() to PictureHighlights.PINK,
            0xFFBEFF78.toInt() to PictureHighlights.GREEN,
            0xFF82D2FF.toInt() to PictureHighlights.BLUE,
            0xFFFFB45A.toInt() to PictureHighlights.ORANGE,
            0xFFCDA0FF.toInt() to PictureHighlights.PURPLE,
        )
        val lines = inks.indices.map { Printed("plain marked plain", 40f, 70f + it * 70f) }

        val read = read(*lines.toTypedArray(), height = 420, under = {
            lines.zip(inks).forEach { (line, ink) -> highlight(line, "marked", ink.first) }
        })

        inks.forEachIndexed { index, (_, expected) ->
            assertEquals(listOf(words("plain"), words("marked", highlight = expected), words("plain")), read[index])
        }
    }

    /** A warm photo's paper is cream throughout: told against itself, it is paper, and a highlight on it still one. */
    /**
     * Pastel highlighters, duller than fluorescent ones: a grey-teal and a soft green, as a photo of
     * notes marked with them shows them next to its paper.
     */
    @Test
    fun `a pastel highlighter reads as highlighted`() {
        val line = Printed("negation and the rows of a table", 40f, 120f)

        val (words) = read(line, under = {
            highlight(line, "negation", 0xFFAEC3C1.toInt())
            highlight(line, "rows", 0xFFCBDFA9.toInt())
        })

        assertEquals(listOf(
            words("negation", highlight = PictureHighlights.BLUE),
            words("and the"),
            words("rows", highlight = PictureHighlights.GREEN),
            words("of a table"),
        ), words)
    }

    @Test
    fun `cream paper is not a highlight, and a highlight on it still is`() {
        val cream = 0xFFF0E1C0.toInt()
        val top = Printed("Regulates body temperature", 40f, 120f)
        val bottom = Printed("hunger and thirst", 40f, 260f)

        val (first, second) = read(top, bottom, paper = cream, under = { highlight(bottom, "thirst", 0xFFF5E066.toInt()) })

        assertEquals(listOf(words("Regulates body temperature")), first)
        assertEquals(listOf(words("hunger and"), words("thirst", highlight = PictureHighlights.YELLOW)), second)
    }

    /** A printed colour is darker than the paper where a highlighter's fluorescent ink is not. */
    @Test
    fun `colours are told against the paper, and printing in a colour is no highlight`() {
        val white = 0xFFFFFF
        assertEquals(PictureHighlights.YELLOW, highlighterInk(0xFFF176, white))
        assertEquals(PictureHighlights.PINK, highlighterInk(0xFF8AB0, white))
        assertNull("paper", highlighterInk(white, white))
        assertNull("a slide's dark blue", highlighterInk(0x4678B4, white))
        assertNull("cream paper next to itself", highlighterInk(0xF0E1C0, 0xF0E1C0))
        assertNotNull("cream paper next to white, as a marker's", highlighterInk(0xF0E1C0, white))
        assertEquals("a highlight under warm light", PictureHighlights.YELLOW, highlighterInk(0xFAE15F, 0xF3E5C4))
        assertEquals("a pastel teal, darker than the paper", PictureHighlights.BLUE, highlighterInk(0xBECDD6, white))
        assertNull("paper as bright, a little cooler than the paper around", highlighterInk(0xE1E8FC, white))
    }

    // --- Underlines ---

    @Test
    fun `an underlined word reads as underlined, the words beside it plain`() {
        val line = Printed("Responsible for functions", 40f, 120f)

        val (words) = read(line, over = { underline(line, "Responsible"); underline(line, "functions") })

        assertEquals(listOf(words("Responsible", underline = true), words("for"), words("functions", underline = true)), words)
    }

    @Test
    fun `a heading underlined twice is underlined`() {
        val line = Printed("Human Brain", 40f, 120f)

        val (words) = read(line, over = {
            underline(line, "Human Brain", drop = 0.3f, paint = pen(width = 1.6f))
            underline(line, "Human Brain", drop = 0.38f, paint = pen(width = 1.6f))
        })

        assertEquals(listOf(words("Human Brain", underline = true)), words)
    }

    /**
     * Capitals with flat feet side by side make one long run along the baseline, which the body's
     * busy rows leave out, and their lower halves are too sparse to be busy. Ubuntu's DejaVu Sans
     * did it in "PIZZA!" (its I and Z's): the body stopped short of the baseline, and the run under it
     * read as an underline. Drawn in DejaVu Sans, bundled for the test, on every system, and in the
     * system's own sans-serif.
     */
    @Test
    fun `capitals standing side by side on flat feet are not underlined`() {
        val bytes = checkNotNull(javaClass.getResourceAsStream("/fonts/DejaVuSans.ttf")).use { it.readBytes() }
        val dejaVu = Font(Data.makeFromBytes(bytes).use { FontMgr.default.makeFromData(it) }, SIZE)
        val texts = listOf("PIZZA!", "DAZZLE", "FIZZLE")

        val read = listOf(dejaVu, font).associate { face ->
            val lines = texts.mapIndexed { index, text -> Printed(text, 40f, 100f + index * 100f, face) }
            face.typeface?.familyName to read(*lines.toTypedArray(), height = 380)
        }

        assertEquals("DejaVu Sans", dejaVu.typeface?.familyName)
        assertEquals(listOf(dejaVu, font).associate { it.typeface?.familyName to texts.map { text -> listOf(words(text)) } }, read)
    }

    /**
     * A printed underline runs close under the baseline, through the descenders: the body still stops
     * at the baseline, the underline being one piece of ink in its row whatever crosses it.
     */
    @Test
    fun `an underline through the descenders is an underline`() {
        val line = Printed("Happy jumping, typography", 40f, 120f)

        val (words) = read(line, over = { underline(line, "Happy jumping, typography", drop = 0.12f, paint = pen(width = 2f)) })

        assertEquals(listOf(words("Happy jumping, typography", underline = true)), words)
    }

    /**
     * Paper is never quite even in a photo: just under a heading's underline it may be faintly cooler
     * than the paper around the page's lines, which is no label's fill the line borders.
     */
    @Test
    fun `an underline over faintly tinted paper is an underline`() {
        val heading = Printed("Major Regions:", 40f, 100f)
        val others = listOf(Printed("Largest part of the brain", 40f, 220f), Printed("Divided into two hemispheres", 40f, 300f))
        val drop = heading.baseline + 0.32f * SIZE

        val read = read(heading, *others.toTypedArray(), under = {
            drawRect(Rect(0f, drop + 2f, 1000f, drop + 0.5f * SIZE), fill(0xFFE1E8FC.toInt()))
        }, over = { underline(heading, "Major Regions:") })

        assertEquals(listOf(words("Major Regions:", underline = true)), read[0])
    }

    /** A ruled line, or a formula's rule, runs far past the words over it. */
    @Test
    fun `a line ruled across the page under the text is not an underline`() {
        val line = Printed("Divided into two hemispheres", 300f, 120f)

        val (words) = read(line, over = { drawLine(0f, 120f + 0.32f * SIZE, 1000f, 120f + 0.32f * SIZE, pen()) })

        assertEquals(listOf(words("Divided into two hemispheres")), words)
    }

    /**
     * Ruled paper under a row of a table written on it: the row's cells are lines of their own, a
     * height or so apart, and the rule under them runs on past the row at both ends — past the
     * middle cell's samples, which see it only under the row.
     */
    @Test
    fun `a ruled line under a row of cells is not their underline`() {
        val cells = listOf(Printed("T T F", 150f, 120f), Printed("F T T", 290f, 120f), Printed("T F", 430f, 120f))
        val rule = 120f + 0.3f * SIZE

        val read = read(*cells.toTypedArray(), width = 900, over = { drawLine(0f, rule, 900f, rule, pen(0xFF6A88C0.toInt(), 2f)) })

        assertEquals(cells.map { listOf(words(it.text)) }, read)
    }

    /**
     * A slide in light letters on a dark ground, its title ruled off: what makes ink on paper — the
     * letters darker than the paper — is turned round, and nothing on it is a marker's.
     */
    @Test
    fun `light letters on a dark slide are not marked`() {
        val title = Printed("TRUTH TABLE", 60f, 100f)
        val item = Printed("1. not p or not q", 60f, 200f)

        val read = read(title, item, paper = 0xFF2B3A31.toInt(), letters = 0xFFF4F4F4.toInt(), under = {
            drawLine(0f, title.baseline + 0.3f * SIZE, 1000f, title.baseline + 0.3f * SIZE, pen(0xFF9ED2AC.toInt(), 2f))
            drawRect(Rect(40f, 240f, 600f, 330f), fill(0xFF46634C.toInt()))
        }, over = {
            drawString("T F F", 80f, 300f, font, Paint().apply { color = 0xFFF4F4F4.toInt(); isAntiAlias = true })
        })

        assertEquals(listOf(listOf(words("TRUTH TABLE")), listOf(words("1. not p or not q"))), read)
    }

    /** A truth table ruled by hand: the rules under its rows meet the bars between its columns. */
    @Test
    fun `a table's rules are not its cells' underlines`() {
        val rows = listOf(listOf("p", "q", "p and q"), listOf("T", "F", "F"), listOf("F", "T", "F"))
        val columns = listOf(80f, 200f, 320f)
        val cells = rows.flatMapIndexed { row, texts -> texts.mapIndexed { column, text -> Printed(text, columns[column] + 16f, 100f + row * 1.6f * SIZE) } }

        val read = read(*cells.toTypedArray(), width = 700, over = {
            rows.indices.forEach { row ->
                val rule = 100f + row * 1.6f * SIZE + 0.4f * SIZE
                drawLine(columns.first(), rule, 560f, rule, pen())
            }
            columns.drop(1).forEach { x -> drawLine(x, 100f - SIZE, x, 100f + 2 * 1.6f * SIZE + 0.4f * SIZE, pen()) }
        })

        assertEquals(cells.map { listOf(words(it.text)) }, read)
    }

    /**
     * A banner drawn round a word, its top too far above the letters to be looked for as a box's: its
     * sides leave its bottom upwards, past the letters.
     */
    @Test
    fun `a box drawn round a word with room above it is not an underline`() {
        val line = Printed("PIZZA!", 200f, 160f)

        val (words) = read(line, over = {
            drawRect(Rect(line.left("PIZZA!") - 12f, line.box.top - SIZE, line.right("PIZZA!") + 12f, line.baseline + 0.32f * SIZE), pen())
        })

        assertEquals(listOf(words("PIZZA!")), words)
    }

    /** A box drawn just under a line, round what follows it: its top is no underline, its sides go down. */
    @Test
    fun `the top of a box drawn under a line is not its underline`() {
        val line = Printed("CREATE MEMORY", 200f, 120f)

        val (words) = read(line, height = 300, over = {
            drawRect(Rect(line.left("CREATE") + 20f, line.baseline + 0.32f * SIZE, line.right("MEMORY") + 10f, line.baseline + 2.6f * SIZE), pen())
        })

        assertEquals(listOf(words("CREATE MEMORY")), words)
    }

    /**
     * Ruled paper in a photo: its rule is faint, and inked only in stretches — one under a word here.
     * The stretch runs on along the rule past the line, and is none of its words' underline; a word
     * underlined below the rule is still underlined.
     */
    @Test
    fun `a ruled line inked in stretches is not an underline, and an underline under it is`() {
        val ruled = Printed("the body temperature", 120f, 100f)
        val underlined = Printed("Human Brain", 120f, 220f)
        val faint = pen(0xFFA8A8A8.toInt(), 2f)

        val read = read(ruled, underlined, height = 300, under = {
            listOf(ruled, underlined).forEach { line -> drawLine(0f, line.baseline + 0.12f * SIZE, 1000f, line.baseline + 0.12f * SIZE, faint) }
            drawLine(ruled.left("body") - 4f, ruled.baseline + 0.12f * SIZE, ruled.right("body") + 30f, ruled.baseline + 0.12f * SIZE,
                pen(0xFF6E6E6E.toInt(), 2f))
        }, over = { underline(underlined, "Human Brain", drop = 0.38f) })

        assertEquals(listOf(listOf(words("the body temperature")), listOf(words("Human Brain", underline = true))), read)
    }

    /** A form's field, its printed rule faint, its name underlined in pen along the rule: the pen's line is an underline. */
    @Test
    fun `an underline drawn along a form's faint rule is an underline`() {
        val line = Printed("Reaction scheme:", 40f, 120f)
        val drop = line.baseline + 0.3f * SIZE

        val (words) = read(line, under = { drawLine(line.left("Reaction"), drop, 1000f, drop, pen(0xFFB4B4B4.toInt(), 1.5f)) },
            over = { underline(line, "Reaction scheme:", drop = 0.3f) })

        assertEquals(listOf(words("Reaction scheme:", underline = true)), words)
    }

    /** A diagram's label, underlined, the arrow pointing at it meeting the underline: one rule is no table. */
    @Test
    fun `a label's underline met by the arrow pointing at it is still an underline`() {
        val line = Printed("Hypothalamus", 200f, 200f)
        val drop = line.baseline + 0.32f * SIZE
        val x = line.right("Hypothalamus")

        val (words) = read(line, over = {
            underline(line, "Hypothalamus")
            drawLine(x + 30f, line.baseline - 2.2f * SIZE, x, drop, pen())
        })

        assertEquals(listOf(words("Hypothalamus", underline = true)), words)
    }

    @Test
    fun `a box drawn around a word is not an underline`() {
        val line = Printed("Cerebrum", 200f, 120f)

        val (words) = read(line, over = {
            drawRect(Rect(line.left("Cerebrum") - 8f, line.box.top - 6f, line.right("Cerebrum") + 8f, line.baseline + 0.32f * SIZE), pen())
        })

        assertEquals(listOf(words("Cerebrum")), words)
    }

    /** A label filled in a colour, its border drawn round it: highlighted, and the border no underline. */
    @Test
    fun `a filled label is highlighted, its border no underline`() {
        val line = Printed("Hypothalamus: Regulates hunger", 60f, 120f)
        val label = Rect(line.left("Hypothalamus:") - 8f, line.box.top - 6f, line.right("Hypothalamus:") + 8f, line.baseline + 0.3f * SIZE)

        val (words) = read(line, under = {
            drawRect(label, fill(0xFFBBDEFB.toInt()))
            drawRect(label, pen(0xFF3C3C3C.toInt(), 2f))
        })

        assertEquals(listOf(words("Hypothalamus:", highlight = PictureHighlights.BLUE), words("Regulates hunger")), words)
    }

    /** The next line, written close: a word crossed out in it runs under this line, through its own letters. */
    @Test
    fun `a line through the next line's letters is not this line's underline`() {
        val top = Printed("the body temperature", 40f, 120f)
        val bottom = Printed("a crossed out word", 40f, 120f + 0.95f * SIZE)
        val strike = bottom.baseline - font.metrics.xHeight / 2f

        val read = read(top, bottom, over = { drawLine(bottom.left("crossed") - 2f, strike, bottom.right("out") + 2f, strike, pen()) })

        assertEquals(listOf(words("the body temperature")), read[0])
    }

    /** A label filled in and ruled off underneath, with no box round it: highlighted, and its rule no underline. */
    @Test
    fun `a filled label's rule is no underline`() {
        val line = Printed("Brainstem: Connects the brain", 60f, 120f)
        val left = line.left("Brainstem:") - 8f
        val right = line.right("Brainstem:") + 8f
        val bottom = line.baseline + 0.3f * SIZE

        val (words) = read(line, under = {
            drawRect(Rect(left, line.box.top - 4f, right, bottom), fill(0xFFC8F5A0.toInt()))
            drawLine(left, bottom, right, bottom, pen(0xFF3C3C3C.toInt(), 2.5f))
        })

        assertEquals(listOf(words("Brainstem:", highlight = PictureHighlights.GREEN), words("Connects the brain")), words)
    }

    // --- PaddleOCR-VL's lines ---

    /**
     * PaddleOCR-VL gives a line's box, off its letters, and its text without character edges: the
     * text is laid on the ink's word gaps, so a narrow word's mark stays on it.
     */
    @Test
    fun `a line read without character edges finds its words on the ink`() {
        val text = "ill MMMMMM WWWW"
        val line = Printed(text, 40f, 120f)
        val boxHeight = line.box.height
        // Higher than the letters by a quarter of the box, as PaddleOCR-VL's often are.
        val spotted = PictureLine(0, quad(PixelBox(line.box.left, line.box.top - 0.25f * boxHeight, line.box.right, line.box.bottom - 0.25f * boxHeight)))
        val even = FloatArray(text.length + 1) { it / text.length.toFloat() }

        val marks = raster(1000, 400) { canvas ->
            canvas.clear(WHITE)
            canvas.highlight(line, "ill", 0xFFFFF176.toInt())
            canvas.drawString(text, line.x, line.baseline, font, ink)
            canvas.underline(line, "WWWW")
        }.use { image ->
            pictureEmphasis(listOf(spotted), listOf(LineText(text, 1f, even, edgesMeasured = false)), image::patch, boxesFitLetters = false)
        }

        assertEquals(listOf(words("ill", highlight = PictureHighlights.YELLOW), words("MMMMMM"), words("WWWW", underline = true)),
            emphasisedWords(text, marks.single()))
    }

    // --- The reading's bounds ---

    @Test
    fun `a line without a reading, or off the picture, is told nothing`() {
        val line = Printed("anything", 40f, 120f)
        raster(400, 200) { it.clear(WHITE); it.drawString(line.text, line.x, line.baseline, font, ink) }.use { image ->
            val lines = listOf(PictureLine(0, quad(line.box)), PictureLine(1, quad(PixelBox(900f, 900f, 980f, 940f))))

            val marks = pictureEmphasis(lines, listOf(null, LineText("gone", 0.9f, FloatArray(5) { it / 4f })), image::patch)

            assertEquals(listOf(null, null), marks)
        }
    }

    @Test(expected = CancellationException::class)
    fun `a cancelled reading stops telling marks`() {
        val line = Printed("anything", 40f, 120f)
        pictureEmphasis(listOf(PictureLine(0, quad(line.box))), listOf(LineText(line.text, 0.9f, line.edges)),
            pixels = { null }, checkCancelled = { throw CancellationException("stopped") })
    }

    // --- Words ---

    @Test
    fun `a word is marked as most of its characters are, and words marked alike are one piece`() {
        val text = "one two three"
        val underlined = TextEmphasis(underline = true)
        // "one" all underlined, "two" two of three, "three" two of five.
        val marks = marked(text, "one" to underlined, "tw" to underlined, "th" to underlined)

        assertEquals(listOf(words("one two", underline = true), words("three")), emphasisedWords(text, marks))
    }

    @Test
    fun `a formula in the text is one word, marked as a whole`() {
        val text = "so \\(a+b\\) holds"
        val yellow = TextEmphasis(highlight = PictureHighlights.YELLOW)

        val pieces = emphasisedWords(text, marked(text, "\\(a+" to yellow))

        assertEquals(listOf(words("so"), words("\\(a+b\\)", highlight = PictureHighlights.YELLOW), words("holds")), pieces)
    }

    @Test
    fun `without marks, or with marks for another text, the words are one plain piece`() {
        assertEquals(listOf(words("a b")), emphasisedWords(" a b ", null))
        assertEquals(listOf(words("a b")), emphasisedWords("a b", List(2) { TextEmphasis(underline = true) }))
        assertTrue(emphasisedWords("  ", List(2) { TextEmphasis.None }).isEmpty())
    }
}

private const val SIZE = 40f
private const val WHITE = 0xFFFFFFFF.toInt()
private const val INK = 0xFF1A1A1A.toInt()
private const val PEN = 0xFF202040.toInt()
