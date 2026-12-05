package com.vivenotes.ai

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtHardwareDevice
import ai.onnxruntime.OrtSession
import com.vivenotes.diagnostics.DebugLog
import com.vivenotes.platform.ChildJvm
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

/** What the graphics card self-test found. */
enum class GpuOutcome {
    /** A card ran the detector at least [GPU_MIN_SPEEDUP] times as fast as the processor, and computed the same. */
    Faster,

    /** Every card that computed the same ran slower than that. */
    Slower,

    /** The plugin listed no graphics device worth testing. */
    NoGraphicsCard,

    /** Every card the plugin listed is one the app leaves alone on this system ([leftOut]): Intel graphics on Linux. */
    Unsupported,

    /** No card could be measured: the plugin, a driver or a card failed or hung, or computed something else. */
    Failed,
}

/**
 * The graphics card self-test's verdict for this computer as it was then. [key] digests what it
 * holds for: the plugin's and ONNX Runtime's versions, and every graphics device and its driver
 * ([graphicsFingerprint]). When [outcome] is [GpuOutcome.Faster], [adapter] is the Dawn adapter the
 * models run on and [device] its name, where the system gives one; a [GpuOutcome.Slower] verdict
 * names the fastest card instead, and a [GpuOutcome.Unsupported] one the card left alone. The
 * times are the detector's medians on the processor and on that card.
 */
data class GpuVerdict(
    val key: String,
    val outcome: GpuOutcome,
    val adapter: Int? = null,
    val device: String? = null,
    val processorMillis: Double? = null,
    val graphicsMillis: Double? = null,
)

/** Where [GpuAccelerator] stands, for the debug log and the settings. */
sealed interface GpuAcceleration {
    /** Not looked at yet in this run: nothing is read until a session or the settings ask. */
    data object Unknown : GpuAcceleration

    /** The WebGPU runtime is not installed, so the processor runs every model. */
    data object NotInstalled : GpuAcceleration

    /** The self-test is running, in processes of its own. */
    data object Testing : GpuAcceleration

    /** The self-test's verdict for this computer as it is now. */
    data class Tested(val verdict: GpuVerdict) : GpuAcceleration

    /** [what] failed on the graphics card: the processor runs every model until the app restarts. */
    data class Off(val what: String) : GpuAcceleration
}

/**
 * The graphics card a session is opened on: Dawn's [adapter], with the [name] the system gives it
 * where it gives one.
 */
class GpuDevice internal constructor(val name: String?, val adapter: Int, private val providers: GpuProviders) {
    /** Puts the WebGPU provider for this card on [options]; nodes it cannot run stay on the processor. */
    fun addTo(options: OrtSession.SessionOptions) = providers.addTo(options, adapter)
}

/** The plugin's devices, once it is registered in this process. */
internal fun interface GpuProviders {
    fun addTo(options: OrtSession.SessionOptions, adapter: Int)
}

/**
 * The graphics card the ONNX models run on, through ONNX Runtime's WebGPU plugin — once a self-test
 * has shown that it runs them [GPU_MIN_SPEEDUP] times as fast as the processor here and computes
 * the same.
 *
 * **Nothing happens at startup.** The plugin registers into the app's ONNX environment on the
 * first [device] call that has a verdict to act on, never before, and never when the verdict is
 * against the card. That first call reads the drivers ([graphicsFingerprint]) and loads the plugin;
 * it is the only call that takes time, and it never waits for the self-test.
 *
 * **The self-test runs in processes of its own** ([GpuSelfTest]), one per Dawn adapter and
 * [GPU_SELF_TEST_PROCESSES] for a card it would adopt, so a driver that crashes or hangs costs that
 * process, not the app. Cards the app does not use here ([leftOut]) are never tested. It starts in
 * the background when a
 * [device] call finds no verdict for this computer as it is now, and right after the runtime is
 * downloaded. Until it has finished, [device] answers null: the processor runs the models.
 *
 * **The verdict is kept** in the model preferences (`ai.properties`), keyed by the plugin, ONNX
 * Runtime, every graphics device and its driver. A change to any of them means a new test.
 *
 * **The card never fails a user's request.** Whatever fails on it — registering, opening a session,
 * a run — is reported to [fail], which turns the card off for the rest of the run; the caller then
 * runs the request on the processor. The saved verdict stays, so the next run tries again.
 *
 * **The user's switch comes first** ([AiModelsState.graphicsCardEnabled]). While it is off,
 * [device] answers null and nothing is read, registered or tested; it is asked on every call, so
 * turning it back on takes effect at the next session.
 */
