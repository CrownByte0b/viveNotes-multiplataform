package com.vivenotes.ai

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
data class InkTextRegion(
    val id: String,
    val text: String,
    val confidence: Float,
    val alternateText: String? = null,
    val alternateConfidence: Float? = null,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val strokeIds: List<String>,
    /** The words whose ink can be named, for the spelling checker; empty for a formula or a doubtful line. */
    val words: List<InkWord> = emptyList(),
    /**
     * A fingerprint of the strokes this region was read from, placement included: a later reading
     * reuses this one while it is unchanged. Null when the reading had no fingerprints to go by.
     */
    val sourceHash: String? = null,
) {
    /** False for ink the recognizer read nothing in, kept only so it is not read again. */
    val hasReading: Boolean get() = text.isNotBlank() || !alternateText.isNullOrBlank()
}

object InkTextRegionsCodec {
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(InkTextRegion.serializer())

    fun encode(regions: List<InkTextRegion>): String = json.encodeToString(serializer, regions)

    fun decode(value: String): List<InkTextRegion> =
        runCatching { json.decodeFromString(serializer, value) }.getOrDefault(emptyList())
}

