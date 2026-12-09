package com.vivenotes.ui.shell

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.vivenotes.localization.Strings
import com.vivenotes.ui.components.ScaledDropdownMenu
import com.vivenotes.ui.icons.DocumentSymbols
import com.vivenotes.ui.icons.ViewSymbols
import com.vivenotes.ui.theme.LocalDesktopColors
import com.vivenotes.workspace.RibbonTab

private val TabSpacing = 2.dp
private val TabPadding = 16.dp
private val NarrowestTabPadding = 6.dp

/**
 * The horizontal padding, in pixels, on each side of every tab when the tabs, [spacing] apart, share
 * [available] pixels: [maxPadding] when there is room, less as the window narrows, and null once
 * even [minPadding] would not fit — the tabs then become one menu.
 */
internal fun topTabPadding(labelWidths: List<Int>, available: Int, spacing: Int, maxPadding: Int, minPadding: Int): Int? {
    if (labelWidths.isEmpty()) return maxPadding
    val spare = available - labelWidths.sum() - spacing * (labelWidths.size - 1)
    return (spare / (2 * labelWidths.size)).coerceAtMost(maxPadding).takeIf { it >= minPadding }
}

/**
 * The ribbon tabs in the top bar, centred in the room left beside its buttons. A window tiled at
 * half a screen or less gets tighter tabs, and one too narrow for them a single menu naming the open
 * tab, rather than tabs cut off at the edges.
 */
@Composable
internal fun TopTabs(
    activeTab: RibbonTab,
    onSelectTab: (RibbonTab) -> Unit,
    onTabPress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentTabPress by rememberUpdatedState(onTabPress)
    // Runs before the tab takes the press, so a text selection is read before focus moves.
    val pressWatch = Modifier.pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            currentTabPress()
            waitForUpOrCancellation(pass = PointerEventPass.Initial)
        }
    }
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val style = MaterialTheme.typography.labelLarge
        val measurer = rememberTextMeasurer()
        val labels = RibbonTab.entries.map { it.label }
        val labelWidths = remember(labels, style, measurer) {
            labels.map { measurer.measure(it, style, maxLines = 1).size.width }
        }
        val density = LocalDensity.current
        val padding = with(density) {
            topTabPadding(labelWidths, constraints.maxWidth, TabSpacing.roundToPx(), TabPadding.roundToPx(),
                NarrowestTabPadding.roundToPx())
        }
        if (padding != null) {
            Row(pressWatch, horizontalArrangement = Arrangement.spacedBy(TabSpacing)) {
                RibbonTab.entries.forEach { tab ->
                    val isSelected = activeTab == tab
                    Surface(
                        onClick = { onSelectTab(tab) },
                        color = if (isSelected) LocalDesktopColors.current.selection
                            else LocalDesktopColors.current.headerBar,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .testTag(WorkspaceTestTags.ribbonTab(tab))
                            .semantics { selected = isSelected },
                    ) {
                        Text(
                            tab.label,
                            style = style,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = with(density) { padding.toDp() }, vertical = 8.dp),
                        )
                    }
                }
            }
        } else {
            TabMenu(activeTab, onSelectTab, pressWatch)
        }
    }
}

/** All the tabs as one button naming the open one, for a window too narrow to show them side by side. */
@Composable
private fun TabMenu(activeTab: RibbonTab, onSelectTab: (RibbonTab) -> Unit, pressWatch: Modifier) {
    var open by remember { mutableStateOf(false) }
    Box {
        Surface(
            onClick = { open = true },
            color = LocalDesktopColors.current.selection,
            shape = MaterialTheme.shapes.small,
            modifier = pressWatch.testTag(WorkspaceTestTags.RibbonTabMenu)
                .semantics { contentDescription = Strings.ribbon_tabs_menu(activeTab.label) },
        ) {
            Row(Modifier.padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(activeTab.label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                Spacer(Modifier.width(2.dp))
                Icon(DocumentSymbols.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp))
            }
        }
        ScaledDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            RibbonTab.entries.forEach { tab ->
                val isSelected = tab == activeTab
                DropdownMenuItem(
                    text = { Text(tab.label) },
                    leadingIcon = {
                        if (isSelected) Icon(ViewSymbols.Check, contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        else Spacer(Modifier.width(18.dp))
                    },
                    onClick = {
                        open = false
                        onSelectTab(tab)
                    },
                    modifier = Modifier.testTag(WorkspaceTestTags.ribbonTab(tab)).semantics { selected = isSelected },
                )
            }
        }
    }
}
