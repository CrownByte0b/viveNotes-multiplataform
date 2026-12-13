package com.vivenotes.spelling

import com.vivenotes.ai.InkWord
import com.vivenotes.byteink.kit.InkBounds
import com.vivenotes.byteink.kit.PageStroke
import com.vivenotes.diagnostics.DebugLog
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.Properties
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Characters the recognizer scored below this could be any letter. */
private const val UNCERTAIN_CHARACTER = 0.8f
private const val MAX_UNCERTAIN_CHARACTERS = 3

/**
 * Whether no reading of this ink is a word. A reading counts when each of its space-separated
 * pieces is [known]. A character the recognizer was unsure of may be any letter, so a word that
 * [fits] with those positions open is more likely misread than misspelled.
 */
internal fun InkWord.misspelled(known: (String) -> Boolean, fits: (String, Set<Int>) -> Boolean): Boolean {
    if (known(text)) return false
    if (alternatives.any { reading -> reading.split(' ').all { it.isNotEmpty() && known(it) } }) return false
    val scores = characterScores?.takeIf { it.size == text.length } ?: return true
    val uncertain = scores.indices.filterTo(HashSet()) { scores[it] < UNCERTAIN_CHARACTER }
    return uncertain.size <= MAX_UNCERTAIN_CHARACTERS && (uncertain.isEmpty() || !fits(text, uncertain))
}

/** Room for an underline below a word's lowest ink, in page units. */
private const val UNDERLINE_ROOM = 4f

/** How far under the baseline a crowded word's underline sits, in page units. */
private const val BASELINE_GAP = 2f

private fun InkWord.targets(
    byId: Map<String, List<PageStroke>>,
    nearby: List<PageStroke>,
    read: Set<String>,
): List<PageStroke> {
    val targets = strokeIds.map { byId[it]?.singleOrNull() ?: return emptyList() }
    val boxes = targets.map { it.pageBounds ?: return emptyList() }
    if (boxes.isEmpty()) return emptyList()
    val bounds = InkBounds(boxes.minOf { it.left }, boxes.minOf { it.top }, boxes.maxOf { it.right }, boxes.maxOf { it.bottom })
    // The live stroke has full precision. Its compressed input samples are quantized on reload.
    val tolerance = 0.5f
    if (abs(top - bounds.top) > tolerance || abs(bottom - bounds.bottom) > tolerance) return emptyList()
    if (wholeStrokeBounds && (abs(left - bounds.left) > tolerance || abs(right - bounds.right) > tolerance)) return emptyList()
    if (targets.any { it.brushFamily == "highlighter" }) return emptyList()
    // Ink the reading saw belongs to one of its lines, such as an ascender reaching up from the line
    // below. Only ink it never saw can change what the word says.
    if (nearby.any { other ->
            other.id !in strokeIds && other.id !in read && other.pageBounds?.let {
                it.right > left && it.left < right && it.bottom > top && it.top < bottom
            } == true
        }) return emptyList()
    return targets
}

/**
 * Below the descenders when nothing is drawn there. In closely spaced lines that is the next line's
 * ink, so the underline moves up under the baseline: the middle bottom of the word's taller strokes,
 * which leaves out dots, crossbars and commas.
 */
private fun InkWord.underline(targets: List<PageStroke>, nearby: List<PageStroke>): Float {
    // Ink starting inside the word's band or just below it, under its letters. A descender reaching
    // down from the line above starts above the word and is not in the way.
    val crowded = nearby.any { other ->
        val box = other.pageBounds
        other.id !in strokeIds && box != null && box.right > left && box.left < right &&
            box.top > top && box.top < bottom + UNDERLINE_ROOM
    }
    if (!crowded) return bottom
    val bottoms = targets.mapNotNull { it.pageBounds }
        .filter { it.bottom - it.top >= (bottom - top) * 0.25f }
        .map { it.bottom }.sorted()
    if (bottoms.isEmpty()) return bottom
    val baseline = (bottoms[(bottoms.size - 1) / 2] + bottoms[bottoms.size / 2]) / 2
    return minOf(bottom, baseline + BASELINE_GAP)
}

