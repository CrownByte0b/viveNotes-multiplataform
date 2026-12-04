package com.vivenotes.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What "Give me the best" recommends for a computer: one model, the largest it runs well by the
 * models' own requirements, and whether PaddleOCR-VL is offered for download on it at all.
 */
class HardwareRecommendationTest {
    private val gib = 1024L * 1024 * 1024
    private val mib = 1024L * 1024
    private val rtx4080 = GraphicsDevice("NVIDIA GeForce RTX 4080 SUPER", 16_376 * mib, discrete = true)
    private val radeon610M = GraphicsDevice("AMD Raphael", 512 * mib)
    private val irisXe = GraphicsDevice("Intel Iris Xe Graphics", null)

    /** A computer as its reading comes out: [memory] as the system reports it. */
    private fun pc(memory: Long = 32_724_000_000L, threads: Int = 24, vararg graphics: GraphicsDevice) =
        HardwareReport(memory, ProcessorInfo("AMD Ryzen 9 7900X 12-Core Processor", cores = 12, threads), graphics.toList())

    private fun math(engine: FormulaEngine) = ModelRecommendation.Math(engine)

    /** This desktop: PaddleOCR-VL alone, on the GeForce rather than the Ryzen's graphics. */
    @Test
    fun aDesktopWithAGraphicsCardIsRecommendedPaddleOcrVlAlone() {
        assertEquals(
            ModelRecommendation.PictureReader(rtx4080),
            recommendModel(pc(graphics = arrayOf(radeon610M, rtx4080)), pictureReaderOffered = true),
        )
    }

    /** Without PaddleOCR-VL to offer, or without a card for it, the largest Math model: Base. */
    @Test
    fun aComputerThatRunsBaseWellIsRecommendedBase() {
        assertEquals(math(FormulaEngine.UniMerNetBase), recommendModel(pc(graphics = arrayOf(radeon610M, rtx4080)), false))
        assertEquals(math(FormulaEngine.UniMerNetBase), recommendModel(pc(graphics = arrayOf(radeon610M)), true))
        // A laptop with integrated graphics only: 16 GB as it reports it, eight threads.
        assertEquals(math(FormulaEngine.UniMerNetBase), recommendModel(pc(memory = 15_400 * mib, threads = 8, irisXe), true))
    }

    /**
     * Smaller computers get the largest model they run well, else the largest they run at all:
     * Base wants 16 GB and eight threads to run well, Small 8 GB and four; with less, Small still
     * runs on 4 GB and four threads, and T on two threads.
     */
    @Test
    fun smallerComputersGetTheLargestModelTheyRunWell() {
        assertEquals(math(FormulaEngine.UniMerNetSmall), recommendModel(pc(memory = 15_400 * mib, threads = 4), true))
        assertEquals(math(FormulaEngine.UniMerNetSmall), recommendModel(pc(memory = 7_700 * mib, threads = 8), true))
        assertEquals(math(FormulaEngine.UniMerNetSmall), recommendModel(pc(memory = 3_700 * mib, threads = 4), true))
        assertEquals(math(FormulaEngine.UniMerNetTiny), recommendModel(pc(memory = 3_700 * mib, threads = 2), true))
        assertEquals(math(FormulaEngine.UniMerNetTiny), recommendModel(pc(memory = 7_700 * mib, threads = 3), true))
        assertEquals(math(FormulaEngine.UniMerNetTiny), recommendModel(pc(memory = 3 * gib, threads = 24), true))
        // A reading that failed: nothing found, so the smallest model.
        assertEquals(math(FormulaEngine.UniMerNetTiny),
            recommendModel(HardwareReport(0L, ProcessorInfo(null, null, 0), emptyList()), true))
    }

