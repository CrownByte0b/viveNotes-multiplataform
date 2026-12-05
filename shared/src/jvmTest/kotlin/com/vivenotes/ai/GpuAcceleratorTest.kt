package com.vivenotes.ai

import com.vivenotes.diagnostics.DebugLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.test.assertNotNull

/**
 * The graphics card's rules, with the self-test, the drivers and ONNX Runtime replaced by fakes:
 * nothing before a session asks, the self-test in the background and the processor meanwhile, a
 * verdict kept for this computer as it is, registration only for a card that won, and a card
 * that fails turned off for the run.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GpuAcceleratorTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val rtx = GpuCandidate(0x10de, 0x2702, discrete = true, pciSlot = "0000:01:00.0")
    private val radeon = GpuCandidate(0x1002, 0x164e, discrete = false, pciSlot = "0000:10:00.0")

    /** The laptop's card, on which Mesa read garbage. */
    private val irisXe = GpuCandidate(0x8086, 0x9a49, discrete = false, pciSlot = "0000:00:02.0")
    private val names = mapOf(rtx to "NVIDIA GeForce RTX 4080 SUPER", radeon to "AMD Raphael", irisXe to "Intel Iris Xe Graphics")

    /** This machine's numbers from `benchmarks/onnx-gpu/`: the RTX eight times faster, the Radeon three times slower. */
    private fun measured(adapter: Int, processor: Double, graphics: Double, difference: Double = 2.1e-5) =
        GpuSelfTestReport(adapter, mapOf(0 to rtx, 1 to radeon), processor, graphics, firstRunMillis = graphics * 8, difference = difference)

    private val thisMachine = mapOf(0 to measured(0, 44.9, 5.6), 1 to measured(1, 44.9, 129.0))

    /** The adapters [thisMachine]'s self-test asks for: the RTX, which it adopts, in three processes; the slower Radeon in one. */
    private val rtxThreeTimesRadeonOnce = listOf(0, 0, 0, 1)

    /**
     * A self-test that answers from [reports], counting the adapters it was asked for, and waits for
     * [gate] if set. An adapter's later processes answer from [again] in turn, where it has them.
     */
    private class FakeSelfTest(
        private val reports: Map<Int, GpuSelfTestReport>,
        private val again: Map<Int, List<GpuSelfTestReport>> = emptyMap(),
    ) : GpuSelfTestRunner {
        val adapters = mutableListOf<Int>()
        var gate: CompletableDeferred<Unit>? = null
        override suspend fun test(library: File, adapter: Int): GpuSelfTestReport {
            val before = adapters.count { it == adapter }
            adapters += adapter
            gate?.await()
            return again[adapter]?.getOrNull(before - 1) ?: reports[adapter] ?: GpuSelfTestReport(adapter, error = "no such adapter")
        }
    }

    /** Preferences that count their reads and can refuse to save. */
    private class Preferences(verdict: GpuVerdict? = null, val refuseSaves: Boolean = false) : AiModelPreferences {
        private val inner = InMemoryAiModelPreferences(gpuVerdict = verdict)
        var reads = 0
        override fun load() = inner.load()
        override fun save(choices: AiModelChoices) = inner.save(choices)
        override fun loadGpuVerdict(): GpuVerdict? = inner.loadGpuVerdict().also { reads++ }
        override fun saveGpuVerdict(verdict: GpuVerdict?) {
            if (refuseSaves) throw java.io.IOException("read-only")
            inner.saveGpuVerdict(verdict)
        }
    }

    private inner class Harness(
        scope: TestScope,
        val installs: MutableStateFlow<AiModelInstallState> = MutableStateFlow(AiModelInstallState.Installed),
        var library: File? = temporary.newFile(),
        val preferences: Preferences = Preferences(),
        val selfTest: FakeSelfTest = FakeSelfTest(thisMachine),
        var fingerprint: String = "this computer",
        val registerFailure: Throwable? = null,
    ) {
        val events = mutableListOf<String>()
        var fingerprints = 0
        var registrations = 0

        /** The user's switch. */
        var enabled = true
        val accelerator = GpuAccelerator(
            installs = installs,
            installedLibrary = { library },
            preferences = preferences,
            log = DebugLog(enabled = true) { events += it },
            fingerprint = { fingerprints++; fingerprint },
            selfTest = selfTest,
            nameOf = { names[it] },
            register = { registrations++; registerFailure?.let { throw it }; GpuProviders { _, _ -> } },
            dispatcher = StandardTestDispatcher(scope.testScheduler),
            enabled = { enabled },
        )
    }

    private fun key(fingerprint: String) = MessageDigest.getInstance("SHA-256").digest(fingerprint.encodeToByteArray()).hex()

    private fun faster(fingerprint: String = "this computer") =
        GpuVerdict(key(fingerprint), GpuOutcome.Faster, adapter = 0, device = "NVIDIA GeForce RTX 4080 SUPER",
            processorMillis = 44.9, graphicsMillis = 5.6)

    @Test
    fun nothingIsReadRegisteredOrTestedBeforeASessionAsks() = runTest {
        val harness = Harness(this, preferences = Preferences(faster()))
        advanceUntilIdle()
        assertEquals(0, harness.fingerprints)
        assertEquals(0, harness.preferences.reads)
        assertEquals(0, harness.registrations)
        assertTrue(harness.selfTest.adapters.isEmpty())
        assertEquals(GpuAcceleration.Unknown, harness.accelerator.state.value)
        assertTrue(harness.events.toString(), harness.events.isEmpty())
        harness.accelerator.close()
    }

    @Test
    fun withoutTheRuntimeTheProcessorRunsEverything() = runTest {
        val harness = Harness(this, installs = MutableStateFlow(AiModelInstallState.NotInstalled), library = null)
        assertNull(harness.accelerator.device())
        advanceUntilIdle()
        assertEquals(GpuAcceleration.NotInstalled, harness.accelerator.state.value)
        assertTrue(harness.selfTest.adapters.isEmpty())
        assertEquals(0, harness.registrations)
        assertEquals(0, harness.fingerprints)
        harness.accelerator.close()
    }

    @Test
    fun aComputerWithoutAVerdictIsTestedInTheBackgroundWhileTheProcessorRuns() = runTest {
        val harness = Harness(this)
        assertNull("the processor runs while the card is tested", harness.accelerator.device())
        assertNull(harness.accelerator.device())
        advanceUntilIdle()

        assertEquals("one test: the card it adopts in three processes, the other in one", rtxThreeTimesRadeonOnce,
            harness.selfTest.adapters)
        val verdict = faster()
        assertEquals(verdict, harness.preferences.loadGpuVerdict())
        assertEquals(GpuAcceleration.Tested(verdict), harness.accelerator.state.value)
        assertEquals(0, harness.registrations)

        val device = assertNotNull(harness.accelerator.device())
        assertEquals(0, device.adapter)
        assertEquals("NVIDIA GeForce RTX 4080 SUPER", device.name)
        assertNotNull(harness.accelerator.device())
        assertEquals("registered once", 1, harness.registrations)
        assertEquals("the drivers are read once a run", 1, harness.fingerprints)
        assertTrue(harness.events.toString(), "ViveNotes DEBUG [ai] graphics card self-test started: no verdict yet" in harness.events)
        assertTrue(harness.events.toString(), harness.events.any {
            it.startsWith("ViveNotes DEBUG [ai] graphics card self-test: adapter 1: processor 44.9 ms, graphics card 129.0 ms")
        })
        assertTrue(harness.events.toString(), "ViveNotes DEBUG [ai] graphics card verdict: Faster on NVIDIA GeForce RTX 4080 SUPER " +
            "(adapter 0): 5.6 ms against the processor's 44.9" in harness.events)
        assertTrue("ViveNotes DEBUG [ai] WebGPU runtime registered" in harness.events)
        harness.accelerator.close()
    }

    @Test
    fun aVerdictForThisComputerIsUsedWithoutATest() = runTest {
        val harness = Harness(this, preferences = Preferences(faster()))
        val device = assertNotNull(harness.accelerator.device())
        assertEquals(0, device.adapter)
        advanceUntilIdle()
        assertTrue(harness.selfTest.adapters.isEmpty())
        assertEquals(GpuAcceleration.Tested(faster()), harness.accelerator.state.value)
        harness.accelerator.close()
    }

    @Test
    fun aChangedCardOrDriverMeansANewTest() = runTest {
        val harness = Harness(this, preferences = Preferences(faster("the driver before the update")))
        assertNull(harness.accelerator.device())
        advanceUntilIdle()
        assertEquals(rtxThreeTimesRadeonOnce, harness.selfTest.adapters)
        assertTrue(harness.events.toString(),
            "ViveNotes DEBUG [ai] graphics card self-test started: " +
                "the saved verdict is for other cards, drivers or runtimes, or an older self-test" in harness.events)
        assertEquals(faster(), harness.preferences.loadGpuVerdict())
        assertNotNull(harness.accelerator.device())
        harness.accelerator.close()
    }

    @Test
    fun aCardSlowerThanTheProcessorIsNeverRegisteredOrTestedAgain() = runTest {
        val harness = Harness(this, selfTest = FakeSelfTest(mapOf(0 to GpuSelfTestReport(0, mapOf(0 to radeon), 44.9, 129.0, 900.0, 1e-5))))
        assertNull(harness.accelerator.device())
        advanceUntilIdle()
        val verdict = GpuVerdict(key("this computer"), GpuOutcome.Slower, adapter = null, device = "AMD Raphael",
            processorMillis = 44.9, graphicsMillis = 129.0)
        assertEquals(verdict, harness.preferences.loadGpuVerdict())
        repeat(3) { assertNull(harness.accelerator.device()) }
        advanceUntilIdle()
        assertEquals(listOf(0), harness.selfTest.adapters)
        assertEquals(0, harness.registrations)
        harness.accelerator.close()
    }

    @Test
    fun aRegistrationThatFailsTurnsTheCardOffForTheRunAndKeepsTheVerdict() = runTest {
        val harness = Harness(this, preferences = Preferences(faster()),
            registerFailure = IllegalStateException("the WebGPU runtime lists no graphics device"))
        assertNull(harness.accelerator.device())
        assertNull(harness.accelerator.device())
        assertEquals("tried once", 1, harness.registrations)
        assertEquals(GpuAcceleration.Off("registration"), harness.accelerator.state.value)
        assertEquals("the next run tries again", faster(), harness.preferences.loadGpuVerdict())
        assertTrue(harness.events.toString(), "ViveNotes DEBUG [ai] graphics card registration failed: IllegalStateException: " +
            "the WebGPU runtime lists no graphics device" in harness.events)
        assertTrue("ViveNotes DEBUG [ai] graphics card off until the app restarts" in harness.events)
        harness.accelerator.close()
    }

    @Test
    fun aFailureOnTheCardTurnsItOffForTheRunOnce() = runTest {
        val harness = Harness(this, preferences = Preferences(faster()))
        assertNotNull(harness.accelerator.device())
        harness.accelerator.fail("Layout run", IllegalStateException("device lost"))
        harness.accelerator.fail("Text run", IllegalStateException("device lost"))
        assertNull(harness.accelerator.device())
        harness.accelerator.test()
        advanceUntilIdle()
        assertTrue("no test while off", harness.selfTest.adapters.isEmpty())
        assertEquals(GpuAcceleration.Off("Layout run"), harness.accelerator.state.value)
        assertEquals(faster(), harness.preferences.loadGpuVerdict())
        assertEquals(1, harness.events.count { "failed" in it })
        harness.accelerator.close()
    }

    @Test
    fun aDownloadTestsTheCardRightAwayAndALaunchDoesNot() = runTest {
        val launch = Harness(this, installs = MutableStateFlow(AiModelInstallState.Verifying))
        advanceUntilIdle()
        launch.installs.value = AiModelInstallState.Installed
        advanceUntilIdle()
        assertTrue("a launch's verification is no download", launch.selfTest.adapters.isEmpty())
        launch.accelerator.close()

        val download = Harness(this, installs = MutableStateFlow(AiModelInstallState.NotInstalled))
        advanceUntilIdle()
        assertEquals(GpuAcceleration.NotInstalled, download.accelerator.state.value)
        for (step in listOf(AiModelInstallState.Downloading(0, 7_244_584), AiModelInstallState.Downloading(7_244_584, 7_244_584),
            AiModelInstallState.Verifying, AiModelInstallState.Installed)) {
            download.installs.value = step
            advanceUntilIdle()
        }
        assertEquals(rtxThreeTimesRadeonOnce, download.selfTest.adapters)
        assertEquals(GpuAcceleration.Tested(faster()), download.accelerator.state.value)
        download.accelerator.close()
    }

    /** Turned off, the card is not even looked at; turned on again, the next session has it. */
    @Test
    fun aCardTurnedOffIsLeftAloneUntilItIsTurnedOnAgain() = runTest {
        val harness = Harness(this, preferences = Preferences(faster()))
        harness.enabled = false
        repeat(2) { assertNull(harness.accelerator.device()) }
        harness.accelerator.test()
        advanceUntilIdle()
        assertEquals(0, harness.fingerprints)
        assertEquals(0, harness.preferences.reads)
        assertEquals(0, harness.registrations)
        assertTrue(harness.selfTest.adapters.isEmpty())
        assertEquals(GpuAcceleration.Unknown, harness.accelerator.state.value)

        harness.enabled = true
        assertEquals(0, assertNotNull(harness.accelerator.device()).adapter)
        assertEquals(1, harness.registrations)
        harness.enabled = false
        assertNull("off again: the processor", harness.accelerator.device())
        harness.enabled = true
        assertNotNull(harness.accelerator.device())
        assertEquals("registered once", 1, harness.registrations)
        harness.accelerator.close()
    }

    /** A runtime that arrives while the card is off is tested only once it is on and a session asks. */
    @Test
    fun aRuntimeDownloadedWhileTheCardIsOffIsTestedOnlyOnceItIsOn() = runTest {
        val harness = Harness(this, installs = MutableStateFlow(AiModelInstallState.NotInstalled))
        harness.enabled = false
        advanceUntilIdle()
        for (step in listOf(AiModelInstallState.Downloading(0, 7_244_584), AiModelInstallState.Verifying, AiModelInstallState.Installed)) {
            harness.installs.value = step
            advanceUntilIdle()
        }
        assertTrue(harness.selfTest.adapters.isEmpty())
        assertNull(harness.accelerator.device())
        advanceUntilIdle()
        assertTrue(harness.selfTest.adapters.isEmpty())
        assertEquals(0, harness.fingerprints)

        harness.enabled = true
        assertNull("the processor runs while the card is tested", harness.accelerator.device())
        advanceUntilIdle()
        assertEquals(rtxThreeTimesRadeonOnce, harness.selfTest.adapters)
        assertNotNull(harness.accelerator.device())
        harness.accelerator.close()
    }

    /**
     * The app's accelerator reads the switch from the store: off there, it reads no driver and
     * hands out nothing; on, it acts on the verdict. A "slower" verdict for this very computer keeps
     * the real plugin from loading and the self-test from starting.
     */
    @Test
    fun theAppsAcceleratorFollowsTheStoresSwitch() = runBlocking<Unit> {
        val store = AiModelStore(temporary.newFolder(AiModelStore.DIRECTORY), InMemoryAiModelPreferences(), Dispatchers.IO,
            BundledModelFiles.Classpath, DebugLog(), false,
            { artifact, destination, onBytes ->
                RandomAccessFile(destination, "rw").use { it.setLength(artifact.bytes) }
                onBytes(artifact.bytes)
            },
            { _, into ->
                File(into, "onnxruntime_ep_webgpu").mkdirs()
                File(into, "onnxruntime_ep_webgpu/libonnxruntime_providers_webgpu.so").writeText("library")
            },
            windows = false, hardware = { error("not read") }, arch = "amd64")
        val slower = GpuVerdict(key(gpuVerdictFingerprint()), GpuOutcome.Slower, processorMillis = 44.9, graphicsMillis = 129.0)
        try {
            store.useGraphicsCard(true)
            withTimeout(30_000) { store.state.first { it.gpuRuntime == AiModelInstallState.Installed } }
            val accelerator = GpuAccelerator(store, InMemoryAiModelPreferences(gpuVerdict = slower))
            try {
                store.useGraphicsCard(false)
                assertNull(accelerator.device())
                assertEquals(GpuAcceleration.Unknown, accelerator.state.value)

                store.useGraphicsCard(true)
                assertNull(accelerator.device())
                assertEquals(GpuAcceleration.Tested(slower), accelerator.state.value)
            } finally {
                accelerator.close()
            }
        } finally {
            store.close()
        }
    }

    @Test
    fun deletingTheRuntimeStopsTheCard() = runTest {
        val harness = Harness(this, preferences = Preferences(faster()))
        assertNotNull(harness.accelerator.device())
        harness.library = null
        harness.installs.value = AiModelInstallState.NotInstalled
        advanceUntilIdle()
        assertNull(harness.accelerator.device())
        assertEquals(GpuAcceleration.NotInstalled, harness.accelerator.state.value)
        harness.accelerator.close()
    }

    @Test
    fun closingStopsARunningTestAndKeepsNoVerdict() = runTest {
        val harness = Harness(this)
        val gate = CompletableDeferred<Unit>()
        harness.selfTest.gate = gate
        assertNull(harness.accelerator.device())
        advanceUntilIdle()
        assertEquals(GpuAcceleration.Testing, harness.accelerator.state.value)
        harness.accelerator.close()
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(0), harness.selfTest.adapters)
        assertNull(harness.preferences.loadGpuVerdict())
        assertNull(harness.accelerator.device())
    }

    /** A self-test that cannot run at all is a verdict too: the processor, and no new attempt on every session. */
    @Test
    fun aSelfTestThatCannotRunIsAFailedVerdictAndNotRetried() = runTest {
        var attempts = 0
        val harness = Harness(this)
        val accelerator = GpuAccelerator(harness.installs, { harness.library }, harness.preferences, DebugLog(enabled = true) { harness.events += it },
            { "this computer" },
            object : GpuSelfTestRunner {
                override suspend fun test(library: File, adapter: Int): GpuSelfTestReport {
                    attempts++
                    throw java.io.IOException("Cannot run program \"java\"")
                }
            },
            { null },
            { GpuProviders { _, _ -> } }, StandardTestDispatcher(testScheduler))
        assertNull(accelerator.device())
        advanceUntilIdle()
        assertEquals(GpuVerdict(key("this computer"), GpuOutcome.Failed), harness.preferences.loadGpuVerdict())
        assertEquals(GpuAcceleration.Tested(GpuVerdict(key("this computer"), GpuOutcome.Failed)), accelerator.state.value)
        repeat(3) { assertNull(accelerator.device()) }
        advanceUntilIdle()
        assertEquals(1, attempts)
        assertTrue(harness.events.toString(), "ViveNotes DEBUG [ai] graphics card self-test failed: IOException: Cannot run program \"java\"" in harness.events)
        accelerator.close()
        harness.accelerator.close()
    }

    @Test
    fun aVerdictThatCannotBeSavedStillHoldsForTheRun() = runTest {
        val harness = Harness(this, preferences = Preferences(refuseSaves = true))
        assertNull(harness.accelerator.device())
        advanceUntilIdle()
        assertNotNull(harness.accelerator.device())
        assertTrue(harness.events.toString(), harness.events.any { it.startsWith("ViveNotes DEBUG [ai] graphics card verdict save failed: IOException") })
        harness.accelerator.close()
    }

    @Test
    fun theCardHasToBeOneAndAHalfTimesAsFast() {
        assertEquals(GpuOutcome.Slower, gpuVerdict("k", listOf(measured(0, 14.0, 10.0)), names::get).outcome)
        val adopted = gpuVerdict("k", listOf(measured(0, 15.0, 10.0)), names::get)
        assertEquals(GpuVerdict("k", GpuOutcome.Faster, 0, "NVIDIA GeForce RTX 4080 SUPER", 15.0, 10.0), adopted)
    }

    /** Each adapter is weighed against the processor's time in its own process, so a busy moment counts for both. */
    @Test
    fun theAdapterFastestAgainstItsOwnProcessorWinsAmongThoseThatAgree() {
        val reports = listOf(
            measured(0, 30.0, 10.0),
            measured(1, 60.0, 10.0),
            measured(2, 90.0, 9.0, difference = 0.5),
        )
        val verdict = gpuVerdict("k", reports, names::get)
        assertEquals(GpuOutcome.Faster, verdict.outcome)
        assertEquals(1, verdict.adapter)
        assertEquals("AMD Raphael", verdict.device)
    }

    @Test
    fun aCardThatComputesSomethingElseOrCannotRunFails() {
        assertEquals(GpuVerdict("k", GpuOutcome.Failed),
            gpuVerdict("k", listOf(measured(0, 44.9, 5.6, difference = 0.3)), names::get))
        assertEquals(GpuVerdict("k", GpuOutcome.Failed),
            gpuVerdict("k", listOf(GpuSelfTestReport(0, mapOf(0 to rtx), error = "OrtException: Failed to get a WebGPU device")), names::get))
        assertEquals(GpuVerdict("k", GpuOutcome.Failed),
            gpuVerdict("k", listOf(GpuSelfTestReport(0, error = "OrtException: cannot load the plugin")), names::get))
        assertEquals(GpuVerdict("k", GpuOutcome.NoGraphicsCard), gpuVerdict("k", listOf(GpuSelfTestReport(0)), names::get))
        assertEquals("a NaN is no agreement", GpuOutcome.Failed,
            gpuVerdict("k", listOf(measured(0, 44.9, 5.6, difference = Double.POSITIVE_INFINITY)), names::get).outcome)
    }

    /**
     * Regression: Mesa got an Iris Xe's results right in some processes and wrong in others, and one
     * good process had it adopted. Now a card has to agree, fast enough, in three.
     */
    @Test
    fun aCardIsAdoptedOnlyIfItAgreesInEachOfThreeProcesses() = runTest {
        val wrongTheThirdTime = measured(0, 44.9, 5.6, difference = 0.99)
        val harness = Harness(this, selfTest = FakeSelfTest(thisMachine, again = mapOf(0 to listOf(measured(0, 44.9, 5.6), wrongTheThirdTime))))
        assertNull(harness.accelerator.device())
        advanceUntilIdle()
        assertEquals(rtxThreeTimesRadeonOnce, harness.selfTest.adapters)
        assertEquals(GpuVerdict(key("this computer"), GpuOutcome.Slower, adapter = null, device = "AMD Raphael",
            processorMillis = 44.9, graphicsMillis = 129.0), harness.preferences.loadGpuVerdict())
        repeat(2) { assertNull(harness.accelerator.device()) }
        assertEquals(0, harness.registrations)
        assertEquals("every process is in the log", 3, harness.events.count { "graphics card self-test: adapter 0: " in it })
        assertTrue(harness.events.toString(), harness.events.any { "graphics card self-test: adapter 0: " in it && "difference 9.9e-01" in it })
        harness.accelerator.close()
    }

    /** A card one process rules out — it computed something else, or ran too slowly — is not tested again. */
    @Test
    fun aCardOneProcessRulesOutIsNotTestedAgain() = runTest {
        val harness = Harness(this, selfTest = FakeSelfTest(mapOf(0 to measured(0, 44.9, 5.6, difference = 0.07), 1 to measured(1, 44.9, 129.0))))
        assertNull(harness.accelerator.device())
        advanceUntilIdle()
        assertEquals(listOf(0, 1), harness.selfTest.adapters)
        assertEquals(GpuOutcome.Slower, harness.preferences.loadGpuVerdict()?.outcome)
        harness.accelerator.close()
    }

    @Test
    fun aCardsProcessesAddUpToTheirMedianTimesAndTheirLargestDifference() {
        val confirmed = confirmedReport(listOf(measured(0, 44.0, 6.0, 1e-5), measured(0, 46.0, 5.0, 3e-5), measured(0, 45.0, 5.5, 2e-5)))
        assertEquals(45.0, confirmed.processorMillis!!, 0.0)
        assertEquals(5.5, confirmed.graphicsMillis!!, 0.0)
        assertEquals(3e-5, confirmed.difference!!, 0.0)
        assertEquals("the first process compiled the shaders", 48.0, confirmed.firstRunMillis!!, 0.0)
        assertTrue(confirmed.adoptable)
        // The process that ruled the card out decides, under the lists of cards the first one made.
        val died = GpuSelfTestReport(0, error = "exited with 134 before reporting")
        assertEquals(died.copy(candidates = mapOf(0 to rtx, 1 to radeon)), confirmedReport(listOf(measured(0, 44.9, 5.6), died)))
        val slow = measured(0, 44.9, 40.0)
        assertEquals(slow, confirmedReport(listOf(measured(0, 44.9, 5.6), slow)))
        assertEquals(measured(1, 44.9, 129.0), confirmedReport(listOf(measured(1, 44.9, 129.0))))
    }

    /** Mesa's Intel driver read garbage on an Iris Xe; Windows has Intel's own driver, and other vendors stay. */
    @Test
    fun intelGraphicsAreLeftOutOnLinuxOnly() {
        val hybrid = mapOf(0 to rtx, 1 to irisXe)
        assertEquals(mapOf(0 to rtx) to mapOf(1 to irisXe), testableCards(hybrid, linux = true))
        assertEquals(hybrid to emptyMap<Int, GpuCandidate>(), testableCards(hybrid, linux = false))
        val arc = GpuCandidate(0x8086, 0x56a0, discrete = true, pciSlot = "0000:03:00.0")
        assertEquals("a discrete Arc has the same driver", emptyMap<Int, GpuCandidate>() to mapOf(0 to arc),
            testableCards(mapOf(0 to arc), linux = true))
        assertEquals(mapOf(0 to rtx, 2 to radeon) to emptyMap<Int, GpuCandidate>(), testableCards(mapOf(0 to rtx, 2 to radeon), linux = true))
    }

    /** The laptop: Intel graphics alone, on Linux. Nothing runs on the card, and the verdict says why. */
    @Test
    fun aLinuxComputerWithOnlyIntelGraphicsIsUnsupportedAndNothingRunsOnTheCard() = runTest {
        val harness = Harness(this, selfTest = FakeSelfTest(mapOf(0 to GpuSelfTestReport(0, unsupported = mapOf(0 to irisXe)))))
        assertNull(harness.accelerator.device())
        advanceUntilIdle()
        assertEquals(listOf(0), harness.selfTest.adapters)
        val verdict = GpuVerdict(key("this computer"), GpuOutcome.Unsupported, device = "Intel Iris Xe Graphics")
        assertEquals(verdict, harness.preferences.loadGpuVerdict())
        assertEquals(GpuAcceleration.Tested(verdict), harness.accelerator.state.value)
        repeat(2) { assertNull(harness.accelerator.device()) }
        advanceUntilIdle()
        assertEquals("tested once", listOf(0), harness.selfTest.adapters)
        assertEquals(0, harness.registrations)
        for (event in listOf(
            "graphics card self-test: adapter 0 (8086:9a49) left out: Intel graphics on Linux compute wrong results",
            "graphics card self-test: no card to test",
            "graphics card verdict: Unsupported on Intel Iris Xe Graphics",
        )) assertTrue(harness.events.toString(), "ViveNotes DEBUG [ai] $event" in harness.events)
        harness.accelerator.close()
    }

    @Test
    fun aHybridLaptopOnLinuxUsesItsOtherCardAndIntelAloneIsUnsupported() {
        val hybrid = GpuSelfTestReport(0, mapOf(0 to rtx), 44.9, 5.6, 45.0, 2.1e-5, unsupported = mapOf(1 to irisXe))
        assertEquals(GpuVerdict("k", GpuOutcome.Faster, 0, "NVIDIA GeForce RTX 4080 SUPER", 44.9, 5.6), gpuVerdict("k", listOf(hybrid), names::get))
        assertEquals(GpuVerdict("k", GpuOutcome.Unsupported, device = "Intel Iris Xe Graphics"),
            gpuVerdict("k", listOf(GpuSelfTestReport(0, unsupported = mapOf(0 to irisXe))), names::get))
        assertEquals("a failure is still a failure", GpuOutcome.Failed,
            gpuVerdict("k", listOf(GpuSelfTestReport(0, unsupported = mapOf(0 to irisXe), error = "OrtException: no device")), names::get).outcome)
    }

    @Test
    fun dawnNumbersDiscreteCardsFirstAndSoftwareAndVirtualAdaptersNotAtAll() {
        val virtio = GpuCandidate(0x1af4, 0x1050, discrete = false, pciSlot = "0000:00:02.0")
        val warp = GpuCandidate(0x1414, 0x008c, discrete = false)
        val secondRtx = GpuCandidate(0x10de, 0x2704, discrete = true, pciSlot = "0000:02:00.0")
        // ONNX Runtime listed the Radeon after the RTX here, by card number; the order Dawn uses is by type.
        assertEquals(listOf(rtx, secondRtx, radeon), inDawnOrder(listOf(radeon, virtio, secondRtx, warp, rtx)) { it })
        val windows = listOf(GpuCandidate(0x8086, 0x56a0, discrete = false), GpuCandidate(0x10de, 0x2702, discrete = false))
        assertEquals("without slots or a discrete mark the listed order stands", windows, inDawnOrder(windows) { it })
    }

    /** This machine as its Vulkan loader lists it. */
    private val rtxVulkan = VulkanDevice(0x10de, 0x2702, VulkanDevice.DISCRETE, "0000:01:00.0", "NVIDIA GeForce RTX 4080 SUPER")
    private val radeonVulkan = VulkanDevice(0x1002, 0x164e, VulkanDevice.INTEGRATED, "0000:10:00.0",
        "AMD Ryzen 9 7900X 12-Core Processor (RADV RAPHAEL_MENDOCINO)")
    private val llvmpipe = VulkanDevice(0x10005, 0, VulkanDevice.CPU, null, "llvmpipe (LLVM 22.1.8, 256 bits)")

    @Test
    fun eachCardIsTestedOnceUnderTheNumberDawnGivesItEvenWhenTheLoaderListsItTwice() {
        assertEquals("the host", mapOf(0 to rtx, 1 to radeon), vulkanCandidates(listOf(rtxVulkan, radeonVulkan, llvmpipe)))
        // Flatpak's runtime: each driver's manifest is found under two paths, so every card is listed twice.
        val sandbox = listOf(rtxVulkan, rtxVulkan, radeonVulkan, radeonVulkan, llvmpipe, llvmpipe)
        assertEquals("the sandbox", mapOf(0 to rtx, 2 to radeon), vulkanCandidates(sandbox))
        assertEquals(listOf(rtxVulkan, rtxVulkan, radeonVulkan, radeonVulkan, llvmpipe, llvmpipe), vulkanInDawnOrder(sandbox))
        // Mesa's device-select layer may list the integrated card first; Dawn still numbers the discrete one first.
        assertEquals(mapOf(0 to rtx, 1 to radeon), vulkanCandidates(listOf(llvmpipe, radeonVulkan, rtxVulkan)))
        assertEquals("a processor is no card", emptyMap<Int, GpuCandidate>(), vulkanCandidates(listOf(llvmpipe)))
        val venus = VulkanDevice(0x1af4, 0x1050, VulkanDevice.VIRTUAL, "0000:00:02.0", "Virtio-GPU Venus")
        assertEquals("a virtual card is numbered, not tested", mapOf(0 to rtx), vulkanCandidates(listOf(venus, rtxVulkan)))
        val twin = rtxVulkan.copy(pciSlot = "0000:02:00.0")
        assertEquals("two cards of one model in two slots", mapOf(0 to rtx, 1 to rtx.copy(pciSlot = "0000:02:00.0")),
            vulkanCandidates(listOf(rtxVulkan, twin)))
        val unslotted = rtxVulkan.copy(pciSlot = null)
        assertEquals("without slots two of one model are one", mapOf(0 to rtx.copy(pciSlot = null)),
            vulkanCandidates(listOf(unslotted, unslotted)))
    }

    @Test
    fun theLoadersListComesFirstAndOnnxRuntimesIsNumberedWhereThereIsNone() {
        assertEquals(mapOf(0 to rtx, 2 to radeon),
            dawnCandidates(listOf(radeon, rtx), { it }, vulkan = { listOf(rtxVulkan, rtxVulkan, radeonVulkan, radeonVulkan) }))
        assertEquals(mapOf(0 to rtx, 1 to radeon), dawnCandidates(listOf(radeon, rtx), { it }, vulkan = { null }))
        assertEquals("nothing where the plugin lists no card", emptyMap<Int, GpuCandidate>(),
            dawnCandidates(emptyList<GpuCandidate>(), { it }, vulkan = { listOf(rtxVulkan) }))
    }

    /** Regression: in the Flatpak, adapter 1 is the RTX again, and the verdict named the Radeon after its place in a list. */
    @Test
    fun theVerdictNamesTheCardDawnsNumberIsNotTheOneAtThatPlace() {
        val sandbox = mapOf(0 to rtx, 2 to radeon)
        val verdict = gpuVerdict("k", listOf(
            GpuSelfTestReport(0, sandbox, 45.0, 30.0, 240.0, 2.1e-5),
            GpuSelfTestReport(2, sandbox, 45.0, 5.5, 44.0, 2.1e-5),
        ), names::get)
        assertEquals(2, verdict.adapter)
        assertEquals("AMD Raphael", verdict.device)
    }

    @Test
    fun theSelfTestAsksForEachCardTheFirstProcessListsAndForNoOtherNumber() = runTest {
        val sandbox = mapOf(0 to rtx, 2 to radeon)
        val harness = Harness(this, selfTest = FakeSelfTest(mapOf(
            0 to GpuSelfTestReport(0, sandbox, 44.9, 5.6, 45.0, 2.1e-5),
            2 to GpuSelfTestReport(2, sandbox, 44.9, 129.0, 900.0, 2.1e-5),
        )))
        assertNull(harness.accelerator.device())
        advanceUntilIdle()
        assertEquals("the RTX in three processes, the Radeon once under its own number", listOf(0, 0, 0, 2), harness.selfTest.adapters)
        assertEquals(faster(), harness.preferences.loadGpuVerdict())
        harness.accelerator.close()
    }

    /** The first launch's choice waits for a verdict: the saved one at once, else the self-test's, which it starts. */
    @Test
    fun awaitingAVerdictTestsOnlyWhenThereIsNone() = runTest {
        val saved = Harness(this, preferences = Preferences(faster()))
        assertEquals(faster(), saved.accelerator.awaitVerdict())
        assertTrue("a verdict that holds is not tested again", saved.selfTest.adapters.isEmpty())
        assertEquals(0, saved.registrations)
        saved.accelerator.close()

        val fresh = Harness(this)
        val verdict = assertNotNull(fresh.accelerator.awaitVerdict())
        assertEquals(GpuOutcome.Faster, verdict.outcome)
        assertEquals(rtxThreeTimesRadeonOnce, fresh.selfTest.adapters)
        assertEquals(verdict, fresh.preferences.loadGpuVerdict())
        assertEquals("deciding registers nothing: sessions do that", 0, fresh.registrations)
        assertEquals(GpuAcceleration.Tested(verdict), fresh.accelerator.state.value)
        fresh.accelerator.close()
    }

    /** A self-test already running, say the one a finished download started, is waited for rather than run twice. */
    @Test
    fun awaitingAVerdictJoinsTheSelfTestUnderWay() = runTest {
        val harness = Harness(this)
        val gate = CompletableDeferred<Unit>().also { harness.selfTest.gate = it }
        assertNull(harness.accelerator.device())
        advanceUntilIdle()
        assertEquals(GpuAcceleration.Testing, harness.accelerator.state.value)
        val waiting = async { harness.accelerator.awaitVerdict() }
        advanceUntilIdle()
        assertFalse(waiting.isCompleted)
        gate.complete(Unit)
        assertEquals(GpuOutcome.Faster, waiting.await()?.outcome)
        assertEquals("one self-test", rtxThreeTimesRadeonOnce, harness.selfTest.adapters)
        harness.accelerator.close()
    }

    /** Nothing to wait for: no runtime, the switch off, the card off for the run, or closed. */
    @Test
    fun aCardThatCannotBeTestedHasNoVerdictToAwait() = runTest {
        val missing = Harness(this, installs = MutableStateFlow(AiModelInstallState.NotInstalled), library = null)
        assertNull(missing.accelerator.awaitVerdict())
        missing.accelerator.close()

        val switchedOff = Harness(this).apply { enabled = false }
        assertNull(switchedOff.accelerator.awaitVerdict())
        assertTrue(switchedOff.selfTest.adapters.isEmpty())
        switchedOff.accelerator.close()

        val failed = Harness(this)
        failed.accelerator.fail("run", IllegalStateException("device lost"))
        assertNull(failed.accelerator.awaitVerdict())
        assertTrue(failed.selfTest.adapters.isEmpty())
        failed.accelerator.close()

        val closed = Harness(this)
        closed.accelerator.close()
        assertNull(closed.accelerator.awaitVerdict())
        assertTrue(closed.selfTest.adapters.isEmpty())
    }

    @Test
    fun onlyTheSelfTestsOwnLineIsItsReport() {
        val report = measured(0, 44.9, 5.6)
        val line = GpuSelfTest.REPORT + kotlinx.serialization.json.Json.encodeToString(report)
        assertEquals(report, selfTestReport(line))
        assertNull(selfTestReport("Warning: maxDynamicUniformBuffersPerPipelineLayout artificially reduced from 507904 to 16"))
        assertNull(selfTestReport(GpuSelfTest.REPORT + "{\"adapter\":"))
        assertNull(selfTestReport(" " + line))
        assertTrue(report.agrees)
        assertEquals(44.9 / 5.6, report.speedup!!, 1e-9)
        assertFalse(GpuSelfTestReport(0, mapOf(0 to rtx), error = "x").measured)
        val leftOut = GpuSelfTestReport(0, unsupported = mapOf(0 to irisXe))
        assertEquals(leftOut, selfTestReport(GpuSelfTest.REPORT + kotlinx.serialization.json.Json.encodeToString(leftOut)))
        assertEquals("a report from before Intel was left out still reads", GpuSelfTestReport(0),
            selfTestReport(GpuSelfTest.REPORT + "{\"adapter\":0,\"candidates\":{}}"))
    }

    @Test
    fun theDeviceItHandsOutAddsItsAdapterToASession() = runTest {
        val added = mutableListOf<Int>()
        val accelerator = GpuAccelerator(MutableStateFlow(AiModelInstallState.Installed), { temporary.newFile() },
            InMemoryAiModelPreferences(gpuVerdict = faster().copy(adapter = 2)), DebugLog(), { "this computer" },
            FakeSelfTest(emptyMap()), { null }, { GpuProviders { _, adapter -> added += adapter } },
            StandardTestDispatcher(testScheduler))
        val device = assertNotNull(accelerator.device())
        ai.onnxruntime.OrtSession.SessionOptions().use { options -> device.addTo(options) }
        assertEquals(listOf(2), added)
        assertEquals("NVIDIA GeForce RTX 4080 SUPER", device.name)
        accelerator.close()
    }
}
