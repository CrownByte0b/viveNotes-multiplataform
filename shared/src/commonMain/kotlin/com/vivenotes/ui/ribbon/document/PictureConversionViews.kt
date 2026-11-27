package com.vivenotes.ui.ribbon.document

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.vivenotes.ai.AiModelCatalog
import com.vivenotes.ai.formatModelBytes
import com.vivenotes.localization.Strings
import com.vivenotes.ui.components.DesktopDialogFrame
import com.vivenotes.ui.icons.ObjectSymbols
import com.vivenotes.ui.shell.StatusBanner
import kotlinx.coroutines.delay

internal object PictureConversionTags {
    const val Convert = "object-picture-convert"
    const val Bar = "picture-conversion"
    const val Stop = "picture-conversion-stop"
    const val Message = "picture-conversion-message"
    const val Question = "picture-layout-question"
    const val Download = "picture-layout-download"
    const val WithoutLayout = "picture-layout-without"
    const val CancelQuestion = "picture-layout-cancel"
}

/**
 * The conversion under way, over the canvas: what it is doing, how far along, and Stop. Over the
 * canvas rather than on the picture, so it stays in view however the page scrolls or what is selected.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PictureConversionBar(conversions: PictureConversions) {
    val running by conversions.running.collectAsState()
    val conversion = running ?: return
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().testTag(PictureConversionTags.Bar),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(ObjectSymbols.ConvertToText, contentDescription = null, modifier = Modifier.size(20.dp))
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(conversion.stage.label(), style = MaterialTheme.typography.bodyMedium)
                val fraction = conversion.stage.fraction()
                if (fraction == null) LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                else LinearWavyProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            }
            TextButton(onClick = conversions::stop, shape = MaterialTheme.shapes.small,
                modifier = Modifier.testTag(PictureConversionTags.Stop)) { Text(Strings.stop_converting) }
        }
    }
}

/** How a conversion that placed nothing ended. It goes by itself after a while, or with the next. */
@Composable
internal fun PictureConversionMessage(conversions: PictureConversions) {
    val message = conversions.message ?: return
    LaunchedEffect(message) {
        delay(MESSAGE_MILLIS)
        conversions.dismissMessage()
    }
    StatusBanner(message, Modifier.testTag(PictureConversionTags.Message))
}

/** Asked once a conversion needs the layout model and it is not here: fetch it, or read without it. */
@Composable
internal fun PictureLayoutQuestion(conversions: PictureConversions) {
    if (conversions.asking == null) return
    DesktopDialogFrame(
        title = Strings.download_the_layout_model,
        icon = ObjectSymbols.ConvertToText,
        onDismiss = { conversions.answer(null) },
        maxWidth = 460.dp,
        modifier = Modifier.testTag(PictureConversionTags.Question),
        content = {
            Text(Strings.the_layout_model_finds_value(formatModelBytes(AiModelCatalog.pictureLayoutBytes)),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        },
        actions = {
            TextButton(onClick = { conversions.answer(null) }, shape = MaterialTheme.shapes.small,
                modifier = Modifier.testTag(PictureConversionTags.CancelQuestion)) { Text(Strings.cancel) }
            OutlinedButton(onClick = { conversions.answer(false) }, shape = MaterialTheme.shapes.small,
                modifier = Modifier.testTag(PictureConversionTags.WithoutLayout)) { Text(Strings.convert_without_it) }
            Button(onClick = { conversions.answer(true) }, shape = MaterialTheme.shapes.small,
                modifier = Modifier.testTag(PictureConversionTags.Download)) { Text(Strings.download_and_convert) }
        },
    )
}

private const val MESSAGE_MILLIS = 8_000L
