package com.vivenotes.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.FloatBuffer

/**
 * What the graphics card self-test reads, and how it holds a card's runs against the processor's.
 * It used to read noise, on which the detector finds nothing anywhere: an Iris Xe on Mesa agreed
 * there to 1.4e-6 in processes where it then read no text at all.
 */
class GpuSelfTestInputTest {
    @Test
    fun theSelfTestReadsPrintedTextTheDetectorFindsLineByLine() {
        val input = selfTestInput()
        assertEquals("a picture at the app's 960-pixel limit", 960, input.width)
        assertEquals(704, input.height)
        val probability = detectOnTheProcessor(input)
        val lines = ppOcrV6SmallQuads(probability, input.width, input.height)
        assertTrue("the detector found ${lines.size} of ${SELF_TEST_LINES.size} lines", lines.size >= SELF_TEST_LINES.size - 2)
        val text = probability.count { it > 0.3f }
        assertTrue("$text of ${probability.size} pixels are text", text > probability.size / 50)
    }

    @Test
    fun everyComputerSeesTheSamePicture() {
        assertArrayEquals("drawn with the bundled Inter, never a system font", selfTestInput().values, selfTestInput().values, 0f)
    }

    /** Regression: an Iris Xe got a first run wrong and the rest right; only the last run's output was compared. */
    @Test
    fun everyRunIsHeldAgainstTheProcessorTheFirstAndTheWarmUpToo() {
        val right = floatArrayOf(0f, 0.5f, 1f)
        val wrong = floatArrayOf(0f, 0f, 1f)
        var calls = 0
        val wrongFirst = timeRuns(right) { (if (calls++ == 0) wrong else right).let { 10.0 to it } }
        assertEquals("a first run, a warm-up and the timed runs", 2 + SELF_TEST_RUNS, calls)
        assertEquals(0.5, wrongFirst.difference, 0.0)
        assertArrayEquals(right, wrongFirst.output, 0f)

        calls = 0
        val wrongWarmUp = timeRuns(right) { (if (calls++ == 1) wrong else right).let { 10.0 to it } }
        assertEquals(0.5, wrongWarmUp.difference, 0.0)
        assertEquals("a different size is no agreement", Double.POSITIVE_INFINITY,
            timeRuns(right) { 10.0 to floatArrayOf(0f) }.difference, 0.0)
    }

    @Test
    fun theFirstRunIsTimedApartAndTheMedianIsOfTheTimedRunsOnly() {
        val times = ArrayDeque(listOf(900.0, 50.0, 12.0, 10.0, 11.0, 14.0, 13.0))
        val timing = timeRuns(reference = null) { times.removeFirst() to floatArrayOf(1f) }
        assertEquals(900.0, timing.first, 0.0)
        assertEquals("the warm-up's 50 ms is left out", 12.0, timing.median, 0.0)
        assertEquals("no reference, nothing compared", 0.0, timing.difference, 0.0)
    }

    private fun detectOnTheProcessor(input: DetectionTensor): FloatArray {
        val environment = OrtEnvironment.getEnvironment()
        val model = checkNotNull(BundledModelFiles.Classpath.open(AiModelCatalog.DETECTION_MODEL.fileName)).use { it.readBytes() }
        return OrtSession.SessionOptions().use { options ->
            environment.createSession(model, options).use { session ->
                val shape = longArrayOf(1, 3, input.height.toLong(), input.width.toLong())
                OnnxTensor.createTensor(environment, FloatBuffer.wrap(input.values), shape).use { tensor ->
                    session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                        (result[0] as OnnxTensor).floatBuffer.let { buffer -> FloatArray(buffer.remaining()).also { buffer.get(it) } }
                    }
                }
            }
        }
    }
}
