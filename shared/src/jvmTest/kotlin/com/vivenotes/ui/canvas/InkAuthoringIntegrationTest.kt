package com.vivenotes.ui.canvas

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.*
import com.vivenotes.byteink.kit.ViveInkCodec
import com.vivenotes.data.InkEdit
import com.vivenotes.ink.toByteInk
import com.vivenotes.ink.desktopGeometry
import com.vivenotes.model.ink.InkPage
import com.vivenotes.model.ink.InkSample
import com.vivenotes.model.ink.VisibleInkStroke
import com.vivenotes.ui.ribbon.draw.DrawRibbonTags
import com.vivenotes.ui.shell.WorkspaceScreen
import com.vivenotes.ui.theme.ViveNotesTheme
import com.vivenotes.workspace.InkSettings
import com.vivenotes.workspace.InkHighlighterSettings
import com.vivenotes.workspace.InkPenSettings
import com.vivenotes.workspace.InkTool
import com.vivenotes.workspace.WorkspaceState
import com.vivenotes.workspace.RibbonTab
import kotlin.math.abs
import kotlin.test.*

@OptIn(ExperimentalTestApi::class)
class InkAuthoringIntegrationTest {
    @Test
    fun ribbonChoosesEachDrawingToolAndEscapeDisarmsIt() = runDesktopComposeUiTest(width = 1500, height = 900) {
        val state = mutableStateOf(WorkspaceState.demo().copy(activeTab = RibbonTab.Draw))
        setContent { ViveNotesTheme { WorkspaceScreen(state.value, { state.value = it(state.value) }) } }
        for ((tag, tool) in listOf(DrawRibbonTags.PenTool to InkTool.Pen,
            DrawRibbonTags.HighlighterTool to InkTool.Highlighter, DrawRibbonTags.EraserTool to InkTool.Eraser)) {
            onNodeWithTag(tag).performClick().assertIsSelected()
            runOnIdle { assertEquals(tool, state.value.inkTool) }
            onNodeWithTag(tag).performKeyInput { pressKey(Key.Escape) }
            onNodeWithTag(tag).assertIsNotSelected()
            runOnIdle { assertNull(state.value.inkTool) }
        }
    }

    @Test
    fun mousePenHighlighterAndEraserProducePersistableRowsAndVisibleInk() = runDesktopComposeUiTest(width = 128, height = 128) {
        val page = mutableStateOf(InkPage("page", emptyList()))
        val tool = mutableStateOf<InkTool?>(InkTool.Pen)
        val edits = mutableListOf<InkEdit>()
        setContent {
            Box(Modifier.size(128.dp).background(Color.White).testTag("frame")) {
                InkLayer(page.value, DpSize(128.dp, 128.dp), Color.Black, tool = tool.value, settings = InkSettings(pen = InkPenSettings(sizeDp = 3f)), eraserMode = com.vivenotes.data.EraserMode.Object,
                    onEdit = { edit, rendered -> edits += edit; page.value = rendered })
            }
        }
        onNodeWithTag(INK_LAYER_TAG).performMouseInput {
            updatePointerTo(Offset(10f, 50f)); press(); moveTo(Offset(110f, 50f), delayMillis = 80)
        }
        assertEquals(Color.Black, onNodeWithTag("frame").captureToImage().toPixelMap()[60, 50], "wet pen")
        onNodeWithTag(INK_LAYER_TAG).performMouseInput { release() }
        runOnIdle {
            val row = (edits.single() as InkEdit.AddStroke).row
            assertEquals("marker", row.brushFamily)
            assertEquals(true, row.colorFollowsTheme)
            assertNotNull(ViveInkCodec.decode(row.toByteInk()))
            tool.value = InkTool.Highlighter
        }
        onNodeWithTag(INK_LAYER_TAG).performMouseInput {
            updatePointerTo(Offset(20f, 80f)); press(); moveTo(Offset(110f, 80f), delayMillis = 80); release()
        }
        runOnIdle {
            val row = (edits.last() as InkEdit.AddStroke).row
            assertEquals("highlighter", row.brushFamily)
            assertEquals(false, row.colorFollowsTheme)
            assertEquals(0, row.stabilization)
            assertEquals(0x66ffeb3b, row.colorArgb)
            assertNotNull(ViveInkCodec.decode(row.toByteInk()))
            tool.value = InkTool.Eraser
        }
        val pixels = onNodeWithTag("frame").captureToImage().toPixelMap()
        assertTrue(pixels[60, 80].blue in 0.68f..0.70f, "highlighter remains translucent")
        onNodeWithTag(INK_LAYER_TAG).performMouseInput {
            updatePointerTo(Offset(60f, 35f)); press(); moveTo(Offset(60f, 57f), delayMillis = 40); release()
        }
        waitUntil(timeoutMillis = 5000) { edits.lastOrNull() is InkEdit.PartialErase }
        runOnIdle {
            val erased = edits.last() as InkEdit.PartialErase
            assertEquals(com.vivenotes.data.EraserMode.Object, erased.row.mode)
            assertEquals(setOf((edits.first() as InkEdit.AddStroke).row.id), erased.targetIds)
            assertEquals(1, page.value.desktopGeometry().projections.size)
        }
        assertEquals(Color.White, onNodeWithTag("frame").captureToImage().toPixelMap()[60, 50])
    }

