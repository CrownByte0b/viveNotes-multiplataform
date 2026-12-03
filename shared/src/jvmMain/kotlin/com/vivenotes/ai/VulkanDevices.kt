package com.vivenotes.ai

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.invoke.MethodHandle

/**
 * One device the Vulkan loader lists: its PCI vendor and device numbers, its Vulkan device type
 * ([DISCRETE], [INTEGRATED], …), its PCI slot where the driver gives one (`VK_EXT_pci_bus_info`),
 * and the driver's name for it.
 */
internal data class VulkanDevice(val vendorId: Int, val deviceId: Int, val type: Int, val pciSlot: String?, val name: String) {
    companion object {
        // VkPhysicalDeviceType
        const val OTHER = 0
        const val INTEGRATED = 1
        const val DISCRETE = 2
        const val VIRTUAL = 3
        const val CPU = 4
    }
}

/**
 * The devices the Vulkan loader lists to this process, in the loader's order: what Dawn's Vulkan
 * backend numbers its adapters from on Linux, since it asks the same `libvulkan.so.1`, with the same
 * drivers, the same implicit layers and the same environment. The loader lists a driver once for
 * every manifest it finds for it, so a card can be listed twice — Flatpak's runtime shows each
 * driver's manifest under two paths — and Dawn numbers both.
 *
 * Linux only, on x86-64 and arm64, whose 64-bit ABI the struct offsets here are written for. Loads
 * every driver, so it runs in the self-test's process, never the app's.
 */
internal object VulkanDevices {
    /** The loader's devices, or null where there is no loader or it lists nothing it can be asked about. */
    fun list(): List<VulkanDevice>? = runCatching { read() }.getOrNull()

