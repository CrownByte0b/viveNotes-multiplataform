package com.vivenotes.pdf

import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import com.vivenotes.byteink.kit.*
import com.vivenotes.data.*
import com.vivenotes.data.db.*
import com.vivenotes.diagnostics.DebugLog
import com.vivenotes.ink.toEntity
import com.vivenotes.model.*
import com.vivenotes.model.ink.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import java.nio.file.Files
import java.io.File
import kotlin.math.abs
import kotlin.test.*

class PdfRenderingTest {
    @Test
    fun svgArtworkExportsAsVectorPathsAndRetainsTheOriginalAttachment() = runBlocking {
        fixture { repository, attachments, page, directory, exporter ->
            val source = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 80 40"><path fill="red" d="M40 0h40v40H40z"/></svg>""".encodeToByteArray()
            val picture = assertNotNull(attachments.import(source))
            repository.saveDoc(page, PageDoc(style = style, outlines = listOf(
                Outline.Image("svg", x = 100f, y = 100f, width = 400f, height = 200f,
                    attachmentId = picture.attachmentId),
            )))
            val plan = exporter.plan(PdfExportRequest(page, null, PdfExportOptions(includeRuling = false)))
            val output = File(directory, "vector-svg.pdf")
            exporter.write(plan, output.path)
            Loader.loadPDF(output).use { pdf ->
                val rendered = PDFRenderer(pdf).renderImageWithDPI(0, 160f)
                assertEquals(0xffff0000.toInt(), rendered.getRGB(400, 200))
                assertEquals(0xffffffff.toInt(), rendered.getRGB(150, 200))
                val resources = pdf.getPage(0).resources
                assertTrue(resources.xObjectNames.none {
                    resources.getXObject(it) is org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
                }, "SVG must reach the PDF as vector paths")
            }
            assertContentEquals(source, attachments.bytes(picture.attachmentId))
        }
    }
    private suspend fun fixture(block: suspend (NotesRepository, AttachmentStore, String, File, PdfExporter) -> Unit) {
        val directory = Files.createTempDirectory("vive-pdf-render").toFile()
        val db = NotesDatabase.create(File(directory, "notes.db"))
        val repository = NotesRepository(db)
        val attachments = AttachmentStore(File(directory, "attachments"), db)
        val section = repository.createSection(repository.createNotebook("Book"), "Section")
        val page = repository.createPage(section, "Title that must not enter logs")
        val exporter = PdfExporter(repository, attachments)
        try { block(repository, attachments, page, directory, exporter) }
        finally { exporter.release(); db.close(); directory.deleteRecursively() }
    }
    private val style = PageStyle(hideTitle = true, paper = PaperSize.A4, ruleLines = RuleLines.None)

    @Test
    fun newSolidsKeepTheirFillAndOpenBoreInThePreviewAndSavedPdf() = runBlocking {
        fixture { repository, _, page, directory, exporter ->
            val paper = 0xffe7d9b4.toInt()
            val blue = 0xff3584e4.toInt()
            val outlines = listOf(Triple(ShapeKind.HollowCylinder, 20f, 20f),
                Triple(ShapeKind.Hemisphere, 300f, 20f), Triple(ShapeKind.Frustum, 20f, 230f)).map { (kind, x, y) ->
                Outline.Shape(id = kind.name, kind = kind,
                    segments = seedSegments(kind, x, y, x + 240f, y + 180f) { "edge" },
                    fillArgb = blue).withRecomputedBounds()
            }
            val doc = PageDoc(style = style.copy(backgroundArgb = paper), outlines = outlines)
            repository.saveDoc(page, doc)
            val plan = exporter.plan(PdfExportRequest(page, null, PdfExportOptions(includeRuling = false)))
            val preview = assertNotNull(exporter.preview(plan, 0, plan.paper.widthDp.toInt())).toPixelMap()
            fun check(pixel: (Int, Int) -> Int) {
                assertEquals(paper, pixel(140, 54), "tube bore is filled")
                assertEquals(blue, pixel(245, 54), "tube annulus is missing")
                assertEquals(blue, pixel(420, 60), "hemisphere dome is missing")
                assertEquals(blue, pixel(140, 330), "frustum body is missing")
            }
            check { x, y -> preview[x, y].toArgb() }
            val output = File(directory, "educational-solids.pdf")
            exporter.write(plan, output.path)
            Loader.loadPDF(output).use { pdf ->
                val rendered = PDFRenderer(pdf).renderImageWithDPI(0, 160f)
                check(rendered::getRGB)
            }
            assertEquals(doc, (repository.loadDoc(page) as PageLoad.Loaded).doc)
        }
    }

