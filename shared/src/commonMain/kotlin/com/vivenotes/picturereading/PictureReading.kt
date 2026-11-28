package com.vivenotes.picturereading

import com.vivenotes.model.ocr.TextDetection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** What a picture read as, in reading order, before it becomes objects on a page. */
class PictureDocument(val width: Int, val height: Int, val elements: List<PictureElement>) {
    val isEmpty: Boolean get() = elements.isEmpty()
}

/** One thing read out of a picture, with where it was. */
sealed interface PictureElement {
    val box: PixelBox

    /** Words, with any formula written among them. */
    data class Paragraph(val style: ParagraphStyle, val pieces: List<TextPiece>, override val box: PixelBox) : PictureElement {
        val plainText: String get() = pieces.joinToString(" ") { if (it is TextPiece.Words) it.text else it.latex() }
    }

    /** A formula on a line of its own, as LaTeX. */
    data class Formula(val latex: String, override val box: PixelBox) : PictureElement

    /** Part of the picture kept as a picture: a drawing, a chart, or a formula nothing could read. */
    class Figure(override val box: PixelBox, val png: ByteArray?) : PictureElement

    /**
     * A table (TB4): its cells' text by row and column, how wide each column was across the picture
     * in its pixels, and whether its first row is the table's head.
     */
    data class Table(
        val cells: List<List<String>>,
        val columnWidths: List<Float>,
        val headerRow: Boolean,
        override val box: PixelBox,
    ) : PictureElement
}

enum class ParagraphStyle { Title, Heading, Body, Bullet }

/** A stretch of a paragraph: words as written, or a formula among them. */
sealed interface TextPiece {
    data class Words(val text: String) : TextPiece
    data class Math(val latex: String) : TextPiece
}

private fun TextPiece.latex(): String = (this as TextPiece.Math).latex

/** How far a reading has got, for the progress shown over the picture. */
sealed interface PictureReadingProgress {
    data object Layout : PictureReadingProgress
    data class Text(val done: Int, val total: Int) : PictureReadingProgress
    data class Formulas(val done: Int, val total: Int) : PictureReadingProgress
}

/** One line as the text recognizer read it: trimmed text, and its character edges along the strip. */
class LineText(val text: String, val confidence: Float, val edges: FloatArray)

/**
 * The recognition one picture's reading needs, in that picture's pixels. The desktop runs it on ONNX
 * Runtime over a decoded image; tests answer it from tables.
 */
interface PictureRecognizer {
    val width: Int
    val height: Int

    /** Whether formulas can be read at all: a formula model is installed. */
    val formulasAvailable: Boolean

    /** The layout model's rows, or null when there is no layout model: the picture is read line by line. */
    suspend fun layout(): List<LayoutDetection>?

    /** Every line of text the detector finds, in source pixels. */
    suspend fun lines(): List<TextDetection.Quad>

    /**
     * Reads [lines] with every box in [masks] painted out in the colour of the paper around it, so
     * a formula inside a line is not read a second time as letters. [onRead] once per line.
     */
    suspend fun readLines(lines: List<PictureLine>, masks: List<PixelBox>, onRead: () -> Unit): List<LineText?>

    /** The formula in [box], as LaTeX; blank when the model made nothing of it. */
    suspend fun readFormula(box: PixelBox): String

    /**
     * The grid of the table in [box] (TB2): its rows, columns and cells, each cell's box in the
     * picture's pixels. Null when there is no table model, or it found no cell.
     */
    suspend fun table(box: PixelBox): TableStructure? = null

    /**
     * The table in [box] read whole, row by row and cell by cell (VL2): a reader that reads tables
     * itself rather than giving a grid to fill. Null when it does not, or could not.
     */
    suspend fun tableCells(box: PixelBox): List<List<String>>? = null

    /**
     * Whether a line's reading already holds the formulas written in it, as `\(…\)` (VL3): a reader
     * that reads math as it reads words. Inline formulas are then neither masked nor read apart.
     */
    val inlineMathInText: Boolean get() = false

    /** [box] cut out as a PNG, or null when it cannot be. */
    suspend fun crop(box: PixelBox): ByteArray?
}

/**
 * Reads a picture into text, formulas, figures and tables (PR1): layout, tables' grids, lines, text,
 * then formulas, then assembly in reading order. All text is read before any formula, so a formula
 * model that evicts the text recognizer does so once.
 */
