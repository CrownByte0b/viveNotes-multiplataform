package com.vivenotes.ui.ribbon.document

import com.vivenotes.localization.Strings
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.vivenotes.ui.canvas.SelectionColorPicker
import com.vivenotes.ui.components.TooltipIconButton
import com.vivenotes.ui.components.WavyLoadingIndicator
import com.vivenotes.ui.ribbon.PictureConversionTags
import com.vivenotes.ui.icons.ObjectSymbols

internal object PictureObjectTags {
    const val Background = "object-picture-background"
}

/**
 * Convert to text on the picture toolkit: [converting] while this picture is being read, when the
 * same button stops it. Null where nothing can read pictures, or more than one is held.
 */
internal class PictureToolkitConversion(val converting: Boolean, val onConvert: () -> Unit, val onStop: () -> Unit)

/**
 * Picture-specific extension of the Prime Object toolkit: a colour behind the pixels, which shows
 * wherever the picture is transparent. The shape fill's palette in its own words and glyphs.
 * [background] is null when the held pictures have none or disagree; a choice then sets them all.
 * [conversion] adds Convert to text for a single picture.
 */
@Composable
internal fun PictureObjectTools(background: Int?, onBackground: (Int?) -> Unit, conversion: PictureToolkitConversion? = null) {
    SelectionColorPicker(onColor = onBackground, onNoFill = { onBackground(null) }, selectedColor = background,
        noFillLabel = Strings.no_background, noFillIcon = ObjectSymbols.BackgroundNone) { open ->
        TooltipIconButton(Strings.change_background_color, onClick = open, tooltipPosition = TooltipAnchorPosition.Above,
            modifier = Modifier.size(32.dp).testTag(PictureObjectTags.Background)) {
            Icon(if (background == null) ObjectSymbols.BackgroundNone else ObjectSymbols.BackgroundReplace,
                contentDescription = null, modifier = Modifier.size(18.dp))
        }
    }
    if (conversion != null) {
        TooltipIconButton(if (conversion.converting) Strings.stop_converting else Strings.convert_to_text,
            onClick = if (conversion.converting) conversion.onStop else conversion.onConvert,
            tooltipPosition = TooltipAnchorPosition.Above,
            modifier = Modifier.size(32.dp).testTag(PictureConversionTags.Convert)) {
            if (conversion.converting) WavyLoadingIndicator(size = 18.dp, color = LocalContentColor.current)
            else Icon(ObjectSymbols.ConvertToText, contentDescription = null, modifier = Modifier.size(18.dp))
        }
    }
}
