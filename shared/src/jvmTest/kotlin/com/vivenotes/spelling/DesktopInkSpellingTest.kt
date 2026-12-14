package com.vivenotes.spelling

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import com.vivenotes.ai.FormulaRecognitionResult
import com.vivenotes.ai.ImageTextResult
import com.vivenotes.ai.InkRecognitionEngine
import com.vivenotes.ai.TextRecognitionResult
import com.vivenotes.ai.inkPageLayout
import com.vivenotes.byteink.kit.AuthoredViveStroke
import com.vivenotes.byteink.kit.ViveInkTool
import com.vivenotes.data.NotesLibrary
import com.vivenotes.data.NotesRepository
import com.vivenotes.data.db.InkTextEntity
import com.vivenotes.data.db.InkTextStatus
import com.vivenotes.diagnostics.DebugLog
import com.vivenotes.ink.InkPageReader
import com.vivenotes.ink.desktopEdit
import com.vivenotes.ink.toEntity
import com.vivenotes.ink.withDesktopEdit
import com.vivenotes.model.PageDoc
import com.vivenotes.model.ink.InkPage
import com.vivenotes.model.search.ContentKind
import com.vivenotes.model.search.searchContent
import com.vivenotes.search.DesktopContentSearch
import com.vivenotes.search.SearchInkIndex
import com.vivenotes.search.SearchOperation
import com.vivenotes.search.SearchProcessPool
import com.vivenotes.search.SearchRequest
import com.vivenotes.search.WorkerReply
import com.vivenotes.workspace.WorkspaceState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.Image
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The open page's spelling marks, as Android's NotesViewModelTest checks them: marks wait out new
 * writing without blinking, follow only the open page and start from Search's reading. Unlike
 * Android, a reading of the page's stored ink is kept, for Search and the next launch.
 */
class DesktopInkSpellingTest {
    @get:Rule val temporary = TemporaryFolder()
    @OptIn(InternalComposeUiApi::class)
    @BeforeTest fun graphics() = registerSkikoComposeImplementation()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @AfterTest fun stop() = scope.cancel()

    private fun reading(text: String) = TextRecognitionResult(text, .99f,
        (0..text.length).map { it.toFloat() / text.length.coerceAtLeast(1) }, List(text.length) { .99f })

    private class Engine(private val read: suspend (Int) -> TextRecognitionResult) : InkRecognitionEngine {
        val calls = AtomicInteger()
        override suspend fun recognizeText(image: Image) = read(calls.incrementAndGet())
        override suspend fun recognizeFormula(image: Image) = FormulaRecognitionResult("")
        override suspend fun recognizeImageText(image: Image) = ImageTextResult.Empty
    }

    private var seq = 0
    private fun authored(id: String, page: String, from: Pair<Float, Float>, to: Pair<Float, Float>): AuthoredViveStroke {
        val tool = ViveInkTool(sizeDp = 2f)
        val inputs = MutableStrokeInputBatch().apply {
            add(InputToolType.STYLUS, from.first, from.second, 0L)
            add(InputToolType.STYLUS, to.first, to.second, 16L)
        }
        seq++
        return tool.complete(Stroke(tool.brush, inputs), id, page, seq, seq.toLong())
    }

    private fun page(id: String, vararg strokes: AuthoredViveStroke): InkPage =
        InkPageReader.read(id, strokes.map { it.row.toEntity() }, emptyList(), emptyList())

    private fun workspace(inks: Map<String, InkPage>): WorkspaceState {
        var state = WorkspaceState.demo()
        for ((id, ink) in inks) state = state.updatePage(id) { it.copy(ink = ink, document = PageDoc(outlines = emptyList())) }
        return state
    }

    private fun WorkspaceState.drawing(pageId: String, stroke: AuthoredViveStroke) =
        updatePage(pageId) { it.copy(ink = it.ink!!.withDesktopEdit(stroke.desktopEdit())) }

    private fun checker(
        state: MutableStateFlow<WorkspaceState?>,
        engine: InkRecognitionEngine,
        stored: suspend (String) -> DesktopInkSpelling.StoredReading? = { null },
        keep: suspend (InkTextEntity, InkPage) -> Boolean = { _, _ -> false },
        settle: Duration = 150.milliseconds,
    ) = DesktopInkSpelling(
        HandwritingSpelling(File(temporary.root, "spelling.properties"), File(temporary.root, "personal.dawg"), defaultEnabled = true),
        state, { engine }, stored, scope, Dispatchers.Default, settle, DebugLog(), keep)

