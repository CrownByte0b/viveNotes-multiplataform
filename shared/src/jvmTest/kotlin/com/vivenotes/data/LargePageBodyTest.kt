// Android's app/src/androidTest/.../data/LargePageBodyTest.kt (7ece37c), verbatim from `textDoc` down
// but for one assertion (see `theBodyScansCanReturnABodyPastTheCursorWindow`). Only the harness
// differs: a file-backed desktop `NotesDatabase` for Room's in-memory Android builder.
//
// The desktop reads bodies whole, because its bundled SQLite has no 2 MB cursor window, so these are
// the compatibility promise rather than a test of the piecewise reads Android needs: a body of any
// size and any characters comes back exactly as it was saved, through every route that hands one out.
package com.vivenotes.data

import com.vivenotes.data.db.NotesDatabase
import com.vivenotes.data.db.PageContentEntity
import com.vivenotes.model.Block
import com.vivenotes.model.Outline
import com.vivenotes.model.PageDoc
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * A page body past Android's 2 MB cursor window.
 *
 * Saving one always worked, so a large paste looked fine until the next time the page was opened, when
 * the row could not be read back at all. These all fail with `SQLiteBlobTooBigException` on a query
 * that selects the body whole.
 */
class LargePageBodyTest {

    /** Android's `BODY_PIECE_CHARS`: the lengths either side of one piece are where a split goes wrong. */
    private val BODY_PIECE_CHARS = 400_000

    private lateinit var directory: File
    private lateinit var db: NotesDatabase
    private lateinit var repository: NotesRepository
    private lateinit var pageId: String

    @Before
    fun setUp() = runBlocking {
        directory = Files.createTempDirectory("large-page-body").toFile()
        db = NotesDatabase.create(File(directory, "notes.db"))
        repository = NotesRepository(db)
        val notebookId = repository.createNotebook("Notebook")
        val sectionId = repository.createSection(notebookId, "Section")
        pageId = repository.createPage(sectionId, "Large")
    }

    @After
    fun tearDown() {
        db.close()
        directory.deleteRecursively()
    }

    private fun textDoc(text: String) = PageDoc(
        outlines = listOf(Outline.Text(id = "text", blocks = listOf(Block.of(text)))),
    )

    private fun loadedText(load: PageLoad): String {
        assertTrue("$load".take(200), load is PageLoad.Loaded)
        return ((load as PageLoad.Loaded).doc.outlines.single() as Outline.Text).blocks.single().text
    }

    @Test
    fun aBodyPastTheCursorWindowCanBeOpenedAgainAfterSaving() = runBlocking {
        val text = "x".repeat(5_000_000)

        repository.saveDoc(pageId, textDoc(text))

        assertEquals(text, loadedText(repository.loadDoc(pageId)))
    }

    /** The flow an open editor follows, which fails the same way and on a different query. */
    @Test
    fun anOpenEditorCanFollowABodyPastTheCursorWindow() = runBlocking {
        val text = "y".repeat(3_000_000)

        repository.saveDoc(pageId, textDoc(text))

        assertEquals(text, loadedText(repository.observeDoc(pageId).first()))
    }

    /**
     * Characters that take several bytes, because the pieces are counted in characters and split
     * where SQLite says one ends. Half an emoji here would corrupt the text without any error.
     */
    @Test
    fun charactersOfEveryWidthSurviveBeingSplitIntoPieces() = runBlocking {
        val text = "aé€😀".repeat(600_000)

        repository.saveDoc(pageId, textDoc(text))

        assertEquals(text, loadedText(repository.loadDoc(pageId)))
    }

    @Test
    fun aBodyOfExactlyOnePieceAndOfOneCharacterMoreBothComeBackWhole() = runBlocking {
        val dao = db.pageContentDao()
        for (length in listOf(BODY_PIECE_CHARS, BODY_PIECE_CHARS + 1, BODY_PIECE_CHARS * 2)) {
            val body = "z".repeat(length)
            dao.upsert(PageContentEntity(pageId, body, 7L, "json/1"))

            assertEquals(length, dao.byId(pageId)!!.docJson.length)
            assertEquals(body, dao.byId(pageId)!!.docJson)
        }
    }

    @Test
    fun everythingElseOnTheRowComesBackWithIt() = runBlocking {
        val dao = db.pageContentDao()
        val row = PageContentEntity(pageId, "z".repeat(3_000_000), 42L, "json/1")

        dao.upsert(row)

        assertEquals(row, dao.byId(pageId))
        assertEquals(listOf(row), dao.byIds(listOf(pageId, "no-such-page")))
        assertEquals(3_000_000, dao.byteLength(pageId))
    }

    @Test
    fun aPageWithNoBodyIsStillSimplyAbsent() = runBlocking {
        val dao = db.pageContentDao()

        assertNull(dao.byId("no-such-page"))
        assertNull(dao.byteLength("no-such-page"))
        assertNull(dao.observeById("no-such-page").first())
        assertEquals(emptyList<PageContentEntity>(), dao.byIds(listOf("no-such-page")))
    }

    /** The scans that find bodies by what they mention, which a sweep and a move to the cloud run. */
    @Test
    fun theBodyScansCanReturnABodyPastTheCursorWindow() = runBlocking {
        val dao = db.pageContentDao()
        val padding = "z".repeat(3_000_000)
        val row = PageContentEntity(pageId, "attachmentId borderFollowsTheme $padding", 1L, "json/1")

        dao.upsert(row)

        assertEquals(listOf(row), dao.picturePlacingBodies())
        // Android also asks `borderCarryingBodies`, from its border-colour repair (eafe57d), which the
        // desktop never needed: no desktop database predates `borderFollowsTheme`.
    }

    @Test
    fun aSecondSaveOfALargeBodyStillCheckpointsTheFirst() = runBlocking {
        repository.saveDoc(pageId, textDoc("p".repeat(3_000_000)))
        repository.saveDoc(pageId, textDoc("q".repeat(3_000_000)))

        assertEquals("q".repeat(3_000_000), loadedText(repository.loadDoc(pageId)))
        assertTrue(repository.revisionHistory(pageId).isNotEmpty())
    }
}