    @Test
    fun scriptsQuotesHeadingsAndNumberingUseAndroidsExportMetrics() = runBlocking {
        val layout = PdfTextMeasurer().layout(listOf(
            Block("script", runs = listOf(Run("H"), Run("2", setOf(Mark.Subscript, Mark.FontSize(20))), Run("O"))),
            Block("quote", type = BlockType.Quote, runs = listOf(Run("Quoted"))),
            Block("heading", type = BlockType.Heading1, runs = listOf(Run("Heading"))),
            Block("first", type = BlockType.Numbered, runs = listOf(Run("One"))),
            Block("second", type = BlockType.Numbered, runs = listOf(Run("Two"))),
            Block("plain", runs = listOf(Run("Break"))),
            Block("restart", type = BlockType.Numbered, runs = listOf(Run("One again"))),
        ), 600f, PdfCanvasColors.forPage(style))
        val script = layout.paragraphs.first().layout.layoutInput.text.spanStyles.first { it.start == 1 }
        assertEquals(15f, script.item.fontSize.value, "Android ScriptSizeSpan multiplies by 0.75")
        assertEquals(4f, layout.paragraphs[1].leading, "Android QuoteSpan's stripe and gap")
        assertEquals(15f * 1.55f, layout.paragraphs[2].layout.layoutInput.style.fontSize.value)
        assertEquals(listOf(null, null, null, 1, 2, null, 1), layout.paragraphs.map { it.ordinal })
    }

    /** The canvas's heading blue exports too; a colour given to the heading's text stays its own. */
    @Test
    fun headingsExportInTheCanvasHeadingBlue() = runBlocking {
        val red = 0xFFE53935.toInt()
        val layout = PdfTextMeasurer().layout(listOf(
            Block("h2", type = BlockType.Heading2, runs = listOf(Run("Blue"), Run("Red", setOf(Mark.TextColor(red))))),
            Block("plain", runs = listOf(Run("Ink"))),
        ), 600f, PdfCanvasColors.forPage(style))
        val heading = layout.paragraphs[0].layout.layoutInput.text.spanStyles
        assertEquals(0xFF0071E3.toInt(), heading.first { it.start == 0 }.item.color.toArgb())
        assertEquals(red, heading.first { it.start == 4 }.item.color.toArgb())
        assertEquals(PdfCanvasColors.forPage(style).textArgb,
            layout.paragraphs[1].layout.layoutInput.text.spanStyles.single().item.color.toArgb())
    }

    @Test
    fun invalidInlineEquationsKeepTheirLatexFallbackAndPaperDefaultsComeFromThePage() = runBlocking {
        fixture { repository, _, page, _, exporter ->
            val source = "\\frac{"
            val doc = PageDoc(style = style.copy(orientation = Orientation.Landscape,
                margins = PrintMargins(topInches = 4f, bottomInches = .5f, leftInches = 0f, rightInches = .25f)),
                outlines = listOf(Outline.Text("invalid", blocks = listOf(Block(id = "block", runs = listOf(
                    Run("\uFFFC", setOf(Mark.Equation(source)))))))))
            repository.saveDoc(page, doc)
            val options = exporter.defaultOptionsFor(page)
            assertEquals(PaperSize.A4, options.paper)
            assertEquals(Orientation.Landscape, options.orientation)
            assertEquals(PrintMargins(1f, .5f, 0f, .25f), options.margins)
            val measured = PageMeasurer().measure(page, "", 0L, doc, emptyList(),
                PdfPaper.of(PaperSize.A4, Orientation.Landscape))
            try { assertEquals(source, measured.texts.values.single().layout.text) }
            finally { measured.close() }
        }
    }

