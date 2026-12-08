package com.vivenotes.picturereading

import com.vivenotes.ai.AiModelStore
import com.vivenotes.diagnostics.DebugLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** One graphics device llama.cpp offers: its name for `--device`, what it is, and its memory. */
data class VlDevice(val id: String, val description: String, val memoryMib: Long)

/** The devices in llama-server's `--list-devices`: `  Vulkan0: NVIDIA GeForce … (16376 MiB, 9263 MiB free)`. */
fun vlDevices(listing: String): List<VlDevice> = listing.lines().mapNotNull { line ->
    DEVICE_LINE.matchEntire(line.trim())?.let { VlDevice(it.groupValues[1], it.groupValues[2], it.groupValues[3].toLong()) }
}

/**
 * The device PaddleOCR-VL runs on (VL7), or null when none will do. A software rasterizer
 * (llvmpipe, lavapipe, SwiftShader) is slower than the processor and is never chosen. A graphics
 * card is chosen over integrated graphics, which report the machine's shared memory as their own —
 * a Ryzen's Radeon 610M offered 16 GB beside a 16 GB RTX 4080 — and among equals the one with the
 * most memory. Integrated graphics are used only when there is nothing else.
 */
fun chooseVlDevice(listing: String): String? = vlDevices(listing)
    .filterNot { SOFTWARE.containsMatchIn(it.description) }
    .maxWithOrNull(compareBy<VlDevice> { device ->
        when {
            DISCRETE.containsMatchIn(device.description) -> 2
            INTEGRATED.containsMatchIn(device.description) -> 0
            else -> 1
        }
    }.thenBy { it.memoryMib })
    ?.id

/**
 * The arguments llama-server is started with: loopback only, every layer on [device], special tokens
 * kept, no prompt cache.
 */
fun vlServerCommand(files: AiModelStore.PictureReaderFiles, device: String, port: Int): List<String> = listOf(
    files.server.absolutePath,
    "-m", files.model.absolutePath,
    "--mmproj", files.projector.absolutePath,
    "--host", "127.0.0.1",
    "--port", port.toString(),
    "--device", device,
    "-ngl", "99",
    "-c", "16384",
    "-np", "4",
    // Every picture is new, so the prompt cache never has a reading to reuse; on, as by default, it
    // kept each one in the computer's memory up to 8 GiB: 3.6 GB after 48 pages, 1.7 GB without it,
    // the same readings as fast (2026-12-08).
    "--cache-ram", "0",
    "--temp", "0",
    // Without it the server drops `<|LOC_n|>` from Spotting's answer, and every line loses its place.
    "-sp",
    "--offline",
)

/** Starts what the runtime needs; replaced in tests. */
interface VlServerLauncher {
    /** The server's `--list-devices`, or null when it could not be run. */
    fun devices(server: File): String?

    fun start(command: List<String>, logFile: File?): VlServerProcess

    /** Stops the server process [pid] an earlier run left behind, if it still is one started on [model]. */
    fun stopLeftover(pid: Long, model: File): Boolean = false
}

/** A started server. */
interface VlServerProcess {
    val alive: Boolean

    /** The operating system's id for it, written down so a later launch can stop it if the app dies first. */
    val pid: Long? get() = null

    fun stop()
}

/**
 * llama-server as the operating system runs it: from its own folder, which holds its libraries —
 * on Linux named for the loader by `LD_LIBRARY_PATH`, on Windows found beside the executable.
 *
 * On Linux it runs under a watchdog shell ([WATCHDOG]) that stops it when the app's process is gone:
 * an app killed outright runs no shutdown hook, and in the real-app check a killed app left its server
 * holding 2 GB of the graphics card's memory, its parent the init process. Stopping it stops the
 * whole tree — the watchdog and the server under it.
 */
object NativeVlServerLauncher : VlServerLauncher {
    override fun devices(server: File): String? = try {
        val process = builder(listOf(server.absolutePath, "--list-devices"), server).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        if (process.waitFor(LISTING_SECONDS, TimeUnit.SECONDS)) output else null.also { process.destroyForcibly() }
    } catch (_: java.io.IOException) {
        null
    }