    /** Android 26615dd: the automatic pen's stroke is painted in the page ink but stored in pure black. */
    @Test
    fun automaticPenOnADarkPageStoresPureBlackAndPaintsThePageInk() = runDesktopComposeUiTest(width = 128, height = 128) {
        val pageInk = Color(0xFFE6E6E6)
        val page = mutableStateOf(InkPage("page", emptyList()))
        val edits = mutableListOf<InkEdit>()
        setContent {
            Box(Modifier.size(128.dp).background(Color(0xFF1F1F1F)).testTag("frame")) {
                InkLayer(page.value, DpSize(128.dp, 128.dp), pageInk, tool = InkTool.Pen,
                    settings = InkSettings(pen = InkPenSettings(sizeDp = 4f, colorArgb = 0xff000000.toInt(), colorFollowsTheme = true)),
                    onEdit = { edit, rendered -> edits += edit; page.value = rendered })
            }
        }
        onNodeWithTag(INK_LAYER_TAG).performMouseInput {
            updatePointerTo(Offset(10f, 50f)); press(); moveTo(Offset(110f, 50f), delayMillis = 80); release()
        }
        runOnIdle {
            val row = (edits.single() as InkEdit.AddStroke).row
            assertEquals(0xff000000.toInt(), row.colorArgb)
            assertEquals(true, row.colorFollowsTheme)
            assertEquals(0xff000000.toInt(), assertNotNull(ViveInkCodec.decode(row.toByteInk())).brush.colorIntArgb)
        }
        assertEquals(pageInk, onNodeWithTag("frame").captureToImage().toPixelMap()[60, 50], "dry ink is the page's")
    }

    /** Android 702a558: a curved drag with the highlighter's straight line on lands as one straight band, drawn. */
    @Test
    fun aCurvedDragWithStraightLinesOnCommitsAStraightBand() = runDesktopComposeUiTest(width = 400, height = 400) {
        val page = mutableStateOf(InkPage("page", emptyList()))
        val edits = mutableListOf<InkEdit>()
        setContent {
            Box(Modifier.size(400.dp).background(Color.White).testTag("frame")) {
                InkLayer(page.value, DpSize(400.dp, 400.dp), Color.Black, tool = InkTool.Highlighter,
                    settings = InkSettings(highlighter = InkHighlighterSettings(sizeDp = 18f, colorArgb = 0x66ff4081, straightLine = true)),
                    onEdit = { edit, rendered -> edits += edit; page.value = rendered })
            }
        }
        onNodeWithTag(INK_LAYER_TAG).performMouseInput {
            updatePointerTo(Offset(80f, 200f)); press()
            moveTo(Offset(200f, 320f), delayMillis = 20)
            moveTo(Offset(300f, 120f), delayMillis = 20)
            moveTo(Offset(350f, 200f), delayMillis = 20)
        }
        runOnIdle { assertTrue(edits.isEmpty(), "the band reached the page before the lift") }
        val held = onNodeWithTag("frame").captureToImage().toPixelMap()
        assertNotEquals(Color.White, held[200, 200], "the band is previewed while the pen is down")
        assertEquals(Color.White, held[200, 318], "the detour is not previewed")
        onNodeWithTag(INK_LAYER_TAG).performMouseInput { release() }
        runOnIdle {
            val row = (edits.single() as InkEdit.AddStroke).row
            assertEquals("highlighter", row.brushFamily)
            assertEquals(0x66ff4081, row.colorArgb)
            val decoded = assertNotNull(ViveInkCodec.decode(row.toByteInk()))
            assertEquals(2, decoded.inputs.size)
            assertEquals(80f, decoded.inputs[0].x)
            assertEquals(200f, decoded.inputs[0].y)
            assertEquals(350f, decoded.inputs[1].x)
            assertEquals(200f, decoded.inputs[1].y)
        }
        val pixels = onNodeWithTag("frame").captureToImage().toPixelMap()
        assertNotEquals(Color.White, pixels[200, 200], "the band was not drawn")
        assertEquals(Color.White, pixels[200, 318], "the detour left ink")
    }

