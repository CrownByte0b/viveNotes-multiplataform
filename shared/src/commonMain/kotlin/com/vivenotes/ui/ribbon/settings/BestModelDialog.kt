package com.vivenotes.ui.ribbon.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.vivenotes.ai.AiModelCatalog
import com.vivenotes.ai.AiModelInstallState
import com.vivenotes.ai.AiModels
import com.vivenotes.ai.AiModelsState
import com.vivenotes.ai.FormulaEngine
import com.vivenotes.ai.HardwareReport
import com.vivenotes.ai.PICTURE_READER_GRAPHICS_GIGABYTES
import com.vivenotes.ai.PictureReaderModel
import com.vivenotes.ai.WeightFormat
import com.vivenotes.ai.displayName
import com.vivenotes.ai.formatMemoryBytes
import com.vivenotes.ai.formatModelBytes
import com.vivenotes.ai.formatParameters
import com.vivenotes.ai.recommendModels
import com.vivenotes.ai.strength
import com.vivenotes.localization.Strings
import com.vivenotes.ui.components.DesktopDialogFrame
import com.vivenotes.ui.icons.SettingsSymbols
import kotlin.math.roundToInt

/** Semantics identifiers for "Give me the best"'s dialog. */
object BestModelTags {
    const val Dialog = "models-best-dialog"
    const val Hardware = "models-best-hardware"
    const val MemoryRow = "models-best-memory"
    const val ProcessorRow = "models-best-processor"
    const val GraphicsRow = "models-best-graphics"
    const val GraphicsCardSwitch = "models-best-graphics-card"
    const val MathCard = "models-best-math"
    const val PictureReaderCard = "models-best-picture-reader"
    const val PictureReaderNote = "models-best-picture-reader-note"
    const val Summary = "models-best-summary"
    const val Ok = "models-best-ok"
    const val Cancel = "models-best-cancel"
}

/**
 * "Give me the best"'s answer for the [report] its press just read: what this computer has, with
 * the graphics card switch under it where the platform offers the card's runtime, then the models
 * [recommendModels] picks for it, each with what OK would do about it, then OK.
 *
 * The Math model runs on the processor and PaddleOCR-VL on the graphics card, so each card gives
 * its model's parameters, weights and the memory it holds where it runs, and PaddleOCR-VL's names
 * the graphics card it would run on.
 * Where the platform offers PaddleOCR-VL and no graphics card is up to it, a line says why it is not
 * recommended. OK makes the Math model the one in use and downloads whatever is not installed; with
 * nothing to change there is only OK, which closes the dialog.
 *
 * The install states are read live, so a download that finishes while the dialog is open shows.
 */
