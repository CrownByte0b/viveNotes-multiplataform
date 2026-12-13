package com.vivenotes.ui.spelling

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.vivenotes.ui.theme.ViveNotesTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** The word list, driven by its inputs as the spelling service drives it: Android's PersonalDictionaryScreenTest. */
@OptIn(ExperimentalTestApi::class)
class DictionaryPaneTest {
    private var words by mutableStateOf<List<String>?>(null)
    private val removed = mutableListOf<String>()
    private val restored = mutableListOf<String>()

    private fun ComposeUiTest.pane() = setContent {
        ViveNotesTheme {
            DictionaryPane(
                words = words,
                // As the service does: the list comes back without the word.
                onRemove = { word -> removed += word; words = words?.minus(word) },
                onRestore = { word -> restored += word; words = words?.plus(word)?.sorted() },
                onClose = {},
            )
        }
    }

    @Test fun aListStillLoadingIsNotShownAsEmpty() = runDesktopComposeUiTest(width = 400, height = 700) {
        pane()
        onNodeWithTag(SpellingTags.DictionaryLoading).assertIsDisplayed()
        onNodeWithTag(SpellingTags.DictionaryEmpty).assertDoesNotExist()
        onNodeWithTag(SpellingTags.DictionaryCount).assertDoesNotExist()

        runOnIdle { words = emptyList() }
        onNodeWithTag(SpellingTags.DictionaryEmpty).assertIsDisplayed()
        onNodeWithTag(SpellingTags.DictionaryLoading).assertDoesNotExist()
        onNodeWithTag(SpellingTags.DictionaryCount).assertTextEquals("0 words")
    }

    @Test fun searchNarrowsTheListAndTheCountSaysHowMany() = runDesktopComposeUiTest(width = 400, height = 700) {
        words = listOf("o'clock", "vivenotes", "zettel", "zettelkasten")
        pane()
        onNodeWithTag(SpellingTags.DictionaryCount).assertTextEquals("4 words")
        onNodeWithTag(SpellingTags.word("vivenotes")).assertIsDisplayed()

        onNodeWithTag(SpellingTags.DictionarySearch).performTextInput("Zett")
        onNodeWithTag(SpellingTags.DictionaryCount).assertTextEquals("4 words · 2 matches")
        onNodeWithTag(SpellingTags.word("zettel")).assertIsDisplayed()
        onNodeWithTag(SpellingTags.word("zettelkasten")).assertIsDisplayed()
        onNodeWithTag(SpellingTags.word("vivenotes")).assertDoesNotExist()

        onNodeWithTag(SpellingTags.DictionarySearch).performTextInput("q")
        onNodeWithTag(SpellingTags.DictionaryNoMatch).assertTextEquals("No words match “Zettq”")
        onNodeWithTag(SpellingTags.DictionaryCount).assertTextEquals("4 words · 0 matches")

        onNodeWithTag(SpellingTags.DictionaryClearSearch).performClick()
        onNodeWithTag(SpellingTags.DictionaryCount).assertTextEquals("4 words")
        onNodeWithTag(SpellingTags.word("vivenotes")).assertIsDisplayed()
    }

    @Test fun removingAWordOffersUndo() = runDesktopComposeUiTest(width = 400, height = 700) {
        words = listOf("vivenotes", "zettel")
        pane()
        onNodeWithTag(SpellingTags.remove("zettel")).performClick()
        runOnIdle { assertEquals(listOf("zettel"), removed) }
        onNodeWithTag(SpellingTags.word("zettel")).assertDoesNotExist()
        onNodeWithTag(SpellingTags.DictionaryCount).assertTextEquals("1 word")
        onNodeWithText("Removed “zettel”").assertIsDisplayed()

        onNodeWithTag(SpellingTags.DictionaryUndo).performClick()
        runOnIdle { assertEquals(listOf("zettel"), restored) }
        onNodeWithTag(SpellingTags.word("zettel")).assertIsDisplayed()
        onNodeWithTag(SpellingTags.DictionaryCount).assertTextEquals("2 words")
        onNodeWithTag(SpellingTags.DictionaryRemoved).assertDoesNotExist()
    }

    @Test fun theUndoToastGoesAwayOnItsOwnAndOnlyTheNewestRemovalIsOffered() = runDesktopComposeUiTest(width = 400, height = 700) {
        words = listOf("vivenotes", "zettel")
        pane()
        onNodeWithTag(SpellingTags.remove("zettel")).performClick()
        mainClock.advanceTimeBy(6_000)
        onNodeWithTag(SpellingTags.remove("vivenotes")).performClick()
        onNodeWithText("Removed “vivenotes”").assertIsDisplayed()
        onNodeWithText("Removed “zettel”").assertDoesNotExist()
        // The first removal's time is up, but the toast now belongs to the second.
        mainClock.advanceTimeBy(6_000)
        onNodeWithTag(SpellingTags.DictionaryRemoved).assertIsDisplayed()
        mainClock.advanceTimeBy(5_000)
        onNodeWithTag(SpellingTags.DictionaryRemoved).assertDoesNotExist()
        onNodeWithTag(SpellingTags.DictionaryEmpty).assertIsDisplayed()
        runOnIdle { assertEquals(emptyList(), restored) }
    }
}
