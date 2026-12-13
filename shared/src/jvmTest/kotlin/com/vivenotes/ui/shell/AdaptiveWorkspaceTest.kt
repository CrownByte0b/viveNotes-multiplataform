package com.vivenotes.ui.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import com.vivenotes.richtext.TextSelection
import com.vivenotes.ui.ribbon.RibbonMoreCommandsTag
import com.vivenotes.ui.ribbon.document.DocumentRibbonTags
import com.vivenotes.ui.ribbon.file.FileRibbonTags
import com.vivenotes.ui.ribbon.view.ViewRibbonTags
import com.vivenotes.ui.theme.ViveNotesTheme
import com.vivenotes.workspace.RibbonTab
import com.vivenotes.workspace.WorkspaceState
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The workspace in windows a tiling window manager hands out: half a laptop screen, a third, a
 * short top or bottom half. Sizes are in dp at display scale 1; the user's 50/50 split on a 4K
 * screen at 200% and the default 75% display scale is 1241 dp wide.
 */
@OptIn(ExperimentalTestApi::class)
class AdaptiveWorkspaceTest {
    private fun ComposeUiTest.workspace(
        width: MutableState<Int>,
        onStateChange: (WorkspaceState) -> Unit = {},
    ) {
        setContent {
            var state by remember { mutableStateOf(WorkspaceState.demo()) }
            ViveNotesTheme(darkTheme = true) {
                Box(Modifier.width(width.value.dp).fillMaxHeight()) {
                    WorkspaceScreen(state = state, onStateChange = { state = it(state); onStateChange(state) })
                }
            }
        }
    }

    private fun ComposeUiTest.ribbonHeight(): Float =
        onNodeWithTag(WorkspaceTestTags.RibbonBar).getUnclippedBoundsInRoot().let { (it.bottom - it.top).value }

    @Test
    fun aNarrowWindowOpensTheNavigationPanesOverThePage() = runDesktopComposeUiTest(width = 1400, height = 800) {
        val width = mutableStateOf(900)
        var observed = WorkspaceState.demo()
        workspace(width) { observed = it }

        onNodeWithTag(WorkspaceTestTags.NotebookPane).assertDoesNotExist()
        onNodeWithTag(WorkspaceTestTags.PagePane).assertDoesNotExist()
        onNodeWithTag(WorkspaceTestTags.NavigationToggle).assertIsNotSelected().performClick()

        onNodeWithTag(WorkspaceTestTags.NavigationOverlay).assertIsDisplayed()
        onNodeWithTag(WorkspaceTestTags.NotebookPane).assertIsDisplayed()
        onNodeWithTag(WorkspaceTestTags.PagePane).assertIsDisplayed()
        onNodeWithTag(WorkspaceTestTags.NavigationToggle).assertIsSelected()

        // A section keeps the overlay open, for its pages; a page closes it.
        onNodeWithTag(WorkspaceTestTags.section("chapter-2")).performClick()
        onNodeWithTag(WorkspaceTestTags.page("sequences")).assertIsDisplayed().performClick()
        onNodeWithTag(WorkspaceTestTags.NavigationOverlay).assertDoesNotExist()
        onNodeWithTag(WorkspaceTestTags.NavigationToggle).assertIsNotSelected()
        runOnIdle {
            assertEquals("sequences", observed.selectedPageId)
            // The overlay is not the docked panes: their settings stay as they were.
            assertTrue(observed.navigationVisible && observed.pageListVisible)
        }
    }

