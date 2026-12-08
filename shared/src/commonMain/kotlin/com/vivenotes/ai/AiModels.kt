package com.vivenotes.ai

import com.vivenotes.localization.Strings
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToLong

/** Installation state of one model package, as Settings → Models shows it. */
sealed interface AiModelInstallState {
    data object NotInstalled : AiModelInstallState
    data object Verifying : AiModelInstallState
    data object Installed : AiModelInstallState
    data class Downloading(val downloadedBytes: Long, val totalBytes: Long) : AiModelInstallState {
        /** How far along, from 0 to 1; 0 while the size is unknown. */
        val fraction: Float
            get() = if (totalBytes == 0L) 0f else (downloadedBytes.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f)
    }
    data class Failed(val message: String) : AiModelInstallState
}

/** Every recognition model on this device, and which formula model is in use. */
data class AiModelsState(
    /** The bundled PP-OCRv6 Small recognizer, detector and dictionary, verified together. */
    val handwritingText: AiModelInstallState = AiModelInstallState.Verifying,
    /** PP-FormulaNet-S's package. */
    val formulaLatex: AiModelInstallState = AiModelInstallState.Verifying,
    /** UniMERNet-T's package. */
    val uniMerNet: AiModelInstallState = AiModelInstallState.Verifying,
    /** Desktop UniMERNet Small's package. */
    val uniMerNetSmall: AiModelInstallState = AiModelInstallState.Verifying,
    /** Desktop UniMERNet Base's package. */
    val uniMerNetBase: AiModelInstallState = AiModelInstallState.Verifying,
    /** The model formula recognition runs — see [formulaEngineInUse]. */
    val formulaEngine: FormulaEngine = DEFAULT_FORMULA_ENGINE,
    /**
     * PP-DocLayoutV3's package: it finds a picture's titles, paragraphs, formulas, figures and tables
     * for Convert to text. A download of its own, never fetched unasked; without it a picture is read
     * line by line.
     */
    val pictureLayout: AiModelInstallState = AiModelInstallState.Verifying,
    /**
     * PaddleOCR-VL with the llama.cpp runtime that runs it on the graphics card: when installed,
     * Convert to text reads lines, tables and formulas with it (VL6). A download of its own, never
     * fetched unasked; without it the layout model and the bundled OCR read as before.
     */
    val pictureReader: AiModelInstallState = AiModelInstallState.Verifying,
    /**
     * ONNX Runtime's WebGPU execution provider, the runtime that lets the ONNX models run on the
     * graphics card. A download of its own, fetched by the switch, or once by the first launch's
     * choice on a computer with a graphics card of its own; without it every ONNX model runs on the
     * processor.
     */
    val gpuRuntime: AiModelInstallState = AiModelInstallState.Verifying,
    /**
     * Whether the user lets the ONNX models run on the graphics card: on unless they turned it off.
     * The card is used only when this holds, [gpuRuntime] is installed, and the card's self-test
     * found it faster than the processor.
     */
    val graphicsCardEnabled: Boolean = true,
    /**
     * Whether [graphicsCardEnabled] has been decided: by the user's switch, or by the first launch,
     * which tests the card and sets the switch for them. Until then the first launch's choice is
     * still to come.
     */
    val graphicsCardDecided: Boolean = false,
    /**
     * The formula model this launch is fetching by itself, because none was installed, until that
     * download ends; null otherwise. A download the user asked for is not one.
     */
    val launchDownload: FormulaEngine? = null,
) {
    /**
     * Whether the graphics card switch shows on: the user wants the card, and its runtime is
     * installed or being downloaded.
     */
    val graphicsCardOn: Boolean
        get() = graphicsCardEnabled &&
            (gpuRuntime == AiModelInstallState.Installed || gpuRuntime is AiModelInstallState.Downloading)


    fun formula(engine: FormulaEngine): AiModelInstallState = when (engine) {
        FormulaEngine.UniMerNetSmall -> uniMerNetSmall
        FormulaEngine.UniMerNetTiny -> uniMerNet
        FormulaEngine.FormulaNetS -> formulaLatex
        FormulaEngine.UniMerNetBase -> uniMerNetBase
    }

    fun withFormula(engine: FormulaEngine, install: AiModelInstallState): AiModelsState =
        when (engine) {
            FormulaEngine.UniMerNetSmall -> copy(uniMerNetSmall = install)
            FormulaEngine.UniMerNetTiny -> copy(uniMerNet = install)
            FormulaEngine.FormulaNetS -> copy(formulaLatex = install)
            FormulaEngine.UniMerNetBase -> copy(uniMerNetBase = install)
        }

    val installedFormulaEngines: Set<FormulaEngine>
        get() = FormulaEngine.entries.filterTo(mutableSetOf()) {
            formula(it) == AiModelInstallState.Installed
        }

    /** Whether formula recognition has a model behind it: the selected one, installed. */
    val formulaReady: Boolean
        get() = formula(formulaEngine) == AiModelInstallState.Installed

    /**
     * Whether the launch has checked every package "Give me the best" can recommend, so it never
     * offers to download one that is about to turn out installed.
     */
    val packagesChecked: Boolean
        get() = FormulaEngine.entries.none { formula(it) == AiModelInstallState.Verifying } &&
            pictureReader != AiModelInstallState.Verifying
}