class GpuAccelerator internal constructor(
    /** The WebGPU runtime's install state, as the store reports it. */
    installs: Flow<AiModelInstallState>,
    /** The installed plugin library, or null. */
    private val installedLibrary: () -> File?,
    private val preferences: AiModelPreferences,
    private val log: DebugLog,
    /** What a verdict holds for, as text; digested into [GpuVerdict.key]. */
    private val fingerprint: () -> String,
    private val selfTest: GpuSelfTestRunner,
    /** The system's name for a card, or null. May take a few seconds; asked in the background. */
    private val nameOf: (GpuCandidate) -> String?,
    /** Registers the plugin into this process's ONNX environment. */
    private val register: (File) -> GpuProviders,
    dispatcher: CoroutineDispatcher,
    /** Whether the user lets the models use the card; asked on every [device] call. */
    private val enabled: () -> Boolean = { true },
) : AutoCloseable {
    constructor(models: AiModelStore, preferences: AiModelPreferences, log: DebugLog = DebugLog()) : this(
        installs = models.state.map { it.gpuRuntime }.distinctUntilChanged(),
        installedLibrary = { models.installedGpuRuntime()?.library },
        preferences = preferences,
        log = log,
        fingerprint = ::gpuVerdictFingerprint,
        selfTest = ChildJvmGpuSelfTest(),
        nameOf = { candidate -> graphicsCardName(candidate) },
        register = ::registerGpuRuntime,
        dispatcher = Dispatchers.IO,
        enabled = { models.state.value.graphicsCardEnabled },
    )

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val _state = MutableStateFlow<GpuAcceleration>(GpuAcceleration.Unknown)
    val state: StateFlow<GpuAcceleration> = _state.asStateFlow()

    private val lock = Any()

    /** [fingerprint]'s digest, read once: a running process keeps the driver it loaded. */
    private var key: String? = null
    private var verdict: GpuVerdict? = null
    private var verdictRead = false
    private var testing: Job? = null
    private var providers: GpuProviders? = null
    private var off: String? = null
    private var closed = false

    init {
        scope.launch {
            // Downloading, then Verifying while the wheel unpacks, then Installed. A launch goes
            // straight from Verifying to Installed, and tests nothing.
            var downloading = false
            installs.collect { install ->
                when (install) {
                    is AiModelInstallState.Downloading -> downloading = true
                    AiModelInstallState.Installed -> {
                        if (downloading) test()
                        downloading = false
                    }
                    AiModelInstallState.NotInstalled -> {
                        downloading = false
                        publish(GpuAcceleration.NotInstalled)
                    }
                    is AiModelInstallState.Failed -> downloading = false
                    AiModelInstallState.Verifying -> Unit
                }
            }
        }
    }

    /**
     * The graphics card to open a session on, or null to open it on the processor: when the user
     * turned the card off, the runtime is not installed, the verdict is against the card or not in
     * yet, or the card failed. Not for the UI thread: the first call that finds the card adopted
     * registers the plugin.
     */
    fun device(): GpuDevice? {
        synchronized(lock) { if (closed || off != null) return null }
        if (!enabled()) return null
        val library = installedLibrary() ?: return null
        synchronized(lock) {
            if (closed || off != null) return null
            val verdict = currentVerdict()
            if (verdict == null) {
                startTest(library)
                return null
            }
            val adapter = verdict.adapter?.takeIf { verdict.outcome == GpuOutcome.Faster } ?: return null
            val providers = providers ?: try {
                register(library).also { registered ->
                    providers = registered
                    log.event("ai") { "WebGPU runtime registered" }
                }
            } catch (failure: Throwable) {
                fail("registration", failure)
                return null
            }
            return GpuDevice(verdict.device, adapter, providers)
        }
    }

    /**
     * Tests the graphics card now, in the background, unless this computer as it is now has a
     * verdict already, a test is running, or the user turned the card off. Called when the runtime
     * has just been downloaded.
     */
    fun test() {
        scope.launch {
            if (!enabled()) return@launch
            val library = installedLibrary() ?: return@launch
            synchronized(lock) {
                if (!closed && off == null && currentVerdict() == null) startTest(library)
            }
        }
    }

    /**
     * The verdict for this computer as it is now, once there is one: the saved one if it still
     * holds, else the self-test's, started here unless one is running already. Null when the card
     * cannot be tested: the user turned it off, the runtime is not installed, the card is off for
     * this run, or the accelerator is closed. For the first launch's choice ([FirstLaunchGraphicsCard]).
     */
    suspend fun awaitVerdict(): GpuVerdict? {
        if (!enabled()) return null
        val library = installedLibrary() ?: return null
        val running = synchronized(lock) {
            if (closed || off != null) return null
            currentVerdict()?.let { return it }
            startTest(library)
            testing
        } ?: return null
        running.join()
        return synchronized(lock) { verdict?.takeIf { it.key == key } }
    }

    /**
     * Turns the graphics card off for the rest of this run after [what] failed on it, so the caller
     * runs the same request on the processor. The saved verdict stays: the next run tries again.
     */
    fun fail(what: String, error: Throwable) {
        synchronized(lock) {
            if (off != null || closed) return
            off = what
        }
        log.failure("ai", "graphics card $what", error)
        log.event("ai") { "graphics card off until the app restarts" }
        _state.value = GpuAcceleration.Off(what)
    }

    /** Stops a running self-test, whose processes go with it. A registered plugin stays loaded. */
    override fun close() {
        synchronized(lock) { closed = true }
        scope.cancel()
    }

    /** The saved verdict if it holds for this computer as it is now. Called under [lock]. */
    private fun currentVerdict(): GpuVerdict? {
        val key = key ?: digest(runCatching(fingerprint).getOrElse { failure ->
            log.failure("ai", "graphics card driver reading", failure)
            ""
        }).also { key = it }
        if (!verdictRead) {
            verdict = runCatching { preferences.loadGpuVerdict() }
                .onFailure { log.failure("ai", "graphics card verdict read", it) }
                .getOrNull()
            verdictRead = true
        }
        val current = verdict?.takeIf { it.key == key }
        if (current != null && _state.value !is GpuAcceleration.Tested) publish(GpuAcceleration.Tested(current))
        return current
    }

    /** Starts the self-test unless one is running. Called under [lock], after [currentVerdict]. */
    private fun startTest(library: File) {
        if (closed || testing?.isActive == true) return
        val key = key ?: return
        val reason = if (verdict == null) "no verdict yet"
            else "the saved verdict is for other cards, drivers or runtimes, or an older self-test"
        testing = scope.launch { runSelfTest(library, key, reason) }
    }

    private suspend fun runSelfTest(library: File, key: String, reason: String) {
        publish(GpuAcceleration.Testing)
        log.event("ai") { "graphics card self-test started: $reason" }
        val verdict = try {
            // Adapter 0 is the first card wherever there is one; its process lists the rest.
            val first = selfTest.test(library, 0)
            first.unsupported.forEach { (adapter, card) ->
                log.event("ai") { "graphics card self-test: adapter $adapter (%04x:%04x) left out: $LEFT_OUT_REASON".format(card.vendorId, card.deviceId) }
            }
            val others = first.candidates.keys.take(MAX_ADAPTERS).filter { it != 0 }
            val reports = listOf(confirmed(library, first)) + others.map { adapter -> confirmed(library, selfTest.test(library, adapter)) }
            gpuVerdict(key, reports, nameOf)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // Kept like any verdict, so a test that cannot run is not started again on every session.
            log.failure("ai", "graphics card self-test", failure)
            GpuVerdict(key, GpuOutcome.Failed)
        }
        runCatching { preferences.saveGpuVerdict(verdict) }.onFailure { log.failure("ai", "graphics card verdict save", it) }
        synchronized(lock) {
            this.verdict = verdict
            verdictRead = true
        }
        publish(GpuAcceleration.Tested(verdict))
        log.event("ai") { "graphics card verdict: ${verdict.describe()}" }
    }

    /**
     * [report]'s card tested again, each time in a process of its own, while it would still be
     * adopted, up to [GPU_SELF_TEST_PROCESSES] in all; and what they add up to ([confirmedReport]).
     * A driver can get a card's results wrong in some processes and right in others, as Mesa did
     * on an Iris Xe, so one good process is not enough. A card one process rules out is not tested
     * again.
     */
    private suspend fun confirmed(library: File, report: GpuSelfTestReport): GpuSelfTestReport {
        val reports = mutableListOf(report)
        log.event("ai") { "graphics card self-test: ${report.describe()}" }
        while (reports.size < GPU_SELF_TEST_PROCESSES && reports.last().adoptable) {
            val again = selfTest.test(library, report.adapter)
            log.event("ai") { "graphics card self-test: ${again.describe()}" }
            reports += again
        }
        return confirmedReport(reports)
    }

    /** Sets [state] unless the card is off, which stays until the app restarts. */
    private fun publish(state: GpuAcceleration) {
        synchronized(lock) { if (off == null) _state.value = state }
    }

    private companion object {
        /** More cards than this are tested no further: no desktop has five graphics cards worth it. */
        const val MAX_ADAPTERS = 4
    }
}

