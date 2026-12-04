package com.vivenotes.ai

import com.vivenotes.localization.Strings

/**
 * Which graph turns a formula bitmap into LaTeX. Listed best first, which is the order the Models
 * pane shows them in and the order [formulaEngineInUse] falls back through.
 *
 * `simulations/formula-models` in the Android repository measured both on its Recognition Test page.
 * UniMERNet-T read ordinary handwriting exactly more often, 66 of 88 rasters against 54. It never
 * read the handwritten matrix, which FormulaNet-S read 9 times in 11. Both stay installable, and the
 * user picks. The desktop Small export read 77/88 at stem 4 on the same corpus, so it is preferred
 * when installed. Tiny stays available as a smaller download, and explicit choices are retained.
 * UniMERNet Base, the largest, read only 44/88 at stem 4 (43 at 3, 37 at 6) on that corpus, below
 * every other model, so it comes last: it reads only when it is chosen or nothing else is installed.
 *
 * [stemPx] is the stroke width each model was measured best at, stated in the 384-square frame
 * [recognitionStemSize] uses for every width. That frame is only the yardstick — UniMERNet's own
 * input is 192×672 — so the two numbers compare directly. FormulaNet-S wants 10 px; UniMERNet-T was
 * exact on 66/88 at 3–4 px, 65 at 6 and 55 at 10, so drawing for one model starves the other.
 *
 * The rest is what "Give me the best" shows about a model, as Android measured it for the same
 * releases the desktop downloads:
 *
 * - [parameterMillions] were counted from the published graphs, leaving out quantization scales and
 *   zero points: 107.5 M, 202.6 M and 325.3 M for UniMERNet-T, Small and Base, which UniMERNet
 *   publishes as 107, 202 and 325. FormulaNet-S's one graph holds 57.9 M.
 * - [weights] is how they are stored. The UniMERNets are 8-bit in MatMul and Gather, with float
 *   convolutions; FormulaNet-S is float throughout, which is why it is the largest download per
 *   parameter.
 * - [peakMemoryBytes] is peak process memory loaded and reading a formula, measured on desktop
 *   x86-64 with ONNX Runtime 1.27.0: about 270 MB for T and 440 MB for Small (Android's
 *   `simulations/formula-models`), 719 MiB for Base and about 674 MB for FormulaNet-S.
 *
 * [requirements] is what each asks of the computer, which "Give me the best" picks by:
 *
 * - Memory follows the peak. The minimum is the smallest of 4, 8 and 16 GB that the peak is at
 *   most an eighth of, and good the smallest it is at most a sixteenth of, leaving the rest to the
 *   system, the app and whatever else is open: T and Small ask 4 and 8 GB, FormulaNet-S and Base
 *   8 and 16 GB.
 * - Threads: ONNX Runtime reads a formula on four (`OnnxInkRecognitionEngine.INFERENCE_THREADS`),
 *   so four is the minimum; T, half Small's work, still runs on two. A T or Small reading is over
 *   quickly enough that four are good for them too. FormulaNet-S and Base read longer, so good
 *   leaves the app as many threads again while they do: eight.
 */
enum class FormulaEngine(
    val stemPx: Float,
    val parameterMillions: Int,
    val weights: WeightFormat,
    val peakMemoryBytes: Long,
    val requirements: ModelRequirements,
) {
    UniMerNetSmall(UNIMERNET_STEM_PX, 202, WeightFormat.Int8, 440_000_000L,
        ModelRequirements(minimum = MachineSpec(memoryGigabytes = 4, threads = 4), good = MachineSpec(memoryGigabytes = 8, threads = 4))),
    UniMerNetTiny(UNIMERNET_STEM_PX, 107, WeightFormat.Int8, 270_000_000L,
        ModelRequirements(minimum = MachineSpec(memoryGigabytes = 4, threads = 2), good = MachineSpec(memoryGigabytes = 8, threads = 4))),
    FormulaNetS(RECOGNITION_STEM_PX, 58, WeightFormat.Fp32, 674_000_000L,
        ModelRequirements(minimum = MachineSpec(memoryGigabytes = 8, threads = 4), good = MachineSpec(memoryGigabytes = 16, threads = 8))),
    UniMerNetBase(UNIMERNET_STEM_PX, 325, WeightFormat.Int8, 719L * 1024 * 1024,
        ModelRequirements(minimum = MachineSpec(memoryGigabytes = 8, threads = 4), good = MachineSpec(memoryGigabytes = 16, threads = 8))),
}

/** How a model's weights are stored, as "Give me the best" names it. */
enum class WeightFormat(val label: String) {
    Int8("INT8"),
    Fp32("FP32"),
    Bf16("BF16"),
}

