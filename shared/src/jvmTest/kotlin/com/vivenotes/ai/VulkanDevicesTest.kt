package com.vivenotes.ai

import com.vivenotes.platform.ChildJvm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    /** Ubuntu 26.04, a CI runner's system, names the manifest without the architecture Fedora gives it. */
    @Test
    fun lavapipesManifestIsFoundUnderEachDistributionsName() {
        assertTrue(Lavapipe.isManifest("lvp_icd.json"))
        assertTrue(Lavapipe.isManifest("lvp_icd.x86_64.json"))
        assertTrue(Lavapipe.isManifest("lvp_icd.i686.json"))
        assertFalse(Lavapipe.isManifest("radeon_icd.json"))
        assertFalse(Lavapipe.isManifest("lvp_icd.json.dpkg-old"))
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

    /**
     * Its manifests: Fedora's one per architecture (the loader skips the one this process cannot
     * load), Ubuntu 26.04's one for all.
     */
    val manifests: List<File> =
        if (!System.getProperty("os.name").startsWith("Linux")) emptyList() else driverFolders.flatMap { folder ->
            File(folder).listFiles { file -> isManifest(file.name) }.orEmpty().sorted()
        }

    /** Whether a driver manifest named [name] is lavapipe's, as each distribution names it. */
    fun isManifest(name: String): Boolean = name.startsWith("lvp_icd.") && name.endsWith(".json")

    /** Has the process [builder] starts — and the processes it starts — find lavapipe and no other driver. */
    fun only(builder: ProcessBuilder) {
        builder.environment()["VK_DRIVER_FILES"] = manifests.joinToString(File.pathSeparator)
    }
}
