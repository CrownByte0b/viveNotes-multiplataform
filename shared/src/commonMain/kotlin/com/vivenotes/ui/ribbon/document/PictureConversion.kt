package com.vivenotes.ui.ribbon.document

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivenotes.ai.AiModelInstallState
import com.vivenotes.ai.AiModels
import com.vivenotes.data.ImportedPicture
import com.vivenotes.data.PictureLibrary
import com.vivenotes.diagnostics.DebugLog
import com.vivenotes.localization.Strings
import com.vivenotes.model.Outline
import com.vivenotes.picturereading.EquationSize
import com.vivenotes.picturereading.PictureDocument
import com.vivenotes.picturereading.PictureElement
import com.vivenotes.picturereading.PictureReader
import com.vivenotes.picturereading.PictureReadingProgress
import com.vivenotes.picturereading.PictureUnreadableException
import com.vivenotes.picturereading.measureEquation
import com.vivenotes.picturereading.toOutlines
import com.vivenotes.ui.shell.CanvasPlacement
import com.vivenotes.ui.shell.CanvasScrollTarget
import com.vivenotes.workspace.PasteFrames
import com.vivenotes.workspace.WorkspaceState
import com.vivenotes.workspace.documentHeight
import com.vivenotes.workspace.stackPastedOutlines
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Where a conversion has got to, for the bar that shows it. */
internal sealed interface ConversionStage {
    data class Downloading(val fraction: Float) : ConversionStage
    data class Reading(val progress: PictureReadingProgress) : ConversionStage
    data object Placing : ConversionStage
}

/** The conversion under way: which picture, on which page, and how far along. */
internal data class PictureConversion(val pictureId: String, val pageId: String, val stage: ConversionStage)

/** What the canvas's picture toolkit needs of Convert to text: the picture being read, and the two actions. */
internal class PictureConversionActions(
    val convertingPictureId: String?,
    val convert: (Outline.Image) -> Unit,
    val stop: () -> Unit,
)

/**
 * Convert to text (PR10, PR11): a picture's text and formulas read and placed under it as editable
 * objects, one at a time. The picture toolkit starts it; the bar over the canvas shows it and stops it.
 *
 * Without the layout model it first asks whether to fetch it ([asking]); a conversion that waits on
 * the download shows the download's progress, then reads. What it finds is placed by the road an
 * import takes — measured by the canvas, stacked, inserted as one Undo — under the picture when
 * nothing is below it there, and under everything on the page otherwise, so nothing is covered.
 */
