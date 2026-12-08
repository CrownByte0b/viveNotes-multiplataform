package com.vivenotes.ui.ribbon.document

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import com.vivenotes.data.rememberTextClipboard
import com.vivenotes.data.PictureCamera
import com.vivenotes.data.PictureLibrary
import com.vivenotes.diagnostics.DebugLog
import com.vivenotes.model.Align
import com.vivenotes.model.BlockType
import com.vivenotes.model.Mark
import com.vivenotes.richtext.TextSelection
import com.vivenotes.ui.canvas.LocalClipboardHtml
import com.vivenotes.ui.canvas.TextClipboardActions
import com.vivenotes.workspace.WorkspaceState
import com.vivenotes.workspace.restoreTextSelection
import com.vivenotes.workspace.selectedTextMarks
import com.vivenotes.workspace.WordSelections
import com.vivenotes.workspace.activeWordSelections
import com.vivenotes.workspace.restoreWordSelections
import com.vivenotes.workspace.EditorDefaults
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What the Document tab's buttons do. A text command receives the editor range captured when its
 * press began, if there was one, because the click itself can take the editor's selection away.
 */
internal class DocumentCommands(
    val toggleTextTool: () -> Unit,
    val canChooseFont: Boolean,
    val toggleMark: (Mark, TextSelection?) -> Unit,
    val setMark: (Mark, TextSelection?) -> Unit,
    val chooseFontFamily: (String, TextSelection?) -> Unit,
    val chooseFontSize: (Int, TextSelection?) -> Unit,
    val setDefaultFontFamily: (String) -> Unit,
    val setDefaultFontSize: (Int) -> Unit,
    val clearMark: (Mark, TextSelection?) -> Unit,
    /** A highlight swatch: toggles that ink on the text and makes it the one the marker lays next. */
    val pickHighlight: (Int, TextSelection?) -> Unit,
    val clearFormatting: (TextSelection?) -> Unit,
    val setBlockType: (BlockType, TextSelection?) -> Unit,
    val align: (Align, TextSelection?) -> Unit,
    val setLineSpacing: (Float, TextSelection?) -> Unit,
    val indent: (Int, TextSelection?) -> Unit,
    val copy: (TextSelection?) -> Unit,
    val cut: (TextSelection?) -> Unit,
    val paste: (TextSelection?) -> Unit,
    /** Gives the editor back its range after a press that was not a command, such as More commands. */
    val keepSelection: (TextSelection) -> Unit = {},
    val insertLink: (label: String, url: String, TextSelection?) -> Unit,
    /** Null when pictures cannot be inserted: no picture storage, or a page that may not change. */
    val insertPicture: ((PictureSource) -> Unit)?,
    /** The Picture menu's entries this computer can serve, asked each time the menu opens. */
    val pictureSources: suspend () -> List<PictureSource> = { listOf(PictureSource.Device) },
    /** The Picture menu's Text from image, the same command as File ▸ Import's; null where nothing reads pictures. */
    val textFromImage: (() -> Unit)? = null,
    val textFromImageAvailable: Boolean = false,
)

/**
 * The Document tab: its ribbon, wired to the workspace.
 *
 * [onEditorCommand] applies a text command and hands the keyboard back to the text box it edited.
 * [visibleOrigin] is the page point at the canvas's visible top left, where a picture is placed.
 */
