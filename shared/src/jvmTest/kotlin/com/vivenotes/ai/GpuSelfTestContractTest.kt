package com.vivenotes.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtEpDevice
import ai.onnxruntime.OrtHardwareDevice
import ai.onnxruntime.OrtSession
import com.vivenotes.diagnostics.DebugLog
import com.vivenotes.platform.ChildJvm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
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
        val reports = listOf(first) + first.candidates.keys.filter { it != 0 }.map { runner.test(library, it) }
        reports.forEach { println("self-test: $it") }
        for (report in reports) {
            assertTrue(report.toString(), report.measured)
            assertTrue(report.toString(), report.agrees)
            assertEquals(first.candidates, report.candidates)
        }
        val beyond = first.candidates.keys.max() + 1
        assertEquals("no adapter past the candidates", GpuSelfTestReport(beyond, first.candidates), runner.test(library, beyond))
    }

    /**
     * Intel graphics on Linux, as on the Iris Xe laptop where Mesa read garbage: the self-test lists
     * each Intel card as left out, under its Dawn number, and runs nothing on it — asked for that
     * number, it measures nothing and fails nothing.
     */
    @Test
    fun intelGraphicsOnLinuxAreListedAsLeftOutAndNeverMeasured() = runBlocking {
        assumeTrue("Intel graphics are left out on Linux only", System.getProperty("os.name").startsWith("Linux"))
        val library = GpuRuntimeFixture.installedLibrary(temporary.root)
        val runner = ChildJvmGpuSelfTest()
        val first = runner.test(library, 0)
        assumeTrue("no Intel graphics here: $first", first.unsupported.isNotEmpty())
        println("self-test: $first")
        assertTrue(first.toString(), first.unsupported.values.all { it.vendorId == 0x8086 })
        assertTrue(first.toString(), first.candidates.values.none { it.vendorId == 0x8086 })
        assertTrue("one number, one list", first.candidates.keys.none { it in first.unsupported })
        for (adapter in first.unsupported.keys) {
            val report = runner.test(library, adapter)
            assertEquals(GpuSelfTestReport(adapter, first.candidates, unsupported = first.unsupported), report)
        }
    }

    /**
     * Dawn's numbers as this computer's Vulkan loader gives them, with every driver listed once and
     * then twice, as Flatpak's runtime lists them: the device each number opens — the loader names
     * it as it creates it — is the one [vulkanInDawnOrder] puts there, and the cards to test are the
     * same cards, each under its first number.
     */
    @Test
    fun everyDawnNumberOpensTheDeviceTheLoaderListPutsThereEvenWithEveryDriverListedTwice() {
        assumeTrue("Linux's Vulkan loader", System.getProperty("os.name").startsWith("Linux"))
        val library = GpuRuntimeFixture.installedLibrary(temporary.root)
        val manifests = Lavapipe.driverFolders
            .flatMap { folder -> File(folder).listFiles { file -> file.extension == "json" }.orEmpty().sorted() }
        assumeTrue("no Vulkan driver manifest here", manifests.isNotEmpty())
        val copies = temporary.newFolder("second-manifests")
        val twice = manifests + manifests.mapIndexed { index, manifest -> manifest.copyTo(File(copies, "$index-${manifest.name}")) }

        val single = DawnProbeRun.of(library, manifests, adapter = -1)
        val doubled = DawnProbeRun.of(library, twice, adapter = -1)
        assertEquals("each driver listed twice", single.adapters.size * 2, doubled.adapters.size)
        assertEquals(single.candidates.values.toList(), doubled.candidates.values.toList())
        for (adapter in doubled.candidates.keys) {
            val name = doubled.adapters[adapter]
            // Two cards of one model share a name; a name listed once per manifest is one card.
            if (doubled.adapters.count { it == name } == 2) {
                assertEquals("$name is tested under its first number", doubled.adapters.indexOf(name), adapter)
            }
        }
        if (doubled.devices == 0) {
            // A CI runner without a graphics card: ONNX Runtime finds none, so no session can name an adapter.
            println("ONNX Runtime lists no graphics card here; Dawn's adapters are not opened")
            return
        }
        for (adapter in doubled.adapters.indices) {
            val run = DawnProbeRun.of(library, twice, adapter)
            println("Dawn adapter $adapter: ${run.opened}")
            assertEquals(run.output.takeLast(4000), listOf(doubled.adapters[adapter]), run.opened)
        }
    }

    /** One [DawnAdapterProbe] process with the loader reading [manifests], and what it printed. */
    private class DawnProbeRun(val output: String) {
        val adapters: List<String> = output.lines().filter { it.startsWith("probe adapter ") }.map { it.substringAfter(": ") }
        val devices: Int = output.lines().first { it.startsWith("probe devices ") }.removePrefix("probe devices ").toInt()
        val candidates: Map<Int, GpuCandidate> = output.lines().first { it.startsWith("probe candidates ") }
            .removePrefix("probe candidates ").let { Json.decodeFromString(it) }

        /** The devices the loader created, by its name for them. */
        val opened: List<String> = Regex("Using \"([^\"]*)\" with driver").findAll(output).map { it.groupValues[1] }.toList()

        companion object {
            fun of(library: File, manifests: List<File>, adapter: Int): DawnProbeRun {
                val output = File.createTempFile("dawn-probe", ".log")
                try {
                    val builder = ProcessBuilder(ChildJvm.command(DawnAdapterProbe::class.java, "512m",
                        listOf(library.absolutePath, adapter.toString()))).redirectErrorStream(true).redirectOutput(output)
                    builder.environment()["VK_DRIVER_FILES"] = manifests.joinToString(File.pathSeparator)
                    builder.environment()["VK_LOADER_DEBUG"] = "driver"
                    val process = builder.start()
                    try {
                        assertTrue("the probe timed out", process.waitFor(60, TimeUnit.SECONDS))
                        val text = output.readText()
                        assertEquals(text.takeLast(4000), 0, process.exitValue())
                        return DawnProbeRun(text)
                    } finally {
                        process.destroyForcibly().waitFor()
                    }
                } finally {
                    output.delete()
                }
            }
        }
    }

    @Test
    fun theAcceleratorDecidesForThisComputerAndRunsTheDetectorOnTheCardItAdopts() {
        val library = GpuRuntimeFixture.installedLibrary(temporary.root)
        val text = runAccelerator(library)
        val verdict = text.lines().first { it.startsWith("probe verdict ") }
        if ("outcome=Faster" in verdict) {
            assertTrue(text.takeLast(6000), text.lines().any { it.startsWith("probe detector on the card ") })
        }
    }

    /**
     * A CI runner's Vulkan, lavapipe alone — on this computer too, whatever cards ONNX Runtime finds:
     * the processor's own Vulkan device is no card, so the verdict is that there is none (not that
     * the self-test failed), and the app keeps the processor.
     */
    @Test
    fun withLavapipeAloneTheAcceleratorFindsNoCardAndKeepsTheProcessor() {
        assumeTrue("lavapipe's manifest is not installed here", Lavapipe.manifests.isNotEmpty())
        val library = GpuRuntimeFixture.installedLibrary(temporary.root)
        val text = runAccelerator(library, Lavapipe::only)
        val verdict = text.lines().first { it.startsWith("probe verdict ") }
        assertTrue(verdict, "outcome=${GpuOutcome.NoGraphicsCard}," in verdict)
        assertTrue(text.takeLast(6000), text.lines().none { it.startsWith("probe detector on the card ") })
    }

    /** [GpuAcceleratorProbe] in a JVM of its own, set up by [configure]: what it printed, once it ended well. */
    private fun runAccelerator(library: File, configure: (ProcessBuilder) -> Unit = {}): String {
        val output = File(temporary.root, "accelerator.log")
        val builder = ProcessBuilder(ChildJvm.command(GpuAcceleratorProbe::class.java, "512m", listOf(library.absolutePath)))
            .directory(temporary.root).redirectErrorStream(true).redirectOutput(output)
        configure(builder)
        val process = builder.start()
        try {
            assertTrue("the accelerator's process timed out", process.waitFor(180, TimeUnit.SECONDS))
            val text = output.readText()
            text.lines().filter { it.startsWith("probe ") || "[ai]" in it }.forEach(::println)
            assertEquals(text.takeLast(6000), 0, process.exitValue())
            assertTrue(text.takeLast(6000), text.lines().any { it.startsWith("probe verdict ") })
            assertTrue(text.takeLast(6000), "probe done" in text.lines())
            return text
        } finally {
            process.destroyForcibly().waitFor()
        }
    }
}

