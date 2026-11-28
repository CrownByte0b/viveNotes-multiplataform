package com.vivenotes.picturereading

import kotlin.math.max
import kotlin.math.min

/** A rectangle in the picture's own pixels: left/top inclusive, right/bottom exclusive. */
data class PixelBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val area: Float get() = width * height
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f

    fun intersection(other: PixelBox): Float {
        val w = min(right, other.right) - max(left, other.left)
        val h = min(bottom, other.bottom) - max(top, other.top)
        return if (w <= 0f || h <= 0f) 0f else w * h
    }

    /** How much of this box lies inside [other], from 0 to 1. */
    fun shareInside(other: PixelBox): Float = if (area <= 0f) 0f else intersection(other) / area

    fun union(other: PixelBox): PixelBox =
        PixelBox(min(left, other.left), min(top, other.top), max(right, other.right), max(bottom, other.bottom))

    fun clampedTo(width: Int, height: Int): PixelBox = PixelBox(
        left.coerceIn(0f, width.toFloat()), top.coerceIn(0f, height.toFloat()),
        right.coerceIn(0f, width.toFloat()), bottom.coerceIn(0f, height.toFloat()),
    )

    /** Grown by [amount] on every side, then kept inside a [width]×[height] picture. */
    fun padded(amount: Float, width: Int, height: Int): PixelBox =
        PixelBox(left - amount, top - amount, right + amount, bottom + amount).clampedTo(width, height)
}

/**
 * One row of PP-DocLayoutV3's output: what it thinks a region is, how sure it is, where it is in
 * source pixels, and its place in reading order.
 *
 * The graph ranks all 300 of its queries; [rank] is a query's place among them, so it also names
 * the query, and two rows with the same rank are one region offered as two classes.
 */
data class LayoutDetection(
    val classId: Int,
    val score: Float,
    val box: PixelBox,
    val rank: Int,
)

/** What a layout region becomes on the page. */
enum class LayoutKind {
    /** The document's title: a first-level heading. */
    Title,

    /** A section heading. */
    Heading,

    /** Running text, and everything read as it: captions, headers, notes, references. */
    Text,

    /** A formula on its own line: an equation object. */
    DisplayFormula,

    /** A formula inside a line of text: LaTeX inside that paragraph. */
    InlineFormula,

    /** A picture, chart or stamp: cut out of the picture as it is. */
    Figure,

    /** A table: read row by row. */
    Table,

    /** Page numbers, footers and logos: their lines are read as nothing. */
    Dropped,
}

/** A region of the picture, decided: what it is, how sure the model was, where, and when it is read. */
data class LayoutRegion(
    val kind: LayoutKind,
    val score: Float,
    val box: PixelBox,
    val rank: Int,
)

/**
 * PP-DocLayoutV3's 25 classes in the graph's own order (`inference.yml`'s `label_list`), and what
 * each becomes.
 *
 * A footer in a photographed notebook is "Scanned by CamScanner" more often than anything worth
 * keeping, and a page number is never content, so both are [LayoutKind.Dropped] — kept as regions
 * all the same, so their lines are not read again as text nobody placed. A header is kept: in
 * lecture notes it is the lecture's title as often as a running head. A formula number reads as
 * text beside its formula.
 */
internal val LAYOUT_CLASSES: List<Pair<String, LayoutKind>> = listOf(
    "abstract" to LayoutKind.Text,
    "algorithm" to LayoutKind.Text,
    "aside_text" to LayoutKind.Text,
    "chart" to LayoutKind.Figure,
    "content" to LayoutKind.Text,
    "display_formula" to LayoutKind.DisplayFormula,
    "doc_title" to LayoutKind.Title,
    "figure_title" to LayoutKind.Text,
    "footer" to LayoutKind.Dropped,
    "footer_image" to LayoutKind.Dropped,
    "footnote" to LayoutKind.Text,
    "formula_number" to LayoutKind.Text,
    "header" to LayoutKind.Text,
    "header_image" to LayoutKind.Dropped,
    "image" to LayoutKind.Figure,
    "inline_formula" to LayoutKind.InlineFormula,
    "number" to LayoutKind.Dropped,
    "paragraph_title" to LayoutKind.Heading,
    "reference" to LayoutKind.Text,
    "reference_content" to LayoutKind.Text,
    "seal" to LayoutKind.Figure,
    "table" to LayoutKind.Table,
    "text" to LayoutKind.Text,
    "vertical_text" to LayoutKind.Text,
    "vision_footnote" to LayoutKind.Text,
)

