package com.vivenotes.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtEpDevice
import ai.onnxruntime.OrtHardwareDevice
import ai.onnxruntime.OrtSession
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import multiplataform_vive.shared.generated.resources.Res
import org.jetbrains.skia.Color
import org.jetbrains.skia.Data
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.max

/**
 * One graphics device the WebGPU plugin lists: its PCI vendor and device numbers, whether ONNX
 * Runtime calls it discrete, and its PCI slot where the system gives one (Linux).
 */
@Serializable
internal data class GpuCandidate(val vendorId: Int, val deviceId: Int, val discrete: Boolean, val pciSlot: String? = null)

/**
 * What one self-test process found. [candidates] are the graphics devices worth testing, each under
 * the number Dawn gives its adapter ([dawnCandidates]); [unsupported] are the ones the app leaves
 * alone on this system ([leftOut]), under theirs. When [adapter] could be measured: the detector's
 * median time on the processor and on the card, the card's first run (shader compilation
 * included), and the largest difference between the processor's output and any of the card's
 * runs. [error] says why it could not.
 */
@Serializable
internal data class GpuSelfTestReport(
    val adapter: Int,
    val candidates: Map<Int, GpuCandidate> = emptyMap(),
    val processorMillis: Double? = null,
    val graphicsMillis: Double? = null,
    val firstRunMillis: Double? = null,
    val difference: Double? = null,
    val error: String? = null,
    val unsupported: Map<Int, GpuCandidate> = emptyMap(),
) {
    /** Both times taken and the outputs compared. */
    val measured: Boolean get() = processorMillis != null && graphicsMillis != null && difference != null

    /** Whether the card computed what the processor computed. */
    val agrees: Boolean get() = measured && difference!! <= GPU_MAX_DIFFERENCE

    /** How many times faster the card ran the detector than the processor. */
    val speedup: Double? get() = if (measured && graphicsMillis!! > 0.0) processorMillis!! / graphicsMillis else null

    /** Whether this process would have the card adopted: it computed the same, at least [GPU_MIN_SPEEDUP] times as fast. */
    val adoptable: Boolean get() = agrees && (speedup ?: 0.0) >= GPU_MIN_SPEEDUP
}

/**
 * Whether the app leaves this card alone here, never testing or using it: Intel graphics on Linux.
 * Mesa's Intel Vulkan driver does not keep to the barriers between Dawn's dispatches there: on an
 * Iris Xe (Tiger Lake, Mesa 26.2.8, the i915 kernel driver) a dispatch now and then read what the
 * one before had not finished writing, so pictures read as nothing or as garbage, and layouts lost
 * regions, in every process the card was used in. Vulkan's synchronization validation found Dawn's
 * barriers sound, and Mesa's `INTEL_DEBUG=stall` made every reading right. Long runs on that card
 * were also reset by the kernel when the desktop needed it, and it ran the detector only 1.4 times
 * as fast as the processor. Windows has Intel's own driver, which this does not judge.
 */
internal fun GpuCandidate.leftOut(linux: Boolean): Boolean = linux && vendorId == INTEL

/** [listed] split into the cards worth testing here and those the app leaves alone ([leftOut]), each under its Dawn number. */
internal fun testableCards(listed: Map<Int, GpuCandidate>, linux: Boolean): Pair<Map<Int, GpuCandidate>, Map<Int, GpuCandidate>> =
    listed.filterValues { !it.leftOut(linux) } to listed.filterValues { it.leftOut(linux) }

/** Why [leftOut] cards are left alone, for the debug log. */
internal const val LEFT_OUT_REASON = "Intel graphics on Linux compute wrong results"

private const val INTEL = 0x8086

/**
 * The graphics devices worth a self-test, each under the number Dawn gives its adapter for ONNX
 * Runtime's high-performance request. Dawn's numbering is the only way to pick an adapter (the
 * plugin's `adapterIndex`), and the plugin never says which card a number is, so this is what does:
 * on Linux from the Vulkan loader Dawn asks ([vulkanCandidates]), elsewhere — or where the loader
 * cannot be asked — from ONNX Runtime's own list ([inDawnOrder]). The self-test's times are each
 * adapter's own whatever its name.
 */
internal fun <T> dawnCandidates(
    devices: List<T>,
    candidate: (T) -> GpuCandidate,
    vulkan: () -> List<VulkanDevice>? = ::linuxVulkanDevices,
): Map<Int, GpuCandidate> {
    if (devices.isEmpty()) return emptyMap()
    vulkan()?.let { return vulkanCandidates(it) }
    return inDawnOrder(devices, candidate).withIndex().associate { (adapter, device) -> adapter to candidate(device) }
}

