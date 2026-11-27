package com.vivenotes.ui.ribbon.file

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivenotes.data.PictureLibrary
import com.vivenotes.diagnostics.DebugLog
import com.vivenotes.ui.ribbon.PictureConversions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * File ▸ Import ▸ Text from image: an image file chosen with the platform's dialog and handed, as it
 * is on disk, to the conversion that Convert to text runs on a page's picture. Read at the size it
 * was taken rather than the one the attachment store would keep, and never stored: only what it
 * says lands on the page.
 */
internal class TextFromImageRequests {
    /** The chooser is open: the menu waits until it closes. */
    var choosing by mutableStateOf(false)
        private set

    fun choose(pictures: PictureLibrary, conversions: PictureConversions, scope: CoroutineScope, log: DebugLog) {
        if (choosing) return
        choosing = true
        scope.launch {
            val bytes = try {
                pictures.chooseOriginal()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                log.failure("import", "image chooser", failure)
                null
            } finally {
                choosing = false
            }
            log.event("import") { if (bytes == null) "no image chosen" else "image chosen for its text" }
            bytes?.let(conversions::convertImage)
        }
    }
}
