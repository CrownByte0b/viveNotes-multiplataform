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
 * integrated GPU reserves — or null where the system does not say, whether it is a virtual
 * machine's or a software adapter, which nothing runs on usefully, and whether it is [discrete]: a
 * graphics card of its own, not graphics built into the processor that share the computer's
 * memory. A device the system does not say that of is not counted as a card.
 */
data class GraphicsDevice(
    val name: String,
    val memoryBytes: Long?,
    val virtual: Boolean = false,
    val discrete: Boolean = false,
)

/**
 * What a model asks of a computer, as a spec sheet writes it: [memoryGigabytes] of memory and
 * [threads] processor threads, and for a model that runs on the graphics card, a card of its own —
 * never graphics built into the processor — with [graphicsGigabytes] of its own memory. Gigabytes
 * are counted as computers and cards are sold; [soldAs] says what such a machine reports.
 */
data class MachineSpec(val memoryGigabytes: Int, val threads: Int, val graphicsGigabytes: Int? = null)

/** The least a model runs on at all, and what it runs well on. */
data class ModelRequirements(val minimum: MachineSpec, val good: MachineSpec)

/** What "Give me the best" recommends: one model, the one that best fits this computer. */
sealed interface ModelRecommendation {
    /** A Math model, which runs on the processor. */
    data class Math(val engine: FormulaEngine) : ModelRecommendation

    /** PaddleOCR-VL, on [device], the graphics card it would run on. */
    data class PictureReader(val device: GraphicsDevice) : ModelRecommendation
}

/**
 * The one model that best fits [report]: the largest this computer runs well — it meets the
 * model's [ModelRequirements.good] — else the largest it runs at all — its minimum — else
 * UniMERNet-T, which asks the least.
 *
 * Largest first: PaddleOCR-VL, where [pictureReaderOffered] (false where the platform has none to
 * download), then UniMERNet Base, Small and T. PaddleOCR-VL reads whole pictures, formulas
 * included, on the graphics card, so a computer that runs it well is recommended it alone, and the
 * Math model in use stays as it is. The Math models rank by size, Base first, as chosen for this
 * button (2026-12-03), although Base reads handwriting worse than Small. FormulaNet-S is never
 * recommended: it is the model for matrices rather than a size of UniMERNet.
 *
 * A graphics card that does not say how much memory it has is not counted on here.
 */
fun recommendModel(report: HardwareReport, pictureReaderOffered: Boolean): ModelRecommendation {
    for (level in listOf<(ModelRequirements) -> MachineSpec>({ it.good }, { it.minimum })) {
        if (pictureReaderOffered) {
            val spec = level(PictureReaderModel.requirements)
            val card = report.cardFor(spec)
            if (card != null && report.meets(spec)) return ModelRecommendation.PictureReader(card)
        }
        RECOMMENDED_MATH.firstOrNull { report.meets(level(it.requirements)) }?.let { return ModelRecommendation.Math(it) }
    }
    return ModelRecommendation.Math(FormulaEngine.UniMerNetTiny)
}

/** The Math models "Give me the best" picks from, largest first. */
private val RECOMMENDED_MATH = listOf(FormulaEngine.UniMerNetBase, FormulaEngine.UniMerNetSmall, FormulaEngine.UniMerNetTiny)

/**
 * Whether PaddleOCR-VL is offered for download on this computer: it meets the model's minimum,
 * which above all asks for a graphics card of its own, so never on integrated graphics alone. A
 * card that does not say how much memory it has counts here — a Flatpak cannot ask NVIDIA's — since
 * only a figure is missing.
 */
fun pictureReaderRunsOn(report: HardwareReport): Boolean =
    report.meets(PictureReaderModel.requirements.minimum, unknownCardMemory = true)

/**
 * Whether this computer has a graphics card of its own: not only graphics built into the
 * processor, nor a virtual machine's adapter. Its memory does not matter here.
 */
val HardwareReport.hasCardOfItsOwn: Boolean
    get() = graphics.any { it.discrete && !it.virtual }

/**
 * Whether this computer has [spec]: its memory, its threads and, where it asks for one, its
 * graphics card ([cardFor]). [unknownCardMemory] lets a card that does not say how much memory it
 * has count.
 */
fun HardwareReport.meets(spec: MachineSpec, unknownCardMemory: Boolean = false): Boolean =
    memoryBytes >= soldAs(spec.memoryGigabytes) && processor.threads >= spec.threads &&
        (spec.graphicsGigabytes == null || cardFor(spec, unknownCardMemory) != null)

/**
 * The graphics card [spec] asks for: a real card of its own with at least
 * [MachineSpec.graphicsGigabytes] of its own memory, the one with the most where several have it.
 * Null where none has, or where [spec] asks for no card. A card that does not say how much memory
 * it has counts only with [unknownMemory].
 */
fun HardwareReport.cardFor(spec: MachineSpec, unknownMemory: Boolean = false): GraphicsDevice? {
    val gigabytes = spec.graphicsGigabytes ?: return null
    return graphics
        .filter { it.discrete && !it.virtual }
        .filter { card -> card.memoryBytes?.let { it >= soldAs(gigabytes) } ?: unknownMemory }
        .maxByOrNull { it.memoryBytes ?: -1L }
}

/**
 * The least a computer or graphics card sold with [gigabytes] GB reports: 85% of it. A computer's
 * own figure leaves out what its firmware and integrated graphics keep — this desktop's 32 GB reads
 * 30.5 — and a card's leaves out a little too (some 8 GB GeForces report 8188 MiB), while the next
 * size down that is sold is three quarters of it or less: 3 GB under 4, 6 under 8, 12 under 16.
 */
internal fun soldAs(gigabytes: Int): Long = gigabytes * GIBIBYTE * 85 / 100

private const val GIBIBYTE = 1024L * 1024 * 1024
