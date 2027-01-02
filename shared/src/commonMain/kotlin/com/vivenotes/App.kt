package com.vivenotes

import com.vivenotes.localization.Strings
import com.vivenotes.workspace.InkSettings
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import com.vivenotes.ai.AiModels
import com.vivenotes.data.ClipboardHtml
import com.vivenotes.data.NotebookFiles
import com.vivenotes.data.PictureLibrary
import com.vivenotes.data.VideoThumbnailSource
import com.vivenotes.diagnostics.DebugLog
import com.vivenotes.ui.canvas.LocalClipboardHtml
import com.vivenotes.ui.shell.WorkspaceScreen
import com.vivenotes.ui.account.AccountHost
import com.vivenotes.ui.ribbon.settings.InterfaceSettings
import com.vivenotes.ui.theme.ReportDarkTheme
import com.vivenotes.ui.theme.ViveNotesTheme
import com.vivenotes.ui.update.AppUpdates
import com.vivenotes.ui.update.UpdateDialog
import com.vivenotes.ui.components.WavyLoadingIndicator
import com.vivenotes.workspace.KeyBindings
import com.vivenotes.workspace.InputSettings
import com.vivenotes.workspace.ViewSettings
import com.vivenotes.workspace.EditorDefaults
import com.vivenotes.workspace.ShapeRecognitionSettings
import com.vivenotes.workspace.ShapeToolSettings
import com.vivenotes.workspace.WorkspaceSession
import com.vivenotes.workspace.WorkspaceState

/** Semantics identifiers for the application root. */
object AppTestTags {
    const val Opening = "app-opening"
}

/**
 * The ViveNotes workspace over its stored notes: what every application window shows. [pictures]
 * is the platform's picture storage and chooser; without it pictures cannot be inserted or shown.
 * [notebookFiles] likewise carries the File tab's `.vive` export and import.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun App(
    session: WorkspaceSession,
    pictures: PictureLibrary? = null,
    interfaceSettings: InterfaceSettings = InterfaceSettings(),
    onInterfaceSettingsChange: (InterfaceSettings) -> Unit = {},
    viewSettings: ViewSettings = ViewSettings(),
    onViewSettingsChange: (ViewSettings) -> Unit = {},
    keyBindings: KeyBindings = KeyBindings.Default,
    onKeyBindingsChange: (KeyBindings) -> Unit = {},
    /** This device's Settings → Hardware input choices, and where changes to them go. */
    inputSettings: InputSettings = InputSettings(),
    onInputSettingsChange: (InputSettings) -> Unit = {},
    onEditorDefaultsChange: (EditorDefaults) -> Unit = {},
    onShapeSettingsChange: (ShapeToolSettings) -> Unit = {},
    onInkSettingsChange: (InkSettings) -> Unit = {},
    /** Where Settings → Shape recognition persists its main switch and per-kind choices. */
    onRecognitionSettingsChange: (ShapeRecognitionSettings) -> Unit = {},
    /** The platform's `.vive` file dialogs; without them notebooks cannot be exported or imported. */
    notebookFiles: NotebookFiles? = null,
    thumbnails: VideoThumbnailSource? = null,
    /** The platform's account and sync feature; without it the account button opens nothing. */
    accountHost: AccountHost? = null,
    /** The platform's recognition models, for Settings → Models. */
    aiModels: AiModels? = null,
    drawMath: com.vivenotes.ui.ribbon.draw.DrawMath? = null,
    /** Convert to text's reader of pictures; without it the picture toolkit offers no conversion. */
    pictureReader: com.vivenotes.picturereading.PictureReader? = null,
    appVersion: String = Strings.development,
    search: com.vivenotes.search.ContentSearchService? = null,
    /** Spell checking of handwriting and the personal dictionary; without it neither is offered. */
    spelling: com.vivenotes.spelling.InkSpelling? = null,
    debugLog: DebugLog = remember { DebugLog() },
    developmentBuild: Boolean = false,
    pdfExporter: com.vivenotes.pdf.PdfExportService? = null,
    /** File ▸ Import ▸ File's reader of other apps' documents; without it the command is unavailable. */
    fileImporter: com.vivenotes.fileimport.FileImportService? = null,
    /** The system clipboard's HTML, for pasting another app's formatting; without it, its text comes plain. */
    clipboardHtml: ClipboardHtml? = null,
    /** Told whether the app shows its dark look, as it changes, for the window frame around it. */
    onDarkThemeChange: (Boolean) -> Unit = {},
    /** The platform's updater: its dialog opens over the workspace once the notebooks are open, and About checks with it. */
    updates: AppUpdates? = null,
    /** The setup the first launch is doing in the background, for the top bar's badge. */
    firstLaunchTasks: kotlinx.coroutines.flow.Flow<Set<com.vivenotes.startup.FirstLaunchTask>>? = null,
) {
    val state by session.state.collectAsState()
    val fileActions = remember(session, notebookFiles, pdfExporter, fileImporter) {
        notebookFiles?.let { session.fileActions(it, pdfExporter, fileImporter) }
    }
    val systemDarkTheme = isSystemInDarkTheme()
    val darkTheme = interfaceSettings.darkTheme ?: systemDarkTheme
    ViveNotesTheme(darkTheme = darkTheme) {
        val workspace = state
        if (workspace == null) {
            ReportDarkTheme(darkTheme, onDarkThemeChange)
            Box(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
                contentAlignment = Alignment.Center,
            ) {
                WavyLoadingIndicator(
                    Modifier.testTag(AppTestTags.Opening).semantics { contentDescription = Strings.opening_your_notebooks },
                )
            }
        } else CompositionLocalProvider(LocalClipboardHtml provides clipboardHtml) {
            Box(Modifier.fillMaxSize()) {
                WorkspaceScreen(state = workspace, onStateChange = session::update, navigation = session,
                    pictures = pictures, thumbnails = thumbnails,
                    interfaceSettings = interfaceSettings, onInterfaceSettingsChange = onInterfaceSettingsChange,
                    systemDarkTheme = systemDarkTheme,
                    viewSettings = viewSettings, onViewSettingsChange = onViewSettingsChange,
                    onEditorDefaultsChange = onEditorDefaultsChange,
                    onShapeSettingsChange = onShapeSettingsChange,
                    onInkSettingsChange = onInkSettingsChange,
                    onRecognitionSettingsChange = onRecognitionSettingsChange,
                    keyBindings = keyBindings, onKeyBindingsChange = onKeyBindingsChange,
                    inputSettings = inputSettings, onInputSettingsChange = onInputSettingsChange,
                    fileActions = fileActions,
                    accountHost = accountHost, aiModels = aiModels, drawMath = drawMath, pictureReader = pictureReader,
                    appVersion = appVersion, search = search, onOpenSearchPage = session::openSearchPage,
                    spelling = spelling,
                    debugLog = debugLog, developmentBuild = developmentBuild, onDarkThemeChange = onDarkThemeChange,
                    updates = updates, firstLaunchTasks = firstLaunchTasks)
                updates?.let { UpdateDialog(it) }
            }
        }
    }
}

/** The in-memory sample workspace, for previews and the dormant web template. Nothing is stored. */
@Composable
@Preview
fun SampleApp() {
    var workspace by remember { mutableStateOf(WorkspaceState.demo()) }

    ViveNotesTheme {
        WorkspaceScreen(state = workspace, onStateChange = { workspace = it(workspace) },
            interfaceSettings = InterfaceSettings())
    }
}
