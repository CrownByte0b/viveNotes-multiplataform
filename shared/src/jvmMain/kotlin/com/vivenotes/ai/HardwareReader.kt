package com.vivenotes.ai

import java.io.File
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Where a hardware reading comes from: this computer, or fixture files and canned output in tests. */
internal class HardwareSources(
    val windows: Boolean = System.getProperty("os.name").orEmpty().startsWith("Windows"),
    /** The root `/proc`, `/sys` and `/usr/share` are read under on Linux. */
    val root: File = File("/"),
    val memoryBytes: () -> Long = ::physicalMemory,
    val threads: () -> Int = { Runtime.getRuntime().availableProcessors() },
    /** Runs a command and returns what it printed, or null when it could not run or failed. */
    val run: (List<String>) -> String? = ::runCommand,
)

/**
 * Reads this computer for "Give me the best": memory from the operating system, the processor,
 * and every graphics device with the memory it has of its own.
 *
 * On Linux the graphics devices are the kernel's DRM cards. AMD's driver says how much memory each
 * has; NVIDIA's does not, so `nvidia-smi` is asked, and without it a GeForce's memory is unknown.
 * Names come from `nvidia-smi`, else the system's PCI ID list. On Windows the display adapters'
 * registry keys give the name and memory both, and the processor's key its name.
 */
internal fun readHardwareReport(sources: HardwareSources = HardwareSources()): HardwareReport {
    val threads = sources.threads()
    return if (sources.windows) {
        HardwareReport(sources.memoryBytes(), ProcessorInfo(windowsProcessorName(sources), cores = null, threads),
            windowsGraphics(sources))
    } else {
        HardwareReport(sources.memoryBytes(), linuxProcessor(sources.root, threads), linuxGraphics(sources))
    }
}

private fun linuxProcessor(root: File, threads: Int): ProcessorInfo {
    val name = read(File(root, "proc/cpuinfo"))?.lineSequence()
        ?.firstOrNull { it.substringBefore(':').trim() == "model name" }
        ?.substringAfter(':')?.trim()?.takeIf { it.isNotEmpty() }
    // A core is a set of sibling threads: as many cores as there are distinct sets.
    val cores = File(root, "sys/devices/system/cpu").listFiles { file -> CPU_DIRECTORY.matches(file.name) }.orEmpty()
        .mapNotNull { cpu ->
            (read(File(cpu, "topology/core_cpus_list")) ?: read(File(cpu, "topology/thread_siblings_list")))?.trim()
        }
        .toSet().size.takeIf { it > 0 }
    return ProcessorInfo(name, cores, threads)
}

private fun linuxGraphics(sources: HardwareSources): List<GraphicsDevice> {
    val root = sources.root
    val cards = File(root, "sys/class/drm").listFiles { file -> DRM_CARD.matches(file.name) }.orEmpty()
        .sortedBy { it.name.removePrefix("card").toInt() }
    if (cards.isEmpty()) return emptyList()
    val nvidia by lazy { nvidiaSmi(sources) }
    val pciIds by lazy { PciIds.load(root) }
    return cards.map { card ->
        val device = File(card, "device")
        val vendor = read(File(device, "vendor"))?.hexOrNull()
        val product = read(File(device, "device"))?.hexOrNull()
        val driver = runCatching { Files.readSymbolicLink(File(device, "driver").toPath()).fileName.toString() }.getOrNull()
        val slot = read(File(device, "uevent"))?.lineSequence()
            ?.firstOrNull { it.startsWith("PCI_SLOT_NAME=") }?.substringAfter('=')?.let(::pciSlot)
        val smi = if (vendor == NVIDIA && slot != null) nvidia[slot] else null
        val name = smi?.first
            ?: slot?.let { read(File(root, "proc/driver/nvidia/gpus/$it/information")) }?.lineSequence()
                ?.firstOrNull { it.startsWith("Model:") }?.substringAfter(':')?.trim()
            ?: if (vendor != null && product != null) pciIds.name(vendor, product) else null
        GraphicsDevice(
            name = name ?: driver ?: card.name,
            memoryBytes = smi?.second ?: read(File(device, "mem_info_vram_total"))?.trim()?.toLongOrNull(),
            virtual = driver in VIRTUAL_DRIVERS,
        )
    }
}

/** `nvidia-smi`'s cards by PCI slot: each one's name and memory in bytes. Empty without it. */
private fun nvidiaSmi(sources: HardwareSources): Map<String, Pair<String, Long?>> =
    sources.run(listOf("nvidia-smi", "--query-gpu=pci.bus_id,name,memory.total", "--format=csv,noheader,nounits"))
        ?.lineSequence().orEmpty()
        .mapNotNull { line ->
            val fields = line.split(',').map(String::trim)
            if (fields.size < 3) return@mapNotNull null
            val slot = pciSlot(fields[0]) ?: return@mapNotNull null
            slot to (fields[1] to fields[2].toLongOrNull()?.let { it * 1024 * 1024 })
        }
        .toMap()

/** A PCI address as `0000:01:00.0`, whether written with nvidia-smi's eight-digit domain or sysfs's four. */
private fun pciSlot(address: String): String? {
    val domain = address.substringBefore(':', "").toIntOrNull(16) ?: return null
    return "%04x:%s".format(domain, address.substringAfter(':').lowercase())
}

