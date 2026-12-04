package com.vivenotes.ai

import ai.onnxruntime.OrtException
import com.vivenotes.diagnostics.DebugLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.Image
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * The engine on a graphics card it cannot tell from a real one. The accelerator is the app's, with a
 * verdict saved for this computer, but the card's provider adds nothing to a session, so a graph
 * said to be on the card runs on the processor; or the provider breaks the graph on purpose. What
 * is checked is which graph opens where, what a failure turns off and reads again, what a formula
 * leaves open, and the idle close. The real card is [GpuRecognitionContractTest]'s.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GpuRecognitionTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val events: MutableList<String> = Collections.synchronizedList(ArrayList())
    private val log = DebugLog(enabled = true) { events += it }
    private val timers = TestCoroutineScheduler()

    /** The accelerator with the WebGPU runtime "installed", and [verdict] for this computer, or none. */
    private inner class Card(
        verdict: GpuOutcome? = GpuOutcome.Faster,
        private val provider: GpuProviders = GpuProviders { _, _ -> },
        selfTest: GpuSelfTestRunner = object : GpuSelfTestRunner {
            override suspend fun test(library: File, adapter: Int): GpuSelfTestReport = error("no self-test was expected")
        },
    ) {
        val installs = MutableStateFlow<AiModelInstallState>(AiModelInstallState.Installed)

        @Volatile
        var library: File? = temporary.newFile()

        /** The user's switch. */
        @Volatile
        var enabled = true

        /** The adapter each session put on the card was given. */
        val sessions: MutableList<Int> = Collections.synchronizedList(ArrayList())
        val accelerator = GpuAccelerator(
            installs = installs,
            installedLibrary = { library },
            preferences = InMemoryAiModelPreferences(gpuVerdict = verdict?.let { outcome ->
                GpuVerdict(KEY, outcome, adapter = 0.takeIf { outcome == GpuOutcome.Faster }, device = "Test card")
            }),
            log = log,
            fingerprint = { FINGERPRINT },
            selfTest = selfTest,
            nameOf = { "Test card" },
            register = {
                GpuProviders { options, adapter ->
                    sessions += adapter
                    provider.addTo(options, adapter)
                }
            },
            dispatcher = Dispatchers.Default,
            enabled = { enabled },
        )
    }

    private fun engine(models: AiModelStore, card: Card?, formula: FormulaEngine = FormulaEngine.UniMerNetSmall) =
        OnnxInkRecognitionEngine(models, lanes = 1, formulaEngine = { formula }, log = log, inferenceThreads = 1,
            graphicsCard = card?.accelerator, cardTimer = StandardTestDispatcher(timers))

    @Test
    fun theOcrGraphsOpenOnTheAdoptedCardAndTheCtcReductionOnTheProcessor() = runBlocking {
        val models = settledStore()
        val expected = processorReading(models)
        val card = Card()
        val engine = engine(models, card)
        try {
            line().use { assertEquals(expected.line, engine.recognizeText(it)) }
            picture().use { assertEquals(expected.picture, engine.recognizeImageText(it)) }
        } finally {
            engine.close()
            card.accelerator.close()
            models.close()
        }
        assertEquals(1, count("opened Text session on Test card"), events.toString())
        assertEquals(1, count("opened Detect session on Test card"), events.toString())
        assertEquals(0, count("opened Text session") + count("opened Detect session"), events.toString())
        assertEquals(1, count("opened native CTC reduction session"))
        assertEquals(listOf(0, 0), card.sessions, "each session is given the verdict's adapter")
        assertEquals(1, count("WebGPU runtime registered"))
    }

    @Test
    fun aCardSlowerThanTheProcessorOrNoRuntimeLeavesEveryGraphOnTheProcessor() = runBlocking {
        val models = settledStore()
        val slower = Card(verdict = GpuOutcome.Slower)
        val deleted = Card().apply {
            library = null
            installs.value = AiModelInstallState.NotInstalled
        }
        try {
            for (card in listOf(slower, deleted)) {
                val engine = engine(models, card)
                try {
                    line().use { assertTrue(engine.recognizeText(it).text.contains("hello", ignoreCase = true)) }
                } finally {
                    engine.close()
                    card.accelerator.close()
                }
                assertEquals(emptyList(), card.sessions)
            }
        } finally {
            models.close()
        }
        assertEquals(2, count("opened Text session"), events.toString())
        assertFalse(events.any { "on Test card" in it }, events.toString())
        assertEquals(0, count("WebGPU runtime registered"))
    }

    /** The card is asked once: after it failed to open a graph, every graph opens on the processor. */
    @Test
    fun aGraphTheCardCannotOpenOpensOnTheProcessorAndTheCardStaysOff() = runBlocking {
        val models = settledStore()
        val expected = processorReading(models)
        val card = Card(provider = GpuProviders { _, _ -> throw OrtException("WebGPU device lost") })
        val engine = engine(models, card)
        try {
            line().use { assertEquals(expected.line, engine.recognizeText(it)) }
            picture().use { assertEquals(expected.picture, engine.recognizeImageText(it)) }
        } finally {
            engine.close()
            card.accelerator.close()
            models.close()
        }
        assertEquals(listOf(0), card.sessions)
        assertEquals(GpuAcceleration.Off("Text session"), card.accelerator.state.value)
        assertEquals(1, count("graphics card Text session failed: OrtException: WebGPU device lost"), events.toString())
        assertEquals(1, count("graphics card off until the app restarts"))
        assertEquals(1, count("opened Text session"))
        assertEquals(1, count("opened Detect session"))
        assertFalse(events.any { "on Test card" in it }, events.toString())
    }

    /**
     * A run the card fails is read again on the processor, and the card's graph closes once its lane
     * has left. The card's graphs take a width the line is not ([PINNED]), so they open and then fail.
     */
    @Test
    fun aLineTheCardFailsToReadIsReadAgainOnTheProcessor() = runBlocking {
        val models = settledStore()
        val expected = processorReading(models)
        val card = Card(provider = PINNED)
        val engine = engine(models, card)
        try {
            repeat(2) { line().use { assertEquals(expected.line, engine.recognizeText(it)) } }
        } finally {
            engine.close()
            card.accelerator.close()
            models.close()
        }
        assertEquals(GpuAcceleration.Off("Text run"), card.accelerator.state.value)
        assertTrue(events.single { "graphics card Text run failed: OrtException: " in it }.contains("invalid dimensions"))
        assertEquals(
            listOf("opened Text session on Test card", "graphics card Text run failed", "graphics card off until the app restarts",
                "opened Text session", "closed Text session"),
            sessionEvents().dropLast(1),
            events.toString(),
        )
        assertEquals(listOf(0), card.sessions)
    }

    /** The detector failing on the card: the picture is read on the processor, recognizer and all. */
    @Test
    fun aPictureWhoseLinesTheCardFailsToFindIsReadOnTheProcessor() = runBlocking {
        val models = settledStore()
        val expected = processorReading(models)
        val card = Card(provider = PINNED)
        val engine = engine(models, card)
        try {
            picture().use { assertEquals(expected.picture, engine.recognizeImageText(it)) }
        } finally {
            engine.close()
            card.accelerator.close()
            models.close()
        }
        assertEquals(GpuAcceleration.Off("Detect run"), card.accelerator.state.value)
        assertEquals(
            listOf("opened Detect session on Test card", "graphics card Detect run failed", "graphics card off until the app restarts",
                "opened Detect session", "closed Detect session", "opened Text session"),
            sessionEvents().take(6),
            events.toString(),
        )
    }

    /** Ten minutes from the last use, not the first; the next reading opens the graph on the card again. */
    @Test
    fun theCardsGraphsCloseAfterTenMinutesUnusedAndOpenThereAgain() = runBlocking {
        val models = settledStore()
        val card = Card()
        val engine = engine(models, card)
        try {
            read(engine)
            idle(OnnxInkRecognitionEngine.CARD_IDLE - 1.milliseconds)
            read(engine)
            idle(OnnxInkRecognitionEngine.CARD_IDLE - 1.milliseconds)
            assertEquals(0, count("closed Text session"), "the second reading did not start the wait again")
            idle(1.milliseconds)
            assertEquals(1, count("graphics card unused for 10 minutes"), events.toString())
            assertEquals(1, count("closed Text session"))
            assertEquals(1, count("closed native CTC reduction session"))
            read(engine)
            assertEquals(2, count("opened Text session on Test card"))
        } finally {
            engine.close()
            card.accelerator.close()
            models.close()
        }
        assertEquals(0, count("opened Text session"))
    }

    /** The processor's graphs stay as they always have: no wait closes them. */
    @Test
    fun theProcessorsGraphsHaveNoIdleClose() = runBlocking {
        val models = settledStore()
        val engine = engine(models, card = null)
        try {
            read(engine)
            idle(OnnxInkRecognitionEngine.CARD_IDLE * 3)
            assertEquals(0, count("closed Text session"))
        } finally {
            engine.close()
            models.close()
        }
        assertEquals(1, count("closed Text session"))
    }

    /** While the card is tested the processor reads; the first reading after the verdict moves the graph. */
    @Test
    fun aGraphOpenedWhileTheCardWasTestedMovesToItOnceAdopted() = runBlocking {
        val models = settledStore()
        val verdict = CompletableDeferred<Unit>()
        val tested: MutableList<Int> = Collections.synchronizedList(ArrayList())
        val card = Card(verdict = null, selfTest = object : GpuSelfTestRunner {
            override suspend fun test(library: File, adapter: Int): GpuSelfTestReport {
                tested += adapter
                verdict.await()
                return GpuSelfTestReport(adapter, mapOf(0 to GpuCandidate(0x10de, 0x2702, discrete = true, pciSlot = "0000:01:00.0")),
                    processorMillis = 44.9, graphicsMillis = 5.6, firstRunMillis = 46.0, difference = 1e-6)
            }
        })
        val engine = engine(models, card)
        try {
            read(engine)
            verdict.complete(Unit)
            withTimeout(10_000) { card.accelerator.state.first { it is GpuAcceleration.Tested } }
            read(engine)
            read(engine)
        } finally {
            engine.close()
            card.accelerator.close()
            models.close()
        }
        assertEquals(List(GPU_SELF_TEST_PROCESSES) { 0 }, tested, "the card adopted after passing in each of its processes")
        assertEquals(listOf("opened Text session", "opened Text session on Test card", "closed Text session"),
            sessionEvents().filter { "Text session" in it }.dropLast(1), events.toString())
        assertEquals(listOf(0), card.sessions)
    }

    @Test
    fun deletingTheRuntimeMovesTheGraphsBackToTheProcessor() = runBlocking {
        val models = settledStore()
        val card = Card()
        val engine = engine(models, card)
        try {
            read(engine)
            card.library = null
            card.installs.value = AiModelInstallState.NotInstalled
            withTimeout(10_000) { card.accelerator.state.first { it == GpuAcceleration.NotInstalled } }
            read(engine)
        } finally {
            engine.close()
            card.accelerator.close()
            models.close()
        }
        assertEquals(listOf("opened Text session on Test card", "opened Text session", "closed Text session"),
            sessionEvents().filter { "Text session" in it }.dropLast(1), events.toString())
    }

    /** The user's switch: off, the card's graphs move to the processor at their next use; on, back again. */
    @Test
    fun turningTheCardOffAndOnMovesTheGraphsAtTheirNextUse() = runBlocking {
        val models = settledStore()
        val card = Card()
        val engine = engine(models, card)
        try {
            read(engine)
            card.enabled = false
            read(engine)
            card.enabled = true
            read(engine)
        } finally {
            engine.close()
            card.accelerator.close()
            models.close()
        }
        assertEquals(listOf("opened Text session on Test card", "opened Text session", "closed Text session",
            "opened Text session on Test card", "closed Text session"),
            sessionEvents().filter { "Text session" in it }.dropLast(1), events.toString())
        assertEquals(listOf(0, 0), card.sessions)
        assertEquals(1, count("WebGPU runtime registered"), "registered once")
    }

    /**
     * A formula leaves the card's graphs open: they hold the card's memory, and reopening one
     * compiles its shaders again. On the processor it still closes them, and on either, OCR still
     * closes the formula model. Needs UniMERNet Small in the development profile.
     */
    @Test
    fun aFormulaLeavesTheCardsGraphsOpenAndStillClosesTheProcessors() = runBlocking {
        val models = seededStore(AiModelStore.slot(FormulaEngine.UniMerNetSmall) to AiModelCatalog.formulaArtifacts(FormulaEngine.UniMerNetSmall))
        assumeTrue("UniMERNet Small is not installed in the development profile", models != null)
        val formula = textImage(900, 180, 112f, listOf(Triple("x² + y² = z²", 24f, 130f)))
        try {
            for (card in listOf(Card(), null)) {
                events.clear()
                val engine = engine(models!!, card)
                try {
                    read(engine)
                    assertTrue(engine.recognizeFormula(formula).latex.isNotBlank())
                    assertEquals(if (card != null) 0 else 1, count("closed Text session"), "$card: $events")
                    read(engine)
                    assertFalse(engine.formulaModelOpen, "OCR left the formula model open")
                    assertEquals(if (card != null) 1 else 2, events.count { "opened Text session" in it }, events.toString())
                } finally {
                    engine.close()
                    card?.accelerator?.close()
                }
            }
        } finally {
            formula.close()
            models?.close()
        }
    }

    /** The layout graph rides with the OCR graphs, onto the card. Needs PP-DocLayoutV3 in the development profile. */
    @Test
    fun theLayoutGraphOpensOnTheCardToo() = runBlocking {
        val models = seededStore(AiModelStore.PICTURE_LAYOUT_SLOT to AiModelCatalog.pictureLayoutArtifacts)
        assumeTrue("no layout model in the development profile", models != null)
        val card = Card()
        val reference = OnnxInkRecognitionEngine(models!!, lanes = 1, inferenceThreads = 1)
        val engine = engine(models, card)
        try {
            picture().use { picture ->
                val expected = reference.detectLayout(picture)
                assertEquals(expected, engine.detectLayout(picture))
            }
        } finally {
            reference.close()
            engine.close()
            card.accelerator.close()
            models.close()
        }
        assertEquals(1, count("opened Layout session on Test card"), events.toString())
    }

    private class Reading(val line: TextRecognitionResult, val picture: ImageTextResult)

    /** What the processor reads in [line] and [picture], on an engine of its own that logs nothing here. */
    private suspend fun processorReading(models: AiModelStore): Reading {
        val engine = OnnxInkRecognitionEngine(models, lanes = 1, inferenceThreads = 1)
        try {
            val line = line().use { engine.recognizeText(it) }
            assertTrue(line.text.contains("hello", ignoreCase = true), line.text)
            val picture = picture().use { engine.recognizeImageText(it) }
            assertEquals(3, picture.lines.size, picture.text)
            return Reading(line, picture)
        } finally {
            engine.close()
        }
    }

    private suspend fun read(engine: OnnxInkRecognitionEngine) {
        val read = line().use { withTimeout(30_000) { engine.recognizeText(it) } }
        assertTrue(read.text.contains("hello", ignoreCase = true), read.text)
    }

    /** Lets [time] pass for the card's idle wait. */
    private fun idle(time: Duration) {
        timers.advanceTimeBy(time)
        timers.runCurrent()
    }

    private fun count(event: String) = events.count { it.endsWith("[ai] $event") }

    /** The opening, closing and failing of sessions and of the card, in order, without their details. */
    private fun sessionEvents(): List<String> = events.map { it.substringAfter("[ai] ") }
        .filter { it.startsWith("opened ") || it.startsWith("closed ") || it.startsWith("graphics card ") }
        .filterNot { "CTC reduction" in it }
        .map { it.substringBefore(" failed:").let { event -> if (event != it) "$event failed" else it } }

    private fun line(): Image = textImage(320, 64, 44f, listOf(Triple("hello", 16f, 48f)))

    private fun picture(): Image = textImage(760, 340, 48f,
        listOf("Release notes", "Search covers pictures", "Known issue").mapIndexed { index, line -> Triple(line, 32f, 80f + index * 96f) })

    private suspend fun settledStore(root: File = temporary.newFolder(AiModelStore.DIRECTORY)): AiModelStore {
        val store = AiModelStore(root)
        withTimeout(60_000) {
            store.state.first { state ->
                state.handwritingText !is AiModelInstallState.Verifying &&
                    state.pictureLayout !is AiModelInstallState.Verifying &&
                    FormulaEngine.entries.none { state.formula(it) is AiModelInstallState.Verifying }
            }
        }
        return store
    }

    /** A store holding the development profile's [packages], linked in; null when it lacks one. */
    private suspend fun seededStore(vararg packages: Pair<String, List<ModelArtifact>>): AiModelStore? {
        val profile = System.getProperty("vivenotes.test.formulaModels")?.let(::File) ?: return null
        val root = temporary.newFolder()
        for ((slot, artifacts) in packages) {
            for (artifact in artifacts) {
                val seed = File(profile, "$slot/${artifact.fileName}").takeIf { it.length() == artifact.bytes } ?: return null
                val target = File(root, "$slot/${artifact.fileName}").apply { parentFile.mkdirs() }.toPath()
                runCatching { Files.createLink(target, seed.toPath()) }.getOrElse { Files.copy(seed.toPath(), target) }
            }
        }
        return settledStore(root)
    }

    private companion object {
        const val FINGERPRINT = "this computer"
        val KEY = MessageDigest.getInstance("SHA-256").digest(FINGERPRINT.encodeToByteArray()).hex()

        /**
         * A card whose graphs open and then fail every run: the recognizer's width and the
         * detector's height (both `DynamicDimension.1` in the bundled exports) are pinned to a size
         * no reading here has.
         */
        val PINNED = GpuProviders { options, _ -> options.setSymbolicDimensionValue("DynamicDimension.1", 4096) }
    }
}
