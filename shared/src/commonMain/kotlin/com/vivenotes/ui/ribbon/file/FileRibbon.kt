package com.vivenotes.ui.ribbon.file

import com.vivenotes.localization.Strings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.vivenotes.ui.components.ScaledDropdownMenu
import com.vivenotes.ui.icons.NavigationSymbols
import com.vivenotes.ui.icons.ObjectSymbols
import com.vivenotes.ui.icons.ViewSymbols
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.vivenotes.ui.icons.exportNotebookGlyph
import com.vivenotes.ui.icons.importNotebookGlyph
import com.vivenotes.ui.icons.versionHistoryGlyph
import com.vivenotes.ui.icons.deletedItemsGlyph
import com.vivenotes.ui.icons.deleteNotebookGlyph
import com.vivenotes.ui.icons.closeNotebookGlyph
import com.vivenotes.ui.icons.closedNotebooksGlyph
import com.vivenotes.ui.icons.exportPdfGlyph
import com.vivenotes.ui.ribbon.RibbonBar
import com.vivenotes.ui.ribbon.RibbonCommand
import com.vivenotes.ui.ribbon.RibbonDivider
import com.vivenotes.ui.ribbon.ribbonStyle
import com.vivenotes.workspace.FileActions
import com.vivenotes.workspace.FilePane

/** Android's `FileTags`, for the commands that are ported. */
object FileRibbonTags {
    const val ExportPdf = "file-export-pdf"
    const val ExportNotebook = "file-export-notebook"

    /** The Import button, whose menu holds [ImportNotebook], [ImportFile] and [ImportTextFromImage]. */
    const val Import = "file-import"
    const val ImportNotebook = "file-import-notebook"
    const val ImportFile = "file-import-file"
    const val ImportTextFromImage = "file-import-text-from-image"
    const val TransferDialog = "file-transfer-dialog"
    const val TransferBackdrop = "file-transfer-backdrop"
    const val TransferProgress = "file-transfer-progress"
    const val TransferOk = "file-transfer-ok"
    const val VersionHistory = "file-version-history"
    const val DeletedItems = "file-deleted-items"
    const val ClosedNotebooks = "file-closed-notebooks"
    const val CloseNotebook = "file-close-notebook"
    const val DeleteNotebook = "file-delete-notebook"
    fun icon(command: String) = "$command-icon"
}

/**
 * The File tab in Android's order.
 */
@Composable
internal fun FileRibbon(
    /** Whether a section is open, and with it the notebook Export Notebook writes. */
    notebookOpen: Boolean,
    pageOpen: Boolean,
    /** A transfer is under way: another waits until it ends. */
    transferRunning: Boolean,
    actions: FileActions?,
    onCloseNotebook: () -> Unit,
    onDeleteNotebook: () -> Unit,
    onExportPdf: () -> Unit = {},
    /** Import ▸ File: a document's pages onto the open page. */
    onImportFile: () -> Unit = {},
    /** Import ▸ Text from image: an image file's text onto the open page; null where nothing can read pictures. */
    onImportTextFromImage: (() -> Unit)? = null,
    /** An editable page is open and no picture is being read: an image's text can land. */
    textFromImageAvailable: Boolean = false,
) {
    val accent = ribbonStyle.accent
    val neutral = ribbonStyle.normalText
    val exportIcon = remember(neutral, accent) { exportNotebookGlyph(neutral, accent) }
    val importIcon = remember(neutral, accent) { importNotebookGlyph(neutral, accent) }
    val historyIcon = remember(neutral, accent) { versionHistoryGlyph(neutral, accent) }
    val recoveredIcon = remember(neutral) { deletedItemsGlyph(neutral, Color(0xFF73DD83)) }
    val deleteIcon = remember(neutral) { deleteNotebookGlyph(neutral, Color(0xFFE94C4F)) }
    val closeIcon = remember(neutral, accent) { closeNotebookGlyph(neutral, accent) }
    val closedIcon = remember(neutral, accent) { closedNotebooksGlyph(neutral, accent) }
    val pdfIcon = remember(neutral, accent) { exportPdfGlyph(neutral, accent) }
    RibbonBar {
        FileCommand(Strings.export_pdf, pdfIcon, FileRibbonTags.ExportPdf,
            actions?.pdfExporter != null && pageOpen && !transferRunning, twoTone = true, onClick = onExportPdf)
        RibbonDivider()
        FileCommand(Strings.version_history, historyIcon, FileRibbonTags.VersionHistory,
            actions != null && pageOpen && !transferRunning, twoTone = true) { actions?.openPane(FilePane.VersionHistory) }
        FileCommand(Strings.deleted_items, recoveredIcon, FileRibbonTags.DeletedItems,
            actions != null && !transferRunning, twoTone = true) { actions?.openPane(FilePane.DeletedItems) }
        FileCommand(Strings.closed_notebooks, closedIcon, FileRibbonTags.ClosedNotebooks,
            actions != null && !transferRunning, twoTone = true) { actions?.openPane(FilePane.ClosedNotebooks) }
        RibbonDivider()
        FileCommand(Strings.close_notebook, closeIcon, FileRibbonTags.CloseNotebook,
            actions != null && notebookOpen && !transferRunning, twoTone = true, onClick = onCloseNotebook)
        RibbonCommand(
            label = Strings.export_notebook,
            onClick = { actions?.exportNotebook() },
            enabled = actions != null && notebookOpen && !transferRunning,
            modifier = Modifier.testTag(FileRibbonTags.ExportNotebook),
        ) { TwoToneIcon(exportIcon) }
        ImportButton(
            enabled = (actions != null || onImportTextFromImage != null) && !transferRunning,
            notebookAvailable = actions != null,
            fileAvailable = actions?.fileImporter != null && pageOpen,
            icon = importIcon,
            onImportNotebook = { actions?.importNotebook() },
            onImportFile = onImportFile,
            onImportTextFromImage = onImportTextFromImage,
            textFromImageAvailable = textFromImageAvailable,
        )
        RibbonDivider()
        FileCommand(Strings.delete_notebook, deleteIcon, FileRibbonTags.DeleteNotebook,
            actions != null && notebookOpen && !transferRunning, twoTone = true, onClick = onDeleteNotebook)
    }
}