/** What Settings → Models can ask of this device's recognition models. */
interface AiModels {
    val state: StateFlow<AiModelsState>

    /** Downloads one formula model's package. Repeated requests share the download under way. */
    fun download(engine: FormulaEngine)

    /** Removes an installed formula model from this device. */
    fun delete(engine: FormulaEngine)

    /** Makes an installed formula model the one recognition runs. */
    fun selectFormulaEngine(engine: FormulaEngine)

    /**
     * Reads this computer's memory, processor and graphics, afresh each time: for "Give me the best"
     * when it is pressed, and for Models' PaddleOCR-VL row while it offers a download, which only
     * a computer that runs the model gets. Nothing reads the hardware at launch. Null where the
     * platform cannot.
     */
    suspend fun readHardware(): HardwareReport? = null

    /**
     * "Give me the best"'s OK: [engine] becomes the user's choice at once, and is fetched unless it
     * is installed. Recognition stays on the best installed model while the download runs, and the
     * install hands it over — [formulaEngineInUse].
     */
    fun installAndUse(engine: FormulaEngine) {}

    /**
     * Downloads the picture layout model. Repeated requests share the download under way. A
     * platform without the model offers no download, and this does nothing there.
     */
    fun downloadPictureLayout() {}

    /** Removes the installed picture layout model from this device. */
    fun deletePictureLayout() {}

    /**
     * PaddleOCR-VL's download on this platform, its runtime included; zero where the platform has no
     * PaddleOCR-VL to offer, and Settings → Models shows no row for it.
     */
    val pictureReaderBytes: Long get() = 0L

    /** Downloads PaddleOCR-VL and its runtime. Repeated requests share the download under way. */
    fun downloadPictureReader() {}

    /** Removes the installed PaddleOCR-VL and its runtime from this device. */
    fun deletePictureReader() {}

    /**
     * The graphics card runtime's download on this platform; zero where no build of it exists for
     * the platform, and "Give me the best" shows no graphics card switch.
     */
    val gpuRuntimeBytes: Long get() = 0L

    /** Downloads the graphics card runtime. Repeated requests share the download under way. */
    fun downloadGpuRuntime() {}

    /** Removes the installed graphics card runtime from this device. */
    fun deleteGpuRuntime() {}

    /**
     * Lets the ONNX models use the graphics card, or keeps them on the processor, and remembers the
     * choice. Turning it on downloads the graphics card runtime unless it is installed or on its
     * way; turning it off keeps the runtime. Does nothing where [gpuRuntimeBytes] is zero.
     */
    fun useGraphicsCard(enabled: Boolean) {}
}

/** One pinned file of a downloadable model package; an [archive] is unpacked where it is installed. */
data class ModelArtifact(
    val fileName: String,
    val bytes: Long,
    val sha256: String,
    val url: String,
    val archive: Boolean = false,
)

/** One file bundled with the app, verified before it is used. */
data class BundledArtifact(
    val fileName: String,
    val bytes: Long,
    val sha256: String,
)