/** The system's PCI ID list, which names a device by its vendor and product numbers. */
private class PciIds(private val text: String?) {
    /** "AMD Radeon RX 7900 XT/7900 XTX/7900 GRE/7900M", from `744c  Navi 31 [Radeon RX 7900 XT/…]`. */
    fun name(vendor: Int, product: Int): String? {
        val lines = text?.lineSequence() ?: return null
        val vendorKey = "%04x".format(vendor)
        val productKey = "\t%04x ".format(product)
        var vendorName: String? = null
        for (line in lines) {
            if (vendorName == null) {
                if (line.startsWith("$vendorKey ")) vendorName = line.substring(4).trim()
            } else {
                if (line.isNotEmpty() && !line.startsWith("\t") && !line.startsWith("#")) return null
                if (line.startsWith(productKey)) {
                    val full = line.substring(productKey.length).trim()
                    val model = Regex("\\[([^\\]]+)]\\s*$").find(full)?.groupValues?.get(1) ?: full
                    return "${SHORT_VENDORS[vendor] ?: vendorName} $model"
                }
            }
        }
        return null
    }

    companion object {
        fun load(root: File): PciIds = PciIds(
            listOf("usr/share/hwdata/pci.ids", "usr/share/misc/pci.ids", "usr/share/pci.ids")
                .firstNotNullOfOrNull { read(File(root, it)) },
        )
    }
}

private fun windowsProcessorName(sources: HardwareSources): String? =
    sources.run(listOf("reg", "query", "HKLM\\HARDWARE\\DESCRIPTION\\System\\CentralProcessor\\0", "/v", "ProcessorNameString"))
        ?.let { registryValues(it, "ProcessorNameString").values.firstOrNull() }
        ?.trim()?.takeIf { it.isNotEmpty() }

/**
 * Every display adapter under Windows's display class key: `DriverDesc` names it, and
 * `HardwareInformation.qwMemorySize` — or the older `HardwareInformation.MemorySize` — is the memory
 * it has of its own. One that is not a PCI device, or is Microsoft's basic driver or a virtual
 * machine's, is virtual.
 */
private fun windowsGraphics(sources: HardwareSources): List<GraphicsDevice> {
    fun query(value: String) = sources.run(listOf("reg", "query", DISPLAY_CLASS, "/s", "/v", value))
        ?.let { registryValues(it, value) }.orEmpty()
    val names = query("DriverDesc")
    val memory = query("HardwareInformation.qwMemorySize")
    val olderMemory = query("HardwareInformation.MemorySize")
    val ids = query("MatchingDeviceId")
    return names.map { (key, name) ->
        val id = ids[key].orEmpty().lowercase()
        GraphicsDevice(
            name = name,
            memoryBytes = (memory[key] ?: olderMemory[key])?.let(::registryNumber),
            virtual = (id.isNotEmpty() && !id.startsWith("pci\\")) || VIRTUAL_ADAPTER.containsMatchIn(name),
        )
    }
}

/** One value of `reg query` output for each key that has it, by key. */
private fun registryValues(output: String, value: String): Map<String, String> {
    val values = linkedMapOf<String, String>()
    var key: String? = null
    output.lineSequence().forEach { line ->
        if (line.startsWith("HKEY_")) key = line.trim()
        else {
            val fields = line.trim().split(Regex("\\s{2,}|\\t+"), limit = 3)
            if (fields.size == 3 && fields[0].equals(value, ignoreCase = true)) key?.let { values[it] = fields[2] }
        }
    }
    return values
}

/** A registry number as `reg query` prints it: `0x3ff000000` for a DWORD or QWORD, little-endian hex for binary. */
private fun registryNumber(text: String): Long? {
    val value = text.trim()
    if (value.startsWith("0x", ignoreCase = true)) return value.substring(2).toLongOrNull(16)
    if (value.length % 2 != 0 || value.length > 16) return null
    return value.chunked(2).reversed().joinToString("").toLongOrNull(16)
}

private fun physicalMemory(): Long = runCatching {
    (ManagementFactory.getOperatingSystemMXBean() as? com.sun.management.OperatingSystemMXBean)?.totalMemorySize
}.getOrNull() ?: 0L

/** Runs [command] for at most five seconds; its output if it succeeded, else null. */
private fun runCommand(command: List<String>): String? = runCatching {
    val process = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    val output = CompletableFuture.supplyAsync { process.inputStream.bufferedReader().readText() }
    if (!process.waitFor(5, TimeUnit.SECONDS)) {
        process.destroyForcibly()
        return null
    }
    output.get(1, TimeUnit.SECONDS).takeIf { process.exitValue() == 0 }
}.getOrNull()

private fun read(file: File): String? = runCatching { file.readText() }.getOrNull()

private fun String.hexOrNull(): Int? = trim().removePrefix("0x").toIntOrNull(16)

private const val NVIDIA = 0x10de
private val SHORT_VENDORS = mapOf(NVIDIA to "NVIDIA", 0x1002 to "AMD", 0x8086 to "Intel")
private val DRM_CARD = Regex("card\\d+")
private val CPU_DIRECTORY = Regex("cpu\\d+")

/** Virtual machines' and firmware framebuffers' DRM drivers: no GPU to run a model on. */
private val VIRTUAL_DRIVERS = setOf(
    "virtio_gpu", "virtio-gpu", "bochs-drm", "bochs", "vmwgfx", "qxl", "cirrus", "cirrus-qemu",
    "simpledrm", "vboxvideo", "hyperv_drm", "vkms",
)

private const val DISPLAY_CLASS = "HKLM\\SYSTEM\\CurrentControlSet\\Control\\Class\\{4d36e968-e325-11ce-bfc1-08002be10318}"
/** Software and virtual machines' adapters on Windows; a QEMU guest shows `Red Hat QXL` and `Red Hat VirtIO GPU`. */
private val VIRTUAL_ADAPTER = Regex(
    "Microsoft Basic|Remote Display|VMware|VirtualBox|Red Hat|QXL|VirtIO|Hyper-V|Virtual Display",
    RegexOption.IGNORE_CASE,
)
