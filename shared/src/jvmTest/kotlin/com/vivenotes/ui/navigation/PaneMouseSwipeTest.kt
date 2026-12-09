package com.vivenotes.ui.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import com.vivenotes.model.PageDoc
import com.vivenotes.ui.shell.WorkspaceScreen
import com.vivenotes.ui.shell.WorkspaceTestTags
import com.vivenotes.ui.theme.ViveNotesTheme
import com.vivenotes.workspace.PageSummary
import com.vivenotes.workspace.SectionSummary
import com.vivenotes.workspace.WorkspaceState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The navigation panes' mouse swipe: press over a pane, drag left and let go, and that pane goes
 * away as a finger's swipe puts it away. Clicks, reorder grips and other drags keep their meaning.
 */
@OptIn(ExperimentalTestApi::class)
class PaneMouseSwipeTest {

    @Test
    fun draggingTheNotebookPaneLeftWithTheMouseHidesItAndLeavesThePageList() =
        runDesktopComposeUiTest(width = 1400, height = 900) {
            var observed = WorkspaceState.demo()
            setWorkspace { observed = it }

            mouseDrag(WorkspaceTestTags.NotebookPane, from = { centerRight - Offset(10f, 0f) }, by = Offset(-150f, 0f))

            onNodeWithTag(WorkspaceTestTags.NotebookPane).assertDoesNotExist()
            onNodeWithTag(WorkspaceTestTags.PagePane).assertIsDisplayed()
            runOnIdle { assertEquals(false to true, observed.navigationVisible to observed.pageListVisible) }
        }

    @Test
    fun draggingThePageListLeftFromARowHidesItWithoutOpeningThatPage() =
        runDesktopComposeUiTest(width = 1400, height = 900) {
            var observed = WorkspaceState.demo()
            setWorkspace { observed = it }
            val selected = observed.selectedPageId
            val other = observed.selectedSection!!.pages.first { it.id != selected }.id

            mouseDrag(WorkspaceTestTags.page(other), from = { centerRight - Offset(10f, 0f) }, by = Offset(-150f, 0f))

            onNodeWithTag(WorkspaceTestTags.PagePane).assertDoesNotExist()
            onNodeWithTag(WorkspaceTestTags.NotebookPane).assertIsDisplayed()
            runOnIdle {
                assertEquals(true to false, observed.navigationVisible to observed.pageListVisible)
                assertEquals(selected, observed.selectedPageId)
            }
        }

    @Test
    fun aClickThatJigglesStillOpensThePageAndKeepsThePane() = runDesktopComposeUiTest(width = 400, height = 700) {
        setList()

        onNodeWithTag(WorkspaceTestTags.page("b")).performMouseInput {
            moveTo(center); press(); moveBy(Offset(-3f, 1f)); moveBy(Offset(2f, -2f)); release()
        }

        runOnIdle {
            assertEquals("b", opened)
            assertEquals(0, swipes)
        }
    }

    @Test
    fun shortRightwardAndVerticalMouseDragsKeepThePane() = runDesktopComposeUiTest(width = 400, height = 700) {
        setList()

        // Past the slop, so the row's click is cancelled, but short of the swipe.
        mouseDrag(WorkspaceTestTags.page("a"), from = { center }, by = Offset(-40f, 0f))
        mouseDrag(WorkspaceTestTags.page("a"), from = { centerLeft + Offset(10f, 0f) }, by = Offset(200f, 0f))
        mouseDrag(WorkspaceTestTags.page("a"), from = { center }, by = Offset(-20f, 150f))

        runOnIdle {
            assertEquals(0, swipes)
            assertNull(opened)
        }
    }

    @Test
    fun onlyThePrimaryButtonSwipes() = runDesktopComposeUiTest(width = 400, height = 700) {
        setList()

        // Below the rows, where a right click opens no menu.
        onNodeWithTag(WorkspaceTestTags.PagePane).performMouseInput {
            moveTo(center + Offset(60f, 0f))
            press(MouseButton.Secondary)
            repeat(Steps) { moveBy(Offset(-150f / Steps, 0f)) }
            release(MouseButton.Secondary)
        }

        runOnIdle { assertEquals(0, swipes) }
    }

    @Test
    fun reorderingByTheGripWithTheMouseKeepsThePane() = runDesktopComposeUiTest(width = 400, height = 700) {
        setList()
        val pitch = rowTop("b") - rowTop("a")

        // Sideways as well as down: the grip takes the drag, however much of it is leftward.
        onNodeWithTag(NavigationTestTags.pageDrag("a"), useUnmergedTree = true).performMouseInput {
            moveTo(center); press()
            repeat(Steps) { moveBy(Offset(-120f / Steps, pitch * 1.4f / Steps)) }
            release()
        }

        runOnIdle {
            assertEquals(listOf("sec" to listOf("b", "a", "c")), navigation.pageOrders)
            assertEquals(0, swipes)
        }
    }

    @Test
    fun aMouseSwipeLeftPutsTheListAway() = runDesktopComposeUiTest(width = 400, height = 700) {
        setList()

        mouseDrag(WorkspaceTestTags.page("c"), from = { centerRight - Offset(10f, 0f) }, by = Offset(-150f, 0f))

        runOnIdle {
            assertEquals(1, swipes)
            assertNull(opened)
        }
    }

    private val section = SectionSummary(
        id = "sec",
        name = "Section",
        colorArgb = 0,
        pages = listOf("a" to "Alpha", "b" to "Bravo", "c" to "Charlie").map { (id, title) ->
            PageSummary(id = id, title = title, preview = "", createdLabel = "",
                document = PageDoc(outlines = emptyList()), updatedAt = 0, updatedLabel = "")
        },
    )
    private val navigation = RecordingNavigation()
    private var opened: String? = null
    private var swipes = 0

    private fun ComposeUiTest.setList() {
        setContent {
            ViveNotesTheme(darkTheme = true) {
                Box(Modifier.width(260.dp).height(600.dp)) {
                    PageListPane(section, selectedPageId = "a", requests = NavigationRequests(),
                        navigation = navigation, onSelectPage = { opened = it }, onSwipeAway = { swipes++ })
                }
            }
        }
    }

    private fun ComposeUiTest.setWorkspace(onStateChange: (WorkspaceState) -> Unit) {
        setContent {
            var state by remember { mutableStateOf(WorkspaceState.demo()) }
            ViveNotesTheme(darkTheme = true) {
                WorkspaceScreen(state = state, onStateChange = { state = it(state); onStateChange(state) })
            }
        }
    }

    /** A primary-button drag in steps, as a hand moves a mouse. */
    private fun ComposeUiTest.mouseDrag(
        tag: String,
        from: androidx.compose.ui.test.MouseInjectionScope.() -> Offset,
        by: Offset,
    ) {
        onNodeWithTag(tag).performMouseInput {
            moveTo(from()); press()
            repeat(Steps) { moveBy(by / Steps.toFloat()) }
            release()
        }
        waitForIdle()
    }

    private fun ComposeUiTest.rowTop(pageId: String) =
        onNodeWithTag(WorkspaceTestTags.page(pageId)).fetchSemanticsNode().boundsInRoot.top

    private companion object {
        const val Steps = 12
    }
}