/** The ink that was on screen when these dictionary verdicts arrived. Validate against that
 * snapshot until the next settled reading. New ink is usually a single stroke, even on a long page.
 *
 * [read] holds every stroke id the reading covered, on any line.
 */
internal class LiveSpellingMarks(issues: List<SpellingIssue>, live: List<PageStroke>, read: Set<String>) {
    private val baseline = live.associateBy { it.projection }
    // Sweep down the page once. Only strokes sharing the word's vertical band need the
    // overlap test. Source ids are resolved page-wide so a split row is still ambiguous.
    private val marks: Map<SpellingIssue, List<PageStroke>>
    init {
        val byId = live.groupBy { it.id }
        val ordered = live.filter { it.pageBounds != null }.sortedBy { it.pageBounds!!.top }
        val band = mutableListOf<PageStroke>()
        val matched = mutableMapOf<SpellingIssue, Pair<SpellingIssue, List<PageStroke>>>()
        var next = 0
        for (issue in issues.sortedBy { it.word.top }) {
            val word = issue.word
            while (next < ordered.size && ordered[next].pageBounds!!.top < word.bottom + UNDERLINE_ROOM) {
                band += ordered[next++]
            }
            band.removeAll { it.pageBounds!!.bottom <= word.top }
            val targets = word.targets(byId, band, read)
            if (targets.isNotEmpty()) matched[issue] = issue.copy(underline = word.underline(targets, band)) to targets
        }
        marks = issues.mapNotNull { matched[it] }.toMap()
    }

    fun visible(live: List<PageStroke>): List<SpellingIssue> {
        val current = live.associateBy { it.projection }
        val changes = live.filter { baseline[it.projection] != it }
        return marks.mapNotNull { (issue, sources) ->
            val word = issue.word
            val gap = maxOf(6f, (word.bottom - word.top) * 0.28f)
            issue.takeIf {
                sources.all { current[it.projection] == it } && changes.none { stroke ->
                    stroke.pageBounds?.let { box ->
                        box.right >= word.left - gap && box.left <= word.right + gap &&
                            box.bottom >= word.top - gap && box.top <= word.bottom + gap
                    } == true
                }
            }
        }
    }
}

/** The bundled US English word graph, a resource of the app. */
internal const val ENGLISH_WORDS_RESOURCE = "/spelling/en_US.dawg"

/**
 * Reads a word graph resource into memory off the Java heap. A resource is inside the app's jar and
 * cannot be mapped as Android maps its uncompressed asset, so it is copied once into a direct buffer.
 */
internal fun wordGraphResource(path: String): WordGraph {
    val bytes = HandwritingSpelling::class.java.getResourceAsStream(path)?.use { it.readBytes() }
        ?: throw IOException("Missing resource $path")
    return WordGraph(ByteBuffer.allocateDirect(bytes.size).put(bytes).flip())
}


/**
 * This device's handwriting spell checking: whether it is on, the occurrences the writer ignored
 * and the words they added. [settings] is a properties file of the first two, and [personalFile]
 * the compiled personal dictionary; both stay on this device.
 */
