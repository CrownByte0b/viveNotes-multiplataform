package com.vivenotes.ai

/**
 * What "Give me the best" reads about this computer, when it is pressed and never before: memory,
 * the processor the formula models run on, and the graphics devices PaddleOCR-VL could run on.
 */
data class HardwareReport(
    val memoryBytes: Long,
    val processor: ProcessorInfo,
    val graphics: List<GraphicsDevice>,
)

/**
 * The processor: its name where the system gives one, its physical [cores] where they can be
 * counted, and the [threads] the app may run on.
 */
data class ProcessorInfo(val name: String?, val cores: Int?, val threads: Int)

/**
 * One graphics device: its name, the memory it has of its own — a card's VRAM, or the share an
 * integrated GPU reserves — or null where the system does not say, and whether it is a virtual
 * machine's or a software adapter, which nothing runs on usefully.
 */
data class GraphicsDevice(val name: String, val memoryBytes: Long?, val virtual: Boolean = false)

/** What "Give me the best" recommends: a Math model, and the device PaddleOCR-VL would run on, if any. */
data class ModelRecommendation(val math: FormulaEngine, val pictureReaderDevice: GraphicsDevice?)

/**
 * The best models for [report].
 *
 * Math runs on the processor — ONNX Runtime's CPU build, four threads to a reading — so the
 * processor and memory decide it. UniMERNet Small reads handwriting best (77 of 88 against
 * UniMERNet-T's 66) and needs [SMALL_MIN_MEMORY_BYTES] and [SMALL_MIN_THREADS]; any machine short
 * of either gets UniMERNet-T, which costs about half as much. Base and FormulaNet-S read the
 * handwriting corpus worse than both, so they are never recommended.
 *
 * PaddleOCR-VL runs on the graphics card, so the graphics device decides it: the real device with
 * the most memory of its own, if that is at least [PICTURE_READER_MIN_GRAPHICS_MEMORY_BYTES], an
 * 8 GB card. Integrated graphics reserve a few hundred megabytes and fall short by themselves; a device that
 * does not say how much it has is not counted on. [pictureReaderOffered] is false where the
 * platform has no PaddleOCR-VL to download.
 */
fun recommendModels(report: HardwareReport, pictureReaderOffered: Boolean): ModelRecommendation {
    val smallRunsWell = report.memoryBytes >= SMALL_MIN_MEMORY_BYTES && report.processor.threads >= SMALL_MIN_THREADS
    return ModelRecommendation(
        math = if (smallRunsWell) FormulaEngine.UniMerNetSmall else FormulaEngine.UniMerNetTiny,
        pictureReaderDevice = report.bestGraphics
            ?.takeIf { pictureReaderOffered && !it.virtual && (it.memoryBytes ?: 0L) >= PICTURE_READER_MIN_GRAPHICS_MEMORY_BYTES },
    )
}

/** The device worth naming: the real one with the most memory of its own, else the first there is. */
val HardwareReport.bestGraphics: GraphicsDevice?
    get() = graphics.filterNot { it.virtual }.maxByOrNull { it.memoryBytes ?: -1L } ?: graphics.firstOrNull()

/**
 * UniMERNet Small peaks at about 440 MB loaded and reading, measured on desktop x86-64. A machine
 * sold with 4 GB reports a little less than that, so the floor sits under it: 4 GB passes, 3 GB
 * does not.
 */
internal const val SMALL_MIN_MEMORY_BYTES = 3_584L * 1024 * 1024

/** The threads ONNX Runtime spreads each formula reading over (`OnnxInkRecognitionEngine`). */
internal const val SMALL_MIN_THREADS = 4

/**
 * The graphics card PaddleOCR-VL is recommended for, as cards are sold: 8 GB. Reading four pictures
 * at once, as the app does, its server peaks at 5.4 GB ([PictureReaderModel.PEAK_GRAPHICS_MEMORY_BYTES]),
 * beside the few hundred megabytes the desktop itself keeps there — more than a 6 GB card has.
 */
internal const val PICTURE_READER_GRAPHICS_GIGABYTES = 8

/**
 * An 8 GB card reports a little less than 8 GiB (`nvidia-smi` gives 8188 MiB for some), so the
 * floor sits half a gigabyte under it: 8 GB cards pass, 6 GB ones do not.
 */
internal const val PICTURE_READER_MIN_GRAPHICS_MEMORY_BYTES = (PICTURE_READER_GRAPHICS_GIGABYTES * 1024L - 512) * 1024 * 1024
