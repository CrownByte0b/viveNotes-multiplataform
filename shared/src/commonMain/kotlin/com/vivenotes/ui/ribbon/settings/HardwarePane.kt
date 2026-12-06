package com.vivenotes.ui.ribbon.settings

import com.vivenotes.localization.Strings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.vivenotes.model.search.MatchSpan
import com.vivenotes.ui.components.BoundTextField
import com.vivenotes.ui.components.PaneGroup
import com.vivenotes.ui.components.ToolPane
import com.vivenotes.ui.components.TooltipIconButton
import com.vivenotes.ui.icons.SettingsSymbols
import com.vivenotes.ui.icons.ShellSymbols
import com.vivenotes.ui.icons.ViewSymbols
import com.vivenotes.ui.theme.LocalDesktopColors
import com.vivenotes.workspace.InputSettings
import com.vivenotes.workspace.KeyBindings
import com.vivenotes.workspace.KeyChord
import com.vivenotes.workspace.ShortcutAction

/** Semantics identifiers for the Hardware pane. */
object HardwareTags {
    const val Open = "settings-hardware-open"
    const val Shortcuts = "hardware-shortcuts"
    const val Search = "hardware-shortcuts-search"
    const val ClearSearch = "hardware-shortcuts-search-clear"
    const val NoMatches = "hardware-shortcuts-no-matches"
    const val ResetAll = "hardware-shortcuts-reset-all"
    const val FingerDraws = "hardware-stylus-finger-draws"
    fun kind(kind: HardwareKind): String = "hardware-${kind.name.lowercase()}"
    fun shortcut(action: ShortcutAction): String = "hardware-shortcut-${action.name}"
    fun reset(action: ShortcutAction): String = "hardware-shortcut-reset-${action.name}"
}

/** The devices the Hardware pane has settings for, as Android's picker names them. */
enum class HardwareKind(private val labelText: () -> String) {
    Stylus({ Strings.stylus }),
    Keyboard({ Strings.keyboard });

    val label: String get() = labelText()
}

/**
 * Settings → Hardware, docked beside the canvas as Android's pane is: the device picker, then that
 * device's settings. Stylus holds whether a finger draws. Keyboard lists the shortcuts in their
 * groups, or those a search finds, best first; a row opens the shortcut's key capture, a changed
 * shortcut has its own reset, and Reset All asks first. It opens on Keyboard, the device every
 * desktop has.
 */
@Composable
internal fun HardwarePane(
    input: InputSettings,
    onInputChange: (InputSettings) -> Unit,
    bindings: KeyBindings,
    onEdit: (ShortcutAction) -> Unit,
    onReset: (ShortcutAction) -> Unit,
    onResetAll: () -> Unit,
    onClose: () -> Unit,
) {
    var kind by remember { mutableStateOf(HardwareKind.Keyboard) }
    ToolPane(title = Strings.hardware, onClose = onClose) {
        HardwareKindPicker(selected = kind, onSelect = { kind = it })
        when (kind) {
            HardwareKind.Stylus -> StylusSettings(input, onInputChange)
            HardwareKind.Keyboard -> KeyboardSettings(bindings, onEdit, onReset, onResetAll)
        }
    }
}

/**
 * Android's *Let a finger draw*. Off, a finger moves the page and two zoom it, and only a stylus or
 * mouse uses the drawing tools; on, a finger draws, erases and lassos too.
 */
@Composable
private fun ColumnScope.StylusSettings(input: InputSettings, onInputChange: (InputSettings) -> Unit) {
    PaneGroup(Strings.touch) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                .toggleable(value = input.drawWithFinger, role = Role.Switch,
                    onValueChange = { onInputChange(input.copy(drawWithFinger = it)) })
                .testTag(HardwareTags.FingerDraws)
                .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(Strings.let_a_finger_draw, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface)
                Text(Strings.otherwise_a_finger_moves_the_page, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // The row is the control; the switch only shows its state.
            Switch(checked = input.drawWithFinger, onCheckedChange = null)
        }
    }
}

@Composable
private fun ColumnScope.KeyboardSettings(
    bindings: KeyBindings,
    onEdit: (ShortcutAction) -> Unit,
    onReset: (ShortcutAction) -> Unit,
    onResetAll: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    ShortcutSearchField(query, onQueryChange = { query = it })
    Text(Strings.click_a_shortcut_to_change_it, style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 12.dp))
    val hits = searchShortcuts(query, bindings)
    Column(Modifier.fillMaxWidth().testTag(HardwareTags.Shortcuts)) {
        @Composable
        fun row(action: ShortcutAction, first: Boolean, hit: ShortcutHit? = null) = ShortcutRow(
            action = action,
            chord = bindings.primary(action),
            customized = bindings.isCustomized(action),
            first = first,
            onEdit = { onEdit(action) },
            onReset = { onReset(action) },
            nameSpans = hit?.nameSpans.orEmpty(),
            // Out of its group, a row says which one it is from.
            group = if (hit != null) action.group else null,
        )
        when {
            hits == null -> ShortcutAction.groups.forEach { (group, actions) ->
                PaneGroup(group) { actions.forEachIndexed { index, action -> row(action, first = index == 0) } }
            }
            hits.isEmpty() -> Text(Strings.no_matches, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 16.dp).testTag(HardwareTags.NoMatches))
            else -> PaneGroup(null) { hits.forEachIndexed { index, hit -> row(hit.action, first = index == 0, hit) } }
        }
    }
    OutlinedButton(
        onClick = onResetAll,
        enabled = bindings.isCustomized,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.align(Alignment.End).padding(top = 16.dp).testTag(HardwareTags.ResetAll),
    ) { Text(Strings.reset_all) }
}