private fun linuxVulkanDevices(): List<VulkanDevice>? =
    if (System.getProperty("os.name").startsWith("Linux", ignoreCase = true) &&
        System.getProperty("os.arch") in setOf("amd64", "x86_64", "aarch64")) VulkanDevices.list() else null

/**
 * Dawn's adapters on Linux, numbered as Dawn numbers them ([vulkanInDawnOrder]). Worth testing are
 * the hardware cards, each once, under the first number it has: the loader lists a driver once for
 * every manifest it finds, so in Flatpak's runtime — and on a system with a driver's manifest in
 * two folders — every card comes twice. Processors (lavapipe), virtual GPUs and
 * [SOFTWARE_OR_VIRTUAL_VENDORS] are left out. Without slots, two cards of one model count as one.
 */
internal fun vulkanCandidates(devices: List<VulkanDevice>): Map<Int, GpuCandidate> =
    vulkanInDawnOrder(devices).withIndex()
        .filter { (_, device) ->
            device.type != VulkanDevice.CPU && device.type != VulkanDevice.VIRTUAL && device.vendorId !in SOFTWARE_OR_VIRTUAL_VENDORS
        }
        .map { (adapter, device) ->
            adapter to GpuCandidate(device.vendorId, device.deviceId, device.type == VulkanDevice.DISCRETE, device.pciSlot)
        }
        .distinctBy { (_, candidate) -> candidate }
        .toMap()

/**
 * The loader's [devices] in the order Dawn numbers its adapters for a high-performance request:
 * discrete cards, then integrated ones, then processors, then the rest, the loader's order standing
 * within each (Dawn's sort is stable). Checked against the plugin's own pick on an RTX 4080 SUPER
 * with a Radeon 610M, on the host, with every driver listed twice, and in the Flatpak sandbox.
 */
internal fun vulkanInDawnOrder(devices: List<VulkanDevice>): List<VulkanDevice> = devices.sortedBy { dawnTypeRank(it.type) }

/** Dawn's rank for an adapter of a Vulkan device type, high performance asked: lower comes first. */
private fun dawnTypeRank(type: Int): Int = when (type) {
    VulkanDevice.DISCRETE -> 0
    VulkanDevice.INTEGRATED -> 1
    VulkanDevice.CPU -> 2
    else -> 3
}

/**
 * ONNX Runtime's graphics devices in the order Dawn numbers its adapters, where the Vulkan loader
 * cannot be asked (Windows): discrete cards first, then the rest, each group in PCI slot order
 * where the system gives slots and in [candidate]'s order where it does not. It assumes one Dawn
 * adapter per card, which a card listed twice breaks.
 *
 * Software and virtual machines' adapters are left out: Microsoft's (WARP, the Basic Render Driver,
 * Hyper-V), virtio, QEMU's and Bochs's, VMware's, QXL, VirtualBox's and Cirrus's. Dawn's own
 * software adapters — Mesa's lavapipe, SwiftShader — are no PCI device, so ONNX Runtime does not
 * list them, and Dawn numbers them after every hardware adapter. Two discrete cards of different
 * models could swap names here, because Dawn orders them as the system does.
 */
internal fun <T> inDawnOrder(devices: List<T>, candidate: (T) -> GpuCandidate): List<T> =
    devices.filterNot { candidate(it).vendorId in SOFTWARE_OR_VIRTUAL_VENDORS }
        .sortedWith(compareBy({ !candidate(it).discrete }, { candidate(it).pciSlot.orEmpty() }))

/**
 * The self-test, in a process of its own: [GpuSelfTestRunner] starts one per adapter, and more for
 * a card it would adopt, so a driver that crashes or hangs costs that process and nothing else.
 *
 * It registers the plugin, lists the cards ([dawnCandidates]) and leaves out those the app does not
 * use here ([leftOut]). When the adapter the arguments name is one of the rest, it times the
 * bundled PP-OCRv6 detector on a fixed picture of printed text ([selfTestInput]), first on the
 * processor as the app runs it (all optimizations, the engine's threads), then on that adapter,
 * holding every one of the card's runs against the processor's output. Its one line of output on
 * stdout is the report, behind [REPORT]; everything else this process or its native libraries
 * print goes to stderr.
 */
internal object GpuSelfTest {
    /** What the report's line starts with: a native library that writes to stdout cannot pass for it. */
    const val REPORT = "vivenotes-gpu-self-test "