/** The name a person reads for a formula model, in the Models pane and in log lines. */
val FormulaEngine.displayName: String
    get() = when (this) {
        FormulaEngine.UniMerNetSmall -> Strings.unimernet_small
        FormulaEngine.UniMerNetTiny -> Strings.unimernet_t
        FormulaEngine.FormulaNetS -> Strings.pp_formulanet_s
        FormulaEngine.UniMerNetBase -> Strings.unimernet_base
    }

/** What each is measurably better at — `simulations/formula-models` — as Android's pane says it. */
val FormulaEngine.strength: String
    get() = when (this) {
        FormulaEngine.UniMerNetSmall -> Strings.best_on_algebra
        FormulaEngine.UniMerNetTiny -> Strings.smaller_download
        FormulaEngine.FormulaNetS -> Strings.reads_matrices
        FormulaEngine.UniMerNetBase -> Strings.largest_model
    }

/** Every UniMERNet variant reads best at stem 3–4 on the handwriting corpus. */
internal const val UNIMERNET_STEM_PX = 4f

/** The model everyone ends up on unless they pick another, and the one a launch fetches unasked. */
internal val DEFAULT_FORMULA_ENGINE = FormulaEngine.UniMerNetSmall

/**
 * The model formula recognition runs, at launch and again after every install.
 *
 * That is the user's own choice while its model is installed. A choice is made only by pressing
 * Use or accepting "Give me the best", never by a default. A choice accepted there can name a model
 * still downloading, which takes over when it installs. Otherwise it is the best installed model,
 * and otherwise the default. So
 * someone with only Tiny or FormulaNet-S keeps reading with it until Small arrives, then moves to
 * it. Someone who explicitly picked a model stays on it while it is installed.
 */
internal fun formulaEngineInUse(
    chosen: FormulaEngine?,
    installed: Set<FormulaEngine>,
): FormulaEngine =
    chosen?.takeIf { it in installed }
        ?: FormulaEngine.entries.firstOrNull { it in installed }
        ?: DEFAULT_FORMULA_ENGINE

/**
 * What a launch fetches without being asked, where launches fetch at all: the default, whenever it
 * is not installed and the user has never deleted it.
 *
 * Another model being installed does not stop it. Only deleting the default itself prevents this
 * fetch; deleting an optional model says nothing about the default.
 */
internal fun formulaEngineToFetch(
    installed: Set<FormulaEngine>,
    deleted: Set<FormulaEngine>,
): FormulaEngine? = DEFAULT_FORMULA_ENGINE.takeIf { it !in installed && it !in deleted }

/**
 * Deleting the model in use hands formula recognition to the best one still installed. With none
 * left, the selection stays where it is and nothing is ready.
 */
internal fun formulaEngineAfterDelete(
    selected: FormulaEngine,
    deleted: FormulaEngine,
    stillInstalled: Set<FormulaEngine>,
): FormulaEngine =
    if (selected != deleted) selected
    else FormulaEngine.entries.firstOrNull { it in stillInstalled } ?: selected

/**
 * How wide to ink a stroke so the stem lands at [target] pixels in the model's own square.
 *
 * Thickness has to be stated in the frame the model sees, not in page units. FormulaNet-S's
 * preprocessing scales every crop to fit 384, so one width in page units becomes a different width
 * in the tensor for every selection: a formula written large is squeezed to a hairline and a small
 * one comes out fat. Measured on three formulas (`simulations/formula-render`), that one confusion is
 * worth more than everything else in the pipeline put together — mean token accuracy 0.615 at the
 * stored 2 dp, 0.898 once the stem is pinned here.
 *
 * Solving `stem * 384 / (longest + stem) = target` for the width to draw with:
 *
 *     stem = target * longest / (384 - target)
 *
 * [longest] is the long edge of the selection in page units.
 *
 * 10 px was measured, not chosen: 2 px reads as noise and scored 0.617, 24 px blots the counters
 * shut and scored 0.437, and the curve between them is not monotonic. Another model passes its own
 * [target] in the same 384 frame — see [FormulaEngine.stemPx].
 */
internal fun recognitionStemSize(longest: Float, target: Float = RECOGNITION_STEM_PX): Float =
    target * longest / (FORMULA_INPUT_PX - target)

/** The square PP-FormulaNet-S is fed, and the frame every model's stem width is stated in. */
internal const val FORMULA_INPUT_PX = 384f

/** FormulaNet-S's measured best stem, and the width text recognition renders at. */
internal const val RECOGNITION_STEM_PX = 10f
