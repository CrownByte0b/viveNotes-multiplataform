package com.vivenotes.picturereading

/**
 * Convert to text's reader: a picture's bytes in — a stored picture's, or an image file's as they are
 * on disk for Import ▸ Text from image — and what it says out. The desktop reads on its recognition
 * engine; a platform without one passes none, and neither command is offered.
 */
interface PictureReader {
    /**
     * Reads the picture in [bytes]. [onProgress] may be called from any thread. Throws
     * [PictureUnreadableException] when the bytes are not a picture it can decode.
     */
    suspend fun read(bytes: ByteArray, onProgress: (PictureReadingProgress) -> Unit = {}): PictureDocument
}

/** The stored file is not a picture the reader can decode. */
class PictureUnreadableException : Exception("picture could not be decoded")
