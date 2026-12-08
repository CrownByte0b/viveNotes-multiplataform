package com.vivenotes.ui.shell

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TopTabPaddingTest {
    private val labels = listOf(28, 34, 68, 34, 58) // 222 px of text, 8 px of spacing between five tabs

    @Test
    fun roomyBarsKeepTheFullPadding() {
        assertEquals(16, topTabPadding(labels, available = 1000, spacing = 2, maxPadding = 16, minPadding = 6))
        assertEquals(16, topTabPadding(labels, available = 230 + 160, spacing = 2, maxPadding = 16, minPadding = 6))
    }

    @Test
    fun narrowerBarsShareWhatIsLeft() {
        // 330 - 230 = 100 px for ten sides.
        assertEquals(10, topTabPadding(labels, available = 330, spacing = 2, maxPadding = 16, minPadding = 6))
        assertEquals(6, topTabPadding(labels, available = 290, spacing = 2, maxPadding = 16, minPadding = 6))
    }

    @Test
    fun tabsThatCannotFitBecomeAMenu() {
        assertNull(topTabPadding(labels, available = 289, spacing = 2, maxPadding = 16, minPadding = 6))
        assertNull(topTabPadding(labels, available = 100, spacing = 2, maxPadding = 16, minPadding = 6))
    }
}
