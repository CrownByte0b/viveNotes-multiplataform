package com.vivenotes.picturereading

import com.vivenotes.model.ocr.TextDetection
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** One line the text detector found: the quad its strip is cut along, and its bounds. */
data class PictureLine(val index: Int, val quad: TextDetection.Quad) {
    val box: PixelBox = PixelBox(quad.left, quad.top, quad.corners.maxOf { it.x }, quad.bottom)

    /** The line's own height, across its slant: what the text is sized by. */
    val lineHeight: Float get() = min(quad.width, quad.height).coerceAtLeast(1f)
    val centerY: Float get() = quad.corners.sumOf { it.y.toDouble() }.toFloat() / quad.corners.size
}

/**
 * Which region each line belongs to (PR4): the most specific one holding at least half of it — a
 * display formula before a figure before anything else, then the smallest. Null for a line no region
 * holds; inline formulas never own lines, they sit inside them.
 */
fun lineOwners(lines: List<PictureLine>, regions: List<LayoutRegion>): Map<Int, LayoutRegion?> =
    lines.associate { line ->
        line.index to regions
            .filter { it.kind != LayoutKind.InlineFormula && line.box.shareInside(it.box) >= OWNED_SHARE }
            .minWithOrNull(compareBy<LayoutRegion> { it.kind.ownershipRank() }.thenBy { it.box.area })
    }

private fun LayoutKind.ownershipRank(): Int = when (this) {
    LayoutKind.DisplayFormula -> 0
    LayoutKind.Figure -> 1
    else -> 2
}

/**
 * Lines grouped into rows (PR7): down the picture, then left to right within a row.
 *
 * A line joins a row when its centre is within half a line height of the row's *first* line, never
 * of a box the row has grown to — a box that grows with every fragment ends up swallowing the line
 * below it, which interleaved two lines in the prototype. A fragment that overlaps one already in
 * the row by more than a third of the narrower is another line, not a piece of this one.
 */
fun pictureRows(lines: List<PictureLine>): List<List<PictureLine>> {
    val rows = ArrayList<MutableList<PictureLine>>()
    lines.sortedWith(compareBy<PictureLine> { it.centerY }.thenBy { it.box.left }).forEach { line ->
        val row = rows.firstOrNull { row ->
            val first = row.first()
            abs(line.centerY - first.centerY) <= ROW_TOLERANCE * min(line.lineHeight, first.lineHeight) &&
                row.none { member ->
                    val overlap = min(member.box.right, line.box.right) - max(member.box.left, line.box.left)
                    overlap > min(member.box.width, line.box.width) * ROW_FRAGMENT_OVERLAP
                }
        }
        if (row == null) rows += mutableListOf(line) else row += line
    }
    return rows.sortedBy { row -> row.first().centerY }.map { row -> row.sortedBy { it.box.left } }
}

/** The bounds of a row of lines. */
fun List<PictureLine>.bounds(): PixelBox = map { it.box }.reduce(PixelBox::union)

/**
 * A formula's crop (PR5): its own box and lines, grown once by the lines around it that belong to
 * nothing else — the limits of an integral above and below it, a `J[x] =` beside it — which the
 * layout box tends to cut off.
 *
 * Only [candidates] are taken, and only those no taller than the formula: on a page of stacked
 * equations a taller line is the next formula, and growing into it reads two formulas as one.
 * Returns the crop and the lines it took.
 */
fun formulaCrop(seed: PixelBox, own: List<PictureLine>, candidates: List<PictureLine>): Pair<PixelBox, List<PictureLine>> {
    val core = own.fold(seed) { box, line -> box.union(line.box) }
    val height = core.height.coerceAtLeast(1f)
    val width = core.width.coerceAtLeast(1f)
    val taken = candidates.filter { line ->
        val box = line.box
        if (line in own || box.height > height * GROWTH_MAX_HEIGHT) return@filter false
        val horizontalOverlap = min(box.right, core.right) - max(box.left, core.left)
        val gapAbove = core.top - box.bottom
        val gapBelow = box.top - core.bottom
        val near = { gap: Float -> gap <= height * LIMIT_GAP }
        // Handwritten limits come back from the detector in boxes as tall as the formula, lapping
        // over its edge (g027's t₁ and t₂); a separate line above or below has to be smaller.
        val straddles = box.top < core.top && box.bottom > core.top || box.top < core.bottom && box.bottom > core.bottom
        val limit = horizontalOverlap > 0f && box.width <= width * LIMIT_MAX_WIDTH && (straddles ||
            box.height <= height * LIMIT_MAX_HEIGHT && (gapAbove >= 0f && near(gapAbove) || gapBelow >= 0f && near(gapBelow)))
        val sameRow = min(box.bottom, core.bottom) - max(box.top, core.top) >= min(box.height, height) * SAME_ROW_SHARE
        val gapBeside = max(core.left - box.right, box.left - core.right)
        val beside = sameRow && gapBeside <= height * BESIDE_GAP
        limit || beside
    }
    return taken.fold(core) { box, line -> box.union(line.box) } to taken
}

/**
 * Whether an orphan row reads as a formula rather than as words (PR6), from what the text
 * recognizer made of it and how tall it is next to the page's ordinary lines.
 *
 * Words decide it: a row with two real words in it is prose with some symbols, however many there
 * are. Otherwise symbols, digits and lone letters count for it and words against it, and a row well
 * taller than its neighbours with a symbol in it (a fraction, an integral) counts as a formula.
 */