    @Test
    fun escapeOrAClickBesideClosesTheOverlay() = runDesktopComposeUiTest(width = 1400, height = 800) {
        val width = mutableStateOf(700)
        workspace(width)

        onNodeWithTag(WorkspaceTestTags.NavigationToggle).performClick()
        onNodeWithTag(WorkspaceTestTags.NavigationOverlay).assertIsDisplayed()
        // Off the button, whose hover tooltip would take the first Escape (the app's rule everywhere).
        onNodeWithTag(WorkspaceTestTags.NavigationScrim).performMouseInput { moveTo(centerRight - Offset(10f, 0f)) }
        onNodeWithTag(WorkspaceTestTags.HeaderBar).performKeyInput { pressKey(Key.Escape) }
        onNodeWithTag(WorkspaceTestTags.NavigationOverlay).assertDoesNotExist()

        onNodeWithTag(WorkspaceTestTags.NavigationToggle).performClick()
        // Beside the panes: the scrim's middle is under them.
        onNodeWithTag(WorkspaceTestTags.NavigationScrim).assertIsDisplayed()
            .performMouseInput { click(centerRight - Offset(10f, 0f)) }
        onNodeWithTag(WorkspaceTestTags.NavigationOverlay).assertDoesNotExist()
        onNodeWithTag(WorkspaceTestTags.PageCanvas).assertIsDisplayed()
    }

    @Test
    fun aMouseSwipeLeftClosesTheOverlayAndLeavesTheDockedSettings() = runDesktopComposeUiTest(width = 1400, height = 800) {
        val width = mutableStateOf(900)
        var observed = WorkspaceState.demo()
        workspace(width) { observed = it }

        onNodeWithTag(WorkspaceTestTags.NavigationToggle).performClick()
        onNodeWithTag(WorkspaceTestTags.NavigationOverlay).assertIsDisplayed()
        onNodeWithTag(WorkspaceTestTags.NotebookPane).performMouseInput {
            moveTo(centerRight - Offset(10f, 0f)); press()
            repeat(12) { moveBy(Offset(-150f / 12, 0f)) }
            release()
        }

        onNodeWithTag(WorkspaceTestTags.NavigationOverlay).assertDoesNotExist()
        runOnIdle { assertTrue(observed.navigationVisible && observed.pageListVisible) }
    }

    @Test
    fun theOverlayFitsAWindowNarrowerThanBothPanes() = runDesktopComposeUiTest(width = 1400, height = 800) {
        val width = mutableStateOf(480)
        workspace(width)

        onNodeWithTag(WorkspaceTestTags.NavigationToggle).performClick()
        val overlay = onNodeWithTag(WorkspaceTestTags.NavigationOverlay).getUnclippedBoundsInRoot()
        assertTrue(overlay.right.value <= 480f - 50f, "overlay ends at ${overlay.right}")
        onNodeWithTag(WorkspaceTestTags.NavigationScrim).assertIsDisplayed()
    }

    @Test
    fun wideningTheWindowDocksThePanesAgain() = runDesktopComposeUiTest(width = 1400, height = 800) {
        val width = mutableStateOf(900)
        workspace(width)

        onNodeWithTag(WorkspaceTestTags.NavigationToggle).performClick()
        onNodeWithTag(WorkspaceTestTags.NavigationOverlay).assertIsDisplayed()
        runOnIdle { width.value = 1300 }

        onNodeWithTag(WorkspaceTestTags.NavigationOverlay).assertDoesNotExist()
        onNodeWithTag(WorkspaceTestTags.NotebookPane).assertIsDisplayed()
        onNodeWithTag(WorkspaceTestTags.PagePane).assertIsDisplayed()
        onNodeWithTag(WorkspaceTestTags.NavigationToggle).assertIsSelected()

        // Back to half a screen: the page gets the room, and the overlay waits for the button.
        runOnIdle { width.value = 900 }
        onNodeWithTag(WorkspaceTestTags.NotebookPane).assertDoesNotExist()
        onNodeWithTag(WorkspaceTestTags.NavigationOverlay).assertDoesNotExist()
        onNodeWithTag(WorkspaceTestTags.NavigationToggle).assertIsNotSelected()
    }

