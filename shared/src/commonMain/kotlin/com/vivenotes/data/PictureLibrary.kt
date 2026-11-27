package com.vivenotes.data

/** A stored picture, as Android's `AttachmentStore.import` reports it: the id and its pixel size. */
data class ImportedPicture(val attachmentId: String, val pixelWidth: Int, val pixelHeight: Int)

/** Picture formats accepted by the attachment store: what the file dialog offers and a drop takes. */
val PictureFileExtensions = listOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "ico", "wbmp", "svg")

/**
 * Pictures kept outside the document, the way Android keeps them: the page holds an
 * `Outline.Image` naming an attachment, and the bytes live in the attachment store.
 *
 * The desktop implements it over the stored files and the platform's file dialog; tests fake it.
 */
interface PictureLibrary {

    /**
     * Lets the user choose a picture and stores it. Null when they cancel or it is not a picture.
     *
     * Called from Compose's frame. An implementation that shows a modal dialog must first leave
     * that frame — on desktop, by opening it as an event of its own — because a modal dialog runs a
     * nested event loop, and Compose's rendering is not re-entrant.
     */
    suspend fun choose(): ImportedPicture?

    /**
     * Lets the user choose a picture file and returns its bytes as they are on disk — not stored, not
     * shrunk — for Import ▸ Text from image, which reads a photo at the size it was taken. Null when
     * they cancel, the file cannot be read, or the platform has no chooser. Called as [choose] is.
     */
    suspend fun chooseOriginal(): ByteArray? = null

    /**
     * Stores a picture already in memory — one downloaded or photographed rather than chosen — as
     * Android's `AttachmentStore.import(bytes)` does. Null when the bytes are not a picture.
     */
    suspend fun import(bytes: ByteArray): ImportedPicture?

    /**
     * Stores a picture this app drew — a page of an imported document — losslessly and at its own
     * size, as Android's `AttachmentStore.importDrawn`. Null where pictures cannot be drawn and kept.
     */
    suspend fun importDrawn(picture: androidx.compose.ui.graphics.ImageBitmap): ImportedPicture? = null

    /** The stored bytes of [attachmentId], or null when there is no such file. */
    suspend fun bytes(attachmentId: String): ByteArray?

    /** A vector painter for an SVG, or null for raster/unsupported input. Does not alter the bytes. */
    suspend fun vector(bytes: ByteArray): androidx.compose.ui.graphics.painter.Painter? = null

    /** The Picture menu's "Search online"; null where the platform offers none. */
    val online: OnlineImages? get() = null

    /** The Picture menu's "Camera"; null where the platform has no way to take a photo. */
    val camera: PictureCamera? get() = null
}
