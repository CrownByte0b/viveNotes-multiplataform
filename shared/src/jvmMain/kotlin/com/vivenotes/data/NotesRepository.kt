// Ported from the Android app's `data/NotesRepository.kt`. What differs is listed on the class.
package com.vivenotes.data

import com.vivenotes.localization.Strings
import androidx.room.immediateTransaction
import androidx.room.deferredTransaction
import androidx.room.useWriterConnection
import androidx.room.useReaderConnection
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import com.vivenotes.data.db.StrokeColor
import com.vivenotes.ink.withDesktopEdits
import com.vivenotes.data.db.InkEraseEntity
import com.vivenotes.data.db.InkEraseTargetEntity
import com.vivenotes.data.db.InkEraseWithTargets
import com.vivenotes.data.db.InkMoveEntity
import com.vivenotes.data.db.InkMoveTargetEntity
import com.vivenotes.data.db.InkMoveWithTargets
import com.vivenotes.data.db.LocalMetadataEntity
import com.vivenotes.data.db.ClosedNotebook
import com.vivenotes.data.db.NotebookEntity
import com.vivenotes.data.db.NotebookWithSections
import com.vivenotes.data.db.NotesDatabase
import com.vivenotes.data.db.InkStrokeEntity
import com.vivenotes.data.db.PageContentEntity
import com.vivenotes.data.db.PageEntity
import com.vivenotes.data.db.PageRevisionEntity
import com.vivenotes.data.db.PageRevisionSummary
import com.vivenotes.data.db.SectionEntity
import com.vivenotes.data.db.deferredNotebookContentKey
import com.vivenotes.model.DocumentCodecs
import com.vivenotes.model.PageDoc
import com.vivenotes.model.isBlank
import com.vivenotes.model.migrated
import com.vivenotes.model.TextDocumentCodec
import com.vivenotes.model.newId
import com.vivenotes.model.ink.InkPage

/** Direct tombstone rows removed by one maintenance transaction; cascaded child counts are omitted. */
data class DeletionPurgeResult(
    val cutoff: Long,
    val inkErases: Int,
    val inkMoves: Int,
    val inkStrokes: Int,
    val notebooks: Int,
    val sections: Int,
    val pages: Int,
) {
    val tombstones: Int
        get() = inkErases + inkMoves + inkStrokes + notebooks + sections + pages
}

/** Ink as [NotesRepository.loadInk] handed it out, held weakly, and the reading generation it was read at. */
private class LoadedInkGeneration(val ink: java.lang.ref.WeakReference<InkPage>, val generation: Long)

/**
 * Notebooks, pages, their bodies, history and ink, over [NotesDatabase].
 *
 * The Android repository, with these differences. Transactions use Room's multiplatform form, see
 * [withTransaction]. There is no starter ink page. Decoding and checkpoint preparation run on [cpu],
 * outside the writer, and loaded ink is reused through [loadedInk] once it is proved unchanged.
 */
