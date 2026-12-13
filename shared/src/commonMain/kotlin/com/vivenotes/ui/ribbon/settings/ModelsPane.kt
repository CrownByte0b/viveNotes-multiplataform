package com.vivenotes.ui.ribbon.settings

import com.vivenotes.localization.Strings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.vivenotes.ai.AiModelCatalog
import com.vivenotes.ai.AiModelInstallState
import com.vivenotes.ai.AiModels
import com.vivenotes.ai.FormulaEngine
import com.vivenotes.ai.HardwareReport
import com.vivenotes.ai.PictureReaderModel
import com.vivenotes.ai.displayName
import com.vivenotes.ai.formatModelBytes
import com.vivenotes.ai.pictureReaderRunsOn
import com.vivenotes.ai.strength
import com.vivenotes.search.ContentSearchService
import com.vivenotes.search.SearchIndexCounts
import com.vivenotes.ui.components.PaneGroup
import com.vivenotes.ui.components.ToolPane
import com.vivenotes.ui.components.WavyLoadingIndicator
import com.vivenotes.ui.icons.ObjectSymbols
import com.vivenotes.ui.icons.SettingsSymbols
import com.vivenotes.ui.icons.ViewSymbols
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import multiplataform_vive.shared.generated.resources.Res
import multiplataform_vive.shared.generated.resources.search_index_pages_read
import multiplataform_vive.shared.generated.resources.search_index_pictures_read
import org.jetbrains.compose.resources.pluralStringResource

/** Semantics identifiers for the Models pane. */
object ModelsTags {
    const val Open = "settings-models"
    const val TextModel = "models-text"
    const val BestModel = "models-best"
    const val BestModelReading = "models-best-reading"
    fun formula(engine: FormulaEngine): String = "models-formula-${engine.name}"
    fun download(engine: FormulaEngine): String = "models-formula-download-${engine.name}"
    fun delete(engine: FormulaEngine): String = "models-formula-delete-${engine.name}"
    fun use(engine: FormulaEngine): String = "models-formula-use-${engine.name}"
    fun progress(engine: FormulaEngine): String = "models-formula-progress-${engine.name}"
    fun progressIndicator(engine: FormulaEngine): String = "${progress(engine)}-indicator"
    const val PictureLayout = "models-picture-layout"
    const val PictureLayoutDownload = "models-picture-layout-download"
    const val PictureLayoutDelete = "models-picture-layout-delete"
    const val PictureLayoutProgress = "models-picture-layout-progress"
    const val PictureReader = "models-picture-reader"
    const val PictureReaderDownload = "models-picture-reader-download"
    const val PictureReaderDelete = "models-picture-reader-delete"
    const val PictureReaderProgress = "models-picture-reader-progress"
    const val PictureReaderNeeds = "models-picture-reader-needs"
    const val HandwritingIndex = "models-search-handwriting"
    const val HandwritingIndexClear = "models-search-handwriting-clear"
    const val PictureIndex = "models-search-pictures"
    const val PictureIndexClear = "models-search-pictures-clear"
    const val Spelling = "models-spelling"
}

/**
 * Settings → Models, docked beside the canvas: Android's Integrated pane. Its Math group opens with
 * "Give me the best", which reads this computer's hardware when pressed and hands the reading to
 * [onOfferBestModel] for [BestModelDialog], then lists the formula recognition models, one row
 * each — Download until installed, then Use and Delete, with the model in use marked "In use". OCR
 * is the bundled text recognizer, which has nothing to do, and Convert to text's layout model.
 * Multimodal is PaddleOCR-VL, which reads pictures whole. The layout model and PaddleOCR-VL are
 * desktop additions: Download, then Delete. PaddleOCR-VL's Download is offered only on a computer
 * that runs it ([PictureReaderRow]). Search counts the handwriting and picture readings Search has
 * stored, each with Clear (Android's "Read every … again").
 */
