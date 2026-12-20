package com.vivenotes.workspace

import com.vivenotes.localization.Strings
import com.vivenotes.model.newTable
import com.vivenotes.model.withRowInserted
import com.vivenotes.model.withRowRemoved
import com.vivenotes.model.withColumnInserted
import com.vivenotes.model.withCellBlocks
import com.vivenotes.model.withColumnRemoved
import com.vivenotes.model.withColumnWidth
import com.vivenotes.model.withGrid
import com.vivenotes.model.withRowMinHeight
import com.vivenotes.model.ink.encloses
import com.vivenotes.model.ink.inkLassoCloses
import com.vivenotes.model.ink.InkSample
import com.vivenotes.model.ink.InkSelectionBounds

import com.vivenotes.data.ImportedPicture
import com.vivenotes.data.pagePreview
import com.vivenotes.model.Block
import com.vivenotes.model.BlockType
import com.vivenotes.model.Align
import com.vivenotes.model.Mark
import com.vivenotes.model.Outline
import com.vivenotes.model.PageDoc
import com.vivenotes.model.PageStyle
import com.vivenotes.model.ink.InkPage
import com.vivenotes.model.ink.LineType
import com.vivenotes.model.ink.ShapeCandidate
import com.vivenotes.model.ink.ShapeFit
import com.vivenotes.model.ink.ShapeKind
import com.vivenotes.model.ink.seedSegments
import com.vivenotes.model.ink.reseedAs
import com.vivenotes.model.ink.DEFAULT_SOLID_WALL_THICKNESS
import com.vivenotes.model.ink.MIN_SOLID_WALL_THICKNESS
import com.vivenotes.model.ink.MAX_SOLID_WALL_THICKNESS
import com.vivenotes.model.ink.ShapeArm
import com.vivenotes.model.ink.ShapeEnd
import com.vivenotes.model.ink.withArm
import com.vivenotes.model.ink.withEnd
import com.vivenotes.model.ink.withWaveFrequency
import com.vivenotes.model.ink.withVertex
import com.vivenotes.model.ink.withAddedVertex
import com.vivenotes.model.ink.withRemovedVertex
import com.vivenotes.model.newId
import com.vivenotes.richtext.RichTextBuffer
import com.vivenotes.richtext.TextSelection

/** Ribbon destinations shared by the desktop shell and the future real editor. */
enum class RibbonTab {
    File,
    Draw,
    Document,
    View,
    Settings;

    val label: String get() = when (this) {
        File -> Strings.file_tab
        Draw -> Strings.draw_tab
        Document -> Strings.document_tab
        View -> Strings.view_tab
        Settings -> Strings.settings_tab
    }
}

/** The user's choices for the next shape; placed shapes keep their own copy in the document. */
data class ShapeToolSettings(
    val kind: ShapeKind = ShapeKind.DEFAULT,
    val lineType: LineType = LineType.Solid,
    val borderWidth: Int = 2,
    val borderArgb: Int = 0xFF000000.toInt(),
    val fillArgb: Int? = null,
    val colorFollowsTheme: Boolean = true,
    /** Wall thickness as a percentage of the outer radius, for hollow solids. */
    val wallThickness: Int = DEFAULT_SOLID_WALL_THICKNESS,
) {
    companion object {
        const val MIN_BORDER_WIDTH = 1
        const val MAX_BORDER_WIDTH = 12
    }
}

/** Whether a page's [PageSummary.document] is its stored body or a stand-in for one. */
enum class PageContent {
    /** Not read yet: the document is an empty stand-in, shown only while the body loads. */
    Unloaded,

    /** The document is the stored body, with any edits not yet saved. */
    Loaded,

    /**
     * The stored body could not be decoded. The stand-in is never edited, so nothing can ever save
     * it over content that is merely unreadable rather than gone.
     */
    Unreadable,
}

data class ForceShapeRecognitionResult(
    val state: WorkspaceState,
    val reason: String? = null,
) {
    val converted: Boolean get() = reason == null
}

data class PageSummary(
    val id: String,
    val title: String,
    val preview: String,
    val createdLabel: String,
    val document: PageDoc,
    /** Ink snapshot loaded beside the document; platform geometry remains outside common code. */
    val ink: InkPage? = null,
    /** Storage-backed pages cannot author until their initial ink snapshot arrives. */
    val inkReady: Boolean = true,
    val content: PageContent = PageContent.Loaded,
    /** When the page last changed in storage — what the page list's "By date modified" sorts on. */
    val updatedAt: Long = 0L,
    /** [updatedAt] as the page list shows it: "Just now", "5 min ago", a time, or a date. */
    val updatedLabel: String = "",
) {
    val body: String get() = document.outlines.filterIsInstance<Outline.Text>()
        .firstOrNull()?.blocks?.joinToString("\n") { it.text }.orEmpty()

    /** Only a body that was actually read may change: an edit to a stand-in would be saved over it. */
    val editable: Boolean get() = content == PageContent.Loaded
}

internal fun PageSummary.withDocument(next: PageDoc, refreshPreview: Boolean = true): PageSummary =
    copy(document = next, preview = if (refreshPreview) pagePreview(next) else preview)

/**
 * Structural history changes containers, while edits made later to surviving text stay intact. The
 * page's style is not structural either: undoing a move must not also undo a ruling chosen since.
 */
private fun PageDoc.withCurrentTextFrom(current: PageDoc): PageDoc {
    val liveBlocks = current.outlines.filterIsInstance<Outline.Text>().associate { it.id to it.blocks }
    val liveCells = current.outlines.filterIsInstance<Outline.Table>().flatMap { it.rows }.flatMap { it.cells }.associate { it.id to it.blocks }
    return copy(style = current.style, outlines = outlines.map { outline ->
        if (outline is Outline.Text) outline.copy(blocks = liveBlocks[outline.id] ?: outline.blocks)
        else if (outline is Outline.Table) outline.withCellBlocks(liveCells) else outline
    })
}

private fun PageDoc.textContainer(id: String): Outline.Text? = textIndex[id]

private fun textDocument(body: String): PageDoc {
    val text = Outline.Text.empty(y = com.vivenotes.model.PageStyle.TITLE_BAND_DP)
    return PageDoc(outlines = listOf(text.copy(blocks = body.split('\n').map(Block::of))))
}

data class SectionSummary(
    val id: String,
    val name: String,
    val colorArgb: Int,
    val pages: List<PageSummary>,
) {
    private val positions by lazy(LazyThreadSafetyMode.PUBLICATION) {
        buildMap { pages.forEachIndexed { index, page -> if (page.id !in this) put(page.id, index) } }
    }
    internal fun pagePosition(id: String): Int? = positions[id]
}

data class NotebookSummary(
    val id: String,
    val name: String,
    val colorArgb: Int,
    val sections: List<SectionSummary>,
    /** Whether the notebook pane lists its sections under it (Android's rail disclosure). */
    val expanded: Boolean = true,
)

/**
 * Immutable state for the workspace window.
 *
 * Independent of Room and of where notes are stored: `WorkspaceSession` fills it from storage and
 * writes its edits back, and tests build it directly.
 */
