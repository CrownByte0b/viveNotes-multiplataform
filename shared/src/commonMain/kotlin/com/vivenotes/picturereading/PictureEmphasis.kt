package com.vivenotes.picturereading

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * How a stretch of words was marked on the page (EM1): underlined, or highlighted, [highlight] being
 * the editor's highlighter ink nearest the marker's colour (one of [PictureHighlights]).
 */
data class TextEmphasis(val underline: Boolean = false, val highlight: Int? = null) {
    companion object {
        val None = TextEmphasis()
    }
}

/** The editor's highlighter inks (`EditorDefaults.SUPPORTED_HIGHLIGHTS`) a marker on paper is read as. */
object PictureHighlights {
    const val YELLOW = 0x66FFEB3B
    const val GREEN = 0x6676FF03
    const val BLUE = 0x6640C4FF
    const val PINK = 0x66FF4081
    const val ORANGE = 0x66FF9100
    const val PURPLE = 0x66B388FF
}

/** A rectangle of a picture: unpremultiplied ARGB row by row, its top-left pixel at [left], [top]. */
class PixelPatch(val left: Int, val top: Int, val width: Int, val height: Int, val argb: IntArray) {
    init {
        require(argb.size >= width * height) { "patch holds fewer pixels than its bounds" }
    }
}

/**
 * How each character of each line's reading is marked on the page (EM2), measured on the picture's
 * pixels: one [TextEmphasis] per character of [readings]' text, or null for a line with no reading
 * or none to measure. [pixels] cuts a rectangle out of the picture (null when it cannot); [lines]
 * are every line the detector found, so a neighbour's letters are never taken for this line's
 * underline and an underline running on under the next word of its row is still this line's.
 *
 * Highlights are told against the paper around each line: the median of the paper just above and
 * below it and its [PAPER_NEIGHBOURS] nearest lines. A picture taken under warm light, whose paper
 * is cream, does not read as highlighted throughout, nor does the side of a photo lit cooler than
 * the rest; and a line whose own surroundings are highlighted too — the middle of a highlighted
 * block — or printed on a coloured slide is still told against the paper beyond them: surroundings
 * clearly coloured next to the page's paper are no line's paper.
 *
 * [boxesFitLetters] says the lines' boxes are the text detector's, drawn around the letters; PaddleOCR-VL's
 * can sit above or below them, and the letters are then looked for a little past the box.
 */
fun pictureEmphasis(
    lines: List<PictureLine>,
    readings: List<LineText?>,
    pixels: (PixelBox) -> PixelPatch?,
    boxesFitLetters: Boolean = true,
    checkCancelled: () -> Unit = {},
): List<List<TextEmphasis>?> {
    val samples = lines.mapIndexed { index, line ->
        checkCancelled()
        if (readings.getOrNull(index)?.text.isNullOrEmpty()) null else LineSamples.of(line, pixels)
    }
    val allRings = samples.mapIndexedNotNull { index, sampled -> sampled?.ringColour()?.let { lines[index] to it } }
    val page = medianColour(allRings.map { it.second }) ?: medianColour(samples.mapNotNull { it?.textColour() }) ?: return lines.map { null }
    // A line printed on a coloured slide, or inside a highlighted block, has no paper around it to
    // offer its neighbours.
    val rings = allRings.filter { (_, colour) -> paperLike(colour, page) }
    return lines.mapIndexed { index, line ->
        checkCancelled()
        val reading = readings.getOrNull(index)
        val sampled = samples[index]
        if (reading == null || sampled == null) return@mapIndexed null
        val paper = medianColour(rings.sortedBy { (other, _) ->
            val dx = other.box.centerX - line.box.centerX
            val dy = other.box.centerY - line.box.centerY
            dx * dx + dy * dy
        }.take(PAPER_NEIGHBOURS + 1).map { it.second }) ?: page
        val bodyReach = if (boxesFitLetters) 0f else BODY_REACH
        fun around(of: LineSamples) = lines.filter { it.index != line.index && it.box.intersection(of.reach) > 0f }
        val marks = sampled.emphasis(reading, paper, around(sampled), bodyReach)
        // An underline that ran off the samples under the next words of its row may run on under the
        // whole row and past it, as paper's rules and a table's do: the line is measured again with
        // the whole row in its samples.
        val (before, after) = sampled.rowBeyond(around(sampled))
        if (!marks.cutShort || (before <= 0f && after <= 0f)) return@mapIndexed marks.marks
        val wide = LineSamples.of(line, pixels, before, after) ?: return@mapIndexed marks.marks
        wide.emphasis(reading, paper, around(wide), bodyReach).marks
    }
}

/** A line's marks, and whether an underline in them ran to the end of its samples ([LineSamples.emphasis]). */
internal class LineMarks(val marks: List<TextEmphasis>, val cutShort: Boolean)

/**
 * A line's pixels resampled in its own frame (EM3): columns along its reading direction, rows across
 * it, the text's own box from [coreTop] to [coreBottom] and from [textStart] to [textEnd], with
 * [ABOVE] and [BELOW] of its height above and below it and [BESIDE] heights either side — where a
 * box's border, an underline and the paper around the line are.
 */