/** The lowest score each kind is believed at. */
internal fun LayoutKind.threshold(): Float = when (this) {
    // Handwriting is where these are least sure: display formulas come in at 0.3–0.7 with text
    // close behind, and titles at 0.4. The page's own lines cover whatever this misses.
    LayoutKind.Title, LayoutKind.Heading, LayoutKind.Text, LayoutKind.DisplayFormula,
    LayoutKind.Table, LayoutKind.Dropped -> 0.3f
    LayoutKind.Figure -> 0.4f
    // Printed inline math scores well; handwritten scores 0.15–0.3 and is mostly wrong, and a wrong
    // one masks real words out of a line.
    LayoutKind.InlineFormula -> 0.5f
}

/** Kinds that compete for the same ink. Regions only displace others of their own family. */
private fun LayoutKind.family(): Int = when (this) {
    LayoutKind.Title, LayoutKind.Heading, LayoutKind.Text, LayoutKind.Table -> 0
    LayoutKind.DisplayFormula -> 1
    LayoutKind.InlineFormula -> 2
    LayoutKind.Figure -> 3
    LayoutKind.Dropped -> 4
}

/**
 * The regions worth reading, in reading order.
 *
 * - One class per query: a query offered as two classes keeps its better one.
 * - Each kind at its own [threshold].
 * - Within a family, a region that mostly repeats a surer one goes: half its area shared, or three
 *   quarters of the smaller inside the other. Never across families — a formula inside a paragraph
 *   is a formula in that paragraph, not a duplicate of it. A table is not a repeat of a surer
 *   paragraph inside it either: a table holds what is in it (TB3), and on a worksheet the model is
 *   surer of a cell's caption than of the table around it.
 */
fun pictureRegions(detections: List<LayoutDetection>, width: Int, height: Int): List<LayoutRegion> {
    val best = HashMap<Int, LayoutDetection>()
    detections.forEach { detection ->
        if (detection.classId !in LAYOUT_CLASSES.indices || !detection.score.isFinite()) return@forEach
        val current = best[detection.rank]
        if (current == null || detection.score > current.score) best[detection.rank] = detection
    }
    val candidates = best.values.mapNotNull { detection ->
        val kind = LAYOUT_CLASSES[detection.classId].second
        val box = detection.box.clampedTo(width, height)
        // A "figure" covering most of the picture is the whiteboard itself: cutting it out would
        // give the picture back and read none of its words.
        val wholePicture = kind == LayoutKind.Figure && box.area > width.toFloat() * height * MAX_FIGURE_SHARE
        if (detection.score < kind.threshold() || box.width < 2f || box.height < 2f || wholePicture) null
        else LayoutRegion(kind, detection.score, box, detection.rank)
    }.sortedWith(compareByDescending<LayoutRegion> { it.score }.thenBy { it.rank })
    val kept = ArrayList<LayoutRegion>()
    candidates.forEach { region ->
        val repeats = kept.any { other ->
            other.kind.family() == region.kind.family() && run {
                val shared = region.box.intersection(other.box)
                val union = region.box.area + other.box.area - shared
                val holds = region.kind == LayoutKind.Table && other.box.area < region.box.area
                shared / union.coerceAtLeast(1f) > SAME_REGION_OVERLAP ||
                    !holds && shared / min(region.box.area, other.box.area).coerceAtLeast(1f) >= SAME_REGION_CONTAINMENT
            }
        }
        if (!repeats) kept += region
    }
    return kept.sortedBy { it.rank }
}

private const val MAX_FIGURE_SHARE = 0.4f
private const val SAME_REGION_OVERLAP = 0.5f
private const val SAME_REGION_CONTAINMENT = 0.75f
