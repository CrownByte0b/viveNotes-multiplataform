package com.vivenotes.ai

import com.vivenotes.localization.Strings
import com.vivenotes.diagnostics.DebugLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong

/**
 * What a person decided about the models: the formula model they picked, the ones they deleted, and
 * whether the ONNX models may use the graphics card ([AiModelsState.graphicsCardEnabled]). Whether
 * that switch has been set at all, by them or by the first launch's choice, is
 * [graphicsCardDecided]: until it has, the next launch makes that choice.
 */
data class AiModelChoices(
    val formulaEngine: FormulaEngine? = null,
    val deletedFormulaEngines: Set<FormulaEngine> = emptySet(),
    val useGraphicsCard: Boolean = true,
    val graphicsCardDecided: Boolean = false,
)

/** Where [AiModelStore] keeps [AiModelChoices] — Android's `ai` DataStore. */
interface AiModelPreferences {
    fun load(): AiModelChoices
    fun save(choices: AiModelChoices)

    /**
     * The graphics card self-test's last verdict ([GpuAccelerator]), or null before there is one.
     * Kept beside the choices, and neither may overwrite the other. Without an override, nothing is
     * kept, and the card is tested again on each run.
     */
    fun loadGpuVerdict(): GpuVerdict? = null
    fun saveGpuVerdict(verdict: GpuVerdict?) {}
}

/** Choices held for the life of the process only: tests, and a store with nowhere to write. */
class InMemoryAiModelPreferences(
    private var choices: AiModelChoices = AiModelChoices(),
    private var gpuVerdict: GpuVerdict? = null,
) : AiModelPreferences {
    override fun load(): AiModelChoices = synchronized(this) { choices }
    override fun save(choices: AiModelChoices) = synchronized(this) { this.choices = choices }
    override fun loadGpuVerdict(): GpuVerdict? = synchronized(this) { gpuVerdict }
    override fun saveGpuVerdict(verdict: GpuVerdict?) = synchronized(this) { gpuVerdict = verdict }
}

/** Opens one of the model files the app carries, or null when it does not carry it. */
fun interface BundledModelFiles {
    fun open(fileName: String): InputStream?

    companion object {
        /** The jar's `ai/` resources. */
        val Classpath = BundledModelFiles { name -> AiModelStore::class.java.getResourceAsStream("/ai/$name") }
    }
}

/**
 * Owns this device's recognition models: Android's `ai/AiModelStore.kt`, on desktop.
 *
 * OCR is bundled in the jar, so it is available offline. Each formula model is a download of over
 * 100 MB into [modelsRoot] (`ai_models` in the data directory, as on Android), installed as one
 * package — graphs plus tokenizer — only after every staged file verifies. Which packages are
 * installed is derived from those files and their verification markers, never from a preference.
 * The preferences hold only which model the user picked, if they ever did, which ones they have
 * deleted, and whether they turned the graphics card off.
 */