    /**
     * PaddleOCR-VL runs well on a card of its own with 8 GB, in a computer with 16 GB and eight
     * threads. 8 GB cards pass, even reporting a little under 8 GiB as `nvidia-smi` does; a 6 GB one,
     * a card that does not say how much it has, and a computer short of memory or threads do not.
     */
    @Test
    fun paddleOcrVlNeedsAnEightGigabyteCardItKnowsOfInAComputerThatRunsItWell() {
        val rtx4060 = GraphicsDevice("NVIDIA GeForce RTX 4060", 8_188 * mib, discrete = true)
        assertEquals(ModelRecommendation.PictureReader(rtx4060), recommendModel(pc(memory = 15_600 * mib, threads = 12, rtx4060), true))
        val rx6600 = GraphicsDevice("AMD Radeon RX 6600", 8 * gib, discrete = true)
        assertEquals(ModelRecommendation.PictureReader(rx6600), recommendModel(pc(graphics = arrayOf(rx6600)), true))

        val sixGigabytes = GraphicsDevice("NVIDIA GeForce RTX 3060 Laptop GPU", 6_144 * mib, discrete = true)
        assertEquals(math(FormulaEngine.UniMerNetBase), recommendModel(pc(graphics = arrayOf(sixGigabytes)), true))
        assertEquals(math(FormulaEngine.UniMerNetBase), recommendModel(pc(graphics = arrayOf(rtx4080.copy(memoryBytes = null))), true))
        assertEquals(math(FormulaEngine.UniMerNetSmall), recommendModel(pc(memory = 7_700 * mib, threads = 12, rtx4060), true))
        assertEquals(math(FormulaEngine.UniMerNetSmall), recommendModel(pc(memory = 15_600 * mib, threads = 6, rtx4060), true))
    }

    /**
     * Integrated graphics are never PaddleOCR-VL's card, whatever share of memory they keep — a
     * Ryzen's can be set to 16 GB — and neither is a virtual machine's adapter.
     */
    @Test
    fun integratedGraphicsAndVirtualAdaptersAreNeverPaddleOcrVlsCard() {
        val bigShare = GraphicsDevice("AMD Radeon 780M Graphics", 16 * gib)
        val virtual = GraphicsDevice("Microsoft Basic Render Driver", 8 * gib, virtual = true, discrete = true)
        for (graphics in listOf(radeon610M, irisXe, bigShare, virtual)) {
            assertEquals(math(FormulaEngine.UniMerNetBase), recommendModel(pc(graphics = arrayOf(graphics)), true), graphics.name)
        }
    }

    /** Of two cards that qualify, PaddleOCR-VL is named on the one with the most memory. */
    @Test
    fun theCardNamedIsTheOneOfItsOwnWithTheMostMemory() {
        val rtx3070 = GraphicsDevice("NVIDIA GeForce RTX 3070", 8 * gib, discrete = true)
        assertEquals(ModelRecommendation.PictureReader(rtx4080), recommendModel(pc(graphics = arrayOf(rtx3070, radeon610M, rtx4080)), true))
        assertEquals(rtx4080, pc(graphics = arrayOf(rtx3070, rtx4080)).cardFor(PictureReaderModel.requirements.good))
        assertNull(pc(graphics = arrayOf(rtx4080)).cardFor(FormulaEngine.UniMerNetBase.requirements.good), "Math asks for no card")
    }

