package com.vivenotes.ai

import com.vivenotes.localization.Strings
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtLoggingLevel
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import com.vivenotes.diagnostics.DebugLog
import com.vivenotes.model.ocr.CtcDecoder
import com.vivenotes.model.ocr.CtcReading
import com.vivenotes.model.ocr.TextDetection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.IdentityHashMap
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

data class TextRecognitionResult(
    val text: String,
    val confidence: Float,
    /** Fractions along the raster for each boundary of trimmed text. */
    val edges: List<Float> = emptyList(),
    /** One score per UTF-16 unit of the original text. */
    val scores: List<Float> = emptyList(),
)
data class FormulaRecognitionResult(val latex: String)

/**
 * The app's single recognition boundary — every model it owns is reached through here. Android's
 * `ai/InkRecognitionEngine.kt`, reading Skia images where Android reads bitmaps.
 *
 * One boundary rather than several, because the implementation owns the ONNX sessions, and two
 * owners would mean two copies of the same graph competing for the same cores.
 */
interface InkRecognitionEngine {
    /**
     * How many recognitions run at once. Background callers fan out a little wider than this, so
     * the next image is being prepared while these are in the graph — and no wider, since a caller
     * past that only waits, holding its image.
     */
    val parallelism: Int get() = 1

    /** Reads an image that is already **one line** of text. */
    suspend fun recognizeText(image: Image): TextRecognitionResult
    suspend fun recognizeFormula(image: Image): FormulaRecognitionResult

    /**
     * Reads every line of text in a whole picture — detection followed by recognition.
     *
     * Distinct from [recognizeText]: handing a screenshot to that method returns nothing usable,
     * because it squeezes the whole picture into a 48-pixel strip.
     */
    suspend fun recognizeImageText(image: Image): ImageTextResult

    /**
     * Loads the selected formula model now and keeps it loaded until the caller is cancelled — for
     * a screen whose next request is a formula. Without it, any text recognition after a formula
     * closes the model again, and the next formula pays the load a second time.
     */
    suspend fun keepFormulaModelLoaded(): Nothing = awaitCancellation()
}

/**
 * Offline PP-OCRv6 Small and formula inference through ONNX Runtime's JVM package, the same `ai.onnxruntime`
 * API Android's `onnxruntime-android` exposes. Formulas go to PP-FormulaNet-S or a UniMERNet variant,
 * whichever [formulaEngine] names; it is asked on every formula rather than fixed, so a test can
 * name its model outright.
 *
 * **Inference runs in [parallelism] lanes, and the work around it runs beside them.** An OCR `run`
 * holds one lane, and the OCR sessions are shared between lanes — `OrtSession.run` is thread-safe,
 * so a second lane costs one more set of activations, not a second copy of the graph. A formula
 * model holds every lane, because opening it closes the OCR sessions and it is over 100 MB on its
 * own. Preprocessing, detection post-processing, crops and decoding hold no lane.
 *
 * **The OCR and layout graphs run on the graphics card once [graphicsCard] has adopted it**: the
 * WebGPU runtime is installed and the card's self-test found it faster here ([GpuAccelerator]).
 * The formula models and the CTC reduction stay on the processor. Whatever fails on the card turns
 * it off for the rest of the run, and the same request runs on the processor, so the card never
 * fails a reading. The card's graphs close after [cardIdle] unused, since they hold its memory.
 */