@Composable
internal fun ModelsPane(
    models: AiModels?,
    search: ContentSearchService? = null,
    onOfferBestModel: (HardwareReport) -> Unit = {},
    /** Handwriting spell checking, which reads the open page with the text model; none, no switch. */
    spelling: com.vivenotes.spelling.InkSpelling? = null,
    onClose: () -> Unit,
) {
    ToolPane(title = Strings.models, onClose = onClose) {
        if (models != null) {
            val state by models.state.collectAsState()
            PaneGroup(Strings.math) {
                BestModelButton(models, enabled = state.packagesChecked, onOffer = onOfferBestModel)
                FormulaEngine.entries.forEach { engine ->
                    val install = state.formula(engine)
                    FormulaModelRow(
                        engine = engine,
                        install = install,
                        inUse = engine == state.formulaEngine && install == AiModelInstallState.Installed,
                        first = false,
                        onDownload = { models.download(engine) },
                        onDelete = { models.delete(engine) },
                        onUse = { models.selectFormulaEngine(engine) },
                    )
                }
            }
            PaneGroup(Strings.ocr_group) {
                TextModelRow(state.handwritingText)
                PictureLayoutRow(state.pictureLayout, onDownload = models::downloadPictureLayout,
                    onDelete = models::deletePictureLayout)
            }
            if (models.pictureReaderBytes > 0) {
                PaneGroup(Strings.multimodal_group) {
                    PictureReaderRow(models, state.pictureReader)
                }
            }
        }
        if (search != null) SearchIndexGroup(search)
        if (spelling != null) SpellingGroup(spelling)
    }
}

/** Android's Handwriting spelling section: whether the open page's handwritten words are checked. */
@Composable
private fun ColumnScope.SpellingGroup(spelling: com.vivenotes.spelling.InkSpelling) {
    val enabled by spelling.enabled.collectAsState()
    PaneGroup(Strings.spelling_section) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                .toggleable(value = enabled, role = Role.Switch, onValueChange = spelling::setEnabled)
                .testTag(ModelsTags.Spelling)
                .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(Strings.spelling_enable, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface)
                Text(Strings.spelling_enable_detail, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // The row is the control; the switch only shows its state.
            Switch(checked = enabled, onCheckedChange = null)
        }
    }
}

/**
 * "Give me the best": reads this computer's memory, processor and graphics, then hands the reading
 * on for [BestModelDialog]. The reading happens on the press; nothing reads the hardware at launch.
 *
 * Disabled until the launch has checked the packages ([enabled]), so the dialog never offers to
 * download a model that is about to turn out installed, and while a reading runs — a wave in place
 * of its icon — so a second press cannot ask twice.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun BestModelButton(models: AiModels, enabled: Boolean, onOffer: (HardwareReport) -> Unit) {
    val scope = rememberCoroutineScope()
    var reading by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
        FilledTonalButton(
            onClick = {
                reading = true
                scope.launch {
                    try {
                        models.readHardware()?.let(onOffer)
                    } finally {
                        reading = false
                    }
                }
            },
            enabled = enabled && !reading,
            shape = MaterialTheme.shapes.small,
            contentPadding = CompactButtonPadding,
            modifier = Modifier.fillMaxWidth().testTag(ModelsTags.BestModel),
        ) {
            if (reading) {
                WavyLoadingIndicator(Modifier.testTag(ModelsTags.BestModelReading), size = 16.dp,
                    color = LocalContentColor.current)
            } else {
                Icon(SettingsSymbols.Memory, contentDescription = null, modifier = Modifier.size(16.dp))
            }
            Spacer(Modifier.width(6.dp))
            Text(Strings.give_me_the_best)
        }
    }
}

/**
 * What Search has read and stored, with Clear for each. The readings are derived, so clearing loses
 * nothing but the time to read again, which the next search does.
 */
@Composable
private fun ColumnScope.SearchIndexGroup(search: ContentSearchService) {
    val counts by remember(search) { search.indexCounts() }.collectAsState(SearchIndexCounts())
    PaneGroup(Strings.search) {
        IndexRow(
            title = Strings.handwriting,
            detail = pluralStringResource(Res.plurals.search_index_pages_read, counts.handwritingPages, counts.handwritingPages),
            stored = counts.handwritingPages,
            rowTag = ModelsTags.HandwritingIndex,
            clearTag = ModelsTags.HandwritingIndexClear,
            first = true,
            onClear = search::clearHandwriting,
        )
        IndexRow(
            title = Strings.text_in_pictures,
            detail = pluralStringResource(Res.plurals.search_index_pictures_read, counts.pictures, counts.pictures),
            stored = counts.pictures,
            rowTag = ModelsTags.PictureIndex,
            clearTag = ModelsTags.PictureIndexClear,
            first = false,
            onClear = search::clearPictureText,
        )
    }
}

/**
 * One kind of stored reading: how many, with Clear beside it on the same line so the row stays as
 * short as a settings row. Clear waits for nothing but the delete.
 */
@Composable
private fun IndexRow(
    title: String,
    detail: String,
    stored: Int,
    rowTag: String,
    clearTag: String,
    first: Boolean,
    onClear: suspend () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var clearing by remember { mutableStateOf(false) }
    if (!first) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp).semantics(mergeDescendants = true) {}
            .padding(horizontal = 12.dp, vertical = 6.dp).testTag(rowTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(
            onClick = {
                clearing = true
                scope.launch { try { onClear() } finally { clearing = false } }
            },
            enabled = stored > 0 && !clearing,
            shape = MaterialTheme.shapes.small,
            contentPadding = CompactButtonPadding,
            modifier = Modifier.testTag(clearTag),
        ) { Text(Strings.clear) }
    }
}