/**
 * Every model file the app bundles or downloads, pinned by size and SHA-256. Legacy formula
 * packages keep Android's pins; desktop Small and Base and the bundled OCR have independent releases.
 */
object AiModelCatalog {
    val TEXT_MODEL_NAME get() = Strings.pp_ocrv6_small

    val TEXT_MODEL = BundledArtifact(
        fileName = "pp-ocrv6_small_rec.onnx",
        bytes = 21_159_378L,
        sha256 = "5435fd747c9e0efe15a96d0b378d5bd157e9492ed8fd80edf08f30d02fa24634",
    )
    val TEXT_DICTIONARY = BundledArtifact(
        fileName = "ppocrv6_dict.txt",
        bytes = 74_947L,
        sha256 = "b5f2bfe2bdd9448429e3e82b51c789775d9b42f2403d082b00662eb77e401c5d",
    )

    /**
     * PP-OCRv6_small_det, paired with its recognizer and dictionary from oar-ocr v0.7.0.
     *
     * It is not a second recognizer and cannot replace one: its only output is a per-pixel
     * probability map, `[1, 1, H, W]`, with no box, class or score tensor anywhere in the graph.
     * Turning that map into text quads is `model/ocr/TextDetection.kt`.
     */
    val DETECTION_MODEL = BundledArtifact(
        fileName = "pp-ocrv6_small_det.onnx",
        bytes = 9_880_512L,
        sha256 = "d73e0058b7a8086bbd57f3d10b8bcd4ff95363f67e06e2762b5e814fe9c9410e",
    )

    /** The detector, recognizer and dictionary: one capability, so verified and counted together. */
    val BUNDLED_TEXT: List<BundledArtifact> = listOf(TEXT_MODEL, TEXT_DICTIONARY, DETECTION_MODEL)

    const val FORMULA_MODEL_URL =
        "https://github.com/GreatV/oar-ocr/releases/download/v0.3.0/pp-formulanet-s.onnx"
    const val FORMULA_TOKENIZER_URL =
        "https://huggingface.co/PaddlePaddle/PP-FormulaNet-L_safetensors/resolve/main/tokenizer.json"

    /**
     * PP-FormulaNet-S.
     *
     * `PP-FormulaNet_plus-S` was tried on Android and reverted the same day, because
     * handwriting recognition was markedly worse with it. Do not swap it in on the strength of its
     * published numbers; they do not measure this app's input. Printed BLEU does not predict this
     * app's accuracy; only a real eval set will.
     */
    val FORMULA_MODEL = ModelArtifact(
        fileName = "pp-formulanet-s.onnx",
        bytes = 231_878_904L,
        sha256 = "0ee32c7bfbd9e586364f89f71860476ccb5334e35674a61f3df5e0553d6a6dcc",
        url = FORMULA_MODEL_URL,
    )
    val FORMULA_TOKENIZER = ModelArtifact(
        fileName = "pp-formulanet-tokenizer.json",
        bytes = 2_140_014L,
        sha256 = "2811d82701ec97c192fa256aa2b4516929373870ae660326cc5b1dc879b95ff2",
        url = FORMULA_TOKENIZER_URL,
    )

    /**
     * The project's own release of the two UniMERNet-T graphs. A model release, tagged apart from
     * the Android app's `v*` tags and never marked Latest.
     */
    const val UNIMERNET_RELEASE_URL =
        "https://github.com/AquilaIgnis/viveNotes/releases/download/models-unimernet-tiny-v1/"

    /**
     * UniMERNet-T (`wanderkid/unimernet_tiny`, Apache-2.0) as the Android repository's
     * `simulations/formula-models` export and quantize scripts write it: int8 weights in MatMul and
     * Gather, float convolutions. The export is deterministic, so a change here means the export
     * changed and its parity check against PyTorch has to be re-run.
     */
    val UNIMERNET_ENCODER = ModelArtifact(
        fileName = "unimernet-tiny-encoder-int8.onnx",
        bytes = 29_081_861L,
        sha256 = "cf6cc98a54c97254adee4e251f56af2da045062503663b001a254303dab2aa97",
        url = UNIMERNET_RELEASE_URL + "unimernet-tiny-encoder-int8.onnx",
    )
    val UNIMERNET_DECODER = ModelArtifact(
        fileName = "unimernet-tiny-decoder-int8.onnx",
        bytes = 82_108_192L,
        sha256 = "b765a9c522f43cff7dcc6379e9c39dfc441d6ee189822cb71be8f5e7cd703a69",
        url = UNIMERNET_RELEASE_URL + "unimernet-tiny-decoder-int8.onnx",
    )

