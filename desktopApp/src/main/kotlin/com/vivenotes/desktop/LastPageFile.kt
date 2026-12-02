package com.vivenotes.desktop

import com.vivenotes.workspace.LastPage
import java.io.File
import java.util.Properties

/**
 * The page this device opens on at launch. Kept beside the other device preferences rather than
 * in the database, so it never syncs and a page change never touches SQLite. The session writes
 * it only for a page it settled on, not for every page clicked past.
 */
internal class LastPageFile(private val file: File) {
    /** Null when nothing was remembered yet or the file cannot be read; the first page opens. */
    fun load(): LastPage? {
        val properties = file.readProperties() ?: return null
        val section = properties.getProperty("sectionId")?.takeIf { it.isNotBlank() } ?: return null
        val page = properties.getProperty("pageId")?.takeIf { it.isNotBlank() } ?: return null
        return LastPage(section, page)
    }

    fun save(page: LastPage) {
        file.writePropertiesAtomically(Properties().apply {
            setProperty("sectionId", page.sectionId)
            setProperty("pageId", page.pageId)
        }, "ViveNotes last opened page")
    }
}
