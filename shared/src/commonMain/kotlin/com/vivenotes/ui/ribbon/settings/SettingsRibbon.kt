package com.vivenotes.ui.ribbon.settings

import com.vivenotes.ai.AiModels
import com.vivenotes.localization.Strings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vivenotes.ui.icons.SettingsSymbols
import com.vivenotes.ui.icons.aboutGlyph
import com.vivenotes.ui.icons.hardwareGlyph
import com.vivenotes.ui.icons.integratedGlyph
import com.vivenotes.ui.icons.linkPreviewGlyph
import com.vivenotes.ui.ribbon.ribbonStyle
import com.vivenotes.ui.ribbon.ribbonActiveIndicator
import com.vivenotes.ui.ribbon.ribbonBottomBorder
import com.vivenotes.ui.shell.WorkspaceTestTags

internal const val LINK_PREVIEWS_TAG = "settings-link-previews"

/**
 * Settings commands share a compact tab strip; active preferences and panes get an underline.
 * Models stays disabled where the platform has no models to manage. The graphics card switch shows
 * only where [aiModels] has a graphics card runtime to offer.
 */
@Composable
internal fun SettingsRibbon(onInterface: () -> Unit, hardwareOpen: Boolean, onHardware: () -> Unit,
    linkPreviews: Boolean, onLinkPreviewsChange: (Boolean) -> Unit, onAbout: () -> Unit,
    modelsAvailable: Boolean = false, modelsOpen: Boolean = false, onModels: () -> Unit = {},
    aiModels: AiModels? = null) {
    Box(
        modifier = Modifier.fillMaxWidth().height(46.dp)
            .background(ribbonStyle.background)
            .ribbonBottomBorder()
            .testTag(WorkspaceTestTags.RibbonBar),
    ) {
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SettingsTab(Strings.interface_label, icon = { _, _ -> SettingsSymbols.DisplaySettings }, monochrome = true,
                tag = InterfaceTags.Open, onClick = onInterface)
            SettingsTab(Strings.link_previews, icon = ::linkPreviewGlyph,
                tag = LINK_PREVIEWS_TAG, active = linkPreviews,
                onClick = { onLinkPreviewsChange(!linkPreviews) })
            SettingsTab(Strings.hardware, icon = ::hardwareGlyph,
                tag = HardwareTags.Open, active = hardwareOpen, onClick = onHardware)
            SettingsTab(Strings.models, icon = ::integratedGlyph, tag = ModelsTags.Open, active = modelsOpen,
                enabled = modelsAvailable, onClick = onModels)
            if (aiModels != null && aiModels.gpuRuntimeBytes > 0) GraphicsCardToggle(aiModels)
            SettingsTab(Strings.about, icon = ::aboutGlyph, tag = AboutTags.Open, onClick = onAbout)
        }
    }
}

@Composable
internal fun SettingsTab(label: String, icon: (Color, Color) -> ImageVector,
    tag: String = "settings-${label.lowercase()}", active: Boolean = false,
    enabled: Boolean = true, monochrome: Boolean = false, onClick: () -> Unit = {}) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val textColor = when {
        active -> ribbonStyle.activeText
        hovered && enabled -> ribbonStyle.hoverText
        enabled -> ribbonStyle.normalText
        else -> ribbonStyle.disabledText
    }
    val accent = if (enabled) ribbonStyle.accent else ribbonStyle.disabledAccent
    val image = remember(icon, textColor, accent) { icon(textColor, accent) }
    Box(
        modifier = Modifier.height(46.dp)
            .background(if (hovered && enabled) ribbonStyle.hover else Color.Transparent)
            .ribbonActiveIndicator(active)
            .hoverable(interaction, enabled = enabled)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled,
                role = Role.Button, onClick = onClick)
            .testTag(tag)
            .semantics { selected = active },
        contentAlignment = Alignment.Center,
    ) {
        Row(modifier = Modifier.padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(image, contentDescription = null,
                tint = if (monochrome) textColor else Color.Unspecified,
                modifier = Modifier.size(18.dp).testTag("settings-icon-${tag.removePrefix("settings-").removeSuffix("-open")}"))
            Text(label, color = textColor, style = TextStyle(fontSize = 13.sp), maxLines = 1)
        }
    }
}
