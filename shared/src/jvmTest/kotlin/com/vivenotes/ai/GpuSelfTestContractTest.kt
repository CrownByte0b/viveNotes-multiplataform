package com.vivenotes.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.vivenotes.diagnostics.DebugLog
import com.vivenotes.platform.ChildJvm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.FloatBuffer
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * The self-test and the accelerator on this computer's own graphics cards, with the pinned plugin
 * ([GpuRuntimeFixture]; skipped without it). Every adapter the plugin lists is measured in a
 * process of its own and has to compute what the processor computes. The accelerator then decides,
 * in a JVM of its own as the app's would, and when it adopts a card the detector runs there.
 */
class GpuSelfTestContractTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun everyGraphicsCardHereIsMeasuredAndComputesWhatTheProcessorDoes() = runBlocking {
        val library = GpuRuntimeFixture.installedLibrary(temporary.root)
        val runner = ChildJvmGpuSelfTest()
        val first = runner.test(library, 0)
        assumeTrue("the plugin lists no graphics card here: $first", first.candidates.isNotEmpty() || first.error != null)
        val reports = listOf(first) + (1 until first.candidates.size).map { runner.test(library, it) }
        reports.forEach { println("self-test: $it") }
        for (report in reports) {
            assertTrue(report.toString(), report.measured)
            assertTrue(report.toString(), report.agrees)
            assertEquals(first.candidates, report.candidates)
        }
        val beyond = first.candidates.size
        assertEquals("no adapter past the candidates", GpuSelfTestReport(beyond, first.candidates), runner.test(library, beyond))
    }

    @Test
    fun theAcceleratorDecidesForThisComputerAndRunsTheDetectorOnTheCardItAdopts() {
        val library = GpuRuntimeFixture.installedLibrary(temporary.root)
        val output = File(temporary.root, "accelerator.log")
        val process = ProcessBuilder(ChildJvm.command(GpuAcceleratorProbe::class.java, "512m", listOf(library.absolutePath)))
            .directory(temporary.root).redirectErrorStream(true).redirectOutput(output).start()
        try {
            assertTrue("the accelerator's process timed out", process.waitFor(180, TimeUnit.SECONDS))
            val text = output.readText()
            text.lines().filter { it.startsWith("probe ") || "[ai]" in it }.forEach(::println)
            assertEquals(text.takeLast(6000), 0, process.exitValue())
            val verdict = text.lines().firstOrNull { it.startsWith("probe verdict ") }
            assertTrue(text.takeLast(6000), verdict != null)
            if ("outcome=Faster" in verdict!!) {
                assertTrue(text.takeLast(6000), text.lines().any { it.startsWith("probe detector on the card ") })
            }
        } finally {
            process.destroyForcibly().waitFor()
        }
    }
}

/**
 * The accelerator as the app holds it, in a JVM of its own: the first ask starts the self-test and
 * gets the processor; once the verdict is in, an adopted card gets the detector, whose output has
 * to match the processor's. Exits normally, so a driver that crashes on the way out fails the test
 * as it would crash the app.
 */
object GpuAcceleratorProbe {
    @JvmStatic
    fun main(args: Array<String>) = runBlocking<Unit> {
        val library = File(args.single())
        val accelerator = GpuAccelerator(
            installs = MutableStateFlow(AiModelInstallState.Installed),
            installedLibrary = { library },
            preferences = InMemoryAiModelPreferences(),
            log = DebugLog(enabled = true),
            fingerprint = ::gpuVerdictFingerprint,
            selfTest = ChildJvmGpuSelfTest(),
            nameOf = { candidate -> graphicsCardName(candidate) },
            register = ::registerGpuRuntime,
            dispatcher = Dispatchers.IO,
        )
        check(accelerator.device() == null) { "a card before its self-test" }
        val verdict = withTimeout(150_000) { accelerator.state.first { it is GpuAcceleration.Tested } as GpuAcceleration.Tested }.verdict
        println("probe verdict $verdict")
        val device = accelerator.device()
        check((device != null) == (verdict.outcome == GpuOutcome.Faster)) { "the device does not follow the verdict" }
        if (device != null) {
            val environment = OrtEnvironment.getEnvironment()
            val model = checkNotNull(BundledModelFiles.Classpath.open(AiModelCatalog.DETECTION_MODEL.fileName)).use { it.readBytes() }
            val input = FloatArray(3 * 704 * 960) { index -> (index % 251) / 125f - 1f }
            fun detect(onCard: Boolean): Pair<FloatArray, Double> = OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(OnnxInkRecognitionEngine.INFERENCE_THREADS)
                if (onCard) device.addTo(options)
                environment.createSession(model, options).use { session ->
                    OnnxTensor.createTensor(environment, FloatBuffer.wrap(input), longArrayOf(1, 3, 704, 960)).use { tensor ->
                        val feed = mapOf(session.inputNames.first() to tensor)
                        repeat(2) { session.run(feed).close() }
                        val start = System.nanoTime()
                        repeat(5) { session.run(feed).close() }
                        val millis = (System.nanoTime() - start) / 5e6
                        session.run(feed).use { result ->
                            (result[0] as OnnxTensor).floatBuffer.let { buffer -> FloatArray(buffer.remaining()).also { buffer.get(it) } }
                        } to millis
                    }
                }
            }
            val (processor, processorMillis) = detect(onCard = false)
            val (card, cardMillis) = detect(onCard = true)
            val difference = processor.indices.maxOf { abs(processor[it] - card[it]) }
            check(difference <= GPU_MAX_DIFFERENCE) { "the card's detector strays $difference from the processor's" }
            println("probe detector on the card ${device.name} (adapter ${device.adapter}): %.1f ms against the processor's %.1f, difference %.1e"
                .format(cardMillis, processorMillis, difference))
        }
        accelerator.close()
        println("probe done")
    }
}
