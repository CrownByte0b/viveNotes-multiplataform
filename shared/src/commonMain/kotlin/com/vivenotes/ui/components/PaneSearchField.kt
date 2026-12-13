package com.vivenotes.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.vivenotes.localization.Strings
import com.vivenotes.ui.icons.ShellSymbols
import com.vivenotes.ui.icons.ViewSymbols

/**
 * A GTK search entry at the top of a docked pane: a magnifier, [placeholder] while empty, and a
 * clear button once something is typed. [fieldTag] and [clearTag] name the field and the button.
 */
@Composable
internal fun PaneSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    fieldTag: String,
    clearTag: String,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier.fillMaxWidth().padding(top = 12.dp).height(34.dp)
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
            if (query.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant, maxLines = 1)
            BoundTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }
                    .semantics { contentDescription = placeholder }
                    .testTag(fieldTag),
            )
        }
        if (query.isNotEmpty()) {
            TooltipIconButton(Strings.clear_search, onClick = { onQueryChange("") },
                modifier = Modifier.size(30.dp).testTag(clearTag)) {
                Icon(ViewSymbols.Close, contentDescription = null, tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(16.dp))
            }
        } else Spacer(Modifier.width(8.dp))
    }
}