    @Test
    fun imagesBackgroundShapesTypedAndInkOnlyTablesSurviveTheVectorPdf() = runBlocking {
        fixture { repository, attachments, page, directory, exporter ->
            val bytes = Surface.makeRasterN32Premul(40, 40).use { surface ->
                surface.canvas.clear(0x00000000)
                surface.makeImageSnapshot().use { image -> image.encodeToData(EncodedImageFormat.PNG)!!.use { it.bytes } }
            }
            val image = attachments.import(bytes)!!
            var id = 0
            val shape = Outline.Shape("shape", x = 400f, y = 100f, width = 200f, height = 200f,
                segments = seedSegments(ShapeKind.Rectangle, 400f, 100f, 600f, 300f) { "edge-${id++}" },
                fillArgb = 0xff00cc00.toInt(), borderArgb = 0xffffffff.toInt(), borderFollowsTheme = true, borderWidth = 8f)
            val table = Outline.Table("typed", x = 100f, y = 500f, width = 400f, columns = listOf(200f, 200f),
                rows = listOf(TableRow("row", 120f, listOf(TableCell("a", listOf(Block.of("Visible cell"))),
                    TableCell("b", listOf(Block.of("Second cell")))))), headerRow = true,
                borderArgb = 0xffffffff.toInt(), borderFollowsTheme = true, borderWidth = 4f)
            val inkTable = table.copy(id = "ink", y = 800f, headerRow = false, fillArgb = 0xffeeee00.toInt(), inkOnly = true,
                rows = listOf(TableRow("empty", 120f, listOf(TableCell("c", emptyList()), TableCell("d", emptyList())))))
            val doc = PageDoc(style = style, outlines = listOf(
                Outline.Image("image", x = 100f, y = 100f, width = 200f, height = 200f,
                    attachmentId = image.attachmentId, backgroundArgb = 0xffcc0000.toInt()), shape, table, inkTable))
            repository.saveDoc(page, doc)
            val plan = exporter.plan(PdfExportRequest(page, null, PdfExportOptions(includeRuling = false)))
            val out = File(directory, "objects.pdf")
            exporter.write(plan, out.path)
            Loader.loadPDF(out).use { pdf ->
                val rendered = PDFRenderer(pdf).renderImageWithDPI(0, 160f)
                assertEquals(0xffcc0000.toInt(), rendered.getRGB(180, 180), "transparent picture's stored background")
                assertEquals(0xff00cc00.toInt(), rendered.getRGB(500, 200), "shape fill")
                assertEquals(0xffeeee00.toInt(), rendered.getRGB(180, 850), "ink-only table fill")
                assertTrue((120..300).any { x -> (530..560).any { y ->
                    (rendered.getRGB(x, y) and 0xffffff) < 0x808080 } }, "typed table text")
                val content = pdf.getPage(0).contents.use { it.readBytes().decodeToString() }
                assertTrue(content.contains(" m") || content.contains(" l"), "content is vector paths")
                assertFalse(content.contains("/Im0 Do") && content.length < 100, "the whole page must not be a screenshot")
            }
            assertEquals(doc, (repository.loadDoc(page) as PageLoad.Loaded).doc, "export must not edit the page")
        }
    }

