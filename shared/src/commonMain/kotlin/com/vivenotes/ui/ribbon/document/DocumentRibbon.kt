package com.vivenotes.ui.ribbon.document

import com.vivenotes.localization.Strings
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import com.vivenotes.model.Align
import com.vivenotes.model.BlockType
import com.vivenotes.model.Mark
import com.vivenotes.richtext.LinkTarget
import com.vivenotes.richtext.RichTextBuffer
import com.vivenotes.richtext.TextSelection
import com.vivenotes.ui.icons.DocumentSymbols
import com.vivenotes.ui.icons.fontColorGlyph
import com.vivenotes.ui.icons.rememberDocumentRibbonIcons
import com.vivenotes.ui.ribbon.RibbonBar
import com.vivenotes.ui.ribbon.RibbonDivider
import com.vivenotes.ui.ribbon.RibbonIcon
import com.vivenotes.ui.ribbon.ribbonStyle
import com.vivenotes.workspace.EditorDefaults
import kotlin.math.roundToInt

/** Android Document tab controls, in the same order and with the same icon artwork. */
internal object DocumentRibbonTags {
    const val Text = "document-text"
    const val Paste = "document-paste"
    const val Cut = "document-cut"
    const val Copy = "document-copy"
    const val FontFamily = "document-font-family"
    const val FontSize = "document-font-size"
    const val FontColor = "document-font-color"
    const val Highlight = "document-highlight"
    fun colorMenu(tag: String): String = "$tag-menu"
    const val ClearFormatting = "workspace-clear-formatting"
    const val DecreaseIndent = "document-decrease-indent"
    const val IncreaseIndent = "document-increase-indent"
    const val LineSpacing = "document-line-spacing"
    const val Styles = "workspace-document-styles"
    const val Equation = "document-equation"
    const val Link = "document-link"
    const val LinkPanel = "document-link-panel"
    const val LinkText = "document-link-text"
    const val LinkAddress = "document-link-address"
    const val LinkSubmit = "document-link-submit"
    const val LinkCancel = "document-link-cancel"
    const val Picture = "document-picture"
    const val PictureDevice = "document-picture-device"
    const val PictureOnline = "document-picture-online"
    const val PictureCamera = "document-picture-camera"
    const val PictureTextFromImage = "document-picture-text-from-image"

    fun blockType(type: BlockType): String = "workspace-document-block-${type.name}"
    fun alignment(align: Align): String = "workspace-document-align-${align.name}"
    fun lineSpacing(spacing: Float): String = "$LineSpacing-${(spacing * 100).roundToInt()}"
    fun mark(mark: Mark): String = "workspace-document-${mark::class.simpleName}"
}

/**
 * The editor range a ribbon press acts on, read as the pointer goes down: by the time the click
 * lands, the editor may have lost focus and collapsed its selection.
 */
internal fun Modifier.captureSelectionOnPress(
    selection: TextSelection?,
    onCapture: (TextSelection?) -> Unit,
): Modifier = pointerInput(selection) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        onCapture(selection)
        waitForUpOrCancellation(pass = PointerEventPass.Initial)
    }
}

