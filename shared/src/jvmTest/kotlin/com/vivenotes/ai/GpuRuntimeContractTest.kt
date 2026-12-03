package com.vivenotes.ai

import ai.onnxruntime.OrtEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The pinned WebGPU runtime against the ONNX Runtime the app ships: installed as the app installs
 * it ([GpuRuntimeFixture]), the library registers and lists a device for each graphics card the
 * computer has — none on a CI runner without one. An ONNX Runtime upgrade the plugin does not
 * accept fails here. Skips where the development profile has not
 * downloaded it, unless `VIVE_GPU_RUNTIME_DOWNLOAD=1` has it fetched from PyPI.
 *
 * A child JVM does the registering, so a graphics driver that crashes or hangs fails this test
 * rather than the test JVM, and the plugin never stays loaded beside other tests' sessions.
 */
class GpuRuntimeContractTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun thePinnedPluginRegistersIntoTheShippedRuntimeAndListsEveryGraphicsCardHere() {
        val library = GpuRuntimeFixture.installedLibrary(temporary.root)
        val output = File(temporary.root, "registration.log")
        val process = ProcessBuilder(
            File(System.getProperty("java.home"), if (GpuRuntimeFixture.windows) "bin/java.exe" else "bin/java").absolutePath,
            "--enable-native-access=ALL-UNNAMED", "-Djava.awt.headless=true",
            "-cp", System.getProperty("java.class.path"), GpuRuntimeRegistration::class.java.name, library.absolutePath,
        ).redirectErrorStream(true).redirectOutput(output).start()
        try {
            assertTrue("the registration process timed out", process.waitFor(60, TimeUnit.SECONDS))
            val text = output.readText()
            val listed = text.lines().filter { it.startsWith("device ") }
            println(listed.joinToString("\n"))
            assertEquals(text.takeLast(6000), 0, process.exitValue())
            assertTrue(text.takeLast(6000), "unregistered" in text.lines())
            assertTrue(text.takeLast(6000), listed.all { it.startsWith("device GPU ") })
            val cards = readHardwareReport().graphics.filterNot { it.virtual }
            assertTrue("the plugin lists ${listed.size} devices for ${cards.map { it.name }}:\n${text.takeLast(6000)}",
                listed.size >= cards.size)
        } finally {
            process.destroyForcibly().waitFor()
        }
    }

    /**
     * The real Windows wheel, unpacked as the Windows app unpacks it: the plugin, its shader
     * compiler and the licenses stay, and nothing of the Agility SDK preview it carries does.
     */
    @Test
    fun theWindowsRuntimeInstallsWithoutTheAgilitySdkPreview() {
        val library = GpuRuntimeFixture.installedWindowsLibrary(temporary.root)
        val plugin = library.parentFile
        val slot = File(temporary.root, "${AiModelStore.DIRECTORY}/${AiModelStore.GPU_RUNTIME_SLOT}")
        assertEquals(File(slot, "runtime/onnxruntime_ep_webgpu/onnxruntime_providers_webgpu.dll"), library)
        assertEquals(14_026_040L, library.length())
        assertEquals(17_986_360L, File(plugin, "dxcompiler.dll").length())
        assertTrue(File(slot, "runtime/onnxruntime_ep_webgpu-0.6.0.dist-info/licenses/LICENSE").isFile)
        assertTrue(File(slot, "runtime/onnxruntime_ep_webgpu-0.6.0.dist-info/licenses/ThirdPartyNotices.txt").isFile)
        assertFalse(File(slot, AiModelStore.GPU_RUNTIME_AGILITY_SDK).exists())
        val left = slot.walk().filter { it.name.contains("d3d12", ignoreCase = true) }.toList()
        assertTrue("left behind: $left", left.isEmpty())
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
