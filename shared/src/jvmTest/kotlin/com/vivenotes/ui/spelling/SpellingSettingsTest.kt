package com.vivenotes.ui.spelling

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.vivenotes.ai.AiModelInstallState
import com.vivenotes.ai.AiModels
import com.vivenotes.ai.AiModelsState
import com.vivenotes.ai.FormulaEngine
import com.vivenotes.spelling.InkSpelling
import com.vivenotes.ui.ribbon.settings.ModelsTags
import com.vivenotes.ui.shell.WorkspaceScreen
import com.vivenotes.ui.shell.WorkspaceTestTags
import com.vivenotes.ui.theme.ViveNotesTheme
import com.vivenotes.workspace.RibbonTab
import com.vivenotes.workspace.WorkspaceState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Settings ▸ Dictionary and the Models pane's spelling switch, in the workspace. */
@OptIn(ExperimentalTestApi::class)
class SpellingSettingsTest {
    private val models = object : AiModels {
        override val state = MutableStateFlow(AiModelsState(handwritingText = AiModelInstallState.Installed))
        override fun download(engine: FormulaEngine) {}
        override fun delete(engine: FormulaEngine) {}
        override fun selectFormulaEngine(engine: FormulaEngine) {}
    }

    private fun ComposeUiTest.settings(spelling: InkSpelling?) = setContent {
        var state by remember { mutableStateOf(WorkspaceState.demo().copy(activeTab = RibbonTab.Settings)) }
        ViveNotesTheme { WorkspaceScreen(state, { state = it(state) }, aiModels = models, spelling = spelling) }
    }

    @Test fun theDictionaryTabOpensTheWordsTheWriterAddedAndTakesThemOut() = runDesktopComposeUiTest(width = 1500, height = 900) {
        val spelling = FakeInkSpelling(words = listOf("vivenotes", "zettel"))
        settings(spelling)
        onNodeWithTag(SpellingTags.DictionaryOpen).assertIsDisplayed().assertIsNotSelected()
            .assertTextEquals("Dictionary").performClick()
        onNodeWithTag(SpellingTags.DictionaryOpen).assertIsSelected()
        onNodeWithTag(SpellingTags.Dictionary).assertIsDisplayed()
        onNodeWithTag(SpellingTags.DictionaryCount).assertTextEquals("2 words")

        onNodeWithTag(SpellingTags.remove("zettel")).performClick()
        runOnIdle { assertEquals(listOf("vivenotes"), spelling.personalWords.value) }
        onNodeWithTag(SpellingTags.DictionaryUndo).performClick()
        runOnIdle { assertEquals(listOf("vivenotes", "zettel"), spelling.personalWords.value) }
        onNodeWithTag(SpellingTags.word("zettel")).assertIsDisplayed()

        // The tab closes it again, and so does Escape.
        onNodeWithTag(SpellingTags.DictionaryOpen).performClick()
        onNodeWithTag(SpellingTags.Dictionary).assertDoesNotExist()
        onNodeWithTag(SpellingTags.DictionaryOpen).performClick()
        onNodeWithTag(SpellingTags.Dictionary).assertIsDisplayed()
        onNodeWithTag(WorkspaceTestTags.HeaderBar).performKeyInput { pressKey(Key.Escape) }
        onNodeWithTag(SpellingTags.Dictionary).assertDoesNotExist()
    }

    @Test fun theDictionaryIsOfferedWithCheckingOff() = runDesktopComposeUiTest(width = 1500, height = 900) {
        val spelling = FakeInkSpelling(words = listOf("zettel")).apply { setEnabled(false) }
        settings(spelling)
        onNodeWithTag(SpellingTags.DictionaryOpen).performClick()
        onNodeWithTag(SpellingTags.word("zettel")).assertIsDisplayed()
    }

    @Test fun withoutASpellingCheckerThereIsNoDictionaryOrSwitch() = runDesktopComposeUiTest(width = 1500, height = 900) {
        settings(null)
        onNodeWithTag(SpellingTags.DictionaryOpen).assertDoesNotExist()
        onNodeWithTag(ModelsTags.Open).performClick()
        onNodeWithTag(ModelsTags.Spelling).assertDoesNotExist()
    }

    @Test fun theModelsSwitchTurnsCheckingOffAndOn() = runDesktopComposeUiTest(width = 1500, height = 900) {
        val spelling = FakeInkSpelling()
        settings(spelling)
        onNodeWithTag(ModelsTags.Open).performClick()
        onNodeWithTag(ModelsTags.Spelling).assertIsDisplayed().assertIsOn()
        onNodeWithText("Possible misspellings are underlined in red").assertIsDisplayed()
        onNodeWithTag(ModelsTags.Spelling).performClick().assertIsOff()
        runOnIdle { assertFalse(spelling.enabled.value) }
        onNodeWithTag(ModelsTags.Spelling).performClick().assertIsOn()
        runOnIdle { assertTrue(spelling.enabled.value) }
        // Changed elsewhere, the switch follows.
        runOnIdle { spelling.setEnabled(false) }
        onNodeWithTag(ModelsTags.Spelling).assertIsOff()
    }
}