data class WorkspaceState(
    val notebooks: List<NotebookSummary>,
    val selectedNotebookId: String,
    val selectedSectionId: String,
    val selectedPageId: String,
    /** Document first: the app opens ready for writing. */
    val activeTab: RibbonTab = RibbonTab.Document,
    /** The notebook pane: the top bar's navigation button, a swipe left across it, its divider. */
    val navigationVisible: Boolean = true,
    /** The page list: a swipe left across it or its divider; independent of the notebook pane. */
    val pageListVisible: Boolean = true,
    val notebookPaneWidth: Float = 232f,
    val pagePaneWidth: Float = 260f,
    val editorSelection: TextSelection = TextSelection(0),
    val typingMarks: Set<Mark> = emptySet(),
    val editorDefaults: EditorDefaults = EditorDefaults(),
    val nextFontFamily: String? = null,
    val nextFontSize: Int? = null,
    val editorComposition: TextSelection? = null,
    val textToolArmed: Boolean = false,
    val objectLassoArmed: Boolean = false,
    val shapeToolArmed: Boolean = false,
    val inkTool: InkTool? = null,
    val inkSettings: InkSettings = InkSettings(),
    /** Settings → Shape recognition: whether and which kinds a held ink stroke may become. */
    val recognitionSettings: ShapeRecognitionSettings = ShapeRecognitionSettings.Default,
    val activePenIndex: Int = 0,
    val drawPlacement: DrawPlacementTool? = null,
    val pendingEquation: PendingDrawEquation? = null,
    val rulerVisible: Boolean = false,
    /**
     * Read mode (Android f4f5868): the page only scrolls and zooms. Nothing on it can be drawn on,
     * typed into, selected or moved until the header's toggle is pressed again.
     *
     * Transient like [inkTool], so the app always reopens writable. Picking up a tool does not leave
     * it, because a stylus button picks up tools too and a stray press must not unlock the page.
     */
    val readMode: Boolean = false,
    val eraserMode: com.vivenotes.data.EraserMode = com.vivenotes.data.EraserMode.Normal,
    val pendingInkEdits: List<com.vivenotes.data.PendingInkEdit> = emptyList(),
    val shapeSettings: ShapeToolSettings = ShapeToolSettings(),
    val focusedTextOutlineId: String? = null,
    val selectedTextOutlineIds: Set<String> = emptySet(),
    val selectedObjectIds: Set<String> = emptySet(),
    val selectedInk: com.vivenotes.model.ink.InkSelection? = null,
    val canvasClipboard: CanvasClipboard = CanvasClipboard(),
    /** Text last copied from a text box, with its formatting — see [pasteText]. */
    val textClipboard: TextClipboard? = null,
    /** Undo history: objects, ink and text alike, the most recent step last. */
    val structuralUndo: List<StructuralSnapshot> = emptyList(),
    val structuralRedo: List<StructuralSnapshot> = emptyList(),
    /** Typing the last text step may still take in — see [TypingRun]. */
    val typingRun: TypingRun? = null,
    /** Why the last read or write of notes storage failed, until one succeeds again. */
    val storageError: String? = null,
    val graphError: String? = null,
    /** The File tab's `.vive` export or import, while it runs and until its result is dismissed. */
    val notebookTransfer: NotebookTransferState = NotebookTransferState(),
    val filePane: FilePaneState = FilePaneState(),
    val wordSelections: WordSelections? = null,
) {
    val selectedNotebook: NotebookSummary? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        notebooks.firstOrNull { it.id == selectedNotebookId }
    }

    val selectedSection: SectionSummary? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        notebooks.asSequence()
            .flatMap { it.sections.asSequence() }
            .firstOrNull { it.id == selectedSectionId }
    }

    val selectedPage: PageSummary? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        selectedSection?.let { section -> section.pagePosition(selectedPageId)?.let { section.pages[it] } }
    }

    /** The selected page, when its document may be changed; every edit goes through this. */
    private val editablePage: PageSummary?
        get() = selectedPage?.takeIf { it.editable }

    /**
     * The text box being edited, or null when none is. Text commands act on this box and nothing
     * else: with no box focused there is nothing for Bold or a list to apply to.
     */
    val focusedTextOutline: Outline.Text? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        focusedTextOutlineId?.let { id ->
            selectedPage?.document?.textContainer(id)
        }
    }

    /** The page's first text box: the one [PageSummary.body] reads and [updateSelectedPage] writes. */
    val bodyTextOutline: Outline.Text?
        get() = selectedPage?.document?.outlines?.firstOrNull { it is Outline.Text } as? Outline.Text

    /** The focused text box as an editing buffer; null — and the text commands disabled — without one. */
    val richText: RichTextBuffer? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        focusedTextOutline?.let { textBuffer(it.blocks, editorSelection, typingMarks) }
    }

    /** [blocks] as an editing buffer that writes in this device's default font and size where nothing else decides one. */
    internal fun textBuffer(
        blocks: List<Block>,
        selection: TextSelection = TextSelection(0),
        typingMarks: Set<Mark> = emptySet(),
    ): RichTextBuffer = RichTextBuffer(blocks, selection, typingMarks, defaultMarks = editorDefaults.textMarks())

    val fontFamilyChoice: String get() = if (richText != null)
        selectedTextMarks.filterIsInstance<Mark.FontFamily>().firstOrNull()?.name ?: "sans-serif"
    else nextFontFamily ?: editorDefaults.fontFamily
    val fontSizeChoice: Int get() = if (richText != null)
        selectedTextMarks.filterIsInstance<Mark.FontSize>().firstOrNull()?.sp ?: 15
    else nextFontSize ?: editorDefaults.fontSize

    /** With no editor open, a font choice arms only the next newly placed text box. */
    fun chooseFontFamily(family: String): WorkspaceState =
        if (selectedPage?.editable != true || family !in EditorDefaults.SUPPORTED_FONTS) this
        else if (richText != null) setSelectedMark(Mark.FontFamily(family))
        else copy(nextFontFamily = family)

    fun chooseFontSize(size: Int): WorkspaceState =
        if (selectedPage?.editable != true || size !in EditorDefaults.SUPPORTED_SIZES) this
        else if (richText != null) setSelectedMark(Mark.FontSize(size))
        else copy(nextFontSize = size)

    /**
     * New defaults take effect at once, in the box being edited too: a caret with no text to write
     * like (an empty box or paragraph) was going to write in the old default, and writes in the new
     * one now. A font or size chosen for it, which differs from the old default, stays.
     */
    fun setEditorDefaults(defaults: EditorDefaults): WorkspaceState {
        val next = copy(editorDefaults = defaults.normalized())
        val caret = richText?.takeIf { it.selection.collapsed && it.currentBlock.editorText.isEmpty() }
            ?: return next
        val old = editorDefaults.textMarks()
        val new = next.editorDefaults.textMarks()
        return next.copy(typingMarks = caret.typingMarks.mapTo(mutableSetOf()) { mark ->
            if (mark in old) new.firstOrNull { it::class == mark::class } ?: mark else mark
        })
    }

    fun richTextFor(id: String): RichTextBuffer? =
        selectedPage?.document?.textContainer(id)?.let {
                textBuffer(it.blocks, if (id == focusedTextOutlineId) editorSelection else TextSelection(0),
                    if (id == focusedTextOutlineId) typingMarks else emptySet())
            }

    fun toggleTextTool(): WorkspaceState = discardEmptyFocusedTextBox().copy(
        inkTool = null, drawPlacement = null, pendingEquation = null,
        textToolArmed = !textToolArmed,
        objectLassoArmed = false,
        shapeToolArmed = false,
        selectedTextOutlineIds = emptySet(),
        selectedObjectIds = emptySet(), selectedInk = null,
    )

    fun toggleObjectLasso(): WorkspaceState = discardEmptyFocusedTextBox().copy(
        inkTool = null, drawPlacement = null, pendingEquation = null,
        objectLassoArmed = !objectLassoArmed,
        textToolArmed = false,
        shapeToolArmed = false,
        selectedTextOutlineIds = emptySet(),
        selectedObjectIds = emptySet(), selectedInk = null,
    )

    /** Escape and the Select command return to the ordinary mouse pointer. */
    fun selectPointer(): WorkspaceState = discardEmptyFocusedTextBox().copy(
        wordSelections = null,
        inkTool = null, drawPlacement = null, pendingEquation = null,
        textToolArmed = false,
        objectLassoArmed = false,
        shapeToolArmed = false,
        focusedTextOutlineId = null,
        selectedTextOutlineIds = emptySet(),
        selectedObjectIds = emptySet(), selectedInk = null,
        editorComposition = null,
    )

    fun selectRibbonTab(tab: RibbonTab): WorkspaceState =
        if (tab == RibbonTab.Document && focusedTextOutline != null) copy(activeTab = tab,
            inkTool = null, drawPlacement = null, pendingEquation = null, shapeToolArmed = false,
            objectLassoArmed = false, textToolArmed = false, selectedInk = null,
            selectedObjectIds = emptySet(), selectedTextOutlineIds = emptySet())
        else selectPointer().copy(activeTab = tab)

    fun toggleShapeTool(): WorkspaceState = discardEmptyFocusedTextBox().copy(
        inkTool = null, drawPlacement = null, pendingEquation = null,
        shapeToolArmed = !shapeToolArmed,
        textToolArmed = false,
        objectLassoArmed = false,
        focusedTextOutlineId = null,
        selectedTextOutlineIds = emptySet(),
        selectedObjectIds = emptySet(), selectedInk = null,
    )

    fun toggleInkTool(tool: InkTool): WorkspaceState {
        if (editablePage?.inkReady != true || notebookTransfer.running || filePane.busy) return this
        return selectPointer().copy(inkTool = tool.takeUnless { inkTool == tool })
    }

    fun selectInkTool(tool: InkTool, penIndex: Int = activePenIndex): WorkspaceState {
        if (editablePage?.inkReady != true || notebookTransfer.running || filePane.busy) return this
        return selectPointer().copy(inkTool = tool, activePenIndex = penIndex.coerceIn(0, 2))
    }

    fun selectDrawPlacement(tool: DrawPlacementTool): WorkspaceState =
        if (editablePage == null || notebookTransfer.running || filePane.busy) this else selectPointer().copy(drawPlacement = tool)

    fun armEquation(equation: PendingDrawEquation): WorkspaceState {
        if (editablePage == null || equation.latex.isBlank() || !equation.width.isFinite() || !equation.height.isFinite()) return this
        return selectDrawPlacement(DrawPlacementTool.Equation).copy(pendingEquation = equation)
    }

    fun placeDrawObject(x: Float, y: Float): WorkspaceState {
        val page = editablePage ?: return this
        if (y < page.document.style.titleFloor || !x.isFinite() || !y.isFinite() || x < 0f) return this
        val outline = when (drawPlacement) {
            DrawPlacementTool.Table -> inkSettings.table.normalized().let { t -> newTable(t.columns, t.rows, x, y,
                headerRow = t.headerRow, headerColumn = t.headerColumn, borderArgb = t.borderArgb,
                borderFollowsTheme = t.colorFollowsTheme, borderWidth = t.borderWidth.toFloat(), fillArgb = t.fillArgb, inkOnly = t.inkOnly) }
            DrawPlacementTool.Equation -> pendingEquation?.let { e -> Outline.Equation(newId(), x, y,
                e.width.coerceAtLeast(Outline.Equation.MIN_SIZE), e.height.coerceAtLeast(Outline.Equation.MIN_SIZE), e.latex) }
            else -> null
        } ?: return this
        return editOutlines { it + outline }.selectPointer().copy(selectedObjectIds = setOf(outline.id))
    }

    fun updateTableCell(id: String, row: Int, column: Int, text: String): WorkspaceState = editOutlines(recordHistory = false) { outlines ->
        outlines.map { outline -> if (outline is Outline.Table && outline.id == id && !outline.inkOnly && outline.lockGroup == null)
            outline.copy(rows = outline.rows.mapIndexed { r, value -> if (r != row) value else value.copy(
                cells = value.cells.mapIndexed { c, cell -> if (c != column) cell else cell.copy(blocks = listOf(Block.of(text))) }) })
            else outline }
    }

    fun editTable(edit: TableEdit): WorkspaceState {
        val recordHistory = when (edit) {
            is TableEdit.ColumnWidth -> edit.recordHistory
            is TableEdit.RowMinHeight -> edit.recordHistory
            is TableEdit.Grid -> edit.recordHistory
            else -> true
        }
        val edited = applyTableEdit(edit, recordHistory)
        // The cell being typed in went with its row or column: the caret takes the cell now in its place.
        val focused = focusedTextOutlineId ?: return edited
        if (edited.selectedPage?.document?.textContainer(focused) != null) return edited
        val (row, column) = editedTable(focused)?.locate(focused) ?: return edited
        val left = edited.copy(focusedTextOutlineId = null, editorSelection = TextSelection(0), wordSelections = null,
            typingMarks = emptySet(), editorComposition = null, typingRun = null)
        val table = left.selectedPage?.document?.outlines?.firstOrNull { it.id == edit.tableId } as? Outline.Table
        val heir = table?.rows?.getOrNull(row.coerceAtMost(table.rowCount - 1))?.cells
            ?.getOrNull(column.coerceAtMost(table.columnCount - 1))
        return if (heir == null) left else left.focusTextBox(heir.id)
    }

    private fun applyTableEdit(edit: TableEdit, recordHistory: Boolean): WorkspaceState {
        return editOutlines(recordHistory) { outlines -> outlines.map { outline ->
            if (outline !is Outline.Table || outline.id != edit.tableId) outline else when (edit) {
                is TableEdit.InsertRow -> outline.withRowInserted(edit.at)
                is TableEdit.DeleteRow -> outline.withRowRemoved(edit.at)
                is TableEdit.InsertColumn -> outline.withColumnInserted(edit.at)
                is TableEdit.DeleteColumn -> outline.withColumnRemoved(edit.at)
                is TableEdit.ColumnWidth ->
                    if (outline.lockGroup == null) outline.withColumnWidth(edit.column, edit.width) else outline
                is TableEdit.RowMinHeight ->
                    if (outline.lockGroup == null) outline.withRowMinHeight(edit.row, edit.minHeight) else outline
                is TableEdit.Grid ->
                    if (outline.lockGroup == null) outline.withGrid(edit.columns, edit.rowFloors) else outline
                is TableEdit.BorderWidth -> outline.copy(borderWidth = edit.width.coerceIn(
                    TableToolSettings.MIN_BORDER_WIDTH, TableToolSettings.MAX_BORDER_WIDTH).toFloat())
                is TableEdit.Fill -> outline.copy(fillArgb = edit.argb)
                is TableEdit.HeaderRow -> outline.copy(headerRow = edit.on)
                is TableEdit.HeaderColumn -> outline.copy(headerColumn = edit.on)
            }
        } }
    }

    fun updateSelectedEquation(latex: String, width: Float, height: Float): WorkspaceState {
        if (latex.isBlank() || !width.isFinite() || !height.isFinite()) return this
        return editOutlines { outlines ->
            outlines.map { if (it is Outline.Equation && it.id in selectedObjectIds && it.lockGroup == null)
                it.copy(latex = latex, width = width.coerceAtLeast(8f), height = height.coerceAtLeast(8f)) else it }
        }
    }

    fun applySpaceInsertion(insertion: com.vivenotes.ui.ribbon.draw.SpaceInsertion): WorkspaceState {
        val page = editablePage ?: return this
        if (drawPlacement != DrawPlacementTool.InsertSpace || !page.inkReady || notebookTransfer.running || filePane.busy ||
            page.id != insertion.pageId || page.document !== insertion.document || page.ink !== insertion.ink) return this
        val ids = insertion.outlineIds
        val change = insertion.change
        if (change != null) return copy(selectedInk = change.source,
            selectedTextOutlineIds = page.document.outlines.filterIsInstance<Outline.Text>().filter { it.id in ids }.map { it.id }.toSet(),
            selectedObjectIds = page.document.outlines.filter { it.id in ids && it.isPrimeObject() }.map { it.id }.toSet())
            .applyInkSelectionChange(change).clearCanvasFocus()
        return editOutlines { outlines -> outlines.map { outline ->
            if (outline.id !in ids || (outline.isPrimeObject() && outline.lockGroup != null)) outline else if (outline is Outline.Text)
                outline.copy(x = outline.x + insertion.cut.dx, y = outline.y + insertion.cut.dy)
            else outline.movedBy(insertion.cut.dx, insertion.cut.dy)
        } }.clearCanvasFocus()
    }

    fun toggleRuler(): WorkspaceState = copy(rulerVisible = !rulerVisible)

    /**
     * Into or out of [readMode]. What was in progress is put away on the way in rather than left
     * frozen: a caret nothing can type into, or a selection whose handles nothing can reach.
     */
    fun toggleReadMode(): WorkspaceState =
        if (readMode) copy(readMode = false) else clearCanvasFocus().copy(readMode = true)

    fun setEraserMode(mode: com.vivenotes.data.EraserMode): WorkspaceState =
        copy(eraserMode = mode, inkSettings = inkSettings.copy(eraser = inkSettings.eraser.copy(mode = mode)))

    fun setInkSettings(settings: InkSettings): WorkspaceState {
        val normalized = settings.normalized()
        return copy(inkSettings = normalized, eraserMode = normalized.eraser.mode)
    }

    fun setRecognitionSettings(settings: ShapeRecognitionSettings): WorkspaceState =
        copy(recognitionSettings = settings.normalized())

    fun selectInkAt(x: Float, y: Float): WorkspaceState {
        val ink = selectedPage?.ink ?: return this
        val selection = ink.geometry?.selectAt(ink, x, y) ?: return this
        return selectInk(selection)
    }

    fun selectInk(selection: com.vivenotes.model.ink.InkSelection): WorkspaceState =
        if (selection.page !== selectedPage?.ink || inkTool != null || textToolArmed || shapeToolArmed) this
        else clearCanvasFocus().copy(selectedInk = selection).expandSelectionGroups()

    fun applyInkSelectionChange(change: com.vivenotes.model.ink.InkSelectionChange, deleteOutlines: Boolean = false,
                                recolorOutlinesArgb: Int? = null, recolorFollowsTheme: Boolean = false): WorkspaceState {
        val page = editablePage ?: return this
        if (!page.inkReady || notebookTransfer.running || filePane.busy || change.edits.isEmpty() ||
            change.source !== selectedInk || page.ink !== change.before || change.after.pageId != page.id) return this
        val document = page.document.copy(outlines = page.document.outlines.mapNotNull { outline ->
            if (outline.id !in selectedObjectIds && outline.id !in selectedTextOutlineIds) outline
            else if (deleteOutlines) null
            else if (recolorOutlinesArgb != null) outline.recolored(recolorOutlinesArgb, recolorFollowsTheme)
            else if (outline is Outline.Text) outline.copy(x = (outline.x + change.dx).coerceAtLeast(0f),
                y = (outline.y + change.dy).coerceAtLeast(0f))
            else if (outline.lockGroup != null) outline
            else outline.movedBy(change.dx, change.dy)
        })
        val history = InkHistoryChange(change.before, change.after, change.undo, change.redo,
            document.takeIf { it != page.document })
        return updatePage(page.id) { it.withDocument(document).copy(ink = change.after) }.copy(
            selectedInk = change.selection,
            selectedObjectIds = if (deleteOutlines) emptySet() else selectedObjectIds,
            selectedTextOutlineIds = if (deleteOutlines) emptySet() else selectedTextOutlineIds,
            pendingInkEdits = pendingInkEdits.queueInk(change.edits.map { com.vivenotes.data.PendingInkEdit(newId(), page.id, it) }),
            structuralUndo = (structuralUndo + StructuralSnapshot(page.id, page.document, history)).takeLast(100),
            structuralRedo = emptyList(),
        )
    }

    fun deleteSelectedObjects(): WorkspaceState {
        val ink = selectedInk ?: return deleteSelectedOutlines()
        val change = ink.delete() ?: return this
        return applyInkSelectionChange(change, deleteOutlines = true)
    }

    val inkOnlySelection: Boolean get() = selectedInk != null && selectedObjectIds.isEmpty() && selectedTextOutlineIds.isEmpty()

    /**
     * Android's `CanvasSelection.isInkAndLines`, the Math toolkit's gate: ink, plus at most the shapes
     * that are strokes in all but storage, the line and the arrow ([ShapeKind.hasEnds]). A fraction
     * bar drawn with the Line tool belongs to the formula it sits in. Ink is still required, and an
     * id the page no longer has fails rather than being skipped.
     */
    val inkAndLinesSelection: Boolean get() {
        val ink = selectedInk ?: return false
        if (ink.targetIds.isEmpty() || selectedTextOutlineIds.isNotEmpty()) return false
        val outlines = selectedPage?.document?.outlines.orEmpty()
        return selectedObjectIds.all { id -> (outlines.firstOrNull { it.id == id } as? Outline.Shape)?.kind?.hasEnds == true }
    }

    /** The lines and arrows [inkAndLinesSelection] admits, in page order: drawn into the recognition image. */
    val selectedFormulaLines: List<Outline.Shape> get() = selectedPage?.document?.outlines.orEmpty()
        .filterIsInstance<Outline.Shape>().filter { it.id in selectedObjectIds && it.kind.hasEnds }

    fun toggleInkGroup(): WorkspaceState {
        if (!inkOnlySelection) return this
        val selection = selectedInk ?: return this
        val change = (if (selection.isGrouped) selection.ungroup() else selection.group()) ?: return this
        return applyInkGrouping(change)
    }

    fun applyInkGrouping(change: com.vivenotes.model.ink.InkSelectionChange): WorkspaceState =
        if (!inkOnlySelection) this else applyInkSelectionChange(change)

    /** The renderer supplies the same immutable snapshot it just displayed. */
    fun applyInkEdit(edit: com.vivenotes.data.InkEdit, rendered: InkPage): WorkspaceState {
        val page = editablePage ?: return this
        if (page.id != rendered.pageId || inkTool == null || !page.inkReady || notebookTransfer.running || filePane.busy) return this
        if (edit is com.vivenotes.data.InkEdit.AddStroke && edit.row.pageId != page.id) return this
        if (edit is com.vivenotes.data.InkEdit.EraseStrokes && edit.ids.isEmpty()) return this
        if (edit is com.vivenotes.data.InkEdit.RestoreStrokes || edit is com.vivenotes.data.InkEdit.Move) return this
        if (edit is com.vivenotes.data.InkEdit.PartialErase &&
            (edit.row.pageId != page.id || edit.targetIds.isEmpty() || !edit.active)) return this
        val before = page.ink ?: InkPage(page.id, emptyList())
        val inverse = when (edit) {
            is com.vivenotes.data.InkEdit.AddStroke -> com.vivenotes.data.InkEdit.EraseStrokes(setOf(edit.row.id))
            is com.vivenotes.data.InkEdit.EraseStrokes -> com.vivenotes.data.InkEdit.RestoreStrokes(edit.ids, before)
            is com.vivenotes.data.InkEdit.PartialErase -> edit.copy(active = false)
            is com.vivenotes.data.InkEdit.RestoreStrokes, is com.vivenotes.data.InkEdit.Move,
            is com.vivenotes.data.InkEdit.SetStrokeColors, is com.vivenotes.data.InkEdit.SetStrokeGroups,
            is com.vivenotes.data.InkEdit.Batch -> return this
        }
        val redo = if (edit is com.vivenotes.data.InkEdit.AddStroke)
            com.vivenotes.data.InkEdit.RestoreStrokes(setOf(edit.row.id), rendered) else edit
        return updatePage(page.id) { it.copy(ink = rendered) }.copy(
            pendingInkEdits = pendingInkEdits.queueInk(com.vivenotes.data.PendingInkEdit(newId(), page.id, edit)),
            structuralUndo = (structuralUndo + StructuralSnapshot(page.id, page.document,
                InkHistoryChange(before, rendered, listOf(inverse), listOf(redo)))).takeLast(100),
            structuralRedo = emptyList(),
        )
    }

    fun setShapeSettings(settings: ShapeToolSettings): WorkspaceState = copy(shapeSettings = settings.copy(
        borderWidth = settings.borderWidth.coerceIn(ShapeToolSettings.MIN_BORDER_WIDTH,
            ShapeToolSettings.MAX_BORDER_WIDTH),
        wallThickness = settings.wallThickness.coerceIn(MIN_SOLID_WALL_THICKNESS, MAX_SOLID_WALL_THICKNESS),
    ))

    /** A tap uses the Android default box; a drag preserves its direction for lines and arrows. */
    fun createShape(startX: Float, startY: Float, endX: Float = startX + Outline.Shape.DEFAULT_WIDTH,
                    endY: Float = startY + Outline.Shape.DEFAULT_HEIGHT): WorkspaceState {
        val page = editablePage ?: return this
        if (!shapeToolArmed || startY < page.document.style.titleFloor) return this
        val settings = shapeSettings
        val shape = Outline.Shape(
            id = newId(), kind = settings.kind,
            segments = seedSegments(settings.kind, startX, startY, endX, endY,
                wallThickness = settings.wallThickness, nextId = ::newId),
            borderArgb = settings.borderArgb, borderFollowsTheme = settings.colorFollowsTheme,
            borderWidth = settings.borderWidth.toFloat(), lineType = settings.lineType,
            fillArgb = settings.fillArgb.takeUnless {
                settings.kind.isCurvePath || settings.kind == ShapeKind.Line || settings.kind == ShapeKind.Arrow
            },
        ).withRecomputedBounds()
        return editOutlines { it + shape }.copy(selectedObjectIds = setOf(shape.id),
            selectedTextOutlineIds = emptySet(), focusedTextOutlineId = null, wordSelections = null)
    }

    fun createStraightLine(line: com.vivenotes.model.ink.StraightLine, pen: InkPenSettings): WorkspaceState {
        val page = editablePage ?: return this
        if (inkTool != InkTool.Pen || minOf(line.startY, line.endY) < page.document.style.titleFloor ||
            listOf(line.startX, line.startY, line.endX, line.endY).any { !it.isFinite() || it < 0f }) return this
        val settings = pen.normalized()
        val shape = Outline.Shape(id = newId(), kind = ShapeKind.Line,
            segments = seedSegments(ShapeKind.Line, line.startX, line.startY, line.endX, line.endY, nextId = ::newId),
            borderArgb = settings.colorArgb, borderFollowsTheme = settings.colorFollowsTheme,
            borderWidth = settings.sizeDp, lineType = settings.lineType).withRecomputedBounds()
        return editOutlines { it + shape }
    }

    /** A shape recognized while the pen stroke is still held, before any raw ink was persisted. */
    fun createRecognizedShape(candidate: ShapeCandidate, pen: InkPenSettings): WorkspaceState {
        if (inkTool != InkTool.Pen) return this
        val shape = buildRecognizedShape(candidate, pen) ?: return this
        return editOutlines { it + shape }.copy(
            selectedObjectIds = setOf(shape.id),
            selectedTextOutlineIds = emptySet(),
            focusedTextOutlineId = null,
            wordSelections = null,
        )
    }

    /**
     * Replaces selected shapes with another variant of the same recognition family, keeping their
     * place, style and lock. A variant change is a geometry replacement, not an in-place restyle.
     */
    fun setSelectedShapeKind(kind: ShapeKind): WorkspaceState = editOutlines { outlines ->
        outlines.map { outline ->
            if (outline.id !in selectedObjectIds || outline !is Outline.Shape ||
                outline.lockGroup != null ||
                kind !in shapeVariants(outline.kind)) outline
            else outline.reseedAs(kind, nextId = ::newId)
        }
    }

    /**
     * Converts a stroke the user already drew. "Force" ignores the automatic switch and the
     * per-kind settings: the user asked for this stroke to become a shape now. Deleting the ink and
     * placing the shape share one undo step, so neither can be left behind on its own.
     */
    fun forceShapeRecognition(selection: com.vivenotes.model.ink.InkSelection): ForceShapeRecognitionResult {
        val page = editablePage ?: return failure(Strings.shape_recognition_failed_no_selection)
        if (!page.inkReady || notebookTransfer.running || filePane.busy ||
            selectedInk !== selection || page.ink !== selection.page) return failure(Strings.shape_recognition_failed_no_selection)
        val points = selection.recognitionPoints() ?: return failure(Strings.shape_recognition_failed_multiple_strokes)
        val candidate = ShapeFit.classify(points) ?: return failure(Strings.shape_recognition_failed_not_recognized)
        val base = inkSettings.pen(activePenIndex).normalized()
        val selectedStrokes = selection.page.strokes.filter { it.id in selection.targetIds }
        val size = selectedStrokes.map { it.sizeDp }.distinct().singleOrNull()
            ?.takeIf { it.isFinite() }?.coerceIn(InkPenSettings.MIN_SIZE, InkPenSettings.MAX_SIZE)
        val color = selection.colorArgb
        val pen = base.copy(
            sizeDp = size ?: base.sizeDp,
            colorArgb = color?.let { it or 0xff000000.toInt() } ?: base.colorArgb,
            colorFollowsTheme = color?.let { selection.colorFollowsTheme } ?: base.colorFollowsTheme,
        )
        val shape = buildRecognizedShape(candidate, pen) ?: return failure(Strings.shape_recognition_failed_invalid_position)
        val change = selection.delete() ?: return failure(Strings.shape_recognition_failed_no_selection)
        val document = page.document.copy(outlines = page.document.outlines + shape)
        val history = InkHistoryChange(page.ink, change.after, change.undo, change.redo, document)
        val next = updatePage(page.id) { it.withDocument(document).copy(ink = change.after) }.copy(
            selectedInk = null,
            selectedObjectIds = setOf(shape.id),
            selectedTextOutlineIds = emptySet(),
            focusedTextOutlineId = null,
            wordSelections = null,
            pendingInkEdits = pendingInkEdits.queueInk(change.edits.map { com.vivenotes.data.PendingInkEdit(newId(), page.id, it) }),
            structuralUndo = (structuralUndo + StructuralSnapshot(page.id, page.document, history)).takeLast(100),
            structuralRedo = emptyList(),
        )
        return ForceShapeRecognitionResult(next)
    }

    private fun failure(reason: String) = ForceShapeRecognitionResult(this, reason)

    private fun buildRecognizedShape(candidate: ShapeCandidate, pen: InkPenSettings): Outline.Shape? {
        val floor = editablePage?.document?.style?.titleFloor ?: return null
        if (listOf(candidate.left, candidate.top, candidate.right, candidate.bottom,
                candidate.startX, candidate.startY, candidate.endX, candidate.endY)
                .any { !it.isFinite() || it < 0f } ||
            minOf(candidate.top, candidate.startY, candidate.endY, candidate.bottom) < floor) return null
        val settings = pen.normalized()
        val keepDirection = candidate.kind == ShapeKind.Line || candidate.kind == ShapeKind.Arrow
        val drawnCorners = candidate.vertices?.takeIf { it.size >= 3 }
        val segments = if (drawnCorners != null && candidate.kind == ShapeKind.Curve) {
            com.vivenotes.model.ink.seedCurve(drawnCorners, ::newId)
        } else if (drawnCorners != null) {
            // Keep drawn/matched corners so recognition preserves orientation and drawn shape.
            val closed = !candidate.kind.isCurvePath
            val count = if (closed) drawnCorners.size else (drawnCorners.size - 1).coerceAtLeast(0)
            (0 until count).map { index ->
                val from = drawnCorners[index]
                val to = if (closed) drawnCorners[(index + 1) % drawnCorners.size] else drawnCorners[index + 1]
                com.vivenotes.model.ink.ShapeSegment.straight(
                    newId(), from.first, from.second, to.first, to.second,
                )
            }
        } else if (candidate.kind.isWave) {
            com.vivenotes.model.ink.seedWave(candidate.kind, candidate.left, candidate.top, candidate.right, candidate.bottom,
                ::newId, candidate.waveFrequency)
        } else {
            seedSegments(
                candidate.kind,
                if (keepDirection) candidate.startX else candidate.left,
                if (keepDirection) candidate.startY else candidate.top,
                if (keepDirection) candidate.endX else candidate.right,
                if (keepDirection) candidate.endY else candidate.bottom,
                wallThickness = shapeSettings.wallThickness,
                nextId = ::newId,
            )
        }
        return Outline.Shape(
            id = newId(), kind = candidate.kind,
            segments = segments,
            waveFrequency = if (candidate.kind.isWave) candidate.waveFrequency else 1,
            borderArgb = settings.colorArgb,
            borderFollowsTheme = settings.colorFollowsTheme,
            borderWidth = settings.sizeDp,
            lineType = settings.lineType,
            fillArgb = null,
        ).withRecomputedBounds()
    }

    fun setSelectedShapeLineType(type: LineType): WorkspaceState = editOutlines { outlines ->
        outlines.map { if (it.id in selectedObjectIds && it is Outline.Shape) it.copy(lineType = type) else it }
    }

    fun setSelectedShapeBorderWidth(width: Int): WorkspaceState = editOutlines { outlines ->
        outlines.map { if (it.id in selectedObjectIds && it is Outline.Shape)
            it.copy(borderWidth = width.coerceIn(ShapeToolSettings.MIN_BORDER_WIDTH,
                ShapeToolSettings.MAX_BORDER_WIDTH).toFloat()) else it }
    }

    fun setSelectedShapeFill(argb: Int?): WorkspaceState = editOutlines { outlines ->
        outlines.map { if (it.id in selectedObjectIds && it is Outline.Shape &&
            !it.kind.isCurvePath && it.kind !in setOf(ShapeKind.Line, ShapeKind.Arrow)) it.copy(fillArgb = argb) else it }
    }

    fun moveShapeEnd(id: String, atEnd: Boolean, x: Float, y: Float,
                     recordHistory: Boolean = true): WorkspaceState =
        editOutlines(recordHistory) { outlines -> outlines.map { outline ->
            if (outline.id == id && outline is Outline.Shape && outline.lockGroup == null)
                outline.withEnd(ShapeEnd(atEnd, x, y), x, y) else outline
        } }

    fun moveShapeArm(id: String, arm: ShapeArm, along: Float,
                     recordHistory: Boolean = true): WorkspaceState =
        editOutlines(recordHistory) { outlines -> outlines.map { outline ->
            if (outline.id == id && outline is Outline.Shape && outline.lockGroup == null)
                outline.withArm(arm, along) else outline
        } }

    /** Rebuilds a selected wave at [frequency] full periods, keeping its box and style. */
    fun setWaveFrequency(id: String, frequency: Int): WorkspaceState =
        editOutlines { outlines -> outlines.map { outline ->
            if (outline.id == id && outline is Outline.Shape && outline.kind.isWave && outline.lockGroup == null)
                outline.withWaveFrequency(frequency, ::newId) else outline
        } }

    fun moveShapeVertex(id: String, index: Int, x: Float, y: Float,
                        recordHistory: Boolean = true): WorkspaceState =
        editOutlines(recordHistory) { outlines -> outlines.map { outline ->
            if (outline.id == id && outline is Outline.Shape && outline.lockGroup == null)
                outline.withVertex(index, x, y) else outline
        } }

    fun addShapeVertex(id: String, segmentId: String): WorkspaceState =
        editOutlines { outlines -> outlines.map { outline ->
            if (outline.id == id && outline is Outline.Shape && outline.lockGroup == null)
                outline.withAddedVertex(segmentId, ::newId) else outline
        } }

    fun removeShapeVertex(id: String, segmentId: String, atEnd: Boolean): WorkspaceState =
        editOutlines { outlines -> outlines.map { outline ->
            if (outline.id == id && outline is Outline.Shape && outline.lockGroup == null)
                outline.withRemovedVertex(segmentId, atEnd) else outline
        } }

    fun focusTextBox(id: String): WorkspaceState {
        if (selectedPage?.document?.textContainer(id) == null) return this
        val next = if (id == focusedTextOutlineId) this else discardEmptyFocusedTextBox()
        val outline = next.selectedPage?.document?.textContainer(id)
        // The caret starts at the top: an empty box writes in the font and size armed for it, or the
        // defaults; one with text, in that text's.
        val marks = outline?.let { textBuffer(it.blocks, typingMarks = armedTextMarks).select(TextSelection(0)).typingMarks }
            .orEmpty()
        return next.copy(focusedTextOutlineId = id, selectedTextOutlineIds = emptySet(),
            selectedObjectIds = emptySet(), selectedInk = null,
            editorSelection = TextSelection(0), wordSelections = null, typingMarks = marks, editorComposition = null,
            nextFontFamily = null, nextFontSize = null)
    }

    fun clearCanvasFocus(): WorkspaceState = discardEmptyFocusedTextBox().copy(
        focusedTextOutlineId = null, wordSelections = null, selectedTextOutlineIds = emptySet(),
        selectedObjectIds = emptySet(), selectedInk = null, editorComposition = null)

    private fun discardEmptyFocusedTextBox(): WorkspaceState {
        val id = focusedTextOutlineId ?: return this
        val page = editablePage ?: return this
        val outline = page.document.outlines.firstOrNull { it.id == id } as? Outline.Text
            ?: return this
        if (!outline.isUnwritten()) return this
        return updatePage(page.id) { candidate ->
            candidate.withDocument(candidate.document.copy(
                outlines = candidate.document.outlines.filterNot { it.id == id }))
        }.copy(focusedTextOutlineId = null, editorSelection = TextSelection(0), wordSelections = null,
            typingMarks = emptySet(), editorComposition = null)
            .discardEmptyTextHistory(setOf(id))
    }

    fun createTextBox(x: Float, y: Float): WorkspaceState {
        val page = editablePage
        if (!textToolArmed || page == null || y < page.document.style.titleFloor) return this
        val outline = Outline.Text.empty(y = y).copy(x = x.coerceAtLeast(0f))
        val removedIds = page.document.outlines.filterIsInstance<Outline.Text>()
            .filter { it.isUnwritten() }.map { it.id }.toSet()
        return editOutlines { outlines ->
            outlines.filterNot { it is Outline.Text && it.isUnwritten() } + outline
        }.copy(focusedTextOutlineId = outline.id, selectedTextOutlineIds = emptySet(),
            editorSelection = TextSelection(0), wordSelections = null,
            typingMarks = armedTextMarks, editorComposition = null,
            nextFontFamily = null, nextFontSize = null)
            .discardEmptyTextHistory(removedIds)
    }

    /** What the next new text box writes in: a font and size chosen with no box open, or the defaults. */
    private val armedTextMarks: Set<Mark>
        get() = editorDefaults.textMarks(nextFontFamily ?: editorDefaults.fontFamily, nextFontSize ?: editorDefaults.fontSize)

    /** A provisional box must not return through Undo after it was abandoned. */
    private fun discardEmptyTextHistory(ids: Set<String>): WorkspaceState {
        if (ids.isEmpty()) return this
        val page = selectedPage ?: return this
        fun List<StructuralSnapshot>.withoutIds() = mapNotNull { snapshot ->
            if (snapshot.pageId != page.id) snapshot
            else if (snapshot.text?.let { it.outlineId in ids } == true) null
            else snapshot.copy(document = snapshot.document.copy(outlines = snapshot.document.outlines
                .filterNot { it.id in ids }))
        }
        var undo = structuralUndo.withoutIds()
        while (undo.lastOrNull()?.let { it.ink == null && it.text == null && it.pageId == page.id &&
                it.document == page.document } == true) {
            undo = undo.dropLast(1)
        }
        return copy(structuralUndo = undo, structuralRedo = structuralRedo.withoutIds())
    }

    /**
     * The Text tool's click on an unwritten box. Only the box's caret shows, so to the user that is a
     * click on the page: the caret goes there, taking the box with it. It stays the same box, with
     * nothing new to undo, and an armed font or size stays armed if it was already being edited.
     */
    fun placeEmptyTextBox(id: String, x: Float, y: Float): WorkspaceState {
        val page = editablePage
        if (!textToolArmed || page == null || y < page.document.style.titleFloor) return this
        val box = page.document.outlines.firstOrNull { it.id == id } as? Outline.Text ?: return this
        if (!box.isUnwritten()) return this
        val placed = editOutlines(recordHistory = false, refreshPreview = false) { outlines ->
            outlines.map { if (it.id == id) box.copy(x = x.coerceAtLeast(0f), y = y) else it }
        }
        return if (focusedTextOutlineId == id) placed else placed.focusTextBox(id)
    }

    fun moveTextBox(id: String, dx: Float, dy: Float, recordHistory: Boolean = true): WorkspaceState = editOutlines(recordHistory, refreshPreview = false) { outlines ->
        outlines.map { if (it is Outline.Text && it.id == id)
            it.copy(x = (it.x + dx).coerceAtLeast(0f), y = (it.y + dy).coerceAtLeast(0f)) else it }
    }

    fun resizeTextBox(id: String, width: Float? = null, minHeight: Float? = null,
                      recordHistory: Boolean = true): WorkspaceState =
        editOutlines(recordHistory, refreshPreview = false) { outlines -> outlines.map { if (it is Outline.Text && it.id == id)
            it.copy(width = width?.coerceIn(120f, 2000f) ?: it.width,
                minHeight = minHeight?.coerceIn(0f, 4000f) ?: it.minHeight) else it } }

    fun copyTextBox(id: String): WorkspaceState {
        val outline = selectedPage?.document?.outlines?.filterIsInstance<Outline.Text>()
            ?.firstOrNull { it.id == id } ?: return this
        return copy(canvasClipboard = CanvasClipboard(texts = listOf(outline)))
    }

    fun selectAllTextBox(id: String): WorkspaceState {
        val focused = focusTextBox(id)
        return focused.selectText(TextSelection(0, focused.richText?.text?.length ?: 0))
    }

    fun deleteTextBox(id: String): WorkspaceState = editOutlines { outlines ->
        outlines.filterNot { it is Outline.Text && it.id == id }
    }.copy(focusedTextOutlineId = null, editorSelection = TextSelection(0), wordSelections = null,
        typingMarks = emptySet(), editorComposition = null,
        selectedTextOutlineIds = selectedTextOutlineIds - id)

    fun insertClipboardOutlines(pageId: String, outlines: List<Outline>, x: Float, y: Float): WorkspaceState {
        val page = editablePage?.takeIf { it.id == pageId } ?: return this
        if (outlines.isEmpty() || !x.isFinite() || !y.isFinite()) return this
        val top = y.coerceAtLeast(page.document.style.titleFloor)
        val groups = mutableMapOf<String, String>()
        val pasted = outlines.map { it.duplicateAt(x.coerceAtLeast(0f) + it.x, top + it.y)
            .withGroup(it.groupId?.let { group -> groups.getOrPut(group, ::newId) }) }
        return selectPointer().editOutlines { it + pasted }.copy(
            focusedTextOutlineId = null,
            selectedTextOutlineIds = pasted.filterIsInstance<Outline.Text>().map { it.id }.toSet(),
            selectedObjectIds = pasted.filter { it.isPrimeObject() }.map { it.id }.toSet(),
            selectedInk = null, typingRun = null, nextFontFamily = null, nextFontSize = null,
        )
    }

    fun pasteCanvasAt(x: Float, y: Float): WorkspaceState {
        val page = editablePage ?: return this
        if (canvasClipboard.isEmpty || !x.isFinite() || !y.isFinite()) return this
        if (canvasClipboard.ink != null && (!page.inkReady || notebookTransfer.running || filePane.busy)) return this
        val sources = canvasClipboard.outlines
        val left = (sources.map { it.x } + listOfNotNull(canvasClipboard.ink?.bounds?.left)).min()
        val top = (sources.map { it.y } + listOfNotNull(canvasClipboard.ink?.bounds?.top)).min()
        val groups = mutableMapOf<String, String>()
        val pasted = sources.map { it.duplicateAt(it.x - left + x.coerceAtLeast(0f),
            it.y - top + y.coerceAtLeast(0f)).withGroup(it.groupId?.let { group -> groups.getOrPut(group, ::newId) }) }
        canvasClipboard.ink?.let { clipboard ->
            val change = clipboard.pasteGrouped(page.ink ?: InkPage(page.id, emptyList()),
                x.coerceAtLeast(0f) - left, y.coerceAtLeast(0f) - top, groups) ?: return this
            val document = page.document.copy(outlines = page.document.outlines + pasted)
            val history = InkHistoryChange(change.before, change.after, change.undo, change.redo,
                document.takeIf { it != page.document })
            return updatePage(page.id) { it.withDocument(document).copy(ink = change.after) }.copy(
                focusedTextOutlineId = null, selectedInk = change.selection,
                selectedTextOutlineIds = pasted.filterIsInstance<Outline.Text>().map { it.id }.toSet(),
                selectedObjectIds = pasted.filter { it.isPrimeObject() }.map { it.id }.toSet(),
                editorSelection = TextSelection(0), wordSelections = null, typingMarks = emptySet(), editorComposition = null,
                pendingInkEdits = pendingInkEdits.queueInk(change.edits.map { com.vivenotes.data.PendingInkEdit(newId(), page.id, it) }),
                structuralUndo = (structuralUndo + StructuralSnapshot(page.id, page.document, history)).takeLast(100),
                structuralRedo = emptyList(),
            )
        }
        return editOutlines { it + pasted }.copy(
            focusedTextOutlineId = pasted.filterIsInstance<Outline.Text>().firstOrNull()?.id,
            selectedTextOutlineIds = emptySet(),
            selectedObjectIds = pasted.filter { it.isPrimeObject() }.map { it.id }.toSet(),
            selectedInk = null,
            editorSelection = TextSelection(0), wordSelections = null, typingMarks = emptySet(), editorComposition = null,
        )
    }

    fun applyPreparedCanvasPaste(before: WorkspaceState, prepared: WorkspaceState): WorkspaceState {
        val page = editablePage ?: return this
        val old = before.selectedPage ?: return this
        val pasted = prepared.selectedPage ?: return this
        if (!page.inkReady || notebookTransfer.running || filePane.busy || page.id != old.id || pasted.id != page.id ||
            page.document !== old.document || page.ink !== old.ink || canvasClipboard != before.canvasClipboard ||
            selectedInk !== before.selectedInk || selectedObjectIds != before.selectedObjectIds ||
            selectedTextOutlineIds != before.selectedTextOutlineIds || inkTool != before.inkTool ||
            drawPlacement != before.drawPlacement || textToolArmed != before.textToolArmed ||
            shapeToolArmed != before.shapeToolArmed || objectLassoArmed != before.objectLassoArmed ||
            prepared.structuralUndo.size != (before.structuralUndo.size + 1).coerceAtMost(100)) return this
        val priorIds = before.pendingInkEdits.mapTo(HashSet()) { it.id }
        val edits = prepared.pendingInkEdits.filter { it.id !in priorIds }
        if (edits.isEmpty()) return this
        return updatePage(page.id) { it.withDocument(pasted.document).copy(ink = pasted.ink) }.copy(
            focusedTextOutlineId = prepared.focusedTextOutlineId, selectedInk = prepared.selectedInk,
            selectedObjectIds = prepared.selectedObjectIds, selectedTextOutlineIds = prepared.selectedTextOutlineIds,
            editorSelection = prepared.editorSelection, typingMarks = prepared.typingMarks, editorComposition = null,
            pendingInkEdits = pendingInkEdits.queueInk(edits),
            structuralUndo = (structuralUndo + prepared.structuralUndo.last()).takeLast(100), structuralRedo = emptyList(),
        )
    }

    internal fun editOutlines(recordHistory: Boolean = true, refreshPreview: Boolean = true,
                             transform: (List<Outline>) -> List<Outline>): WorkspaceState {
        val page = editablePage ?: return this
        val next = transform(page.document.outlines)
        if (next == page.document.outlines) return this
        val updated = updatePage(page.id) { it.withDocument(it.document.copy(outlines = next), refreshPreview) }
        if (!recordHistory) return updated
        val snapshot = StructuralSnapshot(page.id, page.document)
        return updated.copy(structuralUndo = (structuralUndo + snapshot).takeLast(100),
            structuralRedo = emptyList())
    }

    fun undoStructure(): WorkspaceState {
        val prior = structuralUndo.lastOrNull() ?: return this
        val page = editablePage ?: return this
        if (prior.pageId != page.id) return this
        prior.text?.let { change ->
            // A step for a box that is no longer on the page has nothing left to undo.
            val shown = showTextStep(change, before = true)
                ?: return copy(structuralUndo = structuralUndo.dropLast(1), typingRun = null).undoStructure()
            return shown.copy(structuralUndo = shown.structuralUndo.dropLast(1),
                structuralRedo = shown.structuralRedo + shown.structuralUndo.last(), typingRun = null)
        }
        prior.ink?.let { change ->
            if (!page.inkReady || notebookTransfer.running || filePane.busy) return this
            return updatePage(page.id) { it.withDocument(if (change.afterDocument != null) prior.document.withCurrentTextFrom(it.document) else it.document).copy(ink = change.before.copy(
                latestOperationAt = maxOf(change.before.latestOperationAt, page.ink?.latestOperationAt ?: 0L))) }.copy(
                pendingInkEdits = pendingInkEdits.queueInk(change.undo.map { com.vivenotes.data.PendingInkEdit(newId(), page.id, it) }),
                structuralUndo = structuralUndo.dropLast(1), structuralRedo = structuralRedo + prior,
                selectedInk = null, selectedObjectIds = emptySet(), selectedTextOutlineIds = emptySet(),
                typingRun = null,
            )
        }
        val restored = prior.document.withCurrentTextFrom(page.document)
        return updatePage(page.id) { it.withDocument(restored) }.copy(
            structuralUndo = structuralUndo.dropLast(1),
            structuralRedo = structuralRedo + StructuralSnapshot(page.id, page.document),
            focusedTextOutlineId = null, selectedTextOutlineIds = emptySet(),
            selectedObjectIds = emptySet(), selectedInk = null, editorSelection = TextSelection(0), wordSelections = null,
            typingRun = null,
        )
    }

    fun redoStructure(): WorkspaceState {
        val next = structuralRedo.lastOrNull() ?: return this
        val page = editablePage ?: return this
        if (next.pageId != page.id) return this
        next.text?.let { change ->
            val shown = showTextStep(change, before = false)
                ?: return copy(structuralRedo = structuralRedo.dropLast(1), typingRun = null).redoStructure()
            return shown.copy(structuralRedo = shown.structuralRedo.dropLast(1),
                structuralUndo = shown.structuralUndo + shown.structuralRedo.last(), typingRun = null)
        }
        next.ink?.let { change ->
            if (!page.inkReady || notebookTransfer.running || filePane.busy) return this
            return updatePage(page.id) { it.withDocument(change.afterDocument?.withCurrentTextFrom(it.document) ?: it.document).copy(ink = change.after.copy(
                latestOperationAt = maxOf(change.after.latestOperationAt, page.ink?.latestOperationAt ?: 0L))) }.copy(
                pendingInkEdits = pendingInkEdits.queueInk(change.redo.map { com.vivenotes.data.PendingInkEdit(newId(), page.id, it) }),
                structuralRedo = structuralRedo.dropLast(1), structuralUndo = structuralUndo + next,
                selectedInk = null, selectedObjectIds = emptySet(), selectedTextOutlineIds = emptySet(),
                typingRun = null,
            )
        }
        val restored = next.document.withCurrentTextFrom(page.document)
        return updatePage(page.id) { it.withDocument(restored) }.copy(
            structuralRedo = structuralRedo.dropLast(1),
            structuralUndo = structuralUndo + StructuralSnapshot(page.id, page.document),
            focusedTextOutlineId = null, selectedTextOutlineIds = emptySet(),
            selectedObjectIds = emptySet(), selectedInk = null, editorSelection = TextSelection(0), wordSelections = null,
            typingRun = null,
        )
    }

    /**
     * The page with [change]'s box holding [blocks] and being edited with [selection]: Undo and Redo
     * of text put the caret back where the text changed. Null when that box is no longer on the page.
     */
    private fun showTextStep(change: TextHistoryChange, before: Boolean): WorkspaceState? {
        if (selectedPage?.document?.textContainer(change.outlineId) == null) return null
        val changes = listOf(change) + change.companions
        val blocks = if (before) change.before else change.after
        val selection = if (before) change.selectionBefore else change.selectionAfter
        val focused = if (focusedTextOutlineId == change.outlineId) this else focusTextBox(change.outlineId)
        val buffer = textBuffer(blocks, typingMarks = focused.typingMarks).select(selection)
        return focused.updatePage(selectedPageId) { page -> page.withDocument(page.document.withTextBlocks(
            changes.associate { it.outlineId to if (before) it.before else it.after }))
        }.copy(editorSelection = buffer.selection, typingMarks = buffer.typingMarks, editorComposition = null,
            wordSelections = if (before) change.wordsBefore else change.wordsAfter)
    }

    /**
     * [change], made to the open [page], as an undo step. A [keystroke] joins the typing step before
     * it when it carries on where that one stopped ([TypingRun]); while an input method is composing,
     * each change to what it composes joins it too.
     */
    private fun recordText(page: PageSummary, change: TextHistoryChange, keystroke: Keystroke?): WorkspaceState {
        val last = structuralUndo.lastOrNull()
        val run = typingRun
        val joined = last?.text?.takeIf {
            keystroke != null && run != null && run.outlineId == change.outlineId &&
                last.pageId == page.id && it.outlineId == change.outlineId &&
                (editorComposition != null || keystroke.joinable && keystroke.deleting == run.deleting &&
                    run.caret == change.selectionBefore)
        }
        val undo = if (joined == null) structuralUndo + StructuralSnapshot(page.id, page.document, text = change)
            else structuralUndo.dropLast(1) + last!!.copy(text = joined.copy(after = change.after, selectionAfter = change.selectionAfter))
        return copy(structuralUndo = undo.takeLast(100), structuralRedo = emptyList(),
            typingRun = keystroke?.let { TypingRun(change.outlineId, it.deleting, change.selectionAfter) })
    }

    /** Tapping one member of a locked group holds the whole group. */
    fun selectObject(id: String): WorkspaceState {
        val filter = lassoFilter
        val objects = selectedPage?.document?.outlines?.filter { it.isPrimeObject() || it is Outline.Text && it.groupId != null } ?: return this
        val tapped = objects.firstOrNull { it.id == id } ?: return this
        // With the lasso in hand, a kind its kit switched off is not picked up by a click either.
        if (!filter.allows(tapped)) return clearCanvasFocus()
        val ids = if (tapped.lockGroup == null) setOf(id) else
            objects.filter { it.lockGroup == tapped.lockGroup && filter.allows(it) }.map { it.id }.toSet()
        return discardEmptyFocusedTextBox().copy(selectedObjectIds = objects.filter { it.isPrimeObject() && it.id in ids }.map { it.id }.toSet(),
            selectedInk = null, selectedTextOutlineIds = objects.filterIsInstance<Outline.Text>().filter { it.id in ids }.map { it.id }.toSet(),
            focusedTextOutlineId = null, wordSelections = null).expandSelectionGroups(filter)
    }

    /** Mixed lassos prefer movable outlines; a loop containing only locks selects those groups. */
    fun selectObjectsInRect(left: Float, top: Float, right: Float, bottom: Float): WorkspaceState {
        val cleaned = discardEmptyFocusedTextBox()
        val outlines = cleaned.selectedPage?.document?.outlines ?: return cleaned
        val objects = outlines.filter { it.isPrimeObject() }
        val hit = objects.filter { it.x < right && it.x + it.primeWidth() > left && it.y < bottom &&
            it.y + it.primeHeight() > top }
        val textIds = outlines.filterIsInstance<Outline.Text>().filter { text ->
            !text.isUnwritten() && text.x < right && text.x + text.width > left &&
                text.y < bottom && text.y + maxOf(text.minHeight, 150f) > top
        }.map { it.id }.toSet()
        val ink = cleaned.selectedPage?.ink
        val inkSelection = ink?.geometry?.selectInRect(ink, left, top, right, bottom)
        val unlocked = hit.filter { it.lockGroup == null }
        val ids = if (unlocked.isNotEmpty() || textIds.isNotEmpty() || inkSelection != null) unlocked.map { it.id }.toSet() else {
            val groups = hit.mapNotNull { it.lockGroup }.toSet()
            objects.filter { it.lockGroup in groups }.map { it.id }.toSet()
        }
        return cleaned.copy(selectedObjectIds = ids, selectedTextOutlineIds = textIds, selectedInk = inkSelection,
            focusedTextOutlineId = null).expandSelectionGroups()
    }

    fun selectObjectsInLasso(path: List<InkSample>, measuredHeights: Map<String, Float> = emptyMap()): WorkspaceState {
        val cleaned = discardEmptyFocusedTextBox().clearCanvasFocus()
        if (!inkLassoCloses(path)) return cleaned
        val page = cleaned.selectedPage ?: return cleaned
        val outlines = page.document.outlines
        // The kit's switches, Android 77b1894: a kind switched off is not caught, and cannot come back
        // through a group or a lock either.
        val filter = lassoFilter
        val region = com.vivenotes.model.ink.PreparedLassoRegion(path)
        val hit = outlines.filter { outline ->
            filter.allows(outline) &&
            region.encloses(InkSelectionBounds(outline.x, outline.y, outline.x + outline.primeWidth(),
                outline.y + (measuredHeights[outline.id] ?: if (outline is Outline.Text) maxOf(outline.minHeight, 150f) else outline.primeHeight())))
        }
        val ink = page.ink
        val selected = if (filter.ink) ink?.geometry?.selectInLasso(ink, path) else null
        val texts = hit.filterIsInstance<Outline.Text>().filterNot { it.isUnwritten() }.map { it.id }.toSet()
        val objects = hit.filter { it.isPrimeObject() }
        val unlocked = objects.filter { it.lockGroup == null }
        val ids = if (selected != null || texts.isNotEmpty() || unlocked.isNotEmpty()) unlocked.map { it.id }.toSet() else {
            val groups = objects.mapNotNull { it.lockGroup }.toSet()
            outlines.filter { it.isPrimeObject() && filter.allows(it) && it.lockGroup in groups }.map { it.id }.toSet()
        }
        return cleaned.copy(selectedObjectIds = ids, selectedTextOutlineIds = texts, selectedInk = selected)
            .expandSelectionGroups(filter)
    }

    /** What the lasso may pick up: its kit's switches while it is armed, every kind otherwise. */
    private val lassoFilter: com.vivenotes.data.LassoSettings
        get() = if (objectLassoArmed) inkSettings.lasso else com.vivenotes.data.LassoSettings()

    /**
     * The lasso kit's switches. A new filter applies to the next selection, so one made with the old
     * filter is put down rather than left holding a kind now switched off.
     */
    fun setLassoSettings(settings: com.vivenotes.data.LassoSettings): WorkspaceState {
        val next = copy(inkSettings = inkSettings.copy(lasso = settings))
        return if (objectLassoArmed && settings != inkSettings.lasso) next.clearCanvasFocus() else next
    }

    val selectedPrimeObjects: List<Outline> get() = selectedPage?.document?.outlines.orEmpty()
        .filter { it.id in selectedObjectIds && it.isPrimeObject() }

    val canLockSelectedObjects: Boolean get() = selectedInk == null && selectedTextOutlineIds.isEmpty() &&
        selectedObjectIds.isNotEmpty() && selectedPrimeObjects.size == selectedObjectIds.size

    val selectedObjectsLocked: Boolean get() = canLockSelectedObjects &&
        selectedPrimeObjects.all { it.lockGroup != null }

    val selectedColorableObject: Outline? get() = if (selectedInk != null || selectedTextOutlineIds.isNotEmpty()) null
        else selectedPrimeObjects.firstOrNull { it !is Outline.Image }

    fun toggleObjectLock(): WorkspaceState {
        if (!canLockSelectedObjects) return this
        val group = if (selectedObjectsLocked) null else newId()
        return editOutlines { outlines -> outlines.map {
            if (it.id in selectedObjectIds && it.isPrimeObject()) it.withLockGroup(group) else it
        } }
    }

    fun copySelectedObjects(): WorkspaceState {
        val outlines = selectedPage?.document?.outlines.orEmpty()
        val objects = outlines.filter {
            it.id in selectedObjectIds && it.isPrimeObject()
        }
        val texts = outlines.filterIsInstance<Outline.Text>()
            .filter { it.id in selectedTextOutlineIds }
        val ink = selectedInk?.copy()
        return if (objects.isEmpty() && texts.isEmpty() && ink == null) this else
            copy(canvasClipboard = CanvasClipboard(objects = objects, texts = texts, ink = ink))
    }

    /** Whether anything on the canvas is selected as an object: prime objects, text boxes or ink. */
    val hasObjectSelection: Boolean get() =
        selectedObjectIds.isNotEmpty() || selectedTextOutlineIds.isNotEmpty() || selectedInk != null

    /**
     * Ctrl+X on the canvas: [copySelectedObjects], then [deleteSelectedObjects] as one undo step.
     * Locked objects are cut too, as they are copied and deleted: lock means stays put.
     */
    fun cutSelectedObjects(): WorkspaceState {
        if (editablePage == null) return this
        val copied = copySelectedObjects()
        if (copied === this) return this
        val cut = copied.deleteSelectedObjects()
        return if (cut === copied) this else cut
    }

    private fun deleteSelectedOutlines(): WorkspaceState = editOutlines { outlines ->
        outlines.filterNot { it.id in selectedTextOutlineIds ||
            (it.id in selectedObjectIds && it.isPrimeObject()) }
    }.copy(selectedObjectIds = emptySet(), selectedInk = null, selectedTextOutlineIds = emptySet())

    fun moveSelectedObjects(dx: Float, dy: Float, recordHistory: Boolean = true): WorkspaceState {
        if (selectedObjectsLocked) return this
        return editOutlines(recordHistory, refreshPreview = false) { outlines -> outlines.map {
            when {
                it.id in selectedObjectIds && it.isPrimeObject() && it.lockGroup == null -> it.movedBy(dx, dy)
                it is Outline.Text && it.id in selectedTextOutlineIds ->
                    it.copy(x = (it.x + dx).coerceAtLeast(0f), y = (it.y + dy).coerceAtLeast(0f))
                else -> it
            }
        } }
    }

    fun resizeSelectedObjects(anchorX: Float, anchorY: Float, scaleX: Float, scaleY: Float,
                              recordHistory: Boolean = true): WorkspaceState {
        if (selectedObjectsLocked || scaleX <= 0f || scaleY <= 0f) return this
        return editOutlines(recordHistory, refreshPreview = false) { outlines -> outlines.map { outline ->
            if (outline.id !in selectedObjectIds || outline.lockGroup != null) outline else when (outline) {
                is Outline.Shape -> outline.scaledAbout(anchorX, anchorY, scaleX, scaleY)
                is Outline.Table -> outline.scaledAbout(anchorX, anchorY, scaleX, scaleY)
                is Outline.Equation -> outline.scaledAbout(anchorX, anchorY, scaleX, scaleY)
                is Outline.Graph -> outline.scaledAbout(anchorX, anchorY, scaleX, scaleY)
                is Outline.Image -> outline.scaledAbout(anchorX, anchorY, scaleX, scaleY)
                is Outline.Text, is Outline.Ink -> outline
            }
        } }
    }

    fun colorSelectedObjects(argb: Int, followsTheme: Boolean = false): WorkspaceState {
        if (editablePage == null) return this
        selectedInk?.recolor(argb, followsTheme)?.let {
            return applyInkSelectionChange(it, recolorOutlinesArgb = argb, recolorFollowsTheme = followsTheme)
        }
        return editOutlines { outlines -> outlines.map {
            if (it.id in selectedObjectIds) it.recolored(argb, followsTheme) else it
        } }
    }

    fun selectNotebook(id: String): WorkspaceState {
        val notebook = notebooks.firstOrNull { it.id == id } ?: return this
        val section = notebook.sections.firstOrNull()
        return discardEmptyFocusedTextBox().copy(
            selectedNotebookId = notebook.id,
            selectedSectionId = section?.id.orEmpty(),
            selectedPageId = section?.pages?.firstOrNull()?.id.orEmpty(),
            editorSelection = TextSelection(0), wordSelections = null,
            typingMarks = emptySet(),
            editorComposition = null,
            focusedTextOutlineId = null,
            selectedTextOutlineIds = emptySet(),
            selectedObjectIds = emptySet(), selectedInk = null,
        )
    }

    fun selectSection(id: String): WorkspaceState {
        val notebook = notebooks.firstOrNull { notebook ->
            notebook.sections.any { it.id == id }
        } ?: return this
        val section = notebook.sections.first { it.id == id }
        return discardEmptyFocusedTextBox().copy(
            selectedNotebookId = notebook.id,
            selectedSectionId = section.id,
            selectedPageId = section.pages.firstOrNull()?.id.orEmpty(),
            editorSelection = TextSelection(0), wordSelections = null,
            typingMarks = emptySet(),
            editorComposition = null,
            focusedTextOutlineId = null,
            selectedTextOutlineIds = emptySet(),
            selectedObjectIds = emptySet(), selectedInk = null,
        )
    }

    fun selectPage(id: String): WorkspaceState {
        val owner = notebooks.firstNotNullOfOrNull { notebook ->
            notebook.sections.firstOrNull { section -> section.pages.any { it.id == id } }
                ?.let { section -> notebook to section }
        } ?: return this
        return discardEmptyFocusedTextBox().copy(
            selectedNotebookId = owner.first.id,
            selectedSectionId = owner.second.id,
            selectedPageId = id,
            editorSelection = TextSelection(0), wordSelections = null,
            typingMarks = emptySet(),
            editorComposition = null,
            focusedTextOutlineId = null,
            selectedTextOutlineIds = emptySet(),
            selectedObjectIds = emptySet(), selectedInk = null,
        )
    }

    fun updateSelectedPage(
        title: String = selectedPage?.title.orEmpty(),
        body: String = selectedPage?.body.orEmpty(),
    ): WorkspaceState {
        val current = selectedPage ?: return this
        val target = bodyTextOutline
        val withBody = if (body == current.body || target == null || target.blocks.isEmpty()) this else {
            val whole = RichTextBuffer(target.blocks).let { it.select(TextSelection(0, it.text.length)) }
            val replaced = whole.replace(body)
            val page = editablePage
            if (page == null) this else updatePage(page.id) { candidate ->
                candidate.withDocument(candidate.document.copy(outlines = candidate.document.outlines.map {
                    if (it.id == target.id) target.copy(blocks = replaced.blocks) else it
                }))
            }.let { if (focusedTextOutlineId == target.id) it.copy(editorSelection = replaced.selection) else it }
        }
        return withBody.updatePage(selectedPageId) { it.copy(title = title) }
    }

    /**
     * Changes the open page's appearance — the View tab's page controls. Part of the document, so
     * it autosaves like typing; not structural history, so Undo leaves it alone.
     */
    fun updatePageStyle(transform: (PageStyle) -> PageStyle): WorkspaceState {
        val page = editablePage ?: return this
        val next = transform(page.document.style)
        if (next == page.document.style) return this
        return updatePage(page.id) { it.withDocument(it.document.copy(style = next)) }
    }

    fun selectText(selection: TextSelection): WorkspaceState {
        val next = richText?.select(selection) ?: return this
        return copy(editorSelection = next.selection, typingMarks = next.typingMarks, wordSelections = if (next.selection == editorSelection) wordSelections else null)
    }

    fun editSelectedText(
        text: String,
        selection: TextSelection,
        composition: TextSelection? = null,
    ): WorkspaceState {
        editSelectedWords(text, selection)?.let { return it }
        val current = richText ?: return this
        val next = current.acceptTextChange(text, selection)
        val keystroke = Keystroke.of(current.text, text, current.selection.clamped(current.text.length))
        return copy(wordSelections = null).withRichText(next, keystroke).copy(editorComposition = composition?.clamped(text.length))
    }

    fun toggleSelectedMark(mark: Mark): WorkspaceState =
        if (activeWordSelections == null) richText?.toggleMark(mark)?.let(::withRichText) ?: this
        else editTextSelections { if (mark in selectedTextMarks) it.clearMark(mark) else it.setMark(mark) }

    fun setSelectedMark(mark: Mark): WorkspaceState =
        editTextSelections { it.setMark(mark) }

    fun clearSelectedMark(mark: Mark): WorkspaceState =
        editTextSelections { it.clearMark(mark) }

    fun replaceSelectedText(text: String): WorkspaceState =
        editTextSelections { it.replace(text) }

    val selectedText: String
        get() = selectedCellsText() ?: orderedTextRanges().mapNotNull { target ->
            selectedPage?.document?.textIndex?.get(target.containerId)?.let {
                val buffer = RichTextBuffer(it.blocks)
                val range = target.range.clamped(buffer.text.length)
                buffer.text.substring(range.min, range.max).takeIf { text -> text.isNotEmpty() }
            }
        }.joinToString("\n")

    fun clearSelectedFormatting(): WorkspaceState =
        editTextSelections { it.clearFormatting() }

    fun setSelectedBlockType(type: BlockType): WorkspaceState =
        editTextSelections(paragraphs = true) { it.setBlockType(type) }

    fun alignSelectedText(align: Align): WorkspaceState =
        editTextSelections(paragraphs = true) { it.setAlign(align) }

    fun setSelectedLineSpacing(spacing: Float): WorkspaceState =
        editTextSelections(paragraphs = true) { it.setLineSpacing(spacing) }

    fun indentSelectedText(delta: Int): WorkspaceState =
        editTextSelections(paragraphs = true) { it.indent(delta) }

    /** Ctrl+Enter: a plain paragraph after the caret, out of the list — [RichTextBuffer.insertPlainParagraph]. */
    fun insertPlainParagraph(): WorkspaceState =
        editTextSelections { it.insertPlainParagraph() }

    /** Links the selection, changes the link at the caret, or inserts [label] linked there. */
    fun insertLink(label: String, url: String): WorkspaceState =
        editTextSelections { it.insertLink(label, url) }

    /** Ticks or unticks a to-do in any text box, focused or not. */
    fun toggleTodo(outlineId: String, blockId: String): WorkspaceState {
        val page = editablePage ?: return this
        val outline = page.document.outlines.firstOrNull { it.id == outlineId } as? Outline.Text ?: return this
        if (outline.blocks.isEmpty()) return this
        val blocks = RichTextBuffer(outline.blocks).toggleChecked(blockId).blocks
        if (blocks == outline.blocks) return this
        // Undo puts the caret back on the to-do it unticks, in a box that may not be the one being edited.
        val caret = if (focusedTextOutlineId == outlineId) editorSelection
            else TextSelection(outline.blocks.takeWhile { it.id != blockId }.sumOf { it.editorText.length + 1 })
        return updatePage(page.id) { current ->
            current.withDocument(current.document.copy(outlines = current.document.outlines.map {
                if (it.id == outlineId) outline.copy(blocks = blocks) else it
            }))
        }.recordText(page, TextHistoryChange(outlineId, outline.blocks, blocks, caret, caret), keystroke = null)
    }

    /**
     * Android's `insertImage`: puts a stored picture where the user is looking — [viewLeft] and
     * [viewTop] are the page point at the canvas's top left — clear of the title band, at
     * [Outline.Image.DEFAULT_WIDTH] and the picture's own aspect ratio. Nothing is left armed, so
     * the next click reaches the picture. [pageId] is the page the picture was chosen for: the
     * choice takes a while, and a picture must not land on a page opened meanwhile.
     */
    fun insertPicture(pageId: String, picture: ImportedPicture, viewLeft: Float, viewTop: Float): WorkspaceState =
        placePictures(pageId, listOf(picture), viewLeft + PICTURE_INSERT_MARGIN, viewTop + PICTURE_INSERT_MARGIN)

    /**
     * Pictures dropped on page [pageId]: the first with its top left corner at ([x], [y]), each
     * other one [PICTURE_INSERT_MARGIN] below the one before, in the order given. One undo step, and
     * otherwise as [insertPicture]: none lands on the page header, nothing is selected, and a page
     * that changed while the files were stored is left alone.
     */
    fun dropPictures(pageId: String, pictures: List<ImportedPicture>, x: Float, y: Float): WorkspaceState =
        placePictures(pageId, pictures, x, y)

    private fun placePictures(pageId: String, pictures: List<ImportedPicture>, x: Float, y: Float): WorkspaceState {
        val page = editablePage?.takeIf { it.id == pageId } ?: return this
        if (pictures.isEmpty()) return this
        val width = Outline.Image.DEFAULT_WIDTH
        var top = maxOf(y, page.document.style.titleFloor).coerceAtLeast(0f)
        val images = pictures.map { picture ->
            val aspect = if (picture.pixelWidth > 0) picture.pixelHeight.toFloat() / picture.pixelWidth else 1f
            Outline.Image(
                id = newId(),
                x = x.coerceAtLeast(0f),
                y = top,
                width = width,
                height = (width * aspect).coerceAtLeast(Outline.Image.MIN_SIZE),
                attachmentId = picture.attachmentId,
            ).also { top += it.height + PICTURE_INSERT_MARGIN }
        }
        return editOutlines { it + images }.copy(textToolArmed = false, objectLassoArmed = false)
    }

    /** Android `CanvasSelection.isImageOnly`: the selected pictures, when nothing else is selected. */
    val selectedImages: List<Outline.Image> get() =
        if (selectedInk != null || selectedTextOutlineIds.isNotEmpty() ||
            selectedPrimeObjects.any { it !is Outline.Image }) emptyList()
        else selectedPrimeObjects.filterIsInstance<Outline.Image>()

    /**
     * Android's `setImageBackground`. Null is no background, not a transparent one — the value
     * "No background" restores. A locked picture takes it too: lock means stays put.
     */
    fun setSelectedImageBackground(argb: Int?): WorkspaceState {
        val ids = selectedImages.map { it.id }.toSet()
        if (ids.isEmpty()) return this
        return editOutlines { outlines ->
            outlines.map { if (it is Outline.Image && it.id in ids) it.copy(backgroundArgb = argb) else it }
        }
    }

    /**
     * The text box being edited with [buffer]'s text and selection. A change to the text is an undo
     * step unless [record] is false; [keystroke] is set when typing made it, which groups by word.
     */
    internal fun withRichText(buffer: RichTextBuffer, keystroke: Keystroke? = null, record: Boolean = true): WorkspaceState {
        val page = editablePage ?: return this
        val oldText = focusedTextOutline ?: return this
        val changedDoc = page.document.copy(outlines = page.document.outlines.map { outline ->
            if (outline.id == oldText.id) oldText.copy(blocks = buffer.blocks)
            else if (outline is Outline.Table && outline.lockGroup == null && !outline.inkOnly)
                outline.withCellBlocks(mapOf(oldText.id to buffer.blocks)) else outline
        })
        val updated = updatePage(page.id) { it.withDocument(changedDoc) }
            .copy(editorSelection = buffer.selection, typingMarks = buffer.typingMarks)
        if (!record || buffer.blocks == oldText.blocks) return updated
        return updated.recordText(page,
            TextHistoryChange(oldText.id, oldText.blocks, buffer.blocks, editorSelection, buffer.selection), keystroke)
    }

    /**
     * An in-memory draft page, for the sample workspace. A stored workspace creates its pages in
     * storage instead — `WorkspaceSession.addPage` — so that they have real ids and survive.
     */
    fun addPage(): WorkspaceState {
        val section = selectedSection ?: return this
        val ordinal = section.pages.size + 1
        val id = "${section.id}-draft-$ordinal"
        val page = PageSummary(
            id = id,
            title = Strings.untitled_page,
            preview = Strings.start_writing,
            createdLabel = Strings.just_now,
            document = textDocument("").copy(style = editorDefaults.pageStyle()),
            updatedLabel = Strings.just_now,
        )
        return updateSection(section.id) { it.copy(pages = it.pages + page) }
            .copy(selectedPageId = id, editorSelection = TextSelection(0), wordSelections = null, typingMarks = emptySet(), editorComposition = null)
    }

    /** Replaces one page wherever it is. No editability check: storage uses it to load and unload. */
    internal fun updatePage(id: String, transform: (PageSummary) -> PageSummary): WorkspaceState {
        var changedNotebooks: MutableList<NotebookSummary>? = null
        notebooks.forEachIndexed { notebookIndex, notebook ->
            var changedSections: MutableList<SectionSummary>? = null
            notebook.sections.forEachIndexed { sectionIndex, section ->
                if (section.pagePosition(id) != null) {
                    val pages = section.pages.map { page -> if (page.id == id) transform(page) else page }
                    if (pages.indices.any { pages[it] !== section.pages[it] }) {
                        if (changedSections == null) changedSections = notebook.sections.toMutableList()
                        changedSections!![sectionIndex] = section.copy(pages = pages)
                    }
                }
            }
            changedSections?.let { sections ->
                if (changedNotebooks == null) changedNotebooks = notebooks.toMutableList()
                changedNotebooks!![notebookIndex] = notebook.copy(sections = sections)
            }
        }
        return changedNotebooks?.let { copy(notebooks = it) } ?: this
    }

    private fun updateSection(
        id: String,
        transform: (SectionSummary) -> SectionSummary,
    ): WorkspaceState = copy(
        notebooks = notebooks.map { notebook ->
            notebook.copy(
                sections = notebook.sections.map { section ->
                    if (section.id == id) transform(section) else section
                },
            )
        },
    )

    companion object {
        /** Android's `INSERT_MARGIN`: how far inside the visible corner a picture is placed. */
        const val PICTURE_INSERT_MARGIN = 24f

        fun demo(): WorkspaceState {
            val calculus = NotebookSummary(
                id = "calculus",
                name = Strings.calculus,
                colorArgb = 0xFF45C45A.toInt(),
                sections = listOf(
                    SectionSummary(
                        id = "chapter-1",
                        name = Strings.chapter_1,
                        colorArgb = 0xFF45C45A.toInt(),
                        pages = listOf(
                            PageSummary(
                                id = "lecture-notes",
                                title = Strings.lecture_notes,
                                preview = Strings.the_basic_idea_of_integral_calculus_is,
                                createdLabel = Strings.today_9_20_am,
                                updatedAt = 3L,
                                updatedLabel = Strings.today_9_20_am,
                                document = textDocument(Strings.the_basic_idea_of_integral_calculus_is_to_calculate_area_by),
                            ),
                            PageSummary(
                                id = "homework-1",
                                title = Strings.homework_1,
                                preview = Strings.review_limits_and_derivatives_before_friday,
                                createdLabel = Strings.today_10_45_am,
                                updatedAt = 4L,
                                updatedLabel = Strings.today_10_45_am,
                                document = textDocument(Strings.review_limits_and_derivatives_before_friday_use_this_space_to_continue),
                            ),
                        ),
                    ),
                    SectionSummary(
                        id = "chapter-2",
                        name = Strings.chapter_2,
                        colorArgb = 0xFF1E88E5.toInt(),
                        pages = listOf(
                            PageSummary(
                                id = "sequences",
                                title = Strings.sequences,
                                preview = Strings.convergence_bounds_and_worked_examples,
                                createdLabel = Strings.yesterday,
                                updatedAt = 2L,
                                updatedLabel = Strings.yesterday,
                                document = textDocument(Strings.convergence_bounds_and_worked_examples),
                            ),
                        ),
                    ),
                ),
            )
            val biology = NotebookSummary(
                id = "biology",
                name = Strings.biology,
                colorArgb = 0xFFFFA726.toInt(),
                sections = listOf(
                    SectionSummary(
                        id = "cell-biology",
                        name = Strings.cell_biology,
                        colorArgb = 0xFFFFA726.toInt(),
                        pages = listOf(
                            PageSummary(
                                id = "meiosis",
                                title = Strings.meiosis,
                                preview = Strings.anaphase_i_and_cytokinesis,
                                createdLabel = Strings.monday,
                                updatedAt = 1L,
                                updatedLabel = Strings.monday,
                                document = textDocument(Strings.anaphase_i_homologous_chromosomes_separate_and_move_to_opposite_poles),
                            ),
                        ),
                    ),
                ),
                // One notebook folded shut, so the sample shows both states of the pane's disclosure.
                expanded = false,
            )
            return WorkspaceState(
                notebooks = listOf(calculus, biology),
                selectedNotebookId = calculus.id,
                selectedSectionId = "chapter-1",
                selectedPageId = "homework-1",
            )
        }
    }
}
