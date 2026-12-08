package com.vivenotes.picturereading

import com.sun.net.httpserver.HttpServer
import com.vivenotes.ai.AiModelStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/** PaddleOCR-VL's server, run by the app (VL7): the device it runs on, how it is started, kept and stopped. */
class PictureVlRuntimeTest {
    private val workstation = """
        ggml_vulkan: Found 2 Vulkan devices:
        Available devices:
          Vulkan0: NVIDIA GeForce RTX 4080 SUPER (16376 MiB, 9263 MiB free)
          Vulkan1: AMD Ryzen 9 7900X 12-Core Processor (RADV RAPHAEL_MENDOCINO) (16116 MiB, 16088 MiB free)
    """.trimIndent()

    @Test
    fun `a graphics card is chosen over integrated graphics that claim as much memory`() {
        assertEquals("Vulkan0", chooseVlDevice(workstation))
        assertEquals("Vulkan1", chooseVlDevice("""
              Vulkan0: AMD Radeon Graphics (RADV RENOIR) (24000 MiB, 24000 MiB free)
              Vulkan1: AMD Radeon RX 7800 XT (RADV NAVI32) (16368 MiB, 16000 MiB free)
        """.trimIndent()))
        assertEquals("Vulkan1", chooseVlDevice("""
              Vulkan0: NVIDIA GeForce RTX 3060 (12288 MiB, 12000 MiB free)
              Vulkan1: NVIDIA GeForce RTX 4090 (24564 MiB, 24000 MiB free)
        """.trimIndent()))
    }

    @Test
    fun `software rendering is never chosen, and integrated graphics only when alone`() {
        assertNull(chooseVlDevice("Available devices:\n  Vulkan0: llvmpipe (LLVM 22.1.8, 256 bits) (32000 MiB, 32000 MiB free)"))
        assertNull(chooseVlDevice("Available devices:\n"))
        assertEquals("Vulkan0", chooseVlDevice("  Vulkan0: AMD Radeon 780M (RADV PHOENIX) (8192 MiB, 8000 MiB free)"))
        assertEquals(listOf(VlDevice("Vulkan0", "NVIDIA GeForce RTX 4080 SUPER", 16376), VlDevice("Vulkan1",
            "AMD Ryzen 9 7900X 12-Core Processor (RADV RAPHAEL_MENDOCINO)", 16116)), vlDevices(workstation))
    }

    private val files = AiModelStore.PictureReaderFiles(File("/models/m.gguf"), File("/models/p.gguf"), File("/runtime/llama-server"))

    @Test
    fun `the server listens on loopback only, all on its device, keeping the tokens Spotting needs`() {
        val command = vlServerCommand(files, "Vulkan0", 4321)

        assertEquals(files.server.absolutePath, command.first())
        fun after(flag: String) = command[command.indexOf(flag) + 1]
        assertEquals("127.0.0.1", after("--host"))
        assertEquals("4321", after("--port"))
        assertEquals("Vulkan0", after("--device"))
        assertEquals(files.model.absolutePath, after("-m"))
        assertEquals(files.projector.absolutePath, after("--mmproj"))
        assertEquals("99", after("-ngl"))
        assertTrue("-sp" in command && "--offline" in command)
    }

    /** Every picture is new, so the prompt cache only held memory: 3.6 GB after 48 pages, 1.7 GB without it. */
    @Test
    fun `the server keeps no prompt cache`() {
        val command = vlServerCommand(files, "Vulkan0", 4321)

        assertEquals("0", command[command.indexOf("--cache-ram") + 1])
    }

    /** glibc's per-thread memory pools held 1.7 GB of the server's memory where two pools held 0.9 GB. */
    @Test
    fun `on Linux the server runs with two memory pools beside its own libraries`() {
        org.junit.Assume.assumeTrue(linux && System.getenv("MALLOC_ARENA_MAX") == null)
        val log = File(temporary.root, "paddleocr-vl.log")
        val process = NativeVlServerLauncher.start(listOf("/usr/bin/env"), log)
        try {
            val lines = waitFor { log.takeIf(File::isFile)?.readLines()?.takeIf { it.any { line -> line.startsWith("MALLOC_ARENA_MAX=") } } }

            assertTrue(lines.toString(), "MALLOC_ARENA_MAX=2" in lines)
            assertTrue(lines.toString(), lines.any { it.startsWith("LD_LIBRARY_PATH=/usr/bin") })
        } finally {
            process.stop()
        }
    }

