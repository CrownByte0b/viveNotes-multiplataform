package com.vivenotes.model.ink

import com.vivenotes.model.Outline
import com.vivenotes.model.newId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame

class ShapeReseedTest {

    @Test
    fun aVariantSwapReseedsInsideTheSameBoundsAndKeepsTheStyle() {
        val original = Outline.Shape(
            id = "shape", kind = ShapeKind.Rectangle,
            segments = seedSegments(ShapeKind.Rectangle, 100f, 120f, 300f, 280f, nextId = ::newId),
            borderArgb = 0xFF112233.toInt(), borderWidth = 4f,
            lineType = LineType.Dashed, fillArgb = 0xFF445566.toInt(),
        ).withRecomputedBounds()

        val rounded = original.reseedAs(ShapeKind.RoundedRectangle, nextId = ::newId)

        assertNotSame(original, rounded)
        assertEquals("shape", rounded.id)
        assertEquals(ShapeKind.RoundedRectangle, rounded.kind)
        assertEquals(original.x, rounded.x, 0.01f)
        assertEquals(original.y, rounded.y, 0.01f)
        assertEquals(original.width, rounded.width, 0.01f)
        assertEquals(original.height, rounded.height, 0.01f)
        assertEquals(8, rounded.segments.size)
        assertEquals(original.borderArgb, rounded.borderArgb)
        assertEquals(original.borderWidth, rounded.borderWidth)
        assertEquals(original.lineType, rounded.lineType)
        assertEquals(original.fillArgb, rounded.fillArgb)
    }

    @Test
    fun aWaveSwapKeepsTheFrequencyAndFillsTheSameBox() {
        val sine = Outline.Shape(
            id = "wave", kind = ShapeKind.Sine,
            segments = seedSegments(ShapeKind.Sine, 100f, 200f, 420f, 280f,
                waveFrequency = 3, nextId = ::newId),
            waveFrequency = 3,
        ).withRecomputedBounds()

        val cosine = sine.reseedAs(ShapeKind.Cosine, nextId = ::newId)

        assertEquals(ShapeKind.Cosine, cosine.kind)
        assertEquals(3, cosine.waveFrequency)
        assertEquals(12, cosine.segments.size)
        assertEquals(sine.x, cosine.x, 0.01f)
        assertEquals(sine.y, cosine.y, 0.01f)
        assertEquals(sine.width, cosine.width, 0.01f)
        assertEquals(sine.height, cosine.height, 0.01f)
    }

    @Test
    fun changingTheFrequencyRebuildsThePeriodsInsideTheSameBox() {
        var next = 100
        val wave = Outline.Shape(
            id = "wave", kind = ShapeKind.Sine,
            segments = seedSegments(ShapeKind.Sine, 100f, 200f, 420f, 280f, nextId = ::newId),
        ).withRecomputedBounds()

        val twice = wave.withWaveFrequency(2) { "seg-${next++}" }

        assertEquals(2, twice.waveFrequency)
        assertEquals(8, twice.segments.size)
        assertEquals(wave.x, twice.x, 0.01f)
        assertEquals(wave.y, twice.y, 0.01f)
        assertEquals(wave.width, twice.width, 0.01f)
        assertEquals(wave.height, twice.height, 0.01f)
        assertEquals(wave.segments.map { it.id }, twice.segments.take(4).map { it.id })
    }

    @Test
    fun anOpenVariantDropsTheFillItCannotShow() {
        val rectangle = Outline.Shape(
            id = "shape", kind = ShapeKind.Rectangle,
            segments = seedSegments(ShapeKind.Rectangle, 100f, 120f, 300f, 280f, nextId = ::newId),
            fillArgb = 0xFF445566.toInt(),
        ).withRecomputedBounds()

        val arrow = rectangle.reseedAs(ShapeKind.Arrow, nextId = ::newId)

        assertEquals(ShapeKind.Arrow, arrow.kind)
        assertEquals(null, arrow.fillArgb)
    }
}
