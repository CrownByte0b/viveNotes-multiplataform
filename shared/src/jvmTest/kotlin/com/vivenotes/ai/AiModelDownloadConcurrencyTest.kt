package com.vivenotes.ai

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AiModelDownloadConcurrencyTest {
    @get:Rule val temporary = TemporaryFolder()

    /**
     * Each model downloads two of its files at a time, and models do not wait for each other: three
     * pressed together have six files in flight before any has finished. A package installs only
     * once all its files are in.
     */
    @Test
    fun modelsDownloadSideBySideEachTwoFilesAtATimeAndInstallOnlyAfterAllComplete() = runBlocking {
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val entered = AtomicInteger()
        // Keyed by staging folder: one per package download.
        val activeByPackage = ConcurrentHashMap<String, AtomicInteger>()
        val peakByPackage = ConcurrentHashMap<String, AtomicInteger>()
        val sixStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val downloader = ArtifactDownloader { artifact, destination, onBytes ->
            val staging = destination.parentFile.name
            val inPackage = activeByPackage.getOrPut(staging) { AtomicInteger() }.incrementAndGet()
            peakByPackage.getOrPut(staging) { AtomicInteger() }.accumulateAndGet(inPackage) { a, b -> maxOf(a, b) }
            peak.accumulateAndGet(active.incrementAndGet()) { a, b -> maxOf(a, b) }
            try {
                onBytes(1)
                if (entered.incrementAndGet() == 6) sixStarted.complete(Unit)
                release.await()
                RandomAccessFile(destination, "rw").use { it.setLength(artifact.bytes) }
                onBytes(artifact.bytes)
            } finally {
                active.decrementAndGet()
                activeByPackage.getValue(staging).decrementAndGet()
            }
        }
        val root = temporary.newFolder()
        AiModelStore(root, InMemoryAiModelPreferences(), Dispatchers.IO, BundledModelFiles.Classpath,
            com.vivenotes.diagnostics.DebugLog(), false, downloader).use { store ->
            withTimeout(10_000) { store.state.first { it.handwritingText != AiModelInstallState.Verifying } }
            store.download(FormulaEngine.UniMerNetSmall)
            store.download(FormulaEngine.UniMerNetTiny)
            store.download(FormulaEngine.FormulaNetS)
            withTimeout(5_000) { sixStarted.await() }
            assertEquals(6, peak.get())
            assertEquals(3, peakByPackage.size)
            assertTrue(peakByPackage.values.all { it.get() == 2 }, "files at once per package: $peakByPackage")
            assertTrue(store.installedUniMerNetFiles(FormulaEngine.UniMerNetSmall) == null)
            assertTrue(store.installedUniMerNetFiles(FormulaEngine.UniMerNetTiny) == null)
            assertTrue(store.installedFormulaFiles() == null)
            release.complete(Unit)
            withTimeout(10_000) {
                store.state.first {
                    it.uniMerNetSmall == AiModelInstallState.Installed &&
                        it.uniMerNet == AiModelInstallState.Installed &&
                        it.formulaLatex == AiModelInstallState.Installed
                }
            }
            assertEquals(6, peak.get())
            assertTrue(peakByPackage.values.all { it.get() == 2 }, "files at once per package: $peakByPackage")
            assertEquals(0, active.get())
            assertEquals(8, entered.get())
            assertTrue(root.listFiles().orEmpty().none { it.name.endsWith(".part") })
        }
    }
}