internal class LineSamples private constructor(
    val frame: LineFrame,
    val step: Float,
    val columns: Int,
    val rows: Int,
    /** RGB of each sample, row by row; -1 off the picture. */
    val rgb: IntArray,
    val lum: FloatArray,
    /** The picture's rectangle the samples were taken from. */
    val reach: PixelBox,
    /** Where the first column is along the line: [BESIDE] heights before its start, or further. */
    val uFrom: Float,
) {
    val vFrom: Float = -ABOVE * frame.height
    val coreTop: Int = rowOf(0f)
    val coreBottom: Int = rowOf(frame.height).coerceAtMost(rows - 1)
    val textStart: Int = columnOf(0f)
    val textEnd: Int = columnOf(frame.length).coerceAtMost(columns - 1)

    fun columnOf(u: Float): Int = ((u - uFrom) / step).toInt().coerceIn(0, columns - 1)
    fun rowOf(v: Float): Int = ((v - vFrom) / step).toInt().coerceIn(0, rows - 1)
    private fun present(row: Int, column: Int) = rgb[row * columns + column] >= 0

    /** The paper just above and below the text: the brighter half of those samples, channel by channel. */
    fun ringColour(): Int? {
        val h = frame.height
        val ring = (rowOf(-RING_FAR * h)..rowOf(-RING_NEAR * h)) + (rowOf(h + RING_NEAR * h)..rowOf(h + RING_FAR * h))
        return brighterHalf(ring.flatMap { row -> (textStart..textEnd).map { row * columns + it } })
    }

    /** The background behind the text itself, as [ringColour] takes the paper's. */
    fun textColour(): Int? = brighterHalf((coreTop..coreBottom).flatMap { row -> (textStart..textEnd).map { row * columns + it } })

    private fun brighterHalf(indices: List<Int>): Int? {
        val present = indices.filter { rgb[it] >= 0 }
        if (present.size < MIN_RING_SAMPLES) return null
        val cut = present.map { lum[it] }.sorted()[present.size / 2]
        return medianColour(present.filter { lum[it] >= cut }.map { rgb[it] })
    }

    /**
     * The marks on each character of [reading]: highlights told against [paper], underlines told
     * from the rules, boxes and letters of [neighbours]; [bodyReach] heights past the box the letters
     * may be (PaddleOCR-VL's boxes). [LineMarks.cutShort] when an underline ran to the end of the
     * samples, where [rowBeyond] says whether the row goes on.
     */
    fun emphasis(reading: LineText, paper: Int, neighbours: List<PictureLine>, bodyReach: Float = 0f): LineMarks {
        val text = reading.text
        if (text.isEmpty()) return LineMarks(emptyList(), cutShort = false)
        if (!darkOnLight()) return LineMarks(List(text.length) { TextEmphasis.None }, cutShort = false)
        // A column's background is the brightest of its samples, between the letters: across the whole
        // box for telling ink from paper, across the letters' own rows for a highlight, which is often
        // narrower than the box and would lose to the paper above and below it. For ink, the brightest
        // of the columns either side too: a box's side runs down a column through the whole box.
        val beside = (CHARACTER_MARGIN * frame.height / step).roundToInt()
        val ownLum = FloatArray(columns) { Float.NaN }
        for (column in 0 until columns) {
            val core = (coreTop..coreBottom).filter { present(it, column) }.sortedByDescending { lum[it * columns + column] }
            if (core.isEmpty()) continue
            val bright = core.take(max(1, (core.size * BACKGROUND_SHARE).roundToInt()))
            ownLum[column] = bright.map { lum[it * columns + column] }.average().toFloat()
        }
        val backgroundLum = FloatArray(columns) { column ->
            (max(0, column - beside)..min(columns - 1, column + beside)).map { ownLum[it] }.filter { !it.isNaN() }.maxOrNull() ?: Float.NaN
        }
        val inked = inkMask(backgroundLum)
        val ink = inked?.mask
        val body = ink?.let { bodyRows(it, bodyReach) }
        // The rows just above the baseline: the letters' x-height and the clear rows between their
        // ascenders, as tall as the x-height makes them but never more than half the box — the
        // detector's boxes are as tall as the letters, PaddleOCR-VL's can be much taller and off them.
        val letters = body?.let {
            val band = ((it.last - it.first + 1) * BAND_PER_BODY)
                .coerceIn(MIN_LETTERS_BAND * frame.height / step, LETTERS_BAND * frame.height / step).roundToInt()
            max(0, it.last - band)..it.last
        } ?: (rowOf(frame.height * (1f - BASELINE - LETTERS_BAND))..rowOf(frame.height * (1f - BASELINE)))
        // A character's highlight is its whole stretch's background, with a little either side, and a
        // column's is its own with as much either side: a column through a stem of pale printing is all
        // ink, and would read as a highlight of its colour.
        val highlights = Array(columns) { column ->
            background(letters, max(0, column - beside)..min(columns - 1, column + beside))?.let { highlighterInk(it, paper) }
        }
        val edges = when {
            reading.edges.size != text.length + 1 -> FloatArray(text.length + 1) { it / text.length.toFloat() }
            !reading.edgesMeasured && ink != null -> edgesFromGaps(text, ink, letters) ?: reading.edges
            else -> reading.edges
        }
        // Above the letters: past the top of the detector's box, which is drawn round them; past a
        // body's height over the letters' body for PaddleOCR-VL's, which may sit lower than they do.
        val lettersTop = rowOf(-TURN_ABOVE * frame.height).let { top -> if (bodyReach > 0f && body != null) min(top, body.first - body.count()) else top }
        val found = if (inked == null || body == null) emptyList() else underlines(inked, body, highlights, paper, neighbours, lettersTop)
        val underlined = BooleanArray(columns)
        val gap = max(1, (STROKE_GAP * frame.height / step).roundToInt())
        found.forEach { (stroke) -> for (column in max(0, stroke.first - gap)..min(columns - 1, stroke.last + gap)) underlined[column] = true }
        val marks = List(text.length) { index ->
            val first = columnOf(edges[index].coerceIn(0f, 1f) * frame.length)
            val last = max(first, columnOf(edges[index + 1].coerceIn(0f, 1f) * frame.length) - 1)
            val around = max(textStart, first - beside)..min(textEnd, last + beside)
            TextEmphasis(
                underline = underlined[(first + last) / 2],
                highlight = if (around.isEmpty()) null else background(letters, around)?.let { highlighterInk(it, paper) },
            )
        }
        return LineMarks(marks, cutShort = found.any { (_, run) -> run.first <= gap || run.last >= columns - 1 - gap })
    }

    /**
     * How far the rest of its row reaches past this line's ends, before and after it along the line:
     * the words of [neighbours] on the same row. Samples taken that much further ([of]) see the row
     * whole, and [BESIDE] past it.
     */
    fun rowBeyond(neighbours: List<PictureLine>): Pair<Float, Float> {
        val along = neighbours.map { LineFrame(it) }.filter { sameRow(it) }.flatMap { other -> other.corners.map { (x, y) -> frame.along(x, y) } }
        if (along.isEmpty()) return 0f to 0f
        return max(0f, -along.min()) to max(0f, along.max() - frame.length)
    }

    /**
     * Whether the letters are darker than what they are written on, as ink on paper. Most of a
     * line's samples are its ground whichever way round; the letters are a tail of them, below the
     * middle on paper and above it on a dark slide or a blackboard, where no marker is looked for.
     */
    private fun darkOnLight(): Boolean {
        val core = (coreTop..coreBottom).flatMap { row -> (textStart..textEnd).map { lum[row * columns + it] } }
            .filter { !it.isNaN() }.sorted()
        if (core.isEmpty()) return true
        val middle = core[core.size / 2]
        val darker = middle - core[(core.size * INK_PERCENTILE).toInt()]
        val lighter = core[min(core.size - 1, (core.size * (1f - INK_PERCENTILE)).toInt())] - middle
        return darker >= lighter
    }

    /** The brighter [BACKGROUND_SHARE] of the samples in [rowsIn] × [columnsIn], channel by channel. */
    private fun background(rowsIn: IntRange, columnsIn: IntRange): Int? {
        val samples = ArrayList<Int>()
        for (row in rowsIn) for (column in columnsIn) if (present(row, column)) samples += row * columns + column
        if (samples.isEmpty()) return null
        samples.sortByDescending { lum[it] }
        return medianColour(samples.take(max(1, (samples.size * BACKGROUND_SHARE).roundToInt())).map { rgb[it] })
    }

    /**
     * Which samples are ink: darker than their column's own background by [INK_SHARE] of the way to
     * the line's ink, so faint ruled and squared paper is not ink and a highlighter's colour is not
     * either; and which are at least [FAINT_SHARE] of the way, where a pen's line fades in a photo.
     * Null when the line has too little contrast to tell.
     */
    private fun inkMask(backgroundLum: FloatArray): Ink? {
        val inkLum = (coreTop..coreBottom).flatMap { row -> (textStart..textEnd).map { lum[row * columns + it] } }
            .filter { !it.isNaN() }.sorted().let { if (it.isEmpty()) return null else it[(it.size * INK_PERCENTILE).toInt()] }
        val ink = BooleanArray(rows * columns)
        val faint = BooleanArray(rows * columns)
        var any = false
        for (row in 0 until rows) for (column in 0 until columns) {
            val index = row * columns + column
            val paperLum = backgroundLum[column]
            if (lum[index].isNaN() || paperLum.isNaN() || paperLum - inkLum < MIN_CONTRAST) continue
            ink[index] = lum[index] < paperLum - INK_SHARE * (paperLum - inkLum)
            faint[index] = lum[index] < paperLum - FAINT_SHARE * (paperLum - inkLum)
            any = any || ink[index]
        }
        return if (any) Ink(ink, faint, backgroundLum) else null
    }

    /** The samples that are ink, those at least faintly inked, and each column's paper (see [inkMask]). */
    private class Ink(val mask: BooleanArray, val faint: BooleanArray, val background: FloatArray) {
        /** How much darker than its column's paper the sample at [row], [column] is. */
        fun depth(lum: FloatArray, columns: Int, row: Int, column: Int): Float = background[column] - lum[row * columns + column]
    }

    /**
     * Character edges for a reading that came without its own (EM9, PaddleOCR-VL's): the text laid
     * over its ink, its word spaces on gaps between inked columns ([matchSpaces]), and each word's
     * characters spread between them as wide as such characters usually are ([typicalWidths]). A
     * `\(…\)` formula is one word. Null when there is no ink; spread over the whole ink when there
     * are fewer gaps than spaces.
     */
    private fun edgesFromGaps(text: String, ink: BooleanArray, letters: IntRange): FloatArray? {
        val inked = BooleanArray(columns) { column -> letters.any { ink[it * columns + column] } }
        val first = (textStart..textEnd).firstOrNull { inked[it] } ?: return null
        val last = (textStart..textEnd).last { inked[it] }
        val gaps = ArrayList<IntRange>()
        var at = first
        while (at <= last) {
            if (inked[at]) {
                at++
                continue
            }
            val from = at
            while (at <= last && !inked[at]) at++
            gaps += from until at
        }
        val spaces = ArrayList<IntRange>()
        var index = 0
        while (index < text.length) {
            when {
                text.startsWith("\\(", index) -> index = text.indexOf("\\)", index + 2).let { if (it < 0) text.length else it + 2 }
                text[index].isWhitespace() -> {
                    val from = index
                    while (index < text.length && text[index].isWhitespace()) index++
                    spaces += from until index
                }
                else -> index++
            }
        }
        // How far along the text each character boundary is, as the characters' usual widths add up.
        val widths = typicalWidths(text)
        val reach = FloatArray(text.length + 1).also { for (i in text.indices) it[i + 1] = it[i] + widths[i] }
        // Text index → column, at the anchors: the ink's ends, and every space on its gap.
        val anchors = ArrayList<Pair<Int, Float>>()
        anchors += 0 to first.toFloat()
        if (spaces.isNotEmpty() && gaps.size >= spaces.size) {
            val expected = spaces.map { first + (last + 1 - first) * (reach[it.first] + reach[it.last + 1]) / 2f / reach[text.length] }
            spaces.zip(matchSpaces(expected, gaps)).forEach { (space, gap) ->
                anchors += space.first to gap.first.toFloat()
                anchors += space.last + 1 to (gap.last + 1).toFloat()
            }
        }
        anchors += text.length to (last + 1).toFloat()
        val edges = FloatArray(text.length + 1)
        anchors.zipWithNext().forEach { (from, to) ->
            for (character in from.first..to.first) {
                val span = reach[to.first] - reach[from.first]
                val share = if (span <= 0f) 0f else (reach[character] - reach[from.first]) / span
                val column = from.second + (to.second - from.second) * share
                edges[character] = ((uFrom + column * step) / frame.length).coerceIn(0f, 1f)
            }
        }
        return edges
    }

    /**
     * Which of [gaps] each space lies on, in order, the spaces [expected] at those columns: the choice
     * that keeps every space nearest where it is expected, a wide gap worth [GAP_WIDTH_WORTH] of its
     * width in distance. Word spaces are the wide gaps, but a bullet PaddleOCR-VL left out (or wrote
     * where the page has none) has a gap as wide, and the widest gaps alone would shift every word
     * after it; and the gaps between capitals can be nearly as wide as a word space.
     */
    private fun matchSpaces(expected: List<Float>, gaps: List<IntRange>): List<IntRange> {
        val k = expected.size
        val m = gaps.size
        fun cost(space: Int, gap: Int): Float {
            val centre = (gaps[gap].first + gaps[gap].last + 1) / 2f
            return abs(centre - expected[space]) - GAP_WIDTH_WORTH * (gaps[gap].last - gaps[gap].first + 1)
        }
        // best[j][i]: the least cost of the first j + 1 spaces with space j on gap i.
        val best = Array(k) { FloatArray(m) { Float.POSITIVE_INFINITY } }
        val from = Array(k) { IntArray(m) { -1 } }
        for (i in 0 until m) best[0][i] = cost(0, i)
        for (j in 1 until k) {
            var running = Float.POSITIVE_INFINITY
            var runningAt = -1
            for (i in 0 until m) {
                if (i > 0 && best[j - 1][i - 1] < running) {
                    running = best[j - 1][i - 1]
                    runningAt = i - 1
                }
                if (runningAt >= 0) {
                    best[j][i] = running + cost(j, i)
                    from[j][i] = runningAt
                }
            }
        }
        var at = (0 until m).minBy { best[k - 1][it] }
        val chosen = IntArray(k)
        for (j in k - 1 downTo 0) {
            chosen[j] = at
            at = from[j][at]
        }
        return chosen.map { gaps[it] }
    }

    /**
     * The letters' body (EM8): the rows around the busiest one that stay busy, from the letters' tops
     * (or x-height) down to their baseline. Long runs are left out, so an underline inside the box is
     * not taken for the body; a faint underline broken into short runs is a busy row too, but below
     * a quieter one. Found from the ink rather than the box, which PaddleOCR-VL draws off the letters
     * — above them, or below — so for those it may [reach] past the box (a share of its height),
     * though the busiest row is in it. Null when the line has no ink.
     *
     * Capitals' busiest rows are their tops and feet, with only stems and diagonals between, too
     * sparse to be busy: the body found that way can stop well short of the baseline, and capitals
     * with flat feet side by side (DejaVu Sans's `IZZ` in "PIZZA!") then make a stroke under it. Every
     * capital has its own piece of ink in each of those rows, so the body runs on down through rows
     * holding [BODY_PIECES] as many pieces as its own rows do. Below the baseline only the descenders
     * have one, and an underline is a single piece whatever crosses it.
     */
    private fun bodyRows(ink: BooleanArray, reach: Float): IntRange? {
        val longRun = max(2, (frame.height / step).roundToInt())
        val counts = IntArray(rows)
        val pieces = IntArray(rows)
        val reachTop = rowOf(-reach * frame.height)
        val reachBottom = rowOf(frame.height + reach * frame.height)
        for (row in reachTop..reachBottom) {
            var run = 0
            for (column in textStart..textEnd + 1) {
                if (column <= textEnd && ink[row * columns + column]) run++
                else {
                    if (run in 1 until longRun) counts[row] += run
                    if (run > 0) pieces[row]++
                    run = 0
                }
            }
        }
        val most = counts.maxOrNull() ?: 0
        if (most == 0) return null
        val peak = (coreTop..coreBottom).maxBy { counts[it] }
        var top = peak
        while (top > reachTop && counts[top - 1] >= most * BODY_SHARE) top--
        var bottom = peak
        while (bottom < reachBottom && counts[bottom + 1] >= most * BODY_SHARE) bottom++
        val usual = (top..bottom).map { pieces[it] }.sorted()[(bottom - top) / 2]
        while (bottom < reachBottom && pieces[bottom + 1] > 0 && pieces[bottom + 1] >= usual * BODY_PIECES) bottom++
        return top..bottom
    }

    /**
     * Which columns an underline runs under (EM4). An underline is a long, thin stroke below the
     * letters' body, that keeps to the text — a ruled line or a formula's rule runs far past it —
     * and has no stroke like it above the text, which would make the two a box's sides.
     */
    private fun underlines(
        inked: Ink,
        body: IntRange,
        highlights: Array<Int?>,
        paper: Int,
        neighbours: List<PictureLine>,
        lettersTop: Int,
    ): List<Underline> {
        val h = frame.height
        val ink = inked.mask
        val others = neighbours.map { LineFrame(it) }
        val bodyTop = body.first
        val bodyBottom = body.last
        // Thin next to the text, and next to its letters' x-height: PaddleOCR-VL's boxes can be much
        // taller than the letters, and the next line's x-height band, blurred solid, as long as a line.
        val thickest = max(2, min((MAX_STROKE_THICKNESS * h / step).roundToInt(), (MAX_BODY_THICKNESS * body.count()).roundToInt()))
        val below = strokes(inked, bodyBottom + 1, rowOf(h + UNDERLINE_REACH * h), thickest)
        val above = strokes(inked, rowOf(-UNDERLINE_REACH * h), bodyTop - 1, thickest)
        val near = BooleanArray(columns)
        val reach = (ALLOWED_OVERHANG * h / step).roundToInt()
        val covered = ArrayList<IntRange>()
        covered += textStart..textEnd
        others.filter { other -> sameRow(other) }.forEach { other ->
            val us = other.corners.map { (x, y) -> frame.along(x, y) }
            covered += columnOf(us.min())..columnOf(us.max())
        }
        covered.forEach { range -> for (column in max(0, range.first - reach)..min(columns - 1, range.last + reach)) near[column] = true }
        return below.mapNotNull { stroke ->
            val run = runOn(stroke, inked)
            val overhang = run.count { !near[it] }
            val boxed = above.any { top -> frames(top, stroke, ink) }
            val theirs = stroke.path.count { (column, row) ->
                val (x, y) = frame.point(uFrom + (column + 0.5f) * step, vFrom + (row + 0.5f) * step)
                others.any { it.holdsText(x, y) }
            }
            val underline = overhang * step <= MAX_OVERHANG * h && !boxed && !underFill(stroke, highlights) && !bordersFill(stroke, paper) &&
                theirs < stroke.path.size * NEIGHBOUR_SHARE && !onLetters(stroke, ink) && !crossed(stroke, ink) &&
                !closed(stroke, ink, lettersTop)
            if (underline) Underline(stroke, run) else null
        }
    }

    /** An underline: its [stroke], and the columns it runs along on, faintly ([runOn]). */
    private data class Underline(val stroke: Stroke, val run: IntRange)

    /**
     * The columns [stroke] runs along, on past its ends as long as the paper along its line stays at
     * least faintly inked, clear for at most [STROKE_GAP] at a time, and about as dark as the stroke
     * ([RUN_ON_DEPTH] of its depth below the paper): a ruled line in a photo goes in and out of the
     * ink, and only its inked stretches are strokes, where an underline ends with its ink — also when
     * it is drawn along a printed rule much fainter than the pen. The line is followed on from each
     * end as it slopes there, a sample up or down at a time.
     */
    private fun runOn(stroke: Stroke, inked: Ink): IntRange {
        val gap = max(1, (STROKE_GAP * frame.height / step).roundToInt())
        val span = max(2, (frame.height / step).roundToInt())
        fun deepest(column: Int, around: Int) = (around - 1..around + 1).filter { it in 0 until rows && !lum[it * columns + column].isNaN() }
            .maxOfOrNull { inked.depth(lum, columns, it, column) } ?: 0f
        val depths = stroke.path.map { (column, row) -> deepest(column, row.roundToInt()) }.sorted()
        val strokeDepth = depths[depths.size / 2]
        fun follow(direction: Int): Int {
            val towards = if (direction > 0) stroke.path else stroke.path.asReversed()
            val end = towards.last()
            val back = towards.lastOrNull { abs(it.first - end.first) >= span } ?: towards.first()
            val slope = if (back.first == end.first) 0f
                else ((end.second - back.second) / (end.first - back.first)).coerceIn(-MAX_RUN_SLOPE, MAX_RUN_SLOPE)
            var fromColumn = end.first
            var fromRow = end.second
            var last = end.first
            var clear = 0
            var column = end.first + direction
            val along = ArrayList<Float>()
            while (column in 0 until columns && clear <= gap) {
                val expected = (fromRow + slope * (column - fromColumn)).roundToInt()
                val row = listOf(expected, expected - 1, expected + 1).firstOrNull { it in 0 until rows && inked.faint[it * columns + column] }
                if (row != null) {
                    last = column
                    clear = 0
                    fromColumn = column
                    fromRow = row.toFloat()
                    along += deepest(column, row)
                } else {
                    clear++
                }
                column += direction
            }
            if (along.isEmpty() || along.sorted()[along.size / 2] < RUN_ON_DEPTH * strokeDepth) return end.first
            return last
        }
        return follow(-1)..follow(1)
    }

    /**
     * Whether ink leaves [stroke] at both of its ends — up past the letters, to [lettersTop], as the
     * sides of a box drawn round the words do, or [TURN_DOWN] down, as those of a box drawn under them
     * do. An underline's ends are free: a letter may stand on one, or an arrow meet it.
     */
    private fun closed(stroke: Stroke, ink: BooleanArray, lettersTop: Int): Boolean {
        val reach = max(1, (SIDE_REACH * frame.height / step).roundToInt())
        val down = TURN_DOWN * frame.height / step
        fun turns(end: Pair<Int, Float>): Boolean {
            val row = end.second.roundToInt().coerceIn(0, rows - 1)
            return (end.first - reach..end.first + reach).any { column ->
                column in 0 until columns && (walk(column, row, -1, ink) <= lettersTop || walk(column, row, 1, ink) - row >= down)
            }
        }
        return turns(stroke.path.first()) && turns(stroke.path.last())
    }

    /**
     * The last row a line of ink down the paper reaches from [row] in [column], going [direction] (up
     * −1, down 1): leaning a sample sideways a row at most, as a ruler's line drawn by hand does in a
     * photo, and bridging [RULE_GAP] where it fades.
     */
    private fun walk(column: Int, row: Int, direction: Int, ink: BooleanArray): Int {
        val gap = max(1, (RULE_GAP * frame.height / step).roundToInt())
        var at = column
        var last = row
        var clear = 0
        var next = row + direction
        while (next in 0 until rows && clear <= gap) {
            val lean = listOf(at, at - 1, at + 1).firstOrNull { it in 0 until columns && ink[next * columns + it] }
            if (lean != null) {
                at = lean
                last = next
                clear = 0
            } else {
                clear++
            }
            next += direction
        }
        return last
    }

    /**
     * Whether rules cross or meet [stroke] — a table's grid: down two of its columns at least
     * [RULE_APART] apart the ink runs on [RULE_LENGTH] heights, up into the row above, down into the
     * one below or through it, further than a letter standing on an underline or hanging through it
     * reaches ([walk]). One such column is not enough: a label's underline can meet the arrow
     * pointing at it.
     */
    private fun crossed(stroke: Stroke, ink: BooleanArray): Boolean {
        val length = RULE_LENGTH * frame.height / step
        val bars = stroke.path.filter { (column, row) ->
            val middle = row.roundToInt().coerceIn(0, rows - 1)
            walk(column, middle, 1, ink) - walk(column, middle, -1, ink) + 1 >= length
        }.map { it.first }
        val apart = max(1, (RULE_APART * frame.height / step).roundToInt())
        return bars.zipWithNext().count { (a, b) -> b - a > apart } >= 1
    }

    /**
     * Whether [stroke] is the tops of letters rather than a line: right under it, past its own ink, the
     * paper is inked in many of its columns — stems and bowls going down — where under an underline
     * it is clear, or a second underline. Unlike [LineFrame.holdsText] it needs no box around the letters.
     */
    private fun onLetters(stroke: Stroke, ink: BooleanArray): Boolean {
        val depth = max(2, (LETTERS_DEPTH * frame.height / step).roundToInt())
        val longRun = max(2, (frame.height / step).roundToInt())
        fun runAt(row: Int, column: Int): Int {
            var from = column
            while (from > 0 && ink[row * columns + from - 1]) from--
            var to = column
            while (to < columns - 1 && ink[row * columns + to + 1]) to++
            return to - from + 1
        }
        val inked = stroke.path.count { (column, row) ->
            var below = row.roundToInt()
            while (below < rows && ink[below * columns + column]) below++
            // Ink running on along the row is a second stroke — a double underline — not a letter.
            (below + 1..below + depth).any { it < rows && ink[it * columns + column] && runAt(it, column) < longRun }
        }
        return inked >= stroke.path.size * LETTERS_SHARE
    }

    /**
     * Whether [top] and [bottom] are a box's top and bottom: they lie over each other and are joined at
     * both ends by a side, a column inked most of the way from one to the other. Two lines underlined
     * one under the other share their left margin, but have no sides.
     */
    private fun frames(top: Stroke, bottom: Stroke, ink: BooleanArray): Boolean {
        val shared = min(top.last, bottom.last) - max(top.first, bottom.first) + 1
        if (shared < (bottom.last - bottom.first + 1) * BOX_SHARE) return false
        val from = top.path.map { it.second }.average().roundToInt()
        val to = bottom.path.map { it.second }.average().roundToInt()
        if (to - from < 2) return false
        val reach = max(1, (SIDE_REACH * frame.height / step).roundToInt())
        fun side(columnsNear: IntRange) = columnsNear.any { column ->
            column in 0 until columns && (from..to).count { ink[it * columns + column] } >= (to - from + 1) * SIDE_SHARE
        }
        return side(min(top.first, bottom.first) - reach..max(top.first, bottom.first) + reach) &&
            side(min(top.last, bottom.last) - reach..max(top.last, bottom.last) + reach)
    }

    /**
     * Whether [stroke] is the bottom of a filled label rather than a line drawn under its words: the
     * words over it are highlighted, and the highlight starts and ends where the stroke does. A small
     * label leaves too little of its fill between its words and its border for [bordersFill].
     */
    private fun underFill(stroke: Stroke, highlights: Array<Int?>): Boolean {
        if ((stroke.first..stroke.last).count { highlights[it] != null } < (stroke.last - stroke.first + 1) * FILL_SHARE) return false
        val reach = (frame.height / step).roundToInt()
        fun filled(column: Int) = column in 0 until columns && highlights[column] != null
        var start = stroke.first
        while (filled(start - 1)) start--
        var end = stroke.last
        while (filled(end + 1)) end++
        return stroke.first - start <= reach && end - stroke.last <= reach
    }

    /**
     * Whether [stroke] is the edge of a coloured fill rather than a line drawn under words: all along
     * it, the paper just above it, or just below it, is coloured — by a highlighter, or a label's
     * fill too dim for one — along most of it ([BORDER_SHARE]: a box's border runs on past its fill
     * at the corners). A filled label's border is one, under the label's own words or over the next
     * label's.
     */
    private fun bordersFill(stroke: Stroke, paper: Int): Boolean {
        val depth = max(2, (FILL_DEPTH * frame.height / step).roundToInt())
        fun filled(side: Int) = stroke.path.count { (column, row) ->
            val centre = row.roundToInt()
            val band = (1..depth).map { centre + side * (FILL_GAP + it) }.filter { it in 0 until rows && present(it, column) }
            val bright = band.sortedByDescending { lum[it * columns + column] }.take(max(1, band.size / 2))
            bright.isNotEmpty() && medianColour(bright.map { rgb[it * columns + column] })?.let { coloured(it, paper) } == true
        } >= stroke.path.size * BORDER_SHARE
        return filled(-1) || filled(1)
    }

    /** Whether [other]'s letters share this line's rows: a word of the same row the detector cut apart. */
    private fun sameRow(other: LineFrame): Boolean {
        val (cx, cy) = other.centre
        val v = frame.across(cx, cy)
        return v in 0f..frame.height && abs(other.height - frame.height) <= frame.height * SAME_ROW_HEIGHT
    }

    /**
     * The long, thin strokes between rows [from] and [to]: runs of ink at least [MIN_STROKE] heights
     * long, gaps of a skipping pen bridged — longer ones ([FADE_GAP]) where the line only fades —
     * with every row looked at one sample above and below so a hand-drawn line's slope does not
     * break it up. Runs in neighbouring rows that overlap are one
     * stroke. A line is inked almost all along ([MIN_COVERAGE]) and thin: down each of its columns,
     * the ink it is part of — followed past [from] and [to] — is at most [thickest] rows. The tops of
     * the next line's letters, side by side, are neither: gaps between them, and each one's ink runs
     * on down into its letter.
     */
    private fun strokes(inked: Ink, from: Int, to: Int, thickest: Int): List<Stroke> {
        if (to < from) return emptyList()
        val ink = inked.mask
        val h = frame.height
        val gap = max(1, (STROKE_GAP * h / step).roundToInt())
        val fade = max(gap, (FADE_GAP * h / step).roundToInt())
        val length = max(3, (MIN_STROKE * h / step).roundToInt())
        val runs = ArrayList<Triple<Int, Int, Int>>()
        for (row in from..to) {
            var start = -1
            var last = -1
            var clear = 0
            var faintAll = true
            val band = max(from, row - 1)..min(to, row + 1)
            for (column in 0..columns) {
                if (column < columns && band.any { ink[it * columns + column] }) {
                    if (start < 0 || clear > (if (faintAll) fade else gap)) {
                        if (start >= 0 && last - start + 1 >= length) runs += Triple(row, start, last)
                        start = column
                    }
                    last = column
                    clear = 0
                    faintAll = true
                } else if (column < columns) {
                    clear++
                    if (band.none { inked.faint[it * columns + column] }) faintAll = false
                } else if (start >= 0 && last - start + 1 >= length) {
                    runs += Triple(row, start, last)
                }
            }
        }
        val group = IntArray(runs.size) { it }
        fun root(i: Int): Int {
            var at = i
            while (group[at] != at) at = group[at]
            return at
        }
        runs.indices.forEach { i ->
            runs.indices.filter { j -> j > i && runs[j].first - runs[i].first == 1 }.forEach { j ->
                val shared = min(runs[i].third, runs[j].third) - max(runs[i].second, runs[j].second) + 1
                if (shared * 2 >= min(runs[i].third - runs[i].second, runs[j].third - runs[j].second) + 1) group[root(j)] = root(i)
            }
        }
        return runs.indices.groupBy(::root).values.mapNotNull { members ->
            val top = members.minOf { runs[it].first }
            val bottom = members.maxOf { runs[it].first }
            val first = members.minOf { runs[it].second }
            val last = members.maxOf { runs[it].third }
            val band = max(from, top - 1)..min(to, bottom + 1)
            val inked = (first..last).filter { column -> band.any { ink[it * columns + column] } }
            if (inked.size < (last - first + 1) * MIN_COVERAGE) return@mapNotNull null
            val path = inked.map { column -> column to band.filter { ink[it * columns + column] }.average().toFloat() }
            if (!smooth(path)) return@mapNotNull null
            val thickness = inked.map { column ->
                // The longest stretch of ink down this column that touches the stroke's rows.
                band.filter { ink[it * columns + column] }.maxOf { row ->
                    var up = row
                    while (up > 0 && ink[(up - 1) * columns + column]) up--
                    var down = row
                    while (down < rows - 1 && ink[(down + 1) * columns + column]) down++
                    down - up + 1
                }
            }.sorted()
            if (thickness[thickness.size / 2] > thickest) null else Stroke(first, last, path)
        }
    }

    /**
     * Whether the middle of a stroke's ink, column by column, follows one smooth path: a straight or
     * gently bowed line, as a ruler or a hand draws one, within [MAX_WOBBLE] of the text's height
     * for most of its length (letters crossing it are the rest). Letter tops side by side step up
     * and down between ascenders and the rest.
     */
    private fun smooth(path: List<Pair<Int, Float>>): Boolean {
        if (path.size < 3) return false
        val tolerance = MAX_WOBBLE * frame.height / step + 1f
        var kept = path
        repeat(2) {
            val fit = quadraticFit(kept) ?: return false
            val residuals = path.map { (x, y) -> abs(y - fit(x.toFloat())) }
            val cut = residuals.sorted()[(residuals.size * SMOOTH_SHARE).toInt().coerceAtMost(residuals.size - 1)]
            if (it == 1) return cut <= tolerance
            kept = path.filterIndexed { index, _ -> residuals[index] <= cut }
        }
        return false
    }

    companion object {
        /**
         * [line]'s samples, cut from the picture through [pixels]: about [CORE_ROWS] rows across its
         * text, never finer than a pixel, bilinear between pixels; [before] and [after] reach further
         * along it than [BESIDE]. Null when nothing could be cut.
         */
        fun of(line: PictureLine, pixels: (PixelBox) -> PixelPatch?, before: Float = 0f, after: Float = 0f): LineSamples? {
            val frame = LineFrame(line)
            if (frame.length < 2f || frame.height < 2f) return null
            val h = frame.height
            var step = max(1f, h / CORE_ROWS)
            val uFrom = -BESIDE * h - before
            val uTo = frame.length + BESIDE * h + after
            val vFrom = -ABOVE * h
            val vTo = h + BELOW * h
            if ((uTo - uFrom) / step > MAX_COLUMNS) step = (uTo - uFrom) / MAX_COLUMNS
            val columns = ceil((uTo - uFrom) / step).toInt()
            val rows = ceil((vTo - vFrom) / step).toInt()
            val corners = listOf(frame.point(uFrom, vFrom), frame.point(uTo, vFrom), frame.point(uTo, vTo), frame.point(uFrom, vTo))
            val reach = PixelBox(corners.minOf { it.first } - 1f, corners.minOf { it.second } - 1f,
                corners.maxOf { it.first } + 1f, corners.maxOf { it.second } + 1f)
            val patch = pixels(reach) ?: return null
            if (patch.width < 1 || patch.height < 1) return null
            val rgb = IntArray(rows * columns)
            val lum = FloatArray(rows * columns)
            for (row in 0 until rows) for (column in 0 until columns) {
                val (x, y) = frame.point(uFrom + (column + 0.5f) * step, vFrom + (row + 0.5f) * step)
                val colour = patch.sample(x, y)
                rgb[row * columns + column] = colour
                lum[row * columns + column] = if (colour < 0) Float.NaN else luminance(colour)
            }
            return LineSamples(frame, step, columns, rows, rgb, lum, reach, uFrom)
        }
    }
}

