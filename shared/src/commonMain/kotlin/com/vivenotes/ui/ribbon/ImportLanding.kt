package com.vivenotes.ui.ribbon

import com.vivenotes.model.Outline
import com.vivenotes.ui.canvas.contentEdge
import com.vivenotes.ui.shell.CanvasPlacement
import com.vivenotes.workspace.PageSummary
import com.vivenotes.workspace.documentHeight
import com.vivenotes.workspace.isUnwritten
import com.vivenotes.workspace.titleFloor

/**
 * The height what File ▸ Import brings onto [page] starts at: a margin under the page's last
 * content, or on a page with nothing on it, where the user is looking. Android's `importTop`, shared
 * by a document's pages and the text read from an image.
 *
 * [contentBottom] is the canvas's own figure, which knows how its text wrapped. A page no canvas
 * answered for gets the document's estimate; better a rough place below the content than on top.
 * A text box nobody wrote in is a place for a caret, not content: Android never saves one.
 */
internal fun importTop(page: PageSummary?, placement: CanvasPlacement, contentBottom: Float?): Float {
    val written = page?.document?.outlines.orEmpty().filterNot { it is Outline.Text && it.isUnwritten() }
    val ink = page?.ink?.takeIf { it.strokes.isNotEmpty() }
    if (page != null && written.isEmpty() && ink == null) {
        return maxOf(placement.visibleOrigin().y + IMPORT_MARGIN, page.document.style.titleFloor)
    }
    val bottom = contentBottom ?: maxOf(
        written.maxOfOrNull { it.y + it.documentHeight() } ?: 0f,
        ink?.contentEdge()?.y ?: 0f,
    )
    return bottom + IMPORT_MARGIN
}

/** The left edge an import starts at: a margin in from where the user is looking. */
internal fun importLeft(placement: CanvasPlacement): Float = placement.visibleOrigin().x + IMPORT_MARGIN

/** The gap an import keeps from the content above it and from the view's edge. */
internal const val IMPORT_MARGIN = 24f