    @Test
    fun erasedInkExportsOnlyItsLiveFragmentsAndKeepsExplicitWhite() = runBlocking {
        fixture { repository, _, page, directory, exporter ->
            repository.saveDoc(page, PageDoc(style = style))
            val pen = ViveInkTool(sizeDp = 12f, colorArgb = 0xffffffff.toInt(), colorFollowsTheme = true)
            val stroke = pen.complete(Stroke(pen.brush, MutableStrokeInputBatch().apply {
                add(InputToolType.MOUSE, 100f, 300f, 0L); add(InputToolType.MOUSE, 600f, 300f, 80L)
            }), "stroke", page, 0, 1L).row.toEntity()
            repository.addStroke(stroke)
            val mask = ViveBrushes.eraseMask(MutableStrokeInputBatch().apply {
                add(InputToolType.MOUSE, 350f, 260f, 0L); add(InputToolType.MOUSE, 350f, 340f, 30L)
            }, 30f)
            val erase = ViveInkCodec.encodeErase(mask, "erase", page, InkEraseMode.Normal, 2L, listOf(stroke.id))
            repository.addPartialErase(InkEraseEntity(erase.id, page, EraserMode.Normal, erase.sizeDp, erase.points,
                erase.enc, erase.createdAt), listOf(stroke.id))
            val whitePen = ViveInkTool(sizeDp = 12f, colorArgb = 0xffffffff.toInt(), colorFollowsTheme = false)
            repository.addStroke(whitePen.complete(Stroke(whitePen.brush, MutableStrokeInputBatch().apply {
                add(InputToolType.MOUSE, 100f, 500f, 0L); add(InputToolType.MOUSE, 600f, 500f, 80L)
            }), "white", page, 0, 4L).row.toEntity())
            val plan = exporter.plan(PdfExportRequest(page, null, PdfExportOptions(includeRuling = false)))
            val out = File(directory, "ink.pdf")
            exporter.write(plan, out.path)
            Loader.loadPDF(out).use { pdf ->
                val rendered = PDFRenderer(pdf).renderImageWithDPI(0, 160f)
                assertTrue((rendered.getRGB(200, 300) and 0xffffff) < 0x404040)
                assertEquals(0xffffffff.toInt(), rendered.getRGB(350, 300), "partial erase stays cut")
                assertEquals(0xffffffff.toInt(), rendered.getRGB(200, 500), "explicit white stays white")
            }
            assertContentEquals(stroke.points, repository.inkFor(page).first { it.id == stroke.id }.points)
        }
    }

    /**
     * Android 6d04004: highlighters export the way the screen draws them. Two that cross are one flat
     * band, pen ink written before a highlighter is not tinted by it, what lies under one (here a black
     * square) keeps its dark marks, and the layer stays vector.
     */
    @Test
    fun highlightersExportAsOneFlatBandUnderThePen() = runBlocking {
        fixture { repository, _, page, directory, exporter ->
            val black = 0xff000000.toInt()
            repository.saveDoc(page, PageDoc(style = style, outlines = listOf(
                Outline.Shape(id = "square", kind = ShapeKind.Rectangle,
                    segments = seedSegments(ShapeKind.Rectangle, 300f, 170f, 340f, 230f) { "edge" },
                    borderArgb = black, fillArgb = black).withRecomputedBounds(),
            )))
            suspend fun line(tool: ViveInkTool, id: String, seq: Int, x0: Float, y0: Float, x1: Float, y1: Float) =
                repository.addStroke(tool.complete(Stroke(tool.brush, MutableStrokeInputBatch().apply {
                    add(InputToolType.MOUSE, x0, y0, 0L); add(InputToolType.MOUSE, x1, y1, 10L)
                }), id, page, seq, 1L + seq).row.toEntity())
            val pen = ViveInkTool(sizeDp = 12f, colorArgb = 0xff000000.toInt(), colorFollowsTheme = false)
            val highlighter = ViveInkTool(ViveBrushes.HIGHLIGHTER, colorArgb = 0x66ffeb3b, sizeDp = 40f,
                colorFollowsTheme = false)
            line(pen, "pen", 0, 100f, 300f, 400f, 300f)
            line(highlighter, "down", 1, 250f, 150f, 250f, 450f)
            line(highlighter, "across", 2, 150f, 200f, 350f, 200f)
            val plan = exporter.plan(PdfExportRequest(page, null, PdfExportOptions(includeRuling = false)))
            fun check(pixel: (Int, Int) -> Int) {
                fun channels(argb: Int) = listOf(argb shr 16 and 0xff, argb shr 8 and 0xff, argb and 0xff)
                val alone = channels(pixel(250, 400))
                assertTrue(alone[2] < alone[0] - 60, "the highlighter is missing: $alone")
                val crossing = channels(pixel(250, 200))
                assertTrue(alone.indices.all { abs(alone[it] - crossing[it]) <= 6 },
                    "the crossing darkened: $alone became $crossing")
                val penUnder = channels(pixel(250, 300))
                assertTrue(penUnder.all { it < 64 }, "the highlighter tinted the pen ink: $penUnder")
                val squareUnder = channels(pixel(320, 200))
                assertTrue(squareUnder.all { it < 64 }, "the highlighter tinted what lies under it: $squareUnder")
            }
            val preview = assertNotNull(exporter.preview(plan, 0, plan.paper.widthDp.toInt())).toPixelMap()
            check { x, y -> preview[x, y].toArgb() }
            val output = File(directory, "highlighters.pdf")
            exporter.write(plan, output.path)
            Loader.loadPDF(output).use { pdf ->
                check(PDFRenderer(pdf).renderImageWithDPI(0, 160f)::getRGB)
                val resources = pdf.getPage(0).resources
                assertTrue(resources.xObjectNames.none {
                    resources.getXObject(it) is org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
                }, "highlighter ink must reach the PDF as vector paths")
            }
        }
    }

