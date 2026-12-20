package com.vivenotes.workspace

import com.vivenotes.model.ink.PAGE_BASIC
import com.vivenotes.model.ink.ShapeKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShapeRecognitionGroupTest {

    @Test
    fun familiesPartitionEveryBasicShapeKind() {
        assertEquals(7, ShapeRecognitionGroup.entries.size)
        assertEquals(ShapeKind.onPage(PAGE_BASIC).toSet(),
            ShapeRecognitionGroup.entries.flatMap { it.kinds }.toSet())
        ShapeKind.onPage(PAGE_BASIC).forEach { kind ->
            assertEquals(kind, ShapeRecognitionGroup.groupOf(kind)?.kinds?.first { it == kind })
        }
        assertNull(ShapeRecognitionGroup.groupOf(ShapeKind.Cube), "solids are never recognized")
    }

    @Test
    fun lineFamilyShapesAreIndependent() {
        listOf(ShapeKind.Line, ShapeKind.Arrow, ShapeKind.Curve).forEach { kind ->
            val group = ShapeRecognitionGroup.groupOf(kind)
            assertEquals(setOf(kind), group?.kinds)
            assertEquals(setOf(kind), group?.templates)
        }
        val waves = ShapeRecognitionGroup.Waves
        assertEquals(setOf(ShapeKind.Sine, ShapeKind.Cosine), waves.kinds)
        assertEquals(setOf(ShapeKind.Sine, ShapeKind.Cosine), waves.templates)
    }

    @Test
    fun recognitionComparesOnlyMotherShapes() {
        assertEquals(setOf(ShapeKind.Rectangle), ShapeRecognitionGroup.Quadrilaterals.templates)
        assertEquals(setOf(ShapeKind.Ellipse), ShapeRecognitionGroup.Conics.templates)
        assertEquals(setOf(ShapeKind.Triangle, ShapeKind.Pentagon, ShapeKind.Hexagon),
            ShapeRecognitionGroup.Polygons.templates)
        assertFalse(ShapeKind.onPage(PAGE_BASIC).size ==
            ShapeRecognitionGroup.entries.sumOf { it.templates.size }, "templates must be fewer than all variants")
    }

    @Test
    fun wavesAreOneStyleFamilyWithTwoEditableVariants() {
        assertEquals(setOf(ShapeKind.Sine, ShapeKind.Cosine), shapeVariants(ShapeKind.Sine))
        assertEquals(setOf(ShapeKind.Sine, ShapeKind.Cosine), shapeVariants(ShapeKind.Cosine))
        // Both variants are independent recognition templates: either toggle keeps its own match.
        assertEquals(setOf(ShapeKind.Sine, ShapeKind.Cosine),
            ShapeRecognitionGroup.templatesForEnabledKinds(setOf(ShapeKind.Sine, ShapeKind.Cosine)))
    }

    @Test
    fun anyEnabledVariantEnablesItsRecognitionTemplate() {
        assertEquals(setOf(ShapeKind.Rectangle),
            ShapeRecognitionGroup.templatesForEnabledKinds(setOf(ShapeKind.RoundedRectangle)))
        assertEquals(setOf(ShapeKind.Triangle),
            ShapeRecognitionGroup.templatesForEnabledKinds(setOf(ShapeKind.RightTriangle)))
        assertEquals(setOf(ShapeKind.Arrow),
            ShapeRecognitionGroup.templatesForEnabledKinds(setOf(ShapeKind.Arrow)))
    }

    @Test
    fun aFamilyToggleEnablesAndDisablesOnlyItsVariants() {
        val default = ShapeRecognitionSettings.Default
        val group = ShapeRecognitionGroup.Line
        val without = group.setEnabled(default, false)

        assertTrue(without.enabledKinds.none { it in group.kinds })
        assertEquals(default.enabledKinds - group.kinds, without.enabledKinds)
        assertTrue(ShapeRecognitionGroup.Quadrilaterals.kinds.all { it in without.enabledKinds })
        group.kinds.forEach { kind ->
            assertFalse(without.allows(kind))
            assertTrue(default.allows(kind))
        }

        val restored = group.setEnabled(without, true)
        assertEquals(default.enabledKinds, restored.enabledKinds)
        assertTrue(group.kinds.all { restored.allows(it) })
    }

    @Test
    fun aPartlyEnabledFamilyIsNotOnUntilEveryVariantIsOn() {
        val partly = ShapeRecognitionSettings(enabledKinds = setOf(ShapeKind.Rectangle))
        val quads = ShapeRecognitionGroup.Quadrilaterals

        assertFalse(quads.enabledIn(partly))
        assertTrue(quads.partlyEnabledIn(partly))
        assertFalse(ShapeRecognitionGroup.Conics.partlyEnabledIn(partly))

        val all = quads.setEnabled(partly, true)
        assertTrue(quads.enabledIn(all))
        assertFalse(quads.partlyEnabledIn(all))
        assertTrue(quads.kinds.all { all.allows(it) })

        val none = quads.setEnabled(partly, false)
        assertTrue(none.enabledKinds.none { it in quads.kinds })
        assertFalse(quads.partlyEnabledIn(none))
    }

    @Test
    fun aDisabledMainSwitchKeepsTheFamilyChoicesButAllowsNothing() {
        val settings = ShapeRecognitionSettings(automatic = false)
        val conics = ShapeRecognitionGroup.Conics.setEnabled(settings, true)

        assertTrue(ShapeRecognitionGroup.Conics.enabledIn(conics))
        assertFalse(conics.allows(ShapeKind.Ellipse))
    }
}
