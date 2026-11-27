package com.vivenotes.desktop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import com.vivenotes.localization.Strings
import com.vivenotes.data.AttachmentStore
import com.vivenotes.data.ImportedPicture
import com.vivenotes.data.OnlineImages
import com.vivenotes.data.PictureCamera
import com.vivenotes.data.PictureFileExtensions
import com.vivenotes.data.PictureLibrary
import com.vivenotes.data.SvgPicture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

/**
 * Pictures on desktop: the platform's file dialog to choose one, [online] search and the [camera]
 * as the Picture menu's other sources, and the attachment store to keep whatever comes from any of
 * them. Reading and re-encoding happen off the UI thread.
 *
 * [chooseFile] shows a modal dialog titled with its argument, which runs an event loop of its own
 * until it closes, so it is
 * started as its own Swing event. A coroutine launched from a click resumes on Compose's frame
 * dispatcher, inside Swing's paint; a modal loop opened there re-entered Compose's rendering and
 * Swing's painting — coroutine machinery errors, "No such child" paint failures, and a hung
 * window, on X11 and on Wayland alike.
 */
internal class DesktopPictures(
    private val store: AttachmentStore,
    override val online: OnlineImages? = null,
    override val camera: PictureCamera? = null,
    private val chooseFile: (title: String) -> File?,
) : PictureLibrary {

    override suspend fun choose(): ImportedPicture? {
        val bytes = chosenBytes(Strings.insert_picture) ?: return null
        return store.import(bytes)
    }

    /** The chosen file's bytes untouched: Import ▸ Text from image reads them, and nothing is stored. */
    override suspend fun chooseOriginal(): ByteArray? = chosenBytes(Strings.import_text_from_image)

    private suspend fun chosenBytes(title: String): ByteArray? {
        val file = withContext(FlatpakFileDialogs.dispatcher) { chooseFile(title) } ?: return null
        return withContext(Dispatchers.IO) { runCatching { file.readBytes() }.getOrNull() }
    }

    override suspend fun import(bytes: ByteArray): ImportedPicture? = store.import(bytes)

    override suspend fun importDrawn(picture: ImageBitmap): ImportedPicture? = store.importDrawn(picture.asSkiaBitmap())

    override suspend fun bytes(attachmentId: String): ByteArray? = store.bytes(attachmentId)

    override suspend fun vector(bytes: ByteArray) = withContext(Dispatchers.Default) {
        SvgPicture.read(bytes)?.painter()
    }
}

/**
 * Asks for one picture with the system dialog: GTK on Linux, under X11 and under JBR's native
 * Wayland toolkit alike, and the native dialog on Windows. Null when the user cancels.
 */
internal fun choosePictureFile(owner: Frame?, title: String = Strings.insert_picture): File? {
    if (FlatpakFileDialogs.enabled) return FlatpakFileDialogs.choose(title, PictureFileExtensions)
    val dialog = FileDialog(owner, title, FileDialog.LOAD)
    dialog.isMultipleMode = false
    dialog.setFilenameFilter { _, name -> name.substringAfterLast('.', "").lowercase() in PictureFileExtensions }
    // Windows ignores filename filters but reads a pattern list from the file name field.
    if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) {
        dialog.file = PictureFileExtensions.joinToString(";") { "*.$it" }
    }
    try {
        dialog.isVisible = true
        return dialog.files.firstOrNull()
    } finally {
        dialog.dispose()
    }
}
