package com.vivenotes.ui.canvas

import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import com.vivenotes.ui.components.onSecondaryPress

/**
 * A right-click on a handle, or a finger held on it, opens the menu of the object the handle belongs
 * to, as the same press on the object does. A handle lies over its object or beside it, and Compose
 * gives a press to the topmost element under the pointer alone, so the object never sees it.
 *
 * [topLeft] is where the handle is laid, in page dp, and [onMenu] receives the page point pressed:
 * the handle's pixels are page dp at the density, the zoom being a layer scale above the page, or at
 * [scale] for a handle laid over the view instead. Null [onMenu] leaves the handle as it is.
 */
internal fun Modifier.handleMenu(key: Any?, topLeft: Offset, onMenu: ((Offset) -> Unit)?, scale: Float? = null): Modifier =
    if (onMenu == null) this else composed {
        val pixels by rememberUpdatedState(scale ?: LocalDensity.current.density)
        val origin by rememberUpdatedState(topLeft)
        val currentMenu by rememberUpdatedState(onMenu)
        // One callback for the handle's life, reading where it is now: a moved handle keeps its press.
        val open = remember { { local: Offset -> currentMenu(origin + local / pixels) } }
        onSecondaryPress(key, open)
    }
