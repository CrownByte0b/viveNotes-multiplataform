package com.vivenotes.ui.spelling

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.vivenotes.ai.InkWord
import com.vivenotes.localization.Strings
import com.vivenotes.spelling.SpellingIssue
import com.vivenotes.ui.components.ContextMenu
import com.vivenotes.ui.components.ContextMenuDivider
import com.vivenotes.ui.components.ContextMenuItem
import com.vivenotes.ui.components.TooltipIconButton
import com.vivenotes.ui.components.WavyLoadingIndicator
import com.vivenotes.ui.icons.DictionarySymbol
import com.vivenotes.ui.icons.ObjectSymbols
import com.vivenotes.ui.icons.ViewSymbols
import kotlin.math.roundToInt

/** Semantics identifiers for the spelling marks, their menu and guide, and Settings ▸ Dictionary. */
object SpellingTags {
    fun mark(text: String) = "spelling-mark-$text"
    const val Menu = "spelling-menu"
    const val MenuLoading = "spelling-menu-loading"
    fun suggestion(word: String) = "spelling-suggestion-$word"
    const val Ignore = "spelling-ignore"
    const val Add = "spelling-add"
    const val Guide = "spelling-guide"
    const val GuideClose = "spelling-guide-close"

    const val DictionaryOpen = "settings-dictionary"
    const val Dictionary = "spelling-dictionary"
    const val DictionarySearch = "spelling-dictionary-search"
    const val DictionaryClearSearch = "spelling-dictionary-clear-search"
    const val DictionaryCount = "spelling-dictionary-count"
    const val DictionaryLoading = "spelling-dictionary-loading"
    const val DictionaryEmpty = "spelling-dictionary-empty"
    const val DictionaryNoMatch = "spelling-dictionary-no-match"
    const val DictionaryRemoved = "spelling-dictionary-removed"
    const val DictionaryUndo = "spelling-dictionary-undo"
    fun word(word: String) = "spelling-dictionary-word-$word"
    fun remove(word: String) = "spelling-dictionary-remove-$word"
}

/** A suggestion the writer chose, shown above the word they will rewrite. */
internal data class SpellingGuide(val word: InkWord, val suggestion: String)

/**
 * The red squiggles under likely misspellings, in page units inside the zoomed canvas. They take no
 * pointer input: the canvas's own gestures open a word's menu, so a drag that starts on a word
 * still moves its ink. A screen reader reads each word and can open its menu.
 */
@Composable
internal fun InkSpellingMarks(issues: List<SpellingIssue>, zoom: Float, onSelect: (SpellingIssue) -> Unit) {
    if (issues.isEmpty()) return
    val red = MaterialTheme.colorScheme.error
    issues.forEach { issue ->
        key(issue) {
            val word = issue.word
            val label = Strings.spelling_word(word.text)
            Box(Modifier
                .offset(word.left.dp, word.top.dp)
                .size((word.right - word.left).coerceAtLeast(1f).dp, (issue.underline + 5f / zoom - word.top).coerceAtLeast(1f).dp)
                .semantics {
                    contentDescription = label
                    onClick { onSelect(issue); true }
                }
                .testTag(SpellingTags.mark(word.text))
                .drawBehind {
                    // A fixed size on screen at any zoom, as on Android.
                    val step = 3.dp.toPx() / zoom
                    val y = size.height - step
                    val path = Path().apply {
                        moveTo(0f, y)
                        var x = 0f
                        var amplitude = step * 0.7f
                        while (x < size.width) {
                            val end = (x + step).coerceAtMost(size.width)
                            quadraticTo((x + end) / 2, y + amplitude, end, y)
                            x = end
                            amplitude = -amplitude
                        }
                    }
                    drawPath(path, red, style = Stroke(width = 1.4.dp.toPx() / zoom))
                })
        }
    }
}

/**
 * A word's suggestions, then Ignore and Add to dictionary, as GNOME's text editors offer them: a
 * menu opening under the word from its left edge, or above it near the bottom of the window. A wave stands in for the suggestions while they are
 * looked up; with none, only the two commands are left.
 */