    const val UNIMERNET_SMALL_RELEASE_URL =
        "https://github.com/AquilaIgnis/viveNotes/releases/download/models-unimernet-small-v1/"

    val UNIMERNET_SMALL_ENCODER = ModelArtifact(
        fileName = "unimernet-small-encoder-int8.onnx",
        bytes = 61_983_109L,
        sha256 = "4982c38cbed338e5bdc24420322128c63bef7199415eb8662c74a32fbdf665d8",
        url = UNIMERNET_SMALL_RELEASE_URL + "unimernet-small-encoder-int8.onnx",
    )
    val UNIMERNET_SMALL_DECODER = ModelArtifact(
        fileName = "unimernet-small-decoder-int8.onnx",
        bytes = 144_912_813L,
        sha256 = "6fb715a5e9b840b0e4b8f9cb98dbe815f5563c18c49ed8938d630e145820140e",
        url = UNIMERNET_SMALL_RELEASE_URL + "unimernet-small-decoder-int8.onnx",
    )
    val UNIMERNET_SMALL_TOKENIZER = ModelArtifact(
        fileName = "unimernet-small-tokenizer.json",
        bytes = 2_140_013L,
        sha256 = "02c318d9cfa95bf323371762b8f838a82709530274d36dba6eca880f0add6cc4",
        url = UNIMERNET_SMALL_RELEASE_URL + "unimernet-small-tokenizer.json",
    )

    /**
     * UniMERNet Base (`wanderkid/unimernet_base` at `af898d48`, Apache-2.0), exported the way Small
     * was — opset 17, INT8 MatMul and Gather weights, float convolutions — by the Android
     * repository's `simulations/formula-models/unimernet`. The tensor names, input and preprocessing
     * are Small's; only the hidden and cache widths are larger, and those are read from the graph.
     * Its tokenizer is Small's, byte for byte.
     */
    const val UNIMERNET_BASE_RELEASE_URL =
        "https://github.com/AquilaIgnis/viveNotes/releases/download/models-unimernet-base-v1/"

    val UNIMERNET_BASE_ENCODER = ModelArtifact(
        fileName = "unimernet-base-encoder-int8.onnx",
        bytes = 107_799_626L,
        sha256 = "fdef71244c267e49e358d8c82ac417ffa8ec0ef39c897454a7fd867232c3edb4",
        url = UNIMERNET_BASE_RELEASE_URL + "unimernet-base-encoder-int8.onnx",
    )
    val UNIMERNET_BASE_DECODER = ModelArtifact(
        fileName = "unimernet-base-decoder-int8.onnx",
        bytes = 222_430_140L,
        sha256 = "9acc9f8fa8856bd9de6835c32b93983ac29bd2603f23eac182661f452ba5e218",
        url = UNIMERNET_BASE_RELEASE_URL + "unimernet-base-decoder-int8.onnx",
    )
    val UNIMERNET_BASE_TOKENIZER = ModelArtifact(
        fileName = "unimernet-base-tokenizer.json",
        bytes = 2_140_013L,
        sha256 = "02c318d9cfa95bf323371762b8f838a82709530274d36dba6eca880f0add6cc4",
        url = UNIMERNET_BASE_RELEASE_URL + "unimernet-base-tokenizer.json",
    )