    /** `<plugin library> <adapter>` */
    @JvmStatic
    fun main(args: Array<String>) {
        val protocol = PrintStream(FileOutputStream(FileDescriptor.out), true, Charsets.UTF_8)
        System.setOut(System.err)
        val adapter = args.getOrNull(1)?.toIntOrNull() ?: -1
        val report = try {
            measure(File(args[0]), adapter)
        } catch (failure: Throwable) {
            GpuSelfTestReport(adapter, error = failure.summary())
        }
        protocol.println(REPORT + Json.encodeToString(report))
        protocol.flush()
        // Nothing is left to keep: skip the driver's teardown, which is where some of them crash.
        Runtime.getRuntime().halt(0)
    }

    internal fun measure(library: File, adapter: Int): GpuSelfTestReport {
        val environment = OrtEnvironment.getEnvironment()
        environment.registerExecutionProviderLibrary(AiModelCatalog.GPU_RUNTIME_PROVIDER, library.absolutePath)
        val devices = environment.epDevices.filter {
            it.epName == AiModelCatalog.GPU_RUNTIME_PROVIDER && it.device.type == OrtHardwareDevice.OrtHardwareDeviceType.GPU
        }
        val linux = System.getProperty("os.name").startsWith("Linux", ignoreCase = true)
        val (candidates, unsupported) = testableCards(dawnCandidates(devices, OrtEpDevice::candidate), linux)
        if (adapter !in candidates) return GpuSelfTestReport(adapter, candidates, unsupported = unsupported)
        val model = checkNotNull(BundledModelFiles.Classpath.open(AiModelCatalog.DETECTION_MODEL.fileName)) {
            "the detector is not bundled"
        }.use { it.readBytes() }
        val picture = selfTestInput()
        val shape = longArrayOf(1, 3, picture.height.toLong(), picture.width.toLong())
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(picture.values), shape).use { input ->
            val processor = time(environment, model, input, reference = null) {}
            val graphics = time(environment, model, input, reference = processor.output) {
                addExecutionProvider(listOf(devices.first()), mapOf(ADAPTER_OPTION to adapter.toString()))
            }
            return GpuSelfTestReport(
                adapter = adapter,
                candidates = candidates,
                processorMillis = processor.median,
                graphicsMillis = graphics.median,
                firstRunMillis = graphics.first,
                difference = graphics.difference,
                unsupported = unsupported,
            )
        }
    }

    private fun time(environment: OrtEnvironment, model: ByteArray, input: OnnxTensor, reference: FloatArray?,
        configure: OrtSession.SessionOptions.() -> Unit): SelfTestTiming =
        OrtSession.SessionOptions().use { options ->
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            options.setIntraOpNumThreads(OnnxInkRecognitionEngine.INFERENCE_THREADS)
            options.configure()
            environment.createSession(model, options).use { session ->
                val feed = mapOf(session.inputNames.first() to input)
                timeRuns(reference) {
                    val start = System.nanoTime()
                    session.run(feed).use { result ->
                        val millis = (System.nanoTime() - start) / 1e6
                        millis to (result[0] as OnnxTensor).floatBuffer.let { buffer -> FloatArray(buffer.remaining()).also { buffer.get(it) } }
                    }
                }
            }
        }
}

/**
 * One model's runs in a self-test: the first one's time, the median of the timed ones, the last
 * output, and the largest difference any run's output made from the reference.
 */
internal class SelfTestTiming(val first: Double, val median: Double, val output: FloatArray, val difference: Double)

/**
 * Times [run] — which runs the model once and gives its time and output — as the self-test does:
 * a first run, apart because a card compiles its shaders then, one more to warm up, then the median
 * of [SELF_TEST_RUNS]. Every run's output is held against [reference], the first and the warm-up
 * too: a card can compute wrong now and then, and an Iris Xe on Mesa got a first run wrong and the
 * rest right. [run] reads its output after taking its time, so the times are the model's alone.
 */
internal fun timeRuns(reference: FloatArray?, run: () -> Pair<Double, FloatArray>): SelfTestTiming {
    var output = FloatArray(0)
    var difference = 0.0
    fun once(): Double {
        val (millis, values) = run()
        output = values
        if (reference != null) difference = max(difference, largestDifference(reference, values))
        return millis
    }
    val first = once()
    once()
    val runs = DoubleArray(SELF_TEST_RUNS) { once() }.sorted()
    return SelfTestTiming(first, runs[SELF_TEST_RUNS / 2], output, difference)
}