internal class PictureConversions(
    private val reader: PictureReader,
    private val pictures: PictureLibrary,
    private val models: AiModels?,
    private val placement: CanvasPlacement,
    private val scope: CoroutineScope,
    private val read: () -> WorkspaceState,
    private val change: ((WorkspaceState) -> WorkspaceState) -> Unit,
    private val log: DebugLog = DebugLog(),
    private val measure: suspend (String) -> EquationSize? = ::measureEquation,
) {
    private val _running = MutableStateFlow<PictureConversion?>(null)

    /** The conversion under way; updated from whichever thread the reading reports on. */
    val running: StateFlow<PictureConversion?> = _running

    /** How the last conversion ended when it placed nothing, until the next starts or it is dismissed. */
    var message by mutableStateOf<String?>(null)
        private set

    /** The picture waiting on the question of the layout model. */
    var asking by mutableStateOf<Outline.Image?>(null)
        private set

    private var job: Job? = null

    /** The toolkit's Convert to text. A conversion already running is left to finish. */
    fun convert(picture: Outline.Image) {
        if (_running.value != null || job?.isActive == true) return
        when (models?.state?.value?.pictureLayout) {
            null, AiModelInstallState.Installed -> start(picture, waitForLayout = false)
            is AiModelInstallState.Downloading, AiModelInstallState.Verifying -> start(picture, waitForLayout = true)
            AiModelInstallState.NotInstalled, is AiModelInstallState.Failed -> asking = picture
        }
    }

    /** The question's answer: download first, read without it, or (null) not at all. */
    fun answer(download: Boolean?) {
        val picture = asking ?: return
        asking = null
        when (download) {
            true -> {
                models?.downloadPictureLayout()
                start(picture, waitForLayout = true)
            }
            false -> start(picture, waitForLayout = false)
            null -> log.event("picture") { "conversion declined at the layout question" }
        }
    }

    /** Stops the conversion under way. Nothing it read is placed; a download it waited on carries on. */
    fun stop() {
        job?.cancel()
    }

    fun dismissMessage() {
        message = null
    }

    private fun start(picture: Outline.Image, waitForLayout: Boolean) {
        val pageId = read().selectedPage?.takeIf { it.editable }?.id ?: return
        message = null
        _running.value = PictureConversion(picture.id, pageId,
            if (waitForLayout) ConversionStage.Downloading(0f) else ConversionStage.Reading(PictureReadingProgress.Layout))
        log.event("picture") { "conversion started" }
        job = scope.launch {
            try {
                if (waitForLayout && !layoutInstalled()) {
                    message = Strings.layout_model_download_failed
                    return@launch
                }
                val bytes = pictures.bytes(picture.attachmentId) ?: throw PictureUnreadableException()
                val document = reader.read(bytes) { progress ->
                    _running.update { it?.copy(stage = ConversionStage.Reading(progress)) }
                }
                _running.update { it?.copy(stage = ConversionStage.Placing) }
                place(document, picture.id, pageId)
            } catch (cancelled: CancellationException) {
                log.event("picture") { "conversion stopped" }
                throw cancelled
            } catch (unreadable: PictureUnreadableException) {
                message = Strings.this_picture_could_not_be_read
                log.event("picture") { "conversion refused: not a readable picture" }
            } catch (failure: Exception) {
                message = Strings.this_picture_could_not_be_read
                log.failure("picture", "conversion", failure)
            } finally {
                _running.value = null
            }
        }
    }

    /** Waits for the layout model's download, showing its progress. False when it did not install. */
    private suspend fun layoutInstalled(): Boolean {
        val models = models ?: return true
        var started = false
        val outcome = models.state.first { state ->
            when (val layout = state.pictureLayout) {
                is AiModelInstallState.Downloading -> {
                    started = true
                    _running.update { it?.copy(stage = ConversionStage.Downloading(layout.fraction)) }
                    false
                }
                AiModelInstallState.Verifying -> {
                    started = true
                    false
                }
                AiModelInstallState.Installed, is AiModelInstallState.Failed -> true
                // Before the download publishes its first byte the state is still NotInstalled; after
                // it, NotInstalled means the download was stopped.
                AiModelInstallState.NotInstalled -> started
            }
        }.pictureLayout
        log.event("picture") { "layout model wait ended: ${if (outcome == AiModelInstallState.Installed) "installed" else "not installed"}" }
        return outcome == AiModelInstallState.Installed
    }

    private suspend fun place(document: PictureDocument, pictureId: String, pageId: String) {
        if (document.isEmpty) {
            message = Strings.no_text_or_formulas_were_found_in_this_picture
            log.event("picture") { "nothing found" }
            return
        }
        val figures = HashMap<PictureElement.Figure, ImportedPicture>()
        document.elements.filterIsInstance<PictureElement.Figure>().forEach { figure ->
            figure.png?.let { pictures.import(it) }?.let { figures[figure] = it }
        }
        val sizes = document.elements.filterIsInstance<PictureElement.Formula>().map { it.latex }.distinct()
            .associateWith { measure(it) }
        val outlines = document.toOutlines(read().editorDefaults.textMarks(), figures, { sizes[it] })
        if (outlines.isEmpty()) {
            message = Strings.no_text_or_formulas_were_found_in_this_picture
            return
        }
        val picture = read().selectedPage?.takeIf { it.id == pageId && it.editable }
            ?.document?.outlines?.firstOrNull { it.id == pictureId } as? Outline.Image
        if (picture == null) {
            message = Strings.the_page_changed_before_the_text_could_be_placed
            log.event("picture") { "not placed: the page or picture changed" }
            return
        }
        val frames = placement.measure(outlines, MEASURE_TIMEOUT_MS + outlines.size * MEASURE_ALLOWANCE_MS)
            ?: PasteFrames(outlines.associate { it.id to it.documentHeight() })
        val stacked = stackPastedOutlines(outlines, frames.heights)
        val below = picture.y + picture.height
        val contentBottom = frames.contentBottom ?: estimatedContentBottom(pageId)
        // Under the picture when nothing is below it, otherwise under everything: never over anything.
        val top = if (contentBottom <= below + CONTENT_SLACK) below + PLACEMENT_MARGIN else contentBottom + PLACEMENT_MARGIN
        var landed = false
        change { current ->
            val next = current.insertClipboardOutlines(pageId, stacked, picture.x, top)
            landed = next !== current
            next
        }
        if (landed) {
            placement.scrollTo(CanvasScrollTarget(pageId, top))
            log.event("picture") { "placed ${outlines.size} objects" }
        } else {
            message = Strings.the_page_changed_before_the_text_could_be_placed
            log.event("picture") { "not placed: the page refused" }
        }
    }

    private fun estimatedContentBottom(pageId: String): Float =
        read().selectedPage?.takeIf { it.id == pageId }?.document?.outlines?.maxOfOrNull { it.y + it.documentHeight() } ?: 0f

    companion object {
        /** A margin under the picture, as an import keeps under the content above it. */
        internal const val PLACEMENT_MARGIN = 24f

        /** Rounding between the canvas's measure of the picture's bottom and the document's. */
        private const val CONTENT_SLACK = 1f
        private const val MEASURE_TIMEOUT_MS = 2_000L
        private const val MEASURE_ALLOWANCE_MS = 40L
    }
}

/** What the conversion bar says about [stage]. */
internal fun ConversionStage.label(): String = when (this) {
    is ConversionStage.Downloading -> Strings.downloading_the_layout_model_value((fraction * 100).toInt())
    ConversionStage.Placing -> Strings.placing_the_text
    is ConversionStage.Reading -> when (val progress = progress) {
        PictureReadingProgress.Layout -> Strings.finding_text_in_the_picture
        is PictureReadingProgress.Text -> Strings.reading_text_value_of_value(progress.done, progress.total)
        is PictureReadingProgress.Formulas -> Strings.reading_formulas_value_of_value(progress.done, progress.total)
    }
}

/** How far along [stage] is, from 0 to 1, or null where there is nothing to count. */
internal fun ConversionStage.fraction(): Float? = when (this) {
    is ConversionStage.Downloading -> fraction
    ConversionStage.Placing -> null
    is ConversionStage.Reading -> when (val progress = progress) {
        PictureReadingProgress.Layout -> null
        is PictureReadingProgress.Text -> if (progress.total == 0) null else progress.done.toFloat() / progress.total
        is PictureReadingProgress.Formulas -> if (progress.total == 0) null else progress.done.toFloat() / progress.total
    }
}