    /** A checker sharing [repo]'s page readings, as the app's does. */
    private fun checkerOver(repo: NotesRepository, state: MutableStateFlow<WorkspaceState?>, engine: InkRecognitionEngine,
        settle: Duration = 150.milliseconds) = checker(state, engine,
        { repo.lastInkReading(it)?.let(DesktopInkSpelling.StoredReading::of) }, { row, ink -> repo.saveInkReading(row, ink) }, settle)

    /** The demo workspace open on [pageId], a page of a library, showing [ink]. */
    private fun opened(pageId: String, ink: InkPage): WorkspaceState {
        val demo = WorkspaceState.demo()
        return demo.updatePage(demo.selectedPageId) { it.copy(id = pageId, ink = ink, document = PageDoc(outlines = emptyList())) }
            .copy(selectedPageId = pageId)
    }

    private suspend fun <T> eventually(condition: suspend () -> T?): T = withTimeout(15_000) {
        while (true) { condition()?.let { return@withTimeout it }; delay(10) }
        @Suppress("UNREACHABLE_CODE") error("unreachable")
    }

    @Test fun unrelatedWritingNeverBlinksTheUnderlineAndWritingInTheWordHidesIt() = runBlocking {
        val pageId = WorkspaceState.demo().selectedPageId
        // Three strokes make a line that a late cross rejoins, as written words do.
        val letters = listOf(10f, 20f, 30f).mapIndexed { index, x ->
            authored("letter-$index", pageId, x to 20f, x + 10f to 35f)
        }
        val state = MutableStateFlow<WorkspaceState?>(workspace(mapOf(pageId to page(pageId, *letters.toTypedArray()))))
        val engine = Engine { call -> if (call == 1) reading("spelingg") else reading("") }
        val spelling = checker(state, engine)
        val seen = Collections.synchronizedList(mutableListOf<List<SpellingIssue>>())
        scope.launch { spelling.issues.collect { seen += it } }
        val issue = eventually { spelling.issues.value.singleOrNull() }
        assertEquals("spelingg", issue.word.text)
        assertEquals(letters.map { it.row.id }, issue.word.strokeIds)
        val from = seen.indexOfFirst { it.isNotEmpty() }

        state.update { it!!.drawing(pageId, authored("distant", pageId, 300f to 300f, 330f to 315f)) }
        eventually { engine.calls.get().takeIf { it == 2 } }
        delay(300)
        assertEquals(listOf(issue), spelling.issues.value)
        val since = synchronized(seen) { seen.drop(from) }
        assertTrue(since.all { issue in it }, "a distant stroke made the underline blink: $since")

        state.update { it!!.drawing(pageId, authored("cross", pageId, 25f to 21f, 26f to 32f)) }
        eventually { spelling.issues.value.takeIf { it.isEmpty() } }
        // The changed word is read again, and only it.
        eventually { engine.calls.get().takeIf { it == 3 } }
        delay(300)
        assertTrue(spelling.issues.value.isEmpty())
        assertEquals(3, engine.calls.get())
    }

    @Test fun marksFollowOnlyTheOpenPageAndLeavingAPageCancelsItsReading() = runBlocking {
        val base = WorkspaceState.demo()
        val (first, second) = base.selectedSection!!.pages.take(2).map { it.id }
        val state = MutableStateFlow<WorkspaceState?>(workspace(mapOf(
            first to page(first, authored("a-word", first, 10f to 20f, 40f to 35f)),
            second to page(second, authored("b-word", second, 10f to 20f, 40f to 35f)),
        )).selectPage(first))
        var suspendNext = false
        var cancelled = false
        val engine = Engine {
            if (suspendNext) {
                suspendNext = false
                try { awaitCancellation() } finally { cancelled = true }
            }
            reading("spelingg")
        }
        val spelling = checker(state, engine)
        scope.launch { spelling.issues.collect {} }
        for ((index, page) in listOf(first, second).withIndex()) {
            state.update { it!!.selectPage(page) }
            eventually { spelling.issues.value.singleOrNull()?.takeIf { it.pageId == page } }
            assertEquals(index + 1, engine.calls.get())
        }
        // Back on a page read a moment ago, its words are not read again.
        state.update { it!!.selectPage(first) }
        eventually { spelling.issues.value.singleOrNull()?.takeIf { it.pageId == first } }
        assertEquals(2, engine.calls.get())

        // Leave the first page while its new ink is in the recognizer.
        suspendNext = true
        state.update { it!!.drawing(first, authored("a-more", first, 10f to 300f, 40f to 315f)).selectPage(first) }
        eventually { engine.calls.get().takeIf { it == 3 } }
        state.update { it!!.selectPage(second) }
        eventually { cancelled.takeIf { it } }
        eventually { spelling.issues.value.singleOrNull()?.takeIf { it.pageId == second } }
        assertEquals(3, engine.calls.get())
    }