    @Test
    fun previewCacheRespectsRulingAndPaperAndStoredBackground() = runBlocking {
        fixture { repository, _, page, _, exporter ->
            repository.saveDoc(page, PageDoc(style = style.copy(ruleLines = RuleLines.GridSmall, backgroundArgb = 0xff112233.toInt())))
            val options = PdfExportOptions(includeRuling = false)
            val noRules = exporter.plan(PdfExportRequest(page, null, options))
            val plain = exporter.preview(noRules, 0, 600)!!.toPixelMap()
            assertEquals(0xff112233.toInt(), plain[100, 100].toArgb())
            val withRules = exporter.plan(PdfExportRequest(page, null, options.copy(includeRuling = true)))
            val ruled = exporter.preview(withRules, 0, 600)!!.toPixelMap()
            assertTrue((20..580).any { x -> (20..780).any { y -> plain[x, y] != ruled[x, y] } })
            val landscape = exporter.plan(PdfExportRequest(page, null, options.copy(orientation = Orientation.Landscape)))
            val preview = exporter.preview(landscape, 0, 600)!!
            assertTrue(preview.width > preview.height)
            assertNull(exporter.preview(landscape, -1, 600))
            assertNull(exporter.preview(landscape, landscape.sheetCount, 600))
        }
    }

    @Test
    fun failureAndCancellationPreserveTheDestinationAndCleanStagingFilesAndLogsExcludeContents() = runBlocking {
        fixture { repository, _, page, directory, _ ->
            repository.saveDoc(page, PageDoc(style = style, outlines = listOf(Outline.Text("text", blocks = listOf(Block.of("private body"))))))
            val logs = mutableListOf<String>()
            val exporter = PdfExporter(repository, log = DebugLog(true, logs::add))
            val plan = exporter.plan(PdfExportRequest(page, null, PdfExportOptions()))
            val out = File(directory, "existing.pdf").apply { writeText("keep original") }
            assertFailsWith<CancellationException> { exporter.write(plan, out.path) { _, _ -> throw CancellationException() } }
            assertEquals("keep original", out.readText())
            assertFailsWith<IllegalStateException> { exporter.write(plan, out.path) { _, _ -> error("write failed") } }
            assertEquals("keep original", out.readText())
            assertTrue(directory.listFiles()!!.none { it.name.endsWith(".part") })
            exporter.write(plan, out.path)
            assertTrue(logs.any { it.contains("[pdf] wrote 1 sheets") })
            assertTrue(logs.any { it.contains("[pdf] write failed") })
            assertFalse(logs.any { it.contains("private body") || it.contains("Title that") || it.contains(out.path) })
            exporter.release()
        }
    }
}
