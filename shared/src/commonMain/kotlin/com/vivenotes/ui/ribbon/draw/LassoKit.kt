package com.vivenotes.ui.ribbon.draw

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.vivenotes.data.LassoSettings
import com.vivenotes.localization.Strings

object LassoKitTags {
    const val Ink = "draw-lasso-ink"
    const val Shapes = "draw-lasso-shapes"
    const val Text = "draw-lasso-text"
    const val Tables = "draw-lasso-tables"
    const val Objects = "draw-lasso-objects"
}

/**
 * The lasso's five independent switches (Android 77b1894's `LassoPanelContent`): each kind it can
 * pick up. A list of switch rows, as GTK lays out a group of switches, rather than Android's tiles.
 * The menu stays open after each change.
 */
@Composable
internal fun LassoKit(settings: LassoSettings, onChange: (LassoSettings) -> Unit) {
    ToolKit(Strings.lasso) {
        ToolkitToggle(Strings.lasso_select_ink, settings.ink, LassoKitTags.Ink) { onChange(settings.copy(ink = it)) }
        ToolkitToggle(Strings.lasso_select_shapes, settings.shapes, LassoKitTags.Shapes) { onChange(settings.copy(shapes = it)) }
        ToolkitToggle(Strings.lasso_select_text, settings.text, LassoKitTags.Text) { onChange(settings.copy(text = it)) }
        ToolkitToggle(Strings.lasso_select_tables, settings.tables, LassoKitTags.Tables) { onChange(settings.copy(tables = it)) }
        ToolkitToggle(Strings.lasso_select_objects, settings.objects, LassoKitTags.Objects) { onChange(settings.copy(objects = it)) }
        Text(Strings.lasso_select_objects + ": " + Strings.lasso_objects_description,
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp))
    }
}
