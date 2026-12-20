package com.vivenotes.model.ink

import com.vivenotes.model.Outline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Arm handles belonged to the L shape, which is gone.
 *
 * The geometry helpers remain as compatibility for documents that stored arm segments, but no
 * shape kind offers arm handles any more: a line's loose ends are [ShapeEnd]s, a curve's points are
 * vertices, and every closed shape is resized by its corners. These tests keep that contract
 * visible so an arm handle cannot quietly come back on the wrong shape.
 */
class ShapeArmTest {

    @Test
    fun `no shape kind offers arm handles`() {
        ShapeKind.onPage(PAGE_BASIC).forEach { kind ->
            var next = 0
            val shape = Outline.Shape(
                id = kind.name,
                kind = kind,
                segments = seedSegments(kind, 20f, 30f, 120f, 130f) { "seg-${next++}" },
            ).withRecomputedBounds()

            assertTrue("$kind still offers arms", shape.arms().isEmpty())
        }
    }

    @Test
    fun `a line has two ends but they are not arms`() {
        // The gate is the kind, not the geometry. A line's ends are handles, and `ShapeEndTest`
        // covers those — but they are not *arms*: an arm runs on one axis, and the whole point of a
        // line's end handle is leaving that axis.
        var next = 0
        val line = Outline.Shape(
            id = "line",
            kind = ShapeKind.Line,
            segments = seedSegments(ShapeKind.Line, 0f, 0f, 80f, 40f) { "seg-${next++}" },
        ).withRecomputedBounds()

        assertTrue(line.arms().isEmpty())
        assertEquals("the geometry does have two ends", 2, line.segments.arms().size)
    }

    @Test
    fun `an arm from another shape is left alone rather than grafted on`() {
        // The state looks an arm up again before applying it; the model is defensive too. A stale
        // drag naming a segment this shape has never had must change nothing.
        var next = 0
        val rectangle = Outline.Shape(
            id = "rect",
            kind = ShapeKind.Rectangle,
            segments = seedSegments(ShapeKind.Rectangle, 0f, 0f, 80f, 40f) { "seg-${next++}" },
        ).withRecomputedBounds()
        val stranger = ShapeArm("not-mine", atEnd = true, x = 0f, y = 0f,
            axis = ShapeAxis.Horizontal, outward = 1f)

        assertEquals(rectangle, rectangle.withArm(stranger, along = 999f))
        assertTrue(rectangle.arms().isEmpty())
    }
}
