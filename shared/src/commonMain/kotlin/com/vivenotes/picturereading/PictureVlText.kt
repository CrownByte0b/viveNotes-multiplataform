package com.vivenotes.picturereading

import com.vivenotes.model.ocr.TextDetection

/**
 * What PaddleOCR-VL writes, as the reading needs it (VL1). The model answers in text: a line it
 * spotted with its corners, a table as OTSL cell tokens, a formula as LaTeX.
 */

/** One line PaddleOCR-VL's `Spotting:` found: its four corners in the picture's pixels, and what it says. */
data class SpottedLine(val quad: TextDetection.Quad, val text: String)

/**
 * `Spotting:`'s answer as lines in a [width]×[height] picture: one line per row of the answer, its
 * text followed by eight `<|LOC_n|>` tokens — four corners, x then y, clockwise from the top-left, on
 * a 0–1000 grid across the picture's width and height. A row without its eight corners, or without
 * text, is no line. Math the model wrote as `$…$` is written `\(…\)`, the way a text box renders it.
 */
fun spottedLines(answer: String, width: Int, height: Int): List<SpottedLine> = answer.lines().mapNotNull { row ->
    val corners = LOCATION.findAll(row).map { it.groupValues[1].toInt().coerceIn(0, LOCATION_GRID) }.toList()
    val text = row.replace(LOCATION, "").replace(END_TOKENS, "").replace(DOLLAR_MATH, "\\\\(\$1\\\\)").trim()
    if (corners.size < 8 || text.isEmpty()) return@mapNotNull null
    val points = (0 until 4).map { corner ->
        TextDetection.Point(corners[corner * 2] * width / LOCATION_GRID.toFloat(), corners[corner * 2 + 1] * height / LOCATION_GRID.toFloat())
    }
    SpottedLine(TextDetection.Quad(points, 1f), text)
}

/**
 * `Table Recognition:`'s OTSL answer as rows of cell text: `<fcel>` starts a cell with text,
 * `<ecel>` an empty one, `<lcel>`/`<ucel>`/`<xcel>` the slots a span covers — written empty, since
 * this app's table has no merged cells and the text belongs to the span's first slot — and `<nl>`
 * ends a row. Rows and columns with nothing in them are dropped; rows are padded to the widest.
 */
fun otslRows(answer: String): List<List<String>> {
    val rows = ArrayList<MutableList<String>>()
    var row = ArrayList<String>()
    OTSL_TOKEN.findAll(answer.replace(END_TOKENS, "")).forEach { match ->
        when (match.groupValues[1]) {
            "nl" -> {
                rows += row
                row = ArrayList()
            }
            "fcel", "ched", "rhed", "srow" -> row += match.groupValues[2].trim()
            else -> row += ""
        }
    }
    if (row.isNotEmpty()) rows += row
    val width = rows.maxOfOrNull { it.size } ?: 0
    val padded = rows.map { it + List(width - it.size) { "" } }.filter { cells -> cells.any(String::isNotBlank) }
    val kept = (0 until width).filter { column -> padded.any { it[column].isNotBlank() } }
    return padded.map { cells -> kept.map { cells[it] } }
}

/** A formula answer without the delimiters the model wraps it in: `\[…\]`, `$$…$$`, `\(…\)` or `$…$`. */
fun unwrappedLatex(answer: String): String {
    var latex = answer.replace(END_TOKENS, "").trim()
    for ((open, close) in LATEX_DELIMITERS) {
        if (latex.startsWith(open) && latex.endsWith(close) && latex.length >= open.length + close.length) {
            latex = latex.substring(open.length, latex.length - close.length).trim()
            break
        }
    }
    return latex
}

private const val LOCATION_GRID = 1000
private val LOCATION = Regex("<\\|LOC_(\\d+)\\|>")
private val OTSL_TOKEN = Regex("<(fcel|ecel|lcel|ucel|xcel|ched|rhed|srow|nl)>([^<]*)")
private val DOLLAR_MATH = Regex("(?<![\\\\$])\\$([^$\n]+?)\\$(?!\\$)")
private val END_TOKENS = Regex("</s>|<\\|end_of_text\\|>|<\\|im_end\\|>")
private val LATEX_DELIMITERS = listOf("\\[" to "\\]", "$$" to "$$", "\\(" to "\\)", "$" to "$")
