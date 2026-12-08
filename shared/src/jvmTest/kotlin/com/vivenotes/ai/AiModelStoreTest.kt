package com.vivenotes.ai

import com.vivenotes.diagnostics.DebugLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

/**
 * The model store on desktop paths: what is installed is read from the files, never remembered;
 * a package is installed whole or not at all; and the formula-model rules decide what recognition
 * runs. Android's `AiModelStoreTest` cases are here as well, with the network replaced by fakes.
 */
class AiModelStoreTest {
    @get:Rule
    val temporary = TemporaryFolder()

    /** Every artifact the store reached for. */
    private val attempted: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** Records and refuses, as Android's test does: the network is not available to these tests. */
    private val refusing = ArtifactDownloader { artifact, _, _ ->
        attempted += artifact.fileName
        throw IOException("the network is not available to this test")
    }

    /**
     * Writes each artifact as a sparse file of its pinned size — what a verified download leaves,
     * without 113 MB of traffic. The store trusts its downloader's verification, so this installs.
     */
    private val writing = ArtifactDownloader { artifact, destination, onBytes ->
        attempted += artifact.fileName
        RandomAccessFile(destination, "rw").use { it.setLength(artifact.bytes) }
        onBytes(artifact.bytes)
    }

    private fun store(
        root: File = File(temporary.root, AiModelStore.DIRECTORY),
        downloader: ArtifactDownloader = refusing,
        autoDownload: Boolean = false,
        preferences: AiModelPreferences = InMemoryAiModelPreferences(),
        bundled: BundledModelFiles = BundledModelFiles.Classpath,
        log: DebugLog = DebugLog(),
        extractor: ArchiveExtractor = unpacking,
        windows: Boolean = false,
        hardware: () -> HardwareReport = { desktopPc },
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        arch: String = "amd64",
    ) = AiModelStore(root, preferences, ioDispatcher, bundled, log, autoDownload, downloader, extractor, windows, hardware, arch)

    /** [Dispatchers.IO], except that while [holding] it keeps what is dispatched, and [release] runs that newest first. */
    private class ReversingDispatcher : CoroutineDispatcher() {
        private val held = mutableListOf<Runnable>()

        @Volatile
        var holding = false

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            synchronized(held) {
                if (holding) {
                    held += block
                    return
                }
            }
            Dispatchers.IO.dispatch(context, block)
        }