    @Test fun switchingCheckingOffDropsTheMarksAndOnReadsAgain() = runBlocking {
        val pageId = WorkspaceState.demo().selectedPageId
        val state = MutableStateFlow<WorkspaceState?>(workspace(mapOf(pageId to page(pageId,
            authored("word", pageId, 10f to 20f, 40f to 35f)))))
        val engine = Engine { reading("spelingg") }
        val spelling = checker(state, engine)
        scope.launch { spelling.issues.collect {} }
        scope.launch { spelling.personalWords.collect {} }
        eventually { spelling.issues.value.singleOrNull() }
        spelling.setEnabled(false)
        eventually { spelling.issues.value.takeIf { it.isEmpty() } }
        spelling.setEnabled(true)
        eventually { spelling.issues.value.singleOrNull() }
        // Ignoring the word takes its mark away; it was read only once.
        spelling.dismiss(spelling.issues.value.single(), all = false)
        eventually { spelling.issues.value.takeIf { it.isEmpty() } }
        assertEquals(1, engine.calls.get())
        // Adding a word to the dictionary lists it.
        spelling.addPersonalWords(listOf("Zettel"))
        assertEquals(listOf("zettel"), eventually { spelling.personalWords.value?.takeIf { it.isNotEmpty() } })
    }

    @Test fun anEngineThatCannotStartLeavesThePageUnmarkedAndTheDictionaryUsable() = runBlocking {
        val pageId = WorkspaceState.demo().selectedPageId
        val state = MutableStateFlow<WorkspaceState?>(workspace(mapOf(pageId to page(pageId,
            authored("word", pageId, 10f to 20f, 40f to 35f)))))
        val attempts = AtomicInteger()
        val spelling = DesktopInkSpelling(
            HandwritingSpelling(File(temporary.root, "spelling.properties"), File(temporary.root, "personal.dawg"), defaultEnabled = true),
            state, { attempts.incrementAndGet(); error("The models are missing") }, { null }, scope, Dispatchers.Default,
            150.milliseconds, DebugLog())
        val seen = Collections.synchronizedList(mutableListOf<List<SpellingIssue>>())
        val collecting = scope.launch { spelling.issues.collect { seen += it } }
        eventually { attempts.get().takeIf { it == 1 } }
        state.update { it!!.drawing(pageId, authored("more", pageId, 10f to 300f, 40f to 315f)) }
        eventually { attempts.get().takeIf { it == 2 } }
        assertTrue(collecting.isActive)
        assertTrue(seen.all { it.isEmpty() })
        scope.launch { spelling.personalWords.collect {} }
        spelling.addPersonalWords(listOf("zettel"))
        assertEquals(listOf("zettel"), eventually { spelling.personalWords.value?.takeIf { it.isNotEmpty() } })
    }

    @Test fun theFirstReadingStartsFromSearchsAndNothingIsStored() = runBlocking {
        NotesLibrary.open(temporary.newFolder()).use { library ->
            val repo = library.repository
            val notebook = repo.createNotebook("Notebook")
            val stored = repo.createPage(repo.createSection(notebook, "Section"), "Page")
            repo.addStroke(authored("word", stored, 10f to 20f, 40f to 35f).row.toEntity())
            val ocr = AtomicInteger()
            SearchInkIndex(repo, scope, 2) { request ->
                assertEquals(SearchOperation.Ocr, request.operation)
                ocr.incrementAndGet()
                val text = "spelingg"
                WorkerReply(text = text, confidence = .99f, edges = (0..text.length).map { it.toFloat() / text.length },
                    scores = List(text.length) { .99f })
            }.reading(stored, inkPageLayout(emptyList())).await()
            assertEquals(1, ocr.get())
            val row = repo.lastInkReading(stored)!!

            // The open page is that stored page, loaded as the workspace loads it.
            val state = MutableStateFlow<WorkspaceState?>(opened(stored, repo.loadInk(stored)))
            val engine = Engine { reading("") }
            val spelling = checkerOver(repo, state, engine)
            scope.launch { spelling.issues.collect {} }
            assertEquals("spelingg", eventually { spelling.issues.value.singleOrNull() }.word.text)
            assertEquals(0, engine.calls.get())

            // New ink on the page is all that is read; the stored reading is left as it was.
            state.update { it!!.drawing(stored, authored("more", stored, 10f to 300f, 40f to 315f)) }
            eventually { engine.calls.get().takeIf { it == 1 } }
            delay(300)
            assertEquals(1, engine.calls.get())
            assertEquals("spelingg", spelling.issues.value.single().word.text)
            assertEquals(row, repo.lastInkReading(stored))
        }
    }