@Composable
internal fun SpellingSuggestionMenu(
    issue: SpellingIssue?,
    anchor: Offset?,
    /** From [anchor] down to below the word: the menu opens under it, or above when there is no room. */
    anchorHeight: Float,
    suggestions: suspend (SpellingIssue) -> List<String>,
    onChoose: (SpellingIssue, String) -> Unit,
    onIgnore: (SpellingIssue) -> Unit,
    onAdd: (SpellingIssue) -> Unit,
    onDismiss: () -> Unit,
) {
    // Kept through the menu's closing animation, after [issue] has gone.
    var shown by remember { mutableStateOf<SpellingIssue?>(null) }
    if (issue != null) shown = issue
    val choices by produceState<List<String>?>(null, shown) {
        value = null
        shown?.let { value = suggestions(it) }
    }
    ContextMenu(anchor = anchor.takeIf { issue != null }, onDismiss = onDismiss, modifier = Modifier.testTag(SpellingTags.Menu),
        anchorHeight = anchorHeight) {
        val current = shown ?: return@ContextMenu
        val found = choices
        if (found == null) {
            Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
                WavyLoadingIndicator(Modifier.testTag(SpellingTags.MenuLoading)
                    .semantics { contentDescription = Strings.spelling_suggestions_loading }, size = 32.dp)
            }
        }
        found.orEmpty().forEach { choice ->
            // No icon: a suggestion is a word, and its text lines up with the commands' names.
            DropdownMenuItem(
                onClick = { onChoose(current, choice) },
                text = { Text(choice, style = MaterialTheme.typography.bodyMedium) },
                shape = MaterialTheme.shapes.medium,
                leadingIcon = { Box(Modifier.size(MenuDefaults.LeadingIconSize)) },
                modifier = Modifier.testTag(SpellingTags.suggestion(choice)),
            )
        }
        if (found == null || found.isNotEmpty()) ContextMenuDivider()
        ContextMenuItem(Strings.spelling_ignore, ObjectSymbols.Block, onClick = { onIgnore(current) },
            modifier = Modifier.testTag(SpellingTags.Ignore))
        ContextMenuItem(Strings.spelling_add, DictionarySymbol, onClick = { onAdd(current) },
            modifier = Modifier.testTag(SpellingTags.Add))
    }
}

/**
 * The chosen spelling over the page, above the word it is for, or below it when the word is at the
 * top of the view; hidden while the word is out of view. It stays on that place while the word is
 * erased and written again, and follows scrolling and zoom: [wordInView] maps the word's page box
 * into this layout's coordinates, and is read while placing so neither needs a recomposition.
 */
@Composable
internal fun SpellingGuideBubble(guide: SpellingGuide, wordInView: (InkWord) -> Rect, onDismiss: () -> Unit) {
    val opacity = remember(guide) { Animatable(0f) }
    val fade = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    LaunchedEffect(opacity) { opacity.animateTo(1f, fade) }
    val colors = MaterialTheme.colorScheme
    Layout(modifier = Modifier.fillMaxSize(), content = {
        Surface(
            modifier = Modifier.graphicsLayer { alpha = opacity.value }.testTag(SpellingTags.Guide),
            shape = MaterialTheme.shapes.medium,
            color = colors.surfaceContainerHigh,
            contentColor = colors.onSurface,
            border = BorderStroke(1.dp, colors.outlineVariant),
            shadowElevation = 3.dp,
        ) {
            Row(Modifier.padding(start = 12.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(guide.suggestion, Modifier.weight(1f, fill = false).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.titleMedium)
                TooltipIconButton(Strings.spelling_dismiss_guide, onClick = onDismiss,
                    modifier = Modifier.size(32.dp).testTag(SpellingTags.GuideClose)) {
                    Icon(ViewSymbols.Close, contentDescription = null, tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(16.dp))
                }
            }
        }
    }) { children, constraints ->
        val bubble = children.single().measure(constraints.copy(minWidth = 0, minHeight = 0))
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val gap = 6.dp.roundToPx()
        layout(width, height) {
            val bounds = wordInView(guide.word)
            if (bounds.right > 0f && bounds.left < width && bounds.bottom > 0f && bounds.top < height) {
                val x = bounds.center.x.roundToInt() - bubble.width / 2
                val above = bounds.top.roundToInt() - gap - bubble.height
                val y = if (above >= 0) above else bounds.bottom.roundToInt() + gap
                bubble.place(IntOffset(x.coerceIn(0, (width - bubble.width).coerceAtLeast(0)),
                    y.coerceIn(0, (height - bubble.height).coerceAtLeast(0))))
            }
        }
    }
}
