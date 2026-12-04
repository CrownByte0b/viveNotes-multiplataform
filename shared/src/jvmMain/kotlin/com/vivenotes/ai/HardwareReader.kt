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
 * registry keys give the name and memory both, and the processor's key its name. Each device is
 * marked a card of its own or not as [linuxCardOfItsOwn] and [windowsCardOfItsOwn] tell.
 */
internal fun readHardwareReport(sources: HardwareSources = HardwareSources()): HardwareReport {
    val threads = sources.threads()
    return if (sources.windows) {
        HardwareReport(sources.memoryBytes(), ProcessorInfo(windowsProcessorName(sources), cores = null, threads),
            windowsGraphics(sources).map(GraphicsCard::device))
    } else {
        HardwareReport(sources.memoryBytes(), linuxProcessor(sources.root, threads),
            linuxGraphics(sources, classified = true).map(GraphicsCard::device))
    }
}

/**
 * One graphics device with what tells it apart from another: its PCI vendor and device numbers and
 * its PCI slot where the system gives them, and its [driver] — the kernel module and that module's
 * version where it has one (NVIDIA's) on Linux, the driver's version on Windows when asked for.
 */
internal data class GraphicsCard(
    val device: GraphicsDevice,
    val vendorId: Int?,
    val deviceId: Int?,
    val pciSlot: String?,
    val driver: String?,
)

/**
 * The name the system gives the graphics device the WebGPU plugin listed as [candidate]: matched by
 * PCI slot where both have one, else by vendor and device numbers. Null when no device matches.
 */
internal fun graphicsCardName(candidate: GpuCandidate, sources: HardwareSources = HardwareSources()): String? {
    val cards = if (sources.windows) windowsGraphics(sources) else linuxGraphics(sources)
    val card = cards.firstOrNull { candidate.pciSlot != null && it.pciSlot == candidate.pciSlot }
        ?: cards.firstOrNull { it.vendorId == candidate.vendorId && it.deviceId == candidate.deviceId }
    return card?.device?.name
}

/**
 * Every graphics device and its driver, as text that changes when either does: what the graphics
 * card self-test's verdict holds for, besides the plugin and ONNX Runtime. On Linux the kernel's
 * release counts, since amdgpu, i915 and xe are the kernel's own, and so do the Vulkan drivers'
 * manifests, which an update of Mesa or of NVIDIA's driver rewrites. Reads files and, on Windows,
 * the registry; runs no `nvidia-smi` and loads no driver.
 */
