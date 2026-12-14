package com.vivenotes.ink

import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import com.vivenotes.byteink.kit.ViveBrushes
import com.vivenotes.byteink.kit.ViveInkCodec
import com.vivenotes.byteink.kit.ViveInkTool
import com.vivenotes.data.EraserMode
import com.vivenotes.data.db.InkEraseEntity
import com.vivenotes.data.db.InkEraseTargetEntity
import com.vivenotes.data.db.InkEraseWithTargets
import com.vivenotes.data.db.InkMoveEntity
import com.vivenotes.data.db.InkMoveTargetEntity
import com.vivenotes.data.db.InkMoveWithTargets
import com.vivenotes.data.db.InkStrokeEntity
import com.vivenotes.model.ink.InkPageOperation
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class InkPageReaderTest {
    @Test
    fun readsAndroidFixtureAndPreservesItsPressureAndDrawOrder() {
        val high = stroke("later", seq = 2, points = InkFixtures.blob("stylus-pressure-tilt-orientation"))
        val low = stroke("earlier", seq = 1)
        val original = high.points.copyOf()

        val page = InkPageReader.read("page", listOf(high, low), emptyList(), emptyList())

        assertEquals(listOf("earlier", "later"), page.strokes.map { it.id })
        assertEquals(listOf(10f, 30f), page.strokes.first().samples.map { it.x })
        assertTrue(page.strokes.last().samples.any { it.pressure != null })
        assertTrue(original.contentEquals(high.points), "reading must leave Android's bytes alone")
    }

    @Test
    fun skipsUnknownAndBrokenBlobsWithoutChangingOtherInk() {
        val page = InkPageReader.read("page", listOf(
            stroke("good"), stroke("unknown").copy(enc = "ink/future"),
            stroke("broken").copy(points = byteArrayOf(1, 2, 3)),
            stroke("deleted").copy(deletedAt = 9),
        ), emptyList(), emptyList())
        assertEquals(listOf("good"), page.strokes.map { it.id })
    }

    @Test
    fun sortsErasesAndMovesByOperationClockAndKeepsTargets() {
        val erase = InkEraseWithTargets(
            InkEraseEntity("erase", "page", EraserMode.Normal, 8f,
                InkFixtures.twoPointStroke, InkCodec.ENCODING, 30),
            listOf(InkEraseTargetEntity("erase", "stroke")),
        )
        val move = InkMoveWithTargets(
            InkMoveEntity("move", "page", 4f, 5f, points = movePath(),
                enc = InkCodec.MOVE_ENCODING, createdAt = 20),
            listOf(InkMoveTargetEntity("move", "stroke")),
        )
        val page = InkPageReader.read("page", listOf(stroke("stroke")), listOf(erase), listOf(move))
        assertEquals(listOf("move", "erase"), page.operations.map { it.id })
        assertEquals(setOf("stroke"), page.operations.first().targetIds)
        assertEquals(2, (page.operations.last() as InkPageOperation.Erase).samples.size)
    }

    @Test
    fun chunksDecodedInParallelGiveTheSamePageAsTheCallingThread() {
        // Five chunks of 512: a broken and an unknown row, erased and moved strokes in several of them.
        val rows = manyStrokes(2_100).toMutableList()
        rows[700] = rows[700].copy(points = byteArrayOf(1, 2, 3))
        rows[1_600] = rows[1_600].copy(enc = "ink/future")
        val erased = rows.indices.filter { it % 300 == 0 }.map { rows[it].id }
        val erase = InkEraseWithTargets(
            InkEraseEntity("erase", "page", EraserMode.Normal, 30f, InkFixtures.twoPointStroke, InkCodec.ENCODING, 5_000),
            erased.map { InkEraseTargetEntity("erase", it) })
        val move = InkMoveWithTargets(
            InkMoveEntity("move", "page", 4f, 5f, points = movePath(), enc = InkCodec.MOVE_ENCODING, createdAt = 6_000),
            listOf(rows[1_001].id, rows[2_001].id).map { InkMoveTargetEntity("move", it) })
        val inline = InkPageReader.read("page", rows, listOf(erase), listOf(move), executor = null)
        val pool = Executors.newFixedThreadPool(4)
        try {
            for (parallel in listOf(InkPageReader.read("page", rows, listOf(erase), listOf(move), executor = pool),
                InkPageReader.read("page", rows, listOf(erase), listOf(move)))) {
                assertEquals(inline.strokes.map { it.id }, parallel.strokes.map { it.id })
                assertEquals(inline.operations.map { it.id }, parallel.operations.map { it.id })
                assertEquals(inline.desktopGeometry().projections.map { it.id to it.pageBounds },
                    parallel.desktopGeometry().projections.map { it.id to it.pageBounds })
            }
        } finally {
            pool.shutdownNow()
        }
        assertEquals(2_098, inline.strokes.size)
        // The erase and the move really changed the ink being compared.
        val untouched = InkPageReader.read("page", rows, emptyList(), emptyList(), executor = null)
        fun bounds(page: com.vivenotes.model.ink.InkPage, ids: Collection<String>) =
            page.desktopGeometry().projections.filter { it.id in ids }.map { it.pageBounds }
        assertNotEquals(bounds(untouched, erased), bounds(inline, erased))
        assertNotEquals(bounds(untouched, listOf(rows[1_001].id)), bounds(inline, listOf(rows[1_001].id)))
    }

    @Test
    fun aLargePageIsDecodedOnTheInkDecodeThreadsByDefault() {
        val before = InkDecodeThreads.completedChunks
        val page = InkPageReader.read("page", manyStrokes(1_100), emptyList(), emptyList())
        assertEquals(1_100, page.strokes.size)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (InkDecodeThreads.completedChunks < before + 3 && System.nanoTime() < deadline) Thread.sleep(5)
        assertTrue(InkDecodeThreads.completedChunks >= before + 3, "three chunks on the decode threads")
        val threads = Thread.getAllStackTraces().keys.filter { it.name.startsWith("vivenotes-ink-decode-") }
        assertTrue(threads.all { it.isDaemon })
        assertTrue(threads.size <= InkDecodeThreads.size)
    }

    @Test
    fun callersWaitingOnTheirChunksNeverStarveTheDecoding() {
        // Two callers' threads, as on a two-core machine's Dispatchers.Default, each blocked on its chunks.
        val rows = manyStrokes(600)
        val callers = Executors.newFixedThreadPool(2) { task -> Thread(task).apply { isDaemon = true } }
        try {
            val reads = List(8) {
                CompletableFuture.supplyAsync({ InkPageReader.read("page", rows, emptyList(), emptyList()).strokes.size }, callers)
            }
            reads.forEach { assertEquals(600, it.get(60, TimeUnit.SECONDS)) }
        } finally {
            callers.shutdownNow()
        }
    }

    /**
     * Short lines on a grid. Every 300th lies across the test eraser's path instead, and every
     * 1000th after the first inside the test move's lasso.
     */
    private fun manyStrokes(count: Int): List<InkStrokeEntity> {
        val tool = ViveInkTool(ViveBrushes.MARKER, 0, 0xff202020.toInt(), 2f)
        return List(count) { index ->
            val (x, y, step) = when {
                index % 300 == 0 -> Triple(-20f, 30f, 9f)
                index % 1000 == 1 -> Triple(5f, 5f, 2f)
                else -> Triple(index % 50 * 20f + 100f, index / 50 * 20f + 100f, 9f)
            }
            val inputs = MutableStrokeInputBatch().apply {
                for (point in 0..8) add(InputToolType.MOUSE, x + point * step, y + point % 3 * 2f, point * 8L)
            }
            ViveInkCodec.encodeStroke(Stroke(tool.brush, inputs), "stroke-%04d".format(index), "page", index,
                ViveBrushes.MARKER, 0, false, 1).toEntity()
        }
    }

    private fun stroke(id: String, seq: Int = 0, points: ByteArray = InkFixtures.twoPointStroke) =
        InkStrokeEntity(id, "page", seq, "pressure-pen", 1, 8f, 0xFFCC0000.toInt(),
            false, 0.1f, 1, 0f, 0f, 40f, 50f, points, InkCodec.ENCODING, 1)

    private fun movePath(): ByteArray = ByteBuffer.allocate(4 + 3 * 8).order(ByteOrder.LITTLE_ENDIAN)
        .putInt(3).putFloat(0f).putFloat(0f).putFloat(50f).putFloat(0f)
        .putFloat(0f).putFloat(50f).array()
}