    /**
     * Android 6d04004: a held straight band previews in its colour's highlighter layer, so where it
     * crosses a dry highlighter of that colour it is one flat band, and pen ink stays over it.
     */
    @Test
    fun aHeldBandPreviewsInItsColoursLayer() = runDesktopComposeUiTest(width = 400, height = 400) {
        val pink = 0x66ff4081
        val page = InkPage("page", listOf(
            VisibleInkStroke("dry", "highlighter", 1, 18f, pink, false, listOf(InkSample(200f, 100f), InkSample(200f, 300f))),
            VisibleInkStroke("pen", "marker", 1, 6f, 0xff000000.toInt(), false, listOf(InkSample(300f, 150f), InkSample(300f, 250f))),
        ))
        setContent {
            Box(Modifier.size(400.dp).background(Color.White).testTag("frame")) {
                InkLayer(page, DpSize(400.dp, 400.dp), Color.Black, tool = InkTool.Highlighter,
                    settings = InkSettings(highlighter = InkHighlighterSettings(sizeDp = 18f, colorArgb = pink, straightLine = true)),
                    onEdit = { _, _ -> })
            }
        }
        onNodeWithTag(INK_LAYER_TAG).performMouseInput {
            updatePointerTo(Offset(80f, 200f)); press()
            moveTo(Offset(350f, 200f), delayMillis = 20)
        }
        val held = onNodeWithTag("frame").captureToImage().toPixelMap()
        val alone = held[120, 200]
        assertNotEquals(Color.White, alone, "the band is previewed while the pen is down")
        val crossing = held[200, 200]
        assertTrue(abs(alone.red - crossing.red) < 0.02f && abs(alone.green - crossing.green) < 0.02f &&
            abs(alone.blue - crossing.blue) < 0.02f, "the crossing darkened: $alone became $crossing")
        val pen = held[300, 200]
        assertTrue(pen.red < 0.15f && pen.green < 0.15f && pen.blue < 0.15f, "the band tinted the pen ink: $pen")
        onNodeWithTag(INK_LAYER_TAG).performMouseInput { release() }
    }