    /** One formula model's whole package. UniMERNet's tokenizer is FormulaNet's, bar one newline. */
    fun formulaArtifacts(engine: FormulaEngine): List<ModelArtifact> = when (engine) {
        FormulaEngine.UniMerNetSmall -> listOf(UNIMERNET_SMALL_ENCODER, UNIMERNET_SMALL_DECODER, UNIMERNET_SMALL_TOKENIZER)
        FormulaEngine.UniMerNetTiny -> listOf(UNIMERNET_ENCODER, UNIMERNET_DECODER, FORMULA_TOKENIZER)
        FormulaEngine.FormulaNetS -> listOf(FORMULA_MODEL, FORMULA_TOKENIZER)
        FormulaEngine.UniMerNetBase -> listOf(UNIMERNET_BASE_ENCODER, UNIMERNET_BASE_DECODER, UNIMERNET_BASE_TOKENIZER)
    }

    /** A formula model's whole download, for its row in the Models pane. */
    fun downloadBytes(engine: FormulaEngine): Long = formulaArtifacts(engine).sumOf(ModelArtifact::bytes)

    /**
     * PaddlePaddle's own ONNX export of PP-DocLayoutV3 (Apache-2.0), the layout module of
     * PaddleOCR-VL-1.5, pinned to one revision of its Hugging Face repository so the file under the
     * URL cannot change beneath the pin.
     *
     * It was trained for photographed pages — skewed, curved, unevenly lit — which is what a picture
     * of lecture notes or a whiteboard is. Its 25 classes include display and inline formulas, and it
     * ranks its regions in reading order in the same pass. The post-processing is inside the graph:
     * it returns 300 rows of class, score, box and rank.
     */
    const val PICTURE_LAYOUT_URL =
        "https://huggingface.co/PaddlePaddle/PP-DocLayoutV3_onnx/resolve/" +
            "46bbdf188bb0a772c08aed74882ce7e51a8f1ea6/inference.onnx"

    val PICTURE_LAYOUT_MODEL = ModelArtifact(
        fileName = "pp-doclayoutv3.onnx",
        bytes = 130_502_049L,
        sha256 = "45bf71750b00739a41fc209f132eb104a4d6b5bb29483c9078164d8b87cf28ba",
        url = PICTURE_LAYOUT_URL,
    )

    /**
     * The picture layout package: the layout graph alone. It once carried SLANet+ for tables' grids
     * too; PaddleOCR-VL reads tables whole, and without it a table is read row by row.
     */
    val pictureLayoutArtifacts: List<ModelArtifact> get() = listOf(PICTURE_LAYOUT_MODEL)

    /**
     * PaddleOCR-VL-1.6 (Apache-2.0), PaddlePaddle's official GGUF for llama.cpp, pinned to one
     * revision: the language model and its vision projector. Benchmarked on the whiteboards through
     * the app's own assembly at CER 0.206 against the bundled OCR's 0.308, with far better tables and
     * handwritten formulas; see `memory/picture-reading.md`.
     */
    private const val PICTURE_READER_BASE =
        "https://huggingface.co/PaddlePaddle/PaddleOCR-VL-1.6-GGUF/resolve/511b09642bb324401f15f97cc23bc67e8f0a291d/"

    val PICTURE_READER_MODEL = ModelArtifact(
        fileName = "PaddleOCR-VL-1.6-GGUF.gguf",
        bytes = 935_769_056L,
        sha256 = "f3ae46ec885050acf4b3d31944431e1fd90d50664fb09126af4a3c050ba14ee8",
        url = PICTURE_READER_BASE + "PaddleOCR-VL-1.6-GGUF.gguf",
    )

    val PICTURE_READER_PROJECTOR = ModelArtifact(
        fileName = "PaddleOCR-VL-1.6-GGUF-mmproj.gguf",
        bytes = 881_770_560L,
        sha256 = "204d757d7610d9b3faab10d506d69e5b244e32bf765e2bab2d0167e65e0a058a",
        url = PICTURE_READER_BASE + "PaddleOCR-VL-1.6-GGUF-mmproj.gguf",
    )

    /**
     * llama.cpp's own release build b12823 (MIT) with its Vulkan backend: one runtime for NVIDIA,
     * AMD and Intel graphics on Linux and Windows. Unpacked into the package, and started by the app
     * as a server on a loopback port only while pictures are read.
     */
    const val PICTURE_READER_RUNTIME_RELEASE = "b12823"
    private const val PICTURE_READER_RUNTIME_BASE =
        "https://github.com/ggml-org/llama.cpp/releases/download/$PICTURE_READER_RUNTIME_RELEASE/"

