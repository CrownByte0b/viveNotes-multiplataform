package com.vivenotes.desktop.aot

import com.vivenotes.diagnostics.DebugLog
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Instant
import kotlin.concurrent.thread

/**
 * The JVM's ahead-of-time cache for the installed Windows app: what the Linux launchers'
 * `packaging/flatpak/aot-cache.sh` decides before Java starts. jpackage's launcher cannot decide
 * anything, so the app does it here, first thing in `main`.
 *
 * The installation has two launchers with the same jars and options (desktopApp/build.gradle.kts,
 * `PrepareWindowsAotCache`). `Vive Notes.exe` maps the build's cache with `-XX:AOTCache`;
 * `vivenotes-aot.exe` records it with `-XX:AOTCacheOutput`, and its JVM writes the cache in the few
 * seconds after that session's window has closed. Both name the same file,
 * `%LOCALAPPDATA%\ViveNotes\Cache\aot\KEY.aot`, where KEY hashes the build, so a cache never meets
 * another build's classes. A launch of `Vive Notes.exe` without its build's cache starts
 * `vivenotes-aot.exe` in its place and ends: the user's first session records what later launches map.
 *
 * Next to the cache the folder holds `KEY.try1` to `3`, the recordings started for KEY before it had
 * a cache (never more than three), and `.lock`, held while a launch decides. The JVM writes
 * `KEY.aot.config` during a recording and removes it once `KEY.aot` is complete.
 * `VIVENOTES_AOT_CACHE=0` stops recordings; a cache that exists is still mapped.
 */
