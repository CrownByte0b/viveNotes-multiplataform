package com.vivenotes.desktop.performance

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.vivenotes.data.AppDirectories
import com.vivenotes.desktop.CopyOnlyDrops
import com.vivenotes.desktop.DesktopApp
import com.vivenotes.desktop.DesktopNotes
import com.vivenotes.desktop.DesktopProfile
import com.vivenotes.desktop.initialWindowSize
import com.vivenotes.desktop.minimumWindowSize
import com.vivenotes.desktop.primaryMonitorArea
import com.vivenotes.desktop.titlebar.TitleBar
import com.vivenotes.desktop.touch.DesktopTouch
import com.vivenotes.desktop.useX11WindowClass
import com.vivenotes.diagnostics.DebugLog
import com.vivenotes.localization.Localization
import com.vivenotes.workspace.PageContent
import com.vivenotes.workspace.WorkspaceState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.jetbrains.skiko.SkiaLayer
import org.jetbrains.skiko.SkikoRenderDelegate
import java.awt.Container
import java.awt.Frame
import java.io.File
import java.lang.management.ManagementFactory
import java.util.concurrent.ConcurrentLinkedQueue
import javax.swing.SwingUtilities
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * Opt-in page and notebook load benchmark of the real desktop app; not a test.
 *
 * Launches the app exactly as `Main.kt`'s X11 window does, on the production profile of a scratch
 * profile the runner (`benchmarks/page-load/run.py`) prepared, and drives it with the transitions a
 * click sends (`WorkspaceSession.update { it.selectPage(id) }` / `selectSection`). It observes and
 * never requests frames: the session's state through an unconfined collector (set on the EDT), the
 * app's own `--debug` events, and the SkiaLayer's existing render callbacks (Compose's recomposition,
 * layout and drawing; not presentation).
 *
 * Properties: `vivenotes.bench.root` (absolute; every app directory must lie under it, or nothing
 * opens), `vivenotes.bench.plan` (JSON: steps, cycles, quietMillis) and `vivenotes.bench.out`.
 */
object PageLoadProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        val mainNanos = System.nanoTime()
        val root = File(requireNotNull(System.getProperty("vivenotes.bench.root")) { "vivenotes.bench.root is required" })
        require(root.isAbsolute) { "vivenotes.bench.root must be absolute" }
        val rootPath = root.canonicalFile.toPath()
        for (directory in listOf(AppDirectories.data(), AppDirectories.config(), AppDirectories.cache())) {
            check(directory.canonicalFile.toPath().startsWith(rootPath)) {
                "Refusing to run: $directory is outside the benchmark root (set absolute XDG_*_HOME)"
            }
        }
        val plan = BenchPlan.parse(File(requireNotNull(System.getProperty("vivenotes.bench.plan"))).readText())
        val output = File(requireNotNull(System.getProperty("vivenotes.bench.out")))
        val recorder = BenchRecorder(jvmStartNanos(mainNanos), mainNanos)
        val log = DebugLog(enabled = true, output = recorder::log)
        val profile = DesktopProfile.PRODUCTION

        // Main.kt's STANDARD branch, word for word apart from the probe.
        System.setProperty("awt.toolkit.name", "XToolkit")
        useX11WindowClass(profile)
        DesktopTouch.prepareX11(log)
        runBlocking { Localization.initialize(log = log) }
        val notes = DesktopNotes.open(profile, log)
        recorder.mark("notesOpened")
        CoroutineScope(Dispatchers.Unconfined).launch {
            notes.session.state.collect { state -> recorder.state(state) }
        }
        notes.start()
        recorder.mark("sessionStarted")
        val spellingOn = notes.spelling?.enabled?.value == true

        thread(name = "page-load-probe", isDaemon = true) {
            val report = try {
                Driver(notes, recorder, plan, spellingOn).run()
            } catch (failure: Throwable) {
                failure.printStackTrace()
                buildJsonObject { put("schema", BenchPlan.SCHEMA); put("error", failure.toString()) }
            }
            output.parentFile?.mkdirs()
            output.writeText(Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), report) + "\n")
            SwingUtilities.invokeLater { notes.close { exitProcess(0) } }
        }

        val monitor = primaryMonitorArea()
        val initialSize = initialWindowSize(monitor)
        application {
            Window(
                onCloseRequest = { notes.close(::exitApplication) },
                title = profile.windowTitle,
                state = rememberWindowState(size = DpSize(initialSize.width.dp, initialSize.height.dp)),
            ) {
                val systemDarkTheme = isSystemInDarkTheme()
                val titleBar = remember(window) { TitleBar(window, notes.interfaceSettings.darkTheme ?: systemDarkTheme, log) }
                LaunchedEffect(window) {
                    recorder.attach(window)
                    window.minimumSize = minimumWindowSize(monitor)
                    DesktopTouch.attachX11(window, log)
                    DesktopTouch.attachPointers(window, log)
                    CopyOnlyDrops.install(window, log)
                }
                DesktopApp(notes, window, log, profile.developmentBuild, updates = null, onDarkThemeChange = { titleBar.dark = it })
            }
        }
    }

    /** The JVM's start on the [System.nanoTime] scale, from its wall-clock start time. */
    private fun jvmStartNanos(mainNanos: Long): Long {
        val sinceStartMillis = System.currentTimeMillis() - ManagementFactory.getRuntimeMXBean().startTime
        return mainNanos - sinceStartMillis * 1_000_000
    }
}

