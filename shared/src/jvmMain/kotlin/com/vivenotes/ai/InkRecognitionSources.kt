package com.vivenotes.ai

import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInput
import com.vivenotes.byteink.kit.DecodedInkOperation
import com.vivenotes.ink.DesktopInkPage
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.IdentityHashMap

/**
 * Each stroke row's fingerprint, which [HandwritingRecognizer.recognize] keeps a reading by: the
 * row's inputs and style, then the replay operations that act on it. A partial erase can change
 * interior ink while leaving all four edges of the bounding box intact. Operation ids identify
 * immutable gestures, including their path and transform. Android fingerprints the stored row's
 * bytes; here the row is its decoded inputs, which a newly drawn stroke already holds in their
 * stored form, so a page read before and after a reload fingerprints alike.
 *
 * Keeps each row's input digest by the identity of its stroke, which never changes, so reading a
 * page again after one more stroke digests only that stroke.
 */
internal class InkRecognitionSources {
    private var digests = IdentityHashMap<Stroke, ByteArray>()

    @Synchronized
    fun of(page: DesktopInkPage): Map<String, String> {
        val edits = HashMap<String, MutableList<DecodedInkOperation>>()
        for (operation in page.operations) {
            for (id in operation.targetIds) edits.getOrPut(id) { ArrayList(1) }.add(operation)
        }
        val kept = IdentityHashMap<Stroke, ByteArray>(page.sourceStrokes.size)
        val digest = MessageDigest.getInstance("SHA-256")
        val result = HashMap<String, String>(page.sourceStrokes.size)
        for (source in page.sourceStrokes) {
            val inputs = kept[source.stroke] ?: digests[source.stroke] ?: inputDigest(source.stroke)
            kept[source.stroke] = inputs
            digest.update(inputs)
            val brush = source.stroke.brush
            val style = listOf(source.brushFamily, source.brushVersion, brush.size, brush.epsilon, source.stabilization)
            digest.update(style.joinToString("|").encodeToByteArray())
            edits[source.id]?.sortedWith(compareBy(DecodedInkOperation::createdAt, DecodedInkOperation::id))
                ?.forEach { digest.update(it.id.encodeToByteArray()) }
            result[source.id] = digest.digest().hex()
        }
        digests = kept
        return result
    }

    private fun inputDigest(stroke: Stroke): ByteArray {
        val inputs = stroke.inputs
        val sample = StrokeInput()
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteBuffer.allocate(SAMPLE_BYTES)
        for (index in 0 until inputs.size) {
            inputs.populate(index, sample)
            buffer.clear()
            buffer.putFloat(sample.x).putFloat(sample.y).putLong(sample.elapsedTimeMillis)
                .putFloat(sample.pressure).putFloat(sample.tiltRadians).putFloat(sample.orientationRadians)
            digest.update(buffer.array(), 0, buffer.position())
        }
        return digest.digest()
    }

    private companion object {
        const val SAMPLE_BYTES = 4 * 5 + 8
    }
}

