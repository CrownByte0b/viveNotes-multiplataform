package com.vivenotes.desktop.performance

import com.vivenotes.workspace.PageContent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The page-load probe's own rules; the probe itself only runs from `benchmarks/page-load/run.py`. */
class PageLoadProbeTest {
    private val ms = 1_000_000L

    private fun frame(start: Long, end: Long) = longArrayOf(start * ms, end * ms)

    @Test
    fun settledIsTheEndOfTheBurstAfterTheInkArrived() {
        val frames = listOf(frame(90, 95), frame(100, 110), frame(150, 160), frame(400, 405), frame(1_200, 1_210))
        // 160 → 400 is under the 500 ms quiet period, 405 → 1200 is not.
        assertEquals(405 * ms, settledAfter(frames, from = 100 * ms, limit = 10_000 * ms, quietNanos = 500 * ms))
        // A frame before the ink arrived does not count, nor does one ending after the limit.
        assertEquals(160 * ms, settledAfter(frames, from = 100 * ms, limit = 300 * ms, quietNanos = 500 * ms))
        assertEquals(100 * ms, settledAfter(emptyList(), from = 100 * ms, limit = 300 * ms, quietNanos = 500 * ms))
    }

    @Test
    fun aPageIsShownOnlyOnceItsBodyWasReadAndItsInkAccepted() {
        fun mark(content: PageContent?, inkReady: Boolean) = StateMark(0, "s", "p", 1, content, inkReady, 0, 0)
        // Leaving a page unloads it but leaves inkReady set: that page is not shown again yet.
        assertFalse(mark(PageContent.Unloaded, inkReady = true).shown)
        assertFalse(mark(PageContent.Loaded, inkReady = false).shown)
        assertTrue(mark(PageContent.Loaded, inkReady = true).shown)
        assertTrue(mark(PageContent.Unreadable, inkReady = false).shown)
        assertFalse(mark(null, inkReady = true).shown)
    }

    @Test
    fun thePlanNamesItsStepsAndRefusesUnknownKinds() {
        val plan = BenchPlan.parse("""{"cycles": 2, "quietMillis": 300, "steps": [
            {"kind": "page", "id": "a", "label": "ink-10"}, {"kind": "section", "id": "b"}]}""")
        assertEquals(listOf(BenchStep("page", "a", "ink-10"), BenchStep("section", "b", "")), plan.steps)
        assertEquals(2, plan.cycles)
        assertEquals(300, plan.quietMillis)
        assertEquals(60_000, plan.settleTimeoutMillis)
        assertFailsWith<IllegalArgumentException> { BenchPlan.parse("""{"steps": [{"kind": "notebook", "id": "c"}]}""") }
    }
}