/** Stylus and Keyboard as one linked pair of buttons, the way GTK groups a view switcher. */
@Composable
private fun HardwareKindPicker(selected: HardwareKind, onSelect: (HardwareKind) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(34.dp)
            .clip(MaterialTheme.shapes.small)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.small),
    ) {
        HardwareKind.entries.forEachIndexed { index, kind ->
            if (index > 0) VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Box(Modifier.weight(1f).fillMaxHeight()) {
                Row(
                    modifier = Modifier.fillMaxSize()
                        .background(if (kind == selected) LocalDesktopColors.current.selection else Color.Transparent)
                        .selectable(selected = kind == selected, role = Role.Tab, onClick = { onSelect(kind) })
                        .testTag(HardwareTags.kind(kind)),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(if (kind == HardwareKind.Stylus) SettingsSymbols.Stylus else SettingsSymbols.Keyboard,
                        contentDescription = null, tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(kind.label, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

/**
 * A search entry as GTK draws one: a magnifier, the query, and a clear button once there is one.
 * Not focused on opening, so the canvas keeps the keys that pick up tools until it is clicked.
 */
@Composable
private fun ShortcutSearchField(query: String, onQueryChange: (String) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(34.dp)
            .clip(MaterialTheme.shapes.small)
            .background(colors.surfaceContainerHighest)
            .border(if (focused) 2.dp else 1.dp, if (focused) colors.primary else colors.outlineVariant,
                MaterialTheme.shapes.small)
            .padding(start = 10.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(ShellSymbols.Search, contentDescription = null, tint = colors.onSurfaceVariant,
            modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) Text(Strings.search_shortcuts, style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant, maxLines = 1)
            BoundTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }
                    .semantics { contentDescription = Strings.search_shortcuts }
                    .testTag(HardwareTags.Search),
            )
        }
        if (query.isNotEmpty()) {
            TooltipIconButton(Strings.clear_search, onClick = { onQueryChange("") },
                modifier = Modifier.size(30.dp).testTag(HardwareTags.ClearSearch)) {
                Icon(ViewSymbols.Close, contentDescription = null, tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(16.dp))
            }
        } else Spacer(Modifier.width(8.dp))
    }
}

/**
 * One shortcut: its name, its keys (or Disabled), and a reset once it has been changed. As a search
 * result, the part of the name the query matched stands out, and its [group] is the line below.
 */
@Composable
private fun ShortcutRow(
    action: ShortcutAction,
    chord: KeyChord?,
    customized: Boolean,
    first: Boolean,
    onEdit: () -> Unit,
    onReset: () -> Unit,
    nameSpans: List<MatchSpan> = emptyList(),
    group: String? = null,
) {
    if (!first) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp)
            .clickable(role = Role.Button, onClickLabel = Strings.change_shortcut, onClick = onEdit)
            .testTag(HardwareTags.shortcut(action))
            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            val emphasis = MaterialTheme.colorScheme.primary
            Text(buildAnnotatedString {
                append(action.label)
                nameSpans.forEach { addStyle(SpanStyle(color = emphasis, fontWeight = FontWeight.Bold), it.start, it.end) }
            }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            if (group != null) Text(group, style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (chord != null) {
            Keycap(chord.label)
        } else {
            Text(Strings.disabled, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // The slot stays when empty, so every row's keys line up.
        Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
            if (customized) {
                TooltipIconButton(Strings.reset_value_shortcut(action.label), onClick = onReset,
                    modifier = Modifier.size(32.dp).testTag(HardwareTags.reset(action))) {
                    Icon(SettingsSymbols.RestartAlt, contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

/** A chord as it is printed on the keys: "Ctrl+Shift+Z" in a small raised box. */
@Composable
internal fun Keycap(label: String, modifier: Modifier = Modifier, large: Boolean = false) {
    Box(
        modifier = modifier
            .clip(MaterialTheme.shapes.extraSmall)
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.extraSmall)
            .padding(horizontal = if (large) 14.dp else 7.dp, vertical = if (large) 8.dp else 3.dp),
    ) {
        Text(label, style = if (large) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
    }
}
