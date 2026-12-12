package com.vivenotes.ui.spelling

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.vivenotes.localization.Strings
import com.vivenotes.spelling.InkSpelling
import com.vivenotes.ui.components.PaneGroup
import com.vivenotes.ui.components.PaneSearchField
import com.vivenotes.ui.components.ToolPane
import com.vivenotes.ui.components.TooltipIconButton
import com.vivenotes.ui.components.WavyLoadingIndicator
import com.vivenotes.ui.icons.ObjectSymbols
import com.vivenotes.ui.icons.ViewSymbols
import kotlinx.coroutines.delay
import multiplataform_vive.shared.generated.resources.Res
import multiplataform_vive.shared.generated.resources.spelling_dictionary_count
import multiplataform_vive.shared.generated.resources.spelling_dictionary_matches
import org.jetbrains.compose.resources.pluralStringResource

/** The words a [query] finds: those containing it, ignoring case and the apostrophe's shape. */
internal fun List<String>.matching(query: String): List<String> {
    val needle = query.trim().replace('’', '\'').lowercase()
    return if (needle.isEmpty()) this else filter { needle in it }
}

/**
 * Settings ▸ Dictionary: the words the writer added to the spelling dictionary, with a count, a
 * search over them and a way to take each one out again — Android's Personal dictionary screen, as
 * a docked pane.
 *
 * Removing a word is immediate and offers Undo in a toast at the pane's foot, as GNOME's lists do,
 * rather than asking first: a removed word only comes back as an underline, and adding it again is
 * one click. The words are null until the dictionary has been read, so a list still loading is not
 * mistaken for an empty one.
 */
@Composable
internal fun DictionaryPane(spelling: InkSpelling, onClose: () -> Unit) {
    val words by spelling.personalWords.collectAsState()
    DictionaryPane(words, onRemove = { spelling.removePersonalWords(listOf(it)) },
        onRestore = { spelling.addPersonalWords(listOf(it)) }, onClose = onClose)
}

@Composable
internal fun DictionaryPane(
    words: List<String>?,
    onRemove: (String) -> Unit,
    onRestore: (String) -> Unit,
    onClose: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val shown = remember(words, query) { words?.matching(query) }
    // The newest removal is the one worth undoing; an older notice gives way to it.
    var removed by remember { mutableStateOf<Removal?>(null) }
    removed?.let { removal ->
        LaunchedEffect(removal) {
            delay(TOAST_MILLIS)
            if (removed === removal) removed = null
        }
    }
    ToolPane(
        title = Strings.spelling_dictionary,
        onClose = onClose,
        modifier = Modifier.testTag(SpellingTags.Dictionary),
        footer = removed?.let { removal ->
            { RemovedToast(removal.word, onUndo = { removed = null; onRestore(removal.word) }, onDismiss = { removed = null }) }
        },
    ) {
        PaneSearchField(query, { query = it }, Strings.spelling_dictionary_search,
            SpellingTags.DictionarySearch, SpellingTags.DictionaryClearSearch)
        when {
            words == null || shown == null -> Box(Modifier.fillMaxWidth().padding(top = 32.dp), contentAlignment = Alignment.Center) {
                WavyLoadingIndicator(Modifier.testTag(SpellingTags.DictionaryLoading)
                    .semantics { contentDescription = Strings.spelling_dictionary_loading })
            }
            else -> {
                Count(total = words.size, matches = shown.size, searching = query.isNotBlank())
                when {
                    words.isEmpty() -> Message(Strings.spelling_dictionary_empty, SpellingTags.DictionaryEmpty)
                    shown.isEmpty() -> Message(Strings.spelling_dictionary_no_match(query.trim()), SpellingTags.DictionaryNoMatch)
                    else -> WordList(shown) { word ->
                        onRemove(word)
                        removed = Removal(word)
                    }
                }
            }
        }
    }
}

/** One removal; a second removal of the same word is a new one, with its own time on screen. */
private class Removal(val word: String)

/** How long Undo is offered, as long as Android's long snackbar. */
private const val TOAST_MILLIS = 10_000L

@Composable
private fun Count(total: Int, matches: Int, searching: Boolean) {
    val words = pluralStringResource(Res.plurals.spelling_dictionary_count, total, total)
    val text = if (searching) {
        Strings.value_value(words, pluralStringResource(Res.plurals.spelling_dictionary_matches, matches, matches))
    } else words
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 14.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag(SpellingTags.DictionaryCount))
}

@Composable
private fun Message(text: String, tag: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 24.dp).testTag(tag))
}

/** The words as one boxed list, the way GNOME lists the rows of a preference group. */
@Composable
private fun ColumnScope.WordList(words: List<String>, onRemove: (String) -> Unit) {
    PaneGroup(title = null) {
        words.forEachIndexed { index, word ->
            key(word) {
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)
                        .testTag(SpellingTags.word(word))
                        .padding(start = 12.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(word, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f))
                    TooltipIconButton(Strings.spelling_dictionary_remove(word), onClick = { onRemove(word) },
                        modifier = Modifier.size(32.dp).testTag(SpellingTags.remove(word))) {
                        Icon(ObjectSymbols.Delete, contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}

/** GNOME's toast: what happened, Undo, and a close button. */
@Composable
private fun RemovedToast(word: String, onUndo: () -> Unit, onDismiss: () -> Unit) {
    Row(Modifier.fillMaxWidth().testTag(SpellingTags.DictionaryRemoved), verticalAlignment = Alignment.CenterVertically) {
        Text(Strings.spelling_dictionary_removed(word), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface, maxLines = 2,
            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
        TextButton(onClick = onUndo, modifier = Modifier.testTag(SpellingTags.DictionaryUndo)) { Text(Strings.undo) }
        TooltipIconButton(Strings.close, onClick = onDismiss, modifier = Modifier.size(32.dp)) {
            Icon(ViewSymbols.Close, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp))
        }
    }
}
