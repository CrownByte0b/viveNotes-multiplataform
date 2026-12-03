package com.vivenotes.ai

import com.vivenotes.platform.ChildJvm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * [VulkanDevices] against this computer's own Vulkan loader, in a process whose loader reads Mesa's
 * lavapipe and nothing else, as on a CI runner: the one device is read whole — the struct offsets
 * hold — and it is the processor, so it is no card to test. Skips where lavapipe is not installed.
 */
class VulkanDevicesTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun lavapipeIsReadAsTheProcessorItIsAndIsNoCardToTest() {
        assumeTrue("lavapipe's manifest is not installed here", Lavapipe.manifests.isNotEmpty())
        val output = temporary.newFile("probe.log")
        val builder = ProcessBuilder(ChildJvm.command(VulkanDevicesProbe::class.java, "256m")).redirectErrorStream(true).redirectOutput(output)
        Lavapipe.only(builder)
        val process = builder.start()
        try {
            assertTrue("the probe timed out", process.waitFor(60, TimeUnit.SECONDS))
            val text = output.readText()
            assertEquals(text.takeLast(4000), 0, process.exitValue())
            val devices = text.lines().filter { it.startsWith("probe device ") }.map { line ->
                val (vendor, device, type, slot, name) = line.removePrefix("probe device ").split(" ", limit = 5)
                VulkanDevice(vendor.toInt(), device.toInt(), type.toInt(), slot.takeIf { it != "-" }, name)
            }
            println(devices.joinToString("\n"))
            val lavapipe = devices.singleOrNull()
            assertTrue(text.takeLast(4000), lavapipe != null)
            assertTrue(lavapipe.toString(), lavapipe!!.name.startsWith("llvmpipe"))
            assertEquals(lavapipe.toString(), VulkanDevice.CPU, lavapipe.type)
            assertEquals(lavapipe.toString(), MESA_VENDOR, lavapipe.vendorId)
            assertEquals(emptyMap<Int, GpuCandidate>(), vulkanCandidates(devices))
        } finally {
            process.destroyForcibly().waitFor()
        }
    }

    private companion object {
        /** `VK_VENDOR_ID_MESA`: Mesa's own drivers that are no PCI device have it. */
        const val MESA_VENDOR = 0x10005
    }
}

/** Prints what [VulkanDevices] reads from this process's loader. */
object VulkanDevicesProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        val devices = VulkanDevices.list()
        if (devices == null) println("probe no loader")
        devices.orEmpty().forEach { device ->
            println("probe device ${device.vendorId} ${device.deviceId} ${device.type} ${device.pciSlot ?: "-"} ${device.name}")
        }
        System.out.flush()
        // As the self-test: skip the drivers' teardown.
        Runtime.getRuntime().halt(0)
    }
}

/**
 * Mesa's lavapipe, the Vulkan driver that runs on the processor, which a CI runner without a
 * graphics card has: its manifests where this system keeps them, and a child process whose
 * loader reads it alone, whatever cards the computer has.
 */
internal object Lavapipe {
    /** Where the Vulkan loader looks for drivers' manifests on Linux, the way distributions install them. */
    val driverFolders = listOf("/usr/share/vulkan/icd.d", "/etc/vulkan/icd.d", "/usr/local/share/vulkan/icd.d")

    /** One per architecture the system has it for; the loader skips the one this process cannot load. */
    val manifests: List<File> =
        if (!System.getProperty("os.name").startsWith("Linux")) emptyList() else driverFolders.flatMap { folder ->
            File(folder).listFiles { file -> file.name.startsWith("lvp_icd") && file.extension == "json" }.orEmpty().sorted()
        }

    /** Has the process [builder] starts — and the processes it starts — find lavapipe and no other driver. */
    fun only(builder: ProcessBuilder) {
        builder.environment()["VK_DRIVER_FILES"] = manifests.joinToString(File.pathSeparator)
    }
}