@Composable
internal fun BestModelDialog(models: AiModels, report: HardwareReport, onDismiss: () -> Unit) {
    val state by models.state.collectAsState()
    val readerBytes = models.pictureReaderBytes
    val best = remember(report, readerBytes) { recommendModels(report, pictureReaderOffered = readerBytes > 0) }
    val math = best.math
    val mathInstall = state.formula(math)
    val mathInUse = math == state.formulaEngine && mathInstall == AiModelInstallState.Installed
    val readerDevice = best.pictureReaderDevice
    val fetchMath = mathInstall.needsDownload
    val fetchReader = readerDevice != null && state.pictureReader.needsDownload
    val changes = !mathInUse || fetchReader
    val downloadBytes = (if (fetchMath) AiModelCatalog.downloadBytes(math) else 0L) + (if (fetchReader) readerBytes else 0L)
    val summary = when {
        !changes -> Strings.everything_recommended_is_already_in_use
        downloadBytes > 0 -> Strings.ok_downloads_value(formatModelBytes(downloadBytes))
        else -> Strings.ok_switches_math_to_value(math.displayName)
    }
    // OK can start downloads of a gigabyte or more, so the keyboard starts on Cancel where there is
    // one. Requested from inside the frame, which composes its content while it is measured: a
    // request made out here would run before the button exists.
    val focus = remember { FocusRequester() }
    DesktopDialogFrame(
        title = Strings.best_for_this_computer,
        icon = SettingsSymbols.Memory,
        iconTint = MaterialTheme.colorScheme.primary,
        onDismiss = onDismiss,
        modifier = Modifier.testTag(BestModelTags.Dialog),
        maxWidth = 480.dp,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionTitle(Strings.this_computer)
                HardwareList(report)
                if (models.gpuRuntimeBytes > 0) GraphicsCardSwitch(models, state)
                Spacer(Modifier.height(8.dp))
                SectionTitle(Strings.recommended)
                MathCard(math, status = if (mathInUse) Strings.in_use else mathInstall.status(AiModelCatalog.downloadBytes(math)))
                if (readerDevice != null) {
                    RecommendationCard(
                        group = Strings.multimodal_group,
                        name = Strings.paddleocr_vl,
                        detail = Strings.reads_pictures_on_the_graphics_card_value(formatModelBytes(readerBytes)),
                        status = if (state.pictureReader == AiModelInstallState.Installed) Strings.in_use
                        else state.pictureReader.status(readerBytes),
                        tag = BestModelTags.PictureReaderCard,
                    ) {
                        ModelStats(
                            parameterMillions = PictureReaderModel.PARAMETER_MILLIONS,
                            weights = PictureReaderModel.weights,
                            memoryLabel = Strings.graphics_memory,
                            memory = formatMemoryBytes(PictureReaderModel.PEAK_GRAPHICS_MEMORY_BYTES),
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(Strings.runs_on_value(readerDevice.name), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                } else if (readerBytes > 0 && state.pictureReader != AiModelInstallState.Installed) {
                    Text(
                        text = Strings.picture_reader_needs_value(Strings.value_gb(PICTURE_READER_GRAPHICS_GIGABYTES)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp).testTag(BestModelTags.PictureReaderNote),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp).testTag(BestModelTags.Summary),
                )
            }
        },
        actions = {
            LaunchedEffect(changes) { focus.requestFocus() }
            if (changes) {
                OutlinedButton(
                    onClick = onDismiss,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.focusRequester(focus).testTag(BestModelTags.Cancel),
                ) { Text(Strings.cancel) }
            }
            Button(
                onClick = {
                    onDismiss()
                    if (!mathInUse) models.installAndUse(math)
                    if (fetchReader) models.downloadPictureReader()
                },
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.then(if (changes) Modifier else Modifier.focusRequester(focus))
                    .testTag(BestModelTags.Ok),
            ) { Text(Strings.ok) }
        },
    )
}

/** Whether OK has to fetch a package in this state: one never installed, or whose download failed. */
private val AiModelInstallState.needsDownload: Boolean
    get() = this == AiModelInstallState.NotInstalled || this is AiModelInstallState.Failed

/** What a recommended package's card says of it, short of being in use. */
private fun AiModelInstallState.status(downloadBytes: Long): String = when (this) {
    AiModelInstallState.Installed -> Strings.installed
    AiModelInstallState.Verifying -> Strings.verifying
    is AiModelInstallState.Downloading -> Strings.downloading_value((fraction * 100).roundToInt())
    AiModelInstallState.NotInstalled, is AiModelInstallState.Failed -> Strings.download_value(formatModelBytes(downloadBytes))
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(start = 4.dp))
}

/**
 * Memory, processor and graphics as a boxed list, label to the left and reading to the right. Every
 * real graphics device is listed, the one with the most memory of its own first; virtual adapters
 * only where there is nothing else.
 */
@Composable
private fun HardwareList(report: HardwareReport) {
    val processor = report.processor
    val counts = processor.cores?.let { Strings.value_cores_value_threads(it, processor.threads) }
        ?: Strings.value_threads(processor.threads)
    val real = report.graphics.filterNot { it.virtual }.sortedByDescending { it.memoryBytes ?: -1L }
    val graphics = real.ifEmpty { report.graphics }.map { device ->
        device.memoryBytes?.let { Strings.value_value(device.name, formatMemoryBytes(it)) } ?: device.name
    }.distinct().ifEmpty { listOf(Strings.none_found) }
    Column(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest).testTag(BestModelTags.Hardware),
    ) {
        HardwareRow(Strings.memory, listOf(formatMemoryBytes(report.memoryBytes)), BestModelTags.MemoryRow, first = true)
        HardwareRow(Strings.processor, listOfNotNull(processor.name, counts), BestModelTags.ProcessorRow)
        HardwareRow(Strings.graphics, graphics, BestModelTags.GraphicsRow)
    }
}