internal fun graphicsFingerprint(sources: HardwareSources = HardwareSources()): String = buildString {
    fun GraphicsCard.ids() = if (vendorId == null || deviceId == null) "?" else "%04x:%04x".format(vendorId, deviceId)
    if (sources.windows) {
        windowsGraphics(sources, drivers = true).forEach { card -> appendLine("card ${card.ids()} ${card.driver.orEmpty()}") }
    } else {
        appendLine("kernel ${read(File(sources.root, "proc/sys/kernel/osrelease"))?.trim().orEmpty()}")
        linuxGraphics(sources, named = false).forEach { card ->
            appendLine("card ${card.ids()} ${card.pciSlot.orEmpty()} ${card.driver.orEmpty()}")
        }
        VULKAN_DRIVER_MANIFESTS.forEach { directory ->
            File(sources.root, directory).listFiles { file -> file.name.endsWith(".json") }.orEmpty()
                .sortedBy { it.name }
                .forEach { manifest ->
                    val content = runCatching { manifest.readBytes() }.getOrNull()
                    val crc = content?.let { bytes -> java.util.zip.CRC32().apply { update(bytes) }.value }
                    appendLine("vulkan $directory/${manifest.name} ${manifest.length()} ${manifest.lastModified()} $crc")
                }
        }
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

/**
 * The kernel's DRM cards; [named] false skips the names, and with them `nvidia-smi` and the ID list.
 * [classified] reads whether each is a card of its own, which only the report needs.
 */
private fun linuxGraphics(sources: HardwareSources, named: Boolean = true, classified: Boolean = false): List<GraphicsCard> {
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
        val smi = if (named && vendor == NVIDIA && slot != null) nvidia[slot] else null
        val name = if (!named) null else {
            smi?.first
                ?: slot?.let { read(File(root, "proc/driver/nvidia/gpus/$it/information")) }?.lineSequence()
                    ?.firstOrNull { it.startsWith("Model:") }?.substringAfter(':')?.trim()
                ?: if (vendor != null && product != null) pciIds.name(vendor, product) else null
        }
        val memory = smi?.second ?: read(File(device, "mem_info_vram_total"))?.trim()?.toLongOrNull()
        val virtual = driver in VIRTUAL_DRIVERS
        GraphicsCard(
            device = GraphicsDevice(
                name = name ?: driver ?: card.name,
                memoryBytes = memory,
                virtual = virtual,
                discrete = classified && !virtual && linuxCardOfItsOwn(device, vendor, slot, memory),
            ),
            vendorId = vendor,
            deviceId = product,
            pciSlot = slot,
            // An out-of-tree module, NVIDIA's, gives its version; the kernel's own go by its release.
            driver = driver?.let { listOfNotNull(it, read(File(root, "sys/module/$it/version"))?.trim()).joinToString(" ") },
        )
    }
}

/**
 * Whether the DRM device whose sysfs folder is [device] is a graphics card of its own rather than
 * graphics built into the processor:
 *
 * - One that is no PCI device ([slot] null) is a system-on-chip's GPU: integrated.
 * - Every NVIDIA device on a PC is a card.
 * - Intel's integrated graphics are always device 2 of the processor's own bus, `0000:00:02.0`;
 *   its Arc cards sit behind a PCIe port, on another bus.
 * - AMD: [amdCardOfItsOwn].
 * - Any other vendor's is not counted as one: a server's management controller (ASPEED, Matrox)
 *   only drives a screen.
 */
private fun linuxCardOfItsOwn(device: File, vendor: Int?, slot: String?, memory: Long?): Boolean = when {
    slot == null -> false
    vendor == NVIDIA -> true
    vendor == INTEL -> slot != INTEL_INTEGRATED_SLOT
    vendor == AMD -> amdCardOfItsOwn(device, memory)
    else -> false
}

/**
 * Whether an AMD device is a Radeon card rather than a Ryzen's integrated graphics (an APU, whose
 * memory is a share of the computer's). amdgpu lists `mem_info_vram_vendor` only when the memory
 * has a maker, which a card's does and an APU's share does not. Without it, the format of the power
 * firmware's metrics table tells them apart: version 1 on cards, 2 or 3 on APUs, whose tables carry
 * the processor cores' temperatures too (`kgd_pp_interface.h`). That file is read only then, since
 * on older kernels reading it wakes a sleeping card. Where neither answers — an older card or APU —
 * 4 GB of its own makes it a card, which an APU of that age never reserves.
 */
private fun amdCardOfItsOwn(device: File, memory: Long?): Boolean {
    if (File(device, "mem_info_vram_vendor").exists()) return true
    metricsFormat(File(device, "gpu_metrics"))?.let { return it == 1 }
    return (memory ?: 0L) >= 4L * 1024 * 1024 * 1024
}

/** The format version in a `gpu_metrics` header: its third byte, after the table's 16-bit size. Null when unreadable. */
private fun metricsFormat(file: File): Int? = runCatching {
    val header = file.inputStream().use { it.readNBytes(4) }
    if (header.size < 4) null else header[2].toInt() and 0xff
}.getOrNull()?.takeIf { it > 0 }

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
/** The display adapters' registry keys; [drivers] reads their driver versions instead of their memory. */
private fun windowsGraphics(sources: HardwareSources, drivers: Boolean = false): List<GraphicsCard> {
    fun query(value: String) = sources.run(listOf("reg", "query", DISPLAY_CLASS, "/s", "/v", value))
        ?.let { registryValues(it, value) }.orEmpty()
    val names = query("DriverDesc")
    val memory = if (drivers) emptyMap() else query("HardwareInformation.qwMemorySize")
    val olderMemory = if (drivers) emptyMap() else query("HardwareInformation.MemorySize")
    val ids = query("MatchingDeviceId")
    val versions = if (drivers) query("DriverVersion") else emptyMap()
    return names.map { (key, name) ->
        val id = ids[key].orEmpty().lowercase()
        val pci = PCI_DEVICE_ID.find(id)
        val vendor = pci?.groupValues?.get(1)?.toInt(16)
        val virtual = (id.isNotEmpty() && !id.startsWith("pci\\")) || VIRTUAL_ADAPTER.containsMatchIn(name)
        GraphicsCard(
            device = GraphicsDevice(
                name = name,
                memoryBytes = (memory[key] ?: olderMemory[key])?.let(::registryNumber),
                virtual = virtual,
                discrete = !virtual && windowsCardOfItsOwn(vendor, name),
            ),
            vendorId = vendor,
            deviceId = pci?.groupValues?.get(2)?.toInt(16),
            pciSlot = null,
            driver = versions[key]?.trim(),
        )
    }
}

/**
 * Whether a Windows display adapter is a graphics card of its own, by its vendor and the name its
 * driver gives it, the registry holding no plainer sign: every NVIDIA adapter is; Intel's Arc A and
 * B cards (and the Iris Xe MAX) are, while its integrated graphics are named "UHD", "Iris Xe", plain
 * "Arc" or "Arc 140V"; AMD's integrated graphics end in "Graphics" ("Radeon(TM) Graphics",
 * "Radeon 780M Graphics") or are a bare "Radeon 680M" or "Radeon 8060S", and its cards are named
 * "Radeon RX …", "Radeon PRO …".
 */
private fun windowsCardOfItsOwn(vendor: Int?, name: String): Boolean = when (vendor) {
    NVIDIA -> true
    INTEL -> INTEL_CARD.containsMatchIn(name)
    AMD -> !AMD_INTEGRATED.containsMatchIn(name)
    else -> false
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
private const val AMD = 0x1002
private const val INTEL = 0x8086
private val SHORT_VENDORS = mapOf(NVIDIA to "NVIDIA", AMD to "AMD", INTEL to "Intel")

/** Where every Intel processor's own graphics sit. */
private const val INTEL_INTEGRATED_SLOT = "0000:00:02.0"

/** Intel's cards as Windows names them: "Intel(R) Arc(TM) A770 Graphics", "… Pro B50 …", "Iris(R) Xe MAX". */
private val INTEL_CARD = Regex("\\bArc(\\(TM\\))?\\s+(Pro\\s+)?[AB]\\d{2,3}|Iris(\\(R\\))?\\s+Xe\\s+MAX|Data Center GPU", RegexOption.IGNORE_CASE)

/** AMD's integrated graphics as Windows names them; a card's name has "RX", "PRO" or "Series" instead. */
private val AMD_INTEGRATED = Regex("Graphics\\s*$|Radeon(\\(TM\\))?\\s+\\d{3}M\\s*$|Radeon(\\(TM\\))?\\s+\\d{4}S\\s*$", RegexOption.IGNORE_CASE)
private val DRM_CARD = Regex("card\\d+")
private val CPU_DIRECTORY = Regex("cpu\\d+")

/** Virtual machines' and firmware framebuffers' DRM drivers: no GPU to run a model on. */
private val VIRTUAL_DRIVERS = setOf(
    "virtio_gpu", "virtio-gpu", "bochs-drm", "bochs", "vmwgfx", "qxl", "cirrus", "cirrus-qemu",
    "simpledrm", "vboxvideo", "hyperv_drm", "vkms",
)

/** `pci\ven_10de&dev_2702&…`, as Windows names a PCI display adapter: its vendor and device numbers. */
private val PCI_DEVICE_ID = Regex("^pci\\\\ven_([0-9a-f]{4})&dev_([0-9a-f]{4})")

/**
 * Where the Vulkan loader finds drivers' manifests: the system's, and the Flatpak runtime's
 * graphics extension's.
 */
private val VULKAN_DRIVER_MANIFESTS = listOf(
    "etc/vulkan/icd.d", "usr/share/vulkan/icd.d", "usr/local/share/vulkan/icd.d",
    "usr/lib/x86_64-linux-gnu/GL/vulkan/icd.d", "usr/lib/aarch64-linux-gnu/GL/vulkan/icd.d",
)

private const val DISPLAY_CLASS = "HKLM\\SYSTEM\\CurrentControlSet\\Control\\Class\\{4d36e968-e325-11ce-bfc1-08002be10318}"
/** Software and virtual machines' adapters on Windows; a QEMU guest shows `Red Hat QXL` and `Red Hat VirtIO GPU`. */
private val VIRTUAL_ADAPTER = Regex(
    "Microsoft Basic|Remote Display|VMware|VirtualBox|Red Hat|QXL|VirtIO|Hyper-V|Virtual Display",
    RegexOption.IGNORE_CASE,
)
