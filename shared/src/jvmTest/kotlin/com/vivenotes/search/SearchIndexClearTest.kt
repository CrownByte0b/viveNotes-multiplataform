package com.vivenotes.search

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import com.vivenotes.ai.InkTextRegionsCodec
import com.vivenotes.ai.imageOf
import com.vivenotes.data.NotesLibrary
import com.vivenotes.data.NotesRepository
import com.vivenotes.ink.selectionLine
import com.vivenotes.model.Outline
import com.vivenotes.model.PageDoc
import com.vivenotes.model.search.ContentKind
import com.vivenotes.model.search.searchContent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Settings → Models → Search → Clear: the stored handwriting and picture readings are thrown away,
 * each kind on its own, and the next search reads them again. A reading still in flight when its
 * kind is cleared must not come back afterwards.
 */
class SearchIndexClearTest {
    @get:Rule val temporary = TemporaryFolder()
    @OptIn(InternalComposeUiApi::class)
    @BeforeTest fun graphics() = registerSkikoComposeImplementation()

    private class Fixture(val repo: NotesRepository, val notebook: String, val section: String,
        val page: String, val attachment: String, val document: PageDoc) {
        fun request(query: String) = SearchRequest(notebook, query, page, section, "Page", document)
    }

    /** One page holding a handwritten line and a picture. */
    private suspend fun NotesLibrary.fixture(): Fixture {
        val notebook = repository.createNotebook("Notebook")
        val section = repository.createSection(notebook, "Section")
        val page = repository.createPage(section, "Page")
        repository.addStroke(selectionLine(pageId = page))
        val attachment = imageOf(48, 48) { _, _ -> 0xffffffff.toInt() }.use { image ->
            attachments.import(image.encodeToData()!!.use { it.bytes })!!.attachmentId
        }
        val document = PageDoc(outlines = listOf(Outline.Image(id = "picture", attachmentId = attachment, height = 48f)))
        repository.saveDoc(page, document)
        return Fixture(repository, notebook, section, page, attachment, document)
    }

    private suspend fun DesktopContentSearch.finished(request: SearchRequest) = withTimeout(15_000) {
        search(request).first { !it.searching }.also { assertNull(it.error) }
    }

    private suspend fun DesktopContentSearch.counts(expected: SearchIndexCounts) = withTimeout(5_000) {
        indexCounts().first { it == expected }
    }

    private fun match(command: WorkerRequest) = WorkerReply(hits = searchContent(command.units, command.query))

    @Test
    fun eachKindClearsOnItsOwnAndTheNextSearchReadsItAgain() = runBlocking {
        NotesLibrary.open(temporary.newFolder()).use { library ->
            val f = library.fixture()
            val inkReads = AtomicInteger()
            val pictureReads = AtomicInteger()
            DesktopContentSearch(f.repo, library.attachments, SearchProcessPool(2)) { command ->
                when (command.operation) {
                    SearchOperation.Match -> match(command)
                    SearchOperation.Project -> error("Use a live document in this fixture")
                    SearchOperation.Ocr -> if (command.textLine) {
                        inkReads.incrementAndGet(); WorkerReply(text = "handwritten needle", confidence = .95f)
                    } else {
                        pictureReads.incrementAndGet(); WorkerReply(text = "printed needle", confidence = 1f)
                    }
                }
            }.use { search ->
                search.counts(SearchIndexCounts(0, 0))
                assertEquals(2, search.finished(f.request("needle")).hitCount)
                search.counts(SearchIndexCounts(handwritingPages = 1, pictures = 1))
                val (ink, pictures) = inkReads.get() to pictureReads.get()

                search.clearHandwriting()
                assertTrue(f.repo.inkTextFor(listOf(f.page)).isEmpty())
                assertEquals(setOf(f.attachment), f.repo.imageTextFor(setOf(f.attachment)).keys)
                search.counts(SearchIndexCounts(handwritingPages = 0, pictures = 1))

                val again = search.finished(f.request("needle"))
                assertEquals(setOf(ContentKind.Ink, ContentKind.Image), again.pages.single().hits.map { it.unit.kind }.toSet())
                assertTrue(inkReads.get() > ink, "the ink is read again")
                assertEquals(pictures, pictureReads.get(), "the picture's reading was kept")
                search.counts(SearchIndexCounts(handwritingPages = 1, pictures = 1))

                search.clearPictureText()
                assertTrue(f.repo.imageTextFor(setOf(f.attachment)).isEmpty())
                assertEquals(setOf(f.page), f.repo.inkTextFor(listOf(f.page)).keys)
                search.counts(SearchIndexCounts(handwritingPages = 1, pictures = 0))
                val inkAfter = inkReads.get()

                assertEquals(2, search.finished(f.request("needle")).hitCount)
                assertEquals(pictures + 1, pictureReads.get(), "the picture is read again")
                assertEquals(inkAfter, inkReads.get(), "the handwriting's reading was kept")

                // Only readings go: the ink and the picture are where they were.
                assertEquals(1, f.repo.loadInk(f.page).strokes.size)
                assertTrue(library.attachments.fileFor(f.attachment)!!.isFile)
            }
        }
    }