internal const val SELF_TEST_RUNS = 5

/** The largest difference between two outputs; a different size or a NaN is an infinite one. */
internal fun largestDifference(expected: FloatArray, actual: FloatArray): Double {
    if (expected.size != actual.size) return Double.POSITIVE_INFINITY
    var largest = 0.0
    for (index in expected.indices) {
        val difference = abs(expected[index] - actual[index]).toDouble()
        if (difference.isNaN()) return Double.POSITIVE_INFINITY
        largest = max(largest, difference)
    }
    return largest
}

/**
 * What the self-test's detector reads: [selfTestPicture], prepared as the engine prepares a picture
 * ([preprocessDetection]). Printed text, not noise: on noise the detector finds nothing anywhere,
 * so a card that got the layers wrong could still agree — an Iris Xe on Mesa did, to 1.4e-6, in
 * processes where it then read no text at all.
 */
internal fun selfTestInput(): DetectionTensor = selfTestPicture().use { picture ->
    preprocessDetection(picture, channelOrder = DetectionChannelOrder.Bgr)
}

/**
 * Lines of printed text in several sizes, black on white, 960 × 704 as the detector sees a picture
 * at the app's 960-pixel limit. They are drawn with the app's own Inter, so every computer sees the
 * same picture whatever fonts it has.
 */
internal fun selfTestPicture(): Image {
    val bytes = runBlocking { Res.readBytes("font/inter.ttf") }
    val typeface = checkNotNull(Data.makeFromBytes(bytes).use { FontMgr.default.makeFromData(it) }) { "Skia cannot read the bundled Inter" }
    return typeface.use {
        Paint().use { paint ->
            paint.color = Color.BLACK
            paint.isAntiAlias = true
            raster(SELF_TEST_WIDTH, SELF_TEST_HEIGHT) { canvas ->
                canvas.clear(Color.WHITE)
                var baseline = 64f
                SELF_TEST_LINES.forEach { (size, text) ->
                    Font(typeface, size).use { font -> canvas.drawString(text, 48f, baseline, font, paint) }
                    baseline += size * 1.6f
                }
            }
        }
    }
}

private const val SELF_TEST_WIDTH = 960
private const val SELF_TEST_HEIGHT = 704

/** The self-test picture's lines and their sizes in pixels. */
internal val SELF_TEST_LINES = listOf(
    48f to "Notes from the graphics card",
    30f to "The detector reads this page on the processor",
    30f to "and on the card, and every run has to agree",
    30f to "with the processor's, in every process.",
    36f to "Lists, 2026-12-03, 14:05",
    24f to "1. Printed lines of different sizes and widths",
    24f to "2. Digits 0123456789 and punctuation: (a, b); c!",
    24f to "3. Short words: on, in, of, to, at, by, up, so",
    36f to "Known issue",
    30f to "Search covers pictures",
)

/**
 * The plugin option that picks Dawn's adapter. Passing a device does not, in plugin 0.6.0: with
 * this option set, a session runs on the adapter it names whichever of the plugin's devices it was
 * given, so sessions are given the first.
 */
internal const val ADAPTER_OPTION = "adapterIndex"

/**
 * How far the card's detector probabilities may stray from the processor's. WebGPU matched the
 * processor within 2.1e-5 in `benchmarks/onnx-gpu/`; a card that strays further than this computes
 * something else, and a threshold of 0.2 would read different lines.
 */
internal const val GPU_MAX_DIFFERENCE = 0.01

/**
 * PCI vendors whose graphics devices are software or a virtual machine's: Microsoft (WARP, Basic
 * Render Driver, Hyper-V), Red Hat's virtio, QEMU/Bochs, VMware, Red Hat's QXL, VirtualBox, Cirrus.
 */
private val SOFTWARE_OR_VIRTUAL_VENDORS = setOf(0x1414, 0x1af4, 0x1234, 0x15ad, 0x1b36, 0x80ee, 0x1013)

internal fun OrtEpDevice.candidate(): GpuCandidate = GpuCandidate(
    vendorId = device.vendorId,
    deviceId = device.deviceId,
    discrete = device.metadata["Discrete"] == "1",
    pciSlot = device.metadata["pci_bus_id"]?.lowercase(),
)

/** A failure in one line, for the report and the debug log: the type and the start of its message. */
internal fun Throwable.summary(): String =
    "${this::class.simpleName}: ${message.orEmpty().replace('\n', ' ').replace('\r', ' ').take(300)}"
