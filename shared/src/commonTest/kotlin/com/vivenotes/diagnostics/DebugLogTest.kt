package com.vivenotes.diagnostics

import kotlin.test.Test
import kotlin.test.assertEquals

class DebugLogTest {
    @Test
    fun disabledLogDoesNotBuildOrWriteMessages() {
        val lines = mutableListOf<String>()
        var built = false
        val log = DebugLog(output = lines::add)

        log.event("session") { built = true; "opened" }
        log.failure("storage", "read", IllegalStateException("disk unavailable"))

        assertEquals(false, built)
        assertEquals(emptyList(), lines)
    }

    @Test
    fun enabledLogWritesConciseEventsAndFailures() {
        val lines = mutableListOf<String>()
        val log = DebugLog(enabled = true, output = lines::add)

        log.event("session") { "opening workspace" }
        log.failure("storage", "page read", IllegalStateException("disk\nunavailable"))

        assertEquals(listOf(
            "ViveNotes DEBUG [session] opening workspace",
            "ViveNotes DEBUG [storage] page read failed: IllegalStateException: disk unavailable",
        ), lines)
    }

    @Test
    fun failureNamesTheInnermostDistinctCause() {
        val lines = mutableListOf<String>()
        val log = DebugLog(enabled = true, output = lines::add)
        val root = IllegalArgumentException("unexpected NULL")
        val wrapped = IllegalStateException("file is damaged", RuntimeException("row 3", root))

        log.failure("transfer", "import", wrapped)
        // Coroutines recover an exception as a copy of itself whose cause is the original.
        log.failure("transfer", "import", IllegalStateException("refused", IllegalStateException("refused")))

        assertEquals(listOf(
            "ViveNotes DEBUG [transfer] import failed: IllegalStateException: file is damaged " +
                "(cause IllegalArgumentException: unexpected NULL)",
            "ViveNotes DEBUG [transfer] import failed: IllegalStateException: refused",
        ), lines)
    }
}