@Composable
internal fun DocumentTab(
    state: WorkspaceState,
    onStateChange: ((WorkspaceState) -> WorkspaceState) -> Unit,
    onEditorCommand: ((WorkspaceState) -> WorkspaceState) -> Unit,
    pictures: PictureLibrary?,
    visibleOrigin: () -> Offset,
    colorSelection: DocumentColorSelection,
    onLinkRequest: (LinkEditorRequest) -> Unit,
    onEditorDefaultsChange: (EditorDefaults) -> Unit = {},
    /** Opens the Picture menu's Search online and Camera windows over the workspace. */
    onPictureDialog: (PictureDialog) -> Unit = {},
    /** File ▸ Import ▸ Text from image, offered in the Picture menu too; null where nothing reads pictures. */
    onTextFromImage: (() -> Unit)? = null,
    textFromImageAvailable: Boolean = false,
    log: DebugLog = DebugLog(),
) {
    var wordsAtPress by remember { mutableStateOf<WordSelections?>(null) }
    fun applyRibbonCommand(command: (WorkspaceState) -> WorkspaceState) {
        val words = wordsAtPress
        wordsAtPress = null
        onEditorCommand { command(it.restoreWordSelections(words)) }
    }
    val clipboard = TextClipboardActions(rememberTextClipboard(), ::applyRibbonCommand, LocalClipboardHtml.current)
    val scope = rememberCoroutineScope()
    val currentState by rememberUpdatedState(state)
    fun WorkspaceState.withRibbonSelection(selection: TextSelection?): WorkspaceState =
        restoreTextSelection(selection)
    fun edit(selection: TextSelection?, command: WorkspaceState.() -> WorkspaceState) =
        applyRibbonCommand { it.withRibbonSelection(selection).command() }

    /**
     * A new default font or size reaches the box being edited at once ([WorkspaceState.setEditorDefaults]),
     * and the keyboard goes back to that box, as after choosing a font or size for it.
     */
    fun setDefaults(defaults: EditorDefaults) {
        val next = defaults.normalized()
        if (state.richText != null) applyRibbonCommand { it.setEditorDefaults(next) }
        else onStateChange { it.setEditorDefaults(next) }
        onEditorDefaultsChange(next)
    }

    /**
     * Stores downloaded or photographed [bytes] and puts them on the page open now — Android's
     * `placeImage`: the page is read when the picture arrives, not when its window opened, and
     * [WorkspaceState.insertPicture] leaves the page alone if it changed while the bytes were stored.
     */
    fun placePicture(library: PictureLibrary, bytes: ByteArray) {
        val pageId = currentState.selectedPageId
        val origin = visibleOrigin()
        scope.launch {
            val picture = library.import(bytes)
            if (picture == null) {
                log.event("pictures") { "picture of ${bytes.size} bytes could not be stored" }
                return@launch
            }
            onStateChange { it.insertPicture(pageId, picture, origin.x, origin.y) }
            log.event("pictures") { "inserted ${picture.pixelWidth}x${picture.pixelHeight} picture" }
        }
    }

    val insertPicture = pictures?.takeIf { state.selectedPage?.editable == true }?.let { library ->
        { source: PictureSource ->
            log.event("pictures") { "insert from ${source.name}" }
            when (source) {
                PictureSource.Device -> {
                    val pageId = state.selectedPageId
                    val origin = visibleOrigin()
                    scope.launch {
                        val picture = library.choose() ?: return@launch
                        onStateChange { it.insertPicture(pageId, picture, origin.x, origin.y) }
                    }
                }
                PictureSource.Online -> library.online?.let { images ->
                    onPictureDialog(PictureDialog.Online(images) { bytes -> placePicture(library, bytes) })
                }
                PictureSource.Camera -> library.camera?.let { camera ->
                    onPictureDialog(PictureDialog.Camera(camera) { bytes -> placePicture(library, bytes) })
                }
            }
            Unit
        }
    }
    val pictureSources: suspend () -> List<PictureSource> = {
        buildList {
            add(PictureSource.Device)
            if (pictures?.online != null) add(PictureSource.Online)
            if (pictures?.camera?.hasCamera() == true) add(PictureSource.Camera)
        }
    }

    DocumentRibbon(
        // Text commands need a text box being edited, on a page that may change; without one they
        // are disabled rather than quietly editing some other box.
        richText = state.richText?.takeIf { state.selectedPage?.editable == true },
        textToolArmed = state.textToolArmed,
        selectionMarks = state.selectedTextMarks,
        onSelectionCaptured = { wordsAtPress = currentState.activeWordSelections },
        commands = DocumentCommands(
            toggleTextTool = { onStateChange { it.toggleTextTool() } },
            canChooseFont = state.selectedPage?.editable == true,
            toggleMark = { mark, selection -> edit(selection) { toggleSelectedMark(mark) } },
            keepSelection = { selection -> edit(selection) { this } },
            setMark = { mark, selection -> edit(selection) { setSelectedMark(mark) } },
            chooseFontFamily = { family, selection ->
                if (state.richText != null) edit(selection) { chooseFontFamily(family) }
                else onStateChange { it.chooseFontFamily(family) }
            },
            chooseFontSize = { size, selection ->
                if (state.richText != null) edit(selection) { chooseFontSize(size) }
                else onStateChange { it.chooseFontSize(size) }
            },
            setDefaultFontFamily = { family -> setDefaults(state.editorDefaults.copy(fontFamily = family)) },
            setDefaultFontSize = { size -> setDefaults(state.editorDefaults.copy(fontSize = size)) },
            clearMark = { mark, selection -> edit(selection) { clearSelectedMark(mark) } },
            pickHighlight = { ink, selection ->
                val next = state.editorDefaults.copy(highlight = ink).normalized()
                edit(selection) { setEditorDefaults(next).toggleSelectedMark(Mark.Highlight(ink)) }
                onEditorDefaultsChange(next)
            },
            clearFormatting = { selection -> edit(selection) { clearSelectedFormatting() } },
            setBlockType = { type, selection -> edit(selection) { setSelectedBlockType(type) } },
            align = { align, selection -> edit(selection) { alignSelectedText(align) } },
            setLineSpacing = { spacing, selection -> edit(selection) { setSelectedLineSpacing(spacing) } },
            indent = { delta, selection -> edit(selection) { indentSelectedText(delta) } },
            // The clipboard takes the text the user can see selected, from this frame's state.
            copy = { selection -> clipboard.copy(state.restoreWordSelections(wordsAtPress), selection) },
            cut = { selection -> clipboard.cut(state.restoreWordSelections(wordsAtPress), selection) },
            // Formatting included, as Ctrl+V does; the right-click menu also offers it without.
            paste = { selection -> clipboard.paste(selection, keepFormatting = true) },
            insertLink = { label, url, selection -> edit(selection) { insertLink(label, url) } },
            insertPicture = insertPicture,
            pictureSources = pictureSources,
            textFromImage = onTextFromImage,
            textFromImageAvailable = textFromImageAvailable,
        ),
        colorSelection = colorSelection,
        fontFamily = state.fontFamilyChoice,
        fontSize = state.fontSizeChoice,
        defaults = state.editorDefaults,
        onLinkRequest = onLinkRequest,
    )
}

/**
 * Whether this computer has a camera now. A slow or failing answer counts as none: the Picture menu
 * waits for it, and would rather leave Camera out than not open.
 */
private suspend fun PictureCamera.hasCamera(): Boolean = try {
    withTimeoutOrNull(CAMERA_QUERY_MS) { cameras().isNotEmpty() } == true
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    false
}

private const val CAMERA_QUERY_MS = 500L
