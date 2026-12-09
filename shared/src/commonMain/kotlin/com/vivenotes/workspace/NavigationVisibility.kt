package com.vivenotes.workspace

/**
 * The top bar's button. Putting the notebooks away leaves the page list as it is. Bringing them
 * back brings the page list too, because the button is the only way to reopen a page list that was
 * swiped or dragged shut. Both come back at their last usable widths.
 */
fun WorkspaceState.toggleNavigation(): WorkspaceState =
    if (navigationVisible) hideNotebookPane()
    else copy(navigationVisible = true, pageListVisible = true)

/** The notebook pane put away by the button, a swipe or its divider; the page list stays open. */
fun WorkspaceState.hideNotebookPane(): WorkspaceState = copy(navigationVisible = false)

/** A swipe left across the page list puts away that list alone. */
fun WorkspaceState.hidePageList(): WorkspaceState = copy(pageListVisible = false)

/** Zero closes the pane without losing the width used when it is opened again. */
fun WorkspaceState.resizeNotebookPane(width: Float, restoreWidth: Float = notebookPaneWidth): WorkspaceState = when {
    !width.isFinite() -> this
    width <= 0f -> hideNotebookPane().copy(
        notebookPaneWidth = restoreWidth.takeIf { it.isFinite() && it > 0f } ?: notebookPaneWidth,
    )
    else -> copy(notebookPaneWidth = width)
}

fun WorkspaceState.resizePagePane(width: Float, restoreWidth: Float = pagePaneWidth): WorkspaceState = when {
    !width.isFinite() -> this
    width <= 0f -> hidePageList().copy(
        pagePaneWidth = restoreWidth.takeIf { it.isFinite() && it > 0f } ?: pagePaneWidth)
    else -> copy(pagePaneWidth = width)
}
