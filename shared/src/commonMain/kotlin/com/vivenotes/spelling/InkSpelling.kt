package com.vivenotes.spelling

import com.vivenotes.ai.InkWord
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs

/** A handwritten word on [pageId] that is likely misspelled. */
data class SpellingIssue(
    val pageId: String,
    val word: InkWord,
    /** Page y of the underline: below the descenders, or under the baseline when another line is there. */
    val underline: Float = word.bottom,
)

/**
 * Spell checking of the handwriting on the open page, as the editor and Settings use it: the words
 * to underline, what to suggest for one, and the writer's own words.
 */
interface InkSpelling {
    /** Whether handwritten words are checked at all. */
    val enabled: StateFlow<Boolean>

    fun setEnabled(enabled: Boolean)

    /** The open page's likely misspellings, in page units; empty while it is off or nothing is flagged. */
    val issues: StateFlow<List<SpellingIssue>>

    /** Up to three spellings the dictionary knows that are close to the word. */
    suspend fun suggestions(issue: SpellingIssue): List<String>

    /**
     * Stops flagging [issue]: only this occurrence, or with [all] every occurrence of the word, by
     * adding it to the personal dictionary. Nothing happens if it is no longer flagged.
     */
    fun dismiss(issue: SpellingIssue, all: Boolean)

    /** The words the writer added, lowercase and in order; null until they have been read. */
    val personalWords: StateFlow<List<String>?>

    fun addPersonalWords(words: Collection<String>)

    fun removePersonalWords(words: Collection<String>)
}

/**
 * The word under a tap at page point (x, y). A word reaches from its top down to its underline, so a
 * descender hanging into the line below does not take that line's taps. Where closely spaced words
 * still overlap, the one whose middle is nearer wins.
 */
fun List<SpellingIssue>.at(x: Float, y: Float, slop: Float): SpellingIssue? =
    filter { issue ->
        val w = issue.word
        x in w.left - slop..w.right + slop && y in w.top - slop..issue.underline + slop
    }.minWithOrNull(compareBy<SpellingIssue> { issue ->
        val w = issue.word
        abs(x - x.coerceIn(w.left, w.right)) + abs(y - y.coerceIn(w.top, issue.underline))
    }.thenBy { issue -> abs(y - (issue.word.top + issue.underline) / 2) })
