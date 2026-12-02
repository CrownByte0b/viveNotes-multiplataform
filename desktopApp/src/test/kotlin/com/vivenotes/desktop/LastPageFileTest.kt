package com.vivenotes.desktop

import com.vivenotes.workspace.LastPage
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LastPageFileTest {
    private val directory: File = Files.createTempDirectory("last-page").toFile()
    private val file = File(directory, "config/last-page.properties")

    @AfterTest
    fun tearDown() {
        directory.deleteRecursively()
    }

    @Test
    fun nothingIsRememberedUntilAPageIsSaved() {
        assertNull(LastPageFile(file).load())
    }

    @Test
    fun theSavedPageComesBackAndTheLatestReplacesIt() {
        LastPageFile(file).save(LastPage("section-1", "page-1"))
        assertEquals(LastPage("section-1", "page-1"), LastPageFile(file).load())

        LastPageFile(file).save(LastPage("section-2", "page-9"))
        assertEquals(LastPage("section-2", "page-9"), LastPageFile(file).load())
    }

    /** Half a record cannot name a page: the launch opens the first one rather than guessing. */
    @Test
    fun anIncompleteOrUnreadableFileRemembersNothing() {
        file.parentFile.mkdirs()
        file.writeText("sectionId=section-1\n")
        assertNull(LastPageFile(file).load())
        file.writeText("sectionId=section-1\npageId=  \n")
        assertNull(LastPageFile(file).load())
        file.delete()
        file.mkdirs()
        assertNull(LastPageFile(file).load())
    }
}