    /** Starts a loopback health endpoint on the port it is told, as llama-server would. */
    private class FakeLauncher(private val listing: String?, private val answers: Boolean = true) : VlServerLauncher {
        val started = mutableListOf<List<String>>()
        val processes = mutableListOf<Process>()
        val leftovers = mutableListOf<Pair<Long, File>>()

        override fun stopLeftover(pid: Long, model: File): Boolean {
            leftovers += pid to model
            return true
        }

        inner class Process(port: Int) : VlServerProcess {
            private val http = if (answers) HttpServer.create(InetSocketAddress("127.0.0.1", port), 0).apply {
                createContext("/health") { exchange ->
                    exchange.sendResponseHeaders(200, 2)
                    exchange.responseBody.use { it.write("{}".toByteArray()) }
                }
                start()
            } else null
            var stopped = false
            var died = false
            override val pid: Long get() = 4242L
            override val alive: Boolean get() = !stopped && !died
            override fun stop() {
                stopped = true
                http?.stop(0)
            }
        }

        override fun devices(server: File): String? = listing

        override fun start(command: List<String>, logFile: File?): VlServerProcess {
            started += command
            return Process(command[command.indexOf("--port") + 1].toInt()).also { processes += it }
        }
    }

    private val runtimes = mutableListOf<PictureVlRuntime>()

    @After
    fun close() = runtimes.forEach { it.close() }

    private fun runtime(launcher: VlServerLauncher, installed: () -> AiModelStore.PictureReaderFiles? = { files },
                        idle: kotlin.time.Duration = 10.minutes, timeout: kotlin.time.Duration = 10_000.milliseconds,
                        pidFile: File? = null) =
        PictureVlRuntime(installed, launcher = launcher, pidFile = pidFile, idle = idle, startTimeout = timeout).also { runtimes += it }

    @get:org.junit.Rule
    val temporary = org.junit.rules.TemporaryFolder()

    /** A killed app cannot stop its server; the next launch finds it by the id written down here. */
    @Test
    fun `the running server's process id is written down until it stops`() = runBlocking {
        val pidFile = File(temporary.root, "cache/paddleocr-vl.pid")
        val runtime = runtime(FakeLauncher(workstation), pidFile = pidFile)

        runtime.model()
        assertEquals("4242", pidFile.readText())

        runtime.close()
        assertTrue(!pidFile.exists())
    }

    /** A killed app's server is stopped by the next run, before it starts its own. */
    @Test
    fun `the next run stops the server a killed run left behind`() = runBlocking {
        val pidFile = File(temporary.root, "cache/paddleocr-vl.pid").apply { parentFile.mkdirs(); writeText("777") }
        val launcher = FakeLauncher(workstation)

        runtime(launcher, pidFile = pidFile).model()

        assertEquals(listOf(777L to files.model), launcher.leftovers)
        assertEquals("4242", pidFile.readText())
    }

    @Test
    fun `the server starts on the first reading, is kept for the next, and stops when the app closes`() = runBlocking {
        val launcher = FakeLauncher(workstation)
        val runtime = runtime(launcher)

        val first = runtime.model()
        val second = runtime.model()

        assertNotNull(first)
        assertSame(first, second)
        assertEquals(1, launcher.started.size)
        assertTrue("--device" in launcher.started.single() && "Vulkan0" in launcher.started.single())
        runtime.close()
        assertTrue(launcher.processes.single().stopped)
    }

    @Test
    fun `without the package, or a device to run on, nothing starts`() = runBlocking {
        val none = FakeLauncher(workstation)
        assertNull(runtime(none, installed = { null }).model())
        val software = FakeLauncher("  Vulkan0: llvmpipe (LLVM 22.1.8, 256 bits) (32000 MiB, 32000 MiB free)")
        assertNull(runtime(software).model())
        val unrunnable = FakeLauncher(listing = null)
        assertNull(runtime(unrunnable).model())

        assertTrue(none.started.isEmpty() && software.started.isEmpty() && unrunnable.started.isEmpty())
    }

    @Test
    fun `a server that never comes up is stopped, and the reading goes on without it`() = runBlocking {
        val launcher = FakeLauncher(workstation, answers = false)

        assertNull(runtime(launcher, timeout = 600.milliseconds).model())
        assertTrue(launcher.processes.single().stopped)
    }