    override fun start(command: List<String>, logFile: File?): VlServerProcess {
        val watched = if (windows) command else watched(command, ProcessHandle.current().pid())
        val builder = builder(watched, File(command.first())).redirectErrorStream(true)
        if (logFile != null) {
            logFile.parentFile?.mkdirs()
            builder.redirectOutput(logFile)
        } else builder.redirectOutput(ProcessBuilder.Redirect.DISCARD)
        val process = builder.start()
        // A JVM ended by a signal runs its hooks but not the app's close: the server goes with it.
        val hook = Thread({ process.destroy() }, "paddleocr-vl-stop")
        Runtime.getRuntime().addShutdownHook(hook)
        return object : VlServerProcess {
            override val alive: Boolean get() = process.isAlive
            override val pid: Long
                get() = process.toHandle().descendants()
                    .filter { it.info().command().orElse("").endsWith(File(command.first()).name) }
                    .findFirst().map { it.pid() }.orElse(process.pid())
            override fun stop() {
                val tree = process.toHandle().descendants().toList()
                tree.forEach { it.destroy() }
                process.destroy()
                if (!process.waitFor(STOP_SECONDS, TimeUnit.SECONDS)) {
                    tree.forEach { it.destroyForcibly() }
                    process.destroyForcibly()
                }
                try {
                    Runtime.getRuntime().removeShutdownHook(hook)
                } catch (_: IllegalStateException) {
                    // Already shutting down: the hook is running or has run.
                }
            }
        }
    }

    /**
     * Stops the server a previous run of the app left behind — killed before it could stop it — when
     * the process with that id is still a llama-server started on [model].
     */
    override fun stopLeftover(pid: Long, model: File): Boolean {
        val handle = ProcessHandle.of(pid).orElse(null) ?: return false
        val command = handle.info().commandLine().orElse("")
        if (!handle.isAlive || "llama-server" !in command || model.absolutePath !in command) return false
        // A server started straight from the JVM inherits its launching thread's signal mask, SIGTERM
        // blocked — one left from before the watchdog outlived two of them — so it is killed outright
        // if it has not gone after the asking.
        handle.destroy()
        try {
            handle.onExit().get(STOP_SECONDS, TimeUnit.SECONDS)
        } catch (_: java.util.concurrent.TimeoutException) {
            handle.destroyForcibly()
        }
        return true
    }

    /** [command] under the watchdog shell, which watches the process [parent]. */
    internal fun watched(command: List<String>, parent: Long): List<String> =
        listOf("/bin/sh", "-c", WATCHDOG, "vivenotes-paddleocr-vl", parent.toString()) + command

    /**
     * Starts the server in the background, then waits while both it and the app's process live; when
     * the app's process is gone it stops the server, and when it is asked to stop it stops it first.
     */
    private const val WATCHDOG = "parent=\$1; shift\n" +
        "\"\$@\" &\n" +
        "server=\$!\n" +
        // A server can inherit SIGTERM blocked (it did, run from Gradle), so a stop asked for is forced after 2 s.
        "stop() { kill \"\$server\" 2>/dev/null; sleep 2; kill -9 \"\$server\" 2>/dev/null; }\n" +
        "trap 'stop; exit 0' TERM INT HUP\n" +
        "while kill -0 \"\$parent\" 2>/dev/null && kill -0 \"\$server\" 2>/dev/null; do sleep 1; done\n" +
        "stop\n"

    private val windows: Boolean get() = System.getProperty("os.name").orEmpty().startsWith("Windows")

    private fun builder(command: List<String>, server: File): ProcessBuilder = ProcessBuilder(command).apply {
        val folder = server.absoluteFile.parentFile
        directory(folder)
        if (!windows) {
            val existing = environment()["LD_LIBRARY_PATH"]
            environment()["LD_LIBRARY_PATH"] = if (existing.isNullOrBlank()) folder.path else folder.path + File.pathSeparator + existing
            // glibc gives the server's threads memory pools of their own and seldom hands them back:
            // with two pools it held 0.9 GB after 48 pages instead of 1.7 GB, as fast. A value set
            // in the app's environment is kept.
            environment().putIfAbsent("MALLOC_ARENA_MAX", "2")
        }
    }

    private const val LISTING_SECONDS = 30L
    private const val STOP_SECONDS = 3L
}

/**
 * PaddleOCR-VL's server, run by the app while pictures are read (VL7). Started on the first
 * conversion that needs it — the model takes a few seconds to load and about 2 GB of the graphics
 * card's memory — on a free loopback port, and stopped after [idle] without a conversion, when the
 * package is deleted, or when the app closes. A server that died is started again next time.
 *
 * [model] answers null, and the reading falls back to this computer's models, when PaddleOCR-VL is
 * not installed, there is no graphics device for it, or the server does not come up.
 */
