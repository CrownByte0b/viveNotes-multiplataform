package com.vivenotes.ui.spelling

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import com.vivenotes.ai.InkWord
import com.vivenotes.ink.InkPageReader
import com.vivenotes.ink.selectionLine
import com.vivenotes.model.PageDoc
import com.vivenotes.spelling.InkSpelling
import com.vivenotes.spelling.SpellingIssue
import com.vivenotes.ui.canvas.INK_LAYER_TAG
import com.vivenotes.ui.shell.WorkspaceScreen
import com.vivenotes.ui.theme.ViveNotesTheme
import com.vivenotes.workspace.WorkspaceState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.abs
import kotlin.test.*

/** The fake service the editor and Settings see: what was dismissed, and words it was asked to keep. */
internal class FakeInkSpelling(
    issues: List<SpellingIssue> = emptyList(),
    words: List<String>? = emptyList(),
    private val lookUp: suspend (SpellingIssue) -> List<String> = { listOf("receive", "relieve") },
) : InkSpelling {
    override val enabled = MutableStateFlow(true)
    override fun setEnabled(enabled: Boolean) { this.enabled.value = enabled }
    override val issues = MutableStateFlow(issues)
    override suspend fun suggestions(issue: SpellingIssue) = lookUp(issue)
    val dismissals = mutableListOf<Pair<SpellingIssue, Boolean>>()
    override fun dismiss(issue: SpellingIssue, all: Boolean) {
        dismissals += issue to all
        issues.update { it - issue }
    }
    override val personalWords = MutableStateFlow(words)
    override fun addPersonalWords(words: Collection<String>) =
        personalWords.update { (it.orEmpty() + words.map(String::lowercase)).distinct().sorted() }
    override fun removePersonalWords(words: Collection<String>) =
        personalWords.update { it.orEmpty() - words.map(String::lowercase).toSet() }
}

@OptIn(ExperimentalTestApi::class)
class InkSpellingOverlayTest {
    private val base = WorkspaceState.demo()
    private val pageId = base.selectedPageId
    // The line `selectionLine` draws, 10..110 at y 200, read as one misspelled word.
    private val recieve = SpellingIssue(pageId, InkWord("recieve", 10f, 190f, 110f, 210f, listOf("source"), false))
    private val wierd = SpellingIssue(pageId, InkWord("wierd", 10f, 290f, 110f, 310f, listOf("other"), true))

    private fun workspace(): WorkspaceState {
        val ink = InkPageReader.read(pageId, listOf(selectionLine(pageId = pageId)), emptyList(), emptyList())
        return base.updatePage(pageId) { it.copy(document = PageDoc(outlines = emptyList()), ink = ink) }
    }

    private fun ComposeUiTest.editor(spelling: InkSpelling?, state: androidx.compose.runtime.MutableState<WorkspaceState>) =
        setContent { ViveNotesTheme { WorkspaceScreen(state.value, { state.value = it(state.value) }, spelling = spelling) } }

    private fun SpellingIssue.middle() = Offset((word.left + word.right) / 2, (word.top + underline) / 2)

    private fun ComposeUiTest.click(issue: SpellingIssue) = onNodeWithTag(INK_LAYER_TAG).performMouseInput {
        click(issue.middle())
    }

    private fun ComposeUiTest.rightClick(issue: SpellingIssue) = onNodeWithTag(INK_LAYER_TAG).performMouseInput {
        rightClick(issue.middle())
    }

    private fun ComposeUiTest.choose(issue: SpellingIssue, suggestion: String) {
        rightClick(issue)
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(SpellingTags.suggestion(suggestion)).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag(SpellingTags.suggestion(suggestion)).performClick()
        onNodeWithTag(SpellingTags.Guide).assertIsDisplayed()
    }

