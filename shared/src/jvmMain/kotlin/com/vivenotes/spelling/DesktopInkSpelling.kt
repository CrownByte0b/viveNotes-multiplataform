package com.vivenotes.spelling

import com.vivenotes.ai.HandwritingRecognizer
import com.vivenotes.ai.InkPageLayout
import com.vivenotes.ai.InkRecognitionEngine
import com.vivenotes.ai.InkRecognitionSources
import com.vivenotes.ai.InkTextRegion
import com.vivenotes.ai.InkTextRegionsCodec
import com.vivenotes.ai.inkPageLayout
import com.vivenotes.byteink.kit.PageStroke
import com.vivenotes.diagnostics.DebugLog
import com.vivenotes.ink.DesktopInkPage
import com.vivenotes.ink.desktopGeometry
import com.vivenotes.search.SearchInkIndex
import com.vivenotes.workspace.PageSummary
import com.vivenotes.workspace.WorkspaceState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * Spell checks the handwriting on the open page, as Android's editor does: the page is read once it
 * opens and again once the writing has paused for [settle], reusing every line and word whose ink is
 * unchanged, so only what changed goes through the recognizer. The editor never stores its readings;
 * Search keeps its own, and lends its last one for the page as a start.
 *
 * Marks stay on screen while a new reading is under way, except near the ink that changed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DesktopInkSpelling internal constructor(
    private val spelling: HandwritingSpelling,
    workspace: StateFlow<WorkspaceState?>,
    /** The app's recognizer, made on first use; null when there is none. */
    engine: () -> InkRecognitionEngine?,
    /** Search's last reading of a page, if any: what the first reading of an opened page starts from. */
    private val storedReading: suspend (pageId: String) -> StoredReading?,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val settle: Duration,
    private val log: DebugLog,
) : InkSpelling {
    /** The app's checker over [workspace], starting from Search's readings in [repository]. */
    constructor(
        spelling: HandwritingSpelling,
        workspace: StateFlow<WorkspaceState?>,
        engine: () -> InkRecognitionEngine?,
        repository: com.vivenotes.data.NotesRepository,
        scope: CoroutineScope,
        log: DebugLog,
    ) : this(spelling, workspace, engine, { pageId ->
        repository.lastInkReading(pageId)?.let { StoredReading(it.engine, it.layoutHash, it.regionsJson) }
    }, scope, Dispatchers.Default, SETTLE, log)

    internal data class StoredReading(val engine: String, val layoutHash: String, val regionsJson: String)

    private data class OpenPage(val pageId: String, val layout: InkPageLayout)

    /** The open page's ink once it has loaded. */
    private data class LiveInk(val pageId: String, val ink: DesktopInkPage) {
        val strokes: List<PageStroke> get() = ink.projections
    }

    /** A reading of [page]; null [regions] while one is under way. */
    private data class Reading(val page: OpenPage, val regions: List<InkTextRegion>?)

    /** Flagged words, and every stroke the reading they came from covered. */
    private data class FlaggedInk(val issues: List<SpellingIssue>, val read: Set<String>)

    private val recognizer by lazy { engine()?.let(::HandwritingRecognizer) }
    private val sources = InkRecognitionSources()

    /** The last readings of recently open pages, so going back to one reads only what changed. */
    private val recent = object : LinkedHashMap<OpenPage, List<InkTextRegion>>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<OpenPage, List<InkTextRegion>>) = size > RECENT_PAGES
    }

    // Each keystroke is a new state; only a change of page, layout or ink matters here.
    private val selected: Flow<PageSummary?> = workspace.map { it?.selectedPage }
        .distinctUntilChanged { a, b ->
            a?.id == b?.id && a?.document === b?.document && a?.ink === b?.ink && a?.inkReady == b?.inkReady
        }

    private val openPage: Flow<OpenPage?> = selected
        .map { page -> page?.let { OpenPage(it.id, it.document.inkPageLayout()) } }
        .distinctUntilChanged()

    private val live: StateFlow<LiveInk?> = selected
        .map { page -> page?.takeIf { it.inkReady }?.ink?.let { LiveInk(page.id, it.desktopGeometry()) } }
        .distinctUntilChanged { a, b -> a?.pageId == b?.pageId && a?.ink === b?.ink }
        .stateIn(scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), null)

    private val reading: Flow<Reading?> = combine(openPage, spelling.enabled) { page, on -> page.takeIf { on } }
        .distinctUntilChanged()
        .flatMapLatest { page -> if (page == null) flowOf(null) else readings(page) }

    private fun readings(page: OpenPage): Flow<Reading> = flow {
        emit(Reading(page, null))
        var previous = synchronized(recent) { recent[page] } ?: stored(page)
        var opened = true
        emitAll(live.filter { it?.pageId == page.pageId }.distinctUntilChanged().transformLatest { current ->
            val ink = current!!.ink
            if (!opened) {
                emit(Reading(page, null))
                delay(settle)
            }
            opened = false
            val regions = read(page, ink, previous) ?: return@transformLatest
            previous = regions
            synchronized(recent) { recent[page] = regions }
            emit(Reading(page, regions))
        })
    }

    /** Search's last reading of [page], over its layout, stale or not: unchanged lines keep it. */
    private suspend fun stored(page: OpenPage): List<InkTextRegion> = try {
        storedReading(page.pageId)
            ?.takeIf { it.engine == SearchInkIndex.ENGINE && it.layoutHash == page.layout.hash }
            ?.let { InkTextRegionsCodec.decode(it.regionsJson) }.orEmpty()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        log.failure("spelling", "stored reading", error)
        emptyList()
    }

    private suspend fun read(page: OpenPage, ink: DesktopInkPage, previous: List<InkTextRegion>): List<InkTextRegion>? =
        withContext(dispatcher) {
            val strokes = ink.projections
            if (strokes.isEmpty()) return@withContext emptyList()
            val began = TimeSource.Monotonic.markNow()
            try {
                val recognizer = recognizer ?: return@withContext null
                recognizer.recognize(strokes, page.layout, sources.of(ink), previous).also { regions ->
                    log.event("spelling") {
                        "open page read: regions=${regions.size}, ms=${began.elapsedNow().inWholeMilliseconds}"
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                log.failure("spelling", "open page read", error)
                null
            }
        }

    // Keep the last settled reading while the next is under way. A page or layout switch, or
    // switching spelling off, drops the old marks.
    private val checked: Flow<Reading?> = reading
        .runningFold(null as Reading?) { previous, next ->
            if (next != null && next.regions == null && previous?.page == next.page) previous else next
        }
        .distinctUntilChanged()

    private val flagged: Flow<FlaggedInk?> = combine(checked, spelling.revision) { reading, _ -> reading }
        .mapLatest { reading ->
            val regions = reading?.regions ?: return@mapLatest null
            val pageId = reading.page.pageId
            withContext(dispatcher) {
                val words = regions.flatMap { it.words }
                FlaggedInk(
                    spelling.Page(pageId).misspellings(words).map { SpellingIssue(pageId, it) },
                    regions.flatMapTo(HashSet()) { it.strokeIds },
                ).also { log.event("spelling") { "checked: words=${words.size}, flagged=${it.issues.size}" } }
            }
        }

    // A closed editor releases its marks and stops reading.
    override val issues: StateFlow<List<SpellingIssue>> = combine(flagged, spelling.enabled) { flagged, on ->
        flagged?.takeIf { on && it.issues.isNotEmpty() }
    }.flatMapLatest { flagged ->
        if (flagged == null) return@flatMapLatest flowOf(emptyList())
        val pageId = flagged.issues.first().pageId
        val current = live.value?.takeIf { it.pageId == pageId } ?: return@flatMapLatest flowOf(emptyList())
        val marks = withContext(dispatcher) { LiveSpellingMarks(flagged.issues, current.strokes, flagged.read) }
        live.map { it?.takeIf { ink -> ink.pageId == pageId } }.mapLatest { ink ->
            if (ink == null) emptyList() else withContext(dispatcher) { marks.visible(ink.strokes) }
        }
    }.distinctUntilChanged().onEach { log.event("spelling") { "marks: ${it.size}" } }.stateIn(scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), emptyList())

    override val enabled: StateFlow<Boolean> get() = spelling.enabled

    /**
     * Edits rewrite the settings or the personal dictionary's file. One at a time, in the order
     * asked, so an Undo cannot run ahead of the removal it undoes.
     */
    private val edits = Dispatchers.IO.limitedParallelism(1)

    override fun setEnabled(enabled: Boolean) {
        scope.launch(edits) { spelling.setEnabled(enabled) }
    }

    override suspend fun suggestions(issue: SpellingIssue): List<String> =
        withContext(dispatcher) { spelling.suggestions(issue.word.text) }

    override fun dismiss(issue: SpellingIssue, all: Boolean) {
        if (issue in issues.value) scope.launch(edits) { spelling.dismiss(issue, all) }
    }

    override val personalWords: StateFlow<List<String>?> = spelling.revision
        .mapLatest { withContext(edits) { spelling.personalWords() } }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    override fun addPersonalWords(words: Collection<String>) {
        scope.launch(edits) { spelling.addPersonalWords(words) }
    }

    override fun removePersonalWords(words: Collection<String>) {
        scope.launch(edits) { spelling.removePersonalWords(words) }
    }

    companion object {
        /** How long the writing must pause before the page is read again, as on Android. */
        val SETTLE: Duration = 1_500.milliseconds
        private const val RECENT_PAGES = 8
    }
}
