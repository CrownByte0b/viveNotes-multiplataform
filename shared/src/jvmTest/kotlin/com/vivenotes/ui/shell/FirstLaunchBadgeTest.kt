package com.vivenotes.ui.shell

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.vivenotes.startup.FirstLaunchTask
import com.vivenotes.ui.search.SearchTags
import com.vivenotes.ui.theme.LocalDesktopColors
import com.vivenotes.ui.theme.ViveNotesTheme
import com.vivenotes.workspace.RibbonTab
import com.vivenotes.workspace.WorkspaceState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The top bar's "Running first launch tasks" label: between the Settings tab and Search while the
 * first launch's setup runs, with Material 3's contained loading indicator, and gone once it is done.
 */
@OptIn(ExperimentalTestApi::class)
class FirstLaunchBadgeTest {
    @Test
    fun theBadgeSitsBetweenSettingsAndSearchInWideWindows() = assertBadgePlacement(1400)

    @Test
    fun theBadgeSitsBetweenSettingsAndSearchInCompactWindows() = assertBadgePlacement(1000)

    private fun assertBadgePlacement(width: Int) = runDesktopComposeUiTest(width = width, height = 100) {
        val running = mutableStateOf(true)
        setContent {
            ViveNotesTheme {
                TopNavigation(RibbonTab.Document, true, {}, {}, true, true, {}, {}, false,
                    onOpenAccount = {}, searchAvailable = true, firstLaunchRunning = running.value)
            }
        }
        val badge = onNodeWithTag(WorkspaceTestTags.FirstLaunchTasks).assertIsDisplayed()
            .assertTextEquals("Running first launch tasks")
        val tags = listOf(WorkspaceTestTags.ribbonTab(RibbonTab.Settings), WorkspaceTestTags.FirstLaunchTasks,
            SearchTags.Open, WorkspaceTestTags.Account)
        val bounds = tags.map { onNodeWithTag(it).assertIsDisplayed().getUnclippedBoundsInRoot() }
        bounds.zipWithNext().forEach { (left, right) ->
            assertTrue(left.right <= right.left, "Settings, then the badge, then search and account: $bounds")
        }
        val header = onNodeWithTag(WorkspaceTestTags.HeaderBar).getUnclippedBoundsInRoot()
        val label = bounds[1]
        assertTrue(label.top > header.top && label.bottom < header.bottom, "the badge $label fits the bar $header")
        assertTrue((label.bottom - label.top).value <= 32.5f, "a small label, not a second row: $label")
        badge.assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        onNodeWithTag(WorkspaceTestTags.FirstLaunchIndicator, useUnmergedTree = true).assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate))

        running.value = false
        onNodeWithTag(WorkspaceTestTags.FirstLaunchTasks).assertDoesNotExist()
        onNodeWithTag(WorkspaceTestTags.ribbonTab(RibbonTab.Settings)).assertIsDisplayed()
        onNodeWithTag(SearchTags.Open).assertIsDisplayed()
    }

    /** A square label of its own colour on the bar, in the light theme and the dark one. */
    @Test
    fun theBadgeStandsOutFromTheBarInBothThemes() {
        for (dark in listOf(false, true)) runDesktopComposeUiTest(width = 1400, height = 100) {
            var label = Color.Unspecified
            var bar = Color.Unspecified
            setContent {
                ViveNotesTheme(darkTheme = dark) {
                    label = MaterialTheme.colorScheme.secondaryContainer
                    bar = LocalDesktopColors.current.headerBar
                    TopNavigation(RibbonTab.Document, true, {}, {}, true, true, {}, {}, false,
                        onOpenAccount = {}, searchAvailable = true, firstLaunchRunning = true)
                }
            }
            val background = backgroundOf(WorkspaceTestTags.FirstLaunchTasks)
            assertClose(label, background, "dark=$dark: the label's own colour")
            assertNotEquals(bar, background, "dark=$dark: set apart from the bar")
            val indicator = onNodeWithTag(WorkspaceTestTags.FirstLaunchIndicator, useUnmergedTree = true)
                .captureToImage().toPixelMap()
            assertTrue((0 until indicator.width).any { x ->
                (0 until indicator.height).any { y -> distance(indicator[x, y], background) > .2f }
            }, "dark=$dark: the indicator shows on the label")
        }
    }

    /** From a fresh workspace, with no click first: shown while the tasks run, gone when they end. */
    @Test
    fun theWorkspaceShowsItWhileFirstLaunchTasksRun() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val tasks = MutableStateFlow(setOf(FirstLaunchTask.MathEngine, FirstLaunchTask.GraphicsCard))
        setContent {
            var state by remember { mutableStateOf(WorkspaceState.demo()) }
            ViveNotesTheme(darkTheme = true) {
                WorkspaceScreen(state = state, onStateChange = { state = it(state) }, firstLaunchTasks = tasks)
            }
        }
        onNodeWithTag(WorkspaceTestTags.FirstLaunchTasks).assertIsDisplayed()
        tasks.value = setOf(FirstLaunchTask.GraphicsCard)
        onNodeWithTag(WorkspaceTestTags.FirstLaunchTasks).assertIsDisplayed()
        tasks.value = emptySet()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(WorkspaceTestTags.FirstLaunchTasks).fetchSemanticsNodes().isEmpty() }
        onNodeWithTag(WorkspaceTestTags.FirstLaunchTasks).assertDoesNotExist()
    }

    /** A launch with nothing to set up, and a workspace without the feature, show no badge. */
    @Test
    fun nothingToSetUpShowsNoBadge() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val tasks = MutableStateFlow(emptySet<FirstLaunchTask>())
        val withTasks = mutableStateOf(true)
        setContent {
            var state by remember { mutableStateOf(WorkspaceState.demo()) }
            ViveNotesTheme(darkTheme = true) {
                WorkspaceScreen(state = state, onStateChange = { state = it(state) },
                    firstLaunchTasks = tasks.takeIf { withTasks.value })
            }
        }
        onNodeWithTag(WorkspaceTestTags.HeaderBar).assertIsDisplayed()
        onNodeWithTag(WorkspaceTestTags.FirstLaunchTasks).assertDoesNotExist()
        withTasks.value = false
        onNodeWithTag(WorkspaceTestTags.FirstLaunchTasks).assertDoesNotExist()
    }

    /** The colour inside the label's end padding, halfway down: only its background paints there. */
    private fun ComposeUiTest.backgroundOf(tag: String): Color {
        val pixels = onNodeWithTag(tag).captureToImage().toPixelMap()
        return pixels[pixels.width - 4, pixels.height / 2]
    }

    private fun distance(a: Color, b: Color) = maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue))

    private fun assertClose(expected: Color, actual: Color, message: String) =
        assertTrue(distance(expected, actual) < .02f, "$message: $actual, expected $expected")
}
