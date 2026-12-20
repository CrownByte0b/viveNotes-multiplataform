package com.vivenotes.model.ink

import com.vivenotes.localization.Strings
import kotlinx.serialization.Serializable

/** Border styles stored as part of the document format. */
@Serializable
enum class LineType(private val labelText: () -> String) {
    Solid({ Strings.solid }),
    Dashed({ Strings.dashed }),
    Dotted({ Strings.dotted });

    val label: String get() = labelText()
}

const val PAGE_BASIC = 0
const val PAGE_SOLID = 1

/** The stable shape names serialized by Android and desktop. */
@Serializable
enum class ShapeKind(private val labelText: () -> String, val page: Int) {
    Line({ Strings.line }, PAGE_BASIC),
    Arrow({ Strings.arrow }, PAGE_BASIC),
    Curve({ Strings.shape_curve }, PAGE_BASIC),
    Sine({ Strings.shape_sine }, PAGE_BASIC),
    Cosine({ Strings.shape_cosine }, PAGE_BASIC),
    Rectangle({ Strings.rectangle }, PAGE_BASIC),
    RoundedRectangle({ Strings.rounded_rectangle }, PAGE_BASIC),
    Ellipse({ Strings.ellipse }, PAGE_BASIC),
    Triangle({ Strings.triangle }, PAGE_BASIC),
    RightTriangle({ Strings.right_triangle }, PAGE_BASIC),
    Diamond({ Strings.diamond }, PAGE_BASIC),
    Pentagon({ Strings.pentagon }, PAGE_BASIC),
    Hexagon({ Strings.hexagon }, PAGE_BASIC),
    Cube({ Strings.cube }, PAGE_SOLID),
    Pyramid({ Strings.pyramid }, PAGE_SOLID),
    Wedge({ Strings.wedge }, PAGE_SOLID),
    Sphere({ Strings.sphere }, PAGE_SOLID),
    Cone({ Strings.cone }, PAGE_SOLID),
    Cylinder({ Strings.cylinder }, PAGE_SOLID),
    HollowCylinder({ Strings.shape_hollow_cylinder }, PAGE_SOLID),
    Hemisphere({ Strings.shape_hemisphere }, PAGE_SOLID),
    Frustum({ Strings.shape_frustum }, PAGE_SOLID),
    ;

    val isSolid: Boolean get() = page == PAGE_SOLID
    val hasWallThickness: Boolean get() = this == HollowCylinder
    val hasArms: Boolean get() = false
    /** A wave has a handle at each end of its run, like a line, but only the length is dragged. */
    val isWave: Boolean get() = this == Sine || this == Cosine
    val hasEnds: Boolean get() = this == Line || this == Arrow || isWave
    /** Open path shapes that are edited as curve vertices (not closed polygon templates). */
    val isCurvePath: Boolean get() = this == Curve || isWave

    companion object {
        const val PAGE_COUNT = 2
        val DEFAULT = Rectangle

        fun onPage(page: Int): List<ShapeKind> = entries.filter { it.page == page }
    }

    val label: String get() = labelText()
}
