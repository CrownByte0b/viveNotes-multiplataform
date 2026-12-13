package com.vivenotes.ink

import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import com.vivenotes.byteink.kit.ViveBrushes
import com.vivenotes.byteink.kit.ViveInkCodec
import com.vivenotes.data.InkEdit
import com.vivenotes.data.automaticColorOr
import com.vivenotes.data.NotesLibrary
import com.vivenotes.workspace.*
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.*

class InkToolsTest {
    @Test
    fun automaticPenAndFixedHighlighterUseTheCatalogRules() {
        val defaults = InkSettings()
        for (automatic in listOf(0xff000000.toInt(), 0xffffffff.toInt())) {
            val pen = defaults.byteInkTool(InkTool.Pen, automatic)
            assertEquals(automatic, pen.colorArgb)
            assertEquals(true, pen.colorFollowsTheme)
            assertEquals(1.5f, pen.sizeDp)
            assertEquals(1, pen.stabilization)
            val highlighter = defaults.byteInkTool(InkTool.Highlighter, automatic)
            assertEquals(ViveBrushes.HIGHLIGHTER, highlighter.familyId)
            assertEquals(false, highlighter.colorFollowsTheme)
            assertEquals(0x66ffeb3b, highlighter.colorArgb)
            assertEquals(0, highlighter.stabilization)
        }
    }

    /** Android 26615dd: an automatic pen keeps its pure black or white in the row, not the page ink. */
    @Test
    fun automaticPenStrokesAreStoredInThePensOwnColourAndPaintedInThePagesInk() {
        val inputs = MutableStrokeInputBatch().apply {
            add(InputToolType.MOUSE, 10f, 50f, 0L)
            add(InputToolType.MOUSE, 90f, 50f, 80L)
        }
        for ((own, pageInk) in listOf(0xff000000.toInt() to 0xff1b1b1b.toInt(), 0xffffffff.toInt() to 0xffe6e6e6.toInt())) {
            val pen = InkPenSettings(colorArgb = own, colorFollowsTheme = true)
            val tool = InkSettings(pen = pen).byteInkTool(InkTool.Pen, pageInk)
            assertEquals(pageInk, tool.brush.colorIntArgb, "the wet stroke is drawn in the page ink")
            val stored = tool.complete(Stroke(tool.brush, inputs), "s", "p", 0, 1L).forStorage(pen)
            assertEquals(own, stored.row.colorArgb)
            assertEquals(true, stored.row.colorFollowsTheme)
            assertEquals(own, stored.stroke.brush.colorIntArgb)
            assertEquals(own, stored.canonicalStroke.brush.colorIntArgb)
            assertEquals(pageInk, automaticColorOr(stored.row.colorArgb, stored.row.colorFollowsTheme, pageInk))
            assertEquals(own, stored.desktopEdit().row.colorArgb)
        }
        val fixed = InkPenSettings(colorArgb = 0xff123456.toInt(), colorFollowsTheme = false)
        val fixedTool = InkSettings(pen = fixed).byteInkTool(InkTool.Pen, 0xff1b1b1b.toInt())
        val fixedStroke = fixedTool.complete(Stroke(fixedTool.brush, inputs), "f", "p", 0, 1L)
        assertSame(fixedStroke, fixedStroke.forStorage(fixed))
        val highlighterTool = InkSettings().byteInkTool(InkTool.Highlighter, 0xff1b1b1b.toInt())
        val highlighted = highlighterTool.complete(Stroke(highlighterTool.brush, inputs), "h", "p", 0, 1L)
        assertSame(highlighted, highlighted.forStorage(InkPenSettings()))
    }

    @Test
    fun everyConfiguredBrushAndHighlighterRetainTheirStyleThroughDatabaseReopen() = runBlocking {
        val directory = Files.createTempDirectory("ink-tools").toFile()
        try {
            val expectedFamilies = mapOf(InkBrush.Marker to ViveBrushes.MARKER,
                InkBrush.PressurePen to ViveBrushes.PRESSURE_PEN,
                InkBrush.Calligraphy to ViveBrushes.calligraphy(ViveBrushes.DEFAULT_CALLIGRAPHY_PRESSURE),
                InkBrush.DashedLine to ViveBrushes.DASHED_LINE)
            val settings = expectedFamilies.keys.map { brush ->
                InkSettings(pen = InkPenSettings(brush, 7.5f, 0xff123456.toInt(), false)) to InkTool.Pen
            } + (InkSettings(highlighter = InkHighlighterSettings(27.5f, 0x66654321)) to InkTool.Highlighter)
            val inputs = MutableStrokeInputBatch().apply {
                add(InputToolType.MOUSE, 10f, 50f, 0L)
                add(InputToolType.MOUSE, 90f, 50f, 80L)
            }
            val originals = mutableListOf<com.vivenotes.data.db.InkStrokeEntity>()
            val pageId = NotesLibrary.open(directory).use { library ->
                val repository = library.repository
                val notebook = repository.createNotebook("Brush contract")
                val section = repository.createSection(notebook, "Ink")
                val page = repository.createPage(section)
                settings.forEachIndexed { index, (preference, tool) ->
                    val configured = preference.byteInkTool(tool, 0xffffffff.toInt())
                    val authored = configured.complete(Stroke(configured.brush, inputs), "stroke-$index", page, index, index + 1L)
                    val row = authored.row.toEntity()
                    originals += row
                    repository.applyInkEdit(page, InkEdit.AddStroke(row))
                    assertEquals(if (tool == InkTool.Pen) expectedFamilies[preference.pen.brush] else ViveBrushes.HIGHLIGHTER,
                        row.brushFamily)
                    assertEquals(if (tool == InkTool.Pen) 7.5f else 27.5f, row.sizeDp)
                    assertEquals(if (tool == InkTool.Pen) 0xff123456.toInt() else 0x66654321, row.colorArgb)
                    assertEquals(false, row.colorFollowsTheme)
                }
                page
            }
            NotesLibrary.open(directory).use { library ->
                val rows = library.repository.inkFor(pageId)
                assertEquals(5, rows.size)
                val loaded = library.repository.loadInk(pageId).desktopGeometry()
                assertEquals(5, loaded.projections.size)
                originals.forEach { original ->
                    val row = rows.single { it.id == original.id }
                    assertEquals(original.brushFamily, row.brushFamily)
                    assertEquals(original.colorArgb, row.colorArgb)
                    assertEquals(original.sizeDp, row.sizeDp)
                    assertContentEquals(original.points, row.points)
                    val decoded = assertNotNull(ViveInkCodec.decode(row.toByteInk()))
                    assertEquals(original.colorArgb, decoded.brush.colorIntArgb)
                    assertEquals(original.sizeDp, decoded.brush.size)
                    assertEquals(decoded.shape.computeBoundingBox(), loaded.projections.single { it.id == row.id }.stroke.shape.computeBoundingBox())
                }
            }
        } finally { directory.deleteRecursively() }
    }
}
