package com.vivenotes.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtEpDevice
import ai.onnxruntime.OrtHardwareDevice
import ai.onnxruntime.OrtSession
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream
import java.nio.FloatBuffer
import java.util.Random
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
 * the number Dawn gives its adapter ([dawnCandidates]). When [adapter] could be measured: the
 * detector's median time on the processor and on the card, the card's first run (shader
 * compilation included), and the largest difference between the two outputs. [error] says why it
 * could not.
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
) {
    /** Both times taken and the outputs compared. */
    val measured: Boolean get() = processorMillis != null && graphicsMillis != null && difference != null

    /** Whether the card computed what the processor computed. */
    val agrees: Boolean get() = measured && difference!! <= GPU_MAX_DIFFERENCE

    /** How many times faster the card ran the detector than the processor. */
    val speedup: Double? get() = if (measured && graphicsMillis!! > 0.0) processorMillis!! / graphicsMillis else null
}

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
 * The self-test, in a process of its own: [GpuSelfTestRunner] starts one per adapter, so a driver
 * that crashes or hangs costs that process and nothing else.
 *
 * It registers the plugin, lists the cards ([dawnCandidates]), and — when the adapter the arguments
 * name is one of them — times the bundled PP-OCRv6 detector on a fixed input, first on the
 * processor as the app runs it (all optimizations, the engine's threads), then on that adapter.
 * Its one line of output on stdout is the report, behind [REPORT]; everything else this process or
 * its native libraries print goes to stderr.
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
        val candidates = dawnCandidates(devices, OrtEpDevice::candidate)
        if (adapter !in candidates) return GpuSelfTestReport(adapter, candidates)
        val model = checkNotNull(BundledModelFiles.Classpath.open(AiModelCatalog.DETECTION_MODEL.fileName)) {
            "the detector is not bundled"
        }.use { it.readBytes() }
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(input()), INPUT_SHAPE).use { input ->
            val processor = time(environment, model, input) {}
            val graphics = time(environment, model, input) {
                addExecutionProvider(listOf(devices.first()), mapOf(ADAPTER_OPTION to adapter.toString()))
            }
            return GpuSelfTestReport(
                adapter = adapter,
                candidates = candidates,
                processorMillis = processor.median,
                graphicsMillis = graphics.median,
                firstRunMillis = graphics.first,
                difference = largestDifference(processor.output, graphics.output),
            )
        }
    }

    private class Timing(val first: Double, val median: Double, val output: FloatArray)

    /**
     * The detector's first run, then the median of [RUNS] after one more to warm up, and its
     * output. The first is apart because a card compiles its shaders then; the output is copied
     * out after the timed runs, so they time the model and nothing else.
     */
    private fun time(environment: OrtEnvironment, model: ByteArray, input: OnnxTensor,
        configure: OrtSession.SessionOptions.() -> Unit): Timing =
        OrtSession.SessionOptions().use { options ->
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            options.setIntraOpNumThreads(OnnxInkRecognitionEngine.INFERENCE_THREADS)
            options.configure()
            environment.createSession(model, options).use { session ->
                val feed = mapOf(session.inputNames.first() to input)
                fun millis(block: () -> Unit): Double {
                    val start = System.nanoTime()
                    block()
                    return (System.nanoTime() - start) / 1e6
                }
                val first = millis { session.run(feed).close() }
                session.run(feed).close()
                val runs = DoubleArray(RUNS) { millis { session.run(feed).close() } }.sorted()
                val output = session.run(feed).use { result ->
                    (result[0] as OnnxTensor).floatBuffer.let { buffer -> FloatArray(buffer.remaining()).also { buffer.get(it) } }
                }
                Timing(first, runs[RUNS / 2], output)
            }
        }

    /** A fixed picture-sized input, the same on every run and every computer. */
    private fun input(): FloatArray {
        val random = Random(INPUT_SEED)
        return FloatArray((INPUT_SHAPE[1] * INPUT_SHAPE[2] * INPUT_SHAPE[3]).toInt()) { random.nextFloat() * 2f - 1f }
    }

    private fun largestDifference(expected: FloatArray, actual: FloatArray): Double {
        if (expected.size != actual.size) return Double.POSITIVE_INFINITY
        var largest = 0.0
        for (index in expected.indices) {
            val difference = abs(expected[index] - actual[index]).toDouble()
            if (difference.isNaN()) return Double.POSITIVE_INFINITY
            largest = max(largest, difference)
        }
        return largest
    }

    private const val RUNS = 5
    private const val INPUT_SEED = 1L

    /** A picture the detector sees at the app's 960-pixel limit, 704 × 960 as both sides round to 32. */
    private val INPUT_SHAPE = longArrayOf(1, 3, 704, 960)
}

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
