package com.vivenotes.search

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import com.vivenotes.ai.InkCellBounds
import com.vivenotes.ai.InkPageLayout
import com.vivenotes.ai.InkTextRegionsCodec
import com.vivenotes.ai.inkPageLayout
import com.vivenotes.byteink.kit.ViveInkTool
import com.vivenotes.data.NotesLibrary
import com.vivenotes.data.NotesRepository
import com.vivenotes.data.db.InkStrokeEntity
import com.vivenotes.data.db.InkTextStatus
import com.vivenotes.ink.toEntity
import com.vivenotes.model.ink.InkSelectionBounds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

/**
 * Android's InkTextIndexerTest additions for the spelling branch: a page read again after an edit
 * reads only the ink that changed, from the stored reading alone, stale or not.
 */
class SearchInkIndexTest {
    @get:Rule val temporary = TemporaryFolder()
    @OptIn(InternalComposeUiApi::class)
    @BeforeTest fun graphics() = registerSkikoComposeImplementation()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @AfterTest fun stop() = scope.cancel()

    private fun reading(text: String) = WorkerReply(text = text, confidence = .99f,
        edges = (0..text.length).map { it.toFloat() / text.length.coerceAtLeast(1) }, scores = List(text.length) { .99f })

    private fun stroke(id: String, page: String, x: Float, y: Float, seq: Int): InkStrokeEntity {
        val tool = ViveInkTool(sizeDp = 2f)
        val inputs = MutableStrokeInputBatch().apply {
            add(InputToolType.STYLUS, x, y, 0L)
            add(InputToolType.STYLUS, x + 12f, y + 8f, 8L)
            add(InputToolType.STYLUS, x + 24f, y, 16L)
        }
        return tool.complete(Stroke(tool.brush, inputs), id, page, seq, seq + 1L).row.toEntity()
    }

    private class Ocr(private val read: (Int) -> WorkerReply) {
        val calls = AtomicInteger()
        suspend fun execute(request: WorkerRequest): WorkerReply {
            assertEquals(SearchOperation.Ocr, request.operation)
            return read(calls.incrementAndGet())
        }
    }

    private suspend fun NotesRepository.page(): String {
        val notebook = createNotebook("Notebook")
        return createPage(createSection(notebook, "Section"), "Page")
    }

    @Test fun anEditedPhraseReadsOnlyNewInkAndKeepsCorrectAndFlaggedWords() = runBlocking {
        NotesLibrary.open(temporary.newFolder()).use { library ->
            val repo = library.repository
            val page = repo.page()
            repo.addStroke(stroke("first", page, 10f, 20f, 0))
            repo.addStroke(stroke("pencil", page, 54f, 20f, 1))
            val layout = InkPageLayout("cell", listOf(InkCellBounds("cell", InkSelectionBounds(0f, 0f, 300f, 100f))))
            val first = Ocr { reading("recieve pencil") }
            SearchInkIndex(repo, scope, 2, first::execute).reading(page, layout).await()
            suspend fun region() = InkTextRegionsCodec.decode(repo.lastInkReading(page)!!.regionsJson).single()
            val original = region().words
            assertEquals(listOf("recieve", "pencil"), original.map { it.text })
            assertEquals(listOf(listOf("first"), listOf("pencil")), original.map { it.strokeIds })

            repo.addStroke(stroke("append", page, 100f, 20f, 2))
            // Out of search, yet kept for the lines that did not change.
            assertTrue(repo.inkTextFor(listOf(page)).isEmpty())
            assertEquals(InkTextStatus.Stale, repo.lastInkReading(page)!!.status)
            // A fresh index must reuse the two stored word readings with no process-local state.
            val ocr = Ocr { reading("today") }
            val reopened = SearchInkIndex(repo, scope, 2, ocr::execute)
            assertEquals(InkTextStatus.Read, reopened.reading(page, layout).await()!!.status)
            assertEquals(1, ocr.calls.get())
            assertEquals("recieve pencil today", region().text)
            assertEquals(original, region().words.take(2))

            // A pen stroke added inside the first word retires only that word's result.
            repo.addStroke(stroke("cross", page, 10f, 21f, 3))
            reopened.reading(page, layout).await()
            assertEquals(2, ocr.calls.get())
            assertEquals("today pencil today", region().text)
            assertEquals(original.last(), region().words[1])
            reopened.clear()
            assertNull(repo.lastInkReading(page))
        }
    }

    @Test fun writingBelowAnUnreadableMarkReusesItsEmptyReading() = runBlocking {
        NotesLibrary.open(temporary.newFolder()).use { library ->
            val repo = library.repository
            val page = repo.page()
            repo.addStroke(stroke("mark", page, 10f, 20f, 0))
            val ocr = Ocr { call -> if (call == 1) reading("") else reading("fresh") }
            val index = SearchInkIndex(repo, scope, 2, ocr::execute)
            val layout = inkPageLayout(emptyList())
            assertEquals(InkTextStatus.Empty, index.reading(page, layout).await()!!.status)
            // An empty reading is still kept, with the fingerprint of the ink that read as nothing.
            assertNotNull(InkTextRegionsCodec.decode(repo.lastInkReading(page)!!.regionsJson).single().sourceHash)

            repo.addStroke(stroke("below", page, 10f, 220f, 1))
            val stored = index.reading(page, layout).await()!!
            assertEquals(2, ocr.calls.get())
            assertEquals(InkTextStatus.Read, stored.status)
            assertEquals(1, stored.regionCount)
            val fresh = InkTextRegionsCodec.decode(stored.regionsJson).single { it.hasReading }
            assertEquals("fresh", fresh.text)
            assertEquals(listOf("below"), fresh.strokeIds)
        }
    }

    @Test fun anErasedOrMovedStrokeIsReadAgain() = runBlocking {
        NotesLibrary.open(temporary.newFolder()).use { library ->
            val repo = library.repository
            val page = repo.page()
            repo.addStroke(stroke("word", page, 10f, 20f, 0))
            val ocr = Ocr { reading("word") }
            val index = SearchInkIndex(repo, scope, 2, ocr::execute)
            val layout = inkPageLayout(emptyList())
            index.reading(page, layout).await()
            assertEquals(1, ocr.calls.get())
            val ink = repo.loadInk(page)
            val move = ink.geometry!!.selectInRect(ink, 0f, 0f, 60f, 60f)!!.move(0f, 100f)!!
            repo.applyInkEdit(page, move.edits.single())
            index.reading(page, layout).await()
            assertEquals(2, ocr.calls.get())
        }
    }
}
