package com.vivenotes.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The runtime archives PaddleOCR-VL's package unpacks (VL6): llama.cpp's tar.gz and zip, and hostile ones. */
class ModelArchivesTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private class Entry(val name: String, val type: Char = '0', val mode: Int = 420, val content: ByteArray = ByteArray(0), val link: String = "")

    private fun tarGz(vararg entries: Entry): File {
        val bytes = ByteArrayOutputStream()
        GZIPOutputStream(bytes).use { gzip ->
            entries.forEach { entry ->
                if (entry.name.length > 100) {
                    val name = entry.name.toByteArray()
                    gzip.write(header("././@LongLink", 'L', 420, name.size.toLong(), ""))
                    gzip.write(name.copyOf((name.size + 511) / 512 * 512))
                }
                gzip.write(header(entry.name.take(100), entry.type, entry.mode, entry.content.size.toLong(), entry.link))
                gzip.write(entry.content.copyOf((entry.content.size + 511) / 512 * 512))
            }
            gzip.write(ByteArray(1024))
        }
        return File.createTempFile("runtime", ".tar.gz", temporary.root).apply { writeBytes(bytes.toByteArray()) }
    }

    private fun header(name: String, type: Char, mode: Int, size: Long, link: String): ByteArray {
        val header = ByteArray(512)
        fun put(text: String, offset: Int) = text.toByteArray().copyInto(header, offset)
        put(name, 0)
        put(mode.toString(8).padStart(7, '0'), 100)
        put("0000000", 108)
        put("0000000", 116)
        put(size.toString(8).padStart(11, '0'), 124)
        put("00000000000", 136)
        put("        ", 148)
        header[156] = type.code.toByte()
        put(link, 157)
        put("ustar\u0000", 257)
        put("00", 263)
        put(header.sumOf { it.toInt() and 0xFF }.toString(8).padStart(6, '0') + "\u0000 ", 148)
        return header
    }

    @Test
    fun `a tar gz unpacks files, folders, executables, library links and long names`() {
        val long = "llama-b12823/" + "x".repeat(110) + ".so"
        val archive = tarGz(
            Entry("llama-b12823/", type = '5', mode = 493),
            Entry("llama-b12823/llama-server", mode = 493, content = "#!/bin/sh\n".toByteArray()),
            Entry("llama-b12823/libllama.so.1", content = "library".toByteArray()),
            Entry("llama-b12823/libllama.so", type = '2', link = "libllama.so.1"),
            Entry(long, content = "long".toByteArray()),
        )
        val into = File(temporary.root, "runtime")

        ModelArchives.extract(archive, into)

        val server = File(into, "llama-b12823/llama-server")
        assertEquals("#!/bin/sh\n", server.readText())
        assertTrue(server.canExecute())
        // Windows keeps no executable bit: every file there can run.
        if ("posix" in FileSystems.getDefault().supportedFileAttributeViews()) {
            assertFalse(File(into, "llama-b12823/libllama.so.1").canExecute())
        }
        val link = File(into, "llama-b12823/libllama.so").toPath()
        assertTrue(Files.isSymbolicLink(link))
        assertEquals("library", Files.readString(link))
        assertEquals("long", File(into, long).readText())
    }

    @Test
    fun `an entry that would land outside the folder refuses the archive`() {
        val into = File(temporary.root, "runtime")
        listOf(
            tarGz(Entry("../escaped", content = "x".toByteArray())),
            tarGz(Entry("/tmp/escaped", content = "x".toByteArray())),
            tarGz(Entry("llama/link", type = '2', link = "../../outside")),
        ).forEachIndexed { index, archive ->
            val failure = runCatching { ModelArchives.extract(archive, File(into, "$index")) }.exceptionOrNull()
            assertTrue("$index: $failure", failure is IOException)
            archive.delete()
        }
        assertFalse(File(temporary.root, "escaped").exists())
    }

    @Test
    fun `a zip unpacks, and refuses an entry that climbs out`() {
        val zip = temporary.newFile("runtime.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("llama-server.exe"))
            out.write("MZ".toByteArray())
            out.putNextEntry(ZipEntry("lib/ggml.dll"))
            out.write("dll".toByteArray())
        }
        val into = File(temporary.root, "runtime")

        ModelArchives.extract(zip, into)

        assertEquals("MZ", File(into, "llama-server.exe").readText())
        assertEquals("dll", File(into, "lib/ggml.dll").readText())

        val hostile = temporary.newFile("hostile.zip")
        ZipOutputStream(hostile.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("../../escaped.exe"))
            out.write("MZ".toByteArray())
        }
        assertTrue(runCatching { ModelArchives.extract(hostile, File(temporary.root, "other")) }.exceptionOrNull() is IOException)
    }

    /** The WebGPU runtime's wheel, laid out as `onnxruntime-ep-webgpu` 0.6.0's is: folder entries, the library, its licenses. */
    @Test
    fun `a wheel unpacks as the zip it is`() {
        val wheel = temporary.newFile("onnxruntime_ep_webgpu-0.6.0-py3-none-manylinux_2_28_x86_64.whl")
        ZipOutputStream(wheel.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("onnxruntime_ep_webgpu/"))
            out.putNextEntry(ZipEntry("onnxruntime_ep_webgpu/__init__.py"))
            out.write("# loader\n".toByteArray())
            out.putNextEntry(ZipEntry("onnxruntime_ep_webgpu/libonnxruntime_providers_webgpu.so"))
            out.write("\u007fELF".toByteArray())
            out.putNextEntry(ZipEntry("onnxruntime_ep_webgpu-0.6.0.dist-info/"))
            out.putNextEntry(ZipEntry("onnxruntime_ep_webgpu-0.6.0.dist-info/licenses/LICENSE"))
            out.write("MIT License".toByteArray())
        }
        val into = File(temporary.root, "runtime")

        ModelArchives.extract(wheel, into)

        assertEquals("\u007fELF", File(into, "onnxruntime_ep_webgpu/libonnxruntime_providers_webgpu.so").readText())
        assertEquals("MIT License", File(into, "onnxruntime_ep_webgpu-0.6.0.dist-info/licenses/LICENSE").readText())

        val hostile = temporary.newFile("hostile-0.1-py3-none-any.whl")
        ZipOutputStream(hostile.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("../escaped.so"))
            out.write("x".toByteArray())
        }
        assertTrue(runCatching { ModelArchives.extract(hostile, File(temporary.root, "other")) }.exceptionOrNull() is IOException)
        assertFalse(File(temporary.root, "escaped.so").exists())
    }

    @Test
    fun `a file that is no archive is refused`() {
        assertTrue(runCatching { ModelArchives.extract(temporary.newFile("model.gguf"), temporary.root) }.exceptionOrNull() is IOException)
    }
}