/** What to do after launch: page and section steps, repeated [cycles] times. */
internal data class BenchPlan(val steps: List<BenchStep>, val cycles: Int, val quietMillis: Long, val settleTimeoutMillis: Long) {
    companion object {
        const val SCHEMA = "vive-page-load/1"
        fun parse(text: String): BenchPlan {
            val json = Json.parseToJsonElement(text).jsonObject
            return BenchPlan(
                steps = json.getValue("steps").jsonArray.map { element ->
                    val step = element.jsonObject
                    BenchStep(step.getValue("kind").jsonPrimitive.content, step.getValue("id").jsonPrimitive.content,
                        step["label"]?.jsonPrimitive?.content.orEmpty())
                },
                cycles = json["cycles"]?.jsonPrimitive?.int ?: 1,
                quietMillis = json["quietMillis"]?.jsonPrimitive?.long ?: 500,
                settleTimeoutMillis = json["settleTimeoutMillis"]?.jsonPrimitive?.long ?: 60_000,
            )
        }
    }
}

internal data class BenchStep(val kind: String, val id: String, val label: String) {
    init { require(kind == "page" || kind == "section") { "Unknown step kind $kind" } }
}

/** One observation of the session's state: only what page loading changes. */
internal data class StateMark(
    val nanos: Long, val sectionId: String, val pageId: String, val sectionPages: Int,
    val content: PageContent?, val inkReady: Boolean, val strokes: Int, val outlines: Int,
) {
    /** The body was read and its ink accepted. A page left earlier keeps `inkReady` while Unloaded. */
    val shown: Boolean get() = content == PageContent.Unreadable || content == PageContent.Loaded && inkReady
}

/**
 * The end of the last frame in the burst that follows [from]: frames closer than [quietNanos] to the
 * previous one belong to it. Only frames ending by [limit] count, so a later reading's marks do not.
 */
internal fun settledAfter(frames: List<LongArray>, from: Long, limit: Long, quietNanos: Long): Long {
    var last = from
    for (frame in frames.sortedBy { it[0] }) {
        if (frame[0] < from || frame[1] > limit) continue
        if (frame[0] - last >= quietNanos) break
        last = frame[1]
    }
    return last
}

internal class BenchRecorder(val jvmStartNanos: Long, val mainNanos: Long) {
    val logs = ConcurrentLinkedQueue<Pair<Long, String>>()
    val states = ConcurrentLinkedQueue<StateMark>()
    val frames = ConcurrentLinkedQueue<LongArray>()
    val marks = ConcurrentLinkedQueue<Pair<String, Long>>()
    @Volatile var lastFrameEnd = 0L
        private set
    @Volatile var wrappedLayers = 0
        private set
    @Volatile private var lastState: StateMark? = null

    fun log(line: String) {
        logs += System.nanoTime() to line
    }

    fun mark(name: String) {
        marks += name to System.nanoTime()
    }

    fun state(state: WorkspaceState?) {
        state ?: return
        val now = System.nanoTime()
        val page = state.selectedPage
        val mark = StateMark(now, state.selectedSectionId, state.selectedPageId, state.selectedSection?.pages?.size ?: 0,
            page?.content, page?.inkReady == true, page?.ink?.strokes?.size ?: 0, page?.document?.outlines?.size ?: 0)
        val previous = lastState
        if (previous != null && previous.copy(nanos = now) == mark) return
        lastState = mark
        states += mark
    }

    /** Wraps every SkiaLayer of [window]: times each existing render callback, requests none. */
    fun attach(window: Frame) {
        mark("windowAttached")
        fun visit(container: Container) {
            for (child in container.components) {
                if (child is SkiaLayer) {
                    val original = child.renderDelegate ?: continue
                    wrappedLayers++
                    child.renderDelegate = SkikoRenderDelegate { canvas, width, height, nanoTime ->
                        val start = System.nanoTime()
                        try {
                            original.onRender(canvas, width, height, nanoTime)
                        } finally {
                            val end = System.nanoTime()
                            frames += longArrayOf(start, end)
                            lastFrameEnd = end
                        }
                    }
                }
                if (child is Container) visit(child)
            }
        }
        visit(window)
    }
}

