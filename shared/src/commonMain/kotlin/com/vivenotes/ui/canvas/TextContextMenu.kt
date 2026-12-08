package com.vivenotes.ui.canvas

import com.vivenotes.localization.Strings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextLayoutResult
import com.vivenotes.richtext.RichTextBuffer
import com.vivenotes.richtext.RichTextBuffer.LinkSpan
import com.vivenotes.richtext.TextSelection
import com.vivenotes.richtext.LinkTarget
import com.vivenotes.ui.components.ContextMenu
import com.vivenotes.ui.components.ContextMenuDivider
import com.vivenotes.ui.components.ContextMenuItem
import com.vivenotes.ui.icons.ContextSymbols
import com.vivenotes.ui.icons.DocumentSymbols
import com.vivenotes.ui.icons.ObjectSymbols
import com.vivenotes.ui.keyboard.LocalKeyBindings
import com.vivenotes.workspace.ShortcutAction
import com.vivenotes.workspace.WorkspaceState
import com.vivenotes.workspace.textSelectionsFor

/** Semantics identifiers for the text box's right-click menu. */
object TextMenuTags {
    const val Cut = "text-menu-cut"
    const val SelectAll = "text-menu-select-all"
    const val Copy = "text-menu-copy"
    const val Paste = "text-menu-paste"
    const val PastePlainText = "text-menu-paste-plain"
    const val InsertLink = "text-menu-insert-link"
    const val EditLink = "text-menu-edit-link"
    const val ClearFormatting = "text-menu-clear-formatting"
    const val CopyBox = "text-menu-copy-box"
    const val DeleteBox = "text-menu-delete-box"
}

/**
 * A right-click in text box [outlineId] at [at], in the box's coordinates. [selection] is the range
 * the menu's commands act on, captured at the click: opening the menu takes the keyboard from the
 * editor, which can collapse the editor's own selection. [link] is the link the click landed on.
 */
internal data class TextMenuRequest(
    val outlineId: String,
    val at: Offset,
    val selection: TextSelection,
    val link: LinkSpan? = null,
)

/**
 * The menu a right-click at [position] opens in text box [outlineId], whose text starts [inset] in
 * from its corner. A box showing its [preview] is read as drawn there rather than as its hidden
 * [editor] is laid out: a link icon or a formula in the preview moves what follows it.
 */
internal fun textMenuAt(
    outlineId: String,
    position: Offset,
    inset: Float,
    state: WorkspaceState,
    preview: PreviewLayout?,
    editor: TextLayoutResult?,
): TextMenuRequest {
    val point = position - Offset(inset, inset)
    val text = state.richTextFor(outlineId)
    val clicked = when {
        preview != null -> preview.caretAt(point)
        editor != null -> caretAt(editor, text?.text.orEmpty(), point)
        else -> null
    }
    val link = when {
        text == null -> null
        preview != null -> preview.linkAt(point, text.linkSpans())
        editor != null -> text.linkSpanAtPoint(editor, point)
        else -> null
    }
    val current = state.textSelectionsFor(outlineId).firstOrNull { clicked != null && clicked in it.min..it.max }
        ?: if (state.focusedTextOutlineId == outlineId) state.editorSelection else null
    return TextMenuRequest(outlineId, position, selectionForRightClick(current, clicked), link)
}

/**
 * The menu a right-click on one of text box [outlineId]'s handles — its move bar or its resize
 * handle — opens at [position], in the box's coordinates: the box's own menu, on the selection or
 * caret the box already has. A handle is not on the text, so it names no place in it to move to.
 */
internal fun textMenuOnHandle(outlineId: String, position: Offset, state: WorkspaceState): TextMenuRequest =
    TextMenuRequest(outlineId, position,
        selectionForRightClick(state.editorSelection.takeIf { state.focusedTextOutlineId == outlineId }, clicked = null))

/**
 * Where a right-click leaves the caret, as desktop editors do it: inside the current selection keeps
 * that selection, so Copy copies it; anywhere else puts the caret where it [clicked], so Paste pastes
 * there. [current] is null when the box is not being edited; [clicked] when the click was not read.
 */
internal fun selectionForRightClick(current: TextSelection?, clicked: Int?): TextSelection = when {
    current != null && !current.collapsed && (clicked == null || clicked in current.min..current.max) -> current
    clicked != null -> TextSelection(clicked)
    else -> current ?: TextSelection(0)
}

/**
 * The range and link the menu's link command opens the link panel on. A link already there is
 * edited whole: the one the click landed on, or the one the selection lies in. Otherwise a selection
 * is linked as it is, and with neither there is nothing to link. A target with an address is a link
 * already there, which the command edits rather than inserts.
 */
internal fun linkEditFor(request: TextMenuRequest, text: RichTextBuffer?): Pair<TextSelection, LinkTarget>? {
    text ?: return null
    val selection = request.selection
    val link = if (selection.collapsed) request.link
        else text.linkSpans().firstOrNull { selection.min >= it.start && selection.max <= it.end }
    if (link != null && link.end <= text.text.length) {
        return TextSelection(link.start, link.end) to LinkTarget(text.text.substring(link.start, link.end), link.href)
    }
    return if (selection.collapsed) null else selection to text.select(selection).linkTarget
}