/**
 * Bringing something in: a notebook, which is always possible, or a file's pages or an image's text,
 * which need an open page to land on. Android's `ImportButton`, with Text from image added: Android
 * has no reader of pictures.
 */
@Composable
private fun ImportButton(
    enabled: Boolean,
    notebookAvailable: Boolean,
    fileAvailable: Boolean,
    icon: ImageVector,
    onImportNotebook: () -> Unit,
    onImportFile: () -> Unit,
    onImportTextFromImage: (() -> Unit)?,
    textFromImageAvailable: Boolean,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        RibbonCommand(
            label = Strings.import,
            onClick = { open = true },
            active = open,
            enabled = enabled,
            dropdown = true,
            modifier = Modifier.testTag(FileRibbonTags.Import),
        ) { TwoToneIcon(icon) }
        ScaledDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(Strings.import_file_notebook) },
                leadingIcon = { Icon(NavigationSymbols.Book, contentDescription = null, modifier = Modifier.size(18.dp)) },
                enabled = notebookAvailable,
                onClick = {
                    open = false
                    onImportNotebook()
                },
                modifier = Modifier.testTag(FileRibbonTags.ImportNotebook),
            )
            DropdownMenuItem(
                text = { Text(Strings.import_file_file) },
                leadingIcon = { Icon(ViewSymbols.Article, contentDescription = null, modifier = Modifier.size(18.dp)) },
                enabled = fileAvailable,
                onClick = {
                    open = false
                    onImportFile()
                },
                modifier = Modifier.testTag(FileRibbonTags.ImportFile),
            )
            if (onImportTextFromImage != null) DropdownMenuItem(
                text = { Text(Strings.import_text_from_image) },
                leadingIcon = { Icon(ObjectSymbols.ConvertToText, contentDescription = null, modifier = Modifier.size(18.dp)) },
                enabled = textFromImageAvailable,
                onClick = {
                    open = false
                    onImportTextFromImage()
                },
                modifier = Modifier.testTag(FileRibbonTags.ImportTextFromImage),
            )
        }
    }
}

@Composable
private fun FileCommand(label: String, icon: ImageVector, tag: String, enabled: Boolean,
    twoTone: Boolean = false, onClick: () -> Unit) {
    RibbonCommand(label = label, onClick = onClick, enabled = enabled,
        modifier = Modifier.testTag(tag)) {
        Icon(icon, contentDescription = null,
            tint = if (twoTone) Color.Unspecified else LocalContentColor.current,
            modifier = Modifier.size(18.dp).testTag(FileRibbonTags.icon(tag)))
    }
}

@Composable
private fun TwoToneIcon(icon: ImageVector) {
    Icon(icon, contentDescription = null, tint = Color.Unspecified, modifier = Modifier.size(18.dp))
}
