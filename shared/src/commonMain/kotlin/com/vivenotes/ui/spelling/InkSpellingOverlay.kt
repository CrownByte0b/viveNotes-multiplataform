package com.vivenotes.ui.spelling

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.vivenotes.ai.InkWord
import com.vivenotes.localization.Strings
import com.vivenotes.spelling.SpellingIssue
import com.vivenotes.ui.components.LocalPopupLayerDensity
import com.vivenotes.ui.components.PopupTooltipScope
import com.vivenotes.ui.components.TooltipIconButton
import com.vivenotes.ui.components.WavyLoadingIndicator
import com.vivenotes.ui.components.dismissPopupOnEscape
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
 * A word's suggestions, then Ignore and Add to dictionary, in one row that scrolls sideways when the
 * page is too narrow for it: Android's frosted menu. It sits centred above the word, or below it when
 * there is no room above, and stays over the page's view, so all it covers is the page it blurs.
 * [word] is the word's box in the parent's pixels. A wave stands in for the suggestions while they
 * are looked up; with none, only the two commands are left. A click outside or Escape closes it.
 */
@Composable
internal fun SpellingSuggestionMenu(
    word: Rect,
    choices: List<String>?,
    onDismiss: () -> Unit,
    onChoose: (String) -> Unit,
    onIgnore: () -> Unit,
    onAdd: () -> Unit,
    backdrop: SpellingBackdrop? = null,
) {
    val contentDensity = LocalDensity.current
    // Component popup layers use host window coordinates. Keep their placement at the host density,
    // while the menu's buttons keep the user's Interface scale, as ContextMenu does.
    val layerDensity = LocalPopupLayerDensity.current ?: contentDensity
    val windowSize = LocalWindowInfo.current.containerSize
    val area = backdrop?.bounds?.invoke() ?: IntRect(IntOffset.Zero, windowSize)
    val maxWidth = with(contentDensity) { (area.width.toDp() - 8.dp).coerceAtLeast(1.dp) }
    val gap = with(contentDensity) { 4.dp.roundToPx() }
    var bounds by remember { mutableStateOf(IntRect.Zero) }
    val position = remember(gap, backdrop) { SpellingMenuPosition(gap, { backdrop?.bounds?.invoke() }) { bounds = it } }
    CompositionLocalProvider(LocalDensity provides layerDensity) {
        Box(Modifier.offset { word.topLeft.round() }
            .size(with(layerDensity) { word.width.coerceAtLeast(1f).toDp() }, with(layerDensity) { word.height.coerceAtLeast(1f).toDp() })) {
            Popup(position, onDismissRequest = onDismiss, properties = PopupProperties(focusable = true)) {
                PopupTooltipScope("spelling menu") {
                    CompositionLocalProvider(LocalDensity provides contentDensity) {
                        val sample by produceState<ImageBitmap?>(null, backdrop, bounds) {
                            value = null
                            if (backdrop != null && !bounds.isEmpty) {
                                // The canvas records what it shows while it draws: let it draw once first.
                                withFrameNanos { }
                                value = backdrop.sample(bounds, contentDensity)
                            }
                        }
                        val colors = spellingSurfaceColors()
                        SpellingSurface(
                            modifier = Modifier.widthIn(max = maxWidth).testTag(SpellingTags.Menu).dismissPopupOnEscape(onDismiss),
                            hasBackdrop = sample != null,
                            backdrop = {
                                sample?.let { Image(it, contentDescription = null, contentScale = ContentScale.FillBounds,
                                    modifier = Modifier.fillMaxSize()) }
                            },
                        ) {
                            val actionColors = ButtonDefaults.textButtonColors(contentColor = colors.content)
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (choices == null) {
                                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                        WavyLoadingIndicator(Modifier.testTag(SpellingTags.MenuLoading)
                                            .semantics { contentDescription = Strings.spelling_suggestions_loading }, size = 24.dp)
                                    }
                                }
                                choices.orEmpty().forEach { choice ->
                                    TextButton(onClick = { onChoose(choice) }, colors = actionColors,
                                        modifier = Modifier.testTag(SpellingTags.suggestion(choice))) {
                                        Text(choice, maxLines = 1)
                                    }
                                }
                                if (choices == null || choices.isNotEmpty()) {
                                    VerticalDivider(Modifier.padding(horizontal = 4.dp).height(24.dp), color = colors.outline)
                                }
                                TextButton(onClick = onIgnore, colors = actionColors, modifier = Modifier.testTag(SpellingTags.Ignore)) {
                                    Text(Strings.spelling_ignore, maxLines = 1)
                                }
                                TextButton(onClick = onAdd, colors = actionColors, modifier = Modifier.testTag(SpellingTags.Add)) {
                                    Text(Strings.spelling_add, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Android's colours for the spelling menu and guide, its theme's `surfaceContainerHigh`,
 * `outlineVariant` and `onSurface`. The dark three are the desktop theme's too; the light three are
 * Android's, a shade darker than the desktop's GNOME greys.
 */
internal data class SpellingSurfaceColors(val tint: Color, val outline: Color, val content: Color)

private val DarkSpellingSurface = SpellingSurfaceColors(Color(0xFF1E2024), Color(0xFF3A3A3A), Color(0xFFE6E6E6))
private val LightSpellingSurface = SpellingSurfaceColors(Color(0xFFEDEDED), Color(0xFFDDDDDD), Color(0xFF1B1B1B))

@Composable
internal fun spellingSurfaceColors(): SpellingSurfaceColors =
    if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) DarkSpellingSurface else LightSpellingSurface

/** Android's `MaterialTheme.shapes.large`: it keeps Material's 16 dp, where the desktop's is 12. */
private val SpellingSurfaceShape = RoundedCornerShape(16.dp)

/** The page blurred beneath, under a tint shared by the suggestions and the chosen spelling. */
@Composable
internal fun SpellingSurface(
    modifier: Modifier = Modifier,
    hasBackdrop: Boolean,
    backdrop: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val colors = spellingSurfaceColors()
    Surface(modifier = modifier, shape = SpellingSurfaceShape, color = Color.Transparent,
        contentColor = colors.content, border = BorderStroke(Dp.Hairline, colors.outline),
        shadowElevation = 3.dp) {
        Box {
            if (hasBackdrop) {
                // Blur the page beneath the spelling controls.
                Box(Modifier.matchParentSize().blur(12.dp)) { backdrop() }
            }
            // Background tint shared by the suggestions and the selected spelling.
            Box(Modifier.background(colors.tint.copy(alpha = if (hasBackdrop) 0.70f else 0.80f))) {
                content()
            }
        }
    }
}

/**
 * The page as the spelling menu and guide blur it: [layer] holds what the canvas last drew, in its
 * own pixels, over [background], the colour behind the canvas; [bounds] is the canvas's place in
 * the window, in the same pixels.
 */
internal class SpellingBackdrop(val layer: GraphicsLayer, val background: Color, val bounds: () -> IntRect)

/** Draws as before and keeps what was drawn in [layer], for the spelling menu and guide to blur. */
internal fun Modifier.recordSpellingBackdrop(layer: GraphicsLayer?): Modifier =
    if (layer == null) this else drawWithContent {
        layer.record { this@drawWithContent.drawContent() }
        drawLayer(layer)
    }

/**
 * The menu is a popup, a component of its own on native Wayland, so it cannot draw the page's layer
 * live. As on Android, sample only the patch of the page beneath it, at quarter resolution on each
 * axis, once it is placed. [window] is the menu's place in the window.
 */
private fun SpellingBackdrop.sample(window: IntRect, density: Density): ImageBitmap {
    val canvas = bounds()
    val region = window.translate(-canvas.left, -canvas.top)
    val bitmap = ImageBitmap((region.width / 4).coerceAtLeast(1), (region.height / 4).coerceAtLeast(1))
    val size = Size(bitmap.width.toFloat(), bitmap.height.toFloat())
    CanvasDrawScope().draw(density, LayoutDirection.Ltr, Canvas(bitmap), size) {
        drawRect(background)
        scale(bitmap.width / region.width.toFloat(), bitmap.height / region.height.toFloat(), pivot = Offset.Zero) {
            translate(-region.left.toFloat(), -region.top.toFloat()) { drawLayer(layer) }
        }
    }
    return bitmap
}

/**
 * Centred on the word, above it with a [gap], or below it when there is no room above. Kept within
 * [area], the page's view in window pixels when there is one, else the window.
 */
private class SpellingMenuPosition(
    private val gap: Int,
    private val area: () -> IntRect?,
    private val onPositioned: (IntRect) -> Unit,
) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
                                   popupContentSize: IntSize): IntOffset {
        val within = area() ?: IntRect(IntOffset.Zero, windowSize)
        val above = anchorBounds.top - gap - popupContentSize.height
        val offset = IntOffset(
            (anchorBounds.center.x - popupContentSize.width / 2)
                .coerceIn(within.left, (within.right - popupContentSize.width).coerceAtLeast(within.left)),
            (if (above >= within.top) above else anchorBounds.bottom + gap)
                .coerceIn(within.top, (within.bottom - popupContentSize.height).coerceAtLeast(within.top)),
        )
        onPositioned(IntRect(offset, popupContentSize))
        return offset
    }
}

/**
 * The chosen spelling over the page, above the word it is for, or below it when the word is at the
 * top of the view; hidden while the word is out of view. It stays on that place while the word is
 * erased and written again, and follows scrolling and zoom: [wordInView] maps the word's page box
 * into this layout's coordinates, and is read while placing so neither needs a recomposition.
 * With a [backdrop], the page and its ink are drawn again blurred beneath it, so the blur follows
 * writing and scrolling.
 */
@Composable
internal fun SpellingGuideBubble(
    guide: SpellingGuide,
    wordInView: (InkWord) -> Rect,
    backdrop: SpellingBackdrop? = null,
    onDismiss: () -> Unit,
) {
    var position by remember { mutableStateOf(IntOffset.Zero) }
    val opacity = remember(guide) { Animatable(0f) }
    val fade = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    LaunchedEffect(opacity) { opacity.animateTo(1f, fade) }
    Layout(modifier = Modifier.fillMaxSize(), content = {
        SpellingSurface(
            modifier = Modifier.graphicsLayer { alpha = opacity.value }.testTag(SpellingTags.Guide),
            hasBackdrop = backdrop != null,
            backdrop = {
                if (backdrop != null) Spacer(Modifier.fillMaxSize().drawBehind {
                    drawRect(backdrop.background)
                    translate(-position.x.toFloat(), -position.y.toFloat()) { drawLayer(backdrop.layer) }
                })
            },
        ) {
            Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(guide.suggestion, Modifier.weight(1f, fill = false).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.labelLarge)
                TooltipIconButton(Strings.spelling_dismiss_guide, onClick = onDismiss,
                    modifier = Modifier.testTag(SpellingTags.GuideClose)) {
                    Icon(ViewSymbols.Close, contentDescription = null)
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
                position = IntOffset(x.coerceIn(0, (width - bubble.width).coerceAtLeast(0)),
                    y.coerceIn(0, (height - bubble.height).coerceAtLeast(0)))
                bubble.place(position)
            }
        }
    }
}