/**
 * The verdict [reports] add up to, one per Dawn adapter tested ([confirmedReport]), the first
 * listing the candidates and the cards left out. The adapter that ran fastest against its own
 * processes' processor wins, if it ran at least [GPU_MIN_SPEEDUP] times as fast and computed the
 * same; [name] names the card a verdict mentions. With no card to test but some left out, the
 * verdict is [GpuOutcome.Unsupported], naming the first of those.
 */
internal fun gpuVerdict(key: String, reports: List<GpuSelfTestReport>, name: (GpuCandidate) -> String?): GpuVerdict {
    val candidates = reports.firstOrNull()?.candidates.orEmpty()
    val unsupported = reports.firstOrNull()?.unsupported.orEmpty()
    val best = reports.filter { it.agrees }.maxByOrNull { it.speedup ?: 0.0 }
    fun named(report: GpuSelfTestReport) = candidates[report.adapter]?.let(name)
    return when {
        best != null && best.adoptable ->
            GpuVerdict(key, GpuOutcome.Faster, best.adapter, named(best), best.processorMillis, best.graphicsMillis)
        best != null -> GpuVerdict(key, GpuOutcome.Slower, null, named(best), best.processorMillis, best.graphicsMillis)
        candidates.isEmpty() && reports.none { it.error != null } && unsupported.isNotEmpty() ->
            GpuVerdict(key, GpuOutcome.Unsupported, device = unsupported.values.first().let(name))
        candidates.isEmpty() && reports.none { it.error != null } -> GpuVerdict(key, GpuOutcome.NoGraphicsCard)
        else -> GpuVerdict(key, GpuOutcome.Failed)
    }
}

