package com.vivenotes.ui.icons

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import com.vivenotes.ui.ribbon.ribbonStyle
import com.vivenotes.ui.ribbon.draw.DrawRibbon
import com.vivenotes.ui.ribbon.draw.DrawRibbonTags
import com.vivenotes.ui.ribbon.file.FileRibbon
import com.vivenotes.ui.ribbon.file.FileRibbonTags
import com.vivenotes.ui.ribbon.settings.SettingsRibbon
import com.vivenotes.ui.theme.ViveNotesTheme
import com.vivenotes.data.DeletedItem
import com.vivenotes.workspace.FileActions
import com.vivenotes.workspace.FilePane
import com.vivenotes.workspace.InkBrush
import com.vivenotes.workspace.WorkspaceState
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class RibbonIconArtworkTest {
    @Test
    fun interfaceAndEraserPaintTheOfficialRequestedArtwork() = runDesktopComposeUiTest(width = 1200, height = 300) {
        val references = mapOf(
            "settings-icon-interface" to officialSvg("display_settings_24px.svg"),
            DrawRibbonTags.icon(DrawRibbonTags.EraserTool) to officialSvg("ic_fluent_eraser_24_regular.svg"),
        )
        setContent {
            ViveNotesTheme(darkTheme = true) {
                Column {
                    SettingsRibbon(onInterface = {}, hardwareOpen = false, onHardware = {},
                        linkPreviews = false, onLinkPreviewsChange = {}, onAbout = {})
                    DrawRibbon(WorkspaceState.demo(), {})
                    references.forEach { (tag, icon) ->
                        Icon(icon, null, tint = ribbonStyle.normalText,
                            modifier = Modifier.size(18.dp).background(ribbonStyle.background).testTag("reference-$tag"))
                    }
                }
            }
        }
        assertArtworkMatchesReferences(references.keys)
    }

    /**
     * Android 591f742: a calligraphy pen shows Fluent's calligraphy nib, wholly in its own ink and
     * turned nib up like the ribbon's other pens; its kit card shows the nib as Fluent draws it.
     */
    @Test
    fun calligraphyPenShowsFluentsNibInItsInk() = runDesktopComposeUiTest(width = 1200, height = 300) {
        val red = Color(0xFFE53935)
        val demo = WorkspaceState.demo()
        val state = demo.setInkSettings(demo.inkSettings.withPen(0, demo.inkSettings.pen(0)
            .copy(brush = InkBrush.Calligraphy, colorArgb = red.toArgb(), colorFollowsTheme = false)))
        val penIcon = DrawRibbonTags.icon(DrawRibbonTags.pen(0))
        val marker = DrawRibbonTags.icon(DrawRibbonTags.pen(1))
        setContent {
            ViveNotesTheme(darkTheme = true) {
                Column {
                    DrawRibbon(state, {})
                    Icon(officialSvg("ic_fluent_calligraphy_pen_24_filled.svg", rotate = 180f), null, tint = red,
                        modifier = Modifier.size(18.dp).background(ribbonStyle.background).testTag("reference-$penIcon"))
                    Icon(DrawSymbols.CalligraphyPen, null, tint = ribbonStyle.normalText,
                        modifier = Modifier.size(20.dp).background(ribbonStyle.background).testTag("kit-nib"))
                    Icon(officialSvg("ic_fluent_calligraphy_pen_24_filled.svg"), null, tint = ribbonStyle.normalText,
                        modifier = Modifier.size(20.dp).background(ribbonStyle.background).testTag("reference-kit-nib"))
                    Icon(officialSvg("ic_fluent_calligraphy_pen_24_filled.svg", rotate = 180f), null, tint = ribbonStyle.normalText,
                        modifier = Modifier.size(18.dp).background(ribbonStyle.background).testTag("nib-$marker"))
                }
            }
        }
        assertArtworkMatchesReferences(listOf(penIcon, "kit-nib"))
        // The fountain pens keep their own glyph.
        val markerPixels = onNodeWithTag(marker, useUnmergedTree = true).captureToImage().toPixelMap()
        val nibPixels = onNodeWithTag("nib-$marker", useUnmergedTree = true).captureToImage().toPixelMap()
        assertTrue((0 until markerPixels.height).any { y -> (0 until markerPixels.width).any { x ->
            abs(markerPixels[x, y].red - nibPixels[x, y].red) > .2f } }, "the marker pen kept its own glyph")
    }

    @Test
    fun notebookCommandsPaintAndroidsTwoToneArtworkAndRunTheirActions() = runDesktopComposeUiTest(width = 2000, height = 300) {
        val references = mapOf(
            FileRibbonTags.icon(FileRibbonTags.CloseNotebook) to officialSvg("close_notebook_android.svg"),
            FileRibbonTags.icon(FileRibbonTags.ClosedNotebooks) to officialSvg("closed_notebooks_android.svg"),
        )
        val calls = mutableListOf<String>()
        val actions = object : FileActions {
            override fun openPane(pane: FilePane) { calls += "pane:$pane" }
            override fun closePane() {}
            override fun selectRevision(id: String) {}
            override fun restoreRevision() {}
            override fun restoreDeletedItem(item: DeletedItem) {}
            override fun reopenNotebook(id: String) {}
            override fun closeNotebook() {}
            override fun deleteNotebook() {}
            override fun exportNotebook() {}
            override fun importNotebook() {}
            override fun dismissTransfer() {}
        }
        setContent {
            ViveNotesTheme(darkTheme = true) {
                Column {
                    FileRibbon(notebookOpen = true, pageOpen = true, transferRunning = false,
                        actions = actions, onCloseNotebook = { calls += "close-notebook" }, onDeleteNotebook = {})
                    references.forEach { (tag, icon) ->
                        Icon(icon, null, tint = Color.Unspecified,
                            modifier = Modifier.size(18.dp).background(ribbonStyle.background).testTag("reference-$tag"))
                    }
                }
            }
        }
        assertArtworkMatchesReferences(references.keys)
        onNodeWithTag(FileRibbonTags.ClosedNotebooks).assertIsEnabled().performClick()
        onNodeWithTag(FileRibbonTags.CloseNotebook).assertIsEnabled().performClick()
        runOnIdle { assertEquals(listOf("pane:ClosedNotebooks", "close-notebook"), calls) }
    }

    private fun ComposeUiTest.assertArtworkMatchesReferences(tags: Collection<String>) {
        tags.forEach { tag ->
            val actual = onNodeWithTag(tag, useUnmergedTree = true).captureToImage().toPixelMap()
            val expected = onNodeWithTag("reference-$tag", useUnmergedTree = true).captureToImage().toPixelMap()
            assertEquals(expected.width, actual.width)
            assertEquals(expected.height, actual.height)
            for (y in 0 until actual.height) for (x in 0 until actual.width) {
                val a = actual[x, y]
                val e = expected[x, y]
                assertTrue(abs(a.red - e.red) < .02f && abs(a.green - e.green) < .02f &&
                    abs(a.blue - e.blue) < .02f && abs(a.alpha - e.alpha) < .02f,
                    "$tag differs from the official SVG at ($x, $y): $a vs $e")
            }
        }
    }

    /** Upstream SVG exports and exact Android glyph paths serve as independent artwork fixtures. */
    private fun officialSvg(file: String, rotate: Float = 0f): ImageVector {
        val svg = requireNotNull(javaClass.getResourceAsStream("/icons/$file")).use {
            DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it).documentElement
        }
        val viewBox = svg.getAttribute("viewBox").split(' ').map(String::toFloat)
        return ImageVector.Builder(file, 24.dp, 24.dp, viewBox[2], viewBox[3])
            .group(rotate = rotate, pivotX = viewBox[2] / 2f, pivotY = viewBox[3] / 2f) { group(translationX = -viewBox[0], translationY = -viewBox[1]) {
                val paths = svg.getElementsByTagName("path")
                for (index in 0 until paths.length) {
                    val attributes = paths.item(index).attributes
                    val fill = attributes.getNamedItem("fill")?.nodeValue
                    val color = if (fill?.startsWith('#') == true) Color(0xFF000000L or fill.drop(1).toLong(16)) else Color.Black
                    addPath(addPathNodes(attributes.getNamedItem("d").nodeValue), fill = SolidColor(color))
                }
            } }.build()
    }
}