        fun release() {
            val blocks = synchronized(held) {
                holding = false
                held.reversed().also { held.clear() }
            }
            blocks.forEach { it.run() }
        }
    }

    /** A desktop: 32 GB, twelve cores, a 16 GB graphics card. */
    private val desktopPc = HardwareReport(
        memoryBytes = 32L * 1024 * 1024 * 1024,
        processor = ProcessorInfo("AMD Ryzen 9 7900X 12-Core Processor", cores = 12, threads = 24),
        graphics = listOf(GraphicsDevice("NVIDIA GeForce RTX 4080 SUPER", 16_376L * 1024 * 1024, discrete = true)),
    )

    /**
     * Every archive unpacked: what llama.cpp's Linux archive holds that matters, its server one
     * folder down, or for a WebGPU wheel the plugin's library where the wheel keeps it — on Windows
     * beside the shader compiler and the Agility SDK preview, as the real wheel has them.
     */
    private val unpacked: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val unpacking = ArchiveExtractor { archive, into ->
        unpacked += archive.name
        if (archive.name.endsWith(".whl")) {
            File(into, "onnxruntime_ep_webgpu").mkdirs()
            if ("win_" in archive.name) {
                File(into, "onnxruntime_ep_webgpu/onnxruntime_providers_webgpu.dll").writeText("library")
                File(into, "onnxruntime_ep_webgpu/dxcompiler.dll").writeText("compiler")
                File(into, "onnxruntime_ep_webgpu/D3D12").mkdirs()
                File(into, "onnxruntime_ep_webgpu/D3D12/D3D12Core.dll").writeText("preview")
                File(into, "onnxruntime_ep_webgpu/D3D12/d3d12SDKLayers.dll").writeText("preview")
            } else {
                File(into, "onnxruntime_ep_webgpu/libonnxruntime_providers_webgpu.so").writeText("library")
            }
        } else {
            File(into, "llama-b12823").mkdirs()
            File(into, "llama-b12823/llama-server").writeText("#!/bin/sh\n")
        }
    }

    private suspend fun settle(store: AiModelStore): AiModelsState {
        val state = withTimeout(SETTLE_TIMEOUT_MS) {
            store.state.first { state ->
                state.handwritingText !is AiModelInstallState.Verifying &&
                    FormulaEngine.entries.none { state.formula(it) is AiModelInstallState.Verifying }
            }
        }
        // The eager branch runs just after the state it decides from is published, so give it the
        // chance to be wrong before concluding that it wasn't.
        delay(SETTLE_GRACE_MS)
        return state
    }

    private suspend fun installed(store: AiModelStore, engine: FormulaEngine) = withTimeout(SETTLE_TIMEOUT_MS) {
        store.state.first { it.formula(engine) == AiModelInstallState.Installed }
    }

    private suspend fun eventually(condition: () -> Boolean) = withTimeout(SETTLE_TIMEOUT_MS) {
        while (!condition()) delay(20)
    }

    @Test
    fun aFreshStoreHasTheBundledOcrAndNoFormulaModels() = runBlocking<Unit> {
        store().use { store ->
            val state = settle(store)

            assertEquals(AiModelInstallState.Installed, state.handwritingText)
            assertEquals(AiModelInstallState.NotInstalled, state.formulaLatex)
            assertEquals(AiModelInstallState.NotInstalled, state.uniMerNet)
            assertEquals(AiModelInstallState.NotInstalled, state.uniMerNetSmall)
            assertEquals(AiModelInstallState.NotInstalled, state.uniMerNetBase)
            assertEquals(FormulaEngine.UniMerNetSmall, state.formulaEngine)
            assertFalse(state.formulaReady)
            assertNull(store.installedFormulaFiles())
            assertNull(store.installedUniMerNetFiles())
            assertNull(store.installedUniMerNetFiles(FormulaEngine.UniMerNetSmall))
            assertNull(store.installedUniMerNetFiles(FormulaEngine.UniMerNetBase))
            // The bundled graphs open from the jar.
            assertEquals(AiModelCatalog.TEXT_MODEL.bytes, store.openTextModel().use { it.readBytes().size.toLong() })
        }
    }

    /** Android's: "off" cannot quietly stop meaning off. */
    @Test
    fun aStoreBuiltWithoutAutoDownloadNeverReachesForTheNetwork() = runBlocking<Unit> {
        store().use { settle(it) }

        assertTrue("reached for $attempted with auto-download off", attempted.isEmpty())
    }

    @Test
    fun bundledSmallVerificationLogsItsIdentityOnlyWhenDebugIsEnabled() = runBlocking<Unit> {
        for (enabled in listOf(false, true)) {
            val lines = Collections.synchronizedList(mutableListOf<String>())
            store(root = File(temporary.root, "ocr-$enabled"), log = DebugLog(enabled) { lines += it }).use { store ->
                assertEquals(AiModelInstallState.Installed, settle(store).handwritingText)
            }
            if (enabled) {
                assertTrue(lines.toString(), lines.any { it.contains("bundled OCR verified: PP-OCRv6 Small") })
            } else {
                assertTrue(lines.toString(), lines.isEmpty())
            }
        }
    }

    /** Android's `anInstalledPackageIsNeverFetchedAgain`, after the first fetch that installed it. */
    @Test
    fun autoDownloadFetchesTheDefaultOnceAndNeverAgain() = runBlocking<Unit> {
        store(downloader = writing, autoDownload = true).use { store ->
            settle(store)
            installed(store, FormulaEngine.UniMerNetSmall)
        }
        assertEquals(AiModelCatalog.formulaArtifacts(FormulaEngine.UniMerNetSmall).map { it.fileName }, attempted.toList())

        attempted.clear()
        store(downloader = refusing, autoDownload = true).use { store ->
            val state = settle(store)
            assertEquals(AiModelInstallState.Installed, state.uniMerNetSmall)
        }
        assertTrue("reached for $attempted despite the default being installed", attempted.isEmpty())
    }

    @Test
    fun aFailedFirstRunSmallDownloadRetriesOnTheNextLaunch() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        store(root, downloader = refusing, autoDownload = true).use { store ->
            val state = withTimeout(SETTLE_TIMEOUT_MS) {
                store.state.first { it.uniMerNetSmall is AiModelInstallState.Failed }
            }
            assertFalse(state.formulaReady)
            assertNull(store.installedUniMerNetFiles(FormulaEngine.UniMerNetSmall))
            assertTrue(root.listFiles().orEmpty().none { it.name.endsWith(".part") })
        }
        assertEquals(listOf(AiModelCatalog.UNIMERNET_SMALL_ENCODER.fileName), attempted.toList())

        attempted.clear()
        store(root, downloader = writing, autoDownload = true).use { store ->
            val state = installed(store, FormulaEngine.UniMerNetSmall)
            assertEquals(FormulaEngine.UniMerNetSmall, state.formulaEngine)
            assertTrue(state.formulaReady)
            assertEquals(AiModelInstallState.NotInstalled, state.uniMerNet)
            assertEquals(AiModelInstallState.NotInstalled, state.formulaLatex)
        }
        assertEquals(AiModelCatalog.formulaArtifacts(FormulaEngine.UniMerNetSmall).map { it.fileName }, attempted.toList())
    }

    @Test
    fun deletingAutomaticallyInstalledSmallStopsDownloadsAcrossRelaunch() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        val preferences = InMemoryAiModelPreferences()
        store(root, downloader = writing, autoDownload = true, preferences = preferences).use { store ->
            installed(store, FormulaEngine.UniMerNetSmall)
            store.delete(FormulaEngine.UniMerNetSmall)
            eventually { FormulaEngine.UniMerNetSmall in preferences.load().deletedFormulaEngines }
        }
        attempted.clear()
        store(root, downloader = refusing, autoDownload = true, preferences = preferences).use { store ->
            assertEquals(AiModelInstallState.NotInstalled, settle(store).uniMerNetSmall)
        }
        assertTrue("fetched $attempted after deleting Small", attempted.isEmpty())
    }

    /**
     * The launch's own fetch of the default model is marked until it ends, installed or failed, for
     * the first-launch badge; a download the user asks for is not.
     */
    @Test
    fun theLaunchsOwnDownloadIsMarkedUntilItEnds() = runBlocking<Unit> {
        val gate = CompletableDeferred<Unit>()
        val gated = ArtifactDownloader { artifact, destination, onBytes ->
            gate.await()
            writing.download(artifact, destination, onBytes)
        }
        store(downloader = gated, autoDownload = true).use { store ->
            val fetching = withTimeout(SETTLE_TIMEOUT_MS) { store.state.first { it.launchDownload != null } }
            assertEquals(FormulaEngine.UniMerNetSmall, fetching.launchDownload)
            gate.complete(Unit)
            assertNull("ended with the install itself", installed(store, FormulaEngine.UniMerNetSmall).launchDownload)

            store.download(FormulaEngine.UniMerNetTiny)
            val asked = withTimeout(SETTLE_TIMEOUT_MS) {
                store.state.first { it.uniMerNet !is AiModelInstallState.NotInstalled }
            }
            assertNull("the user's own download", asked.launchDownload)
            assertNull(installed(store, FormulaEngine.UniMerNetTiny).launchDownload)
        }

        store(File(temporary.root, "failing"), downloader = refusing, autoDownload = true).use { store ->
            val failed = withTimeout(SETTLE_TIMEOUT_MS) { store.state.first { it.uniMerNetSmall is AiModelInstallState.Failed } }
            assertNull(failed.launchDownload)
        }
        store(File(temporary.root, "installed"), downloader = writing).use { store ->
            assertNull("nothing fetched without autoDownload", settle(store).launchDownload)
        }
    }

    @Test
    fun autoDownloadHonoursADeletedDefault() = runBlocking<Unit> {
        val deleted = InMemoryAiModelPreferences(AiModelChoices(deletedFormulaEngines = setOf(FormulaEngine.UniMerNetSmall)))
        store(autoDownload = true, preferences = deleted).use { settle(it) }

        assertTrue("fetched $attempted after the user deleted it", attempted.isEmpty())
    }

    @Test
    fun aDownloadInstallsTheWholePackageAndHandsRecognitionToIt() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        store(root, downloader = writing).use { store ->
            settle(store)
            store.download(FormulaEngine.FormulaNetS)
            val state = installed(store, FormulaEngine.FormulaNetS)

            // The only installed model is the one in use, though the default is another.
            assertEquals(FormulaEngine.FormulaNetS, state.formulaEngine)
            assertTrue(state.formulaReady)
            val files = store.installedFormulaFiles()!!
            assertEquals(AiModelCatalog.FORMULA_MODEL.bytes, files.model.length())
            assertEquals(AiModelCatalog.FORMULA_TOKENIZER.bytes, files.tokenizer.length())
            assertEquals(File(root, "pp-formulanet-s-v1"), files.model.parentFile)
            assertTrue(File(files.model.parentFile, ".verified").isFile)
            assertTrue("staging left behind", root.listFiles()!!.none { it.name.endsWith(".part") })
        }
    }

    @Test
    fun smallAndTinyInstallIndependentlyAndDeletingSmallPreservesTiny() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        val preferences = InMemoryAiModelPreferences()
        store(root, downloader = writing, preferences = preferences).use { store ->
            settle(store)
            for (engine in listOf(FormulaEngine.UniMerNetTiny, FormulaEngine.UniMerNetSmall)) {
                store.download(engine)
                installed(store, engine)
            }
            val small = store.installedUniMerNetFiles(FormulaEngine.UniMerNetSmall)!!
            val tiny = store.installedUniMerNetFiles(FormulaEngine.UniMerNetTiny)!!
            assertEquals(File(root, "unimernet-small-v1"), small.encoder.parentFile)
            assertEquals(AiModelCatalog.UNIMERNET_SMALL_ENCODER.bytes, small.encoder.length())
            assertEquals(AiModelCatalog.UNIMERNET_SMALL_DECODER.bytes, small.decoder.length())
            assertEquals(AiModelCatalog.UNIMERNET_SMALL_TOKENIZER.bytes, small.tokenizer.length())
            assertEquals(File(root, "unimernet-tiny-v1"), tiny.encoder.parentFile)
            assertEquals(FormulaEngine.UniMerNetSmall, store.state.value.formulaEngine)
            assertNull(store.installedUniMerNetFiles(FormulaEngine.FormulaNetS))

            store.delete(FormulaEngine.UniMerNetSmall)
            assertEquals(FormulaEngine.UniMerNetTiny, store.state.value.formulaEngine)
            assertNull(store.installedUniMerNetFiles(FormulaEngine.UniMerNetSmall))
            assertTrue(tiny.encoder.isFile && tiny.decoder.isFile)
            eventually { FormulaEngine.UniMerNetSmall in preferences.load().deletedFormulaEngines }
            eventually { !small.encoder.parentFile.exists() }
        }
        store(root, preferences = preferences).use { store ->
            assertEquals(FormulaEngine.UniMerNetTiny, settle(store).formulaEngine)
            assertNull(store.installedUniMerNetFiles(FormulaEngine.UniMerNetSmall))
            assertTrue(store.installedUniMerNetFiles(FormulaEngine.UniMerNetTiny)!!.encoder.isFile)
        }
    }

    @Test
    fun aFailedSmallDownloadPreservesTheInstalledTinyPackageAndReportsProgress() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        val lines = Collections.synchronizedList(mutableListOf<String>())
        val failing = ArtifactDownloader { artifact, destination, onBytes ->
            if (artifact == AiModelCatalog.UNIMERNET_SMALL_DECODER) throw IOException("Small decoder interrupted")
            writing.download(artifact, destination, onBytes)
        }
        store(root, downloader = failing, log = DebugLog(enabled = true) { lines += it }).use { store ->
            settle(store)
            store.download(FormulaEngine.UniMerNetTiny)
            installed(store, FormulaEngine.UniMerNetTiny)
            store.download(FormulaEngine.UniMerNetSmall)
            val state = withTimeout(SETTLE_TIMEOUT_MS) {
                store.state.first { it.uniMerNetSmall is AiModelInstallState.Failed }
            }
            assertEquals(AiModelInstallState.Failed("Small decoder interrupted"), state.uniMerNetSmall)
            assertEquals(AiModelInstallState.Installed, state.uniMerNet)
            assertEquals(FormulaEngine.UniMerNetTiny, state.formulaEngine)
            assertFalse(File(root, "unimernet-small-v1").exists())
            assertTrue(root.listFiles()!!.none { it.name.endsWith(".part") })
            assertTrue(lines.toString(), lines.any {
                it.contains("UniMERNet Small download after ${AiModelCatalog.UNIMERNET_SMALL_ENCODER.bytes} bytes failed")
            })
            // The decoder failed before its first byte, so the tokenizer after it never started.
            assertFalse("$attempted", AiModelCatalog.UNIMERNET_SMALL_TOKENIZER.fileName in attempted)
        }
    }

    @Test
    fun installingSmallKeepsAnExplicitTinyChoiceAcrossRelaunch() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        val preferences = InMemoryAiModelPreferences()
        store(root, downloader = writing, preferences = preferences).use { store ->
            settle(store)
            store.download(FormulaEngine.UniMerNetTiny)
            installed(store, FormulaEngine.UniMerNetTiny)
            store.selectFormulaEngine(FormulaEngine.UniMerNetTiny)
            eventually { preferences.load().formulaEngine == FormulaEngine.UniMerNetTiny }
            store.download(FormulaEngine.UniMerNetSmall)
            installed(store, FormulaEngine.UniMerNetSmall)
            assertEquals(FormulaEngine.UniMerNetTiny, store.state.value.formulaEngine)
        }
        store(root, preferences = preferences).use { store ->
            assertEquals(FormulaEngine.UniMerNetTiny, settle(store).formulaEngine)
            store.selectFormulaEngine(FormulaEngine.UniMerNetSmall)
            eventually { preferences.load().formulaEngine == FormulaEngine.UniMerNetSmall }
        }
        store(root, preferences = preferences).use { store ->
            assertEquals(FormulaEngine.UniMerNetSmall, settle(store).formulaEngine)
        }
    }

    /**
     * Base downloads into a slot of its own beside Small's, and takes math over only once Use is
     * pressed on it; deleting it then hands math back to Small and leaves Small's files alone.
     */
    @Test
    fun baseInstallsBesideSmallAndReadsOnlyOnceChosen() = runBlocking<Unit> {
        val small = FormulaEngine.UniMerNetSmall
        val base = FormulaEngine.UniMerNetBase
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        val preferences = InMemoryAiModelPreferences()
        store(root, downloader = writing, preferences = preferences).use { store ->
            settle(store)
            store.download(small)
            installed(store, small)
            attempted.clear()
            store.download(base)
            assertEquals(small, installed(store, base).formulaEngine)
            assertEquals(AiModelCatalog.formulaArtifacts(base).map { it.fileName }, attempted.toList())

            val files = store.installedUniMerNetFiles(base)!!
            assertEquals(File(root, "unimernet-base-v1"), files.encoder.parentFile)
            assertEquals(AiModelCatalog.UNIMERNET_BASE_ENCODER.bytes, files.encoder.length())
            assertEquals(AiModelCatalog.UNIMERNET_BASE_DECODER.bytes, files.decoder.length())
            assertEquals(AiModelCatalog.UNIMERNET_BASE_TOKENIZER.bytes, files.tokenizer.length())
            assertTrue(File(files.encoder.parentFile, ".verified").isFile)
            assertEquals(File(root, "unimernet-small-v1"), store.installedUniMerNetFiles(small)!!.encoder.parentFile)

            store.selectFormulaEngine(base)
            assertEquals(base, store.state.value.formulaEngine)
            eventually { preferences.load().formulaEngine == base }
        }
        store(root, preferences = preferences).use { store ->
            assertEquals(base, settle(store).formulaEngine)
            store.delete(base)
            assertEquals(small, store.state.value.formulaEngine)
            assertNull(store.installedUniMerNetFiles(base))
            eventually { !File(root, "unimernet-base-v1").exists() }
            eventually { base in preferences.load().deletedFormulaEngines }
            assertTrue(store.installedUniMerNetFiles(small)!!.encoder.isFile)
        }
    }

    @Test
    fun aFailedDownloadLeavesNothingBehindAndRetryInstalls() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        val lines = Collections.synchronizedList(mutableListOf<String>())
        var fail = true
        val flaky = ArtifactDownloader { artifact, destination, onBytes ->
            if (fail && artifact == AiModelCatalog.UNIMERNET_DECODER) throw IOException("Chain validation failed")
            writing.download(artifact, destination, onBytes)
        }
        store(root, downloader = flaky, log = DebugLog(enabled = true) { lines += it }).use { store ->
            settle(store)
            store.download(FormulaEngine.UniMerNetTiny)
            val failed = withTimeout(SETTLE_TIMEOUT_MS) {
                store.state.first { it.uniMerNet is AiModelInstallState.Failed }
            }

            assertEquals(AiModelInstallState.Failed("Chain validation failed"), failed.uniMerNet)
            assertFalse(File(root, "unimernet-tiny-v1").exists())
            assertTrue(root.listFiles()!!.none { it.name.endsWith(".part") })
            // The log says how far it got, which the pane's one line cannot.
            assertTrue(lines.toString(), lines.any {
                it.contains("UniMERNet-T download after ${AiModelCatalog.UNIMERNET_ENCODER.bytes} bytes failed: IOException")
            })

            fail = false
            store.download(FormulaEngine.UniMerNetTiny)
            installed(store, FormulaEngine.UniMerNetTiny)
        }
    }

    /**
     * Retry pressed the moment the pane shows a failure downloads again: the failed job has
     * published its state by then but has not returned, and the press is not taken for it.
     */
    @Test
    fun aRetryPressedAsTheFailureShowsDownloadsAgain() = runBlocking<Unit> {
        val failures = AtomicInteger()
        val failingOnce = ArtifactDownloader { artifact, destination, onBytes ->
            if (artifact == AiModelCatalog.UNIMERNET_DECODER && failures.getAndIncrement() == 0) {
                throw IOException("Chain validation failed")
            }
            writing.download(artifact, destination, onBytes)
        }
        store(downloader = failingOnce).use { store ->
            settle(store)
            // Unconfined, so the retry runs on the download's own thread as it publishes the failure.
            launch(Dispatchers.Unconfined) {
                store.state.first { it.uniMerNet is AiModelInstallState.Failed }
                store.download(FormulaEngine.UniMerNetTiny)
            }
            store.download(FormulaEngine.UniMerNetTiny)

            val retried = withTimeoutOrNull(10_000) {
                store.state.first { it.uniMerNet == AiModelInstallState.Installed }
            }
            assertEquals(AiModelInstallState.Installed, retried?.uniMerNet)
            assertEquals(2, failures.get())
        }
    }

    @Test
    fun useAndDeleteAreRememberedAndHandRecognitionOver() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        val preferences = InMemoryAiModelPreferences()
        store(root, downloader = writing, preferences = preferences).use { store ->
            settle(store)
            FormulaEngine.entries.forEach { store.download(it); installed(store, it) }
            // All installed: the best one is in use until somebody picks.
            assertEquals(FormulaEngine.UniMerNetSmall, store.state.value.formulaEngine)

            store.selectFormulaEngine(FormulaEngine.FormulaNetS)
            assertEquals(FormulaEngine.FormulaNetS, store.state.value.formulaEngine)
            eventually { preferences.load().formulaEngine == FormulaEngine.FormulaNetS }

            store.delete(FormulaEngine.FormulaNetS)
            assertEquals(AiModelInstallState.NotInstalled, store.state.value.formulaLatex)
            assertEquals(FormulaEngine.UniMerNetSmall, store.state.value.formulaEngine)
            eventually { !File(root, "pp-formulanet-s-v1").exists() }
            eventually { FormulaEngine.FormulaNetS in preferences.load().deletedFormulaEngines }

            // Only an installed model can be chosen.
            store.selectFormulaEngine(FormulaEngine.FormulaNetS)
            assertEquals(FormulaEngine.UniMerNetSmall, store.state.value.formulaEngine)
        }
        // The choice survives a relaunch while its model is installed.
        store(root, preferences = InMemoryAiModelPreferences(AiModelChoices(FormulaEngine.UniMerNetTiny))).use { store ->
            assertEquals(FormulaEngine.UniMerNetTiny, settle(store).formulaEngine)
        }
    }

    /**
     * A relaunch trusts its own marker and checks sizes; a marker for other pins — another model in
     * the slot — sends it back to a full SHA-256 pass, which these sparse files fail.
     */
    @Test
    fun aRelaunchTrustsAMatchingMarkerButVerifiesAnyOther() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        store(root, downloader = writing).use { store ->
            settle(store)
            store.download(FormulaEngine.UniMerNetTiny)
            installed(store, FormulaEngine.UniMerNetTiny)
        }
        store(root).use { assertEquals(AiModelInstallState.Installed, settle(it).uniMerNet) }

        File(root, "unimernet-tiny-v1/.verified").writeText("some other model")
        store(root).use { assertEquals(AiModelInstallState.NotInstalled, settle(it).uniMerNet) }
    }

    @Test
    fun aTruncatedFileIsNotAnInstall() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        store(root, downloader = writing).use { store ->
            settle(store)
            store.download(FormulaEngine.FormulaNetS)
            installed(store, FormulaEngine.FormulaNetS)
        }
        RandomAccessFile(File(root, "pp-formulanet-s-v1/pp-formulanet-s.onnx"), "rw").use { it.setLength(1_000) }

        store(root).use { assertEquals(AiModelInstallState.NotInstalled, settle(it).formulaLatex) }
    }

    /** A process killed mid-download cannot clean up after itself, so the next launch does. */
    @Test
    fun staleStagingIsRemovedAtLaunch() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        val stale = File(root, ".unimernet-tiny-v1-12345.part").apply { mkdirs() }
        File(stale, "unimernet-tiny-decoder-int8.onnx").writeText("half")
        val unrelated = File(root, "keep-me").apply { mkdirs() }

        store(root).use { settle(it) }

        assertFalse(stale.exists())
        assertTrue(unrelated.exists())
    }

    @Test
    fun closingCancelsADownloadAndRemovesItsStaging() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val hanging = ArtifactDownloader { _, destination, _ ->
            destination.writeText("partial")
            started.complete(Unit)
            awaitCancellation()
        }
        val store = store(root, downloader = hanging)
        settle(store)
        store.download(FormulaEngine.UniMerNetTiny)
        withTimeout(SETTLE_TIMEOUT_MS) { started.await() }

        store.close()

        eventually { root.listFiles().orEmpty().none { it.name.endsWith(".part") } }
        assertFalse(File(root, "unimernet-tiny-v1").exists())
    }

    /** The detector, recognizer and dictionary are one capability: any of them missing fails it. */
    @Test
    fun aMissingOrAlteredBundledFileFailsTheOcrModel() = runBlocking<Unit> {
        val missingDictionary = BundledModelFiles { name ->
            if (name == AiModelCatalog.TEXT_DICTIONARY.fileName) null else BundledModelFiles.Classpath.open(name)
        }
        store(bundled = missingDictionary).use { store ->
            assertEquals(AiModelInstallState.Failed("Bundled OCR model is unavailable"), settle(store).handwritingText)
        }

        val alteredDetector = BundledModelFiles { name ->
            if (name == AiModelCatalog.DETECTION_MODEL.fileName) ByteArrayInputStream(ByteArray(10)) else BundledModelFiles.Classpath.open(name)
        }
        store(root = File(temporary.root, "other"), bundled = alteredDetector).use { store ->
            assertEquals(AiModelInstallState.Failed("Bundled OCR model is unavailable"), settle(store).handwritingText)
        }
    }

    /** Convert to text's layout model is asked for, never fetched as a launch's default is. */
    @Test
    fun thePictureLayoutModelIsNeverFetchedUnasked() = runBlocking<Unit> {
        store(downloader = writing, autoDownload = true).use { store ->
            val state = settle(store)
            installed(store, FormulaEngine.UniMerNetSmall)

            assertEquals(AiModelInstallState.NotInstalled, state.pictureLayout)
            assertNull(store.installedPictureLayoutFile())
        }
        assertFalse("fetched $attempted", AiModelCatalog.PICTURE_LAYOUT_MODEL.fileName in attempted)
        assertFalse("fetched $attempted", AiModelStore.RETIRED_TABLE_MODEL in attempted)
    }

    /** The layout graph alone: SLANet+ is no longer part of the package. */
    @Test
    fun thePictureLayoutModelInstallsAloneAndIsFoundAgainOnTheNextLaunch() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        store(root, downloader = writing).use { store ->
            settle(store)
            store.downloadPictureLayout()
            withTimeout(SETTLE_TIMEOUT_MS) { store.state.first { it.pictureLayout == AiModelInstallState.Installed } }

            val file = store.installedPictureLayoutFile()!!
            assertEquals(AiModelCatalog.PICTURE_LAYOUT_MODEL.bytes, file.length())
            assertEquals(File(root, AiModelStore.PICTURE_LAYOUT_SLOT), file.parentFile)
            assertEquals(setOf(AiModelCatalog.PICTURE_LAYOUT_MODEL.fileName, ".verified"),
                file.parentFile.list().orEmpty().toSet())
            // A formula model is a different package: installing the layout model chose nothing.
            assertFalse(store.state.value.formulaReady)
        }
        assertEquals(listOf(AiModelCatalog.PICTURE_LAYOUT_MODEL.fileName), attempted.toList())

        store(root).use { store ->
            assertEquals(AiModelInstallState.Installed, settle(store).pictureLayout)
        }
    }

    @Test
    fun aFailedPictureLayoutDownloadSaysSoAndLeavesNothing() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        store(root).use { store ->
            settle(store)
            store.downloadPictureLayout()
            val failed = withTimeout(SETTLE_TIMEOUT_MS) {
                store.state.first { it.pictureLayout is AiModelInstallState.Failed }
            }.pictureLayout as AiModelInstallState.Failed

            assertEquals("the network is not available to this test", failed.message)
            assertNull(store.installedPictureLayoutFile())
            eventually { root.listFiles().orEmpty().none { it.name.endsWith(".part") } }
            assertFalse(File(root, AiModelStore.PICTURE_LAYOUT_SLOT).exists())
        }
    }

    @Test
    fun deletingThePictureLayoutModelRemovesItsFiles() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        store(root, downloader = writing).use { store ->
            settle(store)
            store.downloadPictureLayout()
            withTimeout(SETTLE_TIMEOUT_MS) { store.state.first { it.pictureLayout == AiModelInstallState.Installed } }

            store.deletePictureLayout()

            assertEquals(AiModelInstallState.NotInstalled, store.state.value.pictureLayout)
            assertNull(store.installedPictureLayoutFile())
            eventually { !File(root, AiModelStore.PICTURE_LAYOUT_SLOT).exists() }
        }
        store(root).use { store -> assertEquals(AiModelInstallState.NotInstalled, settle(store).pictureLayout) }
    }

    /** The URL names one revision of the repository, so the bytes under it cannot change beneath the pin. */
    @Test
    fun thePictureLayoutPinNamesOneRevision() {
        val artifact = AiModelCatalog.PICTURE_LAYOUT_MODEL
        assertTrue(artifact.url, Regex("^https://huggingface\\.co/PaddlePaddle/PP-DocLayoutV3_onnx/resolve/[0-9a-f]{40}/inference\\.onnx$")
            .matches(artifact.url))
        assertTrue(Regex("^[0-9a-f]{64}$").matches(artifact.sha256))
    }

    @Test
    fun thePicturePackageIsTheLayoutGraphAlone() {
        assertEquals(listOf(AiModelCatalog.PICTURE_LAYOUT_MODEL), AiModelCatalog.pictureLayoutArtifacts)
        assertEquals(AiModelCatalog.PICTURE_LAYOUT_MODEL.bytes, AiModelCatalog.pictureLayoutBytes)
    }

    /**
     * A slot installed while SLANet+ rode in the package: its marker vouches for the layout graph
     * among others, so it stays installed with no second hash of 130 MB, loses the table graph's
     * file, and is marked for the layout graph alone — the next launch takes it as it is.
     */
    @Test
    fun aPictureSlotThatHeldTheTableGraphStaysInstalledAndLosesIt() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        val slot = File(root, AiModelStore.PICTURE_LAYOUT_SLOT).apply { mkdirs() }
        val layout = AiModelCatalog.PICTURE_LAYOUT_MODEL
        RandomAccessFile(File(slot, layout.fileName), "rw").use { it.setLength(layout.bytes) }
        val table = File(slot, AiModelStore.RETIRED_TABLE_MODEL)
        RandomAccessFile(table, "rw").use { it.setLength(7_782_138L) }
        File(slot, ".verified").writeText("${layout.fileName}:${layout.bytes}:${layout.sha256}\n" +
            "${AiModelStore.RETIRED_TABLE_MODEL}:7782138:7790c0c13ce064782c9d22ebeb16b4da8216f83d3ba576da962c106ef58386da")

        repeat(2) {
            store(root).use { store ->
                val state = withTimeout(SETTLE_TIMEOUT_MS) {
                    store.state.first { it.pictureLayout !is AiModelInstallState.Verifying }
                }
                assertEquals(AiModelInstallState.Installed, state.pictureLayout)
                assertEquals(File(slot, layout.fileName), store.installedPictureLayoutFile())
            }
            assertFalse(table.exists())
            assertEquals("${layout.fileName}:${layout.bytes}:${layout.sha256}", File(slot, ".verified").readText())
        }
    }

    /** A marker that vouches for other bytes than the pin's is no marker: the sparse stand-in fails its hash. */
    @Test
    fun aPictureSlotMarkedForOtherBytesVerifiesAgainAndIsNotInstalled() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        val slot = File(root, AiModelStore.PICTURE_LAYOUT_SLOT).apply { mkdirs() }
        val layout = AiModelCatalog.PICTURE_LAYOUT_MODEL
        RandomAccessFile(File(slot, layout.fileName), "rw").use { it.setLength(layout.bytes) }
        File(slot, ".verified").writeText("${layout.fileName}:${layout.bytes}:${"0".repeat(64)}")

        store(root).use { store ->
            val state = withTimeout(SETTLE_TIMEOUT_MS) {
                store.state.first { it.pictureLayout !is AiModelInstallState.Verifying }
            }
            assertEquals(AiModelInstallState.NotInstalled, state.pictureLayout)
        }
    }

    /** PaddleOCR-VL is asked for, never fetched as a launch's default is. */
    @Test
    fun thePictureReaderIsNeverFetchedUnasked() = runBlocking<Unit> {
        store(downloader = writing, autoDownload = true).use { store ->
            assertEquals(AiModelInstallState.NotInstalled, settle(store).pictureReader)
            assertNull(store.installedPictureReader())
        }
        assertTrue("fetched $attempted", AiModelCatalog.pictureReaderArtifacts(windows = false, arch = "amd64").none { it.fileName in attempted })
    }

    @Test
    fun thePictureReaderInstallsWithItsRuntimeUnpackedAndIsFoundAgain() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        store(root, downloader = writing).use { store ->
            settle(store)
            store.downloadPictureReader()
            withTimeout(SETTLE_TIMEOUT_MS) { store.state.first { it.pictureReader == AiModelInstallState.Installed } }

            val slot = File(root, AiModelStore.PICTURE_READER_SLOT)
            val files = store.installedPictureReader()!!
            assertEquals(File(slot, AiModelCatalog.PICTURE_READER_MODEL.fileName), files.model)
            assertEquals(AiModelCatalog.PICTURE_READER_MODEL.bytes, files.model.length())
            assertEquals(File(slot, AiModelCatalog.PICTURE_READER_PROJECTOR.fileName), files.projector)
            assertEquals(File(slot, "runtime/llama-b12823/llama-server"), files.server)
            assertEquals(AiModelCatalog.pictureReaderBytes(windows = false, arch = "amd64"), store.pictureReaderBytes)
        }
        assertEquals(AiModelCatalog.pictureReaderArtifacts(windows = false, arch = "amd64").map { it.fileName }.toSet(), attempted.toSet())
        assertEquals(listOf(AiModelCatalog.PICTURE_READER_RUNTIME_LINUX.fileName), unpacked.toList())

        store(root).use { store -> assertEquals(AiModelInstallState.Installed, settle(store).pictureReader) }
    }

    @Test
    fun windowsDownloadsItsOwnRuntime() = runBlocking<Unit> {
        store(downloader = writing, windows = true).use { store ->
            settle(store)
            assertEquals(AiModelCatalog.pictureReaderBytes(windows = true, arch = "amd64"), store.pictureReaderBytes)
        }
        assertTrue(AiModelCatalog.pictureReaderArtifacts(windows = true, arch = "amd64").contains(AiModelCatalog.PICTURE_READER_RUNTIME_WINDOWS))
    }

    /** PaddleOCR-VL is x86-64 only: an ARM computer has nothing to offer, fetch, find or delete. */
    @Test
    fun anArmComputerOffersNoPictureReader() = runBlocking<Unit> {
        val lines = Collections.synchronizedList(mutableListOf<String>())
        store(downloader = writing, arch = "aarch64", log = DebugLog(true) { lines += it }).use { store ->
            assertEquals(AiModelInstallState.NotInstalled, settle(store).pictureReader)
            assertEquals(0L, store.pictureReaderBytes)
            store.downloadPictureReader()
            store.deletePictureReader()
            delay(SETTLE_GRACE_MS)
            assertEquals(AiModelInstallState.NotInstalled, store.state.value.pictureReader)
            assertNull(store.installedPictureReader())
        }
        assertEquals(emptyList<String>(), attempted.toList())
        assertTrue(lines.toString(), lines.any { "reader=none for this platform" in it })
    }

    @Test
    fun aRuntimeThatUnpacksNoServerFailsTheInstallAndLeavesNothing() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        store(root, downloader = writing, extractor = ArchiveExtractor { _, into -> into.mkdirs() }).use { store ->
            settle(store)
            store.downloadPictureReader()
            withTimeout(SETTLE_TIMEOUT_MS) { store.state.first { it.pictureReader is AiModelInstallState.Failed } }

            assertNull(store.installedPictureReader())
            eventually { root.listFiles().orEmpty().none { it.name.endsWith(".part") } }
            assertFalse(File(root, AiModelStore.PICTURE_READER_SLOT).exists())
        }
    }

    @Test
    fun aPictureReaderWhoseRuntimeIsGoneIsNotInstalled() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        store(root, downloader = writing).use { store ->
            settle(store)
            store.downloadPictureReader()
            withTimeout(SETTLE_TIMEOUT_MS) { store.state.first { it.pictureReader == AiModelInstallState.Installed } }
        }
        File(root, "${AiModelStore.PICTURE_READER_SLOT}/runtime").deleteRecursively()

        store(root).use { store -> assertEquals(AiModelInstallState.NotInstalled, settle(store).pictureReader) }
    }

    @Test
    fun deletingThePictureReaderRemovesItsFiles() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        store(root, downloader = writing).use { store ->
            settle(store)
            store.downloadPictureReader()
            withTimeout(SETTLE_TIMEOUT_MS) { store.state.first { it.pictureReader == AiModelInstallState.Installed } }

            store.deletePictureReader()

            assertEquals(AiModelInstallState.NotInstalled, store.state.value.pictureReader)
            assertNull(store.installedPictureReader())
            eventually { !File(root, AiModelStore.PICTURE_READER_SLOT).exists() }
        }
    }

    /** The model under one revision of PaddlePaddle's repository, the runtime under one llama.cpp release. */
    @Test
    fun thePictureReaderPinsNameOneRevisionAndOneRelease() {
        listOf(AiModelCatalog.PICTURE_READER_MODEL, AiModelCatalog.PICTURE_READER_PROJECTOR).forEach { artifact ->
            assertTrue(artifact.url, Regex("^https://huggingface\\.co/PaddlePaddle/PaddleOCR-VL-1\\.6-GGUF/resolve/[0-9a-f]{40}/[^/]+\\.gguf$")
                .matches(artifact.url))
            assertFalse(artifact.archive)
        }
        listOf(AiModelCatalog.PICTURE_READER_RUNTIME_LINUX, AiModelCatalog.PICTURE_READER_RUNTIME_WINDOWS).forEach { artifact ->
            assertTrue(artifact.url, artifact.url.startsWith(
                "https://github.com/ggml-org/llama.cpp/releases/download/${AiModelCatalog.PICTURE_READER_RUNTIME_RELEASE}/"))
            assertTrue(artifact.url.endsWith(artifact.fileName))
            assertTrue(artifact.archive)
        }
        (listOf(true, false).flatMap { AiModelCatalog.pictureReaderArtifacts(it, arch = "amd64") }).forEach { artifact ->
            assertTrue(Regex("^[0-9a-f]{64}$").matches(artifact.sha256))
        }
    }

    /** The WebGPU runtime is asked for, never fetched as a launch's default is. */
    @Test
    fun theGpuRuntimeIsNeverFetchedUnasked() = runBlocking<Unit> {
        store(downloader = writing, autoDownload = true).use { store ->
            assertEquals(AiModelInstallState.NotInstalled, settle(store).gpuRuntime)
            installed(store, FormulaEngine.UniMerNetSmall)
            assertNull(store.installedGpuRuntime())
        }
        assertFalse("fetched $attempted", attempted.any { it.endsWith(".whl") })
    }

    @Test
    fun theGpuRuntimeInstallsWithItsLibraryUnpackedAndIsFoundAgain() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        val lines = Collections.synchronizedList(mutableListOf<String>())
        store(root, downloader = writing, log = DebugLog(true) { lines += it }).use { store ->
            settle(store)
            assertEquals(AiModelCatalog.GPU_RUNTIME_LINUX.bytes, store.gpuRuntimeBytes)
            store.downloadGpuRuntime()
            withTimeout(SETTLE_TIMEOUT_MS) { store.state.first { it.gpuRuntime == AiModelInstallState.Installed } }

            val slot = File(root, AiModelStore.GPU_RUNTIME_SLOT)
            assertEquals(File(slot, "runtime/onnxruntime_ep_webgpu/libonnxruntime_providers_webgpu.so"),
                store.installedGpuRuntime()?.library)
            assertEquals(AiModelCatalog.GPU_RUNTIME_LINUX.bytes, File(slot, AiModelCatalog.GPU_RUNTIME_LINUX.fileName).length())
            // Another package: installing the runtime touched no model.
            assertEquals(AiModelInstallState.NotInstalled, store.state.value.pictureLayout)
            assertFalse(store.state.value.formulaReady)
        }
        assertEquals(listOf(AiModelCatalog.GPU_RUNTIME_LINUX.fileName), attempted.toList())
        assertEquals(listOf(AiModelCatalog.GPU_RUNTIME_LINUX.fileName), unpacked.toList())
        assertTrue(lines.toString(), lines.any { "gpu=notinstalled" in it })
        assertTrue(lines.toString(), lines.any { "WebGPU installed" in it })

        store(root, log = DebugLog(true) { lines += it }).use { store ->
            assertEquals(AiModelInstallState.Installed, settle(store).gpuRuntime)
            assertTrue(store.installedGpuRuntime()!!.library.isFile)
        }
        assertTrue(lines.toString(), lines.any { "gpu=installed" in it })
    }

    @Test
    fun windowsAndArmTakeTheirOwnWheel() = runBlocking<Unit> {
        val windowsRoot = File(temporary.root, "windows")
        store(windowsRoot, downloader = writing, windows = true).use { store ->
            settle(store)
            assertEquals(AiModelCatalog.GPU_RUNTIME_WINDOWS.bytes, store.gpuRuntimeBytes)
            store.downloadGpuRuntime()
            withTimeout(SETTLE_TIMEOUT_MS) { store.state.first { it.gpuRuntime == AiModelInstallState.Installed } }
            assertEquals(File(windowsRoot, "${AiModelStore.GPU_RUNTIME_SLOT}/runtime/onnxruntime_ep_webgpu/onnxruntime_providers_webgpu.dll"),
                store.installedGpuRuntime()?.library)
            val plugin = store.installedGpuRuntime()!!.library.parentFile
            assertTrue("the shader compiler stays", File(plugin, "dxcompiler.dll").isFile)
            assertFalse("the Agility SDK preview is never installed", File(plugin, "D3D12").exists())
        }
        store(File(temporary.root, "arm"), downloader = writing, arch = "aarch64").use { store ->
            settle(store)
            assertEquals(AiModelCatalog.GPU_RUNTIME_LINUX_ARM64.bytes, store.gpuRuntimeBytes)
            store.downloadGpuRuntime()
            withTimeout(SETTLE_TIMEOUT_MS) { store.state.first { it.gpuRuntime == AiModelInstallState.Installed } }
        }
        assertEquals(listOf(AiModelCatalog.GPU_RUNTIME_WINDOWS.fileName, AiModelCatalog.GPU_RUNTIME_LINUX_ARM64.fileName), attempted.toList())
    }

    /** No wheel is built for this processor: nothing to offer, fetch or find. */
    @Test
    fun aPlatformWithoutAWheelOffersNoGpuRuntime() = runBlocking<Unit> {
        val lines = Collections.synchronizedList(mutableListOf<String>())
        store(downloader = writing, arch = "riscv64", log = DebugLog(true) { lines += it }).use { store ->
            assertEquals(AiModelInstallState.NotInstalled, settle(store).gpuRuntime)
            assertEquals(0L, store.gpuRuntimeBytes)
            store.downloadGpuRuntime()
            store.deleteGpuRuntime()
            store.useGraphicsCard(true)
            delay(SETTLE_GRACE_MS)
            assertEquals(AiModelInstallState.NotInstalled, store.state.value.gpuRuntime)
            assertFalse(store.state.value.graphicsCardOn)
            assertNull(store.installedGpuRuntime())
        }
        assertEquals(emptyList<String>(), attempted.toList())
        assertTrue(lines.toString(), lines.any { "gpu=none for this platform" in it })
    }

    /** An install made while the Agility SDK preview was kept loses it at the next launch, and stays installed. */
    @Test
    fun anAgilitySdkLeftByAnEarlierWindowsInstallIsRemovedAtLaunch() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        store(root, downloader = writing, windows = true).use { store ->
            settle(store)
            store.downloadGpuRuntime()
            withTimeout(SETTLE_TIMEOUT_MS) { store.state.first { it.gpuRuntime == AiModelInstallState.Installed } }
        }
        val agility = File(root, "${AiModelStore.GPU_RUNTIME_SLOT}/${AiModelStore.GPU_RUNTIME_AGILITY_SDK}")
        assertEquals(File(root, "${AiModelStore.GPU_RUNTIME_SLOT}/runtime/onnxruntime_ep_webgpu/D3D12"), agility)
        File(agility, "D3D12Core.dll").apply { parentFile.mkdirs() }.writeText("preview")

        val lines = Collections.synchronizedList(mutableListOf<String>())
        store(root, windows = true, log = DebugLog(true) { lines += it }).use { store ->
            assertEquals(AiModelInstallState.Installed, settle(store).gpuRuntime)
            assertFalse(agility.exists())
            assertTrue(store.installedGpuRuntime()!!.library.isFile)
        }
        assertTrue(lines.toString(), lines.any { "removed runtime/onnxruntime_ep_webgpu/D3D12 from WebGPU's slot" in it })

        // Linux keeps whatever its own wheel unpacked: nothing is dropped there.
        val linuxRoot = File(temporary.root, "linux")
        store(linuxRoot, downloader = writing).use { store ->
            settle(store)
            store.downloadGpuRuntime()
            withTimeout(SETTLE_TIMEOUT_MS) { store.state.first { it.gpuRuntime == AiModelInstallState.Installed } }
        }
        val linuxFolder = File(linuxRoot, "${AiModelStore.GPU_RUNTIME_SLOT}/${AiModelStore.GPU_RUNTIME_AGILITY_SDK}").apply { mkdirs() }
        store(linuxRoot).use { store -> assertEquals(AiModelInstallState.Installed, settle(store).gpuRuntime) }
        assertTrue(linuxFolder.isDirectory)
    }

    @Test
    fun aWheelThatUnpacksNoLibraryFailsTheInstallAndLeavesNothing() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        store(root, downloader = writing, extractor = ArchiveExtractor { _, into -> into.mkdirs() }).use { store ->
            settle(store)
            store.downloadGpuRuntime()
            val failed = withTimeout(SETTLE_TIMEOUT_MS) {
                store.state.first { it.gpuRuntime is AiModelInstallState.Failed }
            }.gpuRuntime as AiModelInstallState.Failed

            assertEquals("WebGPU is incomplete", failed.message)
            assertNull(store.installedGpuRuntime())
            eventually { root.listFiles().orEmpty().none { it.name.endsWith(".part") } }
            assertFalse(File(root, AiModelStore.GPU_RUNTIME_SLOT).exists())
        }
    }

    @Test
    fun aGpuRuntimeWhoseLibraryIsGoneIsNotInstalled() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        store(root, downloader = writing).use { store ->
            settle(store)
            store.downloadGpuRuntime()
            withTimeout(SETTLE_TIMEOUT_MS) { store.state.first { it.gpuRuntime == AiModelInstallState.Installed } }
        }
        File(root, "${AiModelStore.GPU_RUNTIME_SLOT}/runtime/onnxruntime_ep_webgpu/libonnxruntime_providers_webgpu.so").delete()

        store(root).use { store ->
            assertEquals(AiModelInstallState.NotInstalled, settle(store).gpuRuntime)
            assertNull(store.installedGpuRuntime())
        }
    }

    @Test
    fun deletingTheGpuRuntimeRemovesItsFiles() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        store(root, downloader = writing).use { store ->
            settle(store)
            store.downloadGpuRuntime()
            withTimeout(SETTLE_TIMEOUT_MS) { store.state.first { it.gpuRuntime == AiModelInstallState.Installed } }

            store.deleteGpuRuntime()

            assertEquals(AiModelInstallState.NotInstalled, store.state.value.gpuRuntime)
            assertNull(store.installedGpuRuntime())
            eventually { !File(root, AiModelStore.GPU_RUNTIME_SLOT).exists() }
        }
        store(root).use { store -> assertEquals(AiModelInstallState.NotInstalled, settle(store).gpuRuntime) }
    }

    /** The graphics card switch: on fetches the runtime once, off keeps it, and the choice outlives the run. */
    @Test
    fun theGraphicsCardSwitchFetchesTheRuntimeOnceAndIsRemembered() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        val preferences = InMemoryAiModelPreferences()
        val lines = Collections.synchronizedList(mutableListOf<String>())
        store(root, downloader = writing, preferences = preferences, log = DebugLog(true) { lines += it }).use { store ->
            val launched = settle(store)
            assertTrue("on unless turned off", launched.graphicsCardEnabled)
            assertFalse("no runtime to run on yet", launched.graphicsCardOn)

            store.useGraphicsCard(true)
            withTimeout(SETTLE_TIMEOUT_MS) { store.state.first { it.gpuRuntime == AiModelInstallState.Installed } }
            assertTrue(store.state.value.graphicsCardOn)

            store.useGraphicsCard(false)
            assertFalse(store.state.value.graphicsCardEnabled)
            assertFalse(store.state.value.graphicsCardOn)
            assertEquals("off keeps the runtime", AiModelInstallState.Installed, store.state.value.gpuRuntime)
            assertTrue(store.installedGpuRuntime()!!.library.isFile)
            eventually { !preferences.load().useGraphicsCard }

            store.useGraphicsCard(true)
            assertTrue(store.state.value.graphicsCardOn)
            eventually { preferences.load().useGraphicsCard }
            store.useGraphicsCard(false)
            eventually { !preferences.load().useGraphicsCard }
            delay(SETTLE_GRACE_MS)
        }
        assertEquals("one download", listOf(AiModelCatalog.GPU_RUNTIME_LINUX.fileName), attempted.toList())
        assertTrue(lines.toString(), lines.any { "graphics card turned on" in it })
        assertTrue(lines.toString(), lines.any { "graphics card turned off" in it })

        store(root, preferences = preferences, log = DebugLog(true) { lines += it }).use { store ->
            val relaunched = settle(store)
            assertFalse(relaunched.graphicsCardEnabled)
            assertEquals(AiModelInstallState.Installed, relaunched.gpuRuntime)
            assertFalse(relaunched.graphicsCardOn)
        }
        assertTrue(lines.toString(), lines.any { "gpu=installed (turned off)" in it })
    }

    /** A download that failed shows the switch off, and pressing it again tries again. */
    @Test
    fun turningTheGraphicsCardOnAfterAFailedDownloadTriesAgain() = runBlocking<Unit> {
        val failures = AtomicInteger(1)
        val failingOnce = ArtifactDownloader { artifact, destination, onBytes ->
            if (failures.getAndDecrement() > 0) {
                attempted += artifact.fileName
                throw IOException("the network is not available to this attempt")
            }
            writing.download(artifact, destination, onBytes)
        }
        store(downloader = failingOnce).use { store ->
            settle(store)
            store.useGraphicsCard(true)
            withTimeout(SETTLE_TIMEOUT_MS) { store.state.first { it.gpuRuntime is AiModelInstallState.Failed } }
            assertFalse(store.state.value.graphicsCardOn)
            assertTrue(store.state.value.graphicsCardEnabled)

            store.useGraphicsCard(true)
            withTimeout(SETTLE_TIMEOUT_MS) { store.state.first { it.gpuRuntime == AiModelInstallState.Installed } }
            assertTrue(store.state.value.graphicsCardOn)
        }
        assertEquals(List(2) { AiModelCatalog.GPU_RUNTIME_LINUX.fileName }, attempted.toList())
    }

    /**
     * Pressed while the launch still reads the preferences, the switch wins over what they held,
     * and the runtime is fetched once the launch has found it missing.
     */
    @Test
    fun theGraphicsCardSwitchPressedDuringTheLaunchCheckIsKept() = runBlocking<Unit> {
        val reading = CountDownLatch(1)
        val saved = InMemoryAiModelPreferences(AiModelChoices(useGraphicsCard = false))
        val preferences = object : AiModelPreferences by saved {
            override fun load(): AiModelChoices {
                reading.await()
                return saved.load()
            }
        }
        store(downloader = writing, preferences = preferences).use { store ->
            assertEquals(AiModelInstallState.Verifying, store.state.value.gpuRuntime)
            store.useGraphicsCard(true)
            reading.countDown()
            withTimeout(SETTLE_TIMEOUT_MS) { store.state.first { it.gpuRuntime == AiModelInstallState.Installed } }
            assertTrue(store.state.value.graphicsCardEnabled)
            eventually { saved.load().useGraphicsCard }
        }
        assertEquals(listOf(AiModelCatalog.GPU_RUNTIME_LINUX.fileName), attempted.toList())
    }

    /**
     * The first launch's setting of the graphics card switch is made once and never over the user's:
     * it is remembered as decided, a second one does nothing, and neither does one after a press.
     */
    @Test
    fun theFirstLaunchChoiceIsMadeOnceAndNeverOverTheUser() = runBlocking<Unit> {
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        val preferences = InMemoryAiModelPreferences()
        store(root, preferences = preferences).use { store ->
            val launched = settle(store)
            assertFalse(launched.graphicsCardDecided)
            assertTrue(launched.graphicsCardEnabled)

            assertTrue(store.chooseGraphicsCard(false, "no graphics card of its own"))
            assertFalse(store.state.value.graphicsCardEnabled)
            assertTrue(store.state.value.graphicsCardDecided)
            eventually { preferences.load().graphicsCardDecided }
            assertFalse(preferences.load().useGraphicsCard)

            assertFalse(store.chooseGraphicsCard(true, "again"))
            assertFalse(store.state.value.graphicsCardEnabled)
        }
        store(root, preferences = preferences).use { store ->
            assertTrue("remembered", settle(store).graphicsCardDecided)
            assertFalse(store.chooseGraphicsCard(true, "a later launch"))
            assertFalse(store.state.value.graphicsCardEnabled)
        }

        val pressed = InMemoryAiModelPreferences()
        store(File(temporary.root, "pressed"), preferences = pressed).use { store ->
            settle(store)
            store.useGraphicsCard(false)
            assertTrue("a press decides it", store.state.value.graphicsCardDecided)
            assertFalse(store.chooseGraphicsCard(true, "after the press"))
            assertFalse(store.state.value.graphicsCardEnabled)
            eventually { pressed.load().graphicsCardDecided && !pressed.load().useGraphicsCard }
        }
        assertTrue("setting the switch downloads nothing: $attempted", attempted.isEmpty())
    }

    /** Nothing reads the hardware at launch: only "Give me the best" does, each time it is pressed. */
    @Test
    fun theHardwareIsReadOnlyWhenAsked() = runBlocking<Unit> {
        val readings = AtomicInteger()
        val lines = Collections.synchronizedList(mutableListOf<String>())
        store(log = DebugLog(true) { lines += it }, hardware = { readings.incrementAndGet(); desktopPc }).use { store ->
            settle(store)
            assertEquals(0, readings.get())
            assertTrue(lines.toString(), lines.none { it.contains("hardware read") })

            assertEquals(desktopPc, store.readHardware())
            assertEquals(desktopPc, store.readHardware())
            assertEquals(2, readings.get())
        }
        assertTrue(lines.toString(), lines.any {
            it.contains("hardware read: memory=34359 MB, cores=12, threads=24, graphics=NVIDIA GeForce RTX 4080 SUPER 17171 MB (card)")
        })
    }

    /**
     * A reading that fails is logged and reported as nothing found: only UniMERNet-T is recommended,
     * and PaddleOCR-VL is not offered for download.
     */
    @Test
    fun aFailedReadingRecommendsOnlyTheSmallestModel() = runBlocking<Unit> {
        val lines = Collections.synchronizedList(mutableListOf<String>())
        store(log = DebugLog(true) { lines += it }, hardware = { throw IllegalStateException("no bean") }).use { store ->
            settle(store)
            val report = store.readHardware()
            assertEquals(0L, report.memoryBytes)
            assertEquals(emptyList<GraphicsDevice>(), report.graphics)
            assertEquals(ModelRecommendation.Math(FormulaEngine.UniMerNetTiny), recommendModel(report, true))
            assertFalse(pictureReaderRunsOn(report))
        }
        assertTrue(lines.toString(), lines.any { it.contains("hardware reading failed") })
    }

    /**
     * Accepting a model that is not installed makes it the choice and fetches it. Recognition stays
     * on the installed model while the download runs, and moves once it installs; the choice is
     * remembered across a relaunch.
     */
    @Test
    fun acceptingTheBestModelDownloadsItAndHandsRecognitionOverOnceInstalled() = runBlocking<Unit> {
        val small = FormulaEngine.UniMerNetSmall
        val tiny = FormulaEngine.UniMerNetTiny
        val root = File(temporary.root, AiModelStore.DIRECTORY)
        val preferences = InMemoryAiModelPreferences()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val gated = ArtifactDownloader { artifact, destination, onBytes ->
            if (artifact in AiModelCatalog.formulaArtifacts(small)) gate.await()
            writing.download(artifact, destination, onBytes)
        }
        store(root, downloader = gated, preferences = preferences).use { store ->
            settle(store)
            store.download(tiny)
            installed(store, tiny)
            attempted.clear()

            store.installAndUse(small)
            eventually { store.state.value.formula(small) is AiModelInstallState.Downloading }
            assertEquals(tiny, store.state.value.formulaEngine)
            assertTrue(store.state.value.formulaReady)
            eventually { preferences.load().formulaEngine == small }

            gate.complete(Unit)
            assertEquals(small, installed(store, small).formulaEngine)
            assertEquals(AiModelCatalog.formulaArtifacts(small).map { it.fileName }.sorted(), attempted.sorted())
        }
        store(root, preferences = preferences).use { store ->
            assertEquals(small, settle(store).formulaEngine)
        }
    }

    /**
     * Regression: each choice launched its own preferences write, and two of them could take the
     * lock the other way round, saving the older choice for the next launch (a full local run of
     * [acceptingAnInstalledModelUsesItAtOnce] timed out on it, 2026-11-30). Choices are saved in
     * the order they were made even when what they dispatch runs newest first.
     */
    @Test
    fun choicesAreSavedInTheOrderTheyWereMade() = runBlocking<Unit> {
        val small = FormulaEngine.UniMerNetSmall
        val tiny = FormulaEngine.UniMerNetTiny
        val preferences = InMemoryAiModelPreferences()
        val dispatcher = ReversingDispatcher()
        store(downloader = writing, preferences = preferences, ioDispatcher = dispatcher).use { store ->
            settle(store)
            store.download(tiny)
            installed(store, tiny)
            store.download(small)
            installed(store, small)

            dispatcher.holding = true
            store.selectFormulaEngine(tiny)
            store.installAndUse(small)
            store.selectFormulaEngine(tiny)
            store.selectFormulaEngine(small)
            dispatcher.release()
            delay(SETTLE_GRACE_MS)

            assertEquals(small, store.state.value.formulaEngine)
            assertEquals(small, preferences.load().formulaEngine)
        }
    }

    /** Accepting a model already installed uses it at once, and downloads nothing. */
    @Test
    fun acceptingAnInstalledModelUsesItAtOnce() = runBlocking<Unit> {
        val small = FormulaEngine.UniMerNetSmall
        val tiny = FormulaEngine.UniMerNetTiny
        val preferences = InMemoryAiModelPreferences()
        store(downloader = writing, preferences = preferences).use { store ->
            settle(store)
            store.download(tiny)
            installed(store, tiny)
            store.download(small)
            installed(store, small)
            store.selectFormulaEngine(tiny)
            attempted.clear()

            store.installAndUse(small)
            assertEquals(small, store.state.value.formulaEngine)
            eventually { preferences.load().formulaEngine == small }
            delay(SETTLE_GRACE_MS)
            assertTrue("fetched $attempted", attempted.isEmpty())
        }
    }

    private companion object {
        const val SETTLE_TIMEOUT_MS = 30_000L
        const val SETTLE_GRACE_MS = 300L
    }
}