/**
 * What one card's self-test processes add up to. The first that ruled the card out decides, if one
 * did; otherwise the median processor and card times over all of them, the largest difference any
 * made, and the first process's first run, which compiled the shaders. The first process's lists
 * of cards stand, so a process that died before listing any cannot hide the card's name.
 */
internal fun confirmedReport(reports: List<GpuSelfTestReport>): GpuSelfTestReport {
    val first = reports.first()
    reports.firstOrNull { !it.adoptable }?.let { return it.copy(candidates = first.candidates, unsupported = first.unsupported) }
    if (reports.size == 1) return first
    return first.copy(
        processorMillis = reports.map { it.processorMillis!! }.sorted()[reports.size / 2],
        graphicsMillis = reports.map { it.graphicsMillis!! }.sorted()[reports.size / 2],
        difference = reports.maxOf { it.difference!! },
    )
}

/**
 * How many processes a card has to pass before it is adopted. Mesa got an Iris Xe's results wrong
 * in about half its processes, so one process passing proved little: a card like that passes three
 * in a row about one time in eight. That card is left out by name ([leftOut]); this is for a
 * driver nobody has caught yet, and it costs a desktop two processes once per driver.
 */
internal const val GPU_SELF_TEST_PROCESSES = 3

/**
 * How much faster than the processor a card has to run the detector to be used. A card barely
 * ahead gains little, and the processor's time on a busy machine is noisy; the Radeon 610M here
 * ran it three times slower than the processor, the RTX 4080 SUPER eight times faster.
 */
internal const val GPU_MIN_SPEEDUP = 1.5

/** Runs the self-test for one adapter, and reports what happened; it throws only when cancelled. */
internal fun interface GpuSelfTestRunner {
    suspend fun test(library: File, adapter: Int): GpuSelfTestReport
}

/**
 * [GpuSelfTest] — or, in tests, another [main] — in a JVM of its own, killed after [timeoutMillis].
 * Its working directory is the temporary directory, so a crash's report lands there, and it writes
 * no core dump.
 */
