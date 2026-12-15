package com.vivenotes.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.vivenotes.App
import com.vivenotes.desktop.update.DesktopUpdates
import com.vivenotes.diagnostics.DebugLog
import java.awt.Frame

/**
 * The app in one window, whichever host shows it: the standard window and native Wayland's frame
 * both compose this, so the notes' services reach the app the same way in each. [window] owns the
 * file dialogs its pictures, notebooks, PDFs and imports open.
 */
@Composable
internal fun DesktopApp(
    notes: DesktopNotes,
    window: Frame?,
    log: DebugLog,
    developmentBuild: Boolean,
    updates: DesktopUpdates?,
    onDarkThemeChange: (Boolean) -> Unit,
) {
    App(notes.session, remember(window) { notes.pictures(window) }, notes.interfaceSettings,
        notes::updateInterfaceSettings, notes.viewSettings, notes::updateViewSettings,
        notes.keyBindings, notes::updateKeyBindings,
        inputSettings = notes.inputSettings, onInputSettingsChange = notes::updateInputSettings,
        notebookFiles = remember(window) { notes.notebookFiles(window) }, thumbnails = notes.thumbnails,
        pdfExporter = remember(window) { notes.pdfExporter(window) },
        fileImporter = remember(window) { notes.fileImporter(window) },
        onEditorDefaultsChange = notes::updateEditorDefaults,
        onShapeSettingsChange = notes::updateShapeSettings, onInkSettingsChange = notes::updateInkSettings,
        onRecognitionSettingsChange = notes::updateRecognitionSettings,
        accountHost = notes.sync?.accountHost,
        aiModels = notes.aiModels, drawMath = notes.drawMath, pictureReader = notes.pictureReader,
        search = notes.search, spelling = notes.spelling,
        appVersion = DesktopBuildInfo.version, debugLog = log, developmentBuild = developmentBuild,
        clipboardHtml = notes.clipboardHtml, onDarkThemeChange = onDarkThemeChange, updates = updates,
        firstLaunchTasks = notes.firstLaunchTasks)
}
