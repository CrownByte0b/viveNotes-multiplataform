package com.vivenotes.spelling

import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import com.vivenotes.ai.InkWord
import com.vivenotes.byteink.kit.PageStroke
import com.vivenotes.byteink.kit.ViveBrushes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A flagged word in a paragraph whose lines reach into each other. */
class LiveSpellingMarksTest {
    private fun stroke(id: String, vararg points: Pair<Float, Float>): PageStroke {
        val inputs = MutableStrokeInputBatch().apply {
            points.forEachIndexed { index, (x, y) -> add(InputToolType.UNKNOWN, x, y, index * 10L) }
        }.toImmutable()
        return PageStroke(id, ViveBrushes.eraseMask(inputs, 6f))
    }

    private val letters = listOf(
        stroke("body", 100f to 95f, 130f to 110f, 160f to 95f, 190f to 110f),
        stroke("letter", 110f to 95f, 118f to 110f),
        stroke("descender", 185f to 105f, 185f to 130f),
    )
    private val word = letters.map { it.pageBounds!! }.let { boxes ->
        InkWord("perpetualy", boxes.minOf { it.left }, boxes.minOf { it.top }, boxes.maxOf { it.right },
            boxes.maxOf { it.bottom }, letters.map { it.id }, true)
    }
    private val issue = SpellingIssue("page", word)

    // An ascender of the next line, reaching up past this word's descender.
    private val below = stroke("below", 150f to 118f, 150f to 160f)

    // A descender of the line above, reaching down among this word's letters.
    private val above = stroke("above", 150f to 60f, 150f to 96f)

    private fun shown(live: List<PageStroke>, read: Collection<PageStroke> = live) =
        LiveSpellingMarks(listOf(issue), live, read.mapTo(HashSet()) { it.id }).visible(live)

    @Test fun neighbouringLinesNoLongerHideTheWordAndItsUnderlineMovesUnderTheBaseline() {
        val shown = shown(letters + below + above).single()
        assertEquals(word, shown.word)
        // The middle of the letters' bottoms: the descender is the odd one out.
        val baseline = letters.map { it.pageBounds!!.bottom }.sorted()[1]
        assertEquals(baseline + 2f, shown.underline, 0.01f)
        assertTrue(shown.underline < below.pageBounds!!.top + 3f)
    }

    @Test fun withNothingBelowTheUnderlineStaysUnderTheDescenders() {
        assertEquals(word.bottom, shown(letters + above).single().underline, 0f)
    }

    @Test fun inkTheReadingNeverSawStillHidesTheWord() {
        assertTrue(shown(letters + below, read = letters).isEmpty())
    }

    @Test fun newInkNearTheWordHidesItAndInkElsewhereDoesNot() {
        val marks = LiveSpellingMarks(listOf(issue), letters, letters.mapTo(HashSet()) { it.id })
        assertEquals(listOf(issue), marks.visible(letters + stroke("far", 400f to 400f, 430f to 410f)))
        assertTrue(marks.visible(letters + stroke("near", 140f to 100f, 141f to 104f)).isEmpty())
        // Erasing one of its strokes takes the word's mark away too.
        assertTrue(marks.visible(letters.drop(1)).isEmpty())
    }
}
