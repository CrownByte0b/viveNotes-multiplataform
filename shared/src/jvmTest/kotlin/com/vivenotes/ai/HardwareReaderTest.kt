package com.vivenotes.ai

import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Give me the best"'s hardware reading, from kernel files and command output laid out as real
 * machines give them, and from this machine.
 */
class HardwareReaderTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val mib = 1024L * 1024

    /** The PCI ID list's entries for this machine's two GPUs, as `/usr/share/hwdata/pci.ids` writes them. */
    private val pciIds = """
        # List of PCI ID's
        10de  NVIDIA Corporation
        	2702  AD103 [GeForce RTX 4080 SUPER]
        	2704  AD103 [GeForce RTX 4080]
        1002  Advanced Micro Devices, Inc. [AMD/ATI]
        	164e  Raphael
        		1002 164e  Raphael
        	744c  Navi 31 [Radeon RX 7900 XT/7900 XTX/7900 GRE/7900M]
        1014  IBM
    """.trimIndent()

    /** A Linux root: four threads on two cores, an AMD iGPU, an NVIDIA card, their connectors. */
    private fun linux(): File {
        val root = temporary.newFolder()
        File(root, "proc").mkdirs()
        File(root, "proc/cpuinfo").writeText(
            "processor\t: 0\nvendor_id\t: AuthenticAMD\nmodel name\t: AMD Ryzen 9 7900X 12-Core Processor\n\n" +
                "processor\t: 1\nvendor_id\t: AuthenticAMD\nmodel name\t: AMD Ryzen 9 7900X 12-Core Processor\n",
        )
        listOf("0,2", "1,3", "0,2", "1,3").forEachIndexed { cpu, siblings ->
            File(root, "sys/devices/system/cpu/cpu$cpu/topology").apply { mkdirs() }.resolve("core_cpus_list").writeText("$siblings\n")
        }
        File(root, "sys/devices/system/cpu/cpufreq").mkdirs()
        card(root, "card1", vendor = "0x1002", device = "0x164e", driver = "amdgpu", slot = "0000:10:00.0", vram = "536870912\n")
        card(root, "card2", vendor = "0x10de", device = "0x2702", driver = "nvidia", slot = "0000:01:00.0")
        File(root, "sys/class/drm/card1-DP-1").mkdirs()
        File(root, "sys/class/drm/renderD128").mkdirs()
        File(root, "usr/share/hwdata").mkdirs()
        File(root, "usr/share/hwdata/pci.ids").writeText(pciIds)
        return root
    }

    /**
     * One DRM card's sysfs folder. [vramVendor] is amdgpu's maker of the memory, which only a card's
     * has; [metricsFormat] the format version heading amdgpu's `gpu_metrics` (1 on cards, 2 on APUs).
     */
    private fun card(
        root: File,
        name: String,
        vendor: String?,
        device: String?,
        driver: String,
        slot: String?,
        vram: String? = null,
        vramVendor: String? = null,
        metricsFormat: Int? = null,
    ) {
        val directory = File(root, "sys/class/drm/$name/device").apply { mkdirs() }
        vendor?.let { File(directory, "vendor").writeText("$it\n") }
        device?.let { File(directory, "device").writeText("$it\n") }
        slot?.let { File(directory, "uevent").writeText("DRIVER=$driver\nPCI_SLOT_NAME=$it\n") }
        vram?.let { File(directory, "mem_info_vram_total").writeText(it) }
        vramVendor?.let { File(directory, "mem_info_vram_vendor").writeText("$it\n") }
        // A table's header: its size (16 bits, little-endian), then format and content versions.
        metricsFormat?.let { File(directory, "gpu_metrics").writeBytes(byteArrayOf(120, 0, it.toByte(), 1) + ByteArray(116)) }
        Files.createSymbolicLink(File(directory, "driver").toPath(), File("../../../bus/pci/drivers/$driver").toPath())
    }

    private fun sources(
        root: File,
        windows: Boolean = false,
        outputs: Map<String, String?> = emptyMap(),
        commands: MutableList<List<String>> = mutableListOf(),
    ) = HardwareSources(
        windows = windows,
        root = root,
        memoryBytes = { 32_724_000_000L },
        threads = { 4 },
        run = { command -> commands += command; outputs.entries.firstOrNull { (key, _) -> key in command }?.value },
    )

    /** `nvidia-smi` names the card and gives its memory; AMD's driver gives the iGPU's own share. */
    @Test
    fun linuxReadsTheProcessorAndEveryGpuWithItsOwnMemory() {
        val commands = mutableListOf<List<String>>()
        val report = readHardwareReport(sources(linux(), commands = commands, outputs = mapOf(
            "--query-gpu=pci.bus_id,name,memory.total" to "00000000:01:00.0, NVIDIA GeForce RTX 4080 SUPER, 16376\n",
        )))

        assertEquals(32_724_000_000L, report.memoryBytes)
        assertEquals(ProcessorInfo("AMD Ryzen 9 7900X 12-Core Processor", cores = 2, threads = 4), report.processor)
        assertEquals(
            listOf(
                GraphicsDevice("AMD Raphael", 512 * mib),
                GraphicsDevice("NVIDIA GeForce RTX 4080 SUPER", 16_376 * mib, discrete = true),
            ),
            report.graphics,
        )
        assertEquals(1, commands.size, "only nvidia-smi runs: $commands")
        assertEquals(GraphicsDevice("NVIDIA GeForce RTX 4080 SUPER", 16_376 * mib, discrete = true),
            report.cardFor(PictureReaderModel.requirements.good))
    }

    /**
     * Without `nvidia-smi` — a Flatpak, say — the card keeps its name from the ID list, and no
     * memory: not counted on for PaddleOCR-VL's recommendation, though its download is offered.
     */
    @Test
    fun withoutNvidiaSmiTheCardHasNoKnownMemory() {
        val report = readHardwareReport(sources(linux()))
        assertEquals(GraphicsDevice("NVIDIA GeForce RTX 4080 SUPER", null, discrete = true), report.graphics[1])
        assertNull(report.cardFor(PictureReaderModel.requirements.good))
        assertTrue(pictureReaderRunsOn(report))
    }

    /**
     * Without `nvidia-smi`, the driver's own name comes first. Its folder is named for the PCI slot,
     * whose colons no Windows file name can hold, so this Linux layout is only built on other hosts.
     */
    @Test
    fun withoutNvidiaSmiTheDriverNamesTheCard() {
        assumeFalse("a PCI slot name is no Windows file name", System.getProperty("os.name").startsWith("Windows"))
        val root = linux()
        File(root, "proc/driver/nvidia/gpus/0000:01:00.0").mkdirs()
        File(root, "proc/driver/nvidia/gpus/0000:01:00.0/information").writeText(
            "Model: \t\t NVIDIA GeForce RTX 4080 SUPER\nIRQ:   \t\t 154\n",
        )
        val report = readHardwareReport(sources(root))
        assertEquals(GraphicsDevice("NVIDIA GeForce RTX 4080 SUPER", null, discrete = true), report.graphics[1])
    }

    /**
     * A discrete AMD card names its model from the brackets — 20 GB of its own make it a card where
     * nothing else says — and a virtual machine's GPU is marked virtual, never a card.
     */
    @Test
    fun amdCardsAndVirtualGpus() {
        val root = temporary.newFolder()
        File(root, "usr/share/hwdata").mkdirs()
        File(root, "usr/share/hwdata/pci.ids").writeText(pciIds)
        card(root, "card0", vendor = "0x1002", device = "0x744c", driver = "amdgpu", slot = "0000:03:00.0", vram = "${20_464 * mib}")
        card(root, "card1", vendor = "0x1af4", device = "0x1050", driver = "virtio_gpu", slot = null)
        val report = readHardwareReport(sources(root))
        assertEquals(
            listOf(
                GraphicsDevice("AMD Radeon RX 7900 XT/7900 XTX/7900 GRE/7900M", 20_464 * mib, discrete = true),
                GraphicsDevice("virtio_gpu", null, virtual = true),
            ),
            report.graphics,
        )
        // Nothing under /proc: no processor name or cores, only the threads the JVM sees.
        assertEquals(ProcessorInfo(null, null, 4), report.processor)
    }

    /**
     * Windows, as the QEMU test VM's registry printed it: QXL and VirtIO adapters with no memory of
     * their own, and Remote Desktop's indirect displays, which are no PCI device. All virtual.
     */
    @Test
    fun windowsReadsTheRegistryAsAVirtualMachinePrintsIt() {
        val vm = "/hardware/windows-vm/"
        fun fixture(name: String) = HardwareReaderTest::class.java.getResource("$vm$name.txt")!!.readText()
        val report = readHardwareReport(sources(temporary.newFolder(), windows = true, outputs = mapOf(
            "ProcessorNameString" to fixture("ProcessorNameString"),
            "DriverDesc" to fixture("DriverDesc"),
            "HardwareInformation.qwMemorySize" to null,
            "HardwareInformation.MemorySize" to fixture("HardwareInformation.MemorySize"),
            "MatchingDeviceId" to fixture("MatchingDeviceId"),
        )))

        assertEquals(ProcessorInfo("AMD Ryzen 9 7900X 12-Core Processor", cores = null, threads = 4), report.processor)
        assertEquals(
            listOf(
                GraphicsDevice("Red Hat QXL controller", 0L, virtual = true),
                GraphicsDevice("Red Hat VirtIO GPU DOD controller", 0L, virtual = true),
            ) + List(3) { GraphicsDevice("Microsoft Remote Display Adapter", null, virtual = true) },
            report.graphics,
        )
        assertFalse(pictureReaderRunsOn(report))
    }

    /** A real card's keys: a QWORD of memory where the driver writes one, a little-endian binary where it does not. */
    @Test
    fun windowsGraphicsCardsGiveTheirMemory() {
        val key = "HKEY_LOCAL_MACHINE\\SYSTEM\\CurrentControlSet\\Control\\Class\\{4d36e968-e325-11ce-bfc1-08002be10318}"
        val report = readHardwareReport(sources(temporary.newFolder(), windows = true, outputs = mapOf(
            "DriverDesc" to "\r\n$key\\0000\r\n    DriverDesc    REG_SZ    NVIDIA GeForce RTX 4080 SUPER\r\n\r\n" +
                "$key\\0001\r\n    DriverDesc    REG_SZ    AMD Radeon(TM) Graphics\r\n\r\nEnd of search: 2 match(es) found.\r\n",
            "HardwareInformation.qwMemorySize" to
                "\r\n$key\\0000\r\n    HardwareInformation.qwMemorySize    REG_QWORD    0x3ff800000\r\n",
            "HardwareInformation.MemorySize" to
                "\r\n$key\\0001\r\n    HardwareInformation.MemorySize    REG_BINARY    00000020\r\n",
            "MatchingDeviceId" to "\r\n$key\\0000\r\n    MatchingDeviceId    REG_SZ    PCI\\VEN_10DE&DEV_2702\r\n\r\n" +
                "$key\\0001\r\n    MatchingDeviceId    REG_SZ    PCI\\VEN_1002&DEV_164E&REV_C9\r\n",
        )))
        assertEquals(
            listOf(
                GraphicsDevice("NVIDIA GeForce RTX 4080 SUPER", 16_376 * mib, discrete = true),
                GraphicsDevice("AMD Radeon(TM) Graphics", 512 * mib),
            ),
            report.graphics,
        )
        // Nothing for the processor's name: the reading goes on without it.
        assertNull(report.processor.name)
    }

    /**
     * A Ryzen's graphics share the computer's memory and are no card, however large a share they
     * keep (a 780M set to 16 GB): amdgpu gives a card's memory a maker, and the power firmware's
     * metrics table is version 1 on cards and 2 on APUs. Where neither says, 4 GB of its own make
     * a card (an older Radeon RX 580); an older APU keeps less.
     */
    @Test
    fun amdsIntegratedGraphicsAreNoCardWhateverMemoryTheyKeep() {
        val root = temporary.newFolder()
        card(root, "card0", vendor = "0x1002", device = "0x15bf", driver = "amdgpu", slot = "0000:c4:00.0",
            vram = "${16_384 * mib}", metricsFormat = 2)
        card(root, "card1", vendor = "0x1002", device = "0x164e", driver = "amdgpu", slot = "0000:10:00.0",
            vram = "${512 * mib}", metricsFormat = 2)
        card(root, "card2", vendor = "0x1002", device = "0x744c", driver = "amdgpu", slot = "0000:03:00.0",
            vram = "${24_560 * mib}", vramVendor = "samsung", metricsFormat = 1)
        card(root, "card3", vendor = "0x1002", device = "0x73ff", driver = "amdgpu", slot = "0000:04:00.0",
            vram = "${8_176 * mib}", metricsFormat = 1)
        card(root, "card4", vendor = "0x1002", device = "0x67df", driver = "amdgpu", slot = "0000:05:00.0", vram = "${8_192 * mib}")
        card(root, "card5", vendor = "0x1002", device = "0x98e4", driver = "amdgpu", slot = "0000:00:01.0", vram = "${1_024 * mib}")
        val report = readHardwareReport(sources(root))
        assertEquals(listOf(false, false, true, true, true, false), report.graphics.map { it.discrete }, report.graphics.toString())
        assertFalse(pictureReaderRunsOn(report.copy(graphics = report.graphics.take(2))), "two APUs alone")
        assertTrue(pictureReaderRunsOn(report))
    }

    /**
     * Intel's integrated graphics always sit at `0000:00:02.0`, its Arc cards elsewhere. A system
     * on a chip's GPU is no PCI device, and a server's management controller only drives a screen:
     * neither is a card.
     */
    @Test
    fun intelsGraphicsAChipsGpuAndAServersScreenAreNoCard() {
        val root = temporary.newFolder()
        card(root, "card0", vendor = "0x8086", device = "0x9a49", driver = "i915", slot = "0000:00:02.0")
        card(root, "card1", vendor = "0x8086", device = "0x56a0", driver = "xe", slot = "0000:03:00.0")
        card(root, "card2", vendor = null, device = null, driver = "msm_dpu", slot = null)
        card(root, "card3", vendor = "0x1a03", device = "0x2000", driver = "ast", slot = "0000:02:00.0")
        val report = readHardwareReport(sources(root))
        assertEquals(listOf(false, true, false, false), report.graphics.map { it.discrete }, report.graphics.toString())
        assertEquals(listOf(false, false, false, false), report.graphics.map { it.virtual })
        assertFalse(pictureReaderRunsOn(report.copy(graphics = report.graphics.filter { !it.discrete })))
    }

    /**
     * Windows has no plainer sign than the names its drivers give: NVIDIA's are all cards, Intel's
     * Arc A and B cards and the Iris Xe MAX are, and AMD's integrated graphics end in "Graphics" or
     * are a bare "Radeon 680M" or "Radeon 8060S", where its cards say "RX" or "PRO".
     */
    @Test
    fun windowsTellsCardsFromIntegratedGraphicsByTheirNames() {
        val key = "HKEY_LOCAL_MACHINE\\SYSTEM\\CurrentControlSet\\Control\\Class\\{4d36e968-e325-11ce-bfc1-08002be10318}"
        val adapters = listOf(
            Triple("10DE", "NVIDIA GeForce RTX 4060 Laptop GPU", true),
            Triple("8086", "Intel(R) Arc(TM) A770 Graphics", true),
            Triple("8086", "Intel(R) Arc(TM) A370M Graphics", true),
            Triple("8086", "Intel(R) Arc(TM) B580 Graphics", true),
            Triple("8086", "Intel(R) Arc(TM) Pro A60 Graphics", true),
            Triple("8086", "Intel(R) Iris(R) Xe MAX Graphics", true),
            Triple("8086", "Intel(R) Arc(TM) Graphics", false),
            Triple("8086", "Intel(R) Arc(TM) 140V GPU (16GB)", false),
            Triple("8086", "Intel(R) Iris(R) Xe Graphics", false),
            Triple("8086", "Intel(R) UHD Graphics 770", false),
            Triple("1002", "AMD Radeon RX 7900 XTX", true),
            Triple("1002", "AMD Radeon RX 6600M", true),
            Triple("1002", "AMD Radeon RX 7600S", true),
            Triple("1002", "AMD Radeon PRO W7900", true),
            Triple("1002", "Radeon RX 580 Series", true),
            Triple("1002", "AMD Radeon(TM) Graphics", false),
            Triple("1002", "AMD Radeon 780M Graphics", false),
            Triple("1002", "AMD Radeon(TM) 610M", false),
            Triple("1002", "AMD Radeon 680M", false),
            Triple("1002", "AMD Radeon 8060S Graphics", false),
            Triple("1002", "AMD Radeon(TM) RX Vega 11 Graphics", false),
            Triple("1A03", "ASPEED Graphics Family(WDDM)", false),
        )
        fun output(value: String, of: (Int, Triple<String, String, Boolean>) -> String) = adapters.mapIndexed { index, adapter ->
            "$key\\%04d\r\n    $value    REG_SZ    ${of(index, adapter)}\r\n".format(index)
        }.joinToString("\r\n", prefix = "\r\n")
        val report = readHardwareReport(sources(temporary.newFolder(), windows = true, outputs = mapOf(
            "DriverDesc" to output("DriverDesc") { _, adapter -> adapter.second },
            "MatchingDeviceId" to output("MatchingDeviceId") { index, adapter -> "PCI\\VEN_${adapter.first}&DEV_%04X".format(index) },
        )))
        assertEquals(adapters.map { it.second to it.third }, report.graphics.map { it.name to it.discrete })
    }

    /** This machine: whatever it reads, an NVIDIA card is a card and integrated graphics are not. */
    @Test
    fun thisMachinesCardsAreToldFromItsIntegratedGraphics() {
        val report = readHardwareReport()
        for (device in report.graphics) {
            if (device.name.startsWith("NVIDIA")) assertTrue(device.discrete, "$device")
            if (Regex("Raphael|Radeon \\d{3}M|Iris|UHD|Radeon\\(TM\\) Graphics").containsMatchIn(device.name)) {
                assertFalse(device.discrete, "$device")
            }
        }
        println("this machine's graphics: ${report.graphics}")
    }

    /**
     * The graphics card self-test names the card it adopts as the system does: by the PCI slot
     * ONNX Runtime gives, else by the card's vendor and device numbers.
     */
    @Test
    fun theWebGpuPluginsCardsAreNamedByTheirSlotOrNumbers() {
        val sources = sources(linux(), outputs = mapOf(
            "--query-gpu=pci.bus_id,name,memory.total" to "00000000:01:00.0, NVIDIA GeForce RTX 4080 SUPER, 16376\n",
        ))
        assertEquals("NVIDIA GeForce RTX 4080 SUPER",
            graphicsCardName(GpuCandidate(0x10de, 0x2702, discrete = true, pciSlot = "0000:01:00.0"), sources))
        assertEquals("AMD Raphael", graphicsCardName(GpuCandidate(0x1002, 0x164e, discrete = false), sources))
        assertEquals("AMD Raphael",
            graphicsCardName(GpuCandidate(0x10de, 0x2702, discrete = true, pciSlot = "0000:10:00.0"), sources),
            "the slot decides over the numbers")
        assertNull(graphicsCardName(GpuCandidate(0x8086, 0x56a0, discrete = true, pciSlot = "0000:03:00.0"), sources))
    }

    /** A new card, an update of NVIDIA's driver, of the kernel (amdgpu's) or of Mesa's Vulkan drivers each change it. */
    @Test
    fun theFingerprintChangesWithACardADriverTheKernelOrAVulkanDriver() {
        val root = linux()
        File(root, "proc/sys/kernel").mkdirs()
        File(root, "proc/sys/kernel/osrelease").writeText("7.3.6-200.fc44.x86_64\n")
        File(root, "sys/module/nvidia").mkdirs()
        File(root, "sys/module/nvidia/version").writeText("620.73.04\n")
        val vulkan = File(root, "usr/share/vulkan/icd.d").apply { mkdirs() }
        File(vulkan, "radeon_icd.x86_64.json").writeText("""{"ICD": {"api_version": "1.4.318", "library_path": "libvulkan_radeon.so"}}""")
        val commands = mutableListOf<List<String>>()
        val sources = sources(root, commands = commands)

        val first = graphicsFingerprint(sources)
        assertEquals(first, graphicsFingerprint(sources))
        assertTrue(commands.isEmpty(), "no nvidia-smi for a fingerprint: $commands")
        assertTrue("card 10de:2702 0000:01:00.0 nvidia 620.73.04" in first, first)
        assertTrue("card 1002:164e 0000:10:00.0 amdgpu\n" in first, first)
        assertTrue("kernel 7.3.6-200.fc44.x86_64" in first, first)

        File(root, "sys/module/nvidia/version").writeText("625.10.01\n")
        val driver = graphicsFingerprint(sources)
        File(root, "proc/sys/kernel/osrelease").writeText("7.4.1-100.fc44.x86_64\n")
        val kernel = graphicsFingerprint(sources)
        File(vulkan, "radeon_icd.x86_64.json").writeText("""{"ICD": {"api_version": "1.4.321", "library_path": "libvulkan_radeon.so"}}""")
        val mesa = graphicsFingerprint(sources)
        card(root, "card3", vendor = "0x8086", device = "0xe20b", driver = "xe", slot = "0000:03:00.0")
        val card = graphicsFingerprint(sources)
        val all = listOf(first, driver, kernel, mesa, card)
        assertEquals(all.size, all.toSet().size, all.joinToString("\n---\n"))
    }

    /** Windows: the adapters' numbers from `MatchingDeviceId`, their driver versions, and no memory query for it. */
    @Test
    fun windowsCardsGiveTheirNumbersAndDriverVersions() {
        val key = "HKEY_LOCAL_MACHINE\\SYSTEM\\CurrentControlSet\\Control\\Class\\{4d36e968-e325-11ce-bfc1-08002be10318}"
        val commands = mutableListOf<List<String>>()
        val sources = sources(temporary.newFolder(), windows = true, commands = commands, outputs = mapOf(
            "DriverDesc" to "\r\n$key\\0000\r\n    DriverDesc    REG_SZ    NVIDIA GeForce RTX 4080 SUPER\r\n\r\n" +
                "$key\\0001\r\n    DriverDesc    REG_SZ    AMD Radeon(TM) Graphics\r\n",
            "MatchingDeviceId" to "\r\n$key\\0000\r\n    MatchingDeviceId    REG_SZ    PCI\\VEN_10DE&DEV_2702\r\n\r\n" +
                "$key\\0001\r\n    MatchingDeviceId    REG_SZ    PCI\\VEN_1002&DEV_164E&REV_C9\r\n",
            "DriverVersion" to "\r\n$key\\0000\r\n    DriverVersion    REG_SZ    32.0.15.8180\r\n\r\n" +
                "$key\\0001\r\n    DriverVersion    REG_SZ    32.0.21025.10016\r\n",
        ))
        val fingerprint = graphicsFingerprint(sources)
        assertTrue("card 10de:2702 32.0.15.8180\n" in fingerprint, fingerprint)
        assertTrue("card 1002:164e 32.0.21025.10016\n" in fingerprint, fingerprint)
        assertTrue(commands.none { command -> command.any { it.startsWith("HardwareInformation.") } }, commands.toString())
        assertEquals("NVIDIA GeForce RTX 4080 SUPER", graphicsCardName(GpuCandidate(0x10de, 0x2702, discrete = true), sources))
    }

    /** This machine's own reading: its memory, every thread the JVM sees, and on Linux its cores. */
    @Test
    fun thisMachineReadsItsMemoryAndProcessor() {
        val report = readHardwareReport()
        assertTrue(report.memoryBytes > 1_000_000_000L, "memory read as ${report.memoryBytes}")
        assertEquals(Runtime.getRuntime().availableProcessors(), report.processor.threads)
        if (File("/sys/devices/system/cpu/cpu0/topology").isDirectory) {
            assertTrue((report.processor.cores ?: 0) in 1..report.processor.threads, "cores ${report.processor.cores}")
        }
        println("this machine: $report")
    }
}