/** Runs the plan on its own thread, touching the app only through the EDT. */
private class Driver(val notes: DesktopNotes, val recorder: BenchRecorder, val plan: BenchPlan, val spellingOn: Boolean) {
    private val gcBeans = ManagementFactory.getGarbageCollectorMXBeans()
    private val os = ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean

    fun run(): JsonObject {
        val launch = awaitLaunch()
        val steps = ArrayList<JsonObject>()
        for (cycle in 1..plan.cycles) for ((index, step) in plan.steps.withIndex()) {
            steps += runStep(cycle, index, step)
        }
        return buildJsonObject {
            put("schema", BenchPlan.SCHEMA)
            put("runtime", System.getProperty("java.runtime.version"))
            put("vendor", System.getProperty("java.vendor"))
            put("processors", Runtime.getRuntime().availableProcessors())
            put("maxHeapBytes", Runtime.getRuntime().maxMemory())
            put("spellingEnabled", spellingOn)
            put("quietMillis", plan.quietMillis)
            put("launch", launch)
            put("steps", JsonArray(steps))
        }
    }

    private fun ms(from: Long, to: Long?): JsonPrimitive =
        if (to == null) JsonPrimitive(null as Number?) else JsonPrimitive(Math.round((to - from) / 10_000.0) / 100.0)

    private fun firstLog(after: Long, prefix: String): Long? =
        recorder.logs.firstOrNull { it.first >= after && it.second.startsWith(prefix) }?.first

    private fun sleep(millis: Long) = Thread.sleep(millis)

    /** Resident memory, Java heap and native ink meshes alike; null off Linux. */
    private fun residentMb(): Long? = runCatching {
        java.io.File("/proc/self/status").readLines().firstOrNull { it.startsWith("VmRSS:") }
            ?.split(Regex("\\s+"))?.get(1)?.toLong()?.div(1024)
    }.getOrNull()

    /** Waits until no frame has ended for [Plan.quietMillis] after [since]; the last frame's end. */
    private fun awaitQuiet(since: Long, deadline: Long): Long? {
        while (System.nanoTime() < deadline) {
            val now = System.nanoTime()
            val last = maxOf(recorder.lastFrameEnd, since)
            if (now - last >= plan.quietMillis * 1_000_000) return recorder.lastFrameEnd.takeIf { it >= since } ?: since
            sleep(5)
        }
        return null
    }

    private fun awaitLaunch(): JsonObject {
        val deadline = System.nanoTime() + plan.settleTimeoutMillis * 1_000_000
        var ready: StateMark? = null
        while (System.nanoTime() < deadline) {
            ready = recorder.states.firstOrNull { it.pageId.isNotEmpty() && it.shown }
            if (ready != null) break
            sleep(5)
        }
        val opened = checkNotNull(ready) { "The launch never opened a page" }
        val inkAt = opened.nanos
        val docAt = recorder.states.firstOrNull { it.pageId == opened.pageId && it.content != null && it.content != PageContent.Unloaded }?.nanos
        awaitQuiet(inkAt, deadline)
        val spellingAt = if (spellingOn) awaitLog(inkAt, "ViveNotes DEBUG [spelling] checked:", deadline) else null
        val end = awaitQuiet(maxOf(inkAt, spellingAt ?: 0), deadline)
        val settled = settledAfter(recorder.frames.toList(), inkAt, spellingAt ?: end ?: System.nanoTime(), plan.quietMillis * 1_000_000)
        val start = recorder.jvmStartNanos
        val firstFrame = recorder.frames.firstOrNull()
        val firstInkFrame = recorder.frames.firstOrNull { it[0] >= inkAt }
        val workspaceReady = firstLog(start, "ViveNotes DEBUG [session] workspace ready")
        return buildJsonObject {
            put("pageId", opened.pageId)
            put("strokes", opened.strokes)
            put("outlines", opened.outlines)
            put("wrappedLayers", recorder.wrappedLayers)
            put("mainMs", ms(start, recorder.mainNanos))
            recorder.marks.forEach { (name, at) -> put("${name}Ms", ms(start, at)) }
            put("firstObservedFrameEndMs", ms(start, firstFrame?.get(1)))
            put("workspaceReadyMs", ms(start, workspaceReady))
            put("docLoadedMs", ms(start, docAt))
            put("inkReadyMs", ms(start, inkAt))
            put("firstInkFrameMs", ms(start, firstInkFrame?.get(1)))
            put("settledMs", ms(start, settled))
            put("spellingCheckedMs", ms(start, spellingAt))
            put("quietAfterSpellingMs", ms(start, end))
            put("framesUntilSettled", recorder.frames.count { it[1] <= settled })
            put("maxFrameMs", ms(0, recorder.frames.filter { it[1] <= settled }.maxOfOrNull { it[1] - it[0] } ?: 0))
            put("processCpuMsAtEnd", os.processCpuTime / 1_000_000)
            residentMb()?.let { put("residentMb", it) }
            put("events", events(start, start, end ?: System.nanoTime()))
        }
    }

