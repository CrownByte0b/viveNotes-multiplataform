package com.vivenotes.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * What "Give me the best" recommends for a computer: processor and memory pick the Math model,
 * which runs on the processor; the graphics card decides PaddleOCR-VL, which runs on it.
 */
class HardwareRecommendationTest {
    private val gib = 1024L * 1024 * 1024
    private val rtx4080 = GraphicsDevice("NVIDIA GeForce RTX 4080 SUPER", 16_376L * 1024 * 1024)
    private val radeon610M = GraphicsDevice("AMD Raphael", 512L * 1024 * 1024)

    private fun pc(memory: Long = 32 * gib, threads: Int = 24, vararg graphics: GraphicsDevice) =
        HardwareReport(memory, ProcessorInfo("AMD Ryzen 9 7900X 12-Core Processor", cores = 12, threads), graphics.toList())

    /** This machine: Small on the processor, PaddleOCR-VL on the GeForce rather than the Ryzen's iGPU. */
    @Test
    fun aDesktopWithAGraphicsCardGetsSmallAndPaddleOcrVlOnTheCard() {
        assertEquals(
            ModelRecommendation(FormulaEngine.UniMerNetSmall, rtx4080),
            recommendModels(pc(graphics = arrayOf(radeon610M, rtx4080)), pictureReaderOffered = true),
        )
    }

    /** Four threads and 4 GB are Small's floor; short of either, UniMERNet-T. */
    @Test
    fun smallNeedsFourThreadsAndFourGigabytes() {
        assertEquals(FormulaEngine.UniMerNetSmall, recommendModels(pc(memory = 3_700L * 1024 * 1024, threads = 4), true).math)
        assertEquals(FormulaEngine.UniMerNetTiny, recommendModels(pc(threads = 3), true).math)
        assertEquals(FormulaEngine.UniMerNetTiny, recommendModels(pc(memory = 3 * gib), true).math)
        // A reading that failed: nothing found, so the smallest model.
        assertEquals(FormulaEngine.UniMerNetTiny,
            recommendModels(HardwareReport(0L, ProcessorInfo(null, null, 0), emptyList()), true).math)
    }

    /** Integrated graphics reserve a few hundred megabytes: PaddleOCR-VL is not recommended on them. */
    @Test
    fun integratedGraphicsAloneDoNotRunPaddleOcrVl() {
        assertNull(recommendModels(pc(graphics = arrayOf(radeon610M)), true).pictureReaderDevice)
        assertNull(recommendModels(pc(), true).pictureReaderDevice)
    }

    /**
     * 8 GB cards pass, even reporting a little under 8 GiB as `nvidia-smi` does; 6 and 4 GB ones do
     * not, since PaddleOCR-VL peaks at 5.4 GB reading four pictures at once. A card that does not say
     * how much it has is not counted on.
     */
    @Test
    fun theCardNeedsEightGigabytesItKnowsOf() {
        val eightGigabytes = GraphicsDevice("NVIDIA GeForce RTX 4060", 8_188L * 1024 * 1024)
        assertEquals(eightGigabytes, recommendModels(pc(graphics = arrayOf(eightGigabytes)), true).pictureReaderDevice)
        val amdEightGigabytes = GraphicsDevice("AMD Radeon RX 6600", 8 * gib)
        assertEquals(amdEightGigabytes, recommendModels(pc(graphics = arrayOf(amdEightGigabytes)), true).pictureReaderDevice)
        val sixGigabytes = GraphicsDevice("NVIDIA GeForce RTX 3060 Laptop GPU", 6_144L * 1024 * 1024)
        assertNull(recommendModels(pc(graphics = arrayOf(sixGigabytes)), true).pictureReaderDevice)
        val fourGigabytes = GraphicsDevice("NVIDIA GeForce GTX 1650", 4_096L * 1024 * 1024)
        assertNull(recommendModels(pc(graphics = arrayOf(fourGigabytes)), true).pictureReaderDevice)
        assertNull(recommendModels(pc(graphics = arrayOf(rtx4080.copy(memoryBytes = null))), true).pictureReaderDevice)
    }

    /** A virtual machine's adapter, whatever it claims, and a platform without PaddleOCR-VL, get none. */
    @Test
    fun virtualAdaptersAndPlatformsWithoutPaddleOcrVlGetNone() {
        val virtual = GraphicsDevice("Microsoft Basic Render Driver", 8 * gib, virtual = true)
        assertNull(recommendModels(pc(graphics = arrayOf(virtual)), true).pictureReaderDevice)
        assertNull(recommendModels(pc(graphics = arrayOf(rtx4080)), pictureReaderOffered = false).pictureReaderDevice)
    }

    @Test
    fun theDeviceNamedIsTheRealOneWithTheMostMemory() {
        val virtual = GraphicsDevice("VMware SVGA 3D", 32 * gib, virtual = true)
        assertEquals(rtx4080, pc(graphics = arrayOf(radeon610M, virtual, rtx4080)).bestGraphics)
        assertEquals(virtual, pc(graphics = arrayOf(virtual)).bestGraphics)
        assertNull(pc().bestGraphics)
    }
}