fun isFormulaRow(text: String, heightRatio: Float): Boolean {
    val compact = text.filterNot { it.isWhitespace() }
    if (compact.length < MIN_FORMULA_CHARACTERS) return false
    val words = WORD.findAll(text).map { it.value.lowercase() }.filterNot { it in MATH_WORDS }.toList()
    val wordLetters = words.sumOf { it.length }
    val symbols = compact.count { it in MATH_SYMBOLS || it in GREEK }
    val digits = compact.count { it.isDigit() }
    val otherLetters = compact.count { it.isLetter() } - wordLetters
    val relation = compact.any { it in RELATIONS }
    if (words.size >= 2 && wordLetters * 2 > compact.length) return false
    val score = (symbols + 0.5f * (digits + otherLetters) - wordLetters) / compact.length
    return score >= FORMULA_SCORE ||
        relation && words.size <= 1 ||
        heightRatio >= TALL_ROW && symbols >= 1 && words.size <= 1
}

/**
 * Whether a reading is plainly sentences: three or more real words making up most of it. The layout
 * model calls a line of prose with one fraction in it ("To find dy/dx, we use the product rule for")
 * a formula as often as not, and the formula model reads such a line as nonsense.
 */
fun readsAsProse(text: String): Boolean {
    val compact = text.filterNot { it.isWhitespace() }
    val words = WORD.findAll(text).map { it.value.lowercase() }.filterNot { it in MATH_WORDS }.toList()
    return words.size >= PROSE_WORDS && words.sumOf { it.length } * 2 > compact.length
}

/**
 * Whether the formula model's answer is a decoder stuck in a loop — the same few tokens until it ran
 * out of room — rather than a reading: a stretch of [LOOP_WINDOW] characters [LOOP_REPEATS] times over.
 */
fun isLoopingLatex(latex: String): Boolean {
    val compact = latex.filterNot { it.isWhitespace() }
    if (compact.length < LOOP_WINDOW * LOOP_REPEATS) return false
    val seen = HashMap<String, Int>()
    for (start in 0..compact.length - LOOP_WINDOW) {
        val count = (seen[compact.substring(start, start + LOOP_WINDOW)] ?: 0) + 1
        if (count >= LOOP_REPEATS) return true
        seen[compact.substring(start, start + LOOP_WINDOW)] = count
    }
    return false
}

/**
 * [latex] without equation numbering — `\eqno`/`\leqno` and everything after them, `\tag{…}`,
 * `\label{…}`, `\nonumber`, `\notag`. A number means nothing in a picture's reading (the formula
 * model writes `\eqno k` for a stray ∀h), and the equation renderer cannot lay any of them out.
 */
fun withoutNumbering(latex: String): String = latex
    .replace(TRAILING_NUMBER, "")
    .replace(TAG_OR_LABEL, "")
    .replace(NO_NUMBER, "")
    .trim()

// commonMain also builds for the web: `[\s\S]` rather than `.` with DOT_MATCHES_ALL, which only the
// JVM has, and every brace escaped, since Kotlin/JS compiles with the `u` flag that rejects a lone `}`.
private val TRAILING_NUMBER = Regex("\\\\l?eqno\\b[\\s\\S]*$")
private val TAG_OR_LABEL = Regex("\\\\(?:tag\\*?|label)\\s*\\{[^{}]*\\}")
private val NO_NUMBER = Regex("\\\\(?:nonumber|notag)\\b")

private const val PROSE_WORDS = 3
private const val LOOP_WINDOW = 10
private const val LOOP_REPEATS = 6
private const val OWNED_SHARE = 0.5f
private const val ROW_TOLERANCE = 0.5f
private const val ROW_FRAGMENT_OVERLAP = 1f / 3f
private const val GROWTH_MAX_HEIGHT = 1.2f
private const val LIMIT_GAP = 0.6f
private const val LIMIT_MAX_HEIGHT = 0.8f
private const val LIMIT_MAX_WIDTH = 0.5f
private const val SAME_ROW_SHARE = 0.6f
private const val BESIDE_GAP = 1.5f
private const val MIN_FORMULA_CHARACTERS = 3
private const val FORMULA_SCORE = 0.45f
private const val TALL_ROW = 1.6f

private val WORD = Regex("\\p{L}{3,}")

/** Function names a formula is written with: letters, but not words. */
private val MATH_WORDS = setOf(
    "sin", "cos", "tan", "cot", "sec", "csc", "sinh", "cosh", "tanh", "arcsin", "arccos", "arctan",
    "log", "exp", "lim", "max", "min", "sup", "inf", "det", "dim", "ker", "deg", "gcd", "lcm", "mod",
)

/**
 * What makes a row an equation. Plain arrows are not among them: on a whiteboard they join words
 * ("A₁ → JOB"), and in a limit they still count as symbols.
 */
private const val RELATIONS = "=<>≤≥≠≈≡∝⇒⇔⟹⟺∈∉⊂⊆⊃⊇"
private const val MATH_SYMBOLS = "$RELATIONS→←↔↦+−-×÷*/^_±∓·∘∫∬∮∑∏√∞∂∇∀∃∅∪∩|()[]{}'′″!"
private const val GREEK = "αβγδεζηθικλμνξοπρστυφχψωΓΔΘΛΞΠΣΥΦΨΩϵϑϕ"
