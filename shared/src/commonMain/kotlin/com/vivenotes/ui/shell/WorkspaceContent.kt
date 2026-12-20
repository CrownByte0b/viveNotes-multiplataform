package com.vivenotes.ui.shell

import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.testTag
import com.vivenotes.data.rememberTextClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.vivenotes.ai.AiModels
import com.vivenotes.data.PictureLibrary
import com.vivenotes.data.VideoThumbnailSource
import com.vivenotes.diagnostics.DebugLog
import com.vivenotes.model.Outline
import com.vivenotes.model.search.ContentHit
import com.vivenotes.model.search.ContentKind
import com.vivenotes.richtext.TextSelection
import com.vivenotes.search.ContentSearchService
import com.vivenotes.search.revealSearchHit
import com.vivenotes.ui.canvas.LocalClipboardHtml
import com.vivenotes.ui.canvas.TextClipboardActions
import com.vivenotes.ui.components.ToolPaneWidth
import com.vivenotes.ui.keyboard.ShortcutKeys
import com.vivenotes.ui.keyboard.TextInputSessions
import com.vivenotes.ui.keyboard.isTextFieldUndo
import com.vivenotes.ui.navigation.NavigationDividerWidth
import com.vivenotes.ui.navigation.NavigationRequests
import com.vivenotes.ui.navigation.SectionTabsBar
import com.vivenotes.ui.navigation.navigationPaneWidths
import com.vivenotes.ui.ribbon.document.DocumentColorSelection
import com.vivenotes.ui.ribbon.document.LinkEditorRequest
import com.vivenotes.ui.ribbon.document.PictureDialog
import com.vivenotes.ui.ribbon.draw.*
import com.vivenotes.ui.ribbon.view.viewActions
import com.vivenotes.workspace.EditorDefaults
import com.vivenotes.workspace.setGraphSliders
import com.vivenotes.workspace.FileActions
import com.vivenotes.workspace.FilePane
import com.vivenotes.workspace.InkSettings
import com.vivenotes.workspace.InputSettings
import com.vivenotes.workspace.KeyBindings
import com.vivenotes.workspace.NavigationActions
import com.vivenotes.workspace.RibbonTab
import com.vivenotes.workspace.ShapeRecognitionSettings
import com.vivenotes.workspace.ShapeToolSettings
import com.vivenotes.workspace.ShortcutAction
import com.vivenotes.workspace.ShortcutScope
import com.vivenotes.workspace.TabsLayout
import com.vivenotes.workspace.ViewSettings
import com.vivenotes.workspace.WorkspaceState
import com.vivenotes.workspace.toggleNavigation
import kotlinx.coroutines.flow.first