/**
 * Convert to text's layout model, below the bundled OCR it works with: downloaded or deleted, never
 * chosen.
 */
@Composable
private fun PictureLayoutRow(install: AiModelInstallState, onDownload: () -> Unit, onDelete: () -> Unit) {
    PackageRow(
        title = Strings.pp_doclayoutv3,
        detail = Strings.finds_titles_paragraphs_formulas_and_tables_value(formatModelBytes(AiModelCatalog.pictureLayoutBytes)),
        install = install,
        tags = PackageTags(ModelsTags.PictureLayout, ModelsTags.PictureLayoutDownload,
            ModelsTags.PictureLayoutDelete, ModelsTags.PictureLayoutProgress),
        first = false,
        onDownload = onDownload,
        onDelete = onDelete,
    )
}

/**
 * PaddleOCR-VL's row. While it offers a download — not installed, or its download failed — the
 * row reads this computer's hardware, the only reading besides "Give me the best"'s press, and
 * offers Download only where the computer meets the model's minimum ([pictureReaderRunsOn]): never
 * on integrated graphics alone. Elsewhere it says what the model needs instead. Until the reading
 * is in it offers nothing — after a Delete too, where the answer starts over rather than carrying
 * on from the installed model; a platform that cannot read its hardware is offered the download.
 */
@Composable
private fun PictureReaderRow(models: AiModels, install: AiModelInstallState) {
    val offersDownload = install == AiModelInstallState.NotInstalled || install is AiModelInstallState.Failed
    val runsHere = remember(offersDownload) { mutableStateOf<Boolean?>(if (offersDownload) null else true) }
    LaunchedEffect(runsHere) {
        if (offersDownload) runsHere.value = models.readHardware()?.let(::pictureReaderRunsOn) ?: true
    }
    val minimum = PictureReaderModel.requirements.minimum
    PackageRow(
        title = Strings.paddleocr_vl,
        detail = Strings.reads_pictures_on_the_graphics_card_value(formatModelBytes(models.pictureReaderBytes)),
        install = install,
        tags = PackageTags(ModelsTags.PictureReader, ModelsTags.PictureReaderDownload,
            ModelsTags.PictureReaderDelete, ModelsTags.PictureReaderProgress),
        first = true,
        onDownload = models::downloadPictureReader,
        onDelete = models::deletePictureReader,
        downloadable = runsHere.value,
        needs = Strings.needs_a_graphics_card_value(minimum.cardText, minimum.memoryText, minimum.threads),
        needsTag = ModelsTags.PictureReaderNeeds,
    )
}

/** A row's test tags: the row, its Download (and Retry), its Delete, its progress line. */
private class PackageTags(val row: String, val download: String, val delete: String, val progress: String)

/**
 * A package that is only downloaded or deleted, never chosen: the layout model and PaddleOCR-VL.
 * Where [downloadable] is false, [needs] stands in for Download and Retry; while it is null, neither
 * shows.
 */
@Composable
private fun PackageRow(
    title: String,
    detail: String,
    install: AiModelInstallState,
    tags: PackageTags,
    first: Boolean,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    downloadable: Boolean? = true,
    needs: String? = null,
    needsTag: String? = null,
) {
    @Composable
    fun DownloadOrNeeds(label: String) {
        when (downloadable) {
            true -> DownloadButton(label, tags.download, onDownload)
            false -> if (needs != null) {
                Text(needs, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = if (needsTag != null) Modifier.testTag(needsTag) else Modifier)
            }
            null -> {}
        }
    }
    ModelRow(title = title, detail = detail, first = first, modifier = Modifier.testTag(tags.row)) {
        when (install) {
            AiModelInstallState.Installed -> Row(Modifier.fillMaxWidth()) {
                Spacer(Modifier.weight(1f))
                DeleteButton(tags.delete, onDelete)
            }
            AiModelInstallState.NotInstalled -> DownloadOrNeeds(Strings.download)
            AiModelInstallState.Verifying -> ProgressLine(Strings.verifying, fraction = null, tags.progress)
            is AiModelInstallState.Downloading -> {
                val fraction = install.fraction
                ProgressLine(Strings.downloading_value((fraction * 100).roundToInt()), fraction, tags.progress)
            }
            is AiModelInstallState.Failed -> {
                ErrorLine(install.message)
                DownloadOrNeeds(Strings.retry)
            }
        }
    }
}