    /**
     * PaddleOCR-VL is offered for download only where the computer meets its minimum: a card of
     * its own with 6 GB, in a computer with 8 GB and four threads — never on integrated graphics
     * alone. A card that does not say how much memory it has is given the benefit of the doubt.
     */
    @Test
    fun paddleOcrVlIsOfferedOnlyWhereItRunsAtAll() {
        assertTrue(pictureReaderRunsOn(pc(graphics = arrayOf(radeon610M, rtx4080))))
        assertTrue(pictureReaderRunsOn(pc(memory = 7_700 * mib, threads = 4,
            GraphicsDevice("NVIDIA GeForce RTX 2060", 6 * gib, discrete = true))))
        assertTrue(pictureReaderRunsOn(pc(graphics = arrayOf(rtx4080.copy(memoryBytes = null)))))

        assertFalse(pictureReaderRunsOn(pc(graphics = arrayOf(radeon610M))))
        assertFalse(pictureReaderRunsOn(pc(memory = 15_400 * mib, threads = 8, irisXe)))
        assertFalse(pictureReaderRunsOn(pc(graphics = arrayOf(GraphicsDevice("AMD Radeon 780M Graphics", 16 * gib)))))
        assertFalse(pictureReaderRunsOn(pc()), "no graphics at all")
        assertFalse(pictureReaderRunsOn(pc(graphics = arrayOf(GraphicsDevice("NVIDIA GeForce GTX 1650", 4 * gib, discrete = true)))))
        assertFalse(pictureReaderRunsOn(pc(graphics = arrayOf(GraphicsDevice("VMware SVGA 3D", 32 * gib, virtual = true, discrete = true)))))
        assertFalse(pictureReaderRunsOn(pc(memory = 3_700 * mib, threads = 24, rtx4080)), "4 GB of memory")
        assertFalse(pictureReaderRunsOn(pc(threads = 2, graphics = arrayOf(rtx4080))), "two threads")
        assertFalse(pictureReaderRunsOn(HardwareReport(0L, ProcessorInfo(null, null, 0), emptyList())), "a failed reading")
    }

    /**
     * A graphics card of its own, which the graphics card switch warns without: any real card counts,
     * however small or whatever memory it says it has — a GT 710 on nouveau says none — while
     * graphics built into the processor, a virtual machine's adapter and no graphics at all do not.
     */
    @Test
    fun aCardOfItsOwnIsAnyRealCardNotBuiltInGraphics() {
        val gt710 = GraphicsDevice("NVIDIA GeForce GT 710", 2_048 * mib, discrete = true)
        assertTrue(pc(graphics = arrayOf(radeon610M, rtx4080)).hasCardOfItsOwn)
        assertTrue(pc(graphics = arrayOf(radeon610M, gt710)).hasCardOfItsOwn)
        assertTrue(pc(graphics = arrayOf(radeon610M, gt710.copy(memoryBytes = null))).hasCardOfItsOwn)

        assertFalse(pc(graphics = arrayOf(radeon610M)).hasCardOfItsOwn)
        assertFalse(pc(graphics = arrayOf(irisXe)).hasCardOfItsOwn)
        assertFalse(pc(graphics = arrayOf(GraphicsDevice("AMD Radeon 780M Graphics", 16 * gib))).hasCardOfItsOwn)
        assertFalse(pc(graphics = arrayOf(GraphicsDevice("VMware SVGA 3D", 8 * gib, virtual = true, discrete = true))).hasCardOfItsOwn)
        assertFalse(pc().hasCardOfItsOwn, "no graphics at all")
        assertFalse(HardwareReport(0L, ProcessorInfo(null, null, 0), emptyList()).hasCardOfItsOwn, "a failed reading")
    }

    /**
     * Sizes as sold: what a machine or card reports counts for its size when it is within 15% of
     * it — this desktop's 30.5 GB of 32, an 8 GB GeForce's 8188 MiB — and the next size down that is
     * sold does not.
     */
    @Test
    fun sizesCountAsSold() {
        assertTrue(pc(memory = 30_500 * mib).meets(MachineSpec(memoryGigabytes = 32, threads = 1)))
        assertTrue(pc(memory = 14 * gib).meets(MachineSpec(memoryGigabytes = 16, threads = 1)), "16 GB with 2 GB for graphics")
        assertFalse(pc(memory = 11_800 * mib).meets(MachineSpec(memoryGigabytes = 16, threads = 1)), "a 12 GB machine")
        assertTrue(pc(memory = 3_600 * mib).meets(MachineSpec(memoryGigabytes = 4, threads = 1)), "4 GB less what firmware keeps")
        assertFalse(pc(memory = 2_900 * mib).meets(MachineSpec(memoryGigabytes = 4, threads = 1)), "a 3 GB machine")
        val eightGigabyteCard = MachineSpec(memoryGigabytes = 1, threads = 1, graphicsGigabytes = 8)
        assertTrue(pc(graphics = arrayOf(GraphicsDevice("8 GB", 8_188 * mib, discrete = true))).meets(eightGigabyteCard))
        assertFalse(pc(graphics = arrayOf(GraphicsDevice("6 GB", 6_144 * mib, discrete = true))).meets(eightGigabyteCard))
    }