internal class AotCacheLaunch(
    /** `KEY.aot`, which the JVM of this launch was told to map. */
    private val cache: File,
    /** The launcher that records the cache. */
    private val recorder: File,
    /** Whether the JVM mapped [cache] at start. */
    private val cacheInUse: Boolean,
    /** When this process started: a cache written since then was not there for its JVM to map. */
    private val startedAt: Instant,
    /** Whether a recording launch of this installation still runs, its JVM perhaps writing the cache. */
    private val recording: () -> Boolean,
    /** Starts the recording launch with the app's own arguments. */
    private val start: (List<String>) -> Unit,
    private val log: DebugLog,
    private val lockWaitMillis: Long = 3_000,
) {
    private val directory: File = cache.absoluteFile.parentFile
    private val key: String = cache.name.removeSuffix(SUFFIX)

    /** Whether [cache] names a build's cache at all; anything else is left alone. */
    val valid: Boolean = cache.isAbsolute && cache.name.endsWith(SUFFIX) && key.isNotEmpty() &&
        key.all { it in '0'..'9' || it in 'a'..'f' }

    /**
     * Prepares the cache for this launch. True when a recording launch now runs in this launch's
     * place, which must end at once; false when this launch carries on.
     */
    fun prepare(arguments: List<String>, recordingAllowed: Boolean): Boolean {
        if (!valid) return false
        if (cacheInUse) {
            log.event("aot") { "start-up cache in use" }
            return false
        }
        if (!recordingAllowed) {
            log.event("aot") { "no start-up cache; recording is turned off" }
            return false
        }
        if (!directory.isDirectory && !directory.mkdirs()) return false
        return locked {
            when {
                recording() -> {
                    log.event("aot") { "no start-up cache yet: it is being recorded" }
                    false
                }
                else -> {
                    tidy(cacheWorks = false)
                    recordUnlessCached(arguments)
                }
            }
        } ?: false
    }

    /**
     * Once the cache works: removes what other builds left and this build's recording count, in the
     * background, when there is any.
     */
    fun tidyInBackground() {
        if (!valid || !cacheInUse) return
        val leftovers = directory.listFiles()?.any { it.name != cache.name && it.name != LOCK } ?: false
        if (leftovers) {
            thread(name = "aot-cache-tidy", isDaemon = true, priority = Thread.MIN_PRIORITY) {
                locked { if (!recording()) tidy(cacheWorks = true) }
            }
        }
    }

    /**
     * Under the folder's lock, with no recording running: removes every other build's files and
     * whatever an ended recording of this build left. This build's recording count goes only once its
     * JVM has mapped the cache ([cacheWorks]): a cache the JVM refuses each time must not be recorded
     * again without end. A file another process still has open stays; the next tidy tries again.
     */
    fun tidy(cacheWorks: Boolean) {
        directory.listFiles()?.forEach { entry ->
            val name = entry.name
            val remove = when {
                name == LOCK || name == cache.name -> false
                !name.startsWith("$key.") -> true
                name.startsWith("$key.try") && name.removePrefix("$key.try") in TRIES -> cacheWorks
                else -> !cacheWorks
            }
            if (remove && entry.isFile) entry.delete()
        }
    }

    private fun recordUnlessCached(arguments: List<String>): Boolean {
        if (cache.exists()) {
            if (cache.lastModified() >= startedAt.toEpochMilli()) {
                log.event("aot") { "start-up cache written since this launch started" }
                return false
            }
            // The JVM refused it: damaged, or recorded under other options. Record it again.
            if (!cache.delete()) {
                log.event("aot") { "start-up cache refused and still open elsewhere" }
                return false
            }
            log.event("aot") { "start-up cache refused; recording it again" }
        }
        val attempt = TRIES.firstOrNull { !File(directory, "$key.try$it").exists() }
        if (attempt == null) {
            log.event("aot") { "no start-up cache after ${TRIES.size} recordings" }
            return false
        }
        // Counted before it starts: a recording launch that cannot start or never ends is a try too.
        try {
            File(directory, "$key.try$attempt").createNewFile()
            start(listOf(recorder.path) + arguments)
        } catch (error: IOException) {
            log.failure("aot", "starting the recording launch", error)
            return false
        }
        log.event("aot") { "no start-up cache: recording launch $attempt started" }
        return true
    }

    /** Runs [block] holding the folder's lock; null when another launch keeps it past the wait. */
    private fun <T> locked(block: () -> T): T? = try {
        FileChannel.open(File(directory, LOCK).toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            val deadline = System.nanoTime() + lockWaitMillis * 1_000_000
            var lock: FileLock? = tryLock(channel)
            while (lock == null && System.nanoTime() < deadline) {
                Thread.sleep(LOCK_POLL_MILLIS)
                lock = tryLock(channel)
            }
            lock?.use { block() }
        }
    } catch (error: IOException) {
        log.failure("aot", "locking the start-up cache folder", error)
        null
    }

    private fun tryLock(channel: FileChannel): FileLock? = try {
        channel.tryLock()
    } catch (_: OverlappingFileLockException) {
        // This JVM holds it already, in another thread: the background tidy.
        null
    }

    companion object {
        const val SUFFIX = ".aot"
        const val CONFIG = ".config"
        const val LOCK = ".lock"
        val TRIES = listOf("1", "2", "3")
        private const val LOCK_POLL_MILLIS = 50L

        /**
         * The launch the installed Windows app's options describe: `vivenotes.aot.cache` and
         * `vivenotes.aot.recorder` from `Vive Notes.exe`'s, null for any other launch.
         */
        fun current(log: DebugLog): AotCacheLaunch? {
            System.getProperty("vivenotes.aot.recording")?.let { recording ->
                log.event("aot") { "recording the start-up cache ${File(recording).name}" }
                return null
            }
            val cache = System.getProperty("vivenotes.aot.cache")?.takeIf(String::isNotBlank) ?: return null
            val recorder = System.getProperty("vivenotes.aot.recorder")?.takeIf(String::isNotBlank) ?: return null
            val self = ProcessHandle.current()
            val recorderPath = runCatching { Path.of(recorder).toAbsolutePath().normalize() }.getOrNull() ?: return null
            return AotCacheLaunch(
                cache = File(cache),
                recorder = recorderPath.toFile(),
                // The JVM reports "sharing" only with a cache mapped; the runtime has no default CDS archive,
                // and a named cache that fails to map turns sharing off.
                cacheInUse = System.getProperty("java.vm.info").orEmpty().contains("sharing"),
                startedAt = self.info().startInstant().orElse(Instant.now()),
                recording = { isRunning(recorderPath) },
                start = { command -> ProcessBuilder(command).inheritIO().start() },
                log = log,
            )
        }

        /** Whether any process of this user runs [launcher]: its jpackage stub or the JVM it hosts. */
        private fun isRunning(launcher: Path): Boolean = ProcessHandle.allProcesses().anyMatch { process ->
            process.info().command().map { command ->
                runCatching { Path.of(command).toAbsolutePath().normalize() == launcher }.getOrDefault(false)
            }.orElse(false)
        }
    }
}

/**
 * Prepares the start-up cache of the installed Windows app (see [AotCacheLaunch]). True when a
 * recording launch now runs in this launch's place and `main` must return at once.
 */
internal fun handOverToAotRecording(
    arguments: List<String>,
    log: DebugLog,
    environment: (String) -> String? = System::getenv,
): Boolean {
    val launch = AotCacheLaunch.current(log) ?: return false
    if (launch.prepare(arguments, recordingAllowed = environment("VIVENOTES_AOT_CACHE") != "0")) return true
    launch.tidyInBackground()
    return false
}
