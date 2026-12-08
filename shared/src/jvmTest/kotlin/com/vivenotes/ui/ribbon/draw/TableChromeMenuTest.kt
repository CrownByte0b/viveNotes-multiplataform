package com.vivenotes.ui.ribbon.draw

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import com.vivenotes.model.newTable
import com.vivenotes.ui.shell.WorkspaceTestTags
import com.vivenotes.ui.theme.ViveNotesTheme
import com.vivenotes.workspace.TABLE_GUTTER
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A table's handles with nothing over them but the chrome: what each hands its menu, and that a
 * right-button drag stays the menu's even where the menu does not take the rest of the drag — a
 * popup on a layer of its own, as the Wayland host has them, which the drag never reaches.
 */
@OptIn(ExperimentalTestApi::class)
class TableChromeMenuTest {
    private val table = newTable(2, 2, 100f, 120f, inkOnly = true).copy(id = "chrome")
    private val rows = List(table.rows.size) { 40f }
    private val menus = mutableListOf<Offset>()
    private val changes = mutableListOf<String>()

    /** Page dp at twice the pixels, so a point read in the handle's pixels must be scaled to land. */
    @Test
    fun eachHandleHandsTheMenuThePagePointPressed() = runDesktopComposeUiTest(width = 1000, height = 800) {
        showChrome()
        val knob = Offset(table.x + TABLE_GUTTER + table.width - 7f, table.y + TABLE_GUTTER + rows.sum() - 7f)
        val presses = listOf(
            TableTags.Move to Offset(table.x, table.moveBarTop),
            TableTags.columnHandle(table.id, 1) to Offset(table.x + TABLE_GUTTER + table.columns[0], table.y),
            TableTags.rowHandle(table.id, 1) to Offset(table.x, table.y + TABLE_GUTTER + rows[0]),
            WorkspaceTestTags.objectCorner(table.id, 3) to knob,
        )

        for ((tag, topLeft) in presses) {
            menus.clear()
            onNodeWithTag(tag).performMouseInput { rightClick(Offset(6f, 8f)) }
            runOnIdle { assertEquals(listOf(topLeft + Offset(3f, 4f)), menus, tag) }
        }
        runOnIdle { assertEquals(emptyList(), changes, "a right-click is no hold, move or resize") }
    }

    @Test
    fun aRightButtonDragOnAHandleNeitherMovesNorResizesNorHolds() = runDesktopComposeUiTest(width = 1000, height = 800) {
        showChrome()
        val tags = listOf(TableTags.Move, TableTags.columnHandle(table.id, 0), TableTags.rowHandle(table.id, 0),
            WorkspaceTestTags.objectCorner(table.id, 3))

        for (tag in tags) {
            onNodeWithTag(tag).performMouseInput {
                moveTo(center)
                press(MouseButton.Secondary)
                moveBy(Offset(30f, 20f))
                moveBy(Offset(30f, 20f))
                release(MouseButton.Secondary)
            }
        }

        runOnIdle {
            assertEquals(tags.size, menus.size, "every handle opened the menu")
            assertEquals(emptyList(), changes)
        }
    }

    private fun ComposeUiTest.showChrome() {
        setContent {
            ViveNotesTheme {
                CompositionLocalProvider(LocalDensity provides Density(2f)) {
                    Box(Modifier.fillMaxSize()) {
                        TableChrome(table, rows, held = null, grabbable = true,
                            onHold = { changes += "hold $it" },
                            onColumnWidth = { column, _, _ -> changes += "column $column" },
                            onRowMinHeight = { row, _, _ -> changes += "row $row" },
                            onMove = { _, _, _ -> changes += "move" },
                            onScale = { _, _ -> changes += "scale" },
                            onMenu = { menus += it })
                    }
                }
            }
        }
    }
}
