package com.vivenotes.picturereading

import com.sun.net.httpserver.HttpServer
import com.vivenotes.ai.argbPixels
import com.vivenotes.ai.raster
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.skia.Color
import org.jetbrains.skia.Image
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.Base64
import java.util.Collections

/**
 * PaddleOCR-VL behind a local server (VL4) and the reading through it (VL5): the client against a
 * loopback stand-in for llama-server, the recognizer against a model answered from a script.
 */
class PictureVlTest {
    private var server: HttpServer? = null

    @After
    fun stop() {
        server?.stop(0)
    }

    /** A stand-in llama-server on a free loopback port: [answer] gets the request body, returns status and body. */
    private fun serve(answer: (String) -> Pair<Int, String>): String {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/v1/chat/completions") { exchange ->
            val (status, body) = answer(exchange.requestBody.readBytes().decodeToString())
            exchange.sendResponseHeaders(status, body.length.toLong())
            exchange.responseBody.use { it.write(body.toByteArray()) }
        }
        http.createContext("/v1/models") { exchange ->
            exchange.sendResponseHeaders(200, 2)
            exchange.responseBody.use { it.write("{}".toByteArray()) }
        }
        http.start()
        server = http
        return "http://127.0.0.1:${http.address.port}"
    }

    @Test
    fun `the client sends the picture and the task, greedy, and reads the answer`() = runBlocking {
        val png = byteArrayOf(1, 2, 3, 4)
        var sent = ""
        val address = serve { body ->
            sent = body
            200 to """{"choices":[{"message":{"role":"assistant","content":"<fcel>p<nl>"},"finish_reason":"stop"}]}"""
        }

        val answer = PictureVlClient("$address/v1/").ask(png, "Table Recognition:", 3072)

        assertEquals("<fcel>p<nl>", answer.text)
        assertFalse(answer.capped)
        val request = Json.parseToJsonElement(sent).jsonObject
        assertEquals(0, request.getValue("temperature").jsonPrimitive.int)
        assertEquals(3072, request.getValue("max_tokens").jsonPrimitive.int)
        val content = request.getValue("messages").jsonArray.single().jsonObject.getValue("content").jsonArray
        val url = content[0].jsonObject.getValue("image_url").jsonObject.getValue("url").jsonPrimitive.content
        assertTrue(url, url.startsWith("data:image/png;base64,"))
        assertEquals(png.toList(), Base64.getDecoder().decode(url.substringAfter(",")).toList())
        assertEquals("Table Recognition:", content[1].jsonObject.getValue("text").jsonPrimitive.content)
    }

    @Test
    fun `an answer that ran to its cap says so`() = runBlocking {
        val address = serve { 200 to """{"choices":[{"message":{"content":"T T T T"},"finish_reason":"length"}]}""" }

        assertTrue(PictureVlClient(address).ask(byteArrayOf(1), "OCR:", 8).capped)
    }

    @Test
    fun `a server that refuses, or is not there, is told apart`() = runBlocking {
        val address = serve { 500 to "oops" }
        assertTrue(PictureVlClient(address).available())
        assertTrue(runCatching { PictureVlClient(address).ask(byteArrayOf(1), "OCR:", 8) }.exceptionOrNull() is IOException)

        val closed = ServerSocket(0, 0, java.net.InetAddress.getLoopbackAddress()).use { it.localPort }
        assertFalse(PictureVlClient("http://127.0.0.1:$closed").available())
    }

    // --- The recognizer, on a scripted model ---

    /** One model call: the task, the size of the picture it was shown, and whether that held any ink. */
    private data class Call(val prompt: String, val width: Int, val height: Int, val inked: Boolean = false)

    private class ScriptedModel(private val answer: (Call) -> VlAnswer) : PictureVlModel {
        val calls: MutableList<Call> = Collections.synchronizedList(ArrayList())
        override suspend fun ask(png: ByteArray, prompt: String, maxTokens: Int): VlAnswer {
            val shown = Image.makeFromEncoded(png).use { image ->
                Call(prompt, image.width, image.height, image.argbPixels().any { (it shr 16 and 0xFF) < 128 })
            }
            calls += shown.copy(inked = false)
            return answer(shown)
        }
    }

    private fun corners(left: Int, top: Int, right: Int, bottom: Int) =
        listOf(left, top, right, top, right, bottom, left, bottom).joinToString("") { "<|LOC_$it|>" }

    private val picture = raster(1000, 800) { it.clear(Color.WHITE) }

    @After
    fun closePicture() = picture.close()

    private fun recognizer(model: PictureVlModel, regions: List<LayoutDetection> = emptyList()) =
        VlPictureRecognizer(TableRecognizer(lineTexts = emptyList(), regions = regions, width = 1000, height = 800), picture, model)

    @Test
    fun `the page's lines come from one spotting of the whole picture, in its pixels`() = runBlocking {
        val model = ScriptedModel { VlAnswer("Week nine" + corners(100, 100, 500, 150) + "\n" + "x \\(y\\) z" + corners(100, 200, 400, 250), false) }
        val reader = recognizer(model)
        reader.layout()

        val quads = reader.lines()
        val lines = quads.mapIndexed(::PictureLine)
        val texts = reader.readLines(lines, masks = emptyList()) {}

        assertEquals(listOf(Call("Spotting:", 1000, 800)), model.calls)
        assertEquals(listOf(100f to 80f, 500f to 80f, 500f to 120f, 100f to 120f), quads[0].corners.map { it.x to it.y })
        assertEquals(listOf("Week nine", "x \\(y\\) z"), texts.map { it?.text })
        // Spotting gives no character edges: the marks on the page are laid over these lines' ink (EM9).
        assertTrue(texts.all { it?.edgesMeasured == false })
        assertTrue(reader.inlineMathInText && reader.formulasAvailable)
    }

    @Test
    fun `an answer that ran out of tokens is read again in halves, and a line read twice is kept once`() = runBlocking {
        val inked = raster(1000, 800) { canvas ->
            canvas.clear(Color.WHITE)
            org.jetbrains.skia.Paint().use { paint ->
                paint.color = Color.BLACK
                canvas.drawRect(org.jetbrains.skia.Rect.makeLTRB(100f, 600f, 500f, 650f), paint)
            }
        }
        // The page's answer repeats its first line until it runs out; each half shows what is in it.
        val model = ScriptedModel { call ->
            when {
                call.height == 800 -> VlAnswer("Top line" + corners(100, 100, 500, 150) + "\nTop line" + corners(100, 100, 500, 150), capped = true)
                call.inked -> VlAnswer("New line" + corners(100, 560, 500, 672), capped = false)
                else -> VlAnswer("Top line" + corners(100, 200, 500, 300), capped = false)
            }
        }
        val reader = VlPictureRecognizer(TableRecognizer(lineTexts = emptyList(), regions = emptyList(), width = 1000, height = 800), inked, model)
        reader.layout()

        val lines = reader.lines().mapIndexed(::PictureLine)
        val texts = reader.readLines(lines, emptyList()) {}.map { it?.text }

        assertEquals(3, model.calls.size)
        // Halves of 800 overlapping by 6% of it: 400 + 48 each.
        assertEquals(listOf(448, 448), model.calls.drop(1).map { it.height })
        assertEquals(listOf("Top line", "New line"), texts)
        inked.close()
    }

    /** Whiteboard 05: slanted handwriting puts a line's box over the next; different readings are two lines. */
    @Test
    fun `overlapping lines that read differently are both kept`() = runBlocking {
        val model = ScriptedModel {
            VlAnswer("whiteboard to cleaned up tech diagram" + corners(100, 100, 800, 180) + "\n" +
                "needs to be able to press" + corners(100, 130, 800, 210), false)
        }
        val reader = recognizer(model)
        reader.layout()

        assertEquals(2, reader.lines().size)
    }

    @Test
    fun `a paragraph region the page's spotting left empty is spotted on its own`() = runBlocking {
        val model = ScriptedModel { call ->
            when (call.width) {
                1000 -> VlAnswer("Title" + corners(100, 10, 400, 60), false)
                else -> VlAnswer("found here" + corners(0, 0, 900, 400), false)
            }
        }
        val reader = recognizer(model, listOf(
            detection("doc_title", 0.8f, box(90, 0, 410, 60), rank = 1),
            detection("text", 0.8f, box(100, 400, 600, 600), rank = 2),
        ))
        reader.layout()

        val lines = reader.lines().mapIndexed(::PictureLine)

        assertEquals(listOf(Call("Spotting:", 1000, 800), Call("Spotting:", 500, 200)), model.calls)
        assertEquals(listOf("Title", "found here"), reader.readLines(lines, emptyList()) {}.map { it?.text })
        assertTrue(lines[1].box.top >= 400f)
    }

    @Test
    fun `a table is read whole, and one that is not a table is spotted with the lines`() = runBlocking {
        val model = ScriptedModel { call ->
            when (call.prompt) {
                "Table Recognition:" -> VlAnswer(if (call.width == 300) "<fcel>only<nl><fcel>one<nl>" else "<fcel>p<fcel>q<nl><fcel>T<fcel>F<nl>", false)
                else -> VlAnswer("", false)
            }
        }
        val reader = recognizer(model)

        assertEquals(listOf(listOf("p", "q"), listOf("T", "F")), reader.tableCells(box(0, 0, 400, 200)))
        assertNull(reader.tableCells(box(0, 400, 300, 600)))
        reader.layout()
        reader.lines()

        assertEquals(listOf(Call("Spotting:", 1000, 800), Call("Spotting:", 300, 200)), model.calls.filter { it.prompt == "Spotting:" })
    }

    @Test
    fun `a formula is read without its delimiters`() = runBlocking {
        val reader = recognizer(ScriptedModel { VlAnswer("\\[\\int_{0}^{1} x\\,dx\\]", false) })

        assertEquals("\\int_{0}^{1} x\\,dx", reader.readFormula(box(0, 0, 200, 100)))
    }
}
