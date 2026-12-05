package com.vivenotes.ai

import com.vivenotes.diagnostics.DebugLog
import com.vivenotes.localization.Strings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest

/** Puts one pinned [ModelArtifact] at a destination, or throws and leaves nothing there. */
internal fun interface ArtifactDownloader {
    suspend fun download(artifact: ModelArtifact, destination: File, onBytes: (Long) -> Unit)
}

/**
 * Streams one pinned artifact to disk and exposes it only after size and SHA-256 verification.
 * Android's `ai/VerifiedArtifactDownloader.kt`, with one desktop addition: a large artifact is
 * fetched as up to [maxConnections] byte ranges at once. GitHub's release downloads hold each
 * connection to about 0.45 MB/s however fast the line is (measured 2026-12-05: 1, 4, 8 and 16
 * connections gave 0.45, 1.8, 3.6 and 7.0 MB/s), so one stream took UniMERNet Base's 222 MB
 * decoder past eight minutes. A server that ignores the range sends the whole file on the first
 * connection, and that one stream is used as before.
 */
internal class VerifiedArtifactDownloader(
    private val log: DebugLog = DebugLog(),
    private val maxConnections: Int = MAX_CONNECTIONS,
    private val minRangeBytes: Long = MIN_RANGE_BYTES,
    /** Last, so Android's tests still hand over their connection as a trailing lambda. */
    private val openConnection: (URL) -> HttpURLConnection = { url ->
        url.openConnection() as HttpURLConnection
    },
) : ArtifactDownloader {
    override suspend fun download(
        artifact: ModelArtifact,
        destination: File,
        onBytes: (Long) -> Unit,
    ) {
        try {
            val ranges = rangesOf(artifact.bytes)
            if (ranges.size == 1) {
                stream(artifact, destination, open(artifact, range = null), onBytes)
            } else {
                downloadRanges(artifact, destination, ranges, onBytes)
            }
        } catch (failure: Exception) {
            destination.delete()
            // A connection that breaks after the download was cancelled reports the cancel, not
            // the broken connection: the store tells a cancelled download from a failed one.
            currentCoroutineContext().ensureActive()
            throw failure
        }
    }

    /** The artifact cut into equal byte ranges, none under [minRangeBytes], at most [maxConnections]. */
    internal fun rangesOf(bytes: Long): List<LongRange> {
        val count = (bytes / minRangeBytes).coerceIn(1, maxConnections.toLong())
        return (0 until count).map { index ->
            (bytes * index / count) until (bytes * (index + 1) / count)
        }
    }

    private fun open(artifact: ModelArtifact, range: LongRange?): HttpURLConnection =
        openConnection(URI(artifact.url).toURL()).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("Accept-Encoding", "identity")
            if (range != null) setRequestProperty("Range", "bytes=${range.first}-${range.last}")
        }

    /** The whole artifact from one connection, hashed as it arrives. */
    private suspend fun stream(
        artifact: ModelArtifact,
        destination: File,
        connection: HttpURLConnection,
        onBytes: (Long) -> Unit,
    ) {
        try {
            val response = connection.responseCode
            require(response in 200..299) { Strings.server_returned_http_value(response) }
            val digest = MessageDigest.getInstance("SHA-256")
            var written = 0L
            connection.inputStream.use { input ->
                FileOutputStream(destination).use { output ->
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        written += count
                        require(written <= artifact.bytes) {
                            Strings.value_is_larger_than_expected(artifact.fileName)
                        }
                        onBytes(written)
                    }
                    output.fd.sync()
                }
            }
            require(written == artifact.bytes) { Strings.value_is_incomplete(artifact.fileName) }
            require(digest.digest().hex() == artifact.sha256) {
                Strings.value_failed_verification(artifact.fileName)
            }
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Every range on a connection of its own, each written where it belongs in the file, then the
     * whole file hashed. The first connection's answer decides: a whole file instead of its range
     * means the server does not do ranges, and that answer is streamed alone.
     */
    private suspend fun downloadRanges(
        artifact: ModelArtifact,
        destination: File,
        ranges: List<LongRange>,
        onBytes: (Long) -> Unit,
    ) = withContext(Dispatchers.IO.limitedParallelism(ranges.size)) {
        val first = open(artifact, ranges.first())
        try {
            val response = first.responseCode
            if (response != HttpURLConnection.HTTP_PARTIAL) {
                if (response == HttpURLConnection.HTTP_OK) {
                    log.event("ai") { "${artifact.fileName}: the server sent the whole file, one connection" }
                }
                return@withContext stream(artifact, destination, first, onBytes)
            }
            val received = ReceivedBytes(onBytes)
            RandomAccessFile(destination, "rw").use { file ->
                file.setLength(artifact.bytes)
                coroutineScope {
                    ranges.mapIndexed { index, range ->
                        async {
                            val connection = if (index == 0) first else open(artifact, range)
                            readRange(artifact, connection, range, file.channel, received)
                        }
                    }.awaitAll()
                }
                file.channel.force(true)
            }
        } finally {
            first.disconnect()
        }
        require(sha256Of(destination) == artifact.sha256) {
            Strings.value_failed_verification(artifact.fileName)
        }
    }

    private suspend fun readRange(
        artifact: ModelArtifact,
        connection: HttpURLConnection,
        range: LongRange,
        channel: FileChannel,
        received: ReceivedBytes,
    ) {
        try {
            val response = connection.responseCode
            require(response in 200..299) { Strings.server_returned_http_value(response) }
            // Anything but the very bytes asked for — the whole file, another range, another
            // length — cannot be put in its place.
            val answered = connection.getHeaderField("Content-Range")
            if (response != HttpURLConnection.HTTP_PARTIAL ||
                answered != "bytes ${range.first}-${range.last}/${artifact.bytes}"
            ) {
                val total = answered?.substringAfterLast('/')?.toLongOrNull()
                throw IllegalArgumentException(
                    if (total != null && total > artifact.bytes) {
                        Strings.value_is_larger_than_expected(artifact.fileName)
                    } else {
                        Strings.value_is_incomplete(artifact.fileName)
                    },
                )
            }
            var position = range.first
            connection.inputStream.use { input ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(position + count <= range.last + 1) {
                        Strings.value_is_larger_than_expected(artifact.fileName)
                    }
                    val chunk = ByteBuffer.wrap(buffer, 0, count)
                    while (chunk.hasRemaining()) channel.write(chunk, position + chunk.position())
                    position += count
                    received.add(count)
                }
            }
            require(position == range.last + 1) { Strings.value_is_incomplete(artifact.fileName) }
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(HASH_BUFFER_BYTES)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().hex()
    }

    /** One artifact's bytes so far across all its connections, reported in order and never backwards. */
    private class ReceivedBytes(private val onBytes: (Long) -> Unit) {
        private var total = 0L

        @Synchronized
        fun add(count: Int) {
            total += count
            onBytes(total)
        }
    }

    internal companion object {
        const val COPY_BUFFER_BYTES = 64 * 1024
        const val HASH_BUFFER_BYTES = 1024 * 1024
        const val CONNECT_TIMEOUT_MS = 30_000
        const val READ_TIMEOUT_MS = 60_000

        /** Connections one artifact downloads on at once. */
        const val MAX_CONNECTIONS = 8

        /**
         * The smallest range worth a connection of its own. At GitHub's 0.45 MB/s a 4 MiB range
         * takes about nine seconds, so no file under 32 MiB holds its package back for long.
         */
        const val MIN_RANGE_BYTES = 4L * 1024 * 1024
    }
}

internal fun ByteArray.hex(): String = joinToString(separator = "") { byte -> "%02x".format(byte) }
