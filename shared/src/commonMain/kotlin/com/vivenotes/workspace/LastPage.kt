package com.vivenotes.workspace

/**
 * The page the workspace opens on at launch: the last one the previous run settled on — kept open
 * for [WorkspaceSession.LAST_PAGE_DELAY_MILLIS] or edited — rather than one it only passed through.
 * A device preference, like the View settings: it never syncs.
 */
data class LastPage(val sectionId: String, val pageId: String)