class AiModelStore internal constructor(
    private val modelsRoot: File,
    private val preferences: AiModelPreferences,
    ioDispatcher: CoroutineDispatcher,
    private val bundled: BundledModelFiles,
    private val log: DebugLog,
    /**
     * Whether a launch without the default formula model fetches it by itself. Desktop startup
     * enables this; stores used only for text recognition can leave it off. The user's explicit
     * deletion prevents future automatic downloads.
     */
    private val autoDownload: Boolean,
    private val downloader: ArtifactDownloader,
    private val extractor: ArchiveExtractor = ModelArchives,
    private val windows: Boolean = System.getProperty("os.name").orEmpty().startsWith("Windows"),
    /** Reads this computer's hardware, only when "Give me the best" is pressed. */
    private val hardware: () -> HardwareReport = { readHardwareReport() },
    /** The processor the JVM runs on, as `os.arch` names it: which build of a native runtime fits. */
    arch: String = System.getProperty("os.arch").orEmpty(),
) : AiModels, AutoCloseable {
    constructor(
        modelsRoot: File,
        preferences: AiModelPreferences = InMemoryAiModelPreferences(),
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        bundled: BundledModelFiles = BundledModelFiles.Classpath,
        log: DebugLog = DebugLog(),
        autoDownload: Boolean = false,
    ) : this(modelsRoot, preferences, ioDispatcher, bundled, log, autoDownload, VerifiedArtifactDownloader(log = log))

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val packages: Map<FormulaEngine, ModelPackage> = FormulaEngine.entries.associateWith { engine ->
        ModelPackage(
            directory = File(modelsRoot, slot(engine)),
            artifacts = AiModelCatalog.formulaArtifacts(engine),
            name = engine.displayName,
        )
    }

    /**
     * Convert to text's layout model: a package like a formula model's, outside their rules of
     * choice. Its slot is the one that also held SLANet+ for a while; that slot's marker still
     * vouches for the layout graph, so it stays installed and loses the table graph's file.
     */
    private val layoutPackage = ModelPackage(
        directory = File(modelsRoot, PICTURE_LAYOUT_SLOT),
        artifacts = AiModelCatalog.pictureLayoutArtifacts,
        name = Strings.pp_doclayoutv3,
        retired = listOf(RETIRED_TABLE_MODEL),
    )

    /**
     * PaddleOCR-VL and the llama.cpp runtime it runs on (VL6): the model's two files, and the
     * runtime's archive unpacked into `runtime/` before the package installs. Installed only when
     * the server it starts is there to start. Null where it is not offered (off x86-64).
     */
    private val readerPackage: ModelPackage? = AiModelCatalog.pictureReaderArtifacts(windows, arch)
        .takeIf { it.isNotEmpty() }
        ?.let { artifacts ->
            ModelPackage(
                directory = File(modelsRoot, PICTURE_READER_SLOT),
                artifacts = artifacts,
                name = Strings.paddleocr_vl,
                ready = { directory -> serverIn(File(directory, RUNTIME_DIRECTORY)) != null },
            )
        }

    /**
     * ONNX Runtime's WebGPU execution provider: its wheel, unpacked into `runtime/` before the
     * package installs, and installed only when the plugin's library is there to load. Null where
     * no build of it exists for this platform.
     *
     * The Windows wheel's preview Direct3D 12 Agility SDK is deleted as it unpacks
     * ([GPU_RUNTIME_AGILITY_SDK]).
     */
    private val gpuPackage: ModelPackage? = AiModelCatalog.gpuRuntimeArtifacts(windows, arch)
        .takeIf { it.isNotEmpty() }
        ?.let { wheel ->
            ModelPackage(
                directory = File(modelsRoot, GPU_RUNTIME_SLOT),
                artifacts = wheel,
                name = Strings.webgpu,
                ready = { directory -> gpuLibraryIn(File(directory, RUNTIME_DIRECTORY)).isFile },
                dropped = if (windows) listOf(GPU_RUNTIME_AGILITY_SDK) else emptyList(),
            )
        }

    private val _state = MutableStateFlow(AiModelsState())
    override val state: StateFlow<AiModelsState> = _state.asStateFlow()

    private val downloads = mutableMapOf<PackageKey, Job>()

    /** Read-modify-write of [preferences], one at a time, as DataStore's `edit` is. */
    private val preferencesLock = Mutex()

    /**
     * The model choices' preference edits, saved one at a time in the order they were made. Each
     * launched on its own, two could take [preferencesLock] the other way round and save the older.
     */
    private val choiceEdits = Channel<(AiModelChoices) -> AiModelChoices>(Channel.UNLIMITED)

    /** The model the user pressed Use on, if they ever did — [formulaEngineInUse]'s `chosen`. */
    @Volatile
    private var chosenFormulaEngine: FormulaEngine? = null

    /**
     * The graphics card switch as the user set it in this run, or null if they have not: a press
     * made while the launch still reads the preferences wins over what they held.
     */
    @Volatile
    private var graphicsCardChoice: Boolean? = null

    /** One switch setting at a time, so the state and the saved choice always end on the same one. */
    private val graphicsCardSetting = Any()

    init {
        scope.launch { for (edit in choiceEdits) editPreferences(edit) }
        scope.launch {
            cleanupStaleDownloads()
            val textState = verifyBundledTextModel()
            val formula = FormulaEngine.entries.associateWith { verifyInstalledPackage(packages.getValue(it)) }
            val layout = verifyInstalledPackage(layoutPackage)
            val reader = readerPackage?.let(::verifyInstalledPackage) ?: AiModelInstallState.NotInstalled
            val gpu = gpuPackage?.let(::verifyInstalledPackage) ?: AiModelInstallState.NotInstalled
            val choices = runCatching { preferences.load() }
                .onFailure { log.failure("ai", "model preferences read", it) }
                .getOrDefault(AiModelChoices())
            val installed = formula.filterValues { it == AiModelInstallState.Installed }.keys
            chosenFormulaEngine = choices.formulaEngine
            val fetch = formulaEngineToFetch(installed, choices.deletedFormulaEngines)
                ?.takeIf { autoDownload && formula.getValue(it) == AiModelInstallState.NotInstalled }
            // An update, not a set: a switch pressed meanwhile retries this with its choice.
            _state.update {
                AiModelsState(
                    handwritingText = textState,
                    formulaLatex = formula.getValue(FormulaEngine.FormulaNetS),
                    uniMerNet = formula.getValue(FormulaEngine.UniMerNetTiny),
                    uniMerNetSmall = formula.getValue(FormulaEngine.UniMerNetSmall),
                    uniMerNetBase = formula.getValue(FormulaEngine.UniMerNetBase),
                    formulaEngine = formulaEngineInUse(choices.formulaEngine, installed),
                    pictureLayout = layout,
                    pictureReader = reader,
                    gpuRuntime = gpu,
                    graphicsCardEnabled = graphicsCardChoice ?: choices.useGraphicsCard,
                    graphicsCardDecided = graphicsCardChoice != null || choices.graphicsCardDecided,
                    launchDownload = fetch,
                )
            }
            log.event("ai") {
                "models checked: ocr=${textState.label()}, installed=${installed.joinToString { it.name }}, " +
                    "in use=${_state.value.formulaEngine.name}, layout=${layout.label()}, " +
                    "reader=${if (readerPackage == null) "none for this platform" else reader.label()}, " +
                    "gpu=${if (gpuPackage == null) "none for this platform" else gpu.label()}" +
                    if (_state.value.graphicsCardEnabled) "" else " (turned off)"
            }
            // Turned on before the launch knew whether the runtime was there.
            if (graphicsCardChoice == true) fetchGpuRuntimeIfMissing()
            if (fetch != null) download(fetch)
        }
    }

    /** Downloads one formula model's package. Repeated requests share the active job. */
    override fun download(engine: FormulaEngine) = start(PackageKey.Formula(engine))

    /** Downloads the picture layout model. Repeated requests share the active job. */
    override fun downloadPictureLayout() = start(PackageKey.Layout)

    override val pictureReaderBytes: Long get() = readerPackage?.totalBytes ?: 0L

    /** Downloads PaddleOCR-VL and its runtime. Repeated requests share the active job; a platform without it has nothing to fetch. */
    override fun downloadPictureReader() {
        if (readerPackage != null) start(PackageKey.Reader)
    }

    override val gpuRuntimeBytes: Long get() = gpuPackage?.totalBytes ?: 0L

    /** Downloads the WebGPU runtime. Repeated requests share the active job; a platform without one has nothing to fetch. */
    override fun downloadGpuRuntime() {
        if (gpuPackage != null) start(PackageKey.Gpu)
    }

    private fun start(key: PackageKey) {
        synchronized(downloads) {
            if (downloads[key]?.isActive == true) return
            downloads[key] = scope.launch { fetch(key, packageFor(key)) }
        }
    }

    private fun packageFor(key: PackageKey): ModelPackage = when (key) {
        is PackageKey.Formula -> packages.getValue(key.engine)
        PackageKey.Layout -> layoutPackage
        PackageKey.Reader -> checkNotNull(readerPackage)
        PackageKey.Gpu -> checkNotNull(gpuPackage)
    }

    private suspend fun fetch(key: PackageKey, formulaPackage: ModelPackage) {
        val staging = File(modelsRoot, ".${formulaPackage.directory.name}-${System.nanoTime()}.part")
        val completedBytes = AtomicLong()
        val started = System.nanoTime()
        try {
            log.event("ai") { "${formulaPackage.name} download started" }
            modelsRoot.mkdirsOrThrow()
            staging.mkdirsOrThrow()
            setPackageState(key, AiModelInstallState.Downloading(0, formulaPackage.totalBytes))

            val bytes = LongArray(formulaPackage.artifacts.size)
            var visiblePercent = -1L
            // Lanes of this package's own, as Android's store has no limit across packages: a
            // second model pressed while one downloads starts at once instead of queueing behind
            // the first one's graphs.
            val lanes = Semaphore(ARTIFACT_LANES)
            coroutineScope {
                val jobs = formulaPackage.artifacts.mapIndexed { index, artifact ->
                    val began = CompletableDeferred<Unit>()
                    async {
                        try {
                            lanes.withPermit {
                                downloader.download(artifact, File(staging, artifact.fileName)) { current ->
                                    synchronized(bytes) {
                                        bytes[index] = current
                                        val total = bytes.sum()
                                        val percent = total * 100 / formulaPackage.totalBytes
                                        if (percent != visiblePercent) {
                                            visiblePercent = percent
                                            setPackageState(key, AiModelInstallState.Downloading(total, formulaPackage.totalBytes))
                                        }
                                    }
                                    began.complete(Unit)
                                }
                                completedBytes.addAndGet(artifact.bytes)
                            }
                        } catch (failure: Throwable) {
                            // Fails the wait below as well, so one that fails before its first byte
                            // keeps the rest from starting downloads that would only be thrown away.
                            began.completeExceptionally(failure)
                            throw failure
                        } finally { began.complete(Unit) }
                    }.also { began.await() }
                }
                jobs.awaitAll()
            }

            setPackageState(key, AiModelInstallState.Verifying)
            formulaPackage.artifacts.filter { it.archive }.forEach { archive ->
                extractor.extract(File(staging, archive.fileName), File(staging, RUNTIME_DIRECTORY))
            }
            formulaPackage.dropped.forEach { path -> check(File(staging, path).deleteRecursively()) }
            check(formulaPackage.ready(staging)) { Strings.value_is_incomplete(formulaPackage.name) }
            File(staging, VERIFIED_MARKER).writeText(formulaPackage.marker)
            installStagedDirectory(staging, formulaPackage.directory)
            finishDownload(key) { current ->
                val next = current.withPackage(key, AiModelInstallState.Installed)
                if (key is PackageKey.Formula) next.copy(
                    formulaEngine = formulaEngineInUse(chosenFormulaEngine, next.installedFormulaEngines),
                ) else next
            }
            log.event("ai") {
                "${formulaPackage.name} installed in ${(System.nanoTime() - started) / 1_000_000_000} s; " +
                    "in use=${_state.value.formulaEngine.name}"
            }
        } catch (cancelled: CancellationException) {
            staging.deleteRecursively()
            _state.update { it.withPackage(key, AiModelInstallState.NotInstalled).launchDownloadEnded(key) }
            log.event("ai") { "${formulaPackage.name} download cancelled" }
            throw cancelled
        } catch (failure: Exception) {
            // The pane shows one short line, and several of the ways this fails — a redirect
            // refused, a TLS chain rejected, a digest mismatch — arrive with a message too terse to
            // act on. Which hop failed, and how far it got, goes to the debug log.
            log.failure("ai", "${formulaPackage.name} download after $completedBytes bytes", failure)
            staging.deleteRecursively()
            val failed = AiModelInstallState.Failed(failure.message?.takeIf { it.isNotBlank() } ?: Strings.download_failed)
            finishDownload(key) { it.withPackage(key, failed) }
        }
    }

    /**
     * One package's state alone. A copy, not a fresh [AiModelsState]: rebuilding the whole state
     * from the fields one download knows about would reset the others on every progress tick.
     */
    private fun setPackageState(key: PackageKey, install: AiModelInstallState) {
        _state.update { it.withPackage(key, install) }
    }

    private fun AiModelsState.withPackage(key: PackageKey, install: AiModelInstallState): AiModelsState = when (key) {
        is PackageKey.Formula -> withFormula(key.engine, install)
        PackageKey.Layout -> copy(pictureLayout = install)
        PackageKey.Reader -> copy(pictureReader = install)
        PackageKey.Gpu -> copy(gpuRuntime = install)
    }

    /**
     * Shows where a download ended and stops counting it as active, in one step: Download pressed
     * the moment the pane shows a failure is a retry, instead of being taken for the job that
     * published it and has not quite returned.
     */
    private fun finishDownload(key: PackageKey, finished: (AiModelsState) -> AiModelsState) {
        synchronized(downloads) {
            downloads.remove(key)
            _state.update { finished(it).launchDownloadEnded(key) }
        }
    }

    /** No longer [AiModelsState.launchDownload] once [key]'s download has ended, if it was that one. */
    private fun AiModelsState.launchDownloadEnded(key: PackageKey): AiModelsState =
        if (key is PackageKey.Formula && key.engine == launchDownload) copy(launchDownload = null) else this

    /** Which model formula recognition runs. Only an installed model can be chosen. */
    override fun selectFormulaEngine(engine: FormulaEngine) {
        if (_state.value.formula(engine) != AiModelInstallState.Installed) return
        chosenFormulaEngine = engine
        _state.update { it.copy(formulaEngine = engine) }
        log.event("ai") { "formula model in use: ${engine.name}" }
        choiceEdits.trySend { it.copy(formulaEngine = engine) }
    }

    /**
     * Reads memory, processor and graphics on the store's IO dispatcher: a few small files, and on
     * an NVIDIA machine or Windows a short-lived command or two. A reading that fails is reported
     * as nothing found — no memory, no graphics — so nothing but UniMERNet-T is recommended, and
     * PaddleOCR-VL is not offered for download.
     */
    override suspend fun readHardware(): HardwareReport = scope.async {
        val report = runCatching(hardware)
            .onFailure { log.failure("ai", "hardware reading", it) }
            .getOrDefault(HardwareReport(0L, ProcessorInfo(null, null, 0), emptyList()))
        log.event("ai") {
            "hardware read: memory=${report.memoryBytes / 1_000_000} MB, cores=${report.processor.cores}, " +
                "threads=${report.processor.threads}, graphics=" +
                report.graphics.joinToString { "${it.name} ${it.memoryBytes?.let { bytes -> "${bytes / 1_000_000} MB" } ?: "?"}" +
                    when {
                        it.virtual -> " (virtual)"
                        it.discrete -> " (card)"
                        else -> ""
                    } }
        }
        report
    }.await()

    /**
     * "Give me the best"'s OK: [engine] becomes the user's choice at once, and is fetched unless it
     * is installed.
     *
     * The choice is made before the model exists, which [selectFormulaEngine] never allows, and
     * [formulaEngineInUse] carries it from there: recognition stays on the best installed model
     * while the download runs, and the install hands it over. A failed download leaves recognition
     * where it was, and the row offers Retry.
     */
    override fun installAndUse(engine: FormulaEngine) {
        chosenFormulaEngine = engine
        _state.update { it.copy(formulaEngine = formulaEngineInUse(engine, it.installedFormulaEngines)) }
        log.event("ai") { "best model accepted: ${engine.name}; in use=${_state.value.formulaEngine.name}" }
        choiceEdits.trySend { it.copy(formulaEngine = engine) }
        if (_state.value.formula(engine) != AiModelInstallState.Installed) download(engine)
    }

    /**
     * Removes an installed formula model from this device.
     *
     * The state changes before any file goes, so no new recognition starts on a package being
     * deleted. One already running holds its graphs open and finishes, which on Linux outlives the
     * unlink. A deleted model in use hands recognition to the other one if it is installed —
     * [formulaEngineAfterDelete].
     *
     * The delete is remembered, and from then on no launch fetches that model unasked.
     */
    override fun delete(engine: FormulaEngine) {
        if (_state.value.formula(engine) != AiModelInstallState.Installed) return
        _state.update { current ->
            val next = current.withFormula(engine, AiModelInstallState.NotInstalled)
            next.copy(
                formulaEngine = formulaEngineAfterDelete(
                    selected = current.formulaEngine,
                    deleted = engine,
                    stillInstalled = next.installedFormulaEngines,
                ),
            )
        }
        log.event("ai") { "${engine.name} deleted; in use=${_state.value.formulaEngine.name}" }
        scope.launch {
            FormulaTokenizerDecoder.invalidate(File(packages.getValue(engine).directory,
                AiModelCatalog.formulaArtifacts(engine).last().fileName))
            packages.getValue(engine).directory.deleteRecursively()
            editPreferences { it.copy(deletedFormulaEngines = it.deletedFormulaEngines + engine) }
        }
    }

    /**
     * Removes the picture layout model. As with a formula model, the state changes first, so no new
     * conversion starts on a package being deleted; one already reading holds its graph open. It is
     * never fetched unasked, so there is no deletion to remember.
     */
    override fun deletePictureLayout() {
        if (_state.value.pictureLayout != AiModelInstallState.Installed) return
        _state.update { it.copy(pictureLayout = AiModelInstallState.NotInstalled) }
        log.event("ai") { "picture layout model deleted" }
        scope.launch { layoutPackage.directory.deleteRecursively() }
    }

    /**
     * Removes PaddleOCR-VL and its runtime. The state changes first, so no new reading starts on it;
     * a server already running keeps its files open until it stops. Never fetched unasked.
     */
    override fun deletePictureReader() {
        val readerPackage = readerPackage ?: return
        if (_state.value.pictureReader != AiModelInstallState.Installed) return
        _state.update { it.copy(pictureReader = AiModelInstallState.NotInstalled) }
        log.event("ai") { "picture reader deleted" }
        scope.launch { readerPackage.directory.deleteRecursively() }
    }

    /**
     * Removes the WebGPU runtime. The state changes first, so nothing new loads it. Only the switch
     * fetches it again: the first launch's choice, the one other fetch, is made once, so there is no
     * deletion to remember.
     */
    override fun deleteGpuRuntime() {
        val gpuPackage = gpuPackage ?: return
        if (_state.value.gpuRuntime != AiModelInstallState.Installed) return
        _state.update { it.copy(gpuRuntime = AiModelInstallState.NotInstalled) }
        log.event("ai") { "WebGPU runtime deleted" }
        scope.launch { gpuPackage.directory.deleteRecursively() }
    }

    /**
     * The graphics card switch. On downloads the runtime unless it is installed or on its way (a
     * press during the launch's check waits for the check); off keeps it, so turning the card on
     * again costs nothing. Either way the choice is remembered. [GpuAccelerator] reads it on every
     * session, so graphs move at their next use.
     */
    override fun useGraphicsCard(enabled: Boolean) {
        if (gpuPackage == null) return
        synchronized(graphicsCardSetting) {
            graphicsCardChoice = enabled
            _state.update { it.copy(graphicsCardEnabled = enabled, graphicsCardDecided = true) }
            log.event("ai") { "graphics card turned ${if (enabled) "on" else "off"}" }
            choiceEdits.trySend { it.copy(useGraphicsCard = enabled, graphicsCardDecided = true) }
        }
        if (enabled) fetchGpuRuntimeIfMissing()
    }

    /**
     * The first launch's choice for the graphics card switch ([FirstLaunchGraphicsCard]), set and
     * remembered as if the user had pressed it, with [reason] in the log. It never overrides the
     * user: once the switch has been decided, by a press or an earlier choice, it does nothing and
     * answers false. Nothing is downloaded; the choice is made once the runtime is there, or
     * without it when the answer is off.
     */
    internal fun chooseGraphicsCard(enabled: Boolean, reason: String): Boolean {
        if (gpuPackage == null) return false
        synchronized(graphicsCardSetting) {
            if (graphicsCardChoice != null || _state.value.graphicsCardDecided) return false
            _state.update { it.copy(graphicsCardEnabled = enabled, graphicsCardDecided = true) }
            log.event("ai") { "graphics card turned ${if (enabled) "on" else "off"} at first launch: $reason" }
            choiceEdits.trySend { it.copy(useGraphicsCard = enabled, graphicsCardDecided = true) }
        }
        return true
    }

    private fun fetchGpuRuntimeIfMissing() {
        val runtime = _state.value.gpuRuntime
        if (runtime == AiModelInstallState.NotInstalled || runtime is AiModelInstallState.Failed) downloadGpuRuntime()
    }

    /** The WebGPU plugin's verified library, or null until its package is installed. */
    fun installedGpuRuntime(): GpuRuntimeFiles? {
        val gpuPackage = gpuPackage ?: return null
        if (_state.value.gpuRuntime != AiModelInstallState.Installed) return null
        val library = gpuLibraryIn(File(gpuPackage.directory, RUNTIME_DIRECTORY))
        return if (library.isFile) GpuRuntimeFiles(library) else null
    }

    /** The plugin's library under [runtime], where the wheel keeps it. */
    private fun gpuLibraryIn(runtime: File): File =
        File(runtime, if (windows) "onnxruntime_ep_webgpu/onnxruntime_providers_webgpu.dll"
            else "onnxruntime_ep_webgpu/libonnxruntime_providers_webgpu.so")

    /** PaddleOCR-VL's verified files and the runtime's server, or null until the package is installed. */
    fun installedPictureReader(): PictureReaderFiles? {
        if (_state.value.pictureReader != AiModelInstallState.Installed) return null
        val directory = (readerPackage ?: return null).directory
        val server = serverIn(File(directory, RUNTIME_DIRECTORY)) ?: return null
        return PictureReaderFiles(
            model = File(directory, AiModelCatalog.PICTURE_READER_MODEL.fileName),
            projector = File(directory, AiModelCatalog.PICTURE_READER_PROJECTOR.fileName),
            server = server,
        )
    }

    /** The runtime's server under [runtime]: at its top, or one folder down as the Linux archive has it. */
    private fun serverIn(runtime: File): File? {
        val name = if (windows) "llama-server.exe" else "llama-server"
        return sequenceOf(File(runtime, name)).plus(runtime.listFiles().orEmpty().filter { it.isDirectory }.map { File(it, name) })
            .firstOrNull { it.isFile }
    }

    /** The verified picture layout graph, or null until its package is installed. */
    fun installedPictureLayoutFile(): File? {
        if (_state.value.pictureLayout != AiModelInstallState.Installed) return null
        return File(layoutPackage.directory, AiModelCatalog.PICTURE_LAYOUT_MODEL.fileName)
    }

    private suspend fun editPreferences(transform: (AiModelChoices) -> AiModelChoices) {
        preferencesLock.withLock {
            try {
                preferences.save(transform(preferences.load()))
            } catch (failure: Exception) {
                log.failure("ai", "model preferences write", failure)
            }
        }
    }

    /** Returns verified FormulaNet-S files for the runtime, or null until the whole package exists. */
    fun installedFormulaFiles(): FormulaModelFiles? {
        if (_state.value.formulaLatex != AiModelInstallState.Installed) return null
        val directory = packages.getValue(FormulaEngine.FormulaNetS).directory
        return FormulaModelFiles(
            model = File(directory, AiModelCatalog.FORMULA_MODEL.fileName),
            tokenizer = File(directory, AiModelCatalog.FORMULA_TOKENIZER.fileName),
        )
    }

    /** One UniMERNet variant's verified graphs and tokenizer, or null until its whole package exists. */
    fun installedUniMerNetFiles(engine: FormulaEngine = FormulaEngine.UniMerNetTiny): UniMerNetFiles? {
        if (engine == FormulaEngine.FormulaNetS || _state.value.formula(engine) != AiModelInstallState.Installed) return null
        val formulaPackage = packages.getValue(engine)
        val directory = formulaPackage.directory
        val (encoder, decoder, tokenizer) = formulaPackage.artifacts
        return UniMerNetFiles(
            encoder = File(directory, encoder.fileName),
            decoder = File(directory, decoder.fileName),
            tokenizer = File(directory, tokenizer.fileName),
        )
    }

    /** Opens the bundled multilingual PP-OCRv6 Small recognizer. */
    fun openTextModel(): InputStream = openBundled(AiModelCatalog.TEXT_MODEL)

    /** Opens the bundled PP-OCRv6 Small CTC dictionary. */
    fun openTextDictionary(): InputStream = openBundled(AiModelCatalog.TEXT_DICTIONARY)

    /**
     * Opens the bundled PP-OCRv6 Small text detector.
     *
     * The complete 31.1 MB OCR package is bundled so text recognition works offline immediately.
     */
    fun openDetectionModel(): InputStream = openBundled(AiModelCatalog.DETECTION_MODEL)

    private fun openBundled(artifact: BundledArtifact): InputStream =
        bundled.open(artifact.fileName) ?: error(Strings.value_is_not_bundled(artifact.fileName))

    /** Cancels any download under way; a cancelled download removes its staging directory. */
    override fun close() {
        scope.cancel()
    }

    /**
     * All three bundled OCR files, verified together.
     *
     * Together because they are one capability: the detector finds the lines and the recognizer
     * reads them, and either one alone reads a picture as nothing. A half-verified pipeline reported
     * as Installed would be a promise recognition cannot keep.
     */
    private fun verifyBundledTextModel(): AiModelInstallState = try {
        AiModelCatalog.BUNDLED_TEXT.forEach { artifact ->
            openBundled(artifact).use { input ->
                val (length, sha256) = input.digest()
                require(length == artifact.bytes && sha256 == artifact.sha256) {
                    Strings.value_failed_verification(artifact.fileName)
                }
            }
        }
        log.event("ai") { "bundled OCR verified: ${AiModelCatalog.TEXT_MODEL_NAME}" }
        AiModelInstallState.Installed
    } catch (failure: Exception) {
        log.failure("ai", "bundled OCR verification", failure)
        AiModelInstallState.Failed(Strings.bundled_ocr_model_is_unavailable)
    }

    /**
     * Installed when every file is there at its pinned size, after one full SHA-256 pass whose
     * result the marker remembers. A marker for different pins — another model in the same slot —
     * is no marker, so a changed catalog verifies again rather than trusting the old files. A marker
     * that names every pin and more — a package that has since dropped a file — still vouches for
     * the files it names, and is rewritten for the package as it is now.
     */
    private fun verifyInstalledPackage(formulaPackage: ModelPackage): AiModelInstallState {
        val directory = formulaPackage.directory
        if (!directory.isDirectory) return AiModelInstallState.NotInstalled
        formulaPackage.retired.forEach { name ->
            val file = File(directory, name)
            if (file.isFile && file.delete()) log.event("ai") { "removed $name from ${formulaPackage.name}'s slot" }
        }
        // Left by an install made before the package dropped it. Nothing has loaded it yet: the
        // launch checks the packages before any model or runtime is opened.
        formulaPackage.dropped.forEach { path ->
            val unwanted = File(directory, path)
            if (unwanted.exists() && unwanted.deleteRecursively()) log.event("ai") { "removed $path from ${formulaPackage.name}'s slot" }
        }
        return try {
            val marker = File(directory, VERIFIED_MARKER)
            val written = if (marker.isFile) marker.readText() else null
            if (written?.lines()?.containsAll(formulaPackage.marker.lines()) != true) {
                formulaPackage.artifacts.forEach { artifact -> verifyFile(File(directory, artifact.fileName), artifact) }
                marker.writeText(formulaPackage.marker)
            } else {
                formulaPackage.artifacts.forEach { artifact ->
                    val file = File(directory, artifact.fileName)
                    require(file.isFile && file.length() == artifact.bytes) { Strings.value_is_incomplete(artifact.fileName) }
                }
                if (written != formulaPackage.marker) marker.writeText(formulaPackage.marker)
            }
            require(formulaPackage.ready(directory)) { Strings.value_is_incomplete(formulaPackage.name) }
            AiModelInstallState.Installed
        } catch (failure: Exception) {
            log.failure("ai", "${formulaPackage.name} verification", failure)
            AiModelInstallState.NotInstalled
        }
    }

    private fun verifyFile(file: File, artifact: ModelArtifact) {
        require(file.isFile && file.length() == artifact.bytes) { Strings.value_is_incomplete(artifact.fileName) }
        val (_, sha256) = file.inputStream().use { it.digest() }
        require(sha256 == artifact.sha256) { Strings.value_failed_verification(artifact.fileName) }
    }

    private fun installStagedDirectory(staging: File, destination: File) {
        packages.values.firstOrNull { it.directory == destination }?.artifacts?.lastOrNull()?.let {
            FormulaTokenizerDecoder.invalidate(File(destination, it.fileName))
        }
        if (destination.exists()) destination.deleteRecursively()
        try {
            Files.move(staging.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(staging.toPath(), destination.toPath())
        }
    }

    /** A process kill cannot run the coroutine's cleanup block, so discard its private staging dir. */
    private fun cleanupStaleDownloads() {
        val prefixes = (packages.values + layoutPackage + listOfNotNull(readerPackage, gpuPackage)).map { ".${it.directory.name}-" }
        modelsRoot.listFiles()
            ?.filter { file -> prefixes.any(file.name::startsWith) && file.name.endsWith(".part") }
            ?.forEach(File::deleteRecursively)
    }

    private fun File.mkdirsOrThrow() {
        require(isDirectory || mkdirs()) { Strings.cannot_create_model_directory }
    }

    /** One model package's files: where they install, what they are, and its name in a log line. */
    private class ModelPackage(
        val directory: File,
        val artifacts: List<ModelArtifact>,
        val name: String,
        /** Whether what the package unpacked is there too: checked at install and on every launch. */
        val ready: (File) -> Boolean = { true },
        /** Files an earlier version of the package held and this one does not: removed when found. */
        val retired: List<String> = emptyList(),
        /**
         * What the package's archive unpacks that the app does not keep, relative to the package:
         * deleted before the package installs, and from an install made before.
         */
        val dropped: List<String> = emptyList(),
    ) {
        val marker: String = artifacts.joinToString("\n") { "${it.fileName}:${it.bytes}:${it.sha256}" }
        val totalBytes: Long = artifacts.sumOf(ModelArtifact::bytes)
    }

    /** What one download is of: a formula model's package, the picture layout model's, PaddleOCR-VL's or the WebGPU runtime's. */
    private sealed interface PackageKey {
        data class Formula(val engine: FormulaEngine) : PackageKey
        data object Layout : PackageKey
        data object Reader : PackageKey
        data object Gpu : PackageKey
    }

    data class FormulaModelFiles(val model: File, val tokenizer: File)

    /** PaddleOCR-VL's language model and vision projector, and the llama.cpp server that runs them. */
    data class PictureReaderFiles(val model: File, val projector: File, val server: File)

    /**
     * The WebGPU plugin's library, which ONNX Runtime registers as
     * [AiModelCatalog.GPU_RUNTIME_PROVIDER]. On Windows the shader compiler it loads sits beside it.
     */
    data class GpuRuntimeFiles(val library: File)
    data class UniMerNetFiles(val encoder: File, val decoder: File, val tokenizer: File)

    companion object {
        /** Android's model directory name, beside `notes.db` in the data directory. */
        const val DIRECTORY = "ai_models"
        private const val VERIFIED_MARKER = ".verified"
        private const val COPY_BUFFER_BYTES = 64 * 1024

        /** How many of one package's files download at once. Packages do not share them. */
        private const val ARTIFACT_LANES = 2

        /**
         * Each package's install slot, named as on Android. A slot is **deliberately not renamed**
         * when the model inside it changes: [installStagedDirectory] deletes the destination before
         * moving the new package in, so reusing one path keeps exactly one copy on disk, and the
         * package's verification marker is what says which model is in there.
         */
        internal fun slot(engine: FormulaEngine): String = when (engine) {
            FormulaEngine.UniMerNetSmall -> "unimernet-small-v1"
            FormulaEngine.FormulaNetS -> "pp-formulanet-s-v1"
            FormulaEngine.UniMerNetTiny -> "unimernet-tiny-v1"
            FormulaEngine.UniMerNetBase -> "unimernet-base-v1"
        }

        /** The picture layout model's install slot, under the same never-renamed rule as [slot]. */
        internal const val PICTURE_LAYOUT_SLOT = "pp-doclayoutv3-v1"

        /** SLANet+'s graph, which the layout slot held beside the layout graph until tables went to PaddleOCR-VL. */
        internal const val RETIRED_TABLE_MODEL = "slanet-plus.onnx"

        /** PaddleOCR-VL's install slot, same rule, and where its runtime is unpacked inside it. */
        internal const val PICTURE_READER_SLOT = "paddleocr-vl-v1"
        internal const val RUNTIME_DIRECTORY = "runtime"

        /** The WebGPU runtime's install slot, same rule; its wheel unpacks into [RUNTIME_DIRECTORY] too. */
        internal const val GPU_RUNTIME_SLOT = "webgpu-ep-v1"

        /**
         * The Windows wheel's Direct3D 12 Agility SDK, relative to the slot: a preview whose
         * license is time-limited and grants no right to distribute, so it is never installed.
         * The plugin turns to it only when Windows' Developer Mode is on, and otherwise runs on
         * Windows' own Direct3D 12. Should a card fail without it, the self-test keeps the models
         * on the processor.
         */
        internal const val GPU_RUNTIME_AGILITY_SDK = "$RUNTIME_DIRECTORY/onnxruntime_ep_webgpu/D3D12"

        private fun InputStream.digest(): Pair<Long, String> {
            val digest = MessageDigest.getInstance("SHA-256")
            var length = 0L
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            while (true) {
                val count = read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
                length += count
            }
            return length to digest.digest().hex()
        }

        private fun AiModelInstallState.label(): String = when (this) {
            is AiModelInstallState.Failed -> "failed"
            else -> this::class.simpleName.orEmpty().lowercase()
        }
    }
}