    /**
     * Each Math model's memory follows its measured peak: the minimum is the smallest of 4, 8 and
     * 16 GB that the peak is at most an eighth of, good the smallest it is at most a sixteenth of.
     * Four threads are ONNX Runtime's for a reading. Every model asks at least as much to run well
     * as to run at all.
     */
    @Test
    fun theRequirementsFollowTheModelsOwnFigures() {
        fun size(peak: Long, share: Int) = listOf(4, 8, 16).first { peak * share <= it * gib }
        for (engine in FormulaEngine.entries) {
            val (minimum, good) = engine.requirements
            assertEquals(size(engine.peakMemoryBytes, 8), minimum.memoryGigabytes, "$engine minimum")
            assertEquals(size(engine.peakMemoryBytes, 16), good.memoryGigabytes, "$engine good")
            assertTrue(minimum.threads >= if (engine == FormulaEngine.UniMerNetTiny) 2 else 4, "$engine threads")
            assertNull(minimum.graphicsGigabytes)
        }
        for (requirements in FormulaEngine.entries.map { it.requirements } + PictureReaderModel.requirements) {
            val (minimum, good) = requirements
            assertTrue(good.memoryGigabytes >= minimum.memoryGigabytes && good.threads >= minimum.threads, "$requirements")
        }
        val (minimum, good) = PictureReaderModel.requirements
        // The card holds the 5.4 GB peak at least, and an 8 GB card runs it well (as the dialog says).
        assertTrue(minimum.graphicsGigabytes!! * gib >= PictureReaderModel.PEAK_GRAPHICS_MEMORY_BYTES)
        assertEquals(8, good.graphicsGigabytes)
    }

    /**
     * More of anything never gets a smaller model: across memory, threads and graphics cards, a
     * computer with at least as much of each as another is recommended a model at least as large.
     */
    @Test
    fun moreHardwareNeverGetsASmallerModel() {
        val memories = listOf(2, 3, 4, 6, 8, 12, 16, 24, 32, 64).map { it * gib * 95 / 100 }
        val threads = listOf(1, 2, 3, 4, 6, 8, 12, 24)
        val cards = listOf<Long?>(null, 0L, 4 * gib, 6 * gib, 8 * gib, 12 * gib, 16 * gib)
        fun rank(recommendation: ModelRecommendation) = when (recommendation) {
            is ModelRecommendation.PictureReader -> 4
            is ModelRecommendation.Math -> listOf(FormulaEngine.UniMerNetTiny, FormulaEngine.UniMerNetSmall,
                FormulaEngine.UniMerNetBase).indexOf(recommendation.engine) + 1
        }
        fun computer(memory: Long, threads: Int, card: Long?) = pc(memory = memory, threads = threads,
            graphics = listOfNotNull(card?.let { GraphicsDevice("card", it.takeIf { size -> size > 0 }, discrete = true) }).toTypedArray())
        val ranks = buildMap {
            for (memory in memories) for (thread in threads) for (card in cards.indices) {
                put(Triple(memory, thread, card), rank(recommendModel(computer(memory, thread, cards[card]), true)))
            }
        }
        for ((key, rank) in ranks) {
            for ((other, otherRank) in ranks) {
                // A card of unknown memory (0) is not more than none; only known sizes order.
                val cardAtLeast = other.third == key.third || (key.third != 1 && other.third > key.third && other.third != 1)
                if (other.first >= key.first && other.second >= key.second && cardAtLeast) {
                    assertTrue(otherRank >= rank, "$other got $otherRank, less than $key's $rank")
                }
            }
        }
    }
}
