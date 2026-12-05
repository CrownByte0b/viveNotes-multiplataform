package com.vivenotes.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vivenotes.localization.Strings

/**
 * The top bar's square label while the first launch's setup runs in the background
 * ([com.vivenotes.startup.FirstLaunchTask]): Material 3's contained loading indicator and
 * "Running first launch tasks". The user asked for this indicator by name, so it is the one place
 * the morphing loader is used; every other loader stays a wave.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun FirstLaunchBadge(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier
            .testTag(WorkspaceTestTags.FirstLaunchTasks)
            // One announcement for the label and its indicator, made when it appears.
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .height(32.dp)
            .clip(MaterialTheme.shapes.small)
            .background(colors.secondaryContainer)
            .padding(start = 4.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ContainedLoadingIndicator(
            Modifier.size(24.dp).testTag(WorkspaceTestTags.FirstLaunchIndicator),
            containerColor = colors.primaryContainer,
            indicatorColor = colors.onPrimaryContainer,
        )
        Text(
            Strings.running_first_launch_tasks,
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSecondaryContainer,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