    @Test
    fun densityMapsMousePixelsToPageDpAndTitlePressDoesNotAuthor() = runDesktopComposeUiTest(width = 256, height = 256) {
        val edits = mutableListOf<InkEdit>()
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(2f)) {
                InkLayer(InkPage("page", emptyList()), DpSize(128.dp, 128.dp), Color.Black,
                    tool = InkTool.Pen, titleFloorDp = 30f, onEdit = { edit, _ -> edits += edit })
            }
        }
        onNodeWithTag(INK_LAYER_TAG).performMouseInput {
            updatePointerTo(Offset(20f, 20f)); press(); moveTo(Offset(200f, 20f), delayMillis = 60); release()
        }
        runOnIdle { assertTrue(edits.isEmpty()) }
        onNodeWithTag(INK_LAYER_TAG).performMouseInput {
            updatePointerTo(Offset(20f, 100f)); press(); moveTo(Offset(200f, 100f), delayMillis = 60); release()
        }
        runOnIdle {
            val decoded = assertNotNull(ViveInkCodec.decode((edits.single() as InkEdit.AddStroke).row.toByteInk()))
            assertEquals(10f, decoded.inputs[0].x)
            assertEquals(50f, decoded.inputs[0].y)
            assertEquals(100f, decoded.inputs[decoded.inputs.size - 1].x)
        }
    }
    @Test
    fun touchAndMouseDotKeepTheirToolTypesAndNoSyntheticPressure() = runDesktopComposeUiTest(width = 128, height = 128) {
        val edits = mutableListOf<InkEdit>()
        setContent {
            InkLayer(InkPage("page", emptyList()), DpSize(128.dp, 128.dp), Color.Black,
                tool = InkTool.Pen, onEdit = { edit, _ -> edits += edit })
        }
        onNodeWithTag(INK_LAYER_TAG).performTouchInput {
            down(Offset(10f, 50f)); moveTo(Offset(100f, 50f), delayMillis = 80); up()
        }
        onNodeWithTag(INK_LAYER_TAG).performMouseInput {
            updatePointerTo(Offset(60f, 80f)); press(); release()
        }
        runOnIdle {
            assertEquals(2, edits.size)
            val touch = assertNotNull(ViveInkCodec.decode((edits[0] as InkEdit.AddStroke).row.toByteInk()))
            val dot = assertNotNull(ViveInkCodec.decode((edits[1] as InkEdit.AddStroke).row.toByteInk()))
            assertEquals(androidx.ink.brush.InputToolType.TOUCH, touch.inputs[0].toolType)
            assertEquals(androidx.ink.brush.InputToolType.MOUSE, dot.inputs[0].toolType)
            assertEquals(1, dot.inputs.size)
            assertNotNull(dot.shape.computeBoundingBox())
            assertTrue((0 until touch.inputs.size).all { touch.inputs[it].pressure == androidx.ink.strokes.StrokeInput.NO_PRESSURE })
        }
    }

    @Test
    fun changingToolsCancelsWetInkAndSecondaryMouseButtonsDoNotAuthor() = runDesktopComposeUiTest(width = 128, height = 128) {
        val tool = mutableStateOf<InkTool?>(InkTool.Pen)
        val edits = mutableListOf<InkEdit>()
        setContent {
            Box(Modifier.size(128.dp).testTag("cancel-frame")) {
                InkLayer(InkPage("page", emptyList()), DpSize(128.dp, 128.dp), Color.Black,
                    tool = tool.value, eraserMode = com.vivenotes.data.EraserMode.Object, onEdit = { edit, _ -> edits += edit })
            }
        }
        onNodeWithTag(INK_LAYER_TAG).performMouseInput {
            updatePointerTo(Offset(10f, 50f)); press(); moveTo(Offset(100f, 50f), delayMillis = 80)
        }
        runOnIdle { tool.value = null }
        onNodeWithTag("cancel-frame").performMouseInput { release() }
        runOnIdle { tool.value = InkTool.Pen }
        onNodeWithTag(INK_LAYER_TAG).performMouseInput {
            updatePointerTo(Offset(10f, 50f)); press(MouseButton.Secondary)
            moveTo(Offset(100f, 50f), delayMillis = 80); release(MouseButton.Secondary)
        }
        runOnIdle { assertTrue(edits.isEmpty()) }
    }

    @Test
    fun zoomedParentMapsScreenPixelsBackIntoUnzoomedPageCoordinates() = runDesktopComposeUiTest(width = 256, height = 256) {
        val edits = mutableListOf<InkEdit>()
        setContent {
            Box(Modifier.size(256.dp).testTag("zoom-frame")) {
                androidx.compose.ui.layout.Layout(content = {
                    InkLayer(InkPage("page", emptyList()), DpSize(128.dp, 128.dp), Color.Black,
                        tool = InkTool.Pen, zoom = 2f, onEdit = { edit, _ -> edits += edit })
                }) { measurables, _ ->
                    val child = measurables.single().measure(Constraints())
                    layout(child.width * 2, child.height * 2) {
                        child.placeWithLayer(0, 0) {
                            scaleX = 2f; scaleY = 2f
                            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)
                        }
                    }
                }
            }
        }
        onNodeWithTag("zoom-frame").performMouseInput {
            updatePointerTo(Offset(20f, 100f)); press(); moveTo(Offset(200f, 100f), delayMillis = 60); release()
        }
        runOnIdle {
            val decoded = assertNotNull(ViveInkCodec.decode((edits.single() as InkEdit.AddStroke).row.toByteInk()))
            assertEquals(10f, decoded.inputs[0].x)
            assertEquals(50f, decoded.inputs[0].y)
            assertEquals(100f, decoded.inputs[decoded.inputs.size - 1].x)
        }
    }

}
