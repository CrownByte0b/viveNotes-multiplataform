package com.vivenotes.data

import com.vivenotes.data.db.InkTextStatus
import com.vivenotes.search.SearchInkIndex
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.*

/** A reading of a page's ink is kept only while it is a reading of the ink storage holds. */
class StoredInkReadingTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun aReadingIsKeptOnlyForTheInkLastLoadedWhileStorageStillHoldsIt() = runBlocking {
        NotesLibrary.open(temporary.newFolder()).use { library ->
            val repo = library.repository
            val page = repo.createPage(repo.createSection(repo.createNotebook("Notebook"), "Section"), "Page")
            repo.addStroke(LoadedInkCacheTest.row("first", 1).copy(pageId = page))
            val loaded = repo.loadInk(page)
            val reading = SearchInkIndex.row(page, emptyList(), "layout", 1)

            assertFalse(repo.saveInkReading(reading, loaded.copy()), "equal ink, but not what storage handed out")
            assertNull(repo.lastInkReading(page))
            assertTrue(repo.saveInkReading(reading, loaded))
            assertEquals(InkTextStatus.Empty, repo.lastInkReading(page)!!.status)

            repo.addStroke(LoadedInkCacheTest.row("second", 2).copy(pageId = page))
            assertFalse(repo.saveInkReading(reading, loaded), "ink read before the page changed")
            assertEquals(InkTextStatus.Stale, repo.lastInkReading(page)!!.status)

            val reloaded = repo.loadInk(page)
            assertNotSame(loaded, reloaded)
            assertFalse(repo.saveInkReading(reading, loaded), "no longer the ink last handed out")
            assertTrue(repo.saveInkReading(reading, reloaded))
            assertEquals(InkTextStatus.Empty, repo.lastInkReading(page)!!.status)
        }
    }

    @Test fun aDeletedPageKeepsNoReading() = runBlocking {
        NotesLibrary.open(temporary.newFolder()).use { library ->
            val repo = library.repository
            val section = repo.createSection(repo.createNotebook("Notebook"), "Section")
            val page = repo.createPage(section, "Page")
            repo.createPage(section, "Another")
            repo.addStroke(LoadedInkCacheTest.row("first", 1).copy(pageId = page))
            val loaded = repo.loadInk(page)
            repo.deletePage(page)
            assertFalse(repo.saveInkReading(SearchInkIndex.row(page, emptyList(), "layout", 1), loaded))
            assertNull(repo.lastInkReading(page))
        }
    }
}
