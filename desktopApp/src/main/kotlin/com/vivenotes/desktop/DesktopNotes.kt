package com.vivenotes.desktop

import com.vivenotes.ai.AiModelStore
import com.vivenotes.ai.FirstLaunchGraphicsCard
import com.vivenotes.ai.GpuAccelerator
import com.vivenotes.data.NotebookFiles
import com.vivenotes.math.BundledMathRuntime
import com.vivenotes.math.MathEngineRuntime
import com.vivenotes.math.UvMathRuntime
import com.vivenotes.data.InkSource
import com.vivenotes.data.NotesLibrary
import com.vivenotes.data.OnlineImages
import com.vivenotes.data.PictureCamera
import com.vivenotes.data.PictureLibrary
import com.vivenotes.data.onlineImageSearch
import com.vivenotes.desktop.camera.desktopCamera
import com.vivenotes.diagnostics.DebugLog
import com.vivenotes.startup.FirstLaunchTask
import com.vivenotes.workspace.WorkspaceSession
import com.vivenotes.workspace.formatCreated
import com.vivenotes.workspace.formatUpdated
import com.vivenotes.ui.ribbon.settings.InterfaceSettings
import com.vivenotes.workspace.InputSettings
import com.vivenotes.workspace.KeyBindings
import com.vivenotes.workspace.ViewSettings
import com.vivenotes.workspace.EditorDefaults
import com.vivenotes.workspace.ShapeToolSettings
import com.vivenotes.workspace.ShapeRecognitionSettings
import com.vivenotes.workspace.InkSettings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.awt.Frame
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds

/**
 * This process's notes, from launch to the last window closing: the library in the platform data
 * directory, the workspace session every window shows, and the daily upkeep Android runs through
 * WorkManager.
 *
 * [scope] must run on the UI thread — [MainScope] is the Swing event thread, where Compose runs too
 * — because the session is confined to the thread that updates it.
 */
