package com.vivenotes.picturereading

import com.vivenotes.ai.AiModelCatalog
import com.vivenotes.ai.AiModelInstallState
import com.vivenotes.ai.AiModelStore
import com.vivenotes.ai.FormulaEngine
import com.vivenotes.ai.OnnxInkRecognitionEngine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.text.Normalizer
import kotlin.time.TimeSource

/**
 * Convert to text over real photographs: opt-in, because the pictures are not the project's to
 * publish. `VIVE_PICTURE_SAMPLES=<dir>` names a folder holding `whiteboards/` (photos and the
 * corpus's `metadata.jsonl` transcriptions), `lecture-notes/` and `tables/`; the development profile
 * must hold the layout model and UniMERNet Small. Every picture is read and written to
 * `VIVE_PICTURE_OUTPUT` (default `build/picture-samples`) as Markdown — words underlined on the page
 * in `<u>…</u>`, highlighted ones in `==…==` — with the whiteboards' character error rate against
 * their transcriptions, on the words alone, in `report.txt`. With `VIVE_PICTURE_VL_URL` naming a
 * PaddleOCR-VL server (llama-server), the pictures are read through it.
 *
 * The bounds are loose on purpose: this is where a regression in reading order or assembly shows up
 * as a jump, not a benchmark of the models.
 */
class PictureSamplesTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun `sample photographs read into notes`() = runBlocking {
        val samples = System.getenv("VIVE_PICTURE_SAMPLES")?.let(::File)?.takeIf { it.isDirectory }
        assumeTrue("VIVE_PICTURE_SAMPLES is not set", samples != null)
        val models = seededStore() ?: return@runBlocking assumeTrue("the development profile lacks the models", false)
        val output = (System.getenv("VIVE_PICTURE_OUTPUT")?.let(::File) ?: File("build/picture-samples")).apply { mkdirs() }
        val engine = OnnxInkRecognitionEngine(models)
        val vl: (suspend () -> PictureVlModel?)? = System.getenv("VIVE_PICTURE_VL_URL")?.takeIf(String::isNotBlank)
            ?.let(::PictureVlClient)?.let { client -> { client.takeIf { it.available() } } }
        val reader = DesktopPictureReader(engine, models, vl = vl)
        val report = StringBuilder()
        try {
            val transcriptions = File(samples, "whiteboards/metadata.jsonl").takeIf { it.isFile }?.readLines()
                ?.filter { it.isNotBlank() }
                ?.associate { line ->
                    val row = Json.parseToJsonElement(line).jsonObject
                    row.getValue("file_name").jsonPrimitive.content to row.getValue("transcription").jsonPrimitive.content
                }.orEmpty()
            var errors = 0
            var characters = 0
            val pictures = listOf("whiteboards", "lecture-notes", "tables").flatMap { folder ->
                File(samples!!, folder).listFiles().orEmpty()
                    .filter { it.extension.lowercase() in setOf("webp", "jpg", "jpeg", "png", "gif") }.sortedBy { it.name }
                    .map { folder to it }
            }
            pictures.forEach { (folder, picture) ->
                val started = TimeSource.Monotonic.markNow()
                val document = withTimeout(10 * 60_000) { reader.read(picture.readBytes()) }
                val elapsed = started.elapsedNow().inWholeMilliseconds
                val markdown = document.markdown(marked = false)
                File(output, "$folder-${picture.nameWithoutExtension}.md").writeText(document.markdown(marked = true))
                val counts = document.elements.groupingBy { it::class.simpleName }.eachCount()
                val line = StringBuilder("$folder/${picture.name}: ${elapsed} ms, $counts")
                transcriptions[picture.name]?.let { truth ->
                    val expected = normalized(truth)
                    val actual = normalized(markdown)
                    val distance = editDistance(expected, actual)
                    errors += distance
                    characters += expected.length
                    line.append(", CER %.3f".format(distance.toFloat() / expected.length.coerceAtLeast(1)))
                }
                assertTrue("${picture.name} read as nothing", !document.isEmpty)
                report.appendLine(line)
            }
            if (characters > 0) report.appendLine("whiteboards CER %.3f".format(errors.toFloat() / characters))
            File(output, "report.txt").writeText(report.toString())
            println(report)
            if (characters > 0) assertTrue(report.toString(), errors.toFloat() / characters < MAX_WHITEBOARD_CER)
        } finally {
            engine.close()
            models.close()
        }
    }

    private suspend fun seededStore(): AiModelStore? {
        val seedRoot = System.getProperty("vivenotes.test.formulaModels")?.let(::File) ?: return null
        val wanted = AiModelCatalog.formulaArtifacts(FormulaEngine.UniMerNetSmall).map {
            "${AiModelStore.slot(FormulaEngine.UniMerNetSmall)}/${it.fileName}" to it.bytes
        } + AiModelCatalog.pictureLayoutArtifacts.map { "${AiModelStore.PICTURE_LAYOUT_SLOT}/${it.fileName}" to it.bytes }
        if (wanted.any { (path, bytes) -> File(seedRoot, path).length() != bytes }) return null
        val root = temporary.newFolder()
        wanted.forEach { (path, _) ->
            val target = File(root, path).apply { parentFile.mkdirs() }.toPath()
            val source = File(seedRoot, path).toPath()
            runCatching { Files.createLink(target, source) }.getOrElse { Files.copy(source, target) }
        }
        val store = AiModelStore(root)
        withTimeout(120_000) {
            store.state.first { it.pictureLayout == AiModelInstallState.Installed && it.formulaReady }
        }
        return store
    }

    private fun PictureDocument.markdown(marked: Boolean): String = elements.joinToString("\n\n") { element ->
        when (element) {
            is PictureElement.Paragraph -> when (element.style) {
                ParagraphStyle.Title -> "# "
                ParagraphStyle.Heading -> "## "
                ParagraphStyle.Bullet -> "- "
                ParagraphStyle.Body -> ""
            } + if (marked) element.pieces.marked() else element.pieces.written()
            is PictureElement.Formula -> "$$ ${element.latex} $$"
            is PictureElement.Figure -> "[figure ${element.box.width.toInt()}x${element.box.height.toInt()}]"
            is PictureElement.Table -> element.cells.mapIndexed { index, row ->
                val line = row.joinToString(" | ", "| ", " |") { it.replace("|", "\\|") }
                if (index == 0) line + "\n" + row.joinToString(" | ", "| ", " |") { "---" } else line
            }.joinToString("\n")
        }
    } + "\n"

    /** [written] with the words' marks: `<u>…</u>` underlined, `==…==` highlighted. */
    private fun List<TextPiece>.marked(): String = map { piece ->
        if (piece !is TextPiece.Words) return@map listOf(piece).written()
        var text = listOf(piece).written()
        if (piece.emphasis.underline) text = "<u>$text</u>"
        if (piece.emphasis.highlight != null) text = "==$text=="
        text
    }.filter { it.isNotEmpty() }.joinToString(" ")

    /** Letters and digits only, lower case, single spaces: what the corpus's transcriptions can be held to. */
    private fun normalized(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC)
        .replace(Regex("\\$\\$.*?\\$\\$", RegexOption.DOT_MATCHES_ALL), " ")
        .replace(Regex("\\\\\\(.*?\\\\\\)"), " ")
        .replace(Regex("\\[figure [^]]*]"), " ")
        .replace(Regex("[^0-9A-Za-z]+"), " ")
        .lowercase().trim().replace(Regex(" +"), " ")

    private fun editDistance(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val current = IntArray(b.length + 1)
            current[0] = i
            for (j in 1..b.length) {
                current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            previous = current
        }
        return previous[b.length]
    }

    private companion object {
        /** The prototype read the corpus's text at 0.35 with the same OCR; formulas take some of it away. */
        const val MAX_WHITEBOARD_CER = 0.5f
    }
}