class HandwritingSpelling internal constructor(
    private val settings: File,
    private val personalFile: File,
    private val log: DebugLog = DebugLog(),
    /**
     * The checker is English-only, so until the writer flips the switch it is on exactly when the
     * app runs in English. Unset, the default follows a later change of the system's language.
     */
    defaultEnabled: Boolean = Locale.getDefault().language == Locale.ENGLISH.language,
    private val words: () -> WordGraph = { wordGraphResource(ENGLISH_WORDS_RESOURCE) },
) {
    /** The app's checker, with the bundled US English list. */
    constructor(settings: File, personalFile: File, log: DebugLog) :
        this(settings, personalFile, log, Locale.getDefault().language == Locale.ENGLISH.language)

    private val properties: Properties = try {
        Properties().apply { if (settings.isFile) settings.inputStream().use(::load) }
    } catch (error: IOException) {
        log.failure("spelling", "settings read", error)
        Properties()
    } catch (error: IllegalArgumentException) {
        log.failure("spelling", "settings read", error)
        Properties()
    }
    private val _enabled = MutableStateFlow(properties.getProperty(ENABLED)?.toBooleanStrictOrNull() ?: defaultEnabled)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    private val _revision = MutableStateFlow(0L)
    /** Bumped by each ignored occurrence and each change to the personal dictionary. */
    val revision: StateFlow<Long> = _revision.asStateFlow()
    private val dictionary by lazy {
        try {
            EnglishSpellingDictionary(words())
        } catch (error: IOException) {
            log.failure("spelling", "US English dictionary read", error)
            null
        } catch (error: IllegalArgumentException) {
            log.failure("spelling", "US English dictionary read", error)
            null
        }
    }
    private val personal by lazy {
        PersonalDictionary(personalFile) { error -> log.failure("spelling", "personal dictionary read", error) }
    }

    /** Saves the choice too, so call this off the UI thread. */
    fun setEnabled(value: Boolean) {
        _enabled.value = value
        synchronized(properties) {
            properties.setProperty(ENABLED, value.toString())
            save()
        }
        log.event("spelling") { "checking ${if (value) "enabled" else "disabled"}" }
    }

    private fun occurrence(pageId: String, word: InkWord) =
        "ignore/$pageId/" + word.strokeIds.joinToString(",") + "/en-US/" +
            word.text.replace('’', '\'').lowercase(Locale.US)

    /** Adding to the dictionary rewrites its file, so call this off the UI thread. */
    fun dismiss(issue: SpellingIssue, all: Boolean) {
        if (all) {
            addPersonalWords(listOf(issue.word.text))
        } else {
            synchronized(properties) {
                properties.setProperty(occurrence(issue.pageId, issue.word), "true")
                save()
            }
            _revision.update { it + 1 }
            log.event("spelling") { "occurrence ignored" }
        }
    }

    /**
     * The words the writer added, lowercase and in order. The first call reads the file, so call
     * this off the UI thread.
     */
    fun personalWords(): List<String> = personal.words()

    /** Rewrites the personal dictionary's file, so call this off the UI thread. */
    fun addPersonalWords(words: Collection<String>) {
        try {
            if (personal.add(words)) log.event("spelling") { "dictionary words added: ${words.size}" }
        } catch (error: IOException) {
            log.failure("spelling", "personal dictionary save", error)
        }
        _revision.update { it + 1 }
    }

    /**
     * Takes [words] out of the personal dictionary, so they are flagged again. Rewrites its file, so
     * call this off the UI thread.
     */
    fun removePersonalWords(words: Collection<String>) {
        try {
            if (personal.remove(words)) log.event("spelling") { "dictionary words removed: ${words.size}" }
        } catch (error: IOException) {
            log.failure("spelling", "personal dictionary save", error)
        }
        _revision.update { it + 1 }
    }

    /**
     * Checks one editor page's words. A lookup walks the compiled word graphs in about a microsecond
     * and allocates nothing, so verdicts are not cached.
     */
    internal inner class Page(val pageId: String) {
        fun misspellings(words: List<InkWord>): List<InkWord> {
            if (words.isEmpty()) return emptyList()
            val english = dictionary?.withPersonal(personal.graph) ?: return emptyList()
            return words.filter { word ->
                !ignored(occurrence(pageId, word)) && word.misspelled(english::knows, english::fits)
            }
        }
    }

    private fun ignored(key: String) = synchronized(properties) { properties.containsKey(key) }

    fun suggestions(word: String): List<String> = dictionary?.withPersonal(personal.graph)?.suggestions(word).orEmpty()

    /** Replaces the settings file in one rename, so a crash leaves the old settings or the new ones. */
    private fun save() {
        try {
            settings.parentFile?.mkdirs()
            val pending = File(settings.path + ".new")
            pending.outputStream().use { out ->
                properties.store(out, "ViveNotes handwriting spelling")
                out.fd.sync()
            }
            try {
                Files.move(pending.toPath(), settings.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(pending.toPath(), settings.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (error: IOException) {
            log.failure("spelling", "settings save", error)
        }
    }

    companion object {
        private const val ENABLED = "enabled"

        /** Where the personal dictionary lives in the app's data folder. */
        const val PERSONAL_WORDS = "spelling/personal-en_US.dawg"
    }
}
