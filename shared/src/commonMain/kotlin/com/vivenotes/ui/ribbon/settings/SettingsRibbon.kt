package com.vivenotes.ui.ribbon.settings

import com.vivenotes.localization.Strings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.vivenotes.ui.icons.DrawSymbols
import com.vivenotes.ui.icons.SettingsSymbols
import com.vivenotes.ui.icons.aboutGlyph
import com.vivenotes.ui.icons.dictionaryGlyph
import com.vivenotes.ui.icons.hardwareGlyph
import com.vivenotes.ui.icons.integratedGlyph
import com.vivenotes.ui.icons.linkPreviewGlyph
import com.vivenotes.ui.components.HoverTooltip
import com.vivenotes.ui.ribbon.CollapsibleLabelRow
import com.vivenotes.ui.ribbon.RibbonBar
import com.vivenotes.ui.ribbon.ribbonStyle
import com.vivenotes.ui.ribbon.ribbonActiveIndicator

internal const val LINK_PREVIEWS_TAG = "settings-link-previews"

/**
 * Settings commands share a compact tab strip; active preferences and panes get an underline.
 * Models stays disabled where the platform has no models to manage. In a narrow window the labels
 * give way to icons like every ribbon's (see [RibbonBar]).
 */
@Composable
internal fun SettingsRibbon(onInterface: () -> Unit, hardwareOpen: Boolean, onHardware: () -> Unit,
    linkPreviews: Boolean, onLinkPreviewsChange: (Boolean) -> Unit, onAbout: () -> Unit,
    modelsAvailable: Boolean = false, modelsOpen: Boolean = false, onModels: () -> Unit = {},
    dictionaryAvailable: Boolean = false, dictionaryOpen: Boolean = false, onDictionary: () -> Unit = {},
    recognitionOpen: Boolean = false, onRecognition: () -> Unit = {}) {
    RibbonBar {
        SettingsTab(Strings.interface_label, icon = { _, _ -> SettingsSymbols.DisplaySettings }, monochrome = true,
            tag = InterfaceTags.Open, onClick = onInterface)
        SettingsTab(Strings.link_previews, icon = ::linkPreviewGlyph,
            tag = LINK_PREVIEWS_TAG, active = linkPreviews,
            onClick = { onLinkPreviewsChange(!linkPreviews) })
        SettingsTab(Strings.hardware, icon = ::hardwareGlyph,
            tag = HardwareTags.Open, active = hardwareOpen, onClick = onHardware)
        SettingsTab(Strings.shape_recognition, icon = { _, _ -> DrawSymbols.Shape }, monochrome = true,
            tag = RecognitionTags.Open, active = recognitionOpen, onClick = onRecognition)
        SettingsTab(Strings.models, icon = ::integratedGlyph, tag = ModelsTags.Open, active = modelsOpen,
            enabled = modelsAvailable, onClick = onModels)
        // The spelling checker's word list: kept on this device, and kept with the checker off.
        if (dictionaryAvailable) SettingsTab(Strings.settings_dictionary, icon = ::dictionaryGlyph,
            tag = com.vivenotes.ui.spelling.SpellingTags.DictionaryOpen, active = dictionaryOpen, onClick = onDictionary)
        SettingsTab(Strings.about, icon = ::aboutGlyph, tag = AboutTags.Open, onClick = onAbout)
    }
}

@Composable
private fun SettingsTab(label: String, icon: (Color, Color) -> ImageVector,
    tag: String = "settings-${label.lowercase()}", active: Boolean = false,
    enabled: Boolean = true, monochrome: Boolean = false, onClick: () -> Unit = {}) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var compact by remember { mutableStateOf(false) }
    val textColor = when {
        active -> ribbonStyle.activeText
        hovered && enabled -> ribbonStyle.hoverText
        enabled -> ribbonStyle.normalText
        else -> ribbonStyle.disabledText
    }
    val accent = if (enabled) ribbonStyle.accent else ribbonStyle.disabledAccent
    val image = remember(icon, textColor, accent) { icon(textColor, accent) }
    HoverTooltip(label, enabled = compact) {
        CollapsibleLabelRow(
            label = label,
            color = textColor,
            onCompactChange = { compact = it },
            modifier = Modifier.height(46.dp)
                .background(if (hovered && enabled) ribbonStyle.hover else Color.Transparent)
                .ribbonActiveIndicator(active)
                .hoverable(interaction, enabled = enabled)
                .clickable(interactionSource = interaction, indication = null, enabled = enabled,
                    role = Role.Button, onClick = onClick)
                .testTag(tag)
                .semantics {
                    selected = active
                    if (compact) contentDescription = label
                }
                .padding(horizontal = 14.dp),
            icon = {
                Icon(image, contentDescription = null,
                    tint = if (monochrome) textColor else Color.Unspecified,
                    modifier = Modifier.size(18.dp).testTag("settings-icon-${tag.removePrefix("settings-").removeSuffix("-open")}"))
            },
        )
    }
}