internal class ChildJvmGpuSelfTest(
    private val timeoutMillis: Long = SELF_TEST_TIMEOUT_MS,
    private val main: Class<*> = GpuSelfTest::class.java,
) : GpuSelfTestRunner {
    override suspend fun test(library: File, adapter: Int): GpuSelfTestReport = withContext(Dispatchers.IO) {
        val temporary = File(System.getProperty("java.io.tmpdir"))
        val process = try {
            ProcessBuilder(
                ChildJvm.command(main, "256m", listOf(library.absolutePath, adapter.toString()),
                    options = listOf("-XX:-CreateCoredumpOnCrash", "-XX:ErrorFile=${File(temporary, "vivenotes-gpu-self-test-%p.log")}")),
            ).directory(temporary).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        } catch (failure: java.io.IOException) {
            return@withContext GpuSelfTestReport(adapter, error = "could not start: ${failure.summary()}")
        }
        try {
            coroutineScope {
                val reading = async { process.inputReader(Charsets.UTF_8).useLines { it.firstNotNullOfOrNull(::selfTestReport) } }
                withTimeoutOrNull(timeoutMillis) { reading.await() } ?: run {
                    val timedOut = !reading.isCompleted
                    process.destroyForcibly()
                    val exit = runCatching { if (process.waitFor(5, TimeUnit.SECONDS)) process.exitValue() else null }.getOrNull()
                    GpuSelfTestReport(adapter, error = if (timedOut) "no report after ${timeoutMillis / 1000} s" else "exited with $exit before reporting")
                }
            }
        } finally {
            process.destroyForcibly()
        }
    }

    internal companion object {
        /** A card compiles its shaders on its first run, a second or two at worst; a minute is a hang. */
        const val SELF_TEST_TIMEOUT_MS = 60_000L
    }
}

private val reportJson = Json { ignoreUnknownKeys = true }

/** The report on [line], if it is the self-test's report line. */
internal fun selfTestReport(line: String): GpuSelfTestReport? =
    if (!line.startsWith(GpuSelfTest.REPORT)) null
    else runCatching { reportJson.decodeFromString<GpuSelfTestReport>(line.removePrefix(GpuSelfTest.REPORT)) }.getOrNull()

/**
 * What a verdict holds for: the plugin and ONNX Runtime, then the graphics devices and drivers, and
 * the self-test that reached it ([GPU_SELF_TEST_VERSION]).
 */
internal fun gpuVerdictFingerprint(): String =
    "plugin ${AiModelCatalog.GPU_RUNTIME_VERSION}\n" +
        // The jar's manifest gives its version without loading the native runtime.
        "onnxruntime ${OrtEnvironment::class.java.`package`?.implementationVersion ?: "unknown"}\n" +
        graphicsFingerprint() +
        "self-test $GPU_SELF_TEST_VERSION\n"

/**
 * Raised when the self-test changes what it measures or how it numbers the cards, so a verdict it
 * reached before is reached again. 2: Dawn's numbers from the Vulkan loader on Linux, where a card
 * listed twice had made the verdict name the wrong card. 3: a picture of text instead of noise,
 * every run held against the processor, [GPU_SELF_TEST_PROCESSES] processes for a card it would
 * adopt, and Intel graphics left out on Linux ([leftOut]), where an Iris Xe had been adopted and
 * read garbage.
 */
internal const val GPU_SELF_TEST_VERSION = 3

/**
 * Registers the plugin into this process's ONNX environment. Sessions name Dawn's adapter with
 * [ADAPTER_OPTION], which is what picks it, and get the plugin's first device: Dawn's numbers do
 * not follow ONNX Runtime's list, which has no number for a card listed twice.
 */
internal fun registerGpuRuntime(library: File): GpuProviders {
    val environment = OrtEnvironment.getEnvironment()
    environment.registerExecutionProviderLibrary(AiModelCatalog.GPU_RUNTIME_PROVIDER, library.absolutePath)
    val device = checkNotNull(environment.epDevices.firstOrNull {
        it.epName == AiModelCatalog.GPU_RUNTIME_PROVIDER && it.device.type == OrtHardwareDevice.OrtHardwareDeviceType.GPU
    }) { "the WebGPU runtime lists no graphics device" }
    return GpuProviders { options, adapter ->
        options.addExecutionProvider(listOf(device), mapOf(ADAPTER_OPTION to adapter.toString()))
    }
}

private fun digest(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).hex()

private fun GpuSelfTestReport.describe(): String = when {
    measured -> "adapter $adapter: processor %.1f ms, graphics card %.1f ms (first run %.0f ms), difference %.1e"
        .format(Locale.ROOT, processorMillis, graphicsMillis, firstRunMillis ?: 0.0, difference)
    error != null -> "adapter $adapter failed: $error"
    candidates.isEmpty() && unsupported.isNotEmpty() -> "no card to test"
    candidates.isEmpty() -> "no graphics device listed"
    else -> "adapter $adapter is no card to test; cards at ${candidates.keys.joinToString()}"
}

internal fun GpuVerdict.describe(): String = buildString {
    append(outcome.name)
    device?.let { append(" on ").append(it) }
    adapter?.let { append(" (adapter ").append(it).append(')') }
    if (processorMillis != null && graphicsMillis != null) {
        append(": %.1f ms against the processor's %.1f".format(Locale.ROOT, graphicsMillis, processorMillis))
    }
}