class NotesRepository(
    private val db: NotesDatabase,
    /**
     * Format for newly written documents. Text rather than binary because the local database
     * being readable with `sqlite3` is worth more than the bytes saved; the sync protocol is free
     * to use a compact binary codec independently.
     */
    private val codec: TextDocumentCodec = DocumentCodecs.default,
    /** Injectable so checkpoint-window behavior has deterministic tests. */
    private val clock: () -> Long = System::currentTimeMillis,
    private val cpu: CoroutineDispatcher = Dispatchers.Default,
) : NotesStore, InkWriter {

    private val notebooks = db.notebookDao()
    private val sections = db.sectionDao()
    private val pages = db.pageDao()
    private val contents = db.pageContentDao()
    private val revisions = db.pageRevisionDao()
    private val ink = db.inkStrokeDao()
    private val inkErases = db.inkEraseDao()
    private val inkMoves = db.inkMoveDao()
    private val inkText = db.inkTextDao()
    private val localMetadata = db.localMetadataDao()
    private val deletionRecovery = db.deletionRecoveryDao()
    private val deletionPurge = db.deletionPurgeDao()
    private val sync = db.syncDao()
    private val documentDecodes = DecodedDocumentCache()
    internal val loadedInk = LoadedInkCache(cpu)
    /** The ink [loadInk] last handed out for each recent page, and the reading generation it was read at. */
    private val inkGenerations = object : LinkedHashMap<String, LoadedInkGeneration>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LoadedInkGeneration>) = size > 64
    }
    private val checkpointWindows = LinkedHashMap<String, Long>()

    /** Deterministic integration seam; invoked on [cpu], with no Room lease or transaction held. */
    internal var beforeCheckpointCompression: suspend () -> Unit = {}
    internal var afterCheckpointPreparation: suspend () -> Unit = {}

    override fun observeTree(): Flow<List<NotebookWithSections>> = notebooks.observeTree()

    override fun observePages(sectionId: String): Flow<List<PageEntity>> = pages.observeIn(sectionId)

    /**
     * The selected page's body, including replacements written directly by hierarchy sync.
     *
     * Distinctness belongs on the row before decoding: Room invalidates a query when *any* row in
     * `page_content` changes. Without this guard, saving another page could re-emit the selected
     * page's older stored body while its editor still has unsaved typing and roll that typing back.
     */
    override fun observeDoc(pageId: String): Flow<PageLoad> = contents.observeById(pageId)
        .distinctUntilChanged()
        .map { decodeDoc(it) }

    /**
     * Every currently actionable deletion, newest first.
     *
     * Room invalidates this flow when any hierarchy table changes, so the recovery pane survives
     * process death and stays current without a UI-owned refresh protocol.
     *
     * Only tombstones still inside the recovery window. The pane tells the user that recovery lasts
     * [DELETION_RETENTION_DAYS] days, and an expired row is one the next purge removes — listed
     * today and gone tomorrow. It is also what makes a flush invisible without a marker of its own:
     * a flushed row is a tombstone written already expired.
     *
     * The cutoff is read per emission rather than per collector, so a row that expires while the
     * pane is open stays on screen until something else changes a hierarchy table — the same
     * staleness the purge itself has, since it runs daily rather than at the instant of expiry.
     */
    override fun observeDeletedItems(): Flow<List<DeletedItem>> = deletionRecovery.observeRoots().map { rows ->
        val recoverableSince = clock() - DELETION_RETENTION_MILLIS
        rows.filter { it.deletedAt > recoverableSince }.map { row ->
            DeletedItem(
                key = DeletedItemKey(row.id, DeletedItemKind.valueOf(row.kind)),
                name = row.name,
                notebookName = row.notebookName,
                sectionName = row.sectionName,
                deletedAt = row.deletedAt,
                sectionCount = row.sectionCount,
                pageCount = row.pageCount,
            )
        }
    }

    /**
     * Clears exactly one recovery-root tombstone.
     *
     * Descendant rows are intentionally untouched. They were never tombstoned by a parent delete,
     * and any child that *does* have a tombstone represents an older independent deletion that must
     * remain deleted. Clearing the first-run marker and restoring the row are one transaction so a
     * crash cannot leave a real restored notebook looking like a replaceable placeholder.
     */
    override suspend fun restoreDeletedItem(key: DeletedItemKey): Boolean {
        val now = clock()
        return db.withTransaction {
            val restored = when (key.kind) {
                DeletedItemKind.Notebook -> deletionRecovery.restoreNotebook(key.id, now)
                DeletedItemKind.Section -> deletionRecovery.restoreSection(key.id, now)
                DeletedItemKind.Page -> deletionRecovery.restorePage(key.id, now)
            } == 1
            if (restored) clearReplaceableStarter()
            restored
        }
    }

    /**
     * Permanently removes tombstones whose recovery window has elapsed.
     *
     * All statements share one Room transaction, so a process death cannot leave an erase operation
     * gone with its target links still present. Ink operations go before strokes so their cascade is
     * exercised first; hierarchy parents go before children so an expired notebook's whole hidden
     * branch goes in one foreign-key cascade.
     *
     * A target row naming a purged stroke is deliberately left behind: the target tables reference
     * their operation and not the stroke, because a cascade from the stroke side would edit an
     * operation that is supposed to be immutable. Replay ignores a target it cannot find, so the
     * leftover is two short strings and no behaviour.
     *
     * SQLite retains freed pages for reuse. That is intentional: `VACUUM` here would rewrite and
     * exclusively lock the whole database every day merely to shorten the file immediately.
     */
    suspend fun purgeExpiredDeletions(now: Long = clock()): DeletionPurgeResult {
        val cutoff = now - DELETION_RETENTION_MILLIS
        return db.withTransaction {
            DeletionPurgeResult(
                cutoff = cutoff,
                inkErases = deletionPurge.expiredInkErases(cutoff),
                inkMoves = deletionPurge.expiredInkMoves(cutoff),
                inkStrokes = deletionPurge.expiredInkStrokes(cutoff),
                notebooks = deletionPurge.expiredNotebooks(cutoff),
                sections = deletionPurge.expiredSections(cutoff),
                pages = deletionPurge.expiredPages(cutoff),
            ).also {
                // In the same transaction as the deletes, for the reason `HierarchySync.evictToCloud`
                // does it: the six statements above are guarded against removing a row whose *own*
                // generation is queued, but nothing guards what they cascade. An expired page takes
                // its `page_content` with it, and a `pageContent` generation still queued for that
                // body would answer the next push with "dirty page content disappeared" and fail
                // every push from then on.
                sync.pruneOrphanedOutbox()
            }
        }
    }

    /** One page's metadata — its title and its created stamp — without its body. */
    override suspend fun pageById(id: String): PageEntity? = pages.byId(id)

    /** Android's value query used by section PDF export, in stored page order. */
    suspend fun pagesInSection(sectionId: String): List<PageEntity> = pages.inSection(sectionId)

    suspend fun pagesInNotebook(notebookId: String): List<PageEntity> {
        val notebook = notebooks.byId(notebookId) ?: return emptyList()
        if (notebook.deletedAt != null || !notebook.holdsItsOwnContents()) return emptyList()
        return pages.inNotebook(notebookId)
    }
    suspend fun sectionsInNotebook(notebookId: String) = sections.inNotebook(notebookId)
    suspend fun searchBodies(pageIds: List<String>): List<PageContentEntity> {
        if (pageIds.isEmpty()) return emptyList()
        val snapshot = db.searchBodySnapshots ?: return pageIds.chunked(400).flatMap { contents.byIds(it) }
        // Initialize/validate Room's schema and honor close before opening the independent reader.
        val withinTransaction = db.useReaderConnection { connection ->
            val active = connection.inTransaction()
            connection.usePrepared("SELECT 1") { it.step() }
            active
        }
        if (withinTransaction) return pageIds.chunked(400).flatMap { contents.byIds(it) }
        return withContext(Dispatchers.IO) { snapshot.read(pageIds) }
    }

    fun observeSearchChanges() = db.invalidationTracker.createFlow("notebooks", "sections", "pages", "page_content", "attachments", "ink_strokes", "ink_erases", "ink_moves", "ink_text_generation")

    suspend fun imageTextFor(ids: Set<String>) = ids.toList().chunked(400)
        .flatMap { db.imageTextDao().byIds(it) }.associateBy { it.attachmentId }

    suspend fun imageTextLayoutsFor(ids: Collection<String>) = ids.distinct().chunked(400)
        .flatMap { db.imageTextDao().layouts(it) }.associateBy { it.attachmentId }

    fun observeImageTextChanges() = db.invalidationTracker.createFlow("attachment_text")

    suspend fun storeImageText(row: com.vivenotes.data.db.AttachmentTextEntity) = db.withTransaction {
        if (db.attachmentDao().byId(row.attachmentId) != null) db.imageTextDao().upsert(row)
    }

    suspend fun retryFailedImageText() = db.imageTextDao().deleteFailed()

    suspend fun imageTextCount(engine: String): Int = db.imageTextDao().countForEngine(engine)

    /** Throws away every picture reading. The pictures are untouched: this table is derived. */
    suspend fun clearImageText() = db.imageTextDao().clear()

    suspend fun pagesWithSearchInk(pageIds: List<String>): Set<String> = pageIds.chunked(400)
        .flatMap { ink.pagesWithInk(it) }.toSet()

    suspend fun inkTextFor(pageIds: Collection<String>) = pageIds.distinct().chunked(400)
        .flatMap { inkText.byPageIds(it) }.associateBy { it.pageId }

    suspend fun inkTextGeneration(pageId: String): Long = inkText.generation(pageId)

    /** The page's last handwriting reading, stale or not: the lines it read that are unchanged need no new reading. */
    suspend fun lastInkReading(pageId: String) = inkText.lastReading(pageId)

    suspend fun saveInkText(row: com.vivenotes.data.db.InkTextEntity, expectedGeneration: Long): Boolean = db.withTransaction {
        val page = pages.byId(row.pageId)
        if (page == null || page.deletedAt != null || inkText.generation(row.pageId) != expectedGeneration) false
        else { inkText.upsert(row); true }
    }

    /**
     * Keeps [row], a reading of [ink], as its page's reading: only if [ink] is the very ink
     * [loadInk] last handed out for the page and storage has not changed since. Ink edited in
     * memory, or read before a later change, keeps nothing.
     */
    suspend fun saveInkReading(row: com.vivenotes.data.db.InkTextEntity, ink: InkPage): Boolean {
        val generation = synchronized(inkGenerations) {
            inkGenerations[row.pageId]?.takeIf { it.ink.get() === ink }?.generation
        } ?: return false
        return saveInkText(row, generation)
    }

    suspend fun retryFailedInkText() = inkText.deleteFailed()

    fun observeInkTextChanges() = db.invalidationTracker.createFlow("ink_text")

    suspend fun inkTextCount(engine: String): Int = inkText.countForEngine(engine)

    /** Throws away every handwriting reading. The ink is untouched: this table is derived. */
    suspend fun clearInkText() = inkText.clear()

    // --- notebooks -------------------------------------------------------------------------

    override suspend fun createNotebook(name: String): String {
        clearReplaceableStarter()
        val now = clock()
        val index = notebooks.nextSortIndex()
        val id = newId()
        notebooks.insert(
            NotebookEntity(
                id = id,
                name = name,
                colorArgb = ACCENT_PALETTE[index % ACCENT_PALETTE.size],
                sortIndex = index,
                createdAt = now,
                updatedAt = now,
            ),
        )
        return id
    }

    override suspend fun renameNotebook(id: String, name: String) {
        clearReplaceableStarter()
        notebooks.rename(id, name, clock())
    }

    /**
     * Stores rail disclosure locally without presenting it to sync as notebook content.
     *
     * The sync triggers deliberately cover every ordinary entity update, so this tiny UI write has
     * to identify itself as a local-only apply. Otherwise tapping a notebook header creates an
     * outbox row and therefore a network push despite changing no note. The transaction makes the
     * suppression flag and the write indivisible; Room serializes it with remote applies.
     */
    override suspend fun setNotebookExpanded(id: String, expanded: Boolean) = db.withTransaction {
        sync.setApplyingRemote(true)
        notebooks.setExpanded(id, expanded)
        sync.setApplyingRemote(false)
    }

    /**
     * Tombstones a notebook, or flushes it if it never held anything.
     *
     * See [flush] for what the second answer means and [notebookIsBlank] for when it is given. The
     * caller has to look at the outcome: a flush cannot be undone, so offering an Undo for one is
     * offering a button that does nothing.
     */
    override suspend fun deleteNotebook(id: String): DeletionOutcome {
        clearReplaceableStarter()
        // Deciding and acting in one transaction, because Room serializes transactions against each
        // other: a pull writing a page into this notebook cannot land between the two and turn a
        // correct flush into a delete of something that now holds content.
        return db.withTransaction {
            if (notebookIsBlank(id)) return@withTransaction flush(DeletedItemKind.Notebook, id)
            notebooks.softDelete(id, clock())
            DeletionOutcome.Tombstoned
        }
    }

    /**
     * Takes a notebook off the rail without deleting anything.
     *
     * [clearReplaceableStarter] for the same reason every other mutation calls it: shelving the
     * seeded "My Notebook" is a decision about it, so a device that connects afterwards must not
     * treat it as untouched packaging and throw it away.
     */
    override suspend fun closeNotebook(id: String) {
        clearReplaceableStarter()
        val now = clock()
        notebooks.setClosed(id, now, now)
    }

    /** Puts it back in the rail. A cloud-only notebook has to be brought back before this. */
    override suspend fun reopenNotebook(id: String) {
        clearReplaceableStarter()
        notebooks.setClosed(id, null, clock())
    }

    override fun observeClosedNotebooks(): Flow<List<ClosedNotebook>> = notebooks.observeClosed()

    // --- sections --------------------------------------------------------------------------

    override suspend fun createSection(notebookId: String, name: String): String {
        clearReplaceableStarter()
        val now = clock()
        val index = sections.nextSortIndex(notebookId)
        val id = newId()
        sections.insert(
            SectionEntity(
                id = id,
                notebookId = notebookId,
                name = name,
                colorArgb = ACCENT_PALETTE[index % ACCENT_PALETTE.size],
                sortIndex = index,
                createdAt = now,
                updatedAt = now,
            ),
        )
        return id
    }

    override suspend fun renameSection(id: String, name: String) {
        clearReplaceableStarter()
        sections.rename(id, name, clock())
    }

    /** Tombstones a section, or flushes an empty one — see [deleteNotebook] and [flush]. */
    override suspend fun deleteSection(id: String): DeletionOutcome {
        clearReplaceableStarter()
        return db.withTransaction {
            if (sectionIsBlank(id)) return@withTransaction flush(DeletedItemKind.Section, id)
            sections.softDelete(id, clock())
            DeletionOutcome.Tombstoned
        }
    }

    /** How much a section takes with it when deleted — what the confirmation is worth reading for. */
    suspend fun pageCount(sectionId: String): Int = pages.countIn(sectionId)

    /** Rewrites a notebook's section order. See [reorderPages], which this mirrors exactly. */
    override suspend fun reorderSections(notebookId: String, orderedIds: List<String>) {
        clearReplaceableStarter()
        db.withTransaction {
            resequence(
                live = sections.inNotebook(notebookId),
                orderedIds = orderedIds,
                id = SectionEntity::id,
                sortIndex = SectionEntity::sortIndex,
                write = sections::setSortIndex,
            )
        }
    }

    // --- pages -----------------------------------------------------------------------------

    override suspend fun createPage(sectionId: String, title: String): String {
        clearReplaceableStarter()
        val now = clock()
        val index = pages.nextSortIndex(sectionId)
        val id = newId()
        pages.insert(
            PageEntity(
                id = id,
                sectionId = sectionId,
                title = title,
                sortIndex = index,
                createdAt = now,
                updatedAt = now,
            ),
        )
        contents.upsert(
            PageContentEntity(id, codec.encodeToString(PageDoc.empty()), now, codec.id),
        )
        return id
    }

    override suspend fun renamePage(id: String, title: String) {
        clearReplaceableStarter()
        pages.rename(id, title, clock())
    }

    /** Tombstones a page, or flushes one that was never written on — see [deleteNotebook], [flush]. */
    override suspend fun deletePage(id: String): DeletionOutcome {
        clearReplaceableStarter()
        return db.withTransaction {
            if (pageIsBlank(id)) return@withTransaction flush(DeletedItemKind.Page, id)
            pages.softDelete(id, clock())
            DeletionOutcome.Tombstoned
        }
    }

    /**
     * Rewrites a section's page order.
     *
     * [orderedIds] is the list as it looked to the user, which is not necessarily what the table
     * holds — a page can be created, deleted or imported while a finger is still down. So the live
     * rows stay the authority on *membership* and [orderedIds] is consulted only for *sequence*:
     * anything the caller never saw keeps its own relative place at the end rather than colliding
     * on an index with something else.
     *
     * One transaction, so a list is never half-renumbered; and indices are rewritten from zero
     * rather than shuffled, which is what keeps them dense however many drags have happened.
     */
    override suspend fun reorderPages(sectionId: String, orderedIds: List<String>) {
        clearReplaceableStarter()
        db.withTransaction {
            resequence(
                live = pages.inSection(sectionId),
                orderedIds = orderedIds,
                id = PageEntity::id,
                sortIndex = PageEntity::sortIndex,
                write = pages::setSortIndex,
            )
        }
    }

    /**
     * Applies [orderedIds] to [live] and writes the resulting positions, skipping the rows already
     * sitting where they belong — a drag moves one row past a handful of others, so renumbering the
     * whole list would be mostly no-op writes that still wake every observer of the table.
     */
    private suspend fun <T> resequence(
        live: List<T>,
        orderedIds: List<String>,
        id: (T) -> String,
        sortIndex: (T) -> Int,
        write: suspend (String, Int) -> Unit,
    ) {
        val byId = live.associateBy(id)
        val requested = orderedIds.mapNotNull(byId::get)
        val requestedIds = requested.mapTo(mutableSetOf(), id)
        val resolved = requested + live.filterNot { id(it) in requestedIds }
        resolved.forEachIndexed { index, row ->
            if (sortIndex(row) != index) write(id(row), index)
        }
    }

    // --- flushing what was never written ------------------------------------------------------
    //
    // Making a notebook makes a section; making a section makes a page.
    // Somebody who makes one of those, looks at it and deletes it has produced nothing, and a week
    // of it in Deleted Items, a push to the server and a copy of it on every other device are all
    // answers to a question nobody asked.

    /**
     * Whether deleting this notebook would throw nothing away.
     *
     * Answered from the pages, because that is where content lives: a section holds a name, and a
     * notebook of five carefully named empty sections is still a notebook of nothing. Tombstoned
     * pages count too — see [pagesAreBlank].
     *
     * A closed or cloud-only notebook is never blank, whatever it holds. A cloud-only one has no
     * bodies, no ink and no versions on this device while the server holds all of them; and the
     * server stores a delete of a closed notebook as a live cloud-only row rather than a tombstone,
     * so a device that flushed its rows would meet the notebook again on its next pull with nothing
     * left to draw it from.
     */
    suspend fun notebookIsBlank(id: String): Boolean {
        val notebook = notebooks.byId(id) ?: return false
        if (!notebook.holdsItsOwnContents()) return false
        return pagesAreBlank(pages.allInNotebook(id))
    }

    /** Whether deleting this section would throw nothing away — see [notebookIsBlank]. */
    suspend fun sectionIsBlank(id: String): Boolean {
        val section = sections.byId(id) ?: return false
        val notebook = notebooks.byId(section.notebookId) ?: return false
        if (!notebook.holdsItsOwnContents()) return false
        return pagesAreBlank(pages.allInSection(id))
    }

    /** Whether deleting this page would throw nothing away — see [notebookIsBlank]. */
    suspend fun pageIsBlank(id: String): Boolean {
        val page = pages.byId(id) ?: return false
        val section = sections.byId(page.sectionId) ?: return false
        val notebook = notebooks.byId(section.notebookId) ?: return false
        if (!notebook.holdsItsOwnContents()) return false
        return pagesAreBlank(listOf(page))
    }

    private suspend fun NotebookEntity.holdsItsOwnContents(): Boolean =
        closedAt == null && cloudOnlyAt == null &&
            localMetadata.value(deferredNotebookContentKey(id)) == null

    /**
     * Whether every one of these pages is empty of everything worth keeping.
     *
     * Tombstones are included by every caller on purpose: a deleted page with text on it is still
     * restorable from Deleted Items, and flushing the section around it would take it away without
     * ever naming it.
     *
     * The four tests:
     * - Title. Typed by a person, and the only content a page carries outside its body.
     * - Body. Decoded and asked [com.vivenotes.model.isBlank], not matched against `pages.preview`,
     *   which is the document's first line of text and so empty for a page holding one photograph.
     *   A body that will not decode is never blank — unreadable is not empty. A page with no
     *   `page_content` row at all is blank, which is what a missing row means.
     * - Ink, tombstones included. An erased stroke is still ink somebody drew, and the erase that
     *   removed it can be undone.
     * - Versions. A page with a history has been written on, whatever it says now. Deliberately
     *   blunt: the first edit checkpoints the empty body it replaced, so a page typed on once and
     *   emptied again keeps a revision holding nothing and is never flushed. That costs a row;
     *   guessing the other way loses version history somebody could still have opened.
     */
    private suspend fun pagesAreBlank(rows: List<PageEntity>): Boolean {
        if (rows.any { it.title.isNotBlank() }) return false
        return rows.map { it.id }.chunked(SQLITE_BIND_CHUNK).all { chunk ->
            ink.countForPages(chunk) == 0 &&
                revisions.countForPages(chunk) == 0 &&
                contents.byIds(chunk).all { row ->
                    (decodeDoc(row) as? PageLoad.Loaded)?.doc?.isBlank() == true
                }
        }
    }

    /**
     * Deletes something blank without keeping any of it.
     *
     * The tombstone is written already expired — `deletedAt` a full retention window in the past,
     * `updatedAt` at now — and that one number is the whole mechanism. [observeDeletedItems] lists
     * tombstones inside the window and never sees it; [purgeExpiredDeletions] collects tombstones
     * outside the window and takes it on the first run, which happens here before this returns; and
     * the push carries the same backdated stamp through the ordinary protocol, so other devices
     * apply a delete that is expired when it lands.
     *
     * What the server has never heard of, it is never told. The entity's queued generation is
     * dropped when there is no `sync_entity_states` row for it and the durable pending batch does
     * not name it — the second half because a serialized batch is re-sent byte for byte after a lost
     * response, and a create that lands with no delete queued behind it is a notebook that comes
     * back on the next pull. Both reads and the write sit in this transaction, and
     * `HierarchySync.loadOrCreatePendingBatch` builds a batch inside one of its own, so SQLite's
     * single writer settles the race either way.
     *
     * The subtree below needs nothing pruned by name: the purge removes the flushed row, foreign
     * keys cascade everything under it, and `pruneOrphanedOutbox` in that same transaction drops
     * whatever those rows had queued.
     *
     * When the server has acknowledged it, the tombstone stays queued and the purge steps over it,
     * so the rows survive until the delete has been delivered. It is invisible from this moment
     * either way.
     */
    private suspend fun flush(kind: DeletedItemKind, id: String): DeletionOutcome {
        val now = clock()
        val expiredAt = now - DELETION_RETENTION_MILLIS
        db.withTransaction {
            when (kind) {
                DeletedItemKind.Notebook -> notebooks.flush(id, expiredAt, now)
                DeletedItemKind.Section -> sections.flush(id, expiredAt, now)
                DeletedItemKind.Page -> pages.flush(id, expiredAt, now)
            }
            if (!serverKnowsOf(kind, id)) sync.deleteOutbox(kind.syncKind, id)
            // The same `now` the tombstone was backdated from, so `deletedAt <= cutoff` is exact
            // rather than a race against the clock advancing between two calls.
            purgeExpiredDeletions(now)
        }
        return DeletionOutcome.Flushed
    }

    /**
     * Whether the server has already been told this entity exists, or is about to be.
     *
     * The pending batch is tested by substring rather than by decoding it. `HierarchySync`'s change
     * model is private to it, and parsing one field from here would invert the dependency for a
     * question `String.contains` answers: ids are UUIDs, and a false match would cost one pushed
     * tombstone for something the server was going to be told about anyway.
     */
    private suspend fun serverKnowsOf(kind: DeletedItemKind, id: String): Boolean {
        if (sync.knownEntityIds(kind.syncKind, listOf(id)).isNotEmpty()) return true
        return pendingSyncBatchText()?.contains(id) == true
    }

    /**
     * The serialized batch whole. `HierarchySync` stores it in pieces since Android 7ece37c: the
     * first under [PENDING_SYNC_BATCH_KEY], the rest under that key and `:1`, `:2`, …. Android still
     * tests only the first piece here, so it misses an id that comes later or is split across two.
     */
    private suspend fun pendingSyncBatchText(): String? {
        val text = StringBuilder(localMetadata.value(PENDING_SYNC_BATCH_KEY) ?: return null)
        var part = 1
        while (true) {
            text.append(localMetadata.value("$PENDING_SYNC_BATCH_KEY:${part++}") ?: break)
        }
        return text.toString()
    }

    /**
     * The wire name `HierarchySync.SyncKind` pushes this row under.
     *
     * Spelled out here rather than imported for the reason [serverKnowsOf] gives; `DeletionPurgeDao`
     * writes the same three strings into its SQL for the same reason. These and
     * [PENDING_SYNC_BATCH_KEY] are pinned to the sync layer's spelling by behaviour rather than by a
     * string comparison: `HierarchySyncTest` flushes against a real `HierarchySync` and a server, so
     * a name that drifted would show up as a delete that never travelled.
     */
    private val DeletedItemKind.syncKind: String
        get() = when (this) {
            DeletedItemKind.Notebook -> "notebook"
            DeletedItemKind.Section -> "section"
            DeletedItemKind.Page -> "page"
        }

    /**
     * Loads a page body.
     *
     * A decode failure is reported rather than swallowed. Returning an empty document here would
     * be silently destructive: the editor would show a blank page and autosave would write that
     * blank page over content that was merely unreadable, not actually gone.
     *
     * What decodes is then brought up to the current schema. Migrating on read rather than in a bulk
     * pass means a page nobody opens is never rewritten, and an older build still reads what a newer
     * one saved — the same rolling-change property the per-row codec id gives the format.
     */
    override suspend fun loadDoc(pageId: String): PageLoad {
        return decodeDoc(contents.byId(pageId))
    }

    private suspend fun decodeDoc(row: PageContentEntity?): PageLoad = withContext(cpu) {
        if (row == null) return@withContext PageLoad.Loaded(PageDoc.empty())
        // Decode with the codec that wrote the row, not the current default, so a format change
        // does not orphan everything written before it.
        documentDecodes.get(row.format, row.docJson) {
            val rowCodec = DocumentCodecs.byId(row.format)
            if (rowCodec == null) PageLoad.Unreadable(row.docJson, IllegalStateException("unknown format '${row.format}'"))
            else runCatching { rowCodec.decode(row.docJson.encodeToByteArray()) }.fold(
                onSuccess = { PageLoad.Loaded(it.migrated()) },
                onFailure = { PageLoad.Unreadable(row.docJson, it) },
            )
        }
    }

    override suspend fun saveDoc(pageId: String, doc: PageDoc) = writeDoc(pageId, doc)

    /** Newest first. The compressed payloads deliberately do not travel with the list. */
    override suspend fun revisionHistory(pageId: String): List<PageRevisionSummary> =
        revisions.history(pageId)

    override suspend fun loadRevision(pageId: String, revisionId: String): PageRevisionLoad {
        val row = revisions.byId(pageId, revisionId) ?: return PageRevisionLoad.NotFound
        val summary = DocumentRevisionPayload.summary(row)
        return withContext(cpu) { runCatching {
            val doc = DocumentRevisionPayload.unpack(row)
            InkRevisionPayload.unpack(row)
            PageRevisionLoad.Loaded(summary, doc)
        }.fold(
            onSuccess = { it },
            onFailure = { PageRevisionLoad.Unreadable(summary, it) },
        ) }
    }

    /**
     * Makes a checkpoint current and first checkpoints the state it replaces, even when the normal
     * coalescing window has not elapsed. A restore therefore never destroys the route back.
     */
    override suspend fun restoreRevision(pageId: String, revisionId: String): PageRevisionLoad {
        val row = revisions.byId(pageId, revisionId) ?: return PageRevisionLoad.NotFound
        val summary = DocumentRevisionPayload.summary(row)
        val restored = withContext(cpu) { runCatching {
            DocumentRevisionPayload.unpack(row) to InkRevisionPayload.unpack(row)
        } }.getOrElse {
            return PageRevisionLoad.Unreadable(summary, it)
        }
        val (doc, restoredInk) = restored

        val now = clock()
        val (encoded, preview) = withContext(cpu) { codec.encodeToString(doc) to pagePreview(doc) }
        checkpointTransaction(listOf(pageId), now, force = true) {
            val previous = contents.byId(pageId) ?: return@checkpointTransaction
            val current = checkpointOf(previous, now)
            if (!current.row.sameContentAs(row)) {
                clearReplaceableStarter()
                // Forced even inside the coalescing window: the complete page being replaced must
                // remain reachable. Content identity keeps repeated A <-> B restores idempotent.
                storeCheckpoint(current)
                contents.upsert(PageContentEntity(pageId, encoded, now, codec.id))
                restoreInkLocked(pageId, restoredInk, now)
                pages.updatePreview(pageId, preview, now)
            }
        }
        return PageRevisionLoad.Loaded(summary, doc)
    }

    private suspend fun writeDoc(pageId: String, doc: PageDoc) {
        val now = clock()
        val (encoded, preview) = withContext(cpu) { codec.encodeToString(doc) to pagePreview(doc) }

        checkpointTransaction(listOf(pageId), now, changed = { it.docJson != encoded || it.format != codec.id }) {
            val previous = contents.byId(pageId)
            if (previous?.docJson == encoded && previous.format == codec.id) return@checkpointTransaction
            clearReplaceableStarter()

            if (previous != null && shouldCheckpoint(pageId, now)) {
                storeCheckpoint(checkpointOf(previous, now))
            }
            contents.upsert(PageContentEntity(pageId, encoded, now, codec.id))
            pages.updatePreview(pageId, preview, now)
        }
    }

    private suspend fun shouldCheckpoint(pageId: String, now: Long): Boolean {
        val newest = revisions.newestTimestamp(pageId)
        rememberCheckpointWindow(pageId, newest)
        if (newest == null) return true
        return now - newest >= REVISION_CHECKPOINT_INTERVAL_MS
    }

    private fun rememberCheckpointWindow(pageId: String, newest: Long?) {
        synchronized(checkpointWindows) {
            checkpointWindows.remove(pageId)
            if (newest != null) checkpointWindows[pageId] = newest
            while (checkpointWindows.size > 128) checkpointWindows.remove(checkpointWindows.keys.first())
        }
    }

    private suspend fun captureCheckpoint(content: PageContentEntity) = CheckpointSource(content, InkSnapshot(
        strokes = ink.revisionStates(content.pageId).map { state -> InkSnapshot.StrokeState(
            state.id, state.colorArgb, state.colorFollowsTheme, state.groupId,
        ) },
        eraseIds = inkErases.activeIds(content.pageId),
        moveIds = inkMoves.activeIds(content.pageId),
    ))

    /** Re-reading the exact state in the final writer is the validation; no generation guess is used. */
    private suspend fun checkpointOf(content: PageContentEntity, now: Long): PreparedCheckpoint {
        val source = captureCheckpoint(content)
        val prepared = currentCoroutineContext()[CheckpointPreparation]?.find(source)
            ?: throw CheckpointRetry.Capture(source, now)
        return if (prepared.row.createdAt == now) prepared else prepared.copy(row = prepared.row.copy(createdAt = now))
    }

    private suspend fun matchingCheckpoints(checkpoint: PageRevisionEntity) = revisions.matchingContent(
            pageId = checkpoint.pageId,
            format = checkpoint.format,
            byteCount = checkpoint.byteCount,
            sha256 = checkpoint.sha256,
            inkFormat = checkpoint.inkFormat,
            inkByteCount = checkpoint.inkByteCount,
            inkSha256 = checkpoint.inkSha256,
        )

    private suspend fun verifyCandidates(candidates: List<PageRevisionEntity>): List<String> = withContext(cpu) {
        candidates.filter { candidate ->
            runCatching {
                DocumentRevisionPayload.unpack(candidate)
                InkRevisionPayload.unpack(candidate)
            }.isSuccess
        }.map { it.id }
    }

    private suspend fun prepareCheckpoint(preparation: CheckpointPreparation, source: CheckpointSource, now: Long) = withContext(cpu) {
        if (preparation.find(source) != null) return@withContext
        beforeCheckpointCompression()
        val checkpoint = DocumentRevisionPayload.pack(source.content, now, InkRevisionPayload.pack(source.ink))
        val matches = matchingCheckpoints(checkpoint)
        preparation.remember(PreparedCheckpoint(source, checkpoint, matches, verifyCandidates(matches)))
    }

    private suspend fun storeCheckpoint(prepared: PreparedCheckpoint) {
        val checkpoint = prepared.row
        val matches = matchingCheckpoints(checkpoint)
        if (matches.size != prepared.candidates.size || matches.indices.any {
                matches[it] != prepared.candidates[it]
            }) throw CheckpointRetry.Verify(prepared, matches)
        if (prepared.healthyIds.isEmpty()) {
            revisions.insert(checkpoint)
            revisions.trimToNewest(checkpoint.pageId, MAX_REVISIONS_PER_PAGE)
            rememberCheckpointWindow(checkpoint.pageId, checkpoint.createdAt)
        } else if (prepared.healthyIds.size > 1) {
            revisions.deleteByIds(prepared.healthyIds.drop(1))
        }
    }

    /**
     * Capture/prepare without the writer, then validate while committing. A conflicting or nested
     * batch intermediate state rolls the whole short attempt back; its captured value is prepared
     * outside Room and reused on replay. Repeated contention fails with nothing partly committed.
     */
    private suspend fun <T> checkpointTransaction(
        pageIds: List<String> = emptyList(),
        now: Long = clock(),
        force: Boolean = false,
        changed: (PageContentEntity) -> Boolean = { true },
        resolvePages: (suspend () -> List<String>)? = null,
        block: suspend () -> T,
    ): T {
        if (currentCoroutineContext()[CheckpointPreparation] != null) return db.withTransaction(block)
        val preparation = CheckpointPreparation()
        // This bounded map is only a preflight hint. The final writer always checks the actual
        // history timestamp, so trim/import/direct SQL cannot make it miss a required checkpoint.
        val inspect = pageIds.distinct().filter { id -> force || synchronized(checkpointWindows) {
            checkpointWindows[id]?.let { now - it >= REVISION_CHECKPOINT_INTERVAL_MS } ?: true
        } }
        val sources = db.useReaderConnection { reader ->
            check(!reader.inTransaction()) { "Checkpointing writes must own their transaction" }
            if (inspect.isEmpty() && resolvePages == null) emptyList() else reader.deferredTransaction {
                (resolvePages?.invoke()?.distinct() ?: inspect).mapNotNull { id ->
                    val content = contents.byId(id)
                    if (content != null && changed(content) && (force || shouldCheckpoint(id, now))) captureCheckpoint(content)
                    else null
                }
            }
        }
        sources.forEach { prepareCheckpoint(preparation, it, now) }
        repeat(MAX_CHECKPOINT_PREPARATIONS) { attempt ->
            afterCheckpointPreparation()
            try {
                return withContext(preparation) { db.withTransaction(block) }
            } catch (retry: CheckpointRetry) {
                if (attempt == MAX_CHECKPOINT_PREPARATIONS - 1) throw java.util.ConcurrentModificationException(
                    "Page changed repeatedly while preparing a checkpoint; retry the save", retry)
                when (retry) {
                    is CheckpointRetry.Capture -> prepareCheckpoint(preparation, retry.source, retry.createdAt)
                    is CheckpointRetry.Verify -> withContext(cpu) { preparation.remember(retry.prepared.copy(
                        candidates = retry.candidates, healthyIds = verifyCandidates(retry.candidates),
                    )) }
                }
            }
        }
        error("Unreachable checkpoint retry limit")
    }

    private fun PageRevisionEntity.sameContentAs(other: PageRevisionEntity): Boolean =
        format == other.format && byteCount == other.byteCount && sha256 == other.sha256 &&
            inkFormat == other.inkFormat && inkByteCount == other.inkByteCount &&
            inkSha256 == other.inkSha256

    private suspend fun checkpointBeforeInkMutation(pageId: String, now: Long) {
        if (!shouldCheckpoint(pageId, now)) return
        contents.byId(pageId)?.let { storeCheckpoint(checkpointOf(it, now)) }
    }

    /** Replaces the active ink view while retaining later rows as tombstoned history. */
    private suspend fun restoreInkLocked(pageId: String, snapshot: InkSnapshot, now: Long) {
        inkText.invalidate(listOf(pageId))
        inkText.bumpGeneration(pageId)
        ink.softDeletePage(pageId, now)
        inkErases.softDeletePage(pageId, now)
        inkMoves.softDeletePage(pageId, now)
        snapshot.strokes.forEach { stroke ->
            ink.restoreSnapshotState(
                pageId = pageId,
                id = stroke.id,
                colorArgb = stroke.colorArgb,
                followsTheme = stroke.colorFollowsTheme,
                groupId = stroke.groupId,
            )
        }
        if (snapshot.eraseIds.isNotEmpty()) {
            inkErases.restoreSnapshotIds(pageId, snapshot.eraseIds)
        }
        if (snapshot.moveIds.isNotEmpty()) {
            inkMoves.restoreSnapshotIds(pageId, snapshot.moveIds)
        }
    }

    // --- ink -------------------------------------------------------------------------------

    /**
     * A page's live strokes, in draw order.
     *
     * Rows rather than the document: ink does not travel through [saveDoc], so drawing never
     * rewrites the document column and autosave latency stays independent of how much ink is on the
     * page.
     */
    suspend fun inkFor(pageId: String): List<InkStrokeEntity> = ink.byPage(pageId)

    override fun overlayPendingInk(page: InkPage, edits: List<InkEdit>): InkPage =
        page.withDesktopEdits(edits)

    override suspend fun applyInkEdit(pageId: String, edit: InkEdit) = checkpointTransaction(listOf(pageId)) {
        applyInkEditLocked(pageId, edit)
    }

    private suspend fun applyInkEditLocked(pageId: String, edit: InkEdit) {
        when (edit) {
            is InkEdit.Batch -> db.withTransaction { edit.edits.forEach { applyInkEdit(pageId, it) } }
            is InkEdit.SetStrokeGroups -> db.withTransaction {
                val rows = edit.groups.keys.toList().chunked(SQLITE_BIND_CHUNK).flatMap { ink.byIds(it) }
                require(rows.all { it.pageId == pageId }) { "Group targets must belong to this page" }
                val live = rows.filter { it.deletedAt == null }.mapTo(HashSet()) { it.id }
                setInkGroups(edit.groups.filterKeys { it in live })
            }
            is InkEdit.SetStrokeColors -> db.withTransaction {
                val rows = edit.colors.keys.toList().chunked(SQLITE_BIND_CHUNK).flatMap { ink.byIds(it) }
                require(rows.all { it.pageId == pageId }) { "Colour targets must belong to this page" }
                val live = rows.filter { it.deletedAt == null }.mapTo(HashSet()) { it.id }
                setInkColors(edit.colors.filterKeys { it in live })
            }
            is InkEdit.AddStroke -> {
                require(edit.row.pageId == pageId) { "Stroke belongs to another page" }
                addStroke(edit.row)
            }
            is InkEdit.EraseStrokes -> db.withTransaction {
                val rows = edit.ids.toList().chunked(SQLITE_BIND_CHUNK).flatMap { ink.byIds(it) }
                require(rows.all { it.pageId == pageId }) { "Erase targets must belong to this page" }
                // Sync may already have tombstoned or purged a target. Keep that an idempotent no-op.
                eraseStrokes(rows.filter { it.deletedAt == null }.map { it.id })
            }
            is InkEdit.RestoreStrokes -> db.withTransaction {
                require(edit.source.pageId == pageId) { "Stroke restore belongs to another page" }
                val rows = edit.ids.toList().chunked(SQLITE_BIND_CHUNK).flatMap { ink.byIds(it) }
                require(rows.all { it.pageId == pageId }) { "Restore targets must belong to this page" }
                restoreStrokes(rows.filter { it.deletedAt != null }.map { it.id })
            }
            is InkEdit.PartialErase -> db.withTransaction {
                val row = edit.row
                require(row.pageId == pageId) { "Erase belongs to another page" }
                require(row.deletedAt == null && row.sizeDp.isFinite() && row.sizeDp > 0f) {
                    "Expected a live erase mask"
                }
                require(edit.targetIds.isNotEmpty()) { "Erase needs explicit targets" }
                val targets = edit.targetIds.toList().chunked(SQLITE_BIND_CHUNK).flatMap { ink.byIds(it) }
                require(targets.all { it.pageId == pageId }) { "Erase targets must belong to this page" }
                val existing = inkErases.byIds(listOf(row.id)).singleOrNull()
                if (existing == null) {
                    if (edit.active) {
                        val mask = com.vivenotes.byteink.kit.StoredInkErase(row.id, row.pageId, row.mode.name,
                            row.sizeDp, row.points, row.enc, row.createdAt, targetIds = edit.targetIds.toList())
                        requireNotNull(com.vivenotes.byteink.kit.ViveInkCodec.decodeErase(mask)) { "Unreadable erase mask" }
                        addPartialErase(row, edit.targetIds.toList())
                    }
                } else {
                    require(existing.pageId == pageId && existing.mode == row.mode && existing.sizeDp == row.sizeDp &&
                        existing.enc == row.enc && existing.createdAt == row.createdAt && existing.points.contentEquals(row.points) &&
                        inkErases.targetsForErases(listOf(row.id)).map { it.strokeId }.toSet() == edit.targetIds) {
                        "Erase operation payload is immutable"
                    }
                    if ((existing.deletedAt == null) != edit.active) setPartialEraseActive(row.id, edit.active)
                }
            }
            is InkEdit.Move -> db.withTransaction {
                val row = edit.row
                require(row.pageId == pageId && row.deletedAt == null) { "Expected a live same-page move" }
                require(listOf(row.dxDp, row.dyDp, row.scaleX, row.scaleY, row.anchorX, row.anchorY).all { it.isFinite() } &&
                    row.scaleX > 0f && row.scaleY > 0f) { "Invalid move transform" }
                require(edit.targetIds.isNotEmpty()) { "Move needs explicit targets" }
                val targets = edit.targetIds.toList().chunked(SQLITE_BIND_CHUNK).flatMap { ink.byIds(it) }
                require(targets.all { it.pageId == pageId }) { "Move targets must belong to this page" }
                val stored = com.vivenotes.byteink.kit.StoredInkMove(row.id, pageId, row.dxDp, row.dyDp,
                    row.scaleX, row.scaleY, row.anchorX, row.anchorY, row.points, row.enc, row.createdAt,
                    targetIds = edit.targetIds.toList())
                requireNotNull(com.vivenotes.byteink.kit.ViveInkCodec.decodeMove(stored)) { "Unreadable move path" }
                val existing = inkMoves.byIds(listOf(row.id)).singleOrNull()
                if (existing == null) {
                    if (edit.active) {
                        require(targets.size == edit.targetIds.size) { "Move target is missing" }
                        addInkMove(row, edit.targetIds)
                    }
                } else {
                    require(existing.pageId == pageId && existing.dxDp == row.dxDp && existing.dyDp == row.dyDp &&
                        existing.scaleX == row.scaleX && existing.scaleY == row.scaleY &&
                        existing.anchorX == row.anchorX && existing.anchorY == row.anchorY &&
                        existing.enc == row.enc && existing.createdAt == row.createdAt && existing.points.contentEquals(row.points) &&
                        inkMoves.targetsForMoves(listOf(row.id)).map { it.strokeId }.toSet() == edit.targetIds) {
                        "Move operation payload is immutable"
                    }
                    if ((existing.deletedAt == null) != edit.active) setInkMoveActive(row.id, edit.active)
                }
            }
        }
    }

    override suspend fun loadInk(pageId: String): InkPage {
        var generation: Long? = null
        val ink = loadedInk.load {
            db.useReaderConnection { connection -> connection.deferredTransaction {
                val page = pages.byId(pageId)
                val section = page?.let { sections.byId(it.sectionId) }
                val notebook = section?.let { notebooks.byId(it.notebookId) }
                val available = page != null && page.deletedAt == null && section?.deletedAt == null &&
                    notebook != null && notebook.deletedAt == null && notebook.closedAt == null &&
                    notebook.cloudOnlyAt == null && localMetadata.value(deferredNotebookContentKey(notebook.id)) == null
                // Read with the ink, so a reading of this ink is kept only while storage still holds it.
                generation = if (available) inkText.generation(pageId) else null
                StoredInkSnapshot(pageId, if (available) InkCacheOwner(sync.state()?.accountId, notebook.id) else null,
                    inkFor(pageId), partialErasesFor(pageId), inkMovesFor(pageId), latestInkOperationAt(pageId))
            } }
        }
        synchronized(inkGenerations) {
            val read = generation
            if (read == null) inkGenerations.remove(pageId)
            else inkGenerations[pageId] = LoadedInkGeneration(java.lang.ref.WeakReference(ink), read)
        }
        return ink
    }

    internal fun releaseLoadedInk() = loadedInk.close()

    /** Appends one stroke. Strokes are immutable, so this is the only way ink is ever written. */
    suspend fun addStroke(stroke: InkStrokeEntity): InkStrokeEntity = checkpointTransaction(listOf(stroke.pageId)) {
        clearReplaceableStarter()
        checkpointBeforeInkMutation(stroke.pageId, clock())
        inkText.invalidate(listOf(stroke.pageId))
        inkText.bumpGeneration(stroke.pageId)
        stroke.copy(seq = ink.nextSeq(stroke.pageId)).also { ink.insert(it) }
    }

    /** Appends a copied selection as one contiguous draw-order block. */
    suspend fun addStrokes(strokes: List<InkStrokeEntity>): List<InkStrokeEntity> {
        if (strokes.isEmpty()) return emptyList()
        return checkpointTransaction(listOf(strokes.first().pageId)) {
            clearReplaceableStarter()
            val pageId = strokes.first().pageId
            require(strokes.all { it.pageId == pageId }) { "copied strokes span multiple pages" }
            checkpointBeforeInkMutation(pageId, clock())
            inkText.invalidate(listOf(pageId))
            inkText.bumpGeneration(pageId)
            var sequence = ink.nextSeq(pageId)
            strokes.map { stroke -> stroke.copy(seq = sequence++).also { ink.insert(it) } }
        }
    }

    /**
     * Erases strokes by tombstone.
     *
     * Never a hard delete, for the same reason nothing else here is: a row that is gone cannot be
     * replicated, so an erase on one device would silently reappear from another.
     */
    suspend fun eraseStrokes(ids: List<String>) {
        if (ids.isEmpty()) return
        val now = clock()
        checkpointTransaction(now = now, resolvePages = { ink.pageIdsFor(ids) }) {
            clearReplaceableStarter()
            val pageIds = ink.pageIdsFor(ids)
            pageIds.forEach { checkpointBeforeInkMutation(it, now) }
            pageIds.chunked(SQLITE_BIND_CHUNK).forEach { inkText.invalidate(it) }
            pageIds.forEach { inkText.bumpGeneration(it) }
            ink.softDelete(ids, now)
        }
    }

    /** Restores stroke rows tombstoned by Draw-toolbar undo. */
    suspend fun restoreStrokes(ids: List<String>) {
        if (ids.isEmpty()) return
        val now = clock()
        checkpointTransaction(now = now, resolvePages = { ink.pageIdsFor(ids) }) {
            clearReplaceableStarter()
            val pageIds = ink.pageIdsFor(ids)
            pageIds.forEach { checkpointBeforeInkMutation(it, now) }
            pageIds.chunked(SQLITE_BIND_CHUNK).forEach { inkText.invalidate(it) }
            pageIds.forEach { inkText.bumpGeneration(it) }
            ink.restore(ids)
        }
    }

    suspend fun setInkColors(colors: Map<String, StrokeColor>) {
        if (colors.isEmpty()) return
        val now = clock()
        checkpointTransaction(now = now, resolvePages = { ink.pageIdsFor(colors.keys.toList()) }) {
            clearReplaceableStarter()
            ink.pageIdsFor(colors.keys.toList()).forEach { checkpointBeforeInkMutation(it, now) }
            colors.forEach { (id, color) -> ink.setColor(id, color.argb, color.followsTheme) }
        }
    }

    suspend fun setInkGroups(groups: Map<String, String?>) {
        if (groups.isEmpty()) return
        val now = clock()
        checkpointTransaction(now = now, resolvePages = { ink.pageIdsFor(groups.keys.toList()) }) {
            clearReplaceableStarter()
            ink.pageIdsFor(groups.keys.toList()).forEach { checkpointBeforeInkMutation(it, now) }
            groups.forEach { (id, group) -> ink.setGroup(id, group) }
        }
    }

    suspend fun partialErasesFor(pageId: String): List<InkEraseWithTargets> =
        inkErases.byPage(pageId)

    suspend fun inkMovesFor(pageId: String): List<InkMoveWithTargets> =
        inkMoves.byPage(pageId)

    /**
     * What this page's operation clock has to start above.
     *
     * Read from the tables rather than derived from the operations that were replayed, because the
     * two differ by exactly the rows that make it a clock: an undone or pulled-and-tombstoned
     * operation is not replayed and still has to be counted. Two indexed maxima over a page's
     * operations, which number in the hundreds where its strokes number in the thousands.
     */
    suspend fun latestInkOperationAt(pageId: String): Long = maxOf(
        inkErases.latestCreatedAt(pageId) ?: 0L,
        inkMoves.latestCreatedAt(pageId) ?: 0L,
    )

    /**
     * Stores a normal-eraser gesture and its target set atomically. The mask without its targets
     * would be unsafe: replaying it against every page stroke would also erase ink drawn later.
     */
    suspend fun addPartialErase(erase: InkEraseEntity, strokeIds: List<String>) {
        if (strokeIds.isEmpty()) return
        checkpointTransaction(listOf(erase.pageId)) {
            clearReplaceableStarter()
            checkpointBeforeInkMutation(erase.pageId, clock())
            inkText.invalidate(listOf(erase.pageId))
            inkText.bumpGeneration(erase.pageId)
            inkErases.insert(erase)
            inkErases.insertTargets(strokeIds.distinct().map { InkEraseTargetEntity(erase.id, it) })
        }
    }

    /**
     * Tombstones strokes the eraser has taken the last piece of, so the seven-day purge collects
     * them.
     *
     * Ink is an append-only log, so rubbing a stroke out has always added rows — the erase and its
     * targets — while the stroke kept every point it was drawn with. On a page drawn and redrawn on
     * that is most of what the database holds: two thirds of the stroke rows on the test corpus had
     * no geometry left at all. A row whose live projection set is empty draws nothing, is reachable
     * by nothing, and is not ink any more.
     *
     * [deletedAt] rather than a delete of its own, so it lands in the machinery that already exists:
     * `DeletionPurgeWorker` hard-deletes it after the recovery window, cascading its target rows;
     * [restoreRevision] un-tombstones exactly the strokes a revision names; and `InkStrokeDao.byPage`
     * stops loading it immediately, which costs nothing because it had nothing to draw.
     *
     * Never told to the server. Deadness is a conclusion rather than an edit, and every device
     * reaches it from the same replicated erases, so pushing it would be one deletion per device per
     * stroke. Worse, a peer that has not yet pulled the erase would lose ink it can still see. The
     * triggers are therefore held off. (A stroke whose insert is still queued pushes the tombstone
     * with it; that peer holds the erase too, so it draws the same page either way.)
     *
     * No checkpoint, no recognition invalidation, no starter clearing: nothing a reader could
     * observe has changed, and a revision spent on a garbage collection would evict a real one.
     */
    suspend fun collectErasedAwayStrokes(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val now = clock()
        val collected = ids.distinct()
        db.withTransaction {
            // Set and cleared inside one transaction, as the pull does, so a sync running beside
            // this can neither see the flag nor have its own cleared: SQLite serialises writers.
            sync.setApplyingRemote(true)
            ink.softDelete(collected, now)
            sync.setApplyingRemote(false)
        }
    }

    /**
     * Includes or excludes an existing erase operation from page-open replay.
     *
     * Undoing one restores every stroke it named, because [collectErasedAwayStrokes] may have
     * collected the ones it finished off and replay is about to give them their geometry back. The
     * targets it did not kill are already live, so this is a no-op for them.
     *
     * That cannot resurrect ink the *user* deleted: the canvas history is one linear ring, so a
     * delete made after this erase has to be undone before this erase can be, and a revision restore
     * drops the ring outright (`WorkspaceSession`'s revision restore).
     */
    suspend fun setPartialEraseActive(id: String, active: Boolean) {
        val now = clock()
        checkpointTransaction(now = now, resolvePages = { listOfNotNull(inkErases.pageId(id)) }) {
            clearReplaceableStarter()
            inkErases.pageId(id)?.let {
                checkpointBeforeInkMutation(it, now)
                inkText.invalidate(listOf(it))
                inkText.bumpGeneration(it)
            }
            inkErases.setDeletedAt(id, if (active) null else now)
            if (!active) {
                ink.restore(inkErases.targetsForErases(listOf(id)).map { it.strokeId })
            }
        }
    }

    /** Stores a lasso move or resize with the source rows it was allowed to transform. */
    suspend fun addInkMove(move: InkMoveEntity, strokeIds: Collection<String>) {
        if (strokeIds.isEmpty()) return
        checkpointTransaction(listOf(move.pageId)) {
            clearReplaceableStarter()
            checkpointBeforeInkMutation(move.pageId, clock())
            inkText.invalidate(listOf(move.pageId))
            inkText.bumpGeneration(move.pageId)
            inkMoves.insert(move)
            inkMoves.insertTargets(strokeIds.distinct().map { InkMoveTargetEntity(move.id, it) })
        }
    }

    /** Includes or excludes an existing lasso transform from page-open replay. */
    suspend fun setInkMoveActive(id: String, active: Boolean) {
        val now = clock()
        checkpointTransaction(now = now, resolvePages = { listOfNotNull(inkMoves.pageId(id)) }) {
            clearReplaceableStarter()
            inkMoves.pageId(id)?.let {
                checkpointBeforeInkMutation(it, now)
                inkText.invalidate(listOf(it))
                inkText.bumpGeneration(it)
            }
            inkMoves.setDeletedAt(id, if (active) null else now)
        }
    }

    // --- first run -------------------------------------------------------------------------

    /**
     * Seeds a starter notebook so the first launch is not an empty void. Only ever runs when the
     * database has no notebooks at all, so it cannot resurrect content the user deleted.
     *
     * The Welcome page is deliberately empty — [createPage] already writes `PageDoc.empty()`. A text
     * outline explaining the ribbon would put a container under the pen before the owner had drawn
     * anything and make the first gesture with a stylus a text selection.
     */
    override suspend fun seedIfEmpty() {
        if (notebooks.count() > 0) return

        val notebookId = createNotebook(Strings.my_notebook)
        val gettingStarted = createSection(notebookId, Strings.getting_started)
        createSection(notebookId, Strings.ideas)

        createPage(gettingStarted, Strings.welcome)

        // Written last: all calls above are seed construction, while any later content mutation
        // clears this marker. The UUID lets import remove only this installation's placeholder.
        localMetadata.put(LocalMetadataEntity(REPLACEABLE_STARTER_KEY, notebookId))
    }

    private suspend fun clearReplaceableStarter() {
        localMetadata.delete(REPLACEABLE_STARTER_KEY)
    }

    companion object {
        const val DELETION_RETENTION_DAYS = 7L
        const val DELETION_RETENTION_MILLIS = DELETION_RETENTION_DAYS * 24L * 60L * 60L * 1_000L

        const val REPLACEABLE_STARTER_KEY = "replaceableStarterNotebookId"

        /**
         * Prefix of the `local_metadata` key marking a notebook this device installed from a
         * `.vive` archive and has not yet pushed successfully.
         *
         * One key per notebook rather than one key holding a list: the rows are written and cleared
         * from different transactions — an import writes one, a push acknowledgement clears one —
         * and a shared list would make those two race for the whole set.
         *
         * Read by `HierarchySync` alone, to tell the two causes of a `purged` verdict apart. See
         * `HierarchySync.remapPurgedImport`.
         */
        const val IMPORTED_NOTEBOOK_KEY_PREFIX = "importedNotebook:"

        fun importedNotebookKey(notebookId: String): String =
            IMPORTED_NOTEBOOK_KEY_PREFIX + notebookId

        /**
         * Prefix of the `local_metadata` key recording where an archive's notebook ended up on this
         * device, when it could not keep the id the archive names.
         *
         * Written only by `HierarchySync.remapPurgedImport`, and permanent: the account retired the
         * archive's id, so every later import of that same file has to be told which notebook it is
         * an update of. Without it a `.vive` file whose notebook was moved would install a second
         * copy every time it was opened.
         */
        const val IMPORT_REMAP_KEY_PREFIX = "importRemap:"

        fun importRemapKey(archiveNotebookId: String): String =
            IMPORT_REMAP_KEY_PREFIX + archiveNotebookId

        /**
         * `HierarchySync.PENDING_BATCH_KEY`, repeated rather than imported — see
         * [NotesRepository.serverKnowsOf]. The two are asserted equal by the flush suite.
         */
        const val PENDING_SYNC_BATCH_KEY = "syncPendingHierarchyBatch"
        /** Coalesces the editor's 400 ms autosaves into useful checkpoints instead of near-duplicates. */
        const val REVISION_CHECKPOINT_INTERVAL_MS = 30_000L
        const val MAX_REVISIONS_PER_PAGE = 40
        private const val MAX_CHECKPOINT_PREPARATIONS = 16

        /**
         * How many ids go into one `IN (…)`.
         *
         * SQLite's default parameter limit is 999. Well under it, because a query is built from
         * these *plus* whatever else it binds.
         */
        private const val SQLITE_BIND_CHUNK = 400
    }
}

/**
 * Android's `withTransaction` in Room's multiplatform form: one immediate write transaction, which
 * every DAO call made inside [block] joins. A nested call becomes a savepoint, as it does there.
 */
internal suspend fun <R> NotesDatabase.withTransaction(block: suspend () -> R): R =
    useWriterConnection { transactor -> transactor.immediateTransaction { block() } }