suspend fun readPicture(
    recognizer: PictureRecognizer,
    onProgress: (PictureReadingProgress) -> Unit = {},
): PictureDocument {
    val width = recognizer.width
    val height = recognizer.height
    onProgress(PictureReadingProgress.Layout)
    val found = recognizer.layout()?.let { pictureRegions(it, width, height) }.orEmpty()
    currentCoroutineContext().ensureActive()
    // A table whose grid was found holds everything inside it (TB3): the layout model calls a
    // cell's "-4-5 = -9" a display formula and a column head's "P∧R" an inline one, and both are
    // the table's text.
    // A grid that could not be found costs the table its grid, not the picture its reading: the
    // table is read row by row, as it was before tables had grids.
    val structures = HashMap<LayoutRegion, TableStructure>()
    val readTables = HashMap<LayoutRegion, List<List<String>>>()
    found.filter { it.kind == LayoutKind.Table }.forEach { region ->
        try {
            val cells = recognizer.tableCells(region.box)
            if (cells != null) readTables[region] = cells
            else recognizer.table(region.box)?.let { structures[region] = it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
        }
        currentCoroutineContext().ensureActive()
    }
    val holding = structures.keys + readTables.keys
    val regions = if (holding.isEmpty()) found else found.filter { region ->
        region in holding || holding.none { table -> region.box.shareInside(table.box) >= TABLE_HOLDS }
    }
    val lines = recognizer.lines().mapIndexed(::PictureLine)
        .filter { it.box.width >= 2f && it.box.height >= 2f }
    val owners = lineOwners(lines, regions)

    // Text: every line a text region owns, every line nothing owns, and a formula region's lines —
    // cheap to read, and what shows a "formula" to be a sentence the layout model was unsure of.
    val textLines = lines.filter { line ->
        owners[line.index].let { it == null || it.kind.readsAsText() || it.kind == LayoutKind.DisplayFormula }
    }
    val inline = if (recognizer.formulasAvailable && !recognizer.inlineMathInText) {
        regions.filter { it.kind == LayoutKind.InlineFormula }
    } else emptyList()
    var read = 0
    onProgress(PictureReadingProgress.Text(0, textLines.size))
    val readings = recognizer.readLines(textLines, inline.map { it.box }) {
        read++
        onProgress(PictureReadingProgress.Text(read, textLines.size))
    }
    val textOf = HashMap<Int, LineText>()
    textLines.zip(readings).forEach { (line, reading) ->
        if (reading != null && reading.text.isNotBlank()) textOf[line.index] = reading
    }
    currentCoroutineContext().ensureActive()

    val typicalHeight = textLines.map { it.lineHeight }.median() ?: lines.map { it.lineHeight }.median() ?: 1f
    val blocks = ArrayList<Block>()

    fun rowText(row: List<PictureLine>) = row.joinToString(" ") { textOf[it.index]?.text.orEmpty() }.trim()

    // A reader that writes math as it reads it has already said which lines are math (VL3): a line is a
    // formula when its reading is nothing but one formula. The detector's symbol count would take a
    // truth table's rows of T and F, or a sentence with a formula in it, for equations.
    val formulaRow: (String, Float) -> Boolean = if (recognizer.inlineMathInText) {
        { text, _ -> WHOLE_FORMULA.matches(text.trim()) }
    } else ::isFormulaRow

    // Regions, in the model's reading order.
    regions.forEach { region ->
        val own = lines.filter { owners[it.index] === region }
        when (region.kind) {
            LayoutKind.Text -> if (own.any { it.index in textOf }) {
                blocks += splitFormulaRows(region, pictureRows(own), ::rowText, typicalHeight, recognizer.formulasAvailable, formulaRow)
            }
            LayoutKind.Title, LayoutKind.Heading ->
                if (own.any { it.index in textOf }) blocks += Block.Lines(region.kind, pictureRows(own), region.rank.toFloat(), region.box)
            LayoutKind.Table -> if (region in readTables) {
                blocks += Block.ReadTable(region.box, readTables.getValue(region), own, region.rank.toFloat())
            } else if (own.any { it.index in textOf }) {
                val structure = structures[region]
                blocks += if (structure == null) Block.Lines(region.kind, pictureRows(own), region.rank.toFloat(), region.box)
                    else Block.Table(region.box, structure, own, region.rank.toFloat())
            }
            LayoutKind.DisplayFormula -> {
                val rows = pictureRows(own)
                val reading = rows.joinToString(" ") { row -> row.joinToString(" ") { textOf[it.index]?.text.orEmpty() } }
                blocks += if (readsAsProse(reading)) Block.Lines(LayoutKind.Text, rows, region.rank.toFloat(), region.box)
                    else Block.Formula(region.box, own, region.rank.toFloat())
            }
            LayoutKind.Figure -> blocks += Block.Figure(region.box, region.rank.toFloat())
            LayoutKind.InlineFormula, LayoutKind.Dropped -> Unit
        }
    }

    // Lines nothing owns (PR6): grouped into rows, each row a formula or words.
    val orphanRows = pictureRows(lines.filter { owners[it.index] == null && it.index in textOf })
    val formulaRows = orphanRows.filter { row ->
        formulaRow(row.joinToString(" ") { textOf.getValue(it.index).text }, row.maxOf { it.lineHeight } / typicalHeight)
    }.toSet()
    val absorbed = HashSet<Int>()
    if (recognizer.formulasAvailable) {
        // Short orphan readings, and rows already taken for formulas, can be a formula's limits or its
        // left-hand side; words in a paragraph cannot.
        val candidates = orphanRows.flatMap { row ->
            if (row in formulaRows) row else row.filter { line ->
                textOf.getValue(line.index).text.count { !it.isWhitespace() } <= SHORT_READING
            }
        }
        orphanRows.filter { it in formulaRows }.forEach { row ->
            blocks += Block.Formula(row.bounds(), row, orphanOrder(row.bounds(), regions))
        }
        // Tallest first: an integral takes its limits before a stray subscript can stand alone. A
        // formula row a taller one took whole is part of that one, not a formula of its own.
        val taken = HashSet<Block.Formula>()
        blocks.filterIsInstance<Block.Formula>().sortedByDescending { it.seed.height }.forEach { block ->
            if (block.own.isNotEmpty() && block.own.all { it.index in absorbed }) {
                taken += block
                return@forEach
            }
            val available = candidates.filter { it.index !in absorbed && it !in block.own }
            val (crop, grown) = formulaCrop(block.seed, block.own, available)
            block.crop = crop
            block.own.forEach { absorbed += it.index }
            grown.forEach { absorbed += it.index }
        }
        blocks.removeAll(taken)
    }
    val wordRows = orphanRows.filter { it !in formulaRows || !recognizer.formulasAvailable }
        .map { row -> row.filter { it.index !in absorbed } }
        .filter { row -> row.isNotEmpty() }
    paragraphsOf(wordRows, typicalHeight).forEach { rows ->
        val bounds = rows.flatten().bounds()
        // A formula read as words (no formula model) is tall for the same reason, and no heading.
        val heading = rows.size == 1 && rows.single() !in formulaRows &&
            rows.single().maxOf { it.lineHeight } >= typicalHeight * HEADING_HEIGHT
        blocks += Block.Lines(if (heading) LayoutKind.Heading else LayoutKind.Text, rows, orphanOrder(bounds, regions), bounds)
    }

    // Formulas, after all text.
    val formulas = blocks.filterIsInstance<Block.Formula>()
    val inlineReadings = HashMap<LayoutRegion, String>()
    val total = formulas.size + inline.size
    var formulasRead = 0
    if (recognizer.formulasAvailable && total > 0) {
        onProgress(PictureReadingProgress.Formulas(0, total))
        // A reading stuck in a loop is no reading: the formula stays a picture.
        fun usable(latex: String) = withoutNumbering(latex).takeUnless { it.isEmpty() || isLoopingLatex(it) }
        formulas.forEach { block ->
            val crop = block.crop ?: block.seed
            block.latex = usable(recognizer.readFormula(crop.padded(crop.height * FORMULA_PADDING, width, height)))
            onProgress(PictureReadingProgress.Formulas(++formulasRead, total))
        }
        inline.forEach { region ->
            usable(recognizer.readFormula(region.box.padded(region.box.height * FORMULA_PADDING, width, height)))
                ?.let { inlineReadings[region] = it }
            onProgress(PictureReadingProgress.Formulas(++formulasRead, total))
        }
    }
    currentCoroutineContext().ensureActive()

    // Assembly, in reading order; ties go down the picture.
    val elements = ArrayList<PictureElement>()
    blocks.sortedWith(compareBy<Block> { it.order }.thenBy { it.top }).forEach { block ->
        when (block) {
            is Block.Lines -> elements += paragraphs(block, textOf, inlineReadings)
            is Block.Formula -> {
                val latex = block.latex
                val crop = block.crop ?: block.seed
                elements += if (latex.isNullOrBlank()) {
                    PictureElement.Figure(crop, recognizer.crop(crop))
                } else PictureElement.Formula(latex, crop)
            }
            is Block.Figure -> elements += PictureElement.Figure(block.box, recognizer.crop(block.box))
            is Block.ReadTable -> when (val reading = readTableCells(block.cells, block.box)) {
                is TableReading.Grid -> elements += reading.table
                TableReading.Prose, TableReading.Unusable -> elements += paragraphs(
                    Block.Lines(LayoutKind.Table, pictureRows(block.own), block.order, block.box), textOf, inlineReadings)
            }
            is Block.Table -> when (val reading = readTable(block.structure, block.box, block.own, textOf)) {
                is TableReading.Grid -> elements += reading.table
                // Not a table after all: its lines are the notes they look like, in paragraphs as
                // lines no region holds are.
                TableReading.Prose -> paragraphsOf(pictureRows(block.own.filter { it.index in textOf }), typicalHeight).forEach { rows ->
                    elements += paragraphs(Block.Lines(LayoutKind.Text, rows, block.order, rows.flatten().bounds()), textOf, inlineReadings)
                }
                // A grid the page cannot hold: its rows as they were read before tables had grids.
                TableReading.Unusable -> elements += paragraphs(
                    Block.Lines(LayoutKind.Table, pictureRows(block.own), block.order, block.box), textOf, inlineReadings)
            }
        }
    }
    return PictureDocument(width, height, elements)
}

/** What will be read, before it is: a run of text lines, a formula, or a figure. */
private sealed class Block(val order: Float) {
    abstract val top: Float

    class Lines(val kind: LayoutKind, val rows: List<List<PictureLine>>, order: Float, val box: PixelBox) : Block(order) {
        override val top: Float get() = box.top
    }

    class Formula(val seed: PixelBox, val own: List<PictureLine>, order: Float) : Block(order) {
        var crop: PixelBox? = null
        var latex: String? = null
        override val top: Float get() = seed.top
    }

    class Figure(val box: PixelBox, order: Float) : Block(order) {
        override val top: Float get() = box.top
    }

    /** A table region its reader read whole (VL2), with the lines it owns should the cells not fit a table. */
    class ReadTable(val box: PixelBox, val cells: List<List<String>>, val own: List<PictureLine>, order: Float) : Block(order) {
        override val top: Float get() = box.top
    }

    /** A table region whose grid was found, with the lines it owns. */
    class Table(val box: PixelBox, val structure: TableStructure, val own: List<PictureLine>, order: Float) : Block(order) {
        override val top: Float get() = box.top
    }
}

/**
 * A text region's rows, with the equations among them taken out as formulas of their own: on
 * handwriting the layout model scores a display formula and "text" within a hundredth of each other,
 * and a paragraph region often runs on over the equation it introduces (g027's "A first order
 * necessary condition is / δJ(x;h) = 0 ∀h"). A short row hard against a formula row — an integral's
 * limit read on its own — goes with it. The pieces keep the region's place in the reading order and
 * their own order down it.
 */
private fun splitFormulaRows(
    region: LayoutRegion,
    rows: List<List<PictureLine>>,
    rowText: (List<PictureLine>) -> String,
    typicalHeight: Float,
    formulasAvailable: Boolean,
    formulaRow: (String, Float) -> Boolean = ::isFormulaRow,
): List<Block> {
    val order = region.rank.toFloat()
    val formula = rows.map { row ->
        val text = rowText(row)
        formulasAvailable && formulaRow(text, row.maxOf { it.lineHeight } / typicalHeight) && !readsAsProse(text)
    }
    if (formula.none { it }) return listOf(Block.Lines(region.kind, rows, order, region.box))
    // Short rows beside a formula row join it.
    val joined = BooleanArray(rows.size)
    rows.indices.filter { formula[it] }.forEach { index ->
        val height = rows[index].bounds().height
        listOf(index - 1, index + 1).filter { it in rows.indices && !formula[it] }.forEach { neighbour ->
            val box = rows[neighbour].bounds()
            val gap = maxOf(box.top - rows[index].bounds().bottom, rows[index].bounds().top - box.bottom)
            if (rowText(rows[neighbour]).count { !it.isWhitespace() } <= SHORT_READING && gap <= height * LIMIT_ROW_GAP) {
                joined[neighbour] = true
            }
        }
    }
    val blocks = ArrayList<Block>()
    val text = ArrayList<List<PictureLine>>()
    fun flush() {
        if (text.isNotEmpty()) blocks += Block.Lines(LayoutKind.Text, text.toList(), order, text.flatten().bounds())
        text.clear()
    }
    rows.forEachIndexed { index, row ->
        when {
            formula[index] -> {
                flush()
                val own = row + listOf(index - 1, index + 1).filter { it in rows.indices && joined[it] }.flatMap { rows[it] }
                blocks += Block.Formula(own.bounds(), own, order)
            }
            joined[index] -> Unit
            else -> text += row
        }
    }
    flush()
    return blocks
}

private fun LayoutKind.readsAsText(): Boolean =
    this == LayoutKind.Title || this == LayoutKind.Heading || this == LayoutKind.Text || this == LayoutKind.Table

/**
 * Where a run of lines no region holds goes in the reading order: after the last region, by the
 * model's own order, that starts above it.
 */
private fun orphanOrder(box: PixelBox, regions: List<LayoutRegion>): Float =
    (regions.filter { it.box.top <= box.top }.maxOfOrNull { it.rank } ?: -1) + 0.5f

/**
 * Orphan rows gathered into paragraphs: a row continues the one above when the gap between them is
 * under a line height, they share some width, and they are written at about the same size — a
 * heading is taller than the text under it, and stands alone.
 */
private fun paragraphsOf(rows: List<List<PictureLine>>, typicalHeight: Float): List<List<List<PictureLine>>> {
    val paragraphs = ArrayList<MutableList<List<PictureLine>>>()
    rows.sortedBy { it.bounds().top }.forEach { row ->
        val box = row.bounds()
        val last = paragraphs.lastOrNull()
        val previousRow = last?.last()
        val previous = previousRow?.bounds()
        val continues = previous != null && box.top - previous.bottom <= typicalHeight * PARAGRAPH_GAP &&
            min(box.right, previous.right) - max(box.left, previous.left) > 0f && run {
                val here = row.maxOf { it.lineHeight }
                val before = previousRow.maxOf { it.lineHeight }
                max(here, before) <= min(here, before) * SAME_SIZE
            }
        if (continues) last!! += row else paragraphs += mutableListOf(row)
    }
    return paragraphs
}

/** A run of rows as paragraphs: a title or heading whole, a table row by row, text by bullets. */
private fun paragraphs(
    block: Block.Lines,
    textOf: Map<Int, LineText>,
    inline: Map<LayoutRegion, String>,
): List<PictureElement.Paragraph> {
    val rows = block.rows.mapNotNull { row ->
        val pieces = row.flatMap { line -> textOf[line.index]?.let { piecesOf(line, it, inline) }.orEmpty() }
        if (pieces.isEmpty()) null else row to pieces
    }
    if (rows.isEmpty()) return emptyList()
    fun paragraph(style: ParagraphStyle, parts: List<Pair<List<PictureLine>, List<TextPiece>>>) =
        PictureElement.Paragraph(style, joinRows(parts.map { it.second }), parts.flatMap { it.first }.bounds())
    return when (block.kind) {
        LayoutKind.Title -> listOf(paragraph(ParagraphStyle.Title, rows))
        LayoutKind.Heading -> listOf(paragraph(ParagraphStyle.Heading, rows))
        LayoutKind.Table -> rows.map { (row, _) ->
            val cells = row.mapNotNull { textOf[it.index]?.text?.takeIf(String::isNotBlank) }
            PictureElement.Paragraph(ParagraphStyle.Body, listOf(TextPiece.Words(cells.joinToString("\t"))), row.bounds())
        }
        else -> {
            val result = ArrayList<PictureElement.Paragraph>()
            var current = ArrayList<Pair<List<PictureLine>, List<TextPiece>>>()
            var style = ParagraphStyle.Body
            fun flush() {
                if (current.isNotEmpty()) result += paragraph(style, current)
                current = ArrayList()
            }
            rows.forEach { (row, pieces) ->
                val bullet = (pieces.first() as? TextPiece.Words)?.text?.let(::bulletless)
                if (bullet != null) {
                    flush()
                    style = ParagraphStyle.Bullet
                    current += row to (if (bullet.isEmpty()) pieces.drop(1) else listOf(TextPiece.Words(bullet)) + pieces.drop(1))
                } else {
                    if (style == ParagraphStyle.Bullet && current.isEmpty()) style = ParagraphStyle.Body
                    current += row to pieces
                }
            }
            flush()
            result.filter { it.pieces.isNotEmpty() }
        }
    }
}

/**
 * A line's reading with the inline formulas inside it put back (PR8): each at the character boundary
 * nearest its centre along the line, the masked gap the recognizer read as blank.
 */
private fun piecesOf(line: PictureLine, reading: LineText, inline: Map<LayoutRegion, String>): List<TextPiece> {
    val text = reading.text.trim()
    val inside = inline.entries
        .filter { (region, _) -> region.box.centerY in line.box.top..line.box.bottom &&
            region.box.centerX in line.box.left..line.box.right }
        .map { (region, latex) -> alongLine(line, region.box.centerX, region.box.centerY) to latex }
        .sortedBy { it.first }
    if (inside.isEmpty()) return if (text.isEmpty()) emptyList() else listOf(TextPiece.Words(text))
    val pieces = ArrayList<TextPiece>()
    var from = 0
    inside.forEach { (fraction, latex) ->
        val at = boundaryNearest(reading.edges, fraction, text.length).coerceAtLeast(from)
        text.substring(from, at).trim().takeIf { it.isNotEmpty() }?.let { pieces += TextPiece.Words(it) }
        pieces += TextPiece.Math(latex)
        from = at
    }
    text.substring(from).trim().takeIf { it.isNotEmpty() }?.let { pieces += TextPiece.Words(it) }
    return pieces
}

/** How far along the line, 0 to 1 in its reading direction, the point is. */
private fun alongLine(line: PictureLine, x: Float, y: Float): Float {
    val corners = line.quad.readingCorners
    val start = corners[0]
    val end = corners[1]
    val dx = end.x - start.x
    val dy = end.y - start.y
    val length = dx * dx + dy * dy
    if (length <= 0f) return 0f
    return (((x - start.x) * dx + (y - start.y) * dy) / length).coerceIn(0f, 1f)
}

/** The character offset whose edge is nearest [fraction]; the proportional offset without edges. */
private fun boundaryNearest(edges: FloatArray, fraction: Float, length: Int): Int {
    if (edges.size != length + 1) return (fraction * length).toInt().coerceIn(0, length)
    var best = 0
    edges.forEachIndexed { index, edge -> if (abs(edge - fraction) < abs(edges[best] - fraction)) best = index }
    return best
}

/** Rows of one paragraph joined: a word broken with a hyphen at a line's end is mended. */
internal fun joinRows(rows: List<List<TextPiece>>): List<TextPiece> {
    val joined = ArrayList<TextPiece>()
    rows.forEach { row ->
        row.forEach { piece ->
            val last = joined.lastOrNull()
            if (piece is TextPiece.Words && last is TextPiece.Words) {
                val mended = last.text.endsWith("-") && last.text.length > 1 && last.text[last.text.length - 2].isLetter() &&
                    piece.text.firstOrNull()?.isLowerCase() == true
                joined[joined.lastIndex] = TextPiece.Words(
                    if (mended) last.text.dropLast(1) + piece.text else last.text + " " + piece.text)
            } else joined += piece
        }
    }
    return joined
}

/** The text after a leading bullet glyph, or null when the text does not start with one. */
private fun bulletless(text: String): String? {
    val first = text.firstOrNull() ?: return null
    if (first !in BULLETS) return null
    // A hyphen or asterisk is a bullet only when a space follows; otherwise it is a minus or a footnote.
    if ((first == '-' || first == '*') && text.getOrNull(1)?.isWhitespace() != true) return null
    return text.drop(1).trimStart()
}

private fun List<Float>.median(): Float? = if (isEmpty()) null else sorted()[size / 2]

/** A reading that is one formula and nothing else: `\(…\)` around the whole line. */
private val WHOLE_FORMULA = Regex("^\\\\\\((?:(?!\\\\\\)).)*\\\\\\)$", RegexOption.DOT_MATCHES_ALL)

/** How much of a region has to lie inside a table with a grid for the table to hold it. */
private const val TABLE_HOLDS = 0.75f
private const val SHORT_READING = 3
private const val LIMIT_ROW_GAP = 0.6f
private const val HEADING_HEIGHT = 1.5f
private const val PARAGRAPH_GAP = 1f
private const val SAME_SIZE = 1.4f
private const val FORMULA_PADDING = 0.06f
private const val BULLETS = "•·◦○●▪■□‣⁃∙-*–↳"