    @Test
    fun theDocumentRibbonKeepsOneRowAndShowsTheRestOnRequest() = runDesktopComposeUiTest(width = 1400, height = 800) {
        val width = mutableStateOf(900)
        workspace(width)

        onNodeWithTag(DocumentRibbonTags.Paste).assertIsDisplayed()
        onNodeWithTag(DocumentRibbonTags.Styles).assertIsNotDisplayed()
        assertTrue(abs(ribbonHeight() - 46f) < 1f, "folded ribbon: ${ribbonHeight()}")

        onNodeWithTag(RibbonMoreCommandsTag).assertIsNotSelected().performClick()
        onNodeWithTag(DocumentRibbonTags.Styles).assertIsDisplayed()
        onNodeWithTag(DocumentRibbonTags.Equation).assertIsDisplayed()
        onNodeWithTag(RibbonMoreCommandsTag).assertIsSelected()
        assertTrue(abs(ribbonHeight() - 92f) < 1f, "unfolded ribbon: ${ribbonHeight()}")
        val styles = onNodeWithTag(DocumentRibbonTags.Styles).getUnclippedBoundsInRoot()
        assertTrue(styles.right.value <= 900f, "Styles ends at ${styles.right}")

        // A tab that fits has no toggle, not even one a screen reader could find, and one row;
        // coming back keeps the rest shown.
        onNodeWithTag(WorkspaceTestTags.ribbonTab(RibbonTab.Draw)).performClick()
        onNodeWithTag(RibbonMoreCommandsTag).assertDoesNotExist()
        onAllNodes(hasContentDescription("More commands") or hasContentDescription("Fewer commands"))
            .assertCountEquals(0)
        assertTrue(abs(ribbonHeight() - 46f) < 1f, "draw ribbon: ${ribbonHeight()}")
        onNodeWithTag(WorkspaceTestTags.ribbonTab(RibbonTab.Document)).performClick()
        onNodeWithTag(DocumentRibbonTags.Styles).assertIsDisplayed()

        onNodeWithTag(RibbonMoreCommandsTag).performClick()
        onNodeWithTag(DocumentRibbonTags.Styles).assertIsNotDisplayed()
        assertTrue(abs(ribbonHeight() - 46f) < 1f)
    }

    @Test
    fun showingMoreCommandsKeepsTheTextSelectedForThem() = runDesktopComposeUiTest(width = 1400, height = 800) {
        val width = mutableStateOf(900)
        var observed = WorkspaceState.demo()
        workspace(width) { observed = it }
        onNodeWithTag(WorkspaceTestTags.ribbonTab(RibbonTab.Document)).performClick()
        onNodeWithTag(WorkspaceTestTags.BodyEditor).performTextInputSelection(TextRange(0, 6))
        runOnIdle { assertEquals(TextSelection(0, 6), observed.editorSelection) }

        onNodeWithTag(RibbonMoreCommandsTag).performClick()
        onNodeWithTag(DocumentRibbonTags.Styles).assertIsDisplayed()
        runOnIdle { assertEquals(TextSelection(0, 6), observed.editorSelection) }
        onNodeWithTag(WorkspaceTestTags.BodyEditor).assertIsFocused()
        onNodeWithTag(RibbonMoreCommandsTag).performClick()
        runOnIdle { assertEquals(TextSelection(0, 6), observed.editorSelection) }
        onNodeWithTag(WorkspaceTestTags.BodyEditor).assertIsFocused()
    }

