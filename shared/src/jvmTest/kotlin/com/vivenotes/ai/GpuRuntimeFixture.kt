package com.vivenotes.ai

import com.vivenotes.diagnostics.DebugLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

/**
 * The pinned WebGPU runtime, for the tests that need the real one. The wheel comes from the
 * development profile (`devdb/ai_models/webgpu-ep-v1`, where the formula smoke tests find their
 * models), or, with `VIVE_GPU_RUNTIME_DOWNLOAD=1`, from PyPI once per test JVM; either way it is
 * installed through the store's own download path, its digest checked and the wheel unpacked by
 * [ModelArchives]. Without either, the tests that ask for it skip.
 */
internal object GpuRuntimeFixture {
    val windows = System.getProperty("os.name").orEmpty().startsWith("Windows")

    private val wheel: ModelArtifact? =
        AiModelCatalog.gpuRuntimeArtifacts(windows, System.getProperty("os.arch").orEmpty()).singleOrNull()

    private val seeds = mutableMapOf<ModelArtifact, File?>()

    /** The verified [wheel]: the development profile's copy, else one download for the whole JVM. */
    private fun seed(wheel: ModelArtifact): File? = synchronized(seeds) {
        seeds.getOrPut(wheel) {
            System.getProperty("vivenotes.test.formulaModels")
                ?.let { File(it, "${AiModelStore.GPU_RUNTIME_SLOT}/${wheel.fileName}") }
                ?.takeIf { it.length() == wheel.bytes }
                ?: if (System.getenv("VIVE_GPU_RUNTIME_DOWNLOAD") == "1") download(wheel) else null
        }
    }

    private fun download(wheel: ModelArtifact): File = runBlocking {
        val directory = Files.createTempDirectory("vivenotes-gpu-runtime").toFile()
        Runtime.getRuntime().addShutdownHook(Thread { directory.deleteRecursively() })
        File(directory, wheel.fileName).also { file -> VerifiedArtifactDownloader().download(wheel, file) {} }
    }

    /**
     * The plugin library, installed under [root] by a store as the app installs it. Skips the
     * calling test where no runtime is built for this platform or none is at hand.
     */
    fun installedLibrary(root: File): File = install(root, wheel, windows, System.getProperty("os.arch").orEmpty())

    /**
     * The Windows plugin library, installed under [root] as the Windows app installs it, whatever
     * this system is: only unpacked, never loaded here.
     */
    fun installedWindowsLibrary(root: File): File = install(root, AiModelCatalog.GPU_RUNTIME_WINDOWS, windows = true, arch = "amd64")

    private fun install(root: File, wheel: ModelArtifact?, windows: Boolean, arch: String): File = runBlocking {
        assumeTrue("no WebGPU runtime is built for this platform", wheel != null)
        val seed = seed(wheel!!)
        assumeTrue("the WebGPU runtime is not installed in the development profile (VIVE_GPU_RUNTIME_DOWNLOAD=1 fetches it)",
            seed != null)
        AiModelStore(File(root, AiModelStore.DIRECTORY), InMemoryAiModelPreferences(), Dispatchers.IO, BundledModelFiles.Classpath,
            DebugLog(), autoDownload = false, downloader = copyingFrom(seed!!), windows = windows, arch = arch).use { store ->
            withTimeout(SETTLE_TIMEOUT_MS) { store.state.first { it.gpuRuntime !is AiModelInstallState.Verifying } }
            store.downloadGpuRuntime()
            val state = withTimeout(SETTLE_TIMEOUT_MS) {
                store.state.first { it.gpuRuntime == AiModelInstallState.Installed || it.gpuRuntime is AiModelInstallState.Failed }
            }
            assertEquals(AiModelInstallState.Installed, state.gpuRuntime)
            checkNotNull(store.installedGpuRuntime()).library
        }
    }

    /** "Downloads" the verified wheel: a copy, held to the pin as a download is. */
    private fun copyingFrom(seed: File) = ArtifactDownloader { artifact, destination, onBytes ->
        seed.copyTo(destination)
        val sha256 = MessageDigest.getInstance("SHA-256").digest(destination.readBytes()).hex()
        check(sha256 == artifact.sha256) { "the development profile's ${artifact.fileName} is not the pinned file" }
        onBytes(artifact.bytes)
    }

    private const val SETTLE_TIMEOUT_MS = 60_000L
}