    private fun awaitLog(after: Long, prefix: String, deadline: Long): Long? {
        while (System.nanoTime() < deadline) {
            firstLog(after, prefix)?.let { return it }
            sleep(5)
        }
        return null
    }

    private fun events(origin: Long, from: Long, to: Long): JsonArray = JsonArray(recorder.logs
        .filter { it.first in from..to }
        .map { (at, line) -> JsonPrimitive("${ms(origin, at)} ${line.removePrefix("ViveNotes DEBUG ")}") })

    private fun runStep(cycle: Int, index: Int, step: BenchStep): JsonObject {
        sleep(1_000)
        val cpuBefore = os.processCpuTime
        val gcBefore = gcBeans.sumOf { it.collectionCount.coerceAtLeast(0) } to gcBeans.sumOf { it.collectionTime.coerceAtLeast(0) }
        var t0 = 0L
        SwingUtilities.invokeAndWait {
            t0 = System.nanoTime()
            notes.session.update { state -> if (step.kind == "page") state.selectPage(step.id) else state.selectSection(step.id) }
        }
        val deadline = t0 + plan.settleTimeoutMillis * 1_000_000
        var target: String? = if (step.kind == "page") step.id else null
        var listedAt: Long? = null
        var inkAt: Long? = null
        var ready: StateMark? = null
        while (System.nanoTime() < deadline && ready == null) {
            for (mark in recorder.states) {
                if (mark.nanos < t0) continue
                if (step.kind == "section" && mark.sectionId == step.id && mark.sectionPages > 0 && listedAt == null) listedAt = mark.nanos
                if (target == null && step.kind == "section" && mark.sectionId == step.id && mark.pageId.isNotEmpty()) target = mark.pageId
                if (target != null && mark.pageId == target && mark.shown) {
                    ready = mark
                    inkAt = mark.nanos
                    break
                }
            }
            if (ready == null) sleep(2)
        }
        val loaded = checkNotNull(ready) { "Step ${step.kind} ${step.label} never finished loading" }
        val docAt = recorder.states.firstOrNull { it.nanos >= t0 && it.pageId == target && it.content != null && it.content != PageContent.Unloaded }?.nanos
        val quiet = awaitQuiet(inkAt!!, deadline)
        val spellingAt = if (spellingOn) awaitLog(t0, "ViveNotes DEBUG [spelling] checked:", deadline) else null
        val end = awaitQuiet(maxOf(quiet ?: inkAt, spellingAt ?: 0), deadline) ?: System.nanoTime()
        val settled = settledAfter(recorder.frames.toList(), inkAt, spellingAt ?: end, plan.quietMillis * 1_000_000)
        val window = recorder.frames.filter { it[0] >= t0 && it[1] <= settled }
        val all = recorder.frames.filter { it[0] >= t0 && it[1] <= end }
        val firstInkFrame = recorder.frames.firstOrNull { it[0] >= inkAt }
        val cpuAfter = os.processCpuTime
        val gcAfter = gcBeans.sumOf { it.collectionCount.coerceAtLeast(0) } to gcBeans.sumOf { it.collectionTime.coerceAtLeast(0) }
        return buildJsonObject {
            put("cycle", cycle)
            put("index", index)
            put("kind", step.kind)
            put("label", step.label)
            put("requestedId", step.id)
            put("pageId", target)
            put("strokes", loaded.strokes)
            put("outlines", loaded.outlines)
            put("pagesListedMs", ms(t0, listedAt))
            put("docLoadedMs", ms(t0, docAt))
            put("inkReadyMs", ms(t0, inkAt))
            put("firstInkFrameMs", ms(t0, firstInkFrame?.get(1)))
            put("settledMs", ms(t0, settled))
            put("spellingCheckedMs", ms(t0, spellingAt))
            put("stepEndMs", ms(t0, end))
            put("frames", window.size)
            put("frameCallbackTotalMs", ms(0, window.sumOf { it[1] - it[0] }))
            put("maxFrameMs", ms(0, window.maxOfOrNull { it[1] - it[0] } ?: 0))
            put("framesToStepEnd", all.size)
            put("maxFrameToStepEndMs", ms(0, all.maxOfOrNull { it[1] - it[0] } ?: 0))
            put("processCpuMs", ms(cpuBefore, cpuAfter))
            put("gcCount", gcAfter.first - gcBefore.first)
            put("gcMs", gcAfter.second - gcBefore.second)
            put("heapUsedMb", (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024 * 1024))
            residentMb()?.let { put("residentMb", it) }
            put("events", events(t0, t0, end))
        }
    }
}