@Composable
internal fun WorkspaceContent(
    state: WorkspaceState,
    onStateChange: ((WorkspaceState) -> WorkspaceState) -> Unit,
    modifier: Modifier,
    navigation: NavigationActions,
    pictures: PictureLibrary?,
    thumbnails: VideoThumbnailSource?,
    onInterface: () -> Unit,
    pageDensity: Density,
    view: ViewSettings,
    themePreference: Boolean?,
    onViewChange: (ViewSettings) -> Unit,
    bindings: KeyBindings,
    onBindingsChange: (KeyBindings) -> Unit,
    input: InputSettings,
    onInputChange: (InputSettings) -> Unit,
    /** The workspace's own focus, which holds the keyboard when no control does. */
    canvasFocusRequester: FocusRequester,
    fileActions: FileActions?,
    onEditorDefaultsChange: (EditorDefaults) -> Unit,
    onShapeSettingsChange: (ShapeToolSettings) -> Unit,
    onInkSettingsChange: (InkSettings) -> Unit,
    onRecognitionSettingsChange: (ShapeRecognitionSettings) -> Unit,
    accountConnected: Boolean,
    serverUnreachable: Boolean,
    onOpenAccount: () -> Unit,
    onAbout: () -> Unit,
    onExportPdf: () -> Unit,
    aiModels: AiModels?,
    drawMath: DrawMath?,
    /** Convert to text's reader; without it the picture toolkit offers no conversion. */
    pictureReader: com.vivenotes.picturereading.PictureReader?,
    developmentBuild: Boolean,
    debugLog: DebugLog,
    search: ContentSearchService?,
    onOpenSearchPage: ((String, String) -> Unit)?,
    /** Spell checking of handwriting and the personal dictionary; without it neither is offered. */
    spelling: com.vivenotes.spelling.InkSpelling? = null,
    shortcutKeys: ShortcutKeys,
    /** Whether a text field has the keyboard, which is when a letter is a letter and not a shortcut. */
    textInput: TextInputSessions,
    /** Whether the first launch's setup is running in the background, which the top bar shows. */
    firstLaunchRunning: Boolean = false,
) {
    val canvasOrigin = remember { CanvasOrigin() }
    val keyboardPaste = remember { CanvasKeyboardPaste() }
    val canvasControl = remember { CanvasViewControl() }
    val placement = remember { CanvasPlacement() }
    val importRequests = remember { com.vivenotes.ui.ribbon.file.ImportFileRequests() }
    val textFromImage = remember { com.vivenotes.ui.ribbon.file.TextFromImageRequests() }
    val importScope = rememberCoroutineScope()
    var openPane by remember { mutableStateOf<DockedPane?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var searchImageHighlight by remember { mutableStateOf<com.vivenotes.model.ocr.PictureHighlight?>(null) }
    val searchScope = rememberCoroutineScope()
    var searchOpenJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var searchHit by remember { mutableStateOf<ContentHit?>(null) }
    var searchRevealTick by remember { mutableIntStateOf(0) }
    var searchFocusTick by remember { mutableIntStateOf(0) }
    var pageSearchQuery by remember { mutableStateOf("") }
    LaunchedEffect(openPane, searchQuery) {
        if (openPane == DockedPane.Search && searchQuery.isNotBlank()) {
            kotlinx.coroutines.delay(180)
            pageSearchQuery = searchQuery.trim()
        } else pageSearchQuery = ""
    }
    val pagePictures = remember(state.selectedPage?.document) {
        state.selectedPage?.document?.outlines?.filterIsInstance<com.vivenotes.model.Outline.Image>()
            ?.mapTo(mutableSetOf()) { it.attachmentId }.orEmpty()
    }
    val pictureHighlights = remember(search) { mutableStateOf(emptyMap<String, com.vivenotes.model.ocr.PictureHighlight>()) }
    LaunchedEffect(search, openPane, searchQuery, pagePictures) {
        if (openPane != DockedPane.Search || searchQuery.isBlank() || search == null || pagePictures.isEmpty()) {
            pictureHighlights.value = emptyMap()
        } else {
            kotlinx.coroutines.delay(180)
            search.pictureHighlights(pagePictures, searchQuery.trim()).collect { pictureHighlights.value = it }
        }
    }
    /** The navigation panes lying over the page, in a window too narrow to dock them. */
    var navigationOverlay by remember { mutableStateOf(false) }
    var notebookConfirmation by remember { mutableStateOf<String?>(null) }
    var confirmRevision by remember { mutableStateOf(false) }
    fun togglePane(pane: DockedPane) {
        openPane = if (openPane == pane) null else pane
    }
    var editingShortcut by remember { mutableStateOf<ShortcutAction?>(null) }
    var linkEditor by remember { mutableStateOf<LinkEditorRequest?>(null) }
    var pictureDialog by remember { mutableStateOf<PictureDialog?>(null) }
    var confirmResetShortcuts by remember { mutableStateOf(false) }
    var bestModelReport by remember { mutableStateOf<com.vivenotes.ai.HardwareReport?>(null) }
    var shapeRecognitionNotice by remember { mutableStateOf<Pair<Int, String>?>(null) }
    var shapeRecognitionNoticeId by remember { mutableIntStateOf(0) }
    val currentView by rememberUpdatedState(view)
    val currentThemePreference by rememberUpdatedState(themePreference)
    val currentOnViewChange by rememberUpdatedState(onViewChange)
    val viewActions = remember(onStateChange) {
        viewActions(onStateChange, { currentView }, { currentOnViewChange(it) }, canvasControl,
            onTogglePaperSizePane = { togglePane(DockedPane.PaperSize) },
            themePreference = { currentThemePreference })
    }
    var tabTextSelection by remember { mutableStateOf<Pair<String, TextSelection>?>(null) }
    var calculatorOpen by remember { mutableStateOf(false) }
    var mathSource by remember { mutableStateOf("") }
    /** Where a graph placed from a typed formula lands below: the equation it was opened from. */
    var mathAnchor by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    var inkMath by remember { mutableStateOf<InkMathRequest?>(null) }
    /** The graph whose Sliders dialog is open — from a slider's name, or the graph's options menu. */
    var graphSliders by remember(state.selectedPageId) { mutableStateOf<String?>(null) }
    val formulaReady = aiModels?.state?.collectAsState()?.value?.formulaReady == true && drawMath != null
    val inkMathValid = inkMath?.let { request ->
        state.inkAndLinesSelection && state.selectedInk === request.selection &&
            state.selectedPage?.ink === request.selection.page && state.selectedFormulaLines == request.lines && formulaReady
    } ?: true
    LaunchedEffect(inkMathValid) {
        if (!inkMathValid) {
            inkMath = null
            if (openPane == DockedPane.Math) openPane = null
        }
    }
    LaunchedEffect(openPane) { if (openPane != DockedPane.Math) inkMath = null }
    LaunchedEffect(formulaReady) { if (!formulaReady) calculatorOpen = false }
    val canvasDark = view.canvasDarkForTheme(themePreference,
        MaterialTheme.colorScheme.background.luminance() < 0.45f)
    val horizontalTabs = view.tabsLayout == TabsLayout.Horizontal
    val documentColorSelection = remember { DocumentColorSelection() }
    val editorFocusRequester = remember { FocusRequester() }
    var editorFocusRequest by remember { mutableIntStateOf(0) }
    val navigationRequests = remember { NavigationRequests() }
    fun applyEditorCommand(transform: (WorkspaceState) -> WorkspaceState) {
        onStateChange(transform)
        editorFocusRequest++
    }
    LaunchedEffect(editorFocusRequest) {
        if (editorFocusRequest > 0) editorFocusRequester.requestFocus()
    }
    val currentState by rememberUpdatedState(state)
    LaunchedEffect(state.selectedPageId, state.filePane.pane) {
        if (state.filePane.pane == FilePane.VersionHistory &&
            state.filePane.revisionPageId != null && state.filePane.revisionPageId != state.selectedPageId) {
            fileActions?.openPane(FilePane.VersionHistory)
        }
    }
    LaunchedEffect(searchHit, searchImageHighlight, searchRevealTick, state.selectedPageId, state.selectedPage?.content, state.selectedPage?.inkReady) {
        val hit = searchHit ?: return@LaunchedEffect
        if (state.selectedPageId != hit.unit.pageId || state.selectedPage?.editable != true) return@LaunchedEffect
        onStateChange { it.revealSearchHit(hit, searchImageHighlight) }
        if (hit.unit.kind == ContentKind.Text) {
            withFrameNanos { }
            editorFocusRequest++
        }
    }
    val conversionScope = rememberCoroutineScope()
    val currentOnStateChange by rememberUpdatedState(onStateChange)
    val pictureConversions = remember(pictureReader, pictures, aiModels, placement, conversionScope) {
        if (pictureReader == null || pictures == null) null
        else com.vivenotes.ui.ribbon.PictureConversions(pictureReader, pictures, aiModels, placement,
            conversionScope, { currentState }, { currentOnStateChange(it) }, debugLog)
    }
    val runningConversion = pictureConversions?.running?.collectAsState()?.value
    val pictureConversionActions = pictureConversions?.let { conversions ->
        com.vivenotes.ui.ribbon.PictureConversionActions(runningConversion != null, runningConversion?.pictureId,
            conversions::convert, conversions::stop)
    }
    val currentBindings by rememberUpdatedState(bindings)
    val shortcuts = WorkspaceShortcuts({ currentState }, onStateChange, ::applyEditorCommand, navigation,
        viewActions, TextClipboardActions(rememberTextClipboard(), ::applyEditorCommand, LocalClipboardHtml.current),
        canvasPaste = { keyboardPaste.paste() },
        onSearch = if (search == null) null else { {
            fileActions?.closePane()
            openPane = DockedPane.Search
            searchFocusTick++
        } })
    LaunchedEffect(navigationOverlay) {
        if (navigationOverlay) debugLog.event("navigation") { "panes opened over the page" }
    }
    LaunchedEffect(state.navigationVisible, state.pageListVisible) {
        debugLog.event("navigation") { "visibility notebooks=${state.navigationVisible} pages=${state.pageListVisible}" }
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val docked = navigationDocked(maxWidth, horizontalTabs)
        LaunchedEffect(docked) {
            if (docked && navigationOverlay) navigationOverlay = false
            debugLog.event("navigation") { "panes ${if (docked) "docked" else "over the page"} width=${maxWidth.value.toInt()}dp" }
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                // Shortcuts are dispatched from one table (Settings → Hardware lists and rebinds it):
                // here ahead of the focused control, after it below, and in the text box being edited.
                .onPreviewKeyEvent { event ->
                    shortcutKeys.dismiss(event) {
                        if (navigationOverlay) {
                            navigationOverlay = false
                            true
                        } else if (state.filePane.docked && fileActions != null) {
                            fileActions.closePane()
                            // A File pane may be covering a previously selected settings/search pane.
                            openPane = null
                            true
                        } else if (openPane != null) {
                            openPane = null
                            true
                        } else false
                    } ||
                        shortcutKeys.dispatch(event, currentBindings, ShortcutScope.Anywhere, shortcuts::run)
                }
                .onKeyEvent { event ->
                    shortcutKeys.dispatch(event, currentBindings, ShortcutScope.Workspace, shortcuts::run) ||
                        !textInput.typing &&
                        shortcutKeys.dispatch(event, currentBindings, ShortcutScope.OutsideText, shortcuts::run)
                }
                .focusRequester(canvasFocusRequester)
                .focusable(),
        ) {
            TopNavigation(
                activeTab = state.activeTab,
                navigationVisible = if (docked) state.navigationVisible else navigationOverlay,
                onToggleNavigation = {
                    if (docked) onStateChange { it.toggleNavigation() }
                    else navigationOverlay = !navigationOverlay
                },
                onTabPress = { tabTextSelection = state.focusedTextOutlineId?.let { it to state.editorSelection } },
                onSelectTab = { tab ->
                    val captured = tabTextSelection
                    tabTextSelection = null
                    onStateChange { current ->
                        val next = current.selectRibbonTab(tab)
                        if (tab == RibbonTab.Document && captured != null && next.focusedTextOutlineId == captured.first)
                            next.selectText(captured.second) else next
                    }
                },
                canUndo = state.structuralUndo.isNotEmpty(),
                canRedo = state.structuralRedo.isNotEmpty(),
                onUndo = { shortcuts.undo() },
                onRedo = { shortcuts.redo() },
                accountConnected = accountConnected,
                serverUnreachable = serverUnreachable,
                onOpenAccount = onOpenAccount,
                readMode = state.readMode,
                onToggleReadMode = {
                    val entering = !state.readMode
                    onStateChange { it.toggleReadMode() }
                    // The text box being edited gives up the keyboard with its caret.
                    if (entering) canvasFocusRequester.requestFocus()
                },
                searchAvailable = search != null,
                onSearch = { fileActions?.closePane(); togglePane(DockedPane.Search) },
                firstLaunchRunning = firstLaunchRunning,
            )
            // Each tab's buttons, and what they do, live in that tab's package under `ui/ribbon`.
            WorkspaceRibbon(
                state = state,
                onStateChange = onStateChange,
                fileActions = fileActions,
                onNotebookConfirmation = { notebookConfirmation = it },
                onExportPdf = onExportPdf,
                onImportFile = { fileActions?.fileImporter?.let { importRequests.choose(it, importScope, debugLog) } },
                onImportTextFromImage = pictureConversions?.let { conversions ->
                    pictures?.let { library -> { textFromImage.choose(library, conversions, importScope, debugLog) } }
                },
                textFromImageAvailable = state.selectedPage?.editable == true && runningConversion == null &&
                    pictureConversions?.asking == null && !textFromImage.choosing,
                onShapeSettingsChange = onShapeSettingsChange,
                onInkSettingsChange = onInkSettingsChange,
                canvasDark = canvasDark,
                formulaReady = formulaReady,
                calculatorOpen = calculatorOpen,
                onToggleCalculator = { calculatorOpen = !calculatorOpen },
                applyEditorCommand = ::applyEditorCommand,
                pictures = pictures,
                canvasOrigin = canvasOrigin,
                documentColorSelection = documentColorSelection,
                onLinkRequest = { linkEditor = it },
                onEditorDefaultsChange = onEditorDefaultsChange,
                onPictureDialog = { pictureDialog = it },
                debugLog = debugLog,
                view = view,
                viewActions = viewActions,
                onInterface = onInterface,
                openPane = openPane,
                togglePane = ::togglePane,
                onViewChange = onViewChange,
                onAbout = onAbout,
                aiModels = aiModels,
                dictionaryAvailable = spelling != null,
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            // Horizontal Tabs Layout: the notebook pane's selection as a strip of section tabs.
            if (horizontalTabs && state.navigationVisible) {
                SectionTabsBar(
                    state = state,
                    requests = navigationRequests,
                    onSelectNotebook = { id -> onStateChange { it.selectNotebook(id) } },
                    onSelectSection = { id -> onStateChange { it.selectSection(id) } },
                )
            }
            StorageErrorBanner(state.storageError)
            state.graphError?.let { StatusBanner(it) }
            shapeRecognitionNotice?.let { (noticeId, message) ->
                LaunchedEffect(noticeId) {
                    kotlinx.coroutines.delay(4_000)
                    if (shapeRecognitionNotice?.first == noticeId) shapeRecognitionNotice = null
                }
                StatusBanner(message, Modifier.testTag(WorkspaceTestTags.ShapeRecognitionNotice))
            }
            pictureConversions?.let { conversions ->
                com.vivenotes.ui.ribbon.PictureConversionMessage(conversions)
                com.vivenotes.ui.ribbon.PictureConversionBar(conversions)
            }

            BoxWithConstraints(Modifier.fillMaxSize()) {
                val showNotebookPane = docked && state.navigationVisible && !horizontalTabs
                val showPagePane = docked && state.pageListVisible
                val paneMotion = MaterialTheme.motionScheme.defaultSpatialSpec<IntSize>()
                val dockedWidth = when {
                    state.filePane.docked && fileActions != null -> ToolPaneWidth + 1.dp
                    openPane == DockedPane.Math -> MathPaneWidth + 1.dp
                    openPane != null -> ToolPaneWidth + 1.dp
                    else -> 0.dp
                }
                val widths = navigationPaneWidths(
                    available = (maxWidth - dockedWidth - 240.dp).value,
                    notebook = if (showNotebookPane) state.notebookPaneWidth else 0f,
                    pages = if (showPagePane) state.pagePaneWidth else 0f,
                    dividerWidth = NavigationDividerWidth.value,
                )

                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .animateContentSize(animationSpec = paneMotion),
                ) {
                    WorkspaceNavigation(
                        state = state,
                        onStateChange = onStateChange,
                        showNotebookPane = showNotebookPane,
                        showPagePane = showPagePane,
                        widths = widths,
                        paneMotion = paneMotion,
                        navigationRequests = navigationRequests,
                        navigation = navigation,
                        debugLog = debugLog
                    )
                    CompositionLocalProvider(LocalDensity provides pageDensity) {
                        WorkspacePage(
                            debugLog = debugLog,
                            onUndo = { shortcuts.undo() },
                            state = state,
                            onStateChange = onStateChange,
                            searchHit = searchHit,
                            searchRevealTick = searchRevealTick,
                            searchQuery = pageSearchQuery,
                            searchImageHighlight = searchImageHighlight,
                            pictureHighlights = { pictureHighlights.value },
                            pictures = pictures,
                            thumbnails = thumbnails.takeIf { view.linkPreviews },
                            canvasOrigin = canvasOrigin,
                            keyboardPaste = keyboardPaste,
                            canvasControl = canvasControl,
                            placement = placement,
                            view = view,
                            input = input,
                            canvasDark = canvasDark,
                            showMargins = openPane == DockedPane.PaperSize,
                            onZoomChange = { zoom -> currentOnViewChange(currentView.copy(zoom = zoom).normalized()) },
                            onTextShortcut = { event ->
                                shortcutKeys.dispatch(event, currentBindings, ShortcutScope.TextBox, shortcuts::run) ||
                                    event.isTextFieldUndo()
                            },
                            editorFocusRequester = editorFocusRequester,
                            canvasFocusRequester = canvasFocusRequester,
                            modifier = Modifier.weight(1f),
                            requestEditorFocus = { editorFocusRequest++ },
                            drawMath = drawMath,
                            formulaReady = formulaReady,
                            onInkMath = { selection -> if (formulaReady && state.inkAndLinesSelection && state.selectedInk === selection) {
                                inkMath = InkMathRequest(selection, state.selectedFormulaLines); openPane = DockedPane.Math } },
                            onShapeRecognized = { candidate, pen ->
                                var accepted = false
                                onStateChange {
                                    val next = if (it.selectedPageId == state.selectedPageId)
                                        it.createRecognizedShape(candidate, pen) else it
                                    accepted = next !== it
                                    next
                                }
                                if (accepted) debugLog.event("ink") { "recognised shape" }
                                accepted
                            },
                            onForceShapeRecognition = { selection ->
                                var reason: String? = null
                                onStateChange {
                                    val result = it.forceShapeRecognition(selection)
                                    reason = result.reason
                                    result.state
                                }
                                reason?.let { message ->
                                    shapeRecognitionNotice = (++shapeRecognitionNoticeId) to message
                                } ?: run {
                                    shapeRecognitionNotice = null
                                }
                                debugLog.event("ink") { if (reason == null) "forced shape recognition" else "forced shape recognition failed: $reason" }
                            },
                            applyEditorCommand = ::applyEditorCommand,
                            onLinkRequest = { linkEditor = it },
                            onEditGraphSliders = { graphSliders = it },
                            // The formula in the pane as if read off ink; a graph placed from there
                            // lands below the equation. The pane holds a copy — editing it there
                            // leaves the equation on the page as it was.
                            onOpenEquationInMath = { equation ->
                                inkMath = null
                                mathSource = equation.latex
                                mathAnchor = androidx.compose.ui.geometry.Rect(equation.x, equation.y,
                                    equation.x + equation.width, equation.y + equation.height)
                                openPane = DockedPane.Math
                                debugLog.event("math") { "equation opened in pane" }
                            },
                            pictureConversion = pictureConversionActions,
                            spelling = spelling,
                        )
                    }
                    WorkspaceDockedPane(
                        state = state,
                        onStateChange = onStateChange,
                        fileActions = fileActions,
                        openPane = openPane,
                        onRestoreRevision = { confirmRevision = true },
                        onClosePane = { openPane = null },
                        viewActions = viewActions,
                        onEditorDefaultsChange = onEditorDefaultsChange,
                        input = input,
                        onInputChange = onInputChange,
                        recognitionSettings = state.recognitionSettings,
                        onRecognitionSettingsChange = onRecognitionSettingsChange,
                        bindings = bindings,
                        onEditShortcut = { editingShortcut = it },
                        onBindingsChange = onBindingsChange,
                        onResetShortcuts = { confirmResetShortcuts = true },
                        search = search,
                        searchQuery = searchQuery,
                        onSearchQuery = { searchQuery = it },
                        onSearchHit = { hit ->
                            searchOpenJob?.cancel()
                            searchOpenJob = searchScope.launch {
                                val highlight = search?.pictureHighlight(hit)
                                debugLog.event("search") { "result opened kind=${hit.unit.kind}, picturePosition=${highlight != null}" }
                                searchImageHighlight = highlight
                                searchHit = hit
                                searchRevealTick++
                                if (onOpenSearchPage != null) onOpenSearchPage(hit.unit.sectionId, hit.unit.pageId)
                                else onStateChange { it.selectPage(hit.unit.pageId) }
                            }
                        },
                        searchFocusTick = searchFocusTick,
                        drawMath = drawMath,
                        inkMath = inkMath,
                        mathSource = mathSource,
                        mathAnchor = mathAnchor,
                        canvasOrigin = canvasOrigin,
                        inkMathValid = inkMathValid,
                        developmentBuild = developmentBuild,
                        debugLog = debugLog,
                        onCloseInkMath = { inkMath = null; openPane = null },
                        aiModels = aiModels,
                        onOfferBestModel = { bestModelReport = it },
                        spelling = spelling,
                    )

                }
                if (!docked) NavigationOverlay(
                    visible = navigationOverlay,
                    onDismiss = { navigationOverlay = false },
                    state = state,
                    onStateChange = onStateChange,
                    horizontalTabs = horizontalTabs,
                    paneMotion = paneMotion,
                    navigationRequests = navigationRequests,
                    navigation = navigation,
                    debugLog = debugLog,
                )
            }
        }
        if (calculatorOpen && formulaReady && drawMath != null) FloatingCalculator(state.inkSettings,
            state.activePenIndex.takeIf { state.inkTool == com.vivenotes.workspace.InkTool.Pen } ?: 0,
            input.drawWithFinger, drawMath, onOpenInPanel = { source ->
                inkMath = null; mathSource = source; mathAnchor = null; openPane = DockedPane.Math
            },
            onClose = { calculatorOpen = false }, modifier = Modifier.padding(end = when (openPane) {
                DockedPane.Math -> MathPaneWidth
                null -> 0.dp
                else -> ToolPaneWidth
            }))
        WorkspaceDialogs(
            state = state,
            navigationRequests = navigationRequests,
            navigation = navigation,
            linkEditor = linkEditor,
            onDismissLink = { linkEditor = null },
            pictureDialog = pictureDialog,
            onDismissPicture = { pictureDialog = null },
            fileActions = fileActions,
            confirmRevision = confirmRevision,
            onDismissRevision = { confirmRevision = false },
            notebookConfirmation = notebookConfirmation,
            onDismissNotebook = { notebookConfirmation = null },
            editingShortcut = editingShortcut,
            onDismissShortcut = { editingShortcut = null },
            bindings = bindings,
            onBindingsChange = onBindingsChange,
            confirmResetShortcuts = confirmResetShortcuts,
            onDismissReset = { confirmResetShortcuts = false },
            bestModels = aiModels,
            bestModelReport = bestModelReport,
            onDismissBestModel = { bestModelReport = null },
        )
        // Over the workspace rather than in its place: the canvas under it measures what lands.
        val importSource = importRequests.source
        val importer = fileActions?.fileImporter
        if (importSource != null && importer != null) {
            com.vivenotes.ui.ribbon.file.ImportFileWindow(importer, importSource, { currentState }, onStateChange,
                pictures, placement, debugLog, onDismiss = importRequests::close)
        }
        pictureConversions?.let { com.vivenotes.ui.ribbon.PictureLayoutQuestion(it) }
        graphSliders?.let { id -> state.selectedPage?.document?.outlines?.firstOrNull { it.id == id } as? Outline.Graph }
            ?.let { graph ->
                GraphSlidersDialog(
                    parameters = graph.parameters,
                    onDismiss = { graphSliders = null },
                    onApply = { changed ->
                        onStateChange { it.setGraphSliders(graph.id, changed) }
                        debugLog.event("graph") { "sliders edited" }
                        graphSliders = null
                    },
                )
            }

    }
}


internal enum class DockedPane { PaperSize, Hardware, Recognition, Models, Search, Math, Dictionary }