/**
 * Whether text and layout recognition may run on the graphics card, as a row with a switch. It
 * shows on while the user wants the card and its runtime is installed or downloading. A press
 * takes effect at once, whatever OK or Cancel does afterwards: on downloads the runtime when it is
 * missing, off keeps it. Whether the card is then used is its self-test's call.
 */
@Composable
private fun GraphicsCardSwitch(models: AiModels, state: AiModelsState) {
    val on = state.graphicsCardOn
    val note = when (val runtime = state.gpuRuntime) {
        is AiModelInstallState.Downloading -> Strings.downloading_value((runtime.fraction * 100).roundToInt())
        is AiModelInstallState.Failed -> Strings.download_failed
        AiModelInstallState.NotInstalled ->
            Strings.make_models_run_on_gpu_downloads_value(formatModelBytes(models.gpuRuntimeBytes))
        else -> Strings.make_models_run_on_gpu
    }
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .heightIn(min = 52.dp)
            .toggleable(value = on, role = Role.Switch, onValueChange = models::useGraphicsCard)
            .testTag(BestModelTags.GraphicsCardSwitch)
            .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(Strings.use_the_graphics_card, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface)
            Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        // The row is the control; the switch only shows its state.
        Switch(checked = on, onCheckedChange = null)
    }
}

/** One reading: its label, and its lines right-aligned beside it; one item to a screen reader. */
@Composable
private fun HardwareRow(label: String, lines: List<String>, tag: String, first: Boolean = false) {
    if (!first) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.testTag(tag)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
            lines.forEach { line ->
                Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.End)
            }
        }
    }
}

/** The Math model: its name, what it is good at and its download, then its three figures. */
@Composable
private fun MathCard(engine: FormulaEngine, status: String) {
    RecommendationCard(
        group = Strings.math,
        name = engine.displayName,
        detail = Strings.value_value(engine.strength, formatModelBytes(AiModelCatalog.downloadBytes(engine))),
        status = status,
        tag = BestModelTags.MathCard,
    ) {
        ModelStats(
            parameterMillions = engine.parameterMillions,
            weights = engine.weights,
            memoryLabel = Strings.peak_memory,
            memory = formatModelBytes(engine.peakMemoryBytes),
        )
    }
}

/**
 * A model's three figures side by side: its parameters, how its weights are stored, and the most
 * memory it was measured holding — the processor's for Math, the graphics card's for PaddleOCR-VL.
 */
@Composable
private fun ModelStats(parameterMillions: Int, weights: WeightFormat, memoryLabel: String, memory: String) {
    Spacer(Modifier.height(14.dp))
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ModelStat(formatParameters(parameterMillions), Strings.parameters, Modifier.weight(1f))
        ModelStat(weights.label, Strings.weights, Modifier.weight(1f))
        ModelStat(Strings.approximately_value(memory), memoryLabel, Modifier.weight(1f))
    }
}

/**
 * One recommended model, in the primary container so it reads as the answer: its pane group and
 * what OK does about it on top, then its name and detail, then [extra]. One item to a screen reader.
 */
@Composable
private fun RecommendationCard(
    group: String,
    name: String,
    detail: String,
    status: String,
    tag: String,
    extra: @Composable ColumnScope.() -> Unit,
) {
    val onCard = MaterialTheme.colorScheme.onPrimaryContainer
    Column(
        modifier = Modifier
            .semantics(mergeDescendants = true) {}
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colorScheme.primaryContainer)
            .padding(16.dp)
            .testTag(tag),
    ) {
        Row(Modifier.fillMaxWidth()) {
            Text(group, style = MaterialTheme.typography.labelMedium, color = onCard, modifier = Modifier.weight(1f))
            Text(status, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = onCard)
        }
        Spacer(Modifier.height(2.dp))
        Text(name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = onCard)
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = onCard)
        extra()
    }
}

@Composable
private fun ModelStat(value: String, label: String, modifier: Modifier = Modifier) {
    val onCard = MaterialTheme.colorScheme.onPrimaryContainer
    Column(modifier) {
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = onCard)
        Text(label, style = MaterialTheme.typography.labelSmall, color = onCard)
    }
}