    @Test
    fun labelledCommandsBecomeIconsFromTheEndRatherThanRunningOffTheEdge() =
        runDesktopComposeUiTest(width = 1400, height = 800) {
            val width = mutableStateOf(1400)
            workspace(width)
            onNodeWithTag(WorkspaceTestTags.ribbonTab(RibbonTab.File)).performClick()
            onNodeWithTag(FileRibbonTags.DeleteNotebook).assertContentDescriptionEquals()

            runOnIdle { width.value = 760 }
            val root = onRoot().getUnclippedBoundsInRoot()
            listOf(FileRibbonTags.ExportPdf, FileRibbonTags.VersionHistory, FileRibbonTags.DeletedItems,
                FileRibbonTags.ClosedNotebooks, FileRibbonTags.CloseNotebook, FileRibbonTags.ExportNotebook,
                FileRibbonTags.Import, FileRibbonTags.DeleteNotebook).forEach { tag ->
                val bounds = onNodeWithTag(tag).assertIsDisplayed().getUnclippedBoundsInRoot()
                assertTrue(bounds.right.value <= 760f && bounds.right <= root.right, "$tag ends at ${bounds.right}")
            }
            // The last group gave up its label first, and now carries it as its description.
            onNodeWithTag(FileRibbonTags.DeleteNotebook).assertContentDescriptionEquals("Delete Notebook")
            onNodeWithTag(RibbonMoreCommandsTag).assertDoesNotExist()
            assertTrue(abs(ribbonHeight() - 46f) < 1f)

            onNodeWithTag(WorkspaceTestTags.ribbonTab(RibbonTab.View)).performClick()
            listOf(ViewRibbonTags.TabsLayout, ViewRibbonTags.Zoom, ViewRibbonTags.PageWidth, ViewRibbonTags.Paper,
                ViewRibbonTags.PaperSize, ViewRibbonTags.HideTitle, ViewRibbonTags.SwitchBackground).forEach { tag ->
                val bounds = onNodeWithTag(tag).assertIsDisplayed().getUnclippedBoundsInRoot()
                assertTrue(bounds.right.value <= 760f, "$tag ends at ${bounds.right}")
            }
        }

    @Test
    fun everyDocumentCommandIsReachableInAThirdOfALaptopScreen() = runDesktopComposeUiTest(width = 1400, height = 800) {
        val width = mutableStateOf(480)
        workspace(width)

        onNodeWithTag(RibbonMoreCommandsTag).assertIsDisplayed().performClick()
        listOf(DocumentRibbonTags.Text, DocumentRibbonTags.Paste, DocumentRibbonTags.FontFamily,
            DocumentRibbonTags.FontSize, DocumentRibbonTags.FontColor, DocumentRibbonTags.Highlight,
            DocumentRibbonTags.ClearFormatting, DocumentRibbonTags.DecreaseIndent, DocumentRibbonTags.IncreaseIndent,
            DocumentRibbonTags.Styles, DocumentRibbonTags.Equation).forEach { tag ->
            val bounds = onNodeWithTag(tag).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue(bounds.left.value >= 0f && bounds.right.value <= 480f, "$tag at ${bounds.left}..${bounds.right}")
        }
    }

    @Test
    fun tabsTightenAndThenBecomeOneMenu() = runDesktopComposeUiTest(width = 1400, height = 800) {
        // Half of a 1366×768 laptop at 100% keeps its tabs. Since the header gained the read-mode
        // button they fold below 620 dp in DejaVu Sans (Ubuntu), 612 in Noto Sans, 591 in Arial.
        val width = mutableStateOf(673)
        workspace(width)

        RibbonTab.entries.forEach { onNodeWithTag(WorkspaceTestTags.ribbonTab(it)).assertIsDisplayed() }
        onNodeWithTag(WorkspaceTestTags.RibbonTabMenu).assertDoesNotExist()

        runOnIdle { width.value = 480 }
        onNodeWithTag(WorkspaceTestTags.ribbonTab(RibbonTab.View)).assertDoesNotExist()
        onNodeWithTag(WorkspaceTestTags.RibbonTabMenu).assertIsDisplayed()
            .assertContentDescriptionEquals("Ribbon tab: Document").performClick()
        onNodeWithTag(WorkspaceTestTags.ribbonTab(RibbonTab.View)).assertIsDisplayed().performClick()
        onNodeWithTag(ViewRibbonTags.Zoom).assertIsDisplayed()
        onNodeWithTag(WorkspaceTestTags.RibbonTabMenu).assertContentDescriptionEquals("Ribbon tab: View")
    }
}