    @Test
    fun aPictureReadingInFlightDuringAClearIsDroppedAndTheOpenSearchReadsAgain() = runBlocking {
        NotesLibrary.open(temporary.newFolder()).use { library ->
            val f = library.fixture()
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val returned = CompletableDeferred<Unit>()
            val pictureReads = AtomicInteger()
            DesktopContentSearch(f.repo, library.attachments, SearchProcessPool(2)) { command ->
                when (command.operation) {
                    SearchOperation.Match -> match(command)
                    SearchOperation.Project -> error("Use a live document in this fixture")
                    SearchOperation.Ocr -> when {
                        command.textLine -> WorkerReply(text = "ink", confidence = .95f)
                        pictureReads.incrementAndGet() == 1 -> {
                            entered.complete(Unit); release.await()
                            WorkerReply(text = "stale", confidence = 1f).also { returned.complete(Unit) }
                        }
                        else -> WorkerReply(text = "fresh", confidence = 1f)
                    }
                }
            }.use { search ->
                val open = async {
                    withTimeout(15_000) { search.search(f.request("fresh")).first { !it.searching && it.hitCount > 0 } }
                }
                withTimeout(5_000) { entered.await() }
                search.clearPictureText()
                // The open search started over and read the picture again, beside the old flight.
                assertEquals(ContentKind.Image, open.await().pages.single().hits.single().unit.kind)
                assertEquals("fresh", f.repo.imageTextFor(setOf(f.attachment)).getValue(f.attachment).text)

                release.complete(Unit)
                withTimeout(5_000) { returned.await() }
                assertNull(withTimeoutOrNull(1_000) {
                    f.repo.observeImageTextChanges().first {
                        f.repo.imageTextFor(setOf(f.attachment))[f.attachment]?.text != "fresh"
                    }
                }, "the reading begun before the clear must not be stored")
                assertEquals(2, pictureReads.get())
            }
        }
    }

    @Test
    fun aHandwritingReadingInFlightDuringAClearIsDroppedAndTheOpenSearchReadsAgain() = runBlocking {
        NotesLibrary.open(temporary.newFolder()).use { library ->
            val f = library.fixture()
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val returned = CompletableDeferred<Unit>()
            val inkReads = AtomicInteger()
            DesktopContentSearch(f.repo, library.attachments, SearchProcessPool(2)) { command ->
                when (command.operation) {
                    SearchOperation.Match -> match(command)
                    SearchOperation.Project -> error("Use a live document in this fixture")
                    SearchOperation.Ocr -> when {
                        !command.textLine -> WorkerReply(text = "picture", confidence = 1f)
                        inkReads.incrementAndGet() == 1 -> {
                            entered.complete(Unit); release.await()
                            WorkerReply(text = "stale", confidence = .95f).also { returned.complete(Unit) }
                        }
                        else -> WorkerReply(text = "fresh", confidence = .95f)
                    }
                }
            }.use { search ->
                val open = async {
                    withTimeout(15_000) { search.search(f.request("fresh")).first { !it.searching && it.hitCount > 0 } }
                }
                withTimeout(5_000) { entered.await() }
                search.clearHandwriting()
                assertEquals(ContentKind.Ink, open.await().pages.single().hits.single().unit.kind)
                suspend fun stored() = f.repo.inkTextFor(listOf(f.page))[f.page]
                    ?.let { row -> InkTextRegionsCodec.decode(row.regionsJson).map { it.text } }
                assertEquals(listOf("fresh"), stored())

                release.complete(Unit)
                withTimeout(5_000) { returned.await() }
                assertNull(withTimeoutOrNull(1_000) {
                    f.repo.observeInkTextChanges().first { stored() != listOf("fresh") }
                }, "the reading begun before the clear must not be stored")
            }
        }
    }
}