class OnnxInkRecognitionEngine(
    private val models: AiModelStore,
    private val inferenceDispatcher: CoroutineDispatcher = Dispatchers.Default,
    lanes: Int = defaultInferenceLanes(),
    private val formulaEngine: () -> FormulaEngine = { models.state.value.formulaEngine },
    private val log: DebugLog = DebugLog(),
    private val inferenceThreads: Int = INFERENCE_THREADS,
    /** The graphics card the OCR and layout graphs may run on; null keeps every graph on the processor. */
    private val graphicsCard: GpuAccelerator? = null,
    /** How long the card's graphs stay open unused. */
    private val cardIdle: Duration = CARD_IDLE,
    /** Where that wait runs. */
    cardTimer: CoroutineDispatcher = Dispatchers.Default,
) : InkRecognitionEngine, Closeable {
    private val environment by lazy {
        OrtEnvironment.getEnvironment().also {
            log.event("ai") { "native recognition runtime prepared" }
        }
    }

    override val parallelism: Int = lanes.coerceAtLeast(1)

    private val lanePermits = Semaphore(parallelism)

    /** Serializes a formula model's claim on every lane, so two claims cannot each end up holding half. */
    private val exclusive = Mutex()
    private val sessions = mutableMapOf<ModelKind, OrtSession>()
    private var closed = false
    private var activeSessionUses = 0
    private val textDecoderDelegate = lazy {
        NativeCtcDecoder(environment, NativeCtcReduction.DEFAULT_THREADS, log) {
            synchronized(sessions) {
                check(!closed) { "Recognition engine is closed" }
                NativeCtcReduction.create(environment)
            }
        }
    }
    private val textDecoder get() = textDecoderDelegate.value

    /** Callers inside [keepFormulaModelLoaded]. Guarded by [sessions], under which [session] reads it. */
    private var formulaHolds = 0

    /** The sessions open on the graphics card, in use or retired, and the card each is on. Guarded by [sessions]. */
    private val onCard = IdentityHashMap<OrtSession, GpuDevice>()

    /**
     * Sessions taken out of use while a lane may still be running them, as a graph moves between the
     * card and the processor; closed once no lane holds a session. Guarded by [sessions].
     */
    private val retired = ArrayList<Pair<ModelKind, OrtSession>>()

    /** Runs the wait after which the card's graphs close. */
    private val timers = CoroutineScope(SupervisorJob() + cardTimer)
    private var cardIdleClose: Job? = null

    override suspend fun recognizeText(image: Image): TextRecognitionResult =
        withContext(inferenceDispatcher) {
            val line = readLine(image)
            val reading = line.reading
            TextRecognitionResult(reading.text, reading.confidence,
                reading.edges(line.columnShare, line.lineShare).asList(), reading.characterScores)
        }

    override suspend fun recognizeFormula(image: Image): FormulaRecognitionResult =
        when (val selected = formulaEngine()) {
            FormulaEngine.FormulaNetS -> recognizeWithFormulaNet(image)
            FormulaEngine.UniMerNetTiny, FormulaEngine.UniMerNetSmall, FormulaEngine.UniMerNetBase ->
                recognizeWithUniMerNet(image, selected)
        }

    /**
     * Ending the hold closes nothing. The model stays open until something else is used — the
     * first OCR line after it, under [session]'s rule — exactly as it does after a formula.
     */
    override suspend fun keepFormulaModelLoaded(): Nothing {
        synchronized(sessions) {
            check(!closed) { "Recognition engine is closed" }
            formulaHolds++
        }
        try {
            loadFormulaModel()
            awaitCancellation()
        } finally {
            synchronized(sessions) { formulaHolds-- }
        }
    }

    /**
     * Opens the selected formula model's graphs, holding every lane as a formula run does.
     *
     * Best effort: a model that will not open fails the formula that needs it, where the error is
     * shown, rather than the screen that only wanted it ready.
     */
    private suspend fun loadFormulaModel() {
        val kinds = ModelKind.formulaGraphs(formulaEngine())
        try {
            withContext(inferenceDispatcher) { everyLane { kinds.forEach { session(it) } } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.failure("ai", "formula model preload", e)
        }
    }

    /** Whether a formula model's graphs are open. For tests of [session]'s rule. */
    internal val formulaModelOpen: Boolean
        get() = synchronized(sessions) { sessions.keys.any { it.family != ModelFamily.Ocr } }

    private suspend fun recognizeWithFormulaNet(image: Image): FormulaRecognitionResult =
        withContext(inferenceDispatcher) {
            val files = models.installedFormulaFiles() ?: error(Strings.pp_formulanet_s_is_not_installed)
            val input = preprocessFormula(image)
            val ids = everyLane {
                val session = session(ModelKind.Formula)
                OnnxTensor.createTensor(
                    environment,
                    FloatBuffer.wrap(input),
                    longArrayOf(1, 1, FORMULA_SIZE.toLong(), FORMULA_SIZE.toLong()),
                ).use { tensor ->
                    session.run(mapOf(session.inputNames.first() to tensor)).use { output ->
                        @Suppress("UNCHECKED_CAST")
                        (output[0].value as Array<LongArray>)[0].toList()
                    }
                }
            }
            FormulaRecognitionResult(latex = FormulaTokenizerDecoder.decode(files.tokenizer, ids))
        }

    private suspend fun recognizeWithUniMerNet(image: Image, selected: FormulaEngine): FormulaRecognitionResult =
        withContext(inferenceDispatcher) {
            val files = models.installedUniMerNetFiles(selected) ?: error(Strings.value_is_not_installed(selected.displayName))
            val input = preprocessUniMerNet(image)
            val ids = everyLane { decodeUniMerNet(input, selected) }
            FormulaRecognitionResult(latex = FormulaTokenizerDecoder.decode(files.tokenizer, ids))
        }

    /**
     * Greedy decoding over one UniMERNet variant's two graphs, with the decoder's cache carried by hand.
     *
     * FormulaNet-S's export has the generation loop inside its graph. This one does not, so the loop
     * is here. The encoder runs once. Each decoder step takes the last token and the self-attention
     * cache, and returns the next token and the cache one longer. The cache stays in native memory
     * throughout: a result's output tensors go straight back in as the next step's inputs, and a
     * result is closed only once the step after it has finished reading it.
     *
     * The cache shapes come from the graph, with its one dynamic axis, the prefix length, set to
     * zero for the first step. Keys are half as wide as values in this decoder.
     */
    private fun decodeUniMerNet(pixels: FloatArray, selected: FormulaEngine): List<Long> {
        val (encoderKind, decoderKind) = ModelKind.formulaGraphs(selected)
        val encoder = session(encoderKind)
        val decoder = session(decoderKind)
        val ids = ArrayList<Long>()
        OnnxTensor.createTensor(
            environment,
            FloatBuffer.wrap(pixels),
            longArrayOf(1, 1, UNIMERNET_HEIGHT.toLong(), UNIMERNET_WIDTH.toLong()),
        ).use { image ->
            encoder.run(mapOf(UNIMERNET_PIXELS to image)).use { encoded ->
                val memory = encoded[0] as OnnxTensor
                val emptyKeys = emptyCache(decoder, UNIMERNET_PAST_KEYS)
                val emptyValues = emptyCache(decoder, UNIMERNET_PAST_VALUES)
                var keys = emptyKeys
                var values = emptyValues
                var previous: OrtSession.Result? = null
                var token = UNIMERNET_START_TOKEN
                try {
                    repeat(UNIMERNET_MAX_TOKENS) {
                        val step = OnnxTensor.createTensor(
                            environment,
                            LongBuffer.wrap(longArrayOf(token)),
                            longArrayOf(1, 1),
                        ).use { tokenTensor ->
                            decoder.run(
                                mapOf(
                                    UNIMERNET_TOKEN to tokenTensor,
                                    UNIMERNET_MEMORY to memory,
                                    UNIMERNET_PAST_KEYS to keys,
                                    UNIMERNET_PAST_VALUES to values,
                                ),
                            )
                        }
                        previous?.close()
                        previous = step
                        token = (step[0].value as LongArray)[0]
                        if (token == UNIMERNET_END_TOKEN) return ids
                        ids += token
                        keys = step[1] as OnnxTensor
                        values = step[2] as OnnxTensor
                    }
                } finally {
                    previous?.close()
                    emptyKeys.close()
                    emptyValues.close()
                }
            }
        }
        return ids
    }

    private fun emptyCache(decoder: OrtSession, input: String): OnnxTensor {
        val info = decoder.inputInfo.getValue(input).info as TensorInfo
        val shape = info.shape.map { if (it < 0) 0L else it }.toLongArray()
        return OnnxTensor.createTensor(environment, FloatBuffer.allocate(0), shape)
    }

    /**
     * Detection, then every line recognized side by side.
     *
     * One line per `run`, not a batch. The recognizer takes a fixed-width tensor, so a batch has to
     * be padded to its widest member, and a picture mixes a 46-pixel crop with a 940-pixel one.
     * Measured over real crops on Android, six-wide batches are 30% slower than one at a time and
     * sixteen-wide are 2.2× slower.
     */
    override suspend fun recognizeImageText(image: Image): ImageTextResult =
        withContext(inferenceDispatcher) {
            val quads = detectQuads(image)
            if (quads.isEmpty()) return@withContext ImageTextResult.Empty

            // Bounds the strips alive at once: a picture with two hundred lines would otherwise crop
            // all two hundred before the first reached the graph.
            val inFlight = Semaphore(parallelism * 2)
            val lines = coroutineScope {
                quads.map { quad ->
                    async {
                        inFlight.withPermit {
                            // A cancelled pass has to stop between lines rather than after the last.
                            ensureActive()
                            val strip = cropQuad(image, quad) ?: return@withPermit null
                            val line = try {
                                readLine(strip)
                            } finally {
                                strip.close()
                            }
                            val reading = line.reading
                            val text = reading.text.trim()
                            if (isSearchableReading(text) && reading.confidence >= MIN_LINE_CONFIDENCE) {
                                ImageTextLine(text, reading.confidence, quad.corners,
                                    reading.edges(line.columnShare, line.lineShare).asList())
                            } else {
                                null
                            }
                        }
                    }
                }.awaitAll().filterNotNull()
            }
            if (lines.isEmpty()) return@withContext ImageTextResult.Empty
            ImageTextResult(
                lines = TextDetection.readingOrder(lines) { line ->
                    TextDetection.Quad(line.corners, line.confidence)
                },
                meanConfidence = lines.map { it.confidence }.average().toFloat(),
            )
        }

    /**
     * The detector's lines in [image], in its own pixels and in no particular order.
     *
     * Detection runs on the aligned, side-limited copy; the quads are scaled back to the picture at
     * the size it actually is, which is where the resolution the recognizer needs is.
     */
    private suspend fun detectQuads(image: Image): List<TextDetection.Quad> {
        val input = preprocessDetection(image, channelOrder = DetectionChannelOrder.Bgr)
        val probability = inLane {
            val detector = session(ModelKind.Detect)
            OnnxTensor.createTensor(
                environment,
                FloatBuffer.wrap(input.values),
                longArrayOf(1, 3, input.height.toLong(), input.width.toLong()),
            ).use { tensor ->
                run(ModelKind.Detect, detector, mapOf(detector.inputNames.first() to tensor)).use { output ->
                    ownedFloatArray((output[0] as OnnxTensor).floatBuffer, input.width * input.height)
                }
            }
        }
        val scaleX = image.width.toFloat() / input.width
        val scaleY = image.height.toFloat() / input.height
        return ppOcrV6SmallQuads(probability, input.width, input.height).map { it.scaled(scaleX, scaleY) }
    }

    /** Convert to text's lines: every one the detector finds in [image], in its pixels. */
    suspend fun detectTextLines(image: Image): List<TextDetection.Quad> =
        withContext(inferenceDispatcher) { detectQuads(image) }

    /**
     * [quads] of [image] read side by side in the lanes, each with its trimmed text, confidence and
     * character edges; null where no strip could be cut. Nothing is filtered: a formula reads as
     * nonsense with low confidence, and that nonsense is what tells it from words. [onRead] runs once
     * per quad, on whichever thread read it.
     */
    suspend fun readTextLines(
        image: Image,
        quads: List<TextDetection.Quad>,
        onRead: () -> Unit = {},
    ): List<com.vivenotes.picturereading.LineText?> = withContext(inferenceDispatcher) {
        val inFlight = Semaphore(parallelism * 2)
        coroutineScope {
            quads.map { quad ->
                async {
                    inFlight.withPermit {
                        ensureActive()
                        val strip = cropQuad(image, quad)
                        if (strip == null) {
                            onRead()
                            return@withPermit null
                        }
                        val line = try {
                            readLine(strip)
                        } finally {
                            strip.close()
                        }
                        onRead()
                        val reading = line.reading
                        com.vivenotes.picturereading.LineText(reading.text.trim(), reading.confidence,
                            reading.edges(line.columnShare, line.lineShare))
                    }
                }
            }.awaitAll()
        }
    }

    /**
     * PP-DocLayoutV3's rows for [image] — class, score, box in [image]'s pixels and reading rank for
     * each of its 300 queries — or null when the layout model is not installed.
     *
     * The graph is the official export with its post-processing inside: it takes the 800-square RGB
     * picture scaled to [0, 1] with no mean or deviation, the size it was given, and the scale back
     * to the source, and returns boxes already in source pixels.
     */
    suspend fun detectLayout(image: Image): List<com.vivenotes.picturereading.LayoutDetection>? =
        withContext(inferenceDispatcher) {
            models.installedPictureLayoutFile() ?: return@withContext null
            val pixels = preprocessLayout(image)
            inLane {
                val session = session(ModelKind.Layout)
                OnnxTensor.createTensor(environment, FloatBuffer.wrap(floatArrayOf(LAYOUT_SIZE.toFloat(), LAYOUT_SIZE.toFloat())),
                    longArrayOf(1, 2)).use { shape ->
                    OnnxTensor.createTensor(environment, FloatBuffer.wrap(pixels),
                        longArrayOf(1, 3, LAYOUT_SIZE.toLong(), LAYOUT_SIZE.toLong())).use { picture ->
                        OnnxTensor.createTensor(environment, FloatBuffer.wrap(floatArrayOf(LAYOUT_SIZE.toFloat() / image.height,
                            LAYOUT_SIZE.toFloat() / image.width)), longArrayOf(1, 2)).use { scale ->
                            run(ModelKind.Layout, session, mapOf(LAYOUT_SHAPE to shape, LAYOUT_IMAGE to picture, LAYOUT_SCALE to scale)).use { output ->
                                decodeLayoutRows((output[0] as OnnxTensor).floatBuffer)
                            }
                        }
                    }
                }
            }
        }

    override fun close() {
        synchronized(sessions) {
            if (closed) return
            closed = true
            cardIdleClose?.cancel()
            if (activeSessionUses == 0) closeSessions()
        }
        timers.cancel()
    }

    /** Called under [sessions], after the final native use has released its output tensors. */
    private fun closeSessions() {
        val resident = sessions.toMap()
        sessions.clear()
        var failure: Exception? = null
        fun release(block: () -> Unit) {
            try {
                block()
            } catch (error: Exception) {
                if (failure == null) failure = error else failure!!.addSuppressed(error)
            }
        }
        release { closeTextDecoder() }
        release { closeRetired() }
        resident.forEach { (kind, session) -> release {
            session.close()
            log.event("ai") { "closed ${kind.name} session" }
        } }
        onCard.clear()
        failure?.let { throw it }
    }

    private fun closeTextDecoder() {
        if (textDecoderDelegate.isInitialized()) textDecoderDelegate.value.close()
    }

    private inline fun <T> usingSessions(block: () -> T): T {
        synchronized(sessions) {
            check(!closed) { "Recognition engine is closed" }
            activeSessionUses++
        }
        try {
            return block()
        } finally {
            synchronized(sessions) {
                activeSessionUses--
                if (activeSessionUses == 0) {
                    if (closed) {
                        closeSessions()
                    } else {
                        closeRetired()
                        closeCardWhenIdle()
                    }
                }
            }
        }
    }

    /** Reduce native logits before releasing the lane so queued crops retain only their text. */
    private class LineReading(val reading: CtcReading, val columnShare: Float, val lineShare: Float)

    private suspend fun readLine(image: Image): LineReading {
        val input = preprocessText(image)
        return inLane {
            val session = session(ModelKind.Text)
            OnnxTensor.createTensor(
                environment,
                FloatBuffer.wrap(input.values),
                longArrayOf(1, 3, TEXT_HEIGHT.toLong(), input.width.toLong()),
            ).use { tensor ->
                run(ModelKind.Text, session, mapOf(session.inputNames.first() to tensor)).use { output ->
                    val logits = output[0] as OnnxTensor
                    LineReading(textDecoder.decodeReading(logits, textCharacters),
                        input.width.toFloat() / logits.info.shape[1].coerceAtLeast(1) / input.contentWidth,
                        TEXT_HEIGHT.toFloat() / input.contentWidth)
                }
            }
        }
    }

    /** Runs [block] holding one inference lane. Every OCR `run` goes through here. */
    private suspend inline fun <T> inLane(block: () -> T): T = lanePermits.withPermit { usingSessions(block) }

    /**
     * Runs [block] holding every lane, for a formula model.
     *
     * Taken one permit at a time behind [exclusive]. The semaphore is fair, so an OCR line asking
     * after this started queues behind it rather than starving it. Counted, so a cancellation
     * halfway through the claim gives back exactly what it took.
     */
    private suspend fun <T> everyLane(block: () -> T): T {
        var held = 0
        try {
            exclusive.withLock {
                while (held < parallelism) {
                    lanePermits.acquire()
                    held++
                }
            }
            return usingSessions(block)
        } finally {
            repeat(held) { lanePermits.release() }
        }
    }

    /**
     * The session for [kind], opening it if this is the first ask. Called only while holding a lane.
     *
     * **Detection and recognition stay resident together; a formula model stays exclusive.** The
     * two OCR graphs are about 31 MB between them and are kept; the formula models are the reason a rule
     * exists at all, so they evict and are evicted. The rule is by [ModelKind.family]: using a graph
     * closes every graph of another family.
     *
     * Eviction never closes a session in use: a formula model runs holding every lane, so no OCR
     * `run` is in flight when it evicts them, and an OCR lane evicting a formula model means it is
     * not running.
     *
     * **While [keepFormulaModelLoaded] holds, OCR and the formula model leave each other open**, so
     * text can be read without costing the next formula its model. The two formula models still
     * close each other. Applied on every use, not only on opening, so a model the hold kept open is
     * closed by the first OCR line after the hold ends.
     *
     * **A graph on the graphics card is not evicted.** It holds the card's memory rather than the
     * processor's, and reopening it compiles its shaders again, so it stays until [cardIdle] passes
     * unused, the card fails or is deleted, or the engine closes. Whether an OCR graph belongs on the
     * card is asked on every use, so one opened on the processor before the card's self-test had
     * finished moves to the card, and one on a card turned off or deleted moves back. The move
     * retires the old session, which closes once no lane is running it.
     */
    private fun session(kind: ModelKind): OrtSession = synchronized(sessions) {
        check(!closed) { "Recognition engine is closed" }
        sessions.keys.filter { closes(kind, it) }.forEach { resident ->
            if (resident == ModelKind.Text) closeTextDecoder()
            sessions.remove(resident)?.close()
            log.event("ai") { "closed ${resident.name} session" }
        }
        val card = if (kind.family == ModelFamily.Ocr) graphicsCard?.device() else null
        val resident = sessions[kind]
        if (resident != null && (resident in onCard) == (card != null)) return@synchronized resident
        if (resident != null) retire(kind)
        open(kind, card)
    }

    /** Whether using a [kind] graph closes an open [resident] one — the rule on [session]. */
    private fun closes(kind: ModelKind, resident: ModelKind): Boolean {
        if (kind.family == resident.family) return false
        if (sessions[resident]?.let(onCard::containsKey) == true) return false
        val ocrAndFormula = kind.family == ModelFamily.Ocr || resident.family == ModelFamily.Ocr
        return !(ocrAndFormula && formulaHolds > 0)
    }

    /**
     * Opens [kind]'s graph on [card], or on the processor. A graph the card cannot open turns the card
     * off for the rest of the run, and opens on the processor instead.
     */
    private fun open(kind: ModelKind, card: GpuDevice?): OrtSession {
        // Only reached on the inference worker, under session admission and the sessions lock. The
        // model is found first: one that is not installed is no failure of the card's.
        val graph = graph(kind)
        if (card != null) {
            try {
                return graph(card).also { opened ->
                    sessions[kind] = opened
                    onCard[opened] = card
                    log.event("ai") { "opened ${kind.name} session on ${card.name ?: "graphics card adapter ${card.adapter}"}" }
                }
            } catch (failure: Exception) {
                leaveCard("${kind.name} session", failure)
            }
        }
        return graph(null).also { opened ->
            sessions[kind] = opened
            log.event("ai") { "opened ${kind.name} session" }
        }
    }

    /** [kind]'s model, read now, as something that opens it on a card or, given none, on the processor. */
    private fun graph(kind: ModelKind): (GpuDevice?) -> OrtSession {
        val environment = environment
        fun bytes(model: InputStream): (OrtSession.SessionOptions) -> OrtSession =
            model.use { input -> input.readBytes() }.let { bytes -> { options -> environment.createSession(bytes, options) } }
        fun file(model: File): (OrtSession.SessionOptions) -> OrtSession =
            { options -> environment.createSession(model.absolutePath, options) }
        val create = when (kind) {
            ModelKind.Text -> bytes(models.openTextModel())
            ModelKind.Detect -> bytes(models.openDetectionModel())
            ModelKind.Layout -> file(models.installedPictureLayoutFile() ?: error(Strings.value_is_not_installed(Strings.pp_doclayoutv3)))
            ModelKind.Formula -> file(models.installedFormulaFiles()?.model ?: error(Strings.pp_formulanet_s_is_not_installed))
            ModelKind.UniMerNetEncoder, ModelKind.UniMerNetDecoder,
            ModelKind.UniMerNetSmallEncoder, ModelKind.UniMerNetSmallDecoder,
            ModelKind.UniMerNetBaseEncoder, ModelKind.UniMerNetBaseDecoder -> {
                val selected = checkNotNull(kind.family.formula)
                val files = models.installedUniMerNetFiles(selected)
                    ?: error(Strings.value_is_not_installed(selected.displayName))
                file(if (kind.encoder) files.encoder else files.decoder)
            }
        }
        return { card ->
            OrtSession.SessionOptions().use { options ->
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                // On the card too: the nodes it cannot run stay on the processor.
                options.setIntraOpNumThreads(inferenceThreads.coerceAtLeast(1))
                if (card != null) {
                    // What ONNX Runtime warns of there is the shape work it keeps on the processor on purpose.
                    options.setSessionLogLevel(OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR)
                    card.addTo(options)
                }
                create(options)
            }
        }
    }

    /**
     * [session]'s run of [feed], for [kind]. A run that fails on the graphics card turns the card off
     * for the rest of the run, and the same [feed] runs again on the processor.
     */
    private fun run(kind: ModelKind, session: OrtSession, feed: Map<String, OnnxTensor>): OrtSession.Result =
        try {
            session.run(feed)
        } catch (failure: OrtException) {
            val onTheCard = synchronized(sessions) {
                (session in onCard).also { onTheCard -> if (onTheCard) leaveCard("${kind.name} run", failure) }
            }
            if (!onTheCard) throw failure
            session(kind).run(feed)
        }

    /**
     * [what] failed on the graphics card: the card is off for the rest of the run, and every graph on
     * it is retired, to open again on the processor. Under [sessions].
     */
    private fun leaveCard(what: String, failure: Exception) {
        graphicsCard?.fail(what, failure)
        sessions.filterValues { it in onCard }.keys.forEach(::retire)
    }

    /** Takes [kind]'s session out of use; it closes once no lane is running it. Under [sessions]. */
    private fun retire(kind: ModelKind) {
        val session = sessions.remove(kind) ?: return
        if (kind == ModelKind.Text) closeTextDecoder()
        retired += kind to session
        if (activeSessionUses == 0) closeRetired()
    }

    /** Closes the retired sessions, when no lane is running any. Under [sessions]. */
    private fun closeRetired() {
        if (retired.isEmpty()) return
        val closing = retired.toList()
        retired.clear()
        closing.forEach { (kind, session) ->
            onCard.remove(session)
            try {
                session.close()
                log.event("ai") { "closed ${kind.name} session" }
            } catch (failure: OrtException) {
                log.failure("ai", "close ${kind.name} session", failure)
            }
        }
    }

    /**
     * Starts the wait after which the card's graphs close, if any is open. Called whenever the last
     * lane leaves, so the wait counts from the last use. Under [sessions].
     */
    private fun closeCardWhenIdle() {
        cardIdleClose?.cancel()
        if (onCard.isEmpty()) return
        cardIdleClose = timers.launch {
            delay(cardIdle)
            synchronized(sessions) {
                // A lane that came back starts the wait again when it leaves.
                if (closed || activeSessionUses > 0) return@launch
                val idle = sessions.filterValues { it in onCard }.keys
                if (idle.isEmpty()) return@launch
                log.event("ai") { "graphics card unused for ${cardIdle.inWholeMinutes} minutes" }
                idle.forEach(::retire)
            }
        }
    }

    /**
     * The CTC alphabet, read once: a picture needs it per *line*. `lazy`'s lock because lines
     * decode on several threads at once.
     */
    private val textCharacters: List<String> by lazy {
        buildList {
            add("") // CTC blank at index zero.
            models.openTextDictionary().bufferedReader().useLines { lines -> addAll(lines.toList()) }
            add(" ") // Paddle's CTC decoder appends the optional space character.
        }
    }

    /** The graphs that stay resident together — see [session] — and the formula model they are, if any. */
    private enum class ModelFamily(val formula: FormulaEngine?) {
        Ocr(null),
        FormulaNet(FormulaEngine.FormulaNetS),
        UniMerNetTiny(FormulaEngine.UniMerNetTiny),
        UniMerNetSmall(FormulaEngine.UniMerNetSmall),
        UniMerNetBase(FormulaEngine.UniMerNetBase),
    }

    /** One graph. A UniMERNet variant is two, and [encoder] says which of its pair this is. */
    private enum class ModelKind(val family: ModelFamily, val encoder: Boolean = false) {
        Text(ModelFamily.Ocr),
        Detect(ModelFamily.Ocr),
        /** Picture layout rides with the OCR graphs: a picture is laid out, then its lines are read. */
        Layout(ModelFamily.Ocr),
        Formula(ModelFamily.FormulaNet),
        UniMerNetEncoder(ModelFamily.UniMerNetTiny, encoder = true),
        UniMerNetDecoder(ModelFamily.UniMerNetTiny),
        UniMerNetSmallEncoder(ModelFamily.UniMerNetSmall, encoder = true),
        UniMerNetSmallDecoder(ModelFamily.UniMerNetSmall),
        UniMerNetBaseEncoder(ModelFamily.UniMerNetBase, encoder = true),
        UniMerNetBaseDecoder(ModelFamily.UniMerNetBase);

        companion object {
            /** [engine]'s graphs, a UniMERNet variant's encoder first. */
            fun formulaGraphs(engine: FormulaEngine): List<ModelKind> =
                entries.filter { it.family.formula == engine }.sortedByDescending { it.encoder }
        }
    }

    companion object {
        private const val TEXT_HEIGHT = 48
        private const val FORMULA_SIZE = 384
        /** Threads one `run` spreads over on the processor; the graphics card's self-test times the processor at this. */
        internal const val INFERENCE_THREADS = 4

        /** How long the graphics card's graphs stay open unused: as long as PaddleOCR-VL's server runs idle. */
        val CARD_IDLE: Duration = 10.minutes
        private const val MAX_INFERENCE_LANES = 2

        /** The names the Android repository's `export_unimernet.py` gives the graphs' tensors. */
        private const val UNIMERNET_PIXELS = "pixels"
        private const val UNIMERNET_TOKEN = "token"
        private const val UNIMERNET_MEMORY = "memory"
        private const val UNIMERNET_PAST_KEYS = "past_keys"
        private const val UNIMERNET_PAST_VALUES = "past_values"

        /** The official PP-DocLayoutV3 export's input names. */
        private const val LAYOUT_SHAPE = "im_shape"
        private const val LAYOUT_IMAGE = "image"
        private const val LAYOUT_SCALE = "scale_factor"

        /** `<s>` starts a formula and `</s>` ends it, in the tokenizer FormulaNet shares. */
        private const val UNIMERNET_START_TOKEN = 0L
        private const val UNIMERNET_END_TOKEN = 2L

        /**
         * A ceiling, not a length. The longest formula on Android's Recognition Test page is 35
         * tokens. This only stops a model that never emits `</s>` from holding every lane for good.
         */
        private const val UNIMERNET_MAX_TOKENS = 512

        /**
         * One inference lane per [INFERENCE_THREADS] cores, and at most two. Measured on Android's
         * desktop study: on eight cores two four-thread lanes finish a pass 1.21× faster than one,
         * while on four cores they are 0.87× — slower, because each `run` already spreads over four
         * threads.
         */
        fun defaultInferenceLanes(
            cores: Int = Runtime.getRuntime().availableProcessors(),
        ): Int = (cores / INFERENCE_THREADS).coerceIn(1, MAX_INFERENCE_LANES)

        /**
         * How sure the recognizer has to be before a line of a picture is kept: the mean probability
         * of the characters it emitted. Low readings on a photograph are usually texture read as
         * letters, and a false hit is worse than no hit.
         */
        private const val MIN_LINE_CONFIDENCE = 0.5f
    }
}

internal data class TextTensor(val values: FloatArray, val width: Int, val contentWidth: Int)

/**
 * PaddleOCR v5/v6 line resize, BGR channel order, `[-1, 1]` normalization and zero padding.
 *
 * The rows are copied one at a time because the two buffers have different strides, and getting
 * that wrong is silent. The resized image is [resizedWidth] wide; the tensor is [width] wide, so any
 * line with an aspect ratio below about 6.7:1 is padded. Walking the pixels with a single running
 * index shears the image diagonally and turns a legible line into noise — Android shipped that for a
 * while, and only a picture with three lines on it showed it.
 *
 * The padding stays zero, which is mid-grey once `[-1, 1]` normalization is undone, and is what
 * PaddleOCR pads with after its own normalization.
 */
internal fun preprocessText(image: Image): TextTensor {
    require(image.width > 0 && image.height > 0) { Strings.recognition_image_is_empty }
    val ratio = image.width.toFloat() / image.height
    val width = max(TEXT_BASE_WIDTH_FOR_PREPROCESS, min(TEXT_MAX_WIDTH_FOR_PREPROCESS, ceil(48f * ratio).toInt()))
    val resizedWidth = min(width, ceil(48f * ratio).toInt().coerceAtLeast(1))
    val resized = image.scaledTo(resizedWidth, 48)
    val pixels = try {
        resized.argbPixels()
    } finally {
        if (resized !== image) resized.close()
    }

    val plane = 48 * width
    val values = FloatArray(plane * 3)
    for (y in 0 until 48) {
        val source = y * resizedWidth
        val target = y * width
        for (x in 0 until resizedWidth) {
            val color = pixels[source + x]
            values[target + x] = normalizeText(blue(color))
            values[plane + target + x] = normalizeText(green(color))
            values[plane * 2 + target + x] = normalizeText(red(color))
        }
    }
    return TextTensor(values, width, resizedWidth)
}

/** FormulaNet's margin crop, 384-square white pad and one-channel normalization. */
internal fun preprocessFormula(image: Image): FloatArray {
    require(image.width > 0 && image.height > 0) { Strings.recognition_image_is_empty }
    return withInkCrop(image) { cropped ->
        val scale = FORMULA_SIZE_FOR_PREPROCESS.toFloat() / max(cropped.width, cropped.height)
        val scaledWidth = min(FORMULA_SIZE_FOR_PREPROCESS, (cropped.width * scale).toInt().coerceAtLeast(1))
        val scaledHeight = min(FORMULA_SIZE_FOR_PREPROCESS, (cropped.height * scale).toInt().coerceAtLeast(1))
        val scaledPixels = cropped.pixelsAt(scaledWidth, scaledHeight)

        // **Padded white, the colour of the page it surrounds.** Android once filled the square with
        // black and pasted a white crop into the middle, so every formula arrived framed in a hard
        // border the model had never seen in training — the normalization mean of 0.79 is itself the
        // statement that these images are mostly white. Padding white is worth about +0.08 mean
        // token accuracy on its own: `simulations/formula-render`.
        val values = FloatArray(FORMULA_SIZE_FOR_PREPROCESS * FORMULA_SIZE_FOR_PREPROCESS) {
            (FORMULA_PAD_LEVEL - 0.7931f) / 0.1738f
        }
        val xOffset = (FORMULA_SIZE_FOR_PREPROCESS - scaledWidth) / 2
        val yOffset = (FORMULA_SIZE_FOR_PREPROCESS - scaledHeight) / 2
        for (y in 0 until scaledHeight) {
            for (x in 0 until scaledWidth) {
                val value = luminance(scaledPixels[y * scaledWidth + x]) / 255f
                values[(y + yOffset) * FORMULA_SIZE_FOR_PREPROCESS + x + xOffset] = (value - 0.7931f) / 0.1738f
            }
        }
        values
    }
}

/**
 * UniMERNet-T's input. It uses the same margin crop, then one bilinear scale to fit 192×672,
 * centred on **black**, then FormulaNet's normalization, because UniMERNet's eval processor uses
 * the same mean and deviation.
 *
 * Black is the opposite of [preprocessFormula], for the same reason: pad with what the model was
 * trained on. UniMERNet's processor pads with `ImageOps.expand`, whose fill is 0.
 */
internal fun preprocessUniMerNet(image: Image): FloatArray {
    require(image.width > 0 && image.height > 0) { Strings.recognition_image_is_empty }
    return withInkCrop(image) { cropped ->
        val scale = min(
            UNIMERNET_HEIGHT.toFloat() / cropped.height,
            UNIMERNET_WIDTH.toFloat() / cropped.width,
        )
        val scaledWidth = (cropped.width * scale).toInt().coerceIn(1, UNIMERNET_WIDTH)
        val scaledHeight = (cropped.height * scale).toInt().coerceIn(1, UNIMERNET_HEIGHT)
        val pixels = cropped.pixelsAt(scaledWidth, scaledHeight)

        val values = FloatArray(UNIMERNET_HEIGHT * UNIMERNET_WIDTH) { (0f - 0.7931f) / 0.1738f }
        val xOffset = (UNIMERNET_WIDTH - scaledWidth) / 2
        val yOffset = (UNIMERNET_HEIGHT - scaledHeight) / 2
        for (y in 0 until scaledHeight) {
            for (x in 0 until scaledWidth) {
                val value = luminance(pixels[y * scaledWidth + x]) / 255f
                values[(y + yOffset) * UNIMERNET_WIDTH + x + xOffset] = (value - 0.7931f) / 0.1738f
            }
        }
        values
    }
}

/** [image] scaled to [width]×[height] and read out, without keeping the scaled copy. */
private fun Image.pixelsAt(width: Int, height: Int): IntArray {
    val scaled = scaledTo(width, height)
    return try {
        scaled.argbPixels()
    } finally {
        if (scaled !== this) scaled.close()
    }
}

/**
 * Runs [block] on the bounding box of the ink, as both formula models crop it: luminance stretched
 * to the full range, and anything under 200 of it counted as ink. The image itself when nothing
 * qualifies.
 */
private inline fun <T> withInkCrop(image: Image, block: (Image) -> T): T {
    val gray = image.argbPixels().let { pixels -> IntArray(pixels.size) { luminance(pixels[it]) } }
    val low = gray.minOrNull() ?: 0
    val high = gray.maxOrNull() ?: 0

    var left = image.width
    var top = image.height
    var right = -1
    var bottom = -1
    if (high > low) {
        gray.forEachIndexed { index, value ->
            val normalized = ((value - low).toFloat() / (high - low) * 255f).toInt()
            if (normalized < 200) {
                val x = index % image.width
                val y = index / image.width
                left = min(left, x)
                top = min(top, y)
                right = max(right, x)
                bottom = max(bottom, y)
            }
        }
    }
    val cropped = if (left < right && top < bottom) {
        image.cropped(left, top, right - left + 1, bottom - top + 1)
    } else {
        image
    }
    return try {
        block(cropped)
    } finally {
        if (cropped !== image) cropped.close()
    }
}

internal fun decodeCtc(logits: Array<FloatArray>, characters: List<String>): TextRecognitionResult {
    require(logits.all { it.size == characters.size }) { Strings.ocr_dictionary_does_not_match_model }
    return CtcDecoder.decode(logits, characters).let { TextRecognitionResult(it.text, it.confidence) }
}

internal fun decodeCtc(logits: FloatBuffer, steps: Int, classes: Int,
    characters: List<String>): TextRecognitionResult =
    decodeCtcReading(logits, steps, classes, characters).let { TextRecognitionResult(it.text, it.confidence) }

internal fun decodeCtcReading(logits: FloatBuffer, steps: Int, classes: Int,
    characters: List<String>): CtcReading {
    require(classes == characters.size) { Strings.ocr_dictionary_does_not_match_model }
    require(steps >= 0 && classes > 0 && steps.toLong() * classes == logits.remaining().toLong())
    val values = logits.asReadOnlyBuffer()
    val indices = IntArray(steps)
    val scores = FloatArray(steps)
    repeat(steps) { column ->
        var best = 0
        var score = Float.NEGATIVE_INFINITY
        repeat(classes) { index ->
            val candidate = values.get()
            if (candidate > score) { best = index; score = candidate }
        }
        indices[column] = best
        scores[column] = score
    }
    return CtcDecoder.decodeChoices(indices, scores, characters)
}

private fun normalizeText(channel: Int): Float = (channel / 255f - 0.5f) / 0.5f

private fun luminance(color: Int): Int =
    (0.299f * red(color) + 0.587f * green(color) + 0.114f * blue(color)).toInt()

private const val TEXT_BASE_WIDTH_FOR_PREPROCESS = 320
private const val TEXT_MAX_WIDTH_FOR_PREPROCESS = 3200
private const val FORMULA_SIZE_FOR_PREPROCESS = 384

/** UniMERNet-T's fixed input, the size its eval processor pads every formula to. */
private const val UNIMERNET_HEIGHT = 192
private const val UNIMERNET_WIDTH = 672

/** Paper, on the 0..1 scale the crop is normalized on. See [preprocessFormula]. */
private const val FORMULA_PAD_LEVEL = 1f
