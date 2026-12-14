package com.vivenotes.search

import com.vivenotes.ai.*
import com.vivenotes.data.NotesRepository
import com.vivenotes.data.db.InkTextEntity
import com.vivenotes.data.db.InkTextStatus
import com.vivenotes.ink.desktopGeometry
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.jetbrains.skia.Image
import java.util.Base64
import kotlin.time.TimeSource

/** Retains a bounded set of page readings across query cancellation, guarded by ink generation. */
internal class SearchInkIndex(
    private val repository: NotesRepository,
    private val scope: CoroutineScope,
    parallelism: Int,
    execute: suspend (WorkerRequest) -> WorkerReply,
) {
    private data class Key(val page: String, val generation: Long, val layout: String)
    private val readings = LinkedHashMap<Key, Deferred<InkTextEntity?>>(16, .75f, true)
    /** Bumped by [clear]; a reading begun before a clear finishes without writing. */
    @Volatile private var epoch = 0L
    private val writes = Mutex()
    private val queue = Semaphore(parallelism * 2)
    private val pages = Semaphore(2)
    private val recognizer = HandwritingRecognizer(object : InkRecognitionEngine {
        override val parallelism = parallelism
        override suspend fun recognizeText(image: Image): TextRecognitionResult {
            val bytes = image.encodeToData()!!.use { it.bytes }
            val reply = execute(WorkerRequest(SearchOperation.Ocr,
                imageData = Base64.getEncoder().encodeToString(bytes), textLine = true))
            check(!reply.failed) { "Handwriting worker failed" }
            return TextRecognitionResult(reply.text, reply.confidence, reply.edges, reply.scores)
        }
        override suspend fun recognizeFormula(image: Image): FormulaRecognitionResult = error("Not a formula request")
        override suspend fun recognizeImageText(image: Image): ImageTextResult = error("Not a picture request")
    })

    suspend fun reading(pageId: String, layout: InkPageLayout): Deferred<InkTextEntity?> {
        check(scope.isActive)
        val key = Key(pageId, repository.inkTextGeneration(pageId), layout.hash)
        synchronized(readings) { readings[key]?.let { return it } }
        queue.acquire()
        return synchronized(readings) {
            readings[key]?.let { queue.release(); return@synchronized it }
            val epoch = epoch
            val job = scope.async(start = CoroutineStart.LAZY) {
                pages.withPermit {
                    val began = TimeSource.Monotonic.markNow()
                    val regions = try {
                        // Lines unchanged since the last reading, even a stale one, keep what it read.
                        val previous = repository.lastInkReading(pageId)
                            ?.takeIf { it.engine == ENGINE && it.layoutHash == layout.hash }
                            ?.let { InkTextRegionsCodec.decode(it.regionsJson) }.orEmpty()
                        val ink = repository.loadInk(pageId).desktopGeometry()
                        recognizer.recognize(ink.projections, layout, InkRecognitionSources().of(ink), previous)
                    } catch (cancelled: CancellationException) { throw cancelled
                    } catch (_: Exception) { null }
                    val row = row(pageId, regions, layout.hash, began.elapsedNow().inWholeMilliseconds)
                    writes.withLock { row.takeIf { this@SearchInkIndex.epoch == epoch && repository.saveInkText(it, key.generation) } }
                }
            }
            readings[key] = job
            job.invokeOnCompletion { cause ->
                queue.release()
                if (cause != null) synchronized(readings) { if (readings[key] === job) readings.remove(key) }
            }
            while (readings.size > 128) {
                val done = readings.entries.firstOrNull { it.key != key && it.value.isCompleted }?.key ?: break
                readings.remove(done)
            }
            job.start()
            job
        }
    }

    /** Forgets every reading, stored or in flight. The ink itself is untouched. */
    suspend fun clear() = writes.withLock {
        synchronized(readings) { epoch++; readings.clear() }
        repository.clearInkText()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun retryFailures() = synchronized(readings) {
        readings.entries.removeAll { (_, job) -> job.isCompleted &&
            runCatching { job.getCompleted() }.getOrNull().let { it == null || it.status == InkTextStatus.Failed } }
    }

    companion object {
        // /2: regions carry their words, matched to their strokes, and the fingerprints of their ink.
        const val ENGINE = "${DesktopContentSearch.IMAGE_ENGINE}/ink-lines/2"

        /** A page's reading as it is stored, by Search and the spelling checker alike; null [regions] when it failed. */
        internal fun row(pageId: String, regions: List<InkTextRegion>?, layoutHash: String, durationMs: Long): InkTextEntity {
            // Ink that reads as nothing is kept only so it is not read again.
            val readable = regions.orEmpty().filter { it.hasReading }
            return InkTextEntity(pageId, InkTextRegionsCodec.encode(regions.orEmpty()), readable.size,
                readable.map { it.confidence }.average().takeUnless { it.isNaN() }?.toFloat() ?: 0f,
                layoutHash, ENGINE, when {
                    regions == null -> InkTextStatus.Failed
                    readable.isEmpty() -> InkTextStatus.Empty
                    else -> InkTextStatus.Read
                }, durationMs, System.currentTimeMillis())
        }
    }
}
