package com.vivenotes.ui.ribbon

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick

/**
 * The ribbon command tagged [tag], brought into view the way a user would: a window too narrow
 * for the whole ribbon keeps its last groups behind More commands, so that is opened when the
 * command is not on screen.
 */
internal fun ComposeUiTest.ribbonCommand(tag: String): SemanticsNodeInteraction {
    val command = onNodeWithTag(tag)
    if (!command.isDisplayed()) {
        onNodeWithTag(RibbonMoreCommandsTag).assertIsDisplayed().performClick()
        waitForIdle()
    }
    return command.assertIsDisplayed()
}