/** One formula model: what it is good at and its size, then what can be done with it. */
@Composable
private fun FormulaModelRow(
    engine: FormulaEngine,
    install: AiModelInstallState,
    inUse: Boolean,
    first: Boolean,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    onUse: () -> Unit,
) {
    ModelRow(
        title = engine.displayName,
        detail = Strings.value_value(engine.strength, formatModelBytes(AiModelCatalog.downloadBytes(engine))),
        first = first,
        modifier = Modifier.testTag(ModelsTags.formula(engine)),
    ) {
        when (install) {
            AiModelInstallState.Installed -> Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // The two rows are one choice, as Android's toggle buttons are: the model in use is
                // the checked one, in the accent colour, and pressing it again changes nothing.
                if (inUse) {
                    Button(
                        onClick = {},
                        shape = MaterialTheme.shapes.small,
                        contentPadding = CompactButtonPadding,
                        modifier = Modifier.semantics { selected = true }.testTag(ModelsTags.use(engine)),
                    ) {
                        Icon(ViewSymbols.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(Strings.in_use)
                    }
                } else {
                    FilledTonalButton(
                        onClick = onUse,
                        shape = MaterialTheme.shapes.small,
                        contentPadding = CompactButtonPadding,
                        modifier = Modifier.semantics { selected = false }.testTag(ModelsTags.use(engine)),
                    ) { Text(Strings.use) }
                }
                Spacer(Modifier.weight(1f))
                DeleteButton(ModelsTags.delete(engine), onDelete)
            }
            AiModelInstallState.NotInstalled -> DownloadButton(Strings.download, ModelsTags.download(engine), onDownload)
            AiModelInstallState.Verifying -> ProgressLine(Strings.verifying, fraction = null, ModelsTags.progress(engine))
            is AiModelInstallState.Downloading -> {
                val fraction = install.fraction
                ProgressLine(Strings.downloading_value((fraction * 100).roundToInt()), fraction, ModelsTags.progress(engine))
            }
            is AiModelInstallState.Failed -> {
                ErrorLine(install.message)
                DownloadButton(Strings.retry, ModelsTags.download(engine), onDownload)
            }
        }
    }
}

/** The bundled OCR. Nothing to download, delete or choose, so it only says what it is. */
@Composable
private fun TextModelRow(install: AiModelInstallState) {
    ModelRow(
        title = AiModelCatalog.TEXT_MODEL_NAME,
        detail = Strings.handwriting_and_pictures_value_built_in(formatModelBytes(AiModelCatalog.bundledTextBytes)),
        first = true,
        modifier = Modifier.testTag(ModelsTags.TextModel),
    ) {
        when (install) {
            is AiModelInstallState.Failed -> ErrorLine(install.message)
            AiModelInstallState.Verifying -> ProgressLine(Strings.verifying, fraction = null, tag = null)
            else -> {}
        }
    }
}

/** A row of a [PaneGroup]: a title, a detail line, then whatever the row offers below them. */
@Composable
private fun ModelRow(
    title: String,
    detail: String,
    first: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!first) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    // One item to a screen reader: the name, what it is, and any error, with its buttons apart.
    Column(modifier.fillMaxWidth().heightIn(min = 46.dp).semantics(mergeDescendants = true) {}
        .padding(horizontal = 12.dp, vertical = 10.dp)) {
        Text(title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.fillMaxWidth().padding(top = 8.dp), content = content)
    }
}

@Composable
private fun DeleteButton(tag: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        shape = MaterialTheme.shapes.small,
        contentPadding = CompactButtonPadding,
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
        modifier = Modifier.testTag(tag),
    ) {
        Icon(ObjectSymbols.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(Strings.delete)
    }
}

@Composable
private fun DownloadButton(label: String, tag: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        shape = MaterialTheme.shapes.small,
        contentPadding = CompactButtonPadding,
        modifier = Modifier.testTag(tag),
    ) {
        Icon(SettingsSymbols.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(label)
    }
}

/** Download progress uses determinate waves; verification uses indeterminate waves. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ProgressLine(label: String, fraction: Float?, tag: String?) {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}
        .then(if (tag != null) Modifier.testTag(tag) else Modifier)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(6.dp))
        val indicator = Modifier.fillMaxWidth()
            .then(if (tag != null) Modifier.testTag("$tag-indicator") else Modifier)
        if (fraction == null) {
            LinearWavyProgressIndicator(indicator)
        } else {
            LinearWavyProgressIndicator(progress = { fraction }, modifier = indicator)
        }
    }
}

@Composable
private fun ErrorLine(message: String) {
    Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    Spacer(Modifier.height(8.dp))
}

private val CompactButtonPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