internal class DesktopNotes(
    private val library: NotesLibrary,
    private val scope: CoroutineScope,
    private val maintenanceInterval: Duration = 24.hours,
    private val interfaceStore: InterfaceSettingsFile? = null,
    private val viewStore: ViewSettingsFile? = null,
    private val editorStore: EditorDefaultsFile? = null,
    private val shapeStore: ShapeSettingsFile? = null,
    private val keyStore: KeyBindingsFile? = null,
    private val inputStore: InputSettingsFile? = null,
    val thumbnails: DesktopVideoThumbnails? = null,
    private val log: DebugLog = DebugLog(),
    /** Account and sync, Android's; null in tests and builds that run without them. */
    val sync: DesktopSync? = null,
    private val inkSource: InkSource = library.repository,
    /** The recognition models in the data directory, managed from Settings → Models. */
    val aiModels: AiModelStore? = null,
    /**
     * The graphics card the OCR and layout models run on, once the WebGPU runtime is installed and
     * the card's self-test has found it faster than the processor; null runs them on the processor.
     */
    val graphicsCard: GpuAccelerator? = null,
    /**
     * The first launch's choice between the processor and [graphicsCard], which sets the switch
     * for the user; started with the notes.
     */
    private val graphicsCardChoice: FirstLaunchGraphicsCard? = null,
    /** The math engine's Python and SymPy: the package's own, or installed by uv at launch. */
    val mathRuntime: MathEngineRuntime? = null,
    private val inkStore: InkSettingsFile? = null,
    private val recognitionStore: RecognitionSettingsFile? = null,
    /** Scratch space for this profile: where Import ▸ File stages the document it reads. */
    private val cacheDirectory: File = File(System.getProperty("java.io.tmpdir"), "vivenotes-cache"),
    /** The page to open on at launch, and where the one settled on is written for the next. */
    private val lastPageStore: LastPageFile? = null,
    lastPageDelay: Duration = WorkspaceSession.LAST_PAGE_DELAY_MILLIS.milliseconds,
    /** This device's handwriting spell checking settings and personal dictionary; none in tests. */
    private val handwritingSpelling: com.vivenotes.spelling.HandwritingSpelling? = null,
) {
    /** The process's one recognition engine, for Draw's math and Convert to text alike. */
    private val recognitionDelegate = lazy {
        aiModels?.let { com.vivenotes.ai.OnnxInkRecognitionEngine(it, log = log, graphicsCard = graphicsCard) }
    }
    private val drawMathDelegate = lazy {
        if (aiModels != null && mathRuntime != null) {
            com.vivenotes.ai.DesktopDrawMath(aiModels, mathRuntime.engine, log, recognitionDelegate.value)
        } else null
    }
    val drawMath: com.vivenotes.ui.ribbon.draw.DrawMath? get() = drawMathDelegate.value

    /** PaddleOCR-VL's server when its package is installed (Settings → Models): started on demand. */
    private val pictureRuntime = lazy {
        aiModels?.let { models ->
            com.vivenotes.picturereading.PictureVlRuntime({ models.installedPictureReader() }, log,
                logFile = File(cacheDirectory, "paddleocr-vl.log"))
        }
    }

    /**
     * Convert to text's reader of pictures, on the shared engine; none without the models. With
     * PaddleOCR-VL installed it reads through that; `VIVE_PICTURE_VL_URL` names a developer's own
     * PaddleOCR-VL server (llama-server with `-sp`) to read through instead.
     */
    val pictureReader: com.vivenotes.picturereading.PictureReader? by lazy {
        val models = aiModels ?: return@lazy null
        val server = System.getenv("VIVE_PICTURE_VL_URL")?.takeIf(String::isNotBlank)
        val vl: (suspend () -> com.vivenotes.picturereading.PictureVlModel?)? = if (server != null) {
            log.event("picture") { "PaddleOCR-VL server configured" }
            val client = com.vivenotes.picturereading.PictureVlClient(server, log)
            ({ client.takeIf { it.available() } })
        } else pictureRuntime.value?.let { runtime -> ({ runtime.model() }) }
        recognitionDelegate.value?.let { com.vivenotes.picturereading.DesktopPictureReader(it, models, log, vl) }
    }
    /** The setup this launch is doing by itself, for the top bar's badge; empty once it is done. */
    val firstLaunchTasks: kotlinx.coroutines.flow.Flow<Set<FirstLaunchTask>> =
        com.vivenotes.startup.firstLaunchTasks(mathRuntime, aiModels, graphicsCardChoice?.running)

    val search = com.vivenotes.search.DesktopContentSearch(library.repository, library.attachments,
        com.vivenotes.search.SearchProcessPool(log = log), log)
    /** What browsers and documents copy as HTML, so a paste keeps their headings, lists and marks. */
    val clipboardHtml = com.vivenotes.data.SystemClipboardContent(log)
    private val sessionJob = SupervisorJob(scope.coroutineContext[Job])
    var editorDefaults by mutableStateOf(editorStore?.load() ?: EditorDefaults())
        private set
    var shapeSettings by mutableStateOf(shapeStore?.load() ?: ShapeToolSettings())
        private set
    var inkSettings by mutableStateOf(inkStore?.load() ?: InkSettings())
        private set
    /** The page this launch reopens, as the last one left it. */
    private val lastPage = lastPageStore?.load()

    init {
        // Its ink is read while the window is built: the window's own read then finds it decoded.
        lastPage?.let { page ->
            scope.launch(Dispatchers.Default) {
                try {
                    inkSource.loadInk(page.pageId)
                    log.event("storage") { "last page's ink read ahead" }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    log.failure("storage", "read the last page's ink ahead", error)
                }
            }
        }
    }

    var recognitionSettings by mutableStateOf(recognitionStore?.load() ?: ShapeRecognitionSettings.Default)
        private set
    val session = WorkspaceSession(library.repository, CoroutineScope(scope.coroutineContext + sessionJob), ::formatCreated,
        updatedLabel = { formatUpdated(it) }, editorDefaults = editorDefaults,
        shapeSettings = shapeSettings, inkSettings = inkSettings, recognitionSettings = recognitionSettings,
        log = log, inkSource = inkSource,
        maySeedStarter = sync?.accounts?.let { accounts -> { accounts.maySeedStarter() } },
        remoteInk = sync?.accounts?.remoteInk, notebookCloud = sync?.notebookCloud,
        lastPage = lastPage, onLastPage = ::rememberLastPage,
        lastPageDelayMillis = lastPageDelay.inWholeMilliseconds)

    /**
     * The open page's spelling marks and the personal dictionary. The page is read on the shared
     * engine, so without the models nothing is checked; the dictionary is still there.
     */
    val spelling: com.vivenotes.spelling.InkSpelling? = handwritingSpelling?.let {
        com.vivenotes.spelling.DesktopInkSpelling(it, session.state, { recognitionDelegate.value }, library.repository,
            CoroutineScope(scope.coroutineContext + sessionJob), log)
    }

    /** Once per page settled on, never per click; a failed write leaves the earlier page for next launch. */
    private fun rememberLastPage(page: com.vivenotes.workspace.LastPage) {
        val store = lastPageStore ?: return
        try {
            store.save(page)
        } catch (error: Exception) {
            log.failure("settings", "save last page", error)
        }
    }

    init {
        // What undo, redo and the clipboard can still put back on a page; the picture sweep asks.
        library.attachments.hold(session) { session.heldPictures() }
    }

    fun updateEditorDefaults(defaults: EditorDefaults) {
        val value = defaults.normalized()
        if (value == editorDefaults) return
        editorStore?.save(value)
        editorDefaults = value
        log.event("settings") { "editor defaults saved" }
    }
    fun updateShapeSettings(settings: ShapeToolSettings) {
        if (settings == shapeSettings) return
        shapeStore?.save(settings)
        shapeSettings = settings
        log.event("settings") { "shape preferences saved" }
    }

    fun updateInkSettings(settings: InkSettings) {
        val value = settings.normalized()
        if (value == inkSettings) return
        try {
            inkStore?.save(value)
            inkSettings = value
            log.event("settings") { "ink preferences saved" }
        } catch (error: Exception) {
            log.failure("settings", "save ink preferences", error)
        }
    }

    /** Shape recognition changes arrive one checkbox at a time and are written at once. */
    fun updateRecognitionSettings(settings: ShapeRecognitionSettings) {
        val value = settings.normalized()
        if (value == recognitionSettings) return
        try {
            recognitionStore?.save(value)
            recognitionSettings = value
            log.event("settings") {
                "shape recognition preferences saved: automatic=${value.automatic}, kinds=${value.enabledKinds.size}"
            }
        } catch (error: Exception) {
            log.failure("settings", "save shape recognition preferences", error)
        }
    }

    var interfaceSettings by mutableStateOf(interfaceStore?.load() ?: InterfaceSettings())
        private set

    fun updateInterfaceSettings(settings: InterfaceSettings) {
        val value = settings.normalized()
        interfaceStore?.save(value)
        interfaceSettings = value
        log.event("settings") { "interface preferences saved" }
    }

    var keyBindings by mutableStateOf(keyStore?.load() ?: KeyBindings.Default)
        private set

    /** Written at once: a shortcut changes one press at a time, never a stream of them. */
    fun updateKeyBindings(bindings: KeyBindings) {
        if (bindings == keyBindings) return
        keyStore?.save(bindings)
        keyBindings = bindings
        log.event("settings") { "keyboard shortcuts saved" }
    }

    var inputSettings by mutableStateOf(inputStore?.load() ?: InputSettings())
        private set

    /** Written at once, like a shortcut: a toggle changes one click at a time. */
    fun updateInputSettings(settings: InputSettings) {
        if (settings == inputSettings) return
        inputStore?.save(settings)
        inputSettings = settings
        log.event("settings") { "input preferences saved: drawWithFinger=${settings.drawWithFinger}" }
    }

    var viewSettings by mutableStateOf(viewStore?.load() ?: ViewSettings())
        private set
    private var viewSave: Job? = null

    /**
     * Shown at once, written [VIEW_SAVE_DELAY] later: Ctrl+wheel reports a zoom per notch, and one
     * gesture should be one write. [close] writes one still pending.
     */
    fun updateViewSettings(settings: ViewSettings) {
        val value = settings.normalized()
        if (value == viewSettings) return
        viewSettings = value
        val store = viewStore ?: return
        viewSave?.cancel()
        viewSave = scope.launch {
            delay(VIEW_SAVE_DELAY)
            store.save(value)
            log.event("settings") { "view preferences saved" }
        }
    }
    private var maintenance: Job? = null

    /**
     * The Picture menu's "Search online": one for the process, so every window shares its preview
     * cache. Building it opens no connection; only a search does.
     */
    private val onlineImages: OnlineImages by lazy { onlineImageSearch(DesktopBuildInfo.version, log) }

    /** The Picture menu's "Camera"; null where the desktop has no way to drive one. */
    private val camera: PictureCamera? by lazy { desktopCamera(log) }

    /** Pictures for a window: its file dialog opens over [owner]. */
    fun pictures(owner: Frame?): PictureLibrary =
        DesktopPictures(library.attachments, onlineImages, camera) { title -> choosePictureFile(owner, title) }

    /** `.vive` export and import for a window: their file dialogs open over [owner]. */
    fun notebookFiles(owner: Frame?): NotebookFiles = DesktopNotebookFiles(
        library.transfers,
        chooseSave = { name, directory -> chooseNotebookDestination(owner, name, directory) },
        chooseOpen = { directory -> chooseNotebookSource(owner, directory) },
    )

    /** Import ▸ File for a window: its file chooser opens over [owner], in the folder the last one ended in. */
    fun fileImporter(owner: Frame?): com.vivenotes.fileimport.FileImportService {
        var directory: File? = null
        return com.vivenotes.fileimport.FileImporter(cacheDirectory, chooseFile = {
            try {
                withContext(FlatpakFileDialogs.dispatcher) { chooseImportDocument(owner, directory) }
                    ?.also { directory = it.absoluteFile.parentFile }
                    ?.path
            } finally {
                owner?.repaint()
            }
        }, log = log)
    }

    fun pdfExporter(owner: Frame?): com.vivenotes.pdf.PdfExportService = DesktopPdfExport(
        com.vivenotes.pdf.PdfExporter(library.repository, library.attachments, log = log),
        chooseSave = { name, directory -> choosePdfDestination(owner, name, directory) },
        onUpdate = { owner?.repaint() },
    )
    private var closing: Job? = null

    /** Starts reading the notes, and the upkeep. Only once AWT's toolkit has been chosen. */
    fun start() {
        log.event("app") { "session starting" }
        session.start()
        sync?.start()
        graphicsCardChoice?.start()
        // Each task logs its own steps; this says when the setup as a whole begins and ends.
        CoroutineScope(scope.coroutineContext + sessionJob).launch {
            var running = emptySet<FirstLaunchTask>()
            firstLaunchTasks.collect { tasks ->
                if (tasks.isNotEmpty()) log.event("app") { "first launch tasks: ${tasks.joinToString()}" }
                else if (running.isNotEmpty()) log.event("app") { "first launch tasks done" }
                running = tasks
            }
        }
        // Off the UI thread: a backup copies the whole database.
        maintenance = scope.launch(Dispatchers.IO) {
            while (isActive) {
                library.maintain()
                delay(maintenanceInterval)
            }
        }
    }

    /**
     * Writes what is still pending, stops observing and the upkeep, closes the database, and then
     * runs [done] — the window's own close. A second request while that is under way adds nothing.
     */
    fun close(done: () -> Unit) = close(done) {}

    /** [close], and [keptOpen] instead of [done] when ink changes could not be saved and the notes stay open. */
    fun close(done: () -> Unit, keptOpen: () -> Unit) {
        if (closing != null) return
        log.event("app") { "closing" }
        closing = scope.launch {
            try {
                if (viewSave?.isActive == true) {
                    viewSave?.cancel()
                    viewStore?.save(viewSettings)
                    log.event("settings") { "view preferences saved" }
                }
                session.flush()
            } finally {
                // Also check when an earlier preferences write or flush threw before returning.
                if (!session.state.value?.pendingInkEdits.isNullOrEmpty()) {
                    log.event("app") { "close deferred: ink changes could not be saved" }
                    // Keep the visible error and pending rows available for another edit or close
                    // request to retry. The database and its observer scope must remain alive.
                    closing = null
                    keptOpen()
                } else {
                    sessionJob.cancel()
                    // After the flush, so its writes are in the outbox the final push sends.
                    sync?.stop()
                    maintenance?.cancelAndJoin()
                    // A model download or an install under way stops here; neither leaves a half
                    // package that later reads as installed.
                    if (drawMathDelegate.isInitialized()) drawMathDelegate.value?.close()
                    if (recognitionDelegate.isInitialized()) recognitionDelegate.value?.close()
                    if (pictureRuntime.isInitialized()) pictureRuntime.value?.close()
                    // Before the card it waits on; a choice under way is made at the next launch.
                    graphicsCardChoice?.close()
                    // After the engine, whose sessions were the card's; a self-test under way stops.
                    graphicsCard?.close()
                    aiModels?.close()
                    mathRuntime?.close()
                    search.close()
                    library.attachments.releaseHold(session)
                    library.close()
                    log.event("app") { "closed" }
                    done()
                }
            }
        }
    }

    companion object {
        val VIEW_SAVE_DELAY = 500.milliseconds

        fun open(profile: DesktopProfile = DesktopProfile.fromProperty(), log: DebugLog = DebugLog()): DesktopNotes {
            val directories = profile.directories()
            val library = NotesLibrary.open(directories.data, directories.cache, log)
            // One file for the model choices and the graphics card's verdict alike.
            val aiSettings = AiSettingsFile(File(directories.config, "ai.properties"))
            val aiModels = AiModelStore(File(directories.data, AiModelStore.DIRECTORY), aiSettings, log = log, autoDownload = true)
            val graphicsCard = GpuAccelerator(aiModels, aiSettings, log)
            return DesktopNotes(library, MainScope(),
                interfaceStore = InterfaceSettingsFile(File(directories.config, "interface.properties")),
                viewStore = ViewSettingsFile(File(directories.config, "view.properties")),
                editorStore = EditorDefaultsFile(File(directories.config, "editor.properties")),
                shapeStore = ShapeSettingsFile(File(directories.config, "shape.properties")),
                inkStore = InkSettingsFile(File(directories.config, "ink.properties")),
                recognitionStore = RecognitionSettingsFile(File(directories.config, "recognition.properties")),
                keyStore = KeyBindingsFile(File(directories.config, "keyboard.properties")),
                inputStore = InputSettingsFile(File(directories.config, "input.properties")),
                lastPageStore = LastPageFile(File(directories.config, "last-page.properties")),
                handwritingSpelling = com.vivenotes.spelling.HandwritingSpelling(File(directories.config, "spelling.properties"),
                    File(directories.data, com.vivenotes.spelling.HandwritingSpelling.PERSONAL_WORDS), log),
                thumbnails = DesktopVideoThumbnails(File(directories.data, "video_thumbnails")), log = log,
                sync = DesktopSync(library, profile, DesktopSyncIdentity.current(profile, DesktopBuildInfo.version), log),
                aiModels = aiModels,
                graphicsCard = graphicsCard,
                graphicsCardChoice = FirstLaunchGraphicsCard(aiModels, graphicsCard, log),
                mathRuntime = BundledMathRuntime.forThisApp(File(directories.data, UvMathRuntime.DIRECTORY), log),
                cacheDirectory = directories.cache)
        }
    }
}
