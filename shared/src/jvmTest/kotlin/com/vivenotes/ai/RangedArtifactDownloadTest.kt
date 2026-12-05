package com.vivenotes.ai

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * A large artifact comes down as byte ranges on connections of their own, from a loopback server
 * that answers as GitHub's releases do: a redirect to the asset's host, which serves ranges.
 */
class RangedArtifactDownloadTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val body = Random(7).nextBytes(1_000_003)
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        executor = Executors.newCachedThreadPool()
    }
    private val assetRanges: MutableList<String?> = Collections.synchronizedList(mutableListOf())
    private val redirects = AtomicInteger()

    /** How the asset host answers one request for [range], or for the whole file when null. */
    private var answer: (HttpExchange, LongRange?) -> Unit = { exchange, range -> sendRange(exchange, range) }

    init {
        server.createContext("/releases/download/model.onnx") { exchange ->
            redirects.incrementAndGet()
            exchange.responseHeaders.add("Location", "http://127.0.0.1:${server.address.port}/assets/model.onnx")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/assets/model.onnx") { exchange ->
            val header = exchange.requestHeaders.getFirst("Range")
            assetRanges += header
            val range = header?.removePrefix("bytes=")?.split('-')?.let { (first, last) -> first.toLong()..last.toLong() }
            try {
                answer(exchange, range)
            } catch (_: java.io.IOException) {
                // The client let go of the connection, as a cancelled download does.
            } finally {
                exchange.close()
            }
        }
        server.start()
    }

    @After
    fun stopServer() {
        server.stop(0)
        (server.executor as java.util.concurrent.ExecutorService).shutdownNow()
    }

    @Test
    fun aLargeArtifactArrivesAsRangesDownloadedAtTheSameTime() = runBlocking {
        // The first range stops halfway until the other three have been asked for: one
        // connection after another would never get there.
        val othersAsked = CountDownLatch(3)
        answer = { exchange, range ->
            if (range!!.first == 0L) {
                exchange.responseHeaders.add("Content-Range", "bytes ${range.first}-${range.last}/${body.size}")
                exchange.sendResponseHeaders(206, range.last + 1)
                exchange.responseBody.write(body, 0, 100_000)
                exchange.responseBody.flush()
                check(othersAsked.await(10, TimeUnit.SECONDS)) { "the ranges were not asked for at the same time" }
                exchange.responseBody.write(body, 100_000, (range.last + 1 - 100_000).toInt())
            } else {
                othersAsked.countDown()
                sendRange(exchange, range)
            }
        }
        val destination = temporary.newFile("model.part")
        val progress = Collections.synchronizedList(mutableListOf<Long>())

        downloader().download(artifact(), destination, progress::add)

        assertArrayEquals(body, destination.readBytes())
        assertEquals(
            listOf("bytes=0-249999", "bytes=250000-500000", "bytes=500001-750001", "bytes=750002-1000002"),
            assetRanges.sortedBy { it!!.removePrefix("bytes=").substringBefore('-').toLong() },
        )
        assertEquals("every connection follows the release's redirect", 4, redirects.get())
        assertEquals(progress.sorted(), progress)
        assertEquals(body.size.toLong(), progress.last())
    }

    @Test
    fun aServerThatIgnoresRangesSendsTheWholeFileOnOneConnection() = runBlocking {
        answer = { exchange, _ -> sendRange(exchange, range = null) }
        val destination = temporary.newFile("model.part")
        val progress = mutableListOf<Long>()

        downloader().download(artifact(), destination, progress::add)

        assertArrayEquals(body, destination.readBytes())
        assertEquals(listOf("bytes=0-249999"), assetRanges)
        assertEquals(body.size.toLong(), progress.last())
    }

    @Test
    fun aSmallArtifactIsOneStreamWithoutARange() = runBlocking {
        val destination = temporary.newFile("model.part")
        val small = VerifiedArtifactDownloader(minRangeBytes = body.size.toLong())

        small.download(artifact(), destination) {}

        assertArrayEquals(body, destination.readBytes())
        assertEquals(listOf(null), assetRanges)
    }

    @Test
    fun aCorruptedRangeFailsVerificationAndLeavesNothing() = runBlocking {
        answer = { exchange, range ->
            val bytes = body.copyOf()
            if (range!!.first == 500_001L) bytes[600_000] = (bytes[600_000] + 1).toByte()
            sendRange(exchange, range, bytes)
        }
        val destination = temporary.newFile("model.part")

        val failure = runCatching { downloader().download(artifact(), destination) {} }.exceptionOrNull()

        assertEquals("model.onnx failed verification", failure?.message)
        assertFalse(destination.exists())
    }

    @Test
    fun aRangeOfALargerFileIsRefused() = runBlocking {
        answer = { exchange, range -> sendRange(exchange, range, body + ByteArray(10)) }
        val destination = temporary.newFile("model.part")

        val failure = runCatching { downloader().download(artifact(), destination) {} }.exceptionOrNull()

        assertEquals("model.onnx is larger than expected", failure?.message)
        assertFalse(destination.exists())
    }

    @Test
    fun aRangeThatEndsEarlyFailsAndLeavesNothing() = runBlocking {
        answer = { exchange, range ->
            if (range!!.first == 0L) {
                // A 206 that names its range but closes after half of it.
                exchange.responseHeaders.add("Content-Range", "bytes ${range.first}-${range.last}/${body.size}")
                exchange.sendResponseHeaders(206, 0)
                exchange.responseBody.write(body, 0, 100_000)
            } else {
                sendRange(exchange, range)
            }
        }
        val destination = temporary.newFile("model.part")

        val failure = runCatching { downloader().download(artifact(), destination) {} }.exceptionOrNull()

        assertEquals("model.onnx is incomplete", failure?.message)
        assertFalse(destination.exists())
    }

    @Test
    fun aFailedStatusOnTheFirstRangeIsReported() = runBlocking {
        answer = { exchange, _ -> exchange.sendResponseHeaders(503, -1) }
        val destination = temporary.newFile("model.part")

        val failure = runCatching { downloader().download(artifact(), destination) {} }.exceptionOrNull()

        assertEquals("Server returned HTTP 503", failure?.message)
        assertFalse(destination.exists())
    }

    @Test
    fun cancellingADownloadLeavesNothing() = runBlocking {
        val released = CountDownLatch(1)
        answer = { exchange, range ->
            exchange.responseHeaders.add("Content-Range", "bytes ${range!!.first}-${range.last}/${body.size}")
            exchange.sendResponseHeaders(206, range.last - range.first + 1)
            exchange.responseBody.write(body, range.first.toInt(), 10_000)
            exchange.responseBody.flush()
            released.await(10, TimeUnit.SECONDS)
        }
        val destination = temporary.newFile("model.part")
        val started = CountDownLatch(1)

        val download = launch(Dispatchers.IO) {
            downloader().download(artifact(), destination) { started.countDown() }
        }
        withTimeout(10_000) { while (started.count > 0) yield() }
        download.cancel()
        released.countDown()
        withTimeout(10_000) { download.cancelAndJoin() }

        assertTrue(download.isCancelled)
        assertFalse(destination.exists())
    }

    @Test
    fun theCatalogsLargestFilesAreCutIntoWholeRanges() {
        val downloader = VerifiedArtifactDownloader()
        for (artifact in listOf(
            AiModelCatalog.UNIMERNET_BASE_DECODER,
            AiModelCatalog.UNIMERNET_BASE_ENCODER,
            AiModelCatalog.UNIMERNET_ENCODER,
            AiModelCatalog.UNIMERNET_BASE_TOKENIZER,
        )) {
            val ranges = downloader.rangesOf(artifact.bytes)
            assertEquals(0L, ranges.first().first)
            assertEquals(artifact.bytes - 1, ranges.last().last)
            ranges.zipWithNext { before, after -> assertEquals(before.last + 1, after.first) }
            assertTrue(ranges.all { it.last - it.first + 1 >= VerifiedArtifactDownloader.MIN_RANGE_BYTES || ranges.size == 1 })
        }
        assertEquals(8, downloader.rangesOf(AiModelCatalog.UNIMERNET_BASE_DECODER.bytes).size)
        assertEquals(8, downloader.rangesOf(AiModelCatalog.UNIMERNET_BASE_ENCODER.bytes).size)
        assertEquals(6, downloader.rangesOf(AiModelCatalog.UNIMERNET_ENCODER.bytes).size)
        assertEquals(1, downloader.rangesOf(AiModelCatalog.UNIMERNET_BASE_TOKENIZER.bytes).size)
        assertEquals(1, downloader.rangesOf(0).size)
    }

    private fun downloader() = VerifiedArtifactDownloader(maxConnections = 4, minRangeBytes = 200_000)

    private fun artifact() = ModelArtifact(
        fileName = "model.onnx",
        bytes = body.size.toLong(),
        sha256 = MessageDigest.getInstance("SHA-256").digest(body).hex(),
        url = "http://127.0.0.1:${server.address.port}/releases/download/model.onnx",
    )

    /** [range] of [file] as a 206 with its Content-Range, or all of it as a 200 when null. */
    private fun sendRange(exchange: HttpExchange, range: LongRange?, file: ByteArray = body) {
        if (range == null) {
            exchange.sendResponseHeaders(200, file.size.toLong())
            exchange.responseBody.write(file)
            return
        }
        exchange.responseHeaders.add("Content-Range", "bytes ${range.first}-${range.last}/${file.size}")
        exchange.sendResponseHeaders(206, range.last - range.first + 1)
        exchange.responseBody.write(file, range.first.toInt(), (range.last - range.first + 1).toInt())
    }
}