    val PICTURE_READER_RUNTIME_LINUX = ModelArtifact(
        fileName = "llama-b12823-bin-ubuntu-vulkan-x64.tar.gz",
        bytes = 37_325_308L,
        sha256 = "760732581b5034f459810c582f7271cb931c392f34f46b237697d11369a117a7",
        url = PICTURE_READER_RUNTIME_BASE + "llama-b12823-bin-ubuntu-vulkan-x64.tar.gz",
        archive = true,
    )

    val PICTURE_READER_RUNTIME_WINDOWS = ModelArtifact(
        fileName = "llama-b12823-bin-win-vulkan-x64.zip",
        bytes = 39_353_699L,
        sha256 = "57f0d96e28222142112cd47e49b6c3519b0df692caa837e2f7239456f1781110",
        url = PICTURE_READER_RUNTIME_BASE + "llama-b12823-bin-win-vulkan-x64.zip",
        archive = true,
    )

    /**
     * PaddleOCR-VL's package on this platform, [arch] as the JVM's `os.arch` names it: the model, its
     * projector and the runtime, on x86-64 only. ARM computers almost never have the graphics card of
     * its own that PaddleOCR-VL needs, and no ARM build of the runtime has been tried with one, so
     * there it is not offered. Windows on ARM runs the app's x64 build, which reports `amd64`.
     */
    fun pictureReaderArtifacts(windows: Boolean, arch: String): List<ModelArtifact> = when (arch.lowercase()) {
        "amd64", "x86_64" -> listOf(
            PICTURE_READER_MODEL, PICTURE_READER_PROJECTOR,
            if (windows) PICTURE_READER_RUNTIME_WINDOWS else PICTURE_READER_RUNTIME_LINUX,
        )
        else -> emptyList()
    }

    /** PaddleOCR-VL's download on this platform, for its row in the Models pane; zero where it is not offered. */
    fun pictureReaderBytes(windows: Boolean, arch: String): Long =
        pictureReaderArtifacts(windows, arch).sumOf(ModelArtifact::bytes)

    /**
     * ONNX Runtime's WebGPU execution provider, `onnxruntime-ep-webgpu` 0.6.0 (MIT), Microsoft's own
     * build as PyPI publishes it: a plugin the app's CPU runtime loads, so the ONNX models can run on
     * any graphics card with Vulkan (Linux) or Direct3D 12 (Windows). It needs ONNX Runtime 1.24.4
     * or later. Each wheel is a zip, unpacked into the package; PyPI's file URLs name the file's
     * own digest, so the bytes under one cannot change. Measured against the CPU in
     * `benchmarks/onnx-gpu/`.
     */
    private const val GPU_RUNTIME_BASE = "https://files.pythonhosted.org/packages/"

    /** The name the plugin's execution provider registers under, and its devices carry. */
    const val GPU_RUNTIME_PROVIDER = "WebGpuExecutionProvider"

    /**
     * The plugin's version, as its wheels name it and its devices report it. Part of what the
     * graphics card self-test's verdict holds for, so a new plugin is tested again.
     */
    const val GPU_RUNTIME_VERSION = "0.6.0"

    val GPU_RUNTIME_LINUX = ModelArtifact(
        fileName = "onnxruntime_ep_webgpu-0.6.0-py3-none-manylinux_2_28_x86_64.whl",
        bytes = 7_244_584L,
        sha256 = "791d991f2779ae23cdd273d4689413e798080cfa4b736012ec53da8cd14a7c79",
        url = GPU_RUNTIME_BASE + "98/57/656e7b4071d754674fc9f749bcd9dc0229efc685b084ca71932a34d7cad4/" +
            "onnxruntime_ep_webgpu-0.6.0-py3-none-manylinux_2_28_x86_64.whl",
        archive = true,
    )