    @Test fun aReadingOfTheStoredInkIsKeptSoTheNextLaunchReadsNothingAndSearchFindsIt() = runBlocking<Unit> {
        NotesLibrary.open(temporary.newFolder()).use { library ->
            val repo = library.repository
            val notebook = repo.createNotebook("Notebook")
            val section = repo.createSection(notebook, "Section")
            val pageId = repo.createPage(section, "Page")
            repo.saveDoc(pageId, PageDoc(outlines = emptyList()))
            repo.addStroke(authored("word", pageId, 10f to 20f, 40f to 35f).row.toEntity())
            val state = MutableStateFlow<WorkspaceState?>(opened(pageId, repo.loadInk(pageId)))
            val engine = Engine { reading("spelingg") }
            val first = scope.launch { checkerOver(repo, state, engine).issues.collect {} }
            val row = eventually { repo.lastInkReading(pageId) }
            assertEquals(SearchInkIndex.ENGINE, row.engine)
            assertEquals(InkTextStatus.Read, row.status)
            assertEquals(1, engine.calls.get())
            first.cancel()

            // The next launch, on the ink loaded again, and with a wait it would show.
            state.value = opened(pageId, repo.loadInk(pageId))
            val unread = Engine { error("Nothing is read again") }
            val relaunched = checkerOver(repo, state, unread, settle = 1.minutes)
            scope.launch { relaunched.issues.collect {} }
            assertEquals("spelingg", eventually { relaunched.issues.value.singleOrNull() }.word.text)
            assertEquals(0, unread.calls.get())
            assertEquals(row, repo.lastInkReading(pageId), "a current reading is not written again")

            // Search finds the word in the kept reading, and reads no handwriting itself.
            val ocr = AtomicInteger()
            DesktopContentSearch(repo, library.attachments, SearchProcessPool(2)) { command ->
                when (command.operation) {
                    SearchOperation.Match -> WorkerReply(hits = searchContent(command.units, command.query))
                    SearchOperation.Ocr -> { ocr.incrementAndGet(); WorkerReply(failed = true) }
                    SearchOperation.Project -> error("The page is live in this fixture")
                }
            }.use { search ->
                val result = withTimeout(15_000) {
                    search.search(SearchRequest(notebook, "spelingg", pageId, section, "Page", PageDoc(outlines = emptyList())))
                        .first { !it.searching }
                }
                assertEquals(ContentKind.Ink, result.pages.single().hits.single().unit.kind)
                assertEquals(0, ocr.get())
            }
        }
    }

    @Test fun inkStoredWhileThePageIsReadLeavesTheReadingUnkept() = runBlocking<Unit> {
        NotesLibrary.open(temporary.newFolder()).use { library ->
            val repo = library.repository
            val pageId = repo.createPage(repo.createSection(repo.createNotebook("Notebook"), "Section"), "Page")
            repo.addStroke(authored("word", pageId, 10f to 20f, 40f to 35f).row.toEntity())
            val state = MutableStateFlow<WorkspaceState?>(opened(pageId, repo.loadInk(pageId)))
            val release = CompletableDeferred<Unit>()
            val engine = Engine { release.await(); reading("spelingg") }
            val spelling = checkerOver(repo, state, engine)
            scope.launch { spelling.issues.collect {} }
            eventually { engine.calls.get().takeIf { it == 1 } }
            // Another device's stroke lands in storage while the page is in the recognizer.
            repo.addStroke(authored("synced", pageId, 10f to 300f, 40f to 315f).row.toEntity())
            release.complete(Unit)
            assertEquals("spelingg", eventually { spelling.issues.value.singleOrNull() }.word.text)
            delay(300)
            assertNull(repo.lastInkReading(pageId))
        }
    }

    @Test fun leavingAPageNeverReadBeforeItsWaitReadsNothingOnIt() = runBlocking {
        val base = WorkspaceState.demo()
        val (first, second) = base.selectedSection!!.pages.take(2).map { it.id }
        val state = MutableStateFlow<WorkspaceState?>(workspace(mapOf(
            first to page(first, authored("a-word", first, 10f to 20f, 40f to 35f)),
            second to page(second, authored("b-word", second, 10f to 20f, 40f to 35f)),
        )).selectPage(first))
        val engine = Engine { reading("spelingg") }
        val spelling = checker(state, engine, settle = 1.seconds)
        scope.launch { spelling.issues.collect {} }
        delay(200)
        state.update { it!!.selectPage(second) }
        eventually { spelling.issues.value.singleOrNull()?.takeIf { it.pageId == second } }
        assertEquals(1, engine.calls.get())
    }
}