/**
 * Dawn's adapters as the self-test numbers them, in a JVM of its own: the loader's devices in
 * Dawn's order, how many devices the plugin lists, and the cards to test, then — when the argument
 * names an adapter and the plugin has a device to name it with — a session on that adapter, which
 * makes the loader name the device it creates when `VK_LOADER_DEBUG` asks it to.
 */
object DawnAdapterProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        val adapter = args[1].toInt()
        val environment = OrtEnvironment.getEnvironment()
        environment.registerExecutionProviderLibrary(AiModelCatalog.GPU_RUNTIME_PROVIDER, File(args[0]).absolutePath)
        val devices = environment.epDevices.filter {
            it.epName == AiModelCatalog.GPU_RUNTIME_PROVIDER && it.device.type == OrtHardwareDevice.OrtHardwareDeviceType.GPU
        }
        val vulkan = vulkanInDawnOrder(checkNotNull(VulkanDevices.list()) { "the Vulkan loader lists nothing" })
        vulkan.forEachIndexed { index, device -> println("probe adapter $index: ${device.name}") }
        println("probe devices ${devices.size}")
        println("probe candidates " + Json.encodeToString(dawnCandidates(devices, OrtEpDevice::candidate)))
        if (adapter in vulkan.indices && devices.isNotEmpty()) {
            val model = checkNotNull(BundledModelFiles.Classpath.open(AiModelCatalog.DETECTION_MODEL.fileName)).use { it.readBytes() }
            OrtSession.SessionOptions().use { options ->
                options.addExecutionProvider(listOf(devices.first()), mapOf(ADAPTER_OPTION to adapter.toString()))
                environment.createSession(model, options).use { session ->
                    OnnxTensor.createTensor(environment, FloatBuffer.allocate(3 * 64 * 64), longArrayOf(1, 3, 64, 64)).use { input ->
                        session.run(mapOf(session.inputNames.first() to input)).close()
                    }
                }
            }
        }
        System.out.flush()
        // As the self-test: skip the drivers' teardown.
        Runtime.getRuntime().halt(0)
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
