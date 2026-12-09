package com.vivenotes.ui.ribbon

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutIdParentData
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vivenotes.ui.components.HoverTooltip
import com.vivenotes.localization.Strings
import com.vivenotes.ui.icons.DocumentSymbols
import com.vivenotes.ui.icons.NavigationSymbols
import com.vivenotes.ui.shell.WorkspaceTestTags
import androidx.compose.material3.LocalContentColor

/** Pieces shared by the File, Draw, Document and View ribbon tabs. */

/**
 * Whether ribbons that overflow show the rows past their first. One choice for every tab, kept for
 * the session: [WorkspaceRibbon][com.vivenotes.ui.shell.WorkspaceRibbon] provides it.
 */
internal class RibbonExpansion {
    var expanded by mutableStateOf(false)
}

internal val LocalRibbonExpansion = staticCompositionLocalOf<RibbonExpansion?> { null }

/** Semantics identifier of the More commands toggle. */
internal const val RibbonMoreCommandsTag = "ribbon-more-commands"

/**
 * The strip under the tabs. Its commands adapt to the width they get (see [planRibbon]): labels give
 * way to icons a group at a time; groups that still do not fit move to a second row behind the More
 * commands toggle, so a window tiled at half a screen keeps every command within reach and the strip
 * keeps its 46 dp until that row is asked for.
 */
@Composable
internal fun RibbonBar(
    modifier: Modifier = Modifier,
    contentPadding: Dp = 12.dp,
    spacing: Dp = 6.dp,
    /** After More commands is pressed, which takes the keyboard from whatever had it. */
    onOverflowToggle: () -> Unit = {},
    content: @Composable () -> Unit,
) {
    val expansion = LocalRibbonExpansion.current ?: remember { RibbonExpansion() }
    var overflowing by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().heightIn(min = 46.dp)
        .background(ribbonStyle.background).ribbonBottomBorder()
        .testTag(WorkspaceTestTags.RibbonBar)) {
        AdaptiveRibbonRow(
            modifier = Modifier.fillMaxWidth().then(modifier),
            spacing = spacing,
            startPadding = contentPadding,
            endPadding = contentPadding,
            expanded = expansion.expanded,
            onOverflowChange = { overflowing = it },
        ) {
            content()
            // Unplaced while everything fits; it must not be announced or found then either.
            Box(Modifier.layoutId(RibbonOverflowToggle).then(if (overflowing) Modifier else Modifier.clearAndSetSemantics {})) {
                RibbonIcon(
                    if (expansion.expanded) NavigationSymbols.ExpandLess else NavigationSymbols.ExpandMore,
                    if (expansion.expanded) Strings.fewer_ribbon_commands else Strings.more_ribbon_commands,
                    selected = expansion.expanded,
                    tag = RibbonMoreCommandsTag,
                ) {
                    expansion.expanded = !expansion.expanded
                    onOverflowToggle()
                }
            }
        }
    }
}

