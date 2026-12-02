package com.vivenotes.ai

import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

/** Unpacks a downloaded runtime archive into a directory. */
fun interface ArchiveExtractor {
    fun extract(archive: File, into: File)
}

/**
 * A runtime archive as llama.cpp publishes it (VL6): a `.tar.gz` for Linux — files, directories, the
 * libraries' version symlinks, executable bits — or a `.zip` for Windows. A Python wheel, as the
 * WebGPU runtime comes, is a zip by another name. An entry that would land outside
 * [ArchiveExtractor.extract]'s directory, by `..`, an absolute name or a symlink pointing out,
 * refuses the whole archive: a verified download should never hold one, and a runtime is code.
 */
object ModelArchives : ArchiveExtractor {
    override fun extract(archive: File, into: File) {
        Files.createDirectories(into.toPath())
        val root = into.toPath().toRealPath()
        when {
            archive.name.endsWith(".tar.gz") || archive.name.endsWith(".tgz") ->
                GZIPInputStream(BufferedInputStream(archive.inputStream())).use { untar(it, root) }
            archive.name.endsWith(".zip") || archive.name.endsWith(".whl") ->
                ZipInputStream(BufferedInputStream(archive.inputStream())).use { unzip(it, root) }
            else -> throw IOException("not an archive this app unpacks: ${archive.name}")
        }
    }

    private fun untar(input: InputStream, root: Path) {
        val header = ByteArray(BLOCK)
        var longName: String? = null
        while (true) {
            if (!readBlock(input, header) || header.all { it == 0.toByte() }) break
            val size = octal(header, 124, 12)
            val padded = (size + BLOCK - 1) / BLOCK * BLOCK
            val type = header[156].toInt().toChar()
            if (type == 'L') {
                longName = readExactly(input, size).decodeToString().trimEnd('\u0000')
                skip(input, padded - size)
                continue
            }
            if (type == 'x' || type == 'g') {
                skip(input, padded)
                continue
            }
            val name = longName ?: (ustarPrefix(header) + text(header, 0, 100))
            longName = null
            val target = inside(root, name)
            when (type) {
                '5' -> Files.createDirectories(target)
                '2' -> {
                    val link = text(header, 157, 100)
                    Files.createDirectories(target.parent)
                    if (!target.parent.resolve(link).normalize().startsWith(root)) throw IOException("archive link leaves its folder: $name")
                    Files.deleteIfExists(target)
                    Files.createSymbolicLink(target, Path.of(link))
                }
                '0', '\u0000', '7' -> {
                    Files.createDirectories(target.parent)
                    Files.newOutputStream(target).use { output -> copy(input, output, size) }
                    skip(input, padded - size)
                    if (octal(header, 100, 8) and EXECUTABLE != 0L) target.toFile().setExecutable(true)
                }
                // Hard links, devices and the like: nothing a runtime is made of.
                else -> skip(input, padded)
            }
        }
    }

    private fun unzip(input: ZipInputStream, root: Path) {
        while (true) {
            val entry = input.nextEntry ?: break
            val target = inside(root, entry.name)
            if (entry.isDirectory) Files.createDirectories(target)
            else {
                Files.createDirectories(target.parent)
                Files.newOutputStream(target).use { input.copyTo(it) }
            }
        }
    }

    private fun inside(root: Path, name: String): Path {
        if (name.startsWith("/") || name.startsWith("\\") || DRIVE.containsMatchIn(name)) throw IOException("absolute archive entry: $name")
        val target = root.resolve(name).normalize()
        if (!target.startsWith(root)) throw IOException("archive entry leaves its folder: $name")
        return target
    }

    private val DRIVE = Regex("^[A-Za-z]:")

    private fun readBlock(input: InputStream, block: ByteArray): Boolean {
        var read = 0
        while (read < block.size) {
            val count = input.read(block, read, block.size - read)
            if (count < 0) {
                if (read == 0) return false
                throw EOFException("archive ends inside a header")
            }
            read += count
        }
        return true
    }

    private fun readExactly(input: InputStream, size: Long): ByteArray {
        val bytes = ByteArray(size.toInt())
        if (!readBlock(input, bytes) && size > 0) throw EOFException("archive ends inside a name")
        return bytes
    }

    private fun copy(input: InputStream, output: java.io.OutputStream, size: Long) {
        val buffer = ByteArray(COPY_BUFFER)
        var left = size
        while (left > 0) {
            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
            if (count < 0) throw EOFException("archive ends inside a file")
            output.write(buffer, 0, count)
            left -= count
        }
    }

    private fun skip(input: InputStream, count: Long) {
        var left = count
        while (left > 0) {
            val skipped = input.skip(left)
            if (skipped <= 0) {
                if (input.read() < 0) throw EOFException("archive ends early")
                left--
            } else left -= skipped
        }
    }

    private fun text(header: ByteArray, offset: Int, length: Int): String {
        var end = offset
        while (end < offset + length && header[end] != 0.toByte()) end++
        return String(header, offset, end - offset, Charsets.UTF_8)
    }

    private fun octal(header: ByteArray, offset: Int, length: Int): Long =
        text(header, offset, length).trim().takeIf { it.isNotEmpty() }?.toLong(8) ?: 0L

    /** A POSIX `ustar` header's name prefix, when it has one. */
    private fun ustarPrefix(header: ByteArray): String =
        if (text(header, 257, 6) == "ustar") text(header, 345, 155).let { if (it.isEmpty()) "" else "$it/" } else ""

    private const val BLOCK = 512
    private const val COPY_BUFFER = 64 * 1024
    private const val EXECUTABLE = 0b001_001_001L
}
