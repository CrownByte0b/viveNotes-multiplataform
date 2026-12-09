package com.vivenotes.ui.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.vivenotes.diagnostics.DebugLog
import com.vivenotes.localization.Strings
import com.vivenotes.ui.navigation.NavigationDividerWidth
import com.vivenotes.ui.navigation.NavigationRequests
import com.vivenotes.ui.navigation.navigationPaneWidths
import com.vivenotes.workspace.NavigationActions
import com.vivenotes.workspace.WorkspaceState

/** The window width from which the notebook and page panes sit beside the page (Android's expanded width). */
internal val NotebookPaneDockWidth = 1040.dp
/** The same for the page list alone, in the Horizontal Tabs Layout that has no notebook pane. */
internal val PagePaneDockWidth = 760.dp
/** What the overlay leaves uncovered at its right, for a click that closes it. */
private val OverlayUncovered = 56.dp

/**
 * Whether the navigation panes sit beside the page at [width]; narrower, they open over it instead
 * ([NavigationOverlay]). [horizontalTabs] has only the page list to fit.
 */
internal fun navigationDocked(width: androidx.compose.ui.unit.Dp, horizontalTabs: Boolean): Boolean =
    width >= if (horizontalTabs) PagePaneDockWidth else NotebookPaneDockWidth

/**
 * The notebook and page panes laid over the page, for a window too narrow to keep them beside it —
 * a tiling window manager's half of a laptop screen. The top bar's navigation button opens it;
 * choosing a page, a click beside it, Escape or swiping it away closes it. Choosing a section keeps it
 * open, so its pages can be picked next. GNOME's collapsed sidebar (`AdwOverlaySplitView`) is the
 * model.
 */
@Composable
internal fun BoxWithConstraintsScope.NavigationOverlay(
    visible: Boolean,
    onDismiss: () -> Unit,
    state: WorkspaceState,
    onStateChange: ((WorkspaceState) -> WorkspaceState) -> Unit,
    horizontalTabs: Boolean,
    paneMotion: FiniteAnimationSpec<IntSize>,
    navigationRequests: NavigationRequests,
    navigation: NavigationActions,
    debugLog: DebugLog,
) {
    AnimatedVisibility(visible, enter = fadeIn(), exit = fadeOut()) {
        Box(
            Modifier.fillMaxSize()
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null,
                    onClick = onDismiss)
                .semantics { contentDescription = Strings.close_notebook_navigation }
                .testTag(WorkspaceTestTags.NavigationScrim),
        )
    }
    AnimatedVisibility(
        visible,
        enter = slideInHorizontally { -it },
        exit = slideOutHorizontally { -it },
    ) {
        val widths = navigationPaneWidths(
            available = (maxWidth - OverlayUncovered).value,
            notebook = if (horizontalTabs) 0f else state.notebookPaneWidth,
            pages = state.pagePaneWidth,
            dividerWidth = NavigationDividerWidth.value,
        )
        Surface(shadowElevation = 8.dp, modifier = Modifier.fillMaxHeight().testTag(WorkspaceTestTags.NavigationOverlay)) {
            Row(Modifier.fillMaxHeight()) {
                WorkspaceNavigation(
                    state = state,
                    onStateChange = onStateChange,
                    showNotebookPane = !horizontalTabs,
                    showPagePane = true,
                    widths = widths,
                    paneMotion = paneMotion,
                    navigationRequests = navigationRequests,
                    navigation = navigation,
                    debugLog = debugLog,
                    onCloseOverlay = onDismiss,
                )
            }
        }
    }
}