/**
 * The text box right-click menu: text editing commands plus whole-box Copy and Delete.
 * Cut and Copy need a selection and the pastes need text on the clipboard. Insert link needs a
 * selection too; on a link already there, or a selection inside one, it is Edit link.
 */
@Composable
internal fun TextContextMenu(
    request: TextMenuRequest?,
    state: WorkspaceState,
    clipboard: TextClipboardActions,
    onEditorCommand: ((WorkspaceState) -> WorkspaceState) -> Unit,
    onLinkRequest: (String, TextSelection, LinkTarget) -> Unit,
    onDeleteBox: (String) -> Unit,
    onClose: () -> Unit,
) {
    // Asked once per opening: reading the system clipboard is not free.
    val canPaste = remember(request) { request != null && clipboard.canPaste() }
    // The keys shown are the ones in force, which Settings → Hardware can change.
    val bindings = LocalKeyBindings.current
    ContextMenu(
        anchor = request?.at,
        onDismiss = {
            onClose()
            request?.let { onEditorCommand { current -> current.selectText(it.selection) } }
        },
    ) {
        val selection = request?.selection ?: TextSelection(0)
        ContextMenuItem(
            label = Strings.cut,
            icon = DocumentSymbols.ContentCut,
            shortcut = bindings.primary(ShortcutAction.Cut)?.label,
            enabled = !selection.collapsed,
            onClick = {
                onClose()
                clipboard.cut(state, selection)
            },
            modifier = Modifier.testTag(TextMenuTags.Cut),
        )
        ContextMenuItem(
            label = Strings.copy,
            icon = DocumentSymbols.ContentCopy,
            shortcut = bindings.primary(ShortcutAction.Copy)?.label,
            enabled = !selection.collapsed,
            onClick = {
                onClose()
                clipboard.copy(state, selection)
            },
            modifier = Modifier.testTag(TextMenuTags.Copy),
        )
        ContextMenuItem(
            label = Strings.paste,
            icon = DocumentSymbols.ContentPaste,
            shortcut = bindings.primary(ShortcutAction.Paste)?.label,
            enabled = canPaste,
            onClick = {
                onClose()
                clipboard.paste(selection, keepFormatting = true)
            },
            modifier = Modifier.testTag(TextMenuTags.Paste),
        )
        ContextMenuItem(
            label = Strings.paste_as_plain_text,
            icon = ContextSymbols.PasteAsText,
            shortcut = bindings.primary(ShortcutAction.PastePlainText)?.label,
            enabled = canPaste,
            onClick = {
                onClose()
                clipboard.paste(selection, keepFormatting = false)
            },
            modifier = Modifier.testTag(TextMenuTags.PastePlainText),
        )
        ContextMenuDivider()
        val linkEdit = request?.let { linkEditFor(it, state.richTextFor(it.outlineId)) }
        if (linkEdit != null) {
            val (range, target) = linkEdit
            val existing = target.url != null
            ContextMenuItem(
                label = if (existing) Strings.edit_link else Strings.insert_link,
                icon = DocumentSymbols.Link,
                onClick = {
                    onClose()
                    request?.let { onLinkRequest(it.outlineId, range, target) }
                },
                modifier = Modifier.testTag(if (existing) TextMenuTags.EditLink else TextMenuTags.InsertLink),
            )
        }
        if (!selection.collapsed) {
            ContextMenuItem(
                label = Strings.clear_formatting,
                icon = DocumentSymbols.FormatClear,
                onClick = {
                    onClose()
                    request?.let { onEditorCommand { current ->
                        current.focusTextBox(it.outlineId).selectText(it.selection).clearSelectedFormatting()
                    } }
                },
                modifier = Modifier.testTag(TextMenuTags.ClearFormatting),
            )
        }
        if (linkEdit != null || !selection.collapsed) ContextMenuDivider()
        ContextMenuItem(
            label = Strings.select_all,
            icon = ContextSymbols.SelectAll,
            shortcut = bindings.primary(ShortcutAction.SelectAll)?.label,
            onClick = {
                onClose()
                request?.let { onEditorCommand { current -> current.selectAllTextBox(it.outlineId) } }
            },
            modifier = Modifier.testTag(TextMenuTags.SelectAll),
        )
        ContextMenuDivider()
        ContextMenuItem(
            label = Strings.copy_text_box,
            icon = DocumentSymbols.ContentCopy,
            onClick = {
                onClose()
                request?.let {
                    onEditorCommand { current -> current.copyTextBox(it.outlineId) }
                    clipboard.markCanvasCopy()
                }
            },
            modifier = Modifier.testTag(TextMenuTags.CopyBox),
        )
        ContextMenuItem(
            label = Strings.delete_text_box,
            icon = ObjectSymbols.Delete,
            destructive = true,
            onClick = {
                onClose()
                request?.let { onDeleteBox(it.outlineId) }
            },
            modifier = Modifier.testTag(TextMenuTags.DeleteBox),
        )
    }
}
