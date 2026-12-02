package com.vivenotes.ai

import ai.onnxruntime.OrtEnvironment
import com.vivenotes.diagnostics.DebugLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * The pinned WebGPU runtime against the ONNX Runtime the app ships. The wheel the development
 * profile downloaded (`devdb/ai_models/webgpu-ep-v1`, where the formula smoke tests find their
 * models) goes through the store's own install, its digest checked and the wheel unpacked by
 * [ModelArchives]; the library then registers and lists the graphics cards. An ONNX Runtime upgrade
 * the plugin does not accept fails here. Skips where the development profile has not downloaded it,
 * unless `VIVE_GPU_RUNTIME_DOWNLOAD=1` has the store fetch it from PyPI as the app does.
 *
 * A child JVM does the registering, so a graphics driver that crashes or hangs fails this test
 * rather than the test JVM, and the plugin never stays loaded beside other tests' sessions.
 */
class GpuRuntimeContractTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun thePinnedPluginRegistersIntoTheShippedRuntimeAndListsAGraphicsCard() = runBlocking<Unit> {
        val windows = System.getProperty("os.name").orEmpty().startsWith("Windows")
        val wheel = AiModelCatalog.gpuRuntimeArtifacts(windows, System.getProperty("os.arch").orEmpty()).singleOrNull()
        assumeTrue("no WebGPU runtime is built for this platform", wheel != null)
        val seed = System.getProperty("vivenotes.test.formulaModels")
            ?.let { File(it, "${AiModelStore.GPU_RUNTIME_SLOT}/${wheel!!.fileName}") }
            ?.takeIf { it.length() == wheel!!.bytes }
        val download = System.getenv("VIVE_GPU_RUNTIME_DOWNLOAD") == "1"
        assumeTrue("the WebGPU runtime is not installed in the development profile (VIVE_GPU_RUNTIME_DOWNLOAD=1 fetches it)",
            seed != null || download)

        val downloader = seed?.let(::copyingFrom) ?: VerifiedArtifactDownloader()
        val library = AiModelStore(temporary.newFolder(AiModelStore.DIRECTORY), InMemoryAiModelPreferences(),
            Dispatchers.IO, BundledModelFiles.Classpath, DebugLog(), autoDownload = false, downloader = downloader).use { store ->
            withTimeout(SETTLE_TIMEOUT_MS) { store.state.first { it.gpuRuntime !is AiModelInstallState.Verifying } }
            store.downloadGpuRuntime()
            val state = withTimeout(SETTLE_TIMEOUT_MS) {
                store.state.first { it.gpuRuntime == AiModelInstallState.Installed || it.gpuRuntime is AiModelInstallState.Failed }
            }
            assertEquals(AiModelInstallState.Installed, state.gpuRuntime)
            checkNotNull(store.installedGpuRuntime()).library
        }

        val output = File(temporary.root, "registration.log")
        val process = ProcessBuilder(
            File(System.getProperty("java.home"), if (windows) "bin/java.exe" else "bin/java").absolutePath,
            "--enable-native-access=ALL-UNNAMED", "-Djava.awt.headless=true",
            "-cp", System.getProperty("java.class.path"), GpuRuntimeRegistration::class.java.name, library.absolutePath,
        ).redirectErrorStream(true).redirectOutput(output).start()
        try {
            assertTrue("the registration process timed out", process.waitFor(60, TimeUnit.SECONDS))
            val text = output.readText()
            println(text.lines().filter { it.startsWith("device ") }.joinToString("\n"))
            assertEquals(text.takeLast(6000), 0, process.exitValue())
            assertTrue(text.takeLast(6000), text.lines().any { it.startsWith("device GPU ") })
            assertTrue(text.takeLast(6000), "unregistered" in text.lines())
        } finally {
            process.destroyForcibly().waitFor()
        }
    }

    /** "Downloads" the development profile's wheel: a copy, held to the pin as a download is. */
    private fun copyingFrom(seed: File) = ArtifactDownloader { artifact, destination, onBytes ->
        seed.copyTo(destination)
        val sha256 = MessageDigest.getInstance("SHA-256").digest(destination.readBytes()).hex()
        check(sha256 == artifact.sha256) { "the development profile's ${artifact.fileName} is not the pinned file" }
        onBytes(artifact.bytes)
    }

    private companion object {
        const val SETTLE_TIMEOUT_MS = 60_000L
    }
}

/** Registers the plugin at `args[0]` into a fresh ONNX environment, prints the devices it brings, and lets it go. */
object GpuRuntimeRegistration {
    @JvmStatic
    fun main(args: Array<String>) {
        val environment = OrtEnvironment.getEnvironment()
        environment.registerExecutionProviderLibrary(AiModelCatalog.GPU_RUNTIME_PROVIDER, args[0])
        environment.epDevices.filter { it.epName == AiModelCatalog.GPU_RUNTIME_PROVIDER }.forEach { provider ->
            val device = provider.device
            println("device ${device.type} ${device.vendor} ${device.metadata}")
        }
        environment.unregisterExecutionProviderLibrary(AiModelCatalog.GPU_RUNTIME_PROVIDER)
        println("unregistered")
    }
}