    @Test
    fun `a server that died is started again`() = runBlocking {
        val launcher = FakeLauncher(workstation)
        val runtime = runtime(launcher)
        runtime.model()
        launcher.processes.single().apply { died = true; stop() }

        assertNotNull(runtime.model())
        assertEquals(2, launcher.started.size)
    }

    @Test
    fun `a server left idle is stopped, and started again when wanted`() = runBlocking {
        val launcher = FakeLauncher(workstation)
        val runtime = runtime(launcher, idle = 200.milliseconds)
        runtime.model()

        withTimeout(5_000) { while (!launcher.processes.single().stopped) delay(20) }
        assertNotNull(runtime.model())
        assertEquals(2, launcher.started.size)
    }

    @Test
    fun `deleting the package stops its server`() = runBlocking {
        val launcher = FakeLauncher(workstation)
        var installed: AiModelStore.PictureReaderFiles? = files
        val runtime = runtime(launcher, installed = { installed })
        runtime.model()

        installed = null

        assertNull(runtime.model())
        assertTrue(launcher.processes.single().stopped)
    }

    // --- The watchdog, for real (Linux): a stand-in server is a `sleep`. ---

    private val linux = System.getProperty("os.name").orEmpty().startsWith("Linux")

    /** The real-app check: a killed app left its server holding the graphics card's memory. */
    @Test
    fun `a server whose app is gone is stopped by its watchdog`() {
        org.junit.Assume.assumeTrue(linux)
        val app = ProcessBuilder("/bin/sleep", "60").start()
        // The stand-in ignores SIGTERM, as a server run from Gradle had it blocked.
        val stubborn = listOf("/bin/sh", "-c", "trap '' TERM; while :; do sleep 1; done")
        val watchdog = ProcessBuilder(NativeVlServerLauncher.watched(stubborn, app.pid())).start()
        try {
            val server = waitFor { watchdog.toHandle().children().findFirst().orElse(null) }

            app.destroyForcibly().waitFor()

            assertTrue("the server outlived its app", server.onExit().get(10, java.util.concurrent.TimeUnit.SECONDS) != null && !server.isAlive)
            assertTrue(watchdog.waitFor(10, java.util.concurrent.TimeUnit.SECONDS))
        } finally {
            app.destroyForcibly()
            watchdog.toHandle().descendants().forEach { it.destroyForcibly() }
            watchdog.destroyForcibly()
        }
    }

    @Test
    fun `stopping a server stops the watchdog and the server under it`() {
        org.junit.Assume.assumeTrue(linux)
        val process = NativeVlServerLauncher.start(listOf("/bin/sleep", "62"), logFile = null)
        val pid = waitFor { process.pid.takeIf { it != null && ProcessHandle.of(it).map { h -> h.info().command().orElse("").endsWith("sleep") }.orElse(false) } }
        val server = ProcessHandle.of(pid!!).get()

        process.stop()

        assertTrue(!process.alive)
        assertTrue(server.onExit().get(10, java.util.concurrent.TimeUnit.SECONDS) != null && !server.isAlive)
    }

    /** A server started straight from the JVM had SIGTERM blocked and outlived two of them. */
    @Test
    fun `a leftover server that ignores being asked to stop is killed, and nothing else is touched`() {
        org.junit.Assume.assumeTrue(linux)
        val model = File(temporary.root, "m.gguf")
        val stubborn = ProcessBuilder("/bin/sh", "-c", "trap '' TERM; while :; do sleep 1; done", "llama-server", model.absolutePath).start()
        val stranger = ProcessBuilder("/bin/sh", "-c", "while :; do sleep 1; done", "something-else", model.absolutePath).start()
        try {
            assertTrue(NativeVlServerLauncher.stopLeftover(stubborn.pid(), model))
            assertTrue(stubborn.waitFor(10, java.util.concurrent.TimeUnit.SECONDS))

            assertTrue(!NativeVlServerLauncher.stopLeftover(stranger.pid(), model))
            assertTrue(stranger.isAlive)
        } finally {
            stubborn.destroyForcibly()
            stranger.destroyForcibly()
        }
    }

    private fun <T : Any> waitFor(find: () -> T?): T {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            find()?.let { return it }
            Thread.sleep(20)
        }
        error("not found in time")
    }
}