/** A stroke across [first]..[last] of a line's columns, and the middle of its ink in each inked column. */
internal class Stroke(val first: Int, val last: Int, val path: List<Pair<Int, Float>>)

/**
 * A line's own frame: [along] its reading direction from the start of its top edge, and [across]
 * from its top edge towards its bottom, both in pixels.
 */
internal class LineFrame(line: PictureLine) {
    val corners: List<Pair<Float, Float>> = line.quad.readingCorners.map { it.x to it.y }
    private val originX = corners[0].first
    private val originY = corners[0].second
    private val alongX: Float
    private val alongY: Float
    private val acrossX: Float
    private val acrossY: Float
    val length: Float
    val height: Float

    init {
        val (x0, y0) = corners[0]
        val (x1, y1) = corners[1]
        val (x2, y2) = corners[2]
        val (x3, y3) = corners[3]
        val ax = ((x1 - x0) + (x2 - x3)) / 2f
        val ay = ((y1 - y0) + (y2 - y3)) / 2f
        val cx = ((x3 - x0) + (x2 - x1)) / 2f
        val cy = ((y3 - y0) + (y2 - y1)) / 2f
        length = sqrt(ax * ax + ay * ay)
        height = sqrt(cx * cx + cy * cy)
        alongX = if (length > 0f) ax / length else 1f
        alongY = if (length > 0f) ay / length else 0f
        acrossX = if (height > 0f) cx / height else 0f
        acrossY = if (height > 0f) cy / height else 1f
    }