    @Test fun rightClickingAWordOffersItsSuggestionsAndTheChoiceStaysAboveTheWord() = runDesktopComposeUiTest(width = 1500, height = 900) {
        val spelling = FakeInkSpelling(listOf(recieve))
        val state = mutableStateOf(workspace())
        editor(spelling, state)
        onNodeWithTag(SpellingTags.mark("recieve")).assertExists()
            .assertContentDescriptionEquals("Possible misspelling: recieve")
        rightClick(recieve)
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(SpellingTags.suggestion("relieve")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag(SpellingTags.suggestion("receive")).assertIsDisplayed()
        onNodeWithTag(SpellingTags.Ignore).assertIsDisplayed()
        onNodeWithTag(SpellingTags.Add).assertIsDisplayed()
        // The right-click opened the word, not a selection of the ink under it, nor the page's Paste.
        runOnIdle { assertNull(state.value.selectedInk) }
        onNodeWithTag(com.vivenotes.ui.shell.WorkspaceTestTags.CanvasPaste).assertDoesNotExist()

        onNodeWithTag(SpellingTags.suggestion("receive")).performClick()
        onNodeWithTag(SpellingTags.Menu).assertDoesNotExist()
        onNodeWithText("receive").assertIsDisplayed()
        val guide = onNodeWithTag(SpellingTags.Guide).getBoundsInRoot()
        val word = onNodeWithTag(SpellingTags.mark("recieve")).getBoundsInRoot()
        assertTrue(guide.bottom <= word.top, "guide $guide over word $word")
        assertEquals(((word.left + word.right) / 2).value, ((guide.left + guide.right) / 2).value, 1f)

        onNodeWithTag(SpellingTags.GuideClose).performClick()
        onNodeWithTag(SpellingTags.Guide).assertDoesNotExist()
        runOnIdle { assertTrue(spelling.dismissals.isEmpty()) }
    }

    @Test fun aLeftClickOnAWordSelectsItsInkAndARightClickStillOffersItsSuggestions() = runDesktopComposeUiTest(width = 1500, height = 900) {
        val state = mutableStateOf(workspace())
        editor(FakeInkSpelling(listOf(recieve)), state)
        click(recieve)
        onNodeWithTag(SpellingTags.Menu).assertDoesNotExist()
        runOnIdle { assertNotNull(state.value.selectedInk) }

        // Over the selected ink: the word's suggestions, and not the selection's own menu as well.
        rightClick(recieve)
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(SpellingTags.suggestion("receive")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag(com.vivenotes.ui.canvas.ObjectMenuTags.Cut).assertDoesNotExist()
    }

    @Test fun aFingerTapOnAWordOffersItsSuggestions() = runDesktopComposeUiTest(width = 1500, height = 900) {
        val state = mutableStateOf(workspace())
        editor(FakeInkSpelling(listOf(recieve)), state)
        onNodeWithTag(INK_LAYER_TAG).performTouchInput { click(recieve.middle()) }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(SpellingTags.suggestion("receive")).fetchSemanticsNodes().isNotEmpty() }
        runOnIdle { assertNull(state.value.selectedInk) }
    }

    @Test fun draggingFromAWordStillMovesItsInk() = runDesktopComposeUiTest(width = 1500, height = 900) {
        val spelling = FakeInkSpelling(listOf(recieve))
        val state = mutableStateOf(workspace())
        editor(spelling, state)
        onNodeWithTag(INK_LAYER_TAG).performMouseInput {
            updatePointerTo(Offset(60f, 200f)); press(); moveBy(Offset(40f, 30f), delayMillis = 80); release()
        }
        waitUntil(timeoutMillis = 5_000) { state.value.pendingInkEdits.isNotEmpty() }
        onNodeWithTag(SpellingTags.Menu).assertDoesNotExist()
        runOnIdle { assertNotNull(state.value.selectedInk) }
    }

    @Test fun ignoreAndAddGoToTheDictionaryAndTakeTheWordsGuideAway() = runDesktopComposeUiTest(width = 1500, height = 900) {
        val spelling = FakeInkSpelling(listOf(recieve, wierd)) { issue ->
            if (issue.word.text == "wierd") listOf("weird") else listOf("receive")
        }
        val state = mutableStateOf(workspace())
        editor(spelling, state)
        choose(recieve, "receive")
        rightClick(recieve)
        onNodeWithTag(SpellingTags.Ignore).performClick()
        onNodeWithTag(SpellingTags.Menu).assertDoesNotExist()
        onNodeWithTag(SpellingTags.Guide).assertDoesNotExist()
        onNodeWithTag(SpellingTags.mark("recieve")).assertDoesNotExist()

        rightClick(wierd)
        onNodeWithTag(SpellingTags.Add).performClick()
        onNodeWithTag(SpellingTags.mark("wierd")).assertDoesNotExist()
        runOnIdle { assertEquals(listOf(recieve to false, wierd to true), spelling.dismissals) }
    }

    /** Android 26b7be2: read mode shows the page as written, and the guide comes back with writing. */
    @Test fun readModeHidesTheUnderlineAndTheGuideUntilItEnds() = runDesktopComposeUiTest(width = 1500, height = 900) {
        val spelling = FakeInkSpelling(listOf(recieve))
        val state = mutableStateOf(workspace())
        editor(spelling, state)
        choose(recieve, "receive")
        onNodeWithTag(SpellingTags.mark("recieve")).assertExists()

        runOnIdle { state.value = state.value.toggleReadMode() }
        onNodeWithTag(SpellingTags.mark("recieve")).assertDoesNotExist()
        onNodeWithTag(SpellingTags.Guide).assertDoesNotExist()
        // Nor does the word open where its underline was.
        rightClick(recieve)
        onNodeWithTag(SpellingTags.Menu).assertDoesNotExist()

        runOnIdle { state.value = state.value.toggleReadMode() }
        onNodeWithTag(SpellingTags.mark("recieve")).assertExists()
        onNodeWithTag(SpellingTags.Guide).assertIsDisplayed()
    }

    @Test fun theGuideIsScopedToTheOpenPageAndTheSpellingSetting() = runDesktopComposeUiTest(width = 1500, height = 900) {
        val spelling = FakeInkSpelling(listOf(recieve))
        val state = mutableStateOf(workspace())
        editor(spelling, state)
        choose(recieve, "receive")
        val other = base.selectedSection!!.pages.first { it.id != pageId }.id
        runOnIdle { state.value = state.value.selectPage(other) }
        onNodeWithTag(SpellingTags.Guide).assertDoesNotExist()
        // A mark for another page is never drawn on this one.
        onNodeWithTag(SpellingTags.mark("recieve")).assertDoesNotExist()
        runOnIdle { state.value = state.value.selectPage(pageId) }
        onNodeWithTag(SpellingTags.mark("recieve")).assertExists()
        onNodeWithTag(SpellingTags.Guide).assertDoesNotExist()

        choose(recieve, "receive")
        runOnIdle { spelling.setEnabled(false) }
        onNodeWithTag(SpellingTags.Guide).assertDoesNotExist()
        onNodeWithTag(SpellingTags.mark("recieve")).assertDoesNotExist()
        // Off, a click on the word is an ordinary click on its ink.
        click(recieve)
        onNodeWithTag(SpellingTags.Menu).assertDoesNotExist()
        runOnIdle { assertNotNull(state.value.selectedInk) }
        runOnIdle { spelling.setEnabled(true) }
        onNodeWithTag(SpellingTags.mark("recieve")).assertExists()
        onNodeWithTag(SpellingTags.Guide).assertDoesNotExist()
        // Back on, without changing page, the word opens again.
        rightClick(recieve)
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(SpellingTags.suggestion("receive")).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun aRightClickUnderADescenderOpensTheWordOnTheLineBelow() = runDesktopComposeUiTest(width = 1500, height = 900) {
        // Closely spaced lines: the upper word's descender reaches to 240, so its underline sits under
        // its baseline at 222, and the next line's word starts at 228.
        val upper = SpellingIssue(pageId, InkWord("recieve", 150f, 200f, 250f, 240f, listOf("ink"), false), underline = 222f)
        val lower = SpellingIssue(pageId, InkWord("wierd", 150f, 228f, 250f, 260f, listOf("next"), true))
        val spelling = FakeInkSpelling(listOf(upper, lower)) { issue ->
            if (issue.word.text == "wierd") listOf("weird") else listOf("receive")
        }
        editor(spelling, mutableStateOf(workspace()))
        onNodeWithTag(INK_LAYER_TAG).performMouseInput { rightClick(Offset(200f, 235f)) }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(SpellingTags.suggestion("weird")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag(SpellingTags.suggestion("receive")).assertDoesNotExist()
    }

    @Test fun theMenuIsOneRowCentredAboveTheWordAndBelowAWordAtTheTopOfTheView() = runDesktopComposeUiTest(width = 1500, height = 900) {
        // Android's placement: centred on the word, above it, or below it with no room above.
        val low = SpellingIssue(pageId, InkWord("recieve", 400f, 330f, 500f, 352f, listOf("x"), false))
        val high = SpellingIssue(pageId, InkWord("wierd", 400f, 12f, 500f, 30f, listOf("y"), false))
        val state = mutableStateOf(workspace())
        editor(FakeInkSpelling(listOf(low, high)) { listOf("receive") }, state)
        for ((issue, above) in listOf(low to true, high to false)) {
            rightClick(issue)
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(SpellingTags.suggestion("receive")).fetchSemanticsNodes().isNotEmpty() }
            waitForIdle()
            val menu = onNodeWithTag(SpellingTags.Menu).fetchSemanticsNode().boundsInWindow
            val word = onNodeWithTag(SpellingTags.mark(issue.word.text)).fetchSemanticsNode().boundsInWindow
            if (above) assertEquals(word.top - 4f, menu.bottom, 1.5f, "menu $menu over word $word")
            else assertEquals(word.bottom + 4f, menu.top, 1.5f, "menu $menu under word $word")
            assertEquals(word.center.x, menu.center.x, 1.5f)
            // One row: the suggestion and both commands side by side.
            val suggestion = onNodeWithTag(SpellingTags.suggestion("receive")).getUnclippedBoundsInRoot()
            val ignore = onNodeWithTag(SpellingTags.Ignore).getUnclippedBoundsInRoot()
            val add = onNodeWithTag(SpellingTags.Add).getUnclippedBoundsInRoot()
            assertEquals(suggestion.top.value, ignore.top.value, 1f)
            assertEquals(ignore.top.value, add.top.value, 1f)
            assertTrue(suggestion.right <= ignore.left && ignore.right <= add.left)
            // A click outside closes it and does nothing else.
            onNodeWithTag(INK_LAYER_TAG).performMouseInput { click(Offset(900f, 600f)) }
            onNodeWithTag(SpellingTags.Menu).assertDoesNotExist()
            runOnIdle { assertNull(state.value.selectedInk) }
        }
    }

    @Test fun aWaveStandsInForSuggestionsStillBeingLookedUp() = runDesktopComposeUiTest(width = 1500, height = 900) {
        val found = CompletableDeferred<List<String>>()
        val spelling = FakeInkSpelling(listOf(recieve)) { found.await() }
        editor(spelling, mutableStateOf(workspace()))
        rightClick(recieve)
        onNodeWithTag(SpellingTags.MenuLoading).assertIsDisplayed()
        onNodeWithTag(SpellingTags.Ignore).assertIsDisplayed()
        found.complete(listOf("receive"))
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(SpellingTags.suggestion("receive")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag(SpellingTags.MenuLoading).assertDoesNotExist()
    }

    @Test fun withNoSuggestionsOnlyTheTwoCommandsAreOffered() = runDesktopComposeUiTest(width = 1500, height = 900) {
        val spelling = FakeInkSpelling(listOf(recieve)) { emptyList() }
        editor(spelling, mutableStateOf(workspace()))
        rightClick(recieve)
        onNodeWithTag(SpellingTags.Add).assertIsDisplayed()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(SpellingTags.MenuLoading).fetchSemanticsNodes().isEmpty() }
        onNodeWithTag(SpellingTags.Ignore).assertIsDisplayed()
    }

    @Test fun withoutASpellingServiceNothingIsMarked() = runDesktopComposeUiTest(width = 1500, height = 900) {
        val state = mutableStateOf(workspace())
        editor(null, state)
        onNodeWithTag(SpellingTags.mark("recieve")).assertDoesNotExist()
        click(recieve)
        onNodeWithTag(SpellingTags.Menu).assertDoesNotExist()
        runOnIdle { assertNotNull(state.value.selectedInk) }
        rightClick(recieve)
        onNodeWithTag(SpellingTags.Menu).assertDoesNotExist()
    }

    @Test fun scrollingMovesTheGuideBelowAWordAtTheTopAndHidesItOffscreen() = runDesktopComposeUiTest(width = 800, height = 600) {
        var scroll by mutableFloatStateOf(0f)
        var zoom by mutableFloatStateOf(1f)
        val word = recieve.word
        setContent {
            val density = LocalDensity.current.density
            ViveNotesTheme {
                SpellingGuideBubble(SpellingGuide(word, "receive"), wordInView = { w ->
                    val scale = zoom * density
                    Rect(w.left * scale, w.top * scale - scroll * density, w.right * scale, w.bottom * scale - scroll * density)
                }, onDismiss = {})
            }
        }
        val initial = onNodeWithTag(SpellingTags.Guide).getBoundsInRoot()
        assertTrue(initial.bottom <= 190.dp)
        // The word near the top of the view: the guide moves under it.
        runOnIdle { scroll = 180f }
        assertTrue(onNodeWithTag(SpellingTags.Guide).getBoundsInRoot().top >= 30.dp)
        runOnIdle { scroll = 250f }
        onNodeWithTag(SpellingTags.Guide).assertIsNotDisplayed()
        runOnIdle { scroll = 0f }
        assertEquals(initial, onNodeWithTag(SpellingTags.Guide).getBoundsInRoot())
        // Zoomed in, it keeps its size and moves with the word.
        runOnIdle { zoom = 1.5f }
        val zoomed = onNodeWithTag(SpellingTags.Guide).getBoundsInRoot()
        assertEquals(initial.width.value, zoomed.width.value, 1f)
        assertEquals(95f, (zoomed.top - initial.top).value, 2f)
        assertTrue(abs(((zoomed.left + zoomed.right) / 2).value - 90f) < 1f)
    }
}
