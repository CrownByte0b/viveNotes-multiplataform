package com.vivenotes.ui.ribbon.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.vivenotes.ai.AiModels
import com.vivenotes.localization.Strings
import com.vivenotes.ui.icons.SettingsSymbols

internal const val GRAPHICS_CARD_TAG = "settings-graphics-card"

/**
 * Lets text and layout recognition run on the graphics card, or keeps them on the processor: a
 * plain switch for testing until Settings → Models has a row for the card. On while the user
 * wants the card and its runtime is installed or downloading; turning it on downloads the runtime
 * when it is missing. Whether the card is then used is the self-test's call.
 */
@Composable
internal fun GraphicsCardToggle(models: AiModels) {
    val state by models.state.collectAsState()
    val on = state.graphicsCardOn
    SettingsTab(Strings.graphics_card, icon = { _, _ -> SettingsSymbols.Memory }, monochrome = true,
        tag = GRAPHICS_CARD_TAG, active = on, onClick = { models.useGraphicsCard(!on) })
}
