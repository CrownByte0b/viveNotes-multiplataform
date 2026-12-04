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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import com.vivenotes.ai.MachineSpec
import com.vivenotes.ai.ModelRecommendation
import com.vivenotes.ai.PictureReaderModel
import com.vivenotes.ai.WeightFormat
import com.vivenotes.ai.displayName
import com.vivenotes.ai.formatMemoryBytes
import com.vivenotes.ai.formatModelBytes
import com.vivenotes.ai.formatParameters
import com.vivenotes.ai.hasCardOfItsOwn
import com.vivenotes.ai.recommendModel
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
    const val GraphicsCardWarning = "models-best-graphics-card-warning"
    const val MathCard = "models-best-math"
    const val PictureReaderCard = "models-best-picture-reader"
    const val PictureReaderNote = "models-best-picture-reader-note"
    const val Summary = "models-best-summary"
    const val Ok = "models-best-ok"
    const val Cancel = "models-best-cancel"
}

/**
 * "Give me the best"'s answer for the [report] its press just read: what this computer has, with
 * the graphics card switch under it where the platform offers the card's runtime, then the one
 * model [recommendModel] picks for it, with what OK would do about it, then OK.
 *
 * A Math model runs on the processor and PaddleOCR-VL on the graphics card, so the card gives its
 * model's parameters, weights and the memory it holds where it runs, and PaddleOCR-VL's names the
 * graphics card it would run on. Where the platform offers PaddleOCR-VL and this computer does not
 * run it well, a line says what it needs. OK makes a Math model the one in use, and downloads the
 * model if it is not installed; with nothing to change there is only OK, which closes the dialog.
 *
 * The install states are read live, so a download that finishes while the dialog is open shows.
 */
@Composable
internal fun BestModelDialog(models: AiModels, report: HardwareReport, onDismiss: () -> Unit) {
    val state by models.state.collectAsState()
    val readerBytes = models.pictureReaderBytes
    val best = remember(report, readerBytes) { recommendModel(report, pictureReaderOffered = readerBytes > 0) }
    val offer = when (best) {
        is ModelRecommendation.Math -> {
            val engine = best.engine
            val install = state.formula(engine)
            val inUse = engine == state.formulaEngine && install == AiModelInstallState.Installed
            val bytes = AiModelCatalog.downloadBytes(engine)
            Offer(
                status = if (inUse) Strings.in_use else install.status(bytes),
                changes = !inUse,
                downloadBytes = if (install.needsDownload) bytes else 0L,
                switchesTo = engine.takeUnless { inUse },
                accept = { models.installAndUse(engine) },
            )
        }
        is ModelRecommendation.PictureReader -> {
            val install = state.pictureReader
            Offer(
                status = if (install == AiModelInstallState.Installed) Strings.in_use else install.status(readerBytes),
                changes = install.needsDownload,
                downloadBytes = if (install.needsDownload) readerBytes else 0L,
                switchesTo = null,
                // Under way already: the card says how far it has got, and OK has nothing to add.
                inProgress = install is AiModelInstallState.Downloading || install == AiModelInstallState.Verifying,
                accept = models::downloadPictureReader,
            )
        }
    }
    val summary = when {
        offer.inProgress -> null
        !offer.changes -> Strings.the_recommended_model_is_already_in_use
        offer.downloadBytes > 0 -> Strings.ok_downloads_value(formatModelBytes(offer.downloadBytes))
        offer.switchesTo != null -> Strings.ok_switches_math_to_value(offer.switchesTo.displayName)
        else -> null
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
                if (models.gpuRuntimeBytes > 0) GraphicsCardSwitch(models, state, warn = !report.hasCardOfItsOwn)
                Spacer(Modifier.height(8.dp))
                SectionTitle(Strings.recommended)
                when (best) {
                    is ModelRecommendation.Math -> MathCard(best.engine, offer.status)
                    is ModelRecommendation.PictureReader -> PictureReaderCard(best.device.name, readerBytes, offer.status)
                }
                if (best !is ModelRecommendation.PictureReader && readerBytes > 0 &&
                    state.pictureReader != AiModelInstallState.Installed
                ) {
                    val good = PictureReaderModel.requirements.good
                    Text(
                        text = Strings.picture_reader_not_recommended_value(good.cardText, good.memoryText, good.threads),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp).testTag(BestModelTags.PictureReaderNote),
                    )
                }
                if (summary != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp).testTag(BestModelTags.Summary),
                    )
                }
            }
        },
        actions = {
            val changes = offer.changes && !offer.inProgress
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
                    if (changes) offer.accept()
                },
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.then(if (changes) Modifier else Modifier.focusRequester(focus))
                    .testTag(BestModelTags.Ok),
            ) { Text(Strings.ok) }
        },
    )
}

/**
 * What OK would do about the recommended model: whether it [changes] anything, what it downloads,
 * the Math model it [switchesTo], and [accept], which does it. [inProgress] is a download already
 * under way, which OK leaves to run.
 */
private class Offer(
    val status: String,
    val changes: Boolean,
    val downloadBytes: Long,
    val switchesTo: FormulaEngine?,
    val inProgress: Boolean = false,
    val accept: () -> Unit,
)

/** "8 GB" for the graphics card a spec asks for. */
internal val MachineSpec.cardText: String get() = Strings.value_gb(graphicsGigabytes ?: 0)

/** "16 GB" for the memory a spec asks for. */
internal val MachineSpec.memoryText: String get() = Strings.value_gb(memoryGigabytes)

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
 *
 * Where the reading found no graphics card of its own ([warn]), a warning line says it is not
 * recommended on this system; the switch still works, for whoever wants to try.
 */
@Composable
private fun GraphicsCardSwitch(models: AiModels, state: AiModelsState, warn: Boolean) {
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
            if (warn) {
                val warning = MaterialTheme.colorScheme.error
                Row(
                    Modifier.padding(top = 2.dp).testTag(BestModelTags.GraphicsCardWarning),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(SettingsSymbols.Warning, contentDescription = null, tint = warning, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(Strings.not_recommended_on_this_system, style = MaterialTheme.typography.bodySmall, color = warning)
                }
            }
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

/** PaddleOCR-VL: what it reads and its download, its three figures, then the card it would run on. */
@Composable
private fun PictureReaderCard(device: String, downloadBytes: Long, status: String) {
    RecommendationCard(
        group = Strings.multimodal_group,
        name = Strings.paddleocr_vl,
        detail = Strings.reads_pictures_on_the_graphics_card_value(formatModelBytes(downloadBytes)),
        status = status,
        tag = BestModelTags.PictureReaderCard,
    ) {
        ModelStats(
            parameterMillions = PictureReaderModel.PARAMETER_MILLIONS,
            weights = PictureReaderModel.weights,
            memoryLabel = Strings.graphics_memory,
            memory = formatMemoryBytes(PictureReaderModel.PEAK_GRAPHICS_MEMORY_BYTES),
        )
        Spacer(Modifier.height(10.dp))
        Text(Strings.runs_on_value(device), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer)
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
