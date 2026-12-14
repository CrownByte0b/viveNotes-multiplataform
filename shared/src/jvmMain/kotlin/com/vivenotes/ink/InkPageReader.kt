package com.vivenotes.ink

import com.vivenotes.byteink.kit.DecodedInkOperation
import com.vivenotes.byteink.kit.InkEraseMode
import com.vivenotes.byteink.kit.ViveInkPage
import com.vivenotes.data.db.InkEraseWithTargets
import com.vivenotes.data.db.InkMoveWithTargets
import com.vivenotes.data.db.InkStrokeEntity
import com.vivenotes.model.ink.InkPage
import com.vivenotes.model.ink.InkPageOperation
import com.vivenotes.model.ink.InkSample
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Native decoding supplies both exact geometry and lazy portable samples; stored bytes stay intact. */
object InkPageReader {
    /**
     * Strokes are decoded in chunks on [executor], several at once, as Android does: building each
     * stroke's mesh is most of a page's load. Null decodes on the calling thread.
     */
    fun read(pageId: String, strokes: List<InkStrokeEntity>, erases: List<InkEraseWithTargets>, moves: List<InkMoveWithTargets>,
        executor: Executor? = InkDecodeThreads): InkPage {
        val loaded = ViveInkPage.load(strokes.filter { it.pageId == pageId }.map { it.toByteInk() },
            erases.filter { it.erase.pageId == pageId }.map { it.toByteInk() },
            moves.filter { it.move.pageId == pageId }.map { it.toByteInk() }, executor)
        val visible = loaded.sourceStrokes.filter { it.stroke.inputs.size != 0 }.map { it.portableStroke() }
        val operations = loaded.operations.mapNotNull { it.portableOperation() }
        return InkPage(pageId, visible, operations, DesktopInkPage(loaded.strokes, visible.map { it.id },
            loaded.sourceStrokes, loaded.operations))
    }
}

/**
 * The threads stroke chunks are decoded on. [ViveInkPage.load] blocks its caller until every chunk
 * is done, so they are not a coroutine pool the caller may itself be occupying: on a two-core
 * machine `Dispatchers.Default` has two workers, and two loads waiting on chunks queued behind them
 * would never finish. Idle threads exit.
 */
internal object InkDecodeThreads : Executor {
    /** One core is left to the caller and the interface; ByteInk runs at most four chunks at once. */
    val size: Int = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 4)
    private val created = AtomicInteger()
    private val pool = ThreadPoolExecutor(size, size, 30, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
        Thread(task, "vivenotes-ink-decode-${created.incrementAndGet()}").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }

    /** Chunks decoded so far; it trails a finished load by a moment. */
    val completedChunks: Long get() = pool.completedTaskCount

    override fun execute(command: Runnable) = pool.execute(command)
}

internal fun DecodedInkOperation.portableOperation(): InkPageOperation? = let { operation -> when (operation) {
            is DecodedInkOperation.Erase -> if (operation.mask.inputs.size == 0) null else
                InkPageOperation.Erase(operation.id, operation.createdAt, operation.targetIds,
                    operation.mode == InkEraseMode.Object, operation.mask.brush.size, NativeInkSamples(operation.mask.inputs))
            is DecodedInkOperation.Move -> InkPageOperation.Move(operation.id, operation.createdAt, operation.targetIds,
                operation.dx, operation.dy, operation.scaleX, operation.scaleY, operation.anchor.x, operation.anchor.y,
                operation.path.map { InkSample(it.x, it.y) })
        } }
