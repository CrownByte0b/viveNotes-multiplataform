package com.vivenotes.spelling

import com.vivenotes.ai.InkWord
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SpellingIssueHitTest {
    // Closely spaced lines: the upper word's descender reaches to 140, so its underline sits under
    // its baseline at 122, and the next line's word starts at 128.
    private val upper = SpellingIssue("page", InkWord("recieve", 50f, 100f, 150f, 140f, listOf("ink"), false), underline = 122f)
    private val lower = SpellingIssue("page", InkWord("wierd", 50f, 128f, 150f, 160f, listOf("next"), true))

    @Test fun aClickUnderADescenderOpensTheWordOnTheLineBelow() {
        assertEquals(lower, listOf(upper, lower).at(100f, 135f, 5f))
        assertEquals(upper, listOf(upper, lower).at(100f, 110f, 5f))
    }

    @Test fun theSlopReachesJustPastTheWord() {
        assertEquals(upper, listOf(upper).at(47f, 110f, 5f))
        assertNull(listOf(upper).at(40f, 110f, 5f))
        assertNull(listOf(upper).at(100f, 130f, 5f))
    }

    @Test fun whereBoxesOverlapTheWordWhoseMiddleIsNearerWins() {
        // Overlapping the upper word's right end, and reaching lower.
        val beside = SpellingIssue("page", InkWord("teh", 140f, 100f, 200f, 140f, listOf("other"), true))
        assertEquals(upper, listOf(beside, upper).at(145f, 104f, 5f))
        assertEquals(beside, listOf(upper, beside).at(145f, 121f, 5f))
    }
}
