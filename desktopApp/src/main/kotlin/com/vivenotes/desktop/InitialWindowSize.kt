package com.vivenotes.desktop

import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.awt.Insets
import java.awt.Rectangle
import java.awt.Toolkit
import kotlin.math.roundToInt

internal data class MonitorArea(val bounds: Rectangle, val workArea: Rectangle)

/** The primary monitor in AWT's display-scaled coordinates. */
internal fun primaryMonitorArea(): MonitorArea {
    val configuration = GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
    val bounds = configuration.bounds
    val insets = Toolkit.getDefaultToolkit().getScreenInsets(configuration)
    return MonitorArea(bounds, usableWorkArea(bounds, insets))
}

internal fun usableWorkArea(bounds: Rectangle, insets: Insets): Rectangle = Rectangle(
    bounds.x + insets.left,
    bounds.y + insets.top,
    (bounds.width - insets.left - insets.right).coerceAtLeast(1),
    (bounds.height - insets.top - insets.bottom).coerceAtLeast(1),
)

/** Three quarters of the screen, clamped to its usable area so panels and taskbars stay visible. */
internal fun initialWindowSize(monitor: MonitorArea): Dimension = Dimension(
    preferredLength(monitor.bounds.width, monitor.workArea.width, minimum = 720),
    preferredLength(monitor.bounds.height, monitor.workArea.height, minimum = 540),
)

private fun preferredLength(screen: Int, available: Int, minimum: Int): Int =
    (screen * 0.75f).roundToInt().coerceIn(minimum.coerceAtMost(available), available)

/**
 * The smallest the window may be made. Small enough for a tiling window manager's half or third of a
 * laptop screen, and for GNOME's and KDE's half and quarter tiling, which refuse a window whose minimum
 * is larger than the tile; the workspace adapts below its comfortable size (`navigationDocked`,
 * `planRibbon`). Never larger than the work area.
 */
internal fun minimumWindowSize(monitor: MonitorArea): Dimension = Dimension(
    MINIMUM_WINDOW_WIDTH.coerceAtMost(monitor.workArea.width),
    MINIMUM_WINDOW_HEIGHT.coerceAtMost(monitor.workArea.height),
)

internal const val MINIMUM_WINDOW_WIDTH = 480
internal const val MINIMUM_WINDOW_HEIGHT = 360
