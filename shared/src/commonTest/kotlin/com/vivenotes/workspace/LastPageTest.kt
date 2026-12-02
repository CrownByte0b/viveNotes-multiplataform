package com.vivenotes.workspace

import com.vivenotes.data.InkEdit
import com.vivenotes.data.PendingInkEdit
import com.vivenotes.model.Block
import com.vivenotes.model.Outline
import com.vivenotes.model.PageDoc
import com.vivenotes.richtext.TextSelection
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Launching on the page the last run settled on, and what counts as settling: staying on a page or
 * editing it. Clicking through pages must report nothing, so nothing is written for it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LastPageTest {

    private val store = FakeNotesStore()
    private val sections = store.notebook(
        "Calculus",
        "Chapter 1" to listOf("Limits" to typed("limits"), "Series" to typed("series")),
        "Chapter 2" to listOf("Integrals" to typed("integrals")),
    )
    private val limits = store.pageIdsIn(sections[0])[0]
    private val series = store.pageIdsIn(sections[0])[1]
    private val integrals = store.pageIdsIn(sections[1])[0]
    private val reported = mutableListOf<LastPage>()

    @Test
    fun launchOpensTheRememberedPageInsteadOfTheFirst() = runTest {
        val session = started(LastPage(sections[0], series))

        val state = session.state.value!!
        assertEquals(sections[0], state.selectedSectionId)
        assertEquals(series, state.selectedPageId)
        assertEquals("series", state.selectedPage!!.body)
    }

    @Test
    fun launchOpensARememberedPageInAnotherSectionAndNotebook() = runTest {
        store.notebook("Physics", "Waves" to listOf("Sound" to typed("sound"), "Light" to typed("light")))
        val waves = store.observeTree().first().first { it.notebook.name == "Physics" }.sections.single()
        val light = store.pageIdsIn(waves.id)[1]

        val session = started(LastPage(waves.id, light))

        val state = session.state.value!!
        assertEquals(waves.notebookId, state.selectedNotebookId)
        assertEquals(light, state.selectedPageId)
        assertEquals("light", state.selectedPage!!.body)
    }

    /** Deleted since, here or on another device: its section is still where the user was. */
    @Test
    fun aRememberedPageNoLongerThereOpensItsSectionsFirstPage() = runTest {
        val session = started(LastPage(sections[1], "deleted-page"))

        assertEquals(sections[1], session.state.value!!.selectedSectionId)
        assertEquals(integrals, session.state.value!!.selectedPageId)
    }

    /** Its section deleted or its notebook closed: where a launch with nothing remembered lands. */
    @Test
    fun aRememberedSectionNoLongerThereOpensTheFirstPage() = runTest {
        val session = started(LastPage("closed-section", "closed-page"))

        assertEquals(sections[0], session.state.value!!.selectedSectionId)
        assertEquals(limits, session.state.value!!.selectedPageId)
    }

    @Test
    fun clickingThroughPagesReportsNothing() = runTest {
        val session = started()
        val glance = WorkspaceSession.LAST_PAGE_DELAY_MILLIS / 3

        listOf(series, integrals, limits, series).forEach { page ->
            open(session, page)
            advanceTimeBy(glance)
            runCurrent()
        }
        open(session, integrals)

        assertTrue(reported.isEmpty(), "pages glanced at were reported: $reported")
    }

    @Test
    fun aPageKeptOpenIsReportedOnce() = runTest {
        val session = started()
        open(session, series)
        advanceTimeBy(WorkspaceSession.LAST_PAGE_DELAY_MILLIS - 1)
        runCurrent()
        assertTrue(reported.isEmpty(), "reported before the page was kept open long enough")

        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf(LastPage(sections[0], series)), reported)

        advanceTimeBy(WorkspaceSession.LAST_PAGE_DELAY_MILLIS * 4)
        session.type("more")
        runCurrent()
        assertEquals(1, reported.size, "a page already reported was reported again")
    }

    /** Reading the page from storage is not working on it; only the user's change is. */
    @Test
    fun anEditReportsThePageAtOnceButOpeningItDoesNot() = runTest {
        val session = started()
        open(session, integrals)
        assertEquals("integrals", session.state.value!!.selectedPage!!.body)
        assertTrue(reported.isEmpty(), "loading the page counted as an edit")

        session.type("x")
        assertEquals(listOf(LastPage(sections[1], integrals)), reported)

        advanceTimeBy(WorkspaceSession.LAST_PAGE_DELAY_MILLIS * 2)
        runCurrent()
        assertEquals(1, reported.size)
    }

    @Test
    fun renamingOrDrawingOnAPageReportsIt() = runTest {
        val session = started()
        open(session, series)
        session.rename(NavigationItem.Page(series), "Power series")
        assertEquals(listOf(LastPage(sections[0], series)), reported)

        open(session, integrals)
        session.update { it.copy(pendingInkEdits = listOf(PendingInkEdit("stroke", integrals, InkEdit.EraseStrokes(setOf("old"))))) }
        assertEquals(LastPage(sections[1], integrals), reported.last())
    }

    /** The launch page is already the remembered one: staying on it rewrites nothing. */
    @Test
    fun stayingOnTheReopenedPageReportsNothing() = runTest {
        val session = started(LastPage(sections[0], series))
        advanceTimeBy(WorkspaceSession.LAST_PAGE_DELAY_MILLIS * 2)
        session.type("edited")
        runCurrent()

        assertEquals(series, session.state.value!!.selectedPageId)
        assertTrue(reported.isEmpty(), "the page the launch reopened was reported again: $reported")
    }

    /** Leaving a page settled on and coming back before the delay leaves nothing to write. */
    @Test
    fun returningToTheLastReportedPageReportsNothingNew() = runTest {
        val session = started()
        open(session, series)
        advanceTimeBy(WorkspaceSession.LAST_PAGE_DELAY_MILLIS + 1)
        runCurrent()
        open(session, limits)
        open(session, series)
        advanceTimeBy(WorkspaceSession.LAST_PAGE_DELAY_MILLIS * 2)
        runCurrent()

        assertEquals(listOf(LastPage(sections[0], series)), reported)
    }

    private fun TestScope.started(lastPage: LastPage? = null): WorkspaceSession =
        WorkspaceSession(store, backgroundScope, createdLabel = { "created $it" },
            lastPage = lastPage, onLastPage = { reported += it }).also {
            it.start()
            runCurrent()
        }

    /**
     * Opens [page] as the panes do: its section first when another is open — which shows that
     * section's first page until its list arrives — then the page.
     */
    private fun TestScope.open(session: WorkspaceSession, page: String) {
        val section = sections.first { page in store.pageIdsIn(it) }
        if (session.state.value!!.selectedSectionId != section) {
            session.update { it.selectSection(section) }
            runCurrent()
        }
        session.update { it.selectPage(page) }
        runCurrent()
        assertEquals(page, session.state.value!!.selectedPageId)
    }

    private fun WorkspaceSession.type(text: String) = update {
        it.focusBody().editSelectedText(text, TextSelection(text.length))
    }

    private fun typed(text: String) =
        PageDoc(outlines = listOf(Outline.Text(id = "text", blocks = listOf(Block.of(text)))))
}