class PictureVlRuntime(
    private val files: () -> AiModelStore.PictureReaderFiles?,
    private val log: DebugLog = DebugLog(),
    private val launcher: VlServerLauncher = NativeVlServerLauncher,
    private val logFile: File? = null,
    /** Where the running server's process id is written; a server a killed app left behind is stopped from it. */
    private val pidFile: File? = logFile?.let { File(it.parentFile, "paddleocr-vl.pid") },
    private val idle: Duration = 10.minutes,
    private val startTimeout: Duration = 120.seconds,
    private val client: (String) -> PictureVlClient = { PictureVlClient(it, log) },
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var running: Running? = null
    private var idleStop: Job? = null

    private class Running(val process: VlServerProcess, val client: PictureVlClient, val files: AiModelStore.PictureReaderFiles)

    suspend fun model(): PictureVlModel? = lock.withLock {
        val installed = files() ?: run {
            stopLocked()
            return@withLock null
        }
        running?.takeIf { it.process.alive && it.files == installed }?.let { current ->
            keepAlive()
            return@withLock current.client
        }
        stopLocked()
        withContext(Dispatchers.IO) { start(installed) }?.also { keepAlive() }?.client
    }

    private suspend fun start(installed: AiModelStore.PictureReaderFiles): Running? {
        val started = TimeSource.Monotonic.markNow()
        val listing = launcher.devices(installed.server)
        val device = listing?.let(::chooseVlDevice)
        if (device == null) {
            log.event("picture") { "PaddleOCR-VL not started: no graphics device for it" }
            return null
        }
        stopLeftover(installed)
        val port = ServerSocket(0, 0, InetAddress.getLoopbackAddress()).use { it.localPort }
        val process = try {
            launcher.start(vlServerCommand(installed, device, port), logFile)
        } catch (failure: java.io.IOException) {
            log.failure("picture", "PaddleOCR-VL start", failure)
            return null
        }
        val reader = client("http://127.0.0.1:$port")
        val deadline = TimeSource.Monotonic.markNow() + startTimeout
        while (!reader.ready()) {
            if (!process.alive || deadline.hasPassedNow()) {
                log.event("picture") { "PaddleOCR-VL did not come up on $device (${if (process.alive) "timed out" else "exited"})" }
                process.stop()
                return null
            }
            delay(POLL)
        }
        log.event("picture") { "PaddleOCR-VL started on $device in ${started.elapsedNow().inWholeMilliseconds} ms" }
        process.pid?.let { pid -> runCatching { pidFile?.apply { parentFile?.mkdirs() }?.writeText(pid.toString()) } }
        return Running(process, reader, installed).also { running = it }
    }

    private fun stopLeftover(installed: AiModelStore.PictureReaderFiles) {
        val pid = pidFile?.takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull() ?: return
        if (launcher.stopLeftover(pid, installed.model)) {
            log.event("picture") { "stopped a PaddleOCR-VL server a previous run left behind" }
        }
        pidFile.delete()
    }

    private fun keepAlive() {
        idleStop?.cancel()
        idleStop = scope.launch {
            delay(idle)
            lock.withLock {
                log.event("picture") { "PaddleOCR-VL stopped after ${idle.inWholeMinutes} idle minutes" }
                stopLocked()
            }
        }
    }

    /** Stops this run's server. A process id written by an earlier run is left for [stopLeftover] to read. */
    private fun stopLocked() {
        val current = running ?: return
        current.process.stop()
        running = null
        pidFile?.delete()
    }

    /** Stops the server; the app is closing. */
    override fun close() {
        idleStop?.cancel()
        try {
            running?.process?.stop()
            pidFile?.delete()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
        }
        running = null
        scope.cancel()
    }

    private companion object {
        val POLL = 250.milliseconds
    }
}

private val DEVICE_LINE = Regex("^(\\S+): (.*) \\((\\d+) MiB, \\d+ MiB free\\)$")
private val SOFTWARE = Regex("llvmpipe|lavapipe|swiftshader|software", RegexOption.IGNORE_CASE)
private val DISCRETE = Regex("NVIDIA|GeForce|RTX|Quadro|Tesla|Radeon (RX|Pro)|Instinct|\\bArc\\b.*\\bA\\d{3}", RegexOption.IGNORE_CASE)
private val INTEGRATED = Regex("Ryzen|\\bUHD\\b|Iris|Intel\\(R\\) (HD )?Graphics|Radeon\\(TM\\) Graphics|Radeon Graphics|Radeon \\d{3}M|Vega \\d+", RegexOption.IGNORE_CASE)
