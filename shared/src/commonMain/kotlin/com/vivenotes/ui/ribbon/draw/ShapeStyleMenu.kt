package com.vivenotes.ui.ribbon.draw

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.vivenotes.localization.Strings
import com.vivenotes.model.ink.MAX_WAVE_FREQUENCY
import com.vivenotes.model.ink.MIN_WAVE_FREQUENCY
import com.vivenotes.model.ink.ShapeKind
import com.vivenotes.ui.components.ContextMenu
import com.vivenotes.ui.components.ContextMenuItem
import com.vivenotes.ui.components.ContextMenuDivider
import com.vivenotes.ui.components.ContextSubmenu
import com.vivenotes.ui.icons.DrawSymbols
import com.vivenotes.ui.icons.GraphSymbols
import com.vivenotes.ui.icons.NavigationSymbols
import com.vivenotes.ui.icons.ObjectSymbols

/** Test tags for the variant menu shown after recognition and from the object's right-click menu. */
internal object ShapeStyleMenuTags {
    const val Change = "shape-style-change"
    fun variant(kind: ShapeKind) = "shape-style-${kind.name.lowercase()}"
    const val Popup = "shape-style-popup"
    const val Frequency = "shape-style-frequency"
    fun frequency(value: Int) = "$Frequency-$value"
    const val FrequencyIncrease = "shape-style-frequency-increase"
    const val FrequencyDecrease = "shape-style-frequency-decrease"
}

/** The variants offered for a shape from a recognized family; solids keep their drawn geometry. */
internal fun shapeStyleVariants(kind: ShapeKind): List<ShapeKind> {
    val variants = com.vivenotes.workspace.shapeVariants(kind).sortedBy { it.ordinal }
    return variants.takeIf { it.size > 1 } ?: emptyList()
}

/**
 * The `Change style` row of the object's right-click menu. Every variant of the shape's family is a
 * command: picking one reseeds the shape in place, keeping its colour, line and fill. Waves also get
 * their frequency here, so the setting remains reachable after the recognition popup is dismissed.
 */
@Composable
internal fun ColumnScope.ShapeStyleMenuItems(
    kind: ShapeKind,
    enabled: Boolean,
    onPick: (ShapeKind) -> Unit,
    waveFrequency: Int = MIN_WAVE_FREQUENCY,
    onWaveFrequency: ((Int) -> Unit)? = null,
) {
    val variants = shapeStyleVariants(kind)
    if (variants.isEmpty() && (onWaveFrequency == null || !kind.isWave)) return
    if (variants.isNotEmpty()) ContextSubmenu(
        label = Strings.change_shape_style,
        icon = DrawSymbols.Shape,
        enabled = enabled,
        modifier = Modifier.testTag(ShapeStyleMenuTags.Change),
    ) {
        variants.forEach { variant ->
            ContextMenuItem(
                label = variant.label,
                icon = ObjectSymbols.LineStyle,
                enabled = enabled,
                onClick = { onPick(variant) },
                modifier = Modifier.testTag(ShapeStyleMenuTags.variant(variant)),
            )
        }
    }
    if (kind.isWave && onWaveFrequency != null) waveFrequencyItems(waveFrequency, enabled, onWaveFrequency)
}

/**
 * The small menu that follows a held-ink recognition: the shape is already on the page as a mother
 * shape, and this lets the user replace it with the exact variant they meant. A wave's left and right
 * handles set its length; this menu sets its sine/cosine phase and its number of periods.
 */
@Composable
internal fun ShapeStylePopup(
    anchor: androidx.compose.ui.geometry.Offset?,
    kind: ShapeKind?,
    enabled: Boolean,
    onPick: (ShapeKind) -> Unit,
    onDismiss: () -> Unit,
    waveFrequency: Int = MIN_WAVE_FREQUENCY,
    onWaveFrequency: ((Int) -> Unit)? = null,
) {
    if (kind == null) return
    ContextMenu(anchor = anchor, onDismiss = onDismiss, modifier = Modifier.testTag(ShapeStyleMenuTags.Popup)) {
        variantsMenu(kind, enabled, onPick, waveFrequency, onWaveFrequency)
    }
}

@Composable
private fun ColumnScope.variantsMenu(
    kind: ShapeKind,
    enabled: Boolean,
    onPick: (ShapeKind) -> Unit,
    waveFrequency: Int,
    onWaveFrequency: ((Int) -> Unit)?,
) {
    val variants = shapeStyleVariants(kind)
    if (variants.isEmpty() && (onWaveFrequency == null || !kind.isWave)) return
    if (variants.isNotEmpty()) {
        ContextMenuItem(
            label = Strings.choose_shape_style,
            icon = DrawSymbols.Shape,
            enabled = false,
            onClick = {},
        )
        ContextMenuDivider()
        variants.forEach { variant ->
            ContextMenuItem(
                label = variant.label,
                icon = DrawSymbols.Shape,
                enabled = enabled,
                onClick = { onPick(variant) },
                modifier = Modifier.testTag(ShapeStyleMenuTags.variant(variant)),
            )
        }
    }
    if (kind.isWave && onWaveFrequency != null) waveFrequencyItems(waveFrequency, enabled, onWaveFrequency)
}

/** A read-out of the current period count and one row in each direction, bounded like the model. */
@Composable
private fun ColumnScope.waveFrequencyItems(frequency: Int, enabled: Boolean, onFrequency: (Int) -> Unit) {
    ContextMenuDivider()
    ContextMenuItem(
        label = Strings.wave_frequency_value(frequency),
        icon = GraphSymbols.Tune,
        enabled = false,
        onClick = {},
        modifier = Modifier.testTag(ShapeStyleMenuTags.frequency(frequency)),
    )
    ContextMenuItem(
        label = Strings.wave_frequency_increase,
        icon = NavigationSymbols.Add,
        enabled = enabled && frequency < MAX_WAVE_FREQUENCY,
        onClick = { onFrequency(frequency + 1) },
        modifier = Modifier.testTag(ShapeStyleMenuTags.FrequencyIncrease),
    )
    ContextMenuItem(
        label = Strings.wave_frequency_decrease,
        icon = ObjectSymbols.Remove,
        enabled = enabled && frequency > MIN_WAVE_FREQUENCY,
        onClick = { onFrequency(frequency - 1) },
        modifier = Modifier.testTag(ShapeStyleMenuTags.FrequencyDecrease),
    )
}
