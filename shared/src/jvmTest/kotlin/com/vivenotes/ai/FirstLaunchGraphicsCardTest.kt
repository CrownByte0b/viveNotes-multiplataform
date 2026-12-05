package com.vivenotes.ai

import com.vivenotes.diagnostics.DebugLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * The first launch's choice between the processor and the graphics card, on a real model store
 * with the network, the hardware and the self-test replaced: the switch is set for the user once,
 * from the card's verdict, never over a press of theirs, and left for the next launch when the
 * runtime or the card cannot be had.
 */
class FirstLaunchGraphicsCardTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val root get() = File(temporary.root, AiModelStore.DIRECTORY)

    /** Every artifact the store reached for. */
    private val attempted: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** Writes each artifact at its pinned size, as a verified download leaves it. */
    private val writing = ArtifactDownloader { artifact, destination, onBytes ->
        attempted += artifact.fileName
        RandomAccessFile(destination, "rw").use { it.setLength(artifact.bytes) }
        onBytes(artifact.bytes)
    }

    private val refusing = ArtifactDownloader { artifact, _, _ ->
        attempted += artifact.fileName
        throw IOException("the network is not available to this test")
    }

    /** The Linux wheel unpacked: the plugin's library where the wheel keeps it. */
    private val unpacking = ArchiveExtractor { _, into ->
        File(into, "onnxruntime_ep_webgpu").mkdirs()
        File(into, "onnxruntime_ep_webgpu/libonnxruntime_providers_webgpu.so").writeText("library")
    }

    private val desktop = HardwareReport(
        memoryBytes = 32L * 1024 * 1024 * 1024,
        processor = ProcessorInfo("AMD Ryzen 9 7900X 12-Core Processor", cores = 12, threads = 24),
        graphics = listOf(
            GraphicsDevice("NVIDIA GeForce RTX 4080 SUPER", 16_376L * 1024 * 1024, discrete = true),
            GraphicsDevice("AMD Raphael", null, discrete = false),
        ),
    )

    /** The Iris Xe laptop: graphics built into the processor, nothing of its own. */
    private val laptop = HardwareReport(
        memoryBytes = 16L * 1024 * 1024 * 1024,
        processor = ProcessorInfo("11th Gen Intel(R) Core(TM) i7-1195G7", cores = 4, threads = 8),
        graphics = listOf(GraphicsDevice("Intel Iris Xe Graphics", null, discrete = false)),
    )

    private val hardwareReadings = AtomicInteger()
    private val lines: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private fun store(
        preferences: AiModelPreferences,
        downloader: ArtifactDownloader = writing,
        hardware: HardwareReport = desktop,
        arch: String = "amd64",
    ) = AiModelStore(root, preferences, Dispatchers.IO, BundledModelFiles.Classpath, DebugLog(true) { lines += it },
        autoDownload = false, downloader = downloader, extractor = unpacking, windows = false,
        hardware = { hardwareReadings.incrementAndGet(); hardware }, arch = arch)

    private fun verdict(outcome: GpuOutcome) = GpuVerdict("this computer", outcome,
        adapter = 0.takeIf { outcome == GpuOutcome.Faster }, device = "NVIDIA GeForce RTX 4080 SUPER",
        processorMillis = 44.9, graphicsMillis = if (outcome == GpuOutcome.Faster) 5.6 else 129.0)

    /** [verdict] answered by a stand-in for the self-test, counting the times it is asked. */
    private class Verdicts(private val answer: suspend () -> GpuVerdict?) {
        val asked = AtomicInteger()
        suspend fun ask(): GpuVerdict? {
            asked.incrementAndGet()
            return answer()
        }
    }

    /**
     * Runs the choice to its end. True if it ran, which is when it is shown: its running flag is set
     * just before it logs that it is deciding, and cleared when it ends.
     */
    private suspend fun choose(store: AiModelStore, verdicts: Verdicts): Boolean {
        val before = lines.count { DECIDING in it }
        FirstLaunchGraphicsCard(store, verdicts::ask, DebugLog(true) { lines += it }, Dispatchers.IO).use { choice ->
            choice.start()
            withTimeout(TIMEOUT_MS) { choice.join() }
            assertFalse("not shown once it is over", choice.running.value)
        }
        return lines.count { DECIDING in it } > before
    }

    private suspend fun eventually(condition: () -> Boolean) = withTimeout(TIMEOUT_MS) {
        while (!condition()) delay(20)
    }

    @Test
    fun aCardThatIsFasterTurnsTheSwitchOn() = runBlocking<Unit> {
        val preferences = InMemoryAiModelPreferences()
        val verdicts = Verdicts { verdict(GpuOutcome.Faster) }
        store(preferences).use { store ->
            assertTrue("it ran, so it was shown", choose(store, verdicts))
            val state = store.state.value
            assertTrue(state.graphicsCardEnabled)
            assertTrue(state.graphicsCardDecided)
            assertEquals(AiModelInstallState.Installed, state.gpuRuntime)
            assertTrue("the switch shows on", state.graphicsCardOn)
            eventually { preferences.load().graphicsCardDecided }
            assertTrue(preferences.load().useGraphicsCard)
        }
        assertEquals(listOf(AiModelCatalog.GPU_RUNTIME_LINUX.fileName), attempted.toList())
        assertEquals(1, verdicts.asked.get())
        assertEquals(1, hardwareReadings.get())
        assertTrue(lines.toString(), lines.any { "graphics card turned on at first launch: self-test Faster on NVIDIA GeForce RTX 4080 SUPER" in it })
    }

    @Test
    fun aCardThatIsSlowerOrCannotRunTheModelsTurnsItOff() = runBlocking<Unit> {
        for (outcome in listOf(GpuOutcome.Slower, GpuOutcome.Failed, GpuOutcome.Unsupported, GpuOutcome.NoGraphicsCard)) {
            temporary.root.listFiles()?.forEach { it.deleteRecursively() }
            val preferences = InMemoryAiModelPreferences()
            store(preferences).use { store ->
                choose(store, Verdicts { verdict(outcome) })
                val state = store.state.value
                assertFalse(outcome.name, state.graphicsCardEnabled)
                assertTrue(outcome.name, state.graphicsCardDecided)
                assertFalse(outcome.name, state.graphicsCardOn)
                assertEquals("off keeps the runtime, as the switch does", AiModelInstallState.Installed, state.gpuRuntime)
                eventually { preferences.load().graphicsCardDecided }
                assertFalse(outcome.name, preferences.load().useGraphicsCard)
            }
            assertTrue(lines.toString(), lines.any { "graphics card turned off at first launch: self-test ${outcome.name}" in it })
        }
    }

    @Test
    fun withoutACardOfItsOwnNothingIsDownloadedOrTested() = runBlocking<Unit> {
        val preferences = InMemoryAiModelPreferences()
        val verdicts = Verdicts { verdict(GpuOutcome.Faster) }
        store(preferences, hardware = laptop).use { store ->
            choose(store, verdicts)
            val state = store.state.value
            assertFalse(state.graphicsCardEnabled)
            assertTrue(state.graphicsCardDecided)
            assertEquals(AiModelInstallState.NotInstalled, state.gpuRuntime)
            eventually { preferences.load().graphicsCardDecided }
        }
        assertTrue("downloaded $attempted", attempted.isEmpty())
        assertEquals(0, verdicts.asked.get())
        assertTrue(lines.toString(), lines.any { "graphics card turned off at first launch: no graphics card of its own" in it })
    }

    /** Made once: the next launch, and any after the user set the switch, leave it alone. */
    @Test
    fun aDecidedSwitchIsLeftAsItIs() = runBlocking<Unit> {
        val preferences = InMemoryAiModelPreferences()
        store(preferences).use { store -> choose(store, Verdicts { verdict(GpuOutcome.Faster) }) }
        eventually { preferences.load().graphicsCardDecided }
        attempted.clear()
        hardwareReadings.set(0)

        val relaunched = Verdicts { verdict(GpuOutcome.Slower) }
        store(preferences, downloader = refusing).use { store ->
            assertFalse("nothing to show on a later launch", choose(store, relaunched))
            assertTrue(store.state.value.graphicsCardEnabled)
        }
        val userTurnedItOff = InMemoryAiModelPreferences(AiModelChoices(useGraphicsCard = false, graphicsCardDecided = true))
        store(userTurnedItOff, downloader = refusing).use { store ->
            assertFalse(choose(store, relaunched))
            assertFalse(store.state.value.graphicsCardEnabled)
        }
        assertTrue(attempted.isEmpty())
        assertEquals(0, hardwareReadings.get())
        assertEquals(0, relaunched.asked.get())
    }

    /** A runtime that does not download decides nothing; the next launch tries again and decides. */
    @Test
    fun aFailedDownloadLeavesTheChoiceForTheNextLaunch() = runBlocking<Unit> {
        val preferences = InMemoryAiModelPreferences()
        val verdicts = Verdicts { verdict(GpuOutcome.Faster) }
        store(preferences, downloader = refusing).use { store ->
            assertTrue(choose(store, verdicts))
            assertFalse(store.state.value.graphicsCardDecided)
        }
        assertFalse(preferences.load().graphicsCardDecided)
        assertEquals(0, verdicts.asked.get())
        assertTrue(lines.toString(), lines.any { "left for the next launch: the WebGPU runtime did not download" in it })

        store(preferences).use { store ->
            choose(store, verdicts)
            assertTrue(store.state.value.graphicsCardOn)
        }
        eventually { preferences.load().graphicsCardDecided }
        assertEquals(1, verdicts.asked.get())
    }

    /** A card that cannot be tested decides nothing either. */
    @Test
    fun aCardThatCannotBeTestedLeavesTheChoiceForTheNextLaunch() = runBlocking<Unit> {
        val preferences = InMemoryAiModelPreferences()
        store(preferences).use { store ->
            choose(store, Verdicts { null })
            assertFalse(store.state.value.graphicsCardDecided)
        }
        assertFalse(preferences.load().graphicsCardDecided)
        assertTrue(lines.toString(), lines.any { "left for the next launch: the card could not be tested" in it })
    }

    /** The user's press while the choice is being made wins, and the choice adds nothing after it. */
    @Test
    fun aPressWhileTheChoiceIsMadeWins() = runBlocking<Unit> {
        val preferences = InMemoryAiModelPreferences()
        val testing = CompletableDeferred<Unit>()
        val pressed = CompletableDeferred<Unit>()
        val verdicts = Verdicts {
            testing.complete(Unit)
            pressed.await()
            verdict(GpuOutcome.Faster)
        }
        store(preferences).use { store ->
            val choice = FirstLaunchGraphicsCard(store, verdicts::ask, DebugLog(true) { lines += it }, Dispatchers.IO)
            choice.use {
                it.start()
                withTimeout(TIMEOUT_MS) { testing.await() }
                assertTrue(it.running.value)
                store.useGraphicsCard(false)
                pressed.complete(Unit)
                withTimeout(TIMEOUT_MS) { it.running.first { running -> !running } }
            }
            assertFalse(store.state.value.graphicsCardEnabled)
            eventually { preferences.load().graphicsCardDecided && !preferences.load().useGraphicsCard }
        }
        assertTrue(lines.toString(), lines.none { "at first launch" in it })
        assertFalse(lines.toString(), lines.any { "left for the next launch" in it })
    }

    /** Where no build of the runtime exists, there is nothing to choose. */
    @Test
    fun aPlatformWithoutTheRuntimeHasNothingToChoose() = runBlocking<Unit> {
        val verdicts = Verdicts { verdict(GpuOutcome.Faster) }
        store(InMemoryAiModelPreferences(), arch = "riscv64").use { store ->
            assertFalse(choose(store, verdicts))
            assertFalse(store.state.value.graphicsCardDecided)
        }
        assertEquals(0, hardwareReadings.get())
        assertEquals(0, verdicts.asked.get())
        assertTrue(attempted.isEmpty())
    }

    private companion object {
        const val TIMEOUT_MS = 30_000L
        const val DECIDING = "graphics card choice: first launch, deciding"
    }
}
