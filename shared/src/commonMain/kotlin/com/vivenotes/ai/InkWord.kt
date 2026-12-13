package com.vivenotes.ai

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** One handwritten word: what it reads as, the page box of its letters, and the strokes it is made of. */
@Serializable
data class InkWord(
    val text: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val strokeIds: List<String>,
    // Keep the wire name used by existing on-device recognition caches.
    @SerialName("replaceable") val wholeStrokeBounds: Boolean,
    val sourceHash: String? = null,
    val punctuatedToken: String? = null,
    val confidence: Float? = null,
    /**
     * Other ways to read the same ink, each one or more space-separated words: the pieces the
     * recognizer read it as, a split at a gap in the strokes, the thinner rendering's reading and
     * the word joined with a close neighbour. If one of them is spelled correctly, so may the ink be.
     */
    val alternatives: List<String> = emptyList(),
    /** The recognizer's score for each character of [text]. */
    val characterScores: List<Float>? = null,
)