    /** For the Flathub build on 64-bit ARM. */
    val GPU_RUNTIME_LINUX_ARM64 = ModelArtifact(
        fileName = "onnxruntime_ep_webgpu-0.6.0-py3-none-manylinux_2_28_aarch64.whl",
        bytes = 6_404_194L,
        sha256 = "974d8d2cdc280bdb962ef19a306e5bd98ed17bfdfd40c8f540010fb48283740a",
        url = GPU_RUNTIME_BASE + "0b/03/9386f307447c5805774f8a870bd1eb0e853db0848a3213d419e17f6f113c/" +
            "onnxruntime_ep_webgpu-0.6.0-py3-none-manylinux_2_28_aarch64.whl",
        archive = true,
    )

    /**
     * Beside the plugin it carries the DirectX Shader Compiler and a preview of the Direct3D 12
     * Agility SDK, which the plugin turns to only when Windows' Developer Mode is on.
     */
    val GPU_RUNTIME_WINDOWS = ModelArtifact(
        fileName = "onnxruntime_ep_webgpu-0.6.0-py3-none-win_amd64.whl",
        bytes = 18_122_790L,
        sha256 = "00853e242f74f4b9072e1620bce9222547c2f988265eb674b5749680c8d62fb9",
        url = GPU_RUNTIME_BASE + "0e/12/25312b2220bdf969a6cdc937e0faad9d6456cadbd602e88bced36f1011af/" +
            "onnxruntime_ep_webgpu-0.6.0-py3-none-win_amd64.whl",
        archive = true,
    )

    /**
     * The graphics card runtime's package for a platform, [arch] as the JVM's `os.arch` names it:
     * the one wheel built for it, or none. Windows on ARM runs the app's x64 build, which reports
     * `amd64` and takes the x64 wheel; no native ARM64 build of the app exists to need another.
     */
    fun gpuRuntimeArtifacts(windows: Boolean, arch: String): List<ModelArtifact> = when (arch.lowercase()) {
        "amd64", "x86_64" -> listOf(if (windows) GPU_RUNTIME_WINDOWS else GPU_RUNTIME_LINUX)
        "aarch64", "arm64" -> if (windows) emptyList() else listOf(GPU_RUNTIME_LINUX_ARM64)
        else -> emptyList()
    }

    /** The picture layout model's download, for its row in the Models pane. */
    val pictureLayoutBytes: Long get() = pictureLayoutArtifacts.sumOf(ModelArtifact::bytes)

    /** What the bundled OCR costs on disk. */
    val bundledTextBytes: Long get() = BUNDLED_TEXT.sumOf(BundledArtifact::bytes)
}

/** A model's size the way a file manager writes it: decimal megabytes, `113 MB`, `12.7 MB`. */
fun formatModelBytes(bytes: Long): String {
    if (bytes < 1_000_000L) return Strings.value_kb((bytes / 1_000.0).roundToLong().coerceAtLeast(1))
    val tenths = (bytes / 100_000.0).roundToLong()
    return if (tenths >= 1_000L) Strings.value_mb((tenths + 5) / 10) else Strings.value_value_mb(tenths / 10, tenths % 10)
}

/**
 * Memory as a system monitor writes it: binary gigabytes, as RAM and graphics cards are sold —
 * `16 GB` for a 16 GiB card, `30.5 GB` for what a 32 GB machine has left after the firmware —
 * with one decimal unless it is whole; below a gigabyte, whole megabytes, `512 MB`.
 */
fun formatMemoryBytes(bytes: Long): String {
    if (bytes < GIBIBYTE) return Strings.value_mb((bytes / MEBIBYTE.toDouble()).roundToLong())
    val tenths = (bytes * 10.0 / GIBIBYTE).roundToLong()
    return if (tenths % 10 == 0L) Strings.value_gb(tenths / 10) else Strings.value_value_gb(tenths / 10, tenths % 10)
}

/**
 * A model's parameter count as Hugging Face's model page writes it: billions with one decimal once
 * that rounds to a billion or more, `1.0 B` for PaddleOCR-VL's 959 million; whole millions below,
 * `202 M`.
 */
fun formatParameters(millions: Int): String {
    val tenths = (millions / 100.0).roundToLong()
    return if (tenths < 10) Strings.value_m(millions) else Strings.value_value_b(tenths / 10, tenths % 10)
}

private const val MEBIBYTE = 1024L * 1024
private const val GIBIBYTE = 1024L * MEBIBYTE
