package com.vivenotes.desktop.aot

import com.vivenotes.diagnostics.DebugLog
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.time.Instant
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What a launch of the installed Windows app does about its build's start-up cache. */
class AotCacheLaunchTest {
    @get:Rule val temp = TemporaryFolder()

    private val key = "abababababababababababababababab"
    private val started = mutableListOf<List<String>>()
    private val lines = mutableListOf<String>()
    private val log = DebugLog(enabled = true) { lines += it }
    private val folder: File by lazy { File(temp.root, "Local/ViveNotes/Cache/aot") }
    private val cache: File by lazy { File(folder, "$key.aot") }
    private val recorder: File by lazy { File(temp.root, "Vive Notes/vivenotes-aot.exe") }
    private val launchedAt = Instant.parse("2026-12-14T12:00:00Z")

    private fun launch(
        inUse: Boolean = false,
        recording: Boolean = false,
        cacheFile: File = cache,
        start: (List<String>) -> Unit = { started += it },
    ) = AotCacheLaunch(cacheFile, recorder, inUse, launchedAt, { recording }, start, log, lockWaitMillis = 200)

    private fun file(name: String, modified: Instant = launchedAt.minusSeconds(3600)) = File(folder, name).apply {
        parentFile.mkdirs()
        writeText(name)
        setLastModified(modified.toEpochMilli())
    }

    private fun names() = folder.list().orEmpty().filter { it != AotCacheLaunch.LOCK }.sorted()

    @Test
    fun aFirstLaunchStartsTheRecordingLauncherWithItsArgumentsAndEnds() {
        assertTrue(launch().prepare(listOf("--debug"), recordingAllowed = true))

        assertEquals(listOf(listOf(recorder.path, "--debug")), started)
        assertEquals(listOf("$key.try1"), names(), "The folder is made and the recording counted")
        assertTrue(lines.any { "recording launch 1 started" in it }, lines.toString())
    }

    @Test
    fun aMappedCacheIsUsedAndOnlyThenAreTheRecordingCountAndOtherBuildsCleared() {
        file("$key.aot")
        file("$key.try1")
        file("$key.try2")
        file("cdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcd.aot")
        file("cdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcd.try3")
        val launch = launch(inUse = true)

        assertFalse(launch.prepare(emptyList(), recordingAllowed = true))
        launch.tidy(cacheWorks = true)

        assertEquals(emptyList(), started)
        assertEquals(listOf("$key.aot"), names())
        assertTrue(lines.any { "start-up cache in use" in it }, lines.toString())
    }

    @Test
    fun theBackgroundTidyRunsOnlyWhenTheFolderHoldsMoreThanTheCache() {
        file("$key.aot")
        launch(inUse = true).tidyInBackground()
        val stale = file("$key.try1")
        launch(inUse = true).tidyInBackground()

        val deadline = System.nanoTime() + 5_000_000_000
        while (stale.exists() && System.nanoTime() < deadline) Thread.sleep(20)
        assertEquals(listOf("$key.aot"), names())
    }

    @Test
    fun noLaunchIsStartedWhileARecordingRunsAndNothingOfItIsTouched() {
        file("$key.try1")
        file("$key.aot.config")

        assertFalse(launch(recording = true).prepare(emptyList(), recordingAllowed = true))

        assertEquals(emptyList(), started)
        assertEquals(listOf("$key.aot.config", "$key.try1"), names())
    }

    @Test
    fun anEndedRecordingsLeftoversAndOtherBuildsGoBeforeTheNextRecording() {
        file("$key.try1")
        file("$key.aot.config")
        file("cdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcd.aot")

        assertTrue(launch().prepare(emptyList(), recordingAllowed = true))

        assertEquals(listOf("$key.try1", "$key.try2"), names())
    }

    @Test
    fun aCacheTheJvmRefusedIsRecordedAgainButNeverMoreThanThreeTimes() {
        file("$key.aot")
        file("$key.try1")

        assertTrue(launch().prepare(emptyList(), recordingAllowed = true))
        assertEquals(listOf("$key.try1", "$key.try2"), names(), "The refused cache went; the count stays")

        file("$key.aot")
        file("$key.try3")
        assertFalse(launch().prepare(emptyList(), recordingAllowed = true))

        assertEquals(1, started.size)
        assertTrue(lines.any { "after 3 recordings" in it }, lines.toString())
    }

    @Test
    fun aCacheWrittenAfterThisLaunchStartedIsLeftForTheNextLaunch() {
        file("$key.aot", modified = launchedAt.plusSeconds(2))

        assertFalse(launch().prepare(emptyList(), recordingAllowed = true))

        assertEquals(emptyList(), started)
        assertEquals(listOf("$key.aot"), names())
    }

    @Test
    fun withRecordingTurnedOffTheAppStartsWithoutACache() {
        assertFalse(launch().prepare(emptyList(), recordingAllowed = false))

        assertEquals(emptyList(), started)
        assertFalse(folder.exists())
    }

    @Test
    fun aRecordingLauncherThatCannotStartCountsAsATryAndTheAppCarriesOn() {
        val launch = launch(start = { throw IOException("missing launcher") })

        assertFalse(launch.prepare(emptyList(), recordingAllowed = true))

        assertEquals(listOf("$key.try1"), names())
        assertTrue(lines.any { "starting the recording launch failed" in it }, lines.toString())
    }

    @Test
    fun anotherLaunchHoldingTheFolderLeavesThisOneWithoutACache() {
        folder.mkdirs()
        val held = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        // A lock held by another thread of this JVM stands in for another process's.
        val holder = thread {
            FileChannel.open(File(folder, AotCacheLaunch.LOCK).toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use {
                it.lock().use { held.countDown(); release.await() }
            }
        }
        held.await()
        try {
            assertFalse(launch().prepare(emptyList(), recordingAllowed = true))
        } finally {
            release.countDown()
            holder.join()
        }
        assertEquals(emptyList(), started)
    }

    @Test
    fun onlyAnAbsoluteCacheNamedByAHexadecimalKeyIsHandled() {
        val relative = launch(cacheFile = File("\$LOCALAPPDATA/ViveNotes/Cache/aot/$key.aot"))
        val unnamed = launch(cacheFile = File(folder, "app.aot"))
        val unsuffixed = launch(cacheFile = File(folder, key))

        assertFalse(relative.valid)
        assertFalse(unnamed.valid)
        assertFalse(unsuffixed.valid)
        assertTrue(launch().valid)
        assertFalse(unnamed.prepare(emptyList(), recordingAllowed = true))
        assertEquals(emptyList(), started)
        assertFalse(folder.exists())
    }

    @Test
    fun launchesOutsideTheInstalledWindowsAppAreLeftAlone() {
        val properties = listOf("vivenotes.aot.cache", "vivenotes.aot.recorder", "vivenotes.aot.recording")
        val saved = properties.associateWith(System::getProperty)
        try {
            properties.forEach(System::clearProperty)
            assertFalse(handOverToAotRecording(emptyList(), log))

            // The recording launcher's own JVM records; it never starts another launch.
            System.setProperty("vivenotes.aot.recording", cache.path)
            System.setProperty("vivenotes.aot.cache", cache.path)
            System.setProperty("vivenotes.aot.recorder", recorder.path)
            assertFalse(handOverToAotRecording(emptyList(), log))
            assertFalse(folder.exists())
            assertTrue(lines.any { "recording the start-up cache $key.aot" in it }, lines.toString())
        } finally {
            saved.forEach { (name, value) -> if (value == null) System.clearProperty(name) else System.setProperty(name, value) }
        }
    }
}