@Composable
internal fun DocumentRibbon(
    richText: RichTextBuffer?,
    textToolArmed: Boolean,
    commands: DocumentCommands,
    colorSelection: DocumentColorSelection,
    fontFamily: String,
    fontSize: Int,
    defaults: EditorDefaults,
    onLinkRequest: (LinkEditorRequest) -> Unit,
    selectionMarks: Set<Mark>? = null,
    onSelectionCaptured: () -> Unit = {},
) {
    val (idle, active) = rememberDocumentRibbonIcons(ribbonStyle.normalText,
        ribbonStyle.activeText, ribbonStyle.accent)
    val marks = selectionMarks ?: richText?.activeMarks.orEmpty()
    val block = richText?.currentBlock
    val editable = richText != null
    var selectionAtPress by remember { mutableStateOf<TextSelection?>(null) }
    fun takeSelection(): TextSelection? {
        val captured = selectionAtPress
        selectionAtPress = null
        return captured
    }
    val hasRange = editable && (!richText.selection.collapsed || selectionAtPress?.collapsed == false)
    RibbonBar(Modifier.captureSelectionOnPress(richText?.selection) {
        selectionAtPress = it
        onSelectionCaptured()
    }, onOverflowToggle = { takeSelection()?.let(commands.keepSelection) }) {
        RibbonIcon(if (textToolArmed) active.insertText else idle.insertText, Strings.text,
            selected = textToolArmed, tag = DocumentRibbonTags.Text, twoTone = true,
            onClick = commands.toggleTextTool)
        RibbonDivider()
        RibbonIcon(DocumentSymbols.ContentPaste, Strings.paste, enabled = editable, tag = DocumentRibbonTags.Paste) { commands.paste(takeSelection()) }
        RibbonIcon(DocumentSymbols.ContentCut, Strings.cut, enabled = hasRange, tag = DocumentRibbonTags.Cut) { commands.cut(takeSelection()) }
        RibbonIcon(DocumentSymbols.ContentCopy, Strings.copy, enabled = hasRange, tag = DocumentRibbonTags.Copy) { commands.copy(takeSelection()) }
        RibbonDivider()
        RibbonPicker(
            label = Strings.font_family,
            current = fontFamily,
            default = defaults.fontFamily,
            choices = FontFamilies,
            enabled = commands.canChooseFont,
            selection = richText?.selection,
            tag = DocumentRibbonTags.FontFamily,
            onPick = commands.chooseFontFamily,
            onSetDefault = commands.setDefaultFontFamily,
        )
        RibbonPicker(
            label = Strings.font_size,
            current = fontSize.toString(),
            default = defaults.fontSize.toString(),
            choices = FontSizes.map { it.toString() to it.toString() },
            enabled = commands.canChooseFont,
            selection = richText?.selection,
            tag = DocumentRibbonTags.FontSize,
            onPick = { value, selection -> commands.chooseFontSize(value.toInt(), selection) },
            onSetDefault = { commands.setDefaultFontSize(it.toInt()) },
        )
        RibbonDivider()
        MarkButton(DocumentSymbols.FormatBold, Strings.bold, Mark.Bold, marks, editable) { commands.toggleMark(Mark.Bold, takeSelection()) }
        MarkButton(DocumentSymbols.FormatItalic, Strings.italic, Mark.Italic, marks, editable) { commands.toggleMark(Mark.Italic, takeSelection()) }
        MarkButton(DocumentSymbols.FormatUnderlined, Strings.underline, Mark.Underline, marks, editable) { commands.toggleMark(Mark.Underline, takeSelection()) }
        MarkButton(DocumentSymbols.FormatStrikethrough, Strings.strikethrough, Mark.Strikethrough, marks, editable) { commands.toggleMark(Mark.Strikethrough, takeSelection()) }
        val fontColor = colorSelection.font ?: 0xFFE53935.toInt()
        ColorPicker(
            label = Strings.font_colour,
            colors = TextColors,
            appliedColor = fontColor,
            enabled = editable,
            selection = richText?.selection,
            tag = DocumentRibbonTags.FontColor,
            icon = { neutral, swatch -> fontColorGlyph(neutral, swatch) },
            onApply = { selection -> commands.setMark(Mark.TextColor(fontColor), selection) },
            onPick = { value, selection ->
                colorSelection.font = value
                commands.setMark(Mark.TextColor(value), selection)
            },
            onClear = { selection ->
                colorSelection.font = null
                commands.clearMark(Mark.TextColor(0), selection)
            },
        )
        // Android's toggle: the marker lays its ink on text without it, takes it off text that has
        // it, and switches text marked in another colour to it. A swatch does the same with its own
        // colour, so the ringed one takes the highlight off, and becomes the marker's ink.
        val highlight = defaults.highlight
        val textHighlight = marks.firstNotNullOfOrNull { (it as? Mark.Highlight)?.argb }
        ColorPicker(
            label = Strings.highlight,
            colors = HighlightColors,
            appliedColor = highlight,
            enabled = editable,
            selection = richText?.selection,
            tag = DocumentRibbonTags.Highlight,
            icon = { _, _ -> DocumentSymbols.StylusHighlighter },
            onApply = { selection -> commands.toggleMark(Mark.Highlight(highlight), selection) },
            onPick = commands.pickHighlight,
            onClear = { selection -> commands.clearMark(Mark.Highlight(0), selection) },
            selected = textHighlight == highlight,
            ringed = textHighlight,
            menuLabel = Strings.highlight_colour,
            rotateIcon = true,
        )
        MarkButton(if (Mark.Subscript in marks) active.subscript else idle.subscript, Strings.subscript, Mark.Subscript, marks, editable, twoTone = true) { commands.toggleMark(Mark.Subscript, takeSelection()) }
        MarkButton(if (Mark.Superscript in marks) active.superscript else idle.superscript, Strings.superscript, Mark.Superscript, marks, editable, twoTone = true) { commands.toggleMark(Mark.Superscript, takeSelection()) }
        RibbonIcon(DocumentSymbols.FormatClear, Strings.clear_formatting, enabled = editable, tag = DocumentRibbonTags.ClearFormatting) { commands.clearFormatting(takeSelection()) }
        RibbonDivider()
        ListButton(if (block?.type == BlockType.Bullet) active.bulletList else idle.bulletList, Strings.bulleted_list, BlockType.Bullet, block?.type, editable) { commands.setBlockType(BlockType.Bullet, takeSelection()) }
        ListButton(if (block?.type == BlockType.Numbered) active.numberedList else idle.numberedList, Strings.numbered_list, BlockType.Numbered, block?.type, editable) { commands.setBlockType(BlockType.Numbered, takeSelection()) }
        ListButton(if (block?.type == BlockType.Todo) active.todoList else idle.todoList, Strings.to_do, BlockType.Todo, block?.type, editable) { commands.setBlockType(BlockType.Todo, takeSelection()) }
        RibbonIcon(DocumentSymbols.FormatIndentDecrease, Strings.decrease_indent, enabled = editable,
            tag = DocumentRibbonTags.DecreaseIndent) { commands.indent(-1, takeSelection()) }
        RibbonIcon(DocumentSymbols.FormatIndentIncrease, Strings.increase_indent, enabled = editable,
            tag = DocumentRibbonTags.IncreaseIndent) { commands.indent(1, takeSelection()) }
        RibbonDivider()
        AlignButton(DocumentSymbols.FormatAlignLeft, Strings.align_left, Align.Start, block?.align, editable) { commands.align(Align.Start, takeSelection()) }
        AlignButton(DocumentSymbols.FormatAlignCenter, Strings.align_centre, Align.Center, block?.align, editable) { commands.align(Align.Center, takeSelection()) }
        AlignButton(DocumentSymbols.FormatAlignRight, Strings.align_right, Align.End, block?.align, editable) { commands.align(Align.End, takeSelection()) }
        LineSpacingButton(block?.shownLineSpacing, editable, richText?.selection, commands.setLineSpacing)
        RibbonDivider()
        StylesPicker(block?.type ?: BlockType.Paragraph, idle.styles, editable, richText?.selection, commands.setBlockType)
        RibbonDivider()
        // An inline equation needs a LaTeX renderer on desktop; until then the button stays disabled.
        RibbonIcon(DocumentSymbols.Function, Strings.equation, enabled = false, tag = DocumentRibbonTags.Equation) {}
        LinkButton(
            enabled = editable,
            onClick = {
                val captured = takeSelection() ?: richText?.selection
                onLinkRequest(LinkEditorRequest(
                    captured,
                    captured?.let { richText?.select(it)?.linkTarget } ?: LinkTarget("", null),
                    commands.insertLink,
                ))
            },
        )
        PictureButton(enabled = commands.insertPicture != null, sources = commands.pictureSources,
            onTextFromImage = commands.textFromImage,
            textFromImageAvailable = commands.textFromImageAvailable) { source ->
            commands.insertPicture?.invoke(source)
        }
    }
}

@Composable
private fun MarkButton(
    icon: ImageVector,
    label: String,
    mark: Mark,
    active: Set<Mark>,
    enabled: Boolean,
    twoTone: Boolean = false,
    onClick: () -> Unit,
) = RibbonIcon(icon, label, mark in active, enabled, DocumentRibbonTags.mark(mark), twoTone, onClick = onClick)

@Composable
private fun ListButton(
    icon: ImageVector,
    label: String,
    type: BlockType,
    current: BlockType?,
    enabled: Boolean,
    onClick: () -> Unit,
) = RibbonIcon(icon, label, current == type, enabled, DocumentRibbonTags.blockType(type), twoTone = true, onClick = onClick)

@Composable
private fun AlignButton(
    icon: ImageVector,
    label: String,
    align: Align,
    current: Align?,
    enabled: Boolean,
    onClick: () -> Unit,
) = RibbonIcon(icon, label, current == align, enabled, DocumentRibbonTags.alignment(align), onClick = onClick)