    private fun read(): List<VulkanDevice> = Arena.ofConfined().use { arena ->
        // Kept loaded: Dawn loads it again right after, and some drivers do not like being unloaded.
        val loader = SymbolLookup.libraryLookup("libvulkan.so.1", Arena.global())
        val linker = Linker.nativeLinker()
        fun function(name: String, descriptor: FunctionDescriptor): MethodHandle? =
            loader.find(name).map { linker.downcallHandle(it, descriptor) }.orElse(null)
        val createInstance = checkNotNull(function("vkCreateInstance", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS)))
        val destroyInstance = checkNotNull(function("vkDestroyInstance", FunctionDescriptor.ofVoid(ADDRESS, ADDRESS)))
        val enumerateDevices = checkNotNull(function("vkEnumeratePhysicalDevices",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS)))
        val properties = checkNotNull(function("vkGetPhysicalDeviceProperties", FunctionDescriptor.ofVoid(ADDRESS, ADDRESS)))
        val extensions = checkNotNull(function("vkEnumerateDeviceExtensionProperties",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS)))
        // Vulkan 1.1's; a 1.0 loader lists the devices without their slots.
        val properties2 = function("vkGetPhysicalDeviceProperties2", FunctionDescriptor.ofVoid(ADDRESS, ADDRESS))

        val application = arena.allocate(APPLICATION_INFO_SIZE, 8)
        application.set(JAVA_INT, APPLICATION_INFO_API_VERSION, API_VERSION_1_1)
        val createInfo = arena.allocate(INSTANCE_CREATE_INFO_SIZE, 8)
        createInfo.set(JAVA_INT, 0, STRUCTURE_TYPE_INSTANCE_CREATE_INFO)
        createInfo.set(ADDRESS, INSTANCE_CREATE_INFO_APPLICATION, application)
        val instanceOut = arena.allocate(ADDRESS)
        val created = createInstance.invoke(createInfo, MemorySegment.NULL, instanceOut) as Int
        check(created == SUCCESS) { "vkCreateInstance answered $created" }
        val instance = instanceOut.get(ADDRESS, 0)
        try {
            val count = arena.allocate(JAVA_INT)
            check(enumerateDevices.invoke(instance, count, MemorySegment.NULL) as Int == SUCCESS)
            val handles = arena.allocate(ADDRESS, count.get(JAVA_INT, 0).coerceAtLeast(1).toLong())
            // INCOMPLETE if a device went in between: the ones it wrote are still listed in order.
            val listed = enumerateDevices.invoke(instance, count, handles) as Int
            check(listed == SUCCESS || listed == INCOMPLETE) { "vkEnumeratePhysicalDevices answered $listed" }
            (0 until count.get(JAVA_INT, 0)).map { index ->
                val device = handles.getAtIndex(ADDRESS, index.toLong())
                val base = arena.allocate(PROPERTIES_SIZE, 8)
                properties.invoke(device, base)
                val slot = if (properties2 != null && base.get(JAVA_INT, PROPERTIES_API_VERSION).atLeast11() &&
                    hasExtension(arena, extensions, device, PCI_BUS_INFO_EXTENSION)) {
                    pciSlot(arena, properties2, device)
                } else {
                    null
                }
                VulkanDevice(
                    vendorId = base.get(JAVA_INT, PROPERTIES_VENDOR_ID),
                    deviceId = base.get(JAVA_INT, PROPERTIES_DEVICE_ID),
                    type = base.get(JAVA_INT, PROPERTIES_DEVICE_TYPE),
                    pciSlot = slot,
                    name = base.asSlice(PROPERTIES_DEVICE_NAME, DEVICE_NAME_SIZE).getString(0),
                )
            }
        } finally {
            destroyInstance.invoke(instance, MemorySegment.NULL)
        }
    }

    private fun hasExtension(arena: Arena, extensions: MethodHandle, device: MemorySegment, name: String): Boolean {
        val count = arena.allocate(JAVA_INT)
        if (extensions.invoke(device, MemorySegment.NULL, count, MemorySegment.NULL) as Int != SUCCESS) return false
        val listed = arena.allocate(EXTENSION_PROPERTIES_SIZE * count.get(JAVA_INT, 0).coerceAtLeast(1), 4)
        val result = extensions.invoke(device, MemorySegment.NULL, count, listed) as Int
        if (result != SUCCESS && result != INCOMPLETE) return false
        return (0 until count.get(JAVA_INT, 0)).any { listed.asSlice(EXTENSION_PROPERTIES_SIZE * it, 256).getString(0) == name }
    }

    /** `domain:bus:device.function`, as ONNX Runtime and sysfs write a PCI slot. */
    private fun pciSlot(arena: Arena, properties2: MethodHandle, device: MemorySegment): String {
        val pci = arena.allocate(PCI_BUS_INFO_SIZE, 8)
        pci.set(JAVA_INT, 0, STRUCTURE_TYPE_PCI_BUS_INFO)
        val properties = arena.allocate(PROPERTIES_2_SIZE, 8)
        properties.set(JAVA_INT, 0, STRUCTURE_TYPE_PROPERTIES_2)
        properties.set(ADDRESS, 8, pci)
        properties2.invoke(device, properties)
        return "%04x:%02x:%02x.%x".format(pci.get(JAVA_INT, 16), pci.get(JAVA_INT, 20), pci.get(JAVA_INT, 24), pci.get(JAVA_INT, 28))
    }

    /** Whether a `VK_MAKE_API_VERSION` is 1.1 or later. */
    private fun Int.atLeast11(): Boolean {
        val major = (this ushr 22) and 0x7f
        val minor = (this ushr 12) and 0x3ff
        return major > 1 || (major == 1 && minor >= 1)
    }

    private const val SUCCESS = 0
    private const val INCOMPLETE = 5
    private const val API_VERSION_1_1 = (1 shl 22) or (1 shl 12)
    private const val PCI_BUS_INFO_EXTENSION = "VK_EXT_pci_bus_info"

    private const val STRUCTURE_TYPE_INSTANCE_CREATE_INFO = 1
    private const val STRUCTURE_TYPE_PROPERTIES_2 = 1000059001
    private const val STRUCTURE_TYPE_PCI_BUS_INFO = 1000212000

    // Struct sizes and offsets, as the 64-bit ABI lays them out.
    private const val APPLICATION_INFO_SIZE = 48L
    private const val APPLICATION_INFO_API_VERSION = 44L
    private const val INSTANCE_CREATE_INFO_SIZE = 64L
    private const val INSTANCE_CREATE_INFO_APPLICATION = 24L
    private const val PROPERTIES_SIZE = 824L
    private const val PROPERTIES_API_VERSION = 0L
    private const val PROPERTIES_VENDOR_ID = 8L
    private const val PROPERTIES_DEVICE_ID = 12L
    private const val PROPERTIES_DEVICE_TYPE = 16L
    private const val PROPERTIES_DEVICE_NAME = 20L
    private const val DEVICE_NAME_SIZE = 256L
    private const val PROPERTIES_2_SIZE = 16L + PROPERTIES_SIZE
    private const val PCI_BUS_INFO_SIZE = 32L
    private const val EXTENSION_PROPERTIES_SIZE = 260L
}