/** Dense icon controls keep their tooltip while sharing the flat hover and underline treatment. */
@Composable
internal fun RibbonIcon(
    icon: ImageVector,
    label: String,
    selected: Boolean = false,
    enabled: Boolean = true,
    tag: String = "document-${label.lowercase().replace(' ', '-')}",
    twoTone: Boolean = false,
    /**
     * Marks a button that opens a menu rather than acting — Android's `RibbonButtonSlot`. It adds
     * the small triangle [RibbonCommand] and the Styles picker carry, so an icon that opens a menu
     * reads differently from one that acts the moment it is pressed. The slot widens to fit it
     * rather than shrinking the icon.
     */
    dropdown: Boolean = false,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val tint = when {
        !enabled -> ribbonStyle.disabledText
        selected -> ribbonStyle.activeText
        hovered -> ribbonStyle.hoverText
        else -> ribbonStyle.normalText
    }
    HoverTooltip(label) {
        Box(
            Modifier.then(if (dropdown) Modifier.height(46.dp) else Modifier.size(width = 40.dp, height = 46.dp))
                .background(if (hovered && enabled) ribbonStyle.hover else Color.Transparent)
                .ribbonActiveIndicator(selected)
                .hoverable(interaction, enabled = enabled)
                .clickable(interactionSource = interaction, indication = null, enabled = enabled,
                    role = if (dropdown) Role.DropdownList else Role.Button, onClick = onClick)
                .testTag(tag)
                .semantics { contentDescription = label; this.selected = selected },
            contentAlignment = Alignment.Center,
        ) {
            val glyph = @Composable {
                Icon(icon, contentDescription = null, tint = if (twoTone) Color.Unspecified else tint,
                    modifier = Modifier.size(18.dp).alpha(if (enabled || !twoTone) 1f else 0.72f))
            }
            if (dropdown) {
                // The icon keeps the plain button's 11 dp lead, so it sits where its neighbours' do.
                Row(Modifier.padding(start = 11.dp, end = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    glyph()
                    Icon(DocumentSymbols.ArrowDropDown, contentDescription = null, tint = tint,
                        modifier = Modifier.size(16.dp).testTag(RibbonIconTags.dropdown(tag)))
                }
            } else {
                glyph()
            }
        }
    }
}

/** Semantics identifiers for parts of a [RibbonIcon]. */
internal object RibbonIconTags {
    /** The triangle a [RibbonIcon] with `dropdown` carries. */
    fun dropdown(tag: String): String = "$tag-dropdown"
}

/**
 * A labelled ribbon control, with an optional icon and active underline.
 *
 * Given less than its full width by [AdaptiveRibbonRow], a command with an icon drops its label and
 * shows only the icon (and drop-down triangle); the label then becomes its tooltip and accessibility
 * label. [describeWhenCompact] is false where the caller already wraps the command in a tooltip and
 * gives it a description of its own.
 */
@Composable
internal fun RibbonCommand(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    enabled: Boolean = true,
    dropdown: Boolean = false,
    describeWhenCompact: Boolean = true,
    icon: @Composable (() -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var compact by remember { mutableStateOf(false) }
    val textColor = when {
        !enabled -> ribbonStyle.disabledText
        active -> ribbonStyle.activeText
        hovered -> ribbonStyle.hoverText
        else -> ribbonStyle.normalText
    }
    val command = @Composable {
        CollapsibleLabelRow(
            label = label,
            color = textColor,
            onCompactChange = { compact = it },
            modifier = modifier.height(46.dp)
                .background(if (hovered && enabled) ribbonStyle.hover else Color.Transparent)
                .ribbonActiveIndicator(active)
                .hoverable(interaction, enabled = enabled)
                .clickable(interactionSource = interaction, indication = null, enabled = enabled,
                    role = if (dropdown) Role.DropdownList else Role.Button, onClick = onClick)
                .semantics {
                    selected = active
                    if (compact && describeWhenCompact) contentDescription = label
                }
                .padding(horizontal = 14.dp),
            icon = icon?.let { content ->
                {
                    Box(Modifier.alpha(if (enabled) 1f else 0.72f)) {
                        CompositionLocalProvider(LocalContentColor provides textColor) { content() }
                    }
                }
            },
            trailing = if (dropdown) {
                {
                    Icon(DocumentSymbols.ArrowDropDown, contentDescription = null, tint = textColor,
                        modifier = Modifier.size(16.dp))
                }
            } else null,
        )
    }
    if (describeWhenCompact) HoverTooltip(label, enabled = compact) { command() } else command()
}

private const val CommandIcon = "icon"
private const val CommandLabel = "label"
private const val CommandTrailing = "trailing"

/**
 * [icon], [label] and [trailing] in a row that leaves the label out when it is given less than the
 * width all three need. Its min intrinsic width is the width without the label (without an icon there
 * is nothing to show instead, so the label stays), its max intrinsic width the width with it: what
 * [AdaptiveRibbonRow] asks every child. [onCompactChange] reports each measurement's outcome.
 */
@Composable
internal fun CollapsibleLabelRow(
    label: String,
    color: Color,
    onCompactChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    labelGap: Dp = 7.dp,
    trailingGap: Dp = 4.dp,
    icon: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val currentOnCompactChange by rememberUpdatedState(onCompactChange)
    val policy = remember(labelGap, trailingGap) {
        CollapsibleLabelPolicy(labelGap, trailingGap) { currentOnCompactChange(it) }
    }
    Layout(
        content = {
            if (icon != null) Box(Modifier.layoutId(CommandIcon)) { icon() }
            Text(label, style = TextStyle(fontSize = 13.sp), maxLines = 1, color = color,
                modifier = Modifier.layoutId(CommandLabel))
            if (trailing != null) Box(Modifier.layoutId(CommandTrailing)) { trailing() }
        },
        modifier = modifier,
        measurePolicy = policy,
    )
}

private class CollapsibleLabelPolicy(
    private val labelGap: Dp,
    private val trailingGap: Dp,
    private val onCompactChange: (Boolean) -> Unit,
) : MeasurePolicy {
    private fun Density.widths(icon: Int?, label: Int, trailing: Int?): Pair<Int, Int> {
        val start = icon?.let { it + labelGap.roundToPx() } ?: 0
        val end = trailing?.let { it + trailingGap.roundToPx() } ?: 0
        val full = start + label + end
        val compact = if (icon == null) full else icon + (trailing?.let { it + trailingGap.roundToPx() } ?: 0)
        return full to compact
    }

    override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        val loose = Constraints(maxHeight = constraints.maxHeight)
        val icon = measurables.firstOrNull { it.layoutId == CommandIcon }?.measure(loose)
        val label = measurables.first { it.layoutId == CommandLabel }.measure(loose)
        val trailing = measurables.firstOrNull { it.layoutId == CommandTrailing }?.measure(loose)
        val (full, compactWidth) = widths(icon?.width, label.width, trailing?.width)
        val compact = icon != null && constraints.hasBoundedWidth && full > constraints.maxWidth
        onCompactChange(compact)
        val content = if (compact) compactWidth else full
        val width = content.coerceIn(constraints.minWidth, constraints.maxWidth)
        val height = maxOf(icon?.height ?: 0, label.height, trailing?.height ?: 0)
            .coerceIn(constraints.minHeight, constraints.maxHeight)
        return layout(width, height) {
            var x = (width - content) / 2
            if (icon != null) {
                icon.placeRelative(x, (height - icon.height) / 2)
                x += icon.width + if (compact) 0 else labelGap.roundToPx()
            }
            if (!compact) {
                label.placeRelative(x, (height - label.height) / 2)
                x += label.width
            }
            if (trailing != null) {
                x += trailingGap.roundToPx()
                trailing.placeRelative(x, (height - trailing.height) / 2)
            }
        }
    }

    private val IntrinsicMeasurable.id: Any? get() = (parentData as? LayoutIdParentData)?.layoutId

    private fun IntrinsicMeasureScope.intrinsicWidths(measurables: List<IntrinsicMeasurable>, height: Int): Pair<Int, Int> =
        widths(
            measurables.firstOrNull { it.id == CommandIcon }?.maxIntrinsicWidth(height),
            measurables.first { it.id == CommandLabel }.maxIntrinsicWidth(height),
            measurables.firstOrNull { it.id == CommandTrailing }?.maxIntrinsicWidth(height),
        )

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int =
        intrinsicWidths(measurables, height).first

    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int =
        intrinsicWidths(measurables, height).second

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int =
        measurables.maxOf { it.maxIntrinsicHeight(Constraints.Infinity) }

    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int =
        measurables.maxOf { it.minIntrinsicHeight(Constraints.Infinity) }
}

@Composable
internal fun RibbonDivider() {
    Spacer(Modifier.ribbonGroupDivider().padding(horizontal = 3.dp).width(1.dp).height(22.dp)
        .background(ribbonStyle.divider))
}