    val centre: Pair<Float, Float> get() = point(length / 2f, height / 2f)

    fun point(u: Float, v: Float): Pair<Float, Float> =
        (originX + alongX * u + acrossX * v) to (originY + alongY * u + acrossY * v)

    fun along(x: Float, y: Float): Float = (x - originX) * alongX + (y - originY) * alongY
    fun across(x: Float, y: Float): Float = (x - originX) * acrossX + (y - originY) * acrossY

    /** Whether (x, y) is in this line's box below the margin the detector leaves over its letters. */
    fun holdsText(x: Float, y: Float): Boolean =
        along(x, y) in 0f..length && across(x, y) in height * NEIGHBOUR_MARGIN..height
}

/** The picture's colour at (x, y), bilinear between pixel centres; -1 off the patch. */
private fun PixelPatch.sample(x: Float, y: Float): Int {
    val fx = x - 0.5f - left
    val fy = y - 0.5f - top
    if (fx < -0.5f || fy < -0.5f || fx > width - 0.5f || fy > height - 0.5f) return -1
    val x0 = floor(fx).toInt().coerceIn(0, width - 1)
    val y0 = floor(fy).toInt().coerceIn(0, height - 1)
    val x1 = (x0 + 1).coerceAtMost(width - 1)
    val y1 = (y0 + 1).coerceAtMost(height - 1)
    val tx = (fx - x0).coerceIn(0f, 1f)
    val ty = (fy - y0).coerceIn(0f, 1f)
    fun channel(shift: Int): Int {
        fun at(px: Int, py: Int) = (argb[py * width + px] ushr shift) and 0xFF
        val top = at(x0, y0) * (1 - tx) + at(x1, y0) * tx
        val bottom = at(x0, y1) * (1 - tx) + at(x1, y1) * tx
        return (top * (1 - ty) + bottom * ty).roundToInt().coerceIn(0, 255)
    }
    return (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}

/** The least-squares parabola through [points], or null when they cannot fix one. */
private fun quadraticFit(points: List<Pair<Int, Float>>): ((Float) -> Float)? {
    if (points.size < 3) return null
    val mean = points.sumOf { it.first.toDouble() } / points.size
    var s0 = 0.0; var s1 = 0.0; var s2 = 0.0; var s3 = 0.0; var s4 = 0.0
    var t0 = 0.0; var t1 = 0.0; var t2 = 0.0
    points.forEach { (column, y) ->
        val x = column - mean
        s0 += 1.0; s1 += x; s2 += x * x; s3 += x * x * x; s4 += x * x * x * x
        t0 += y; t1 += x * y; t2 += x * x * y
    }
    // Cramer's rule on the normal equations [s0 s1 s2; s1 s2 s3; s2 s3 s4] · (c, b, a) = (t0, t1, t2).
    fun det(a: Double, b: Double, c: Double, d: Double, e: Double, f: Double, g: Double, h: Double, i: Double) =
        a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
    val d = det(s0, s1, s2, s1, s2, s3, s2, s3, s4)
    if (abs(d) < 1e-9) {
        val average = t0 / s0
        return { _ -> average.toFloat() }
    }
    val c = det(t0, s1, s2, t1, s2, s3, t2, s3, s4) / d
    val b = det(s0, t0, s2, s1, t1, s3, s2, t2, s4) / d
    val a = det(s0, s1, t0, s1, s2, t1, s2, s3, t2) / d
    return { column -> (a * (column - mean) * (column - mean) + b * (column - mean) + c).toFloat() }
}

private fun luminance(rgb: Int): Float =
    0.299f * ((rgb shr 16) and 0xFF) + 0.587f * ((rgb shr 8) and 0xFF) + 0.114f * (rgb and 0xFF)

/** The channel-by-channel median of [colours] (RGB), or null for none. */
internal fun medianColour(colours: List<Int>): Int? {
    if (colours.isEmpty()) return null
    fun channel(shift: Int) = colours.map { (it shr shift) and 0xFF }.sorted()[colours.size / 2]
    return (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}

/** Whether [colour] is clearly coloured next to [paper], however bright: a fill, if not a highlighter's. */
private fun coloured(colour: Int, paper: Int): Boolean {
    val (high, low) = balanced(colour, paper).let { it.max() to it.min() }
    return high > 0f && (high - low) / high >= MIN_FILL_SATURATION
}

/** Whether [colour] could be paper on a page whose paper is mostly [page]: lit differently, not printed or marked. */
private fun paperLike(colour: Int, page: Int): Boolean {
    val (high, low) = balanced(colour, page).let { it.max() to it.min() }
    return high > 0f && (high - low) / high < MAX_PAPER_SATURATION
}

/** [colour] as if [paper] were white: each channel over the paper's. */
private fun balanced(colour: Int, paper: Int): FloatArray = intArrayOf(16, 8, 0).let { shifts ->
    FloatArray(3) { ((colour shr shifts[it]) and 0xFF) / ((paper shr shifts[it]) and 0xFF).coerceAtLeast(1).toFloat() }
}

/**
 * The highlighter ink [colour] (RGB) was laid with, or null when it is paper (EM5). The colour is
 * first seen as if [paper] were white — a photo's colour cast taken out — and is a marker's when it
 * is still bright and clearly coloured: a fluorescent ink as bright as the paper, or a pastel one a
 * little darker, which may be fainter in colour — paper darkened by a shadow is grey, while paper
 * as bright, faintly tinted, is only lit by another light. Its hue names the ink.
 */
internal fun highlighterInk(colour: Int, paper: Int): Int? {
    val (r, g, b) = balanced(colour, paper)
    val high = maxOf(r, g, b)
    val low = minOf(r, g, b)
    if (high < MIN_HIGHLIGHT_VALUE) return null
    if ((high - low) / high < if (high >= PASTEL_VALUE) MIN_HIGHLIGHT_SATURATION else MIN_PASTEL_SATURATION) return null
    val hue = when (high) {
        r -> 60f * ((g - b) / (high - low))
        g -> 60f * ((b - r) / (high - low)) + 120f
        else -> 60f * ((r - g) / (high - low)) + 240f
    }.let { if (it < 0f) it + 360f else it }
    return when {
        hue < 15f -> PictureHighlights.PINK
        hue < 42f -> PictureHighlights.ORANGE
        hue < 75f -> PictureHighlights.YELLOW
        hue < 165f -> PictureHighlights.GREEN
        hue < 245f -> PictureHighlights.BLUE
        hue < 300f -> PictureHighlights.PURPLE
        else -> PictureHighlights.PINK
    }
}

/**
 * How wide each character of [text] usually is, in ems of a proportional face: narrow strokes and
 * punctuation, wide m and w, capitals wider than small letters, a space a quarter or so. A `\(…\)`
 * formula is as wide as what it shows — its commands and braces are not drawn — spread over its
 * characters. Hands and faces differ, but word by word the shares hold well enough to lay a reading
 * without character edges over its ink.
 */
internal fun typicalWidths(text: String): FloatArray {
    fun width(c: Char): Float = when {
        c.isWhitespace() -> 0.28f
        c in "ijlI|!.,:;'`" -> 0.25f
        c in "ftr()[]-\"/" -> 0.33f
        c == 'm' || c == 'w' -> 0.8f
        c == 'M' || c == 'W' -> 0.9f
        c.isUpperCase() -> 0.68f
        else -> 0.53f
    }
    val widths = FloatArray(text.length) { width(text[it]) }
    var at = 0
    while (at < text.length) {
        if (!text.startsWith("\\(", at)) {
            at++
            continue
        }
        val end = text.indexOf("\\)", at + 2).let { if (it < 0) text.length else it + 2 }
        val shown = text.substring(at, end).removePrefix("\\(").removeSuffix("\\)").replace(LATEX_COMMAND, "").filterNot { it in "{}^_" }
        val total = shown.sumOf { width(it).toDouble() }.toFloat().coerceAtLeast(width('x'))
        for (index in at until end) widths[index] = total / (end - at)
        at = end
    }
    return widths
}

private val LATEX_COMMAND = Regex("\\\\[A-Za-z]+")

/**
 * [text] as words, cut where the emphasis changes (EM6): each word — a run of non-spaces, or a
 * `\(…\)` formula whole — is emphasised as most of its characters are, and neighbouring words
 * emphasised alike share one piece with the space between them. Without [emphasis] (or with one
 * of another length) the text is one plain piece.
 */
internal fun emphasisedWords(text: String, emphasis: List<TextEmphasis>?): List<TextPiece.Words> {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return emptyList()
    if (emphasis == null || emphasis.size != text.length) return listOf(TextPiece.Words(trimmed))
    val words = ArrayList<Pair<IntRange, TextEmphasis>>()
    var at = 0
    while (at < text.length) {
        if (text[at].isWhitespace()) {
            at++
            continue
        }
        val end = if (text.startsWith("\\(", at)) text.indexOf("\\)", at + 2).let { if (it < 0) text.length else it + 2 }
            else (at until text.length).firstOrNull { text[it].isWhitespace() || text.startsWith("\\(", it) } ?: text.length
        val marks = emphasis.subList(at, end)
        val underline = marks.count { it.underline } * 2 >= marks.size
        val inks = marks.mapNotNull { it.highlight }
        val ink = inks.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key?.takeIf { inks.size * 2 >= marks.size }
        words += (at until end) to TextEmphasis(underline, ink)
        at = end
    }
    val pieces = ArrayList<TextPiece.Words>()
    var start = 0
    words.indices.forEach { index ->
        val last = index == words.lastIndex || words[index + 1].second != words[index].second
        if (last) {
            pieces += TextPiece.Words(text.substring(words[start].first.first, words[index].first.last + 1), words[index].second)
            start = index + 1
        }
    }
    return pieces
}

/** Rows of the text's own height above and below it, and heights beside it, the samples take in. */
private const val ABOVE = 1.0f
private const val BELOW = 1.2f
private const val BESIDE = 2.5f
private const val CORE_ROWS = 24f
private const val MAX_COLUMNS = 6000f

/**
 * How far above and below the text an underline, or a box's top, is looked for. The samples reach
 * further, so a stroke at the edge of this reach can still be seen to run on down into a letter.
 */
private const val UNDERLINE_REACH = 0.55f

/** The paper around a line: from [RING_NEAR] to [RING_FAR] of its height off it, and its nearest lines'. */
private const val RING_NEAR = 0.2f
private const val RING_FAR = 0.55f
private const val MIN_RING_SAMPLES = 8
private const val PAPER_NEIGHBOURS = 8

/** Surroundings this coloured next to the page's paper are no line's paper: a slide, a highlighted block. */
private const val MAX_PAPER_SATURATION = 0.2f

/** The brightest share of a column's samples across the text: its background, between the letters. */
private const val BACKGROUND_SHARE = 0.4f

/** Ink is darker than its column's background by [INK_SHARE] of the way to the line's [INK_PERCENTILE] darkest. */
private const val INK_PERCENTILE = 0.05f
private const val INK_SHARE = 0.45f
private const val FAINT_SHARE = 0.2f
private const val MIN_CONTRAST = 35f

/**
 * The letters' body: rows at least [BODY_SHARE] as busy as the busiest, and on down through rows with
 * [BODY_PIECES] as many pieces of ink as those; up to [BODY_REACH] past a box off its letters.
 */
private const val BODY_SHARE = 0.4f
private const val BODY_PIECES = 0.75f
private const val BODY_REACH = 0.4f

/**
 * Highlights are measured over the rows above the baseline: [BAND_PER_BODY] times the body's height,
 * from [MIN_LETTERS_BAND] to [LETTERS_BAND] of the box's, or — when the ink does not show the
 * baseline — [LETTERS_BAND] of the box from [BASELINE] up from its bottom. A character's and a
 * column's take in [CHARACTER_MARGIN] of the height either side.
 */
private const val LETTERS_BAND = 0.5f
private const val MIN_LETTERS_BAND = 0.25f
private const val BAND_PER_BODY = 1.6f
private const val BASELINE = 0.25f
private const val CHARACTER_MARGIN = 0.15f

/**
 * How bright a highlight's strongest channel is next to the paper's, and how coloured: a fluorescent
 * marker's ink is as bright as the paper ([PASTEL_VALUE] or more) and clearly coloured
 * ([MIN_HIGHLIGHT_SATURATION]); a pastel one is darker, down to [MIN_HIGHLIGHT_VALUE] — printing in a
 * colour, a slide's title box, is darker still — and may be fainter ([MIN_PASTEL_SATURATION]). A
 * fill's colour next to a stroke is [MIN_FILL_SATURATION].
 */
private const val MIN_HIGHLIGHT_VALUE = 0.74f
private const val PASTEL_VALUE = 0.94f
private const val MIN_HIGHLIGHT_SATURATION = 0.12f
private const val MIN_PASTEL_SATURATION = 0.09f
private const val MIN_FILL_SATURATION = 0.12f

/**
 * A stroke: ink runs at least [MIN_STROKE] heights long with gaps up to [STROKE_GAP], inked along
 * [MIN_COVERAGE] of it, [SMOOTH_SHARE] of it within [MAX_WOBBLE] of one smooth path, and no thicker
 * than [MAX_STROKE_THICKNESS] of the text's height or [MAX_BODY_THICKNESS] of its letters' body.
 */
private const val MIN_STROKE = 1.5f
private const val STROKE_GAP = 0.25f
private const val FADE_GAP = 0.5f
private const val MIN_COVERAGE = 0.8f
private const val MAX_WOBBLE = 0.06f
private const val SMOOTH_SHARE = 0.8f
private const val MAX_STROKE_THICKNESS = 0.3f
private const val MAX_BODY_THICKNESS = 0.6f

/** An underline may run [ALLOWED_OVERHANG] heights past its row's words, and [MAX_OVERHANG] more along all of it. */
private const val ALLOWED_OVERHANG = 1.5f
private const val MAX_OVERHANG = 0.5f
private const val SAME_ROW_HEIGHT = 0.5f

/**
 * A rule crossing a stroke runs [RULE_LENGTH] heights, gaps up to [RULE_GAP] bridged: a letter on an
 * underline reaches about one, from the top of its box to the line. A table's rules are [RULE_APART]
 * apart at least.
 */
private const val RULE_LENGTH = 1.6f
private const val RULE_GAP = 0.1f
private const val RULE_APART = 0.5f

/**
 * A box's sides leave its bottom up past the letters, [TURN_ABOVE] of the height over the top of
 * their box, or a box's below them [TURN_DOWN] heights down: further than a letter or a descender.
 */
private const val TURN_ABOVE = 0.05f
private const val TURN_DOWN = 0.5f

/**
 * A faint line followed on past a stroke's ends ([LineSamples.runOn]) slopes this many samples a
 * column at most, and is the stroke's own line when it is [RUN_ON_DEPTH] as dark as the stroke.
 */
private const val MAX_RUN_SLOPE = 0.3f
private const val RUN_ON_DEPTH = 0.5f

/** A box: a top over [BOX_SHARE] of its bottom, joined by sides [SIDE_SHARE] inked within [SIDE_REACH] of the ends. */
private const val BOX_SHARE = 0.6f
private const val SIDE_REACH = 0.3f
private const val SIDE_SHARE = 0.7f

/**
 * A filled label's bottom: highlighted words over [FILL_SHARE] of it; or colour [FILL_GAP] samples
 * past it, [FILL_DEPTH] of the height deep, along [BORDER_SHARE] of it.
 */
private const val FILL_SHARE = 0.7f
private const val BORDER_SHARE = 0.6f
private const val FILL_DEPTH = 0.25f
private const val FILL_GAP = 1

/** A stroke mostly inside the next line's box ([NEIGHBOUR_MARGIN] down from its top) is that line's letters. */
private const val NEIGHBOUR_SHARE = 0.5f
private const val NEIGHBOUR_MARGIN = 0.15f

/** …as is one with ink [LETTERS_DEPTH] of the height under [LETTERS_SHARE] of it. */
private const val LETTERS_DEPTH = 0.2f
private const val LETTERS_SHARE = 0.25f

/** Spaces laid on the ink's gaps: a gap's width is worth [GAP_WIDTH_WORTH] of distance. */
private const val GAP_WIDTH_WORTH = 2f
