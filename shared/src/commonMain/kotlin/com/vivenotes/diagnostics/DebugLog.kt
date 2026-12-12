package com.vivenotes.diagnostics

/** Small, opt-in process log. Messages must describe operations, never document contents. */
class DebugLog(
    /** Whether lines are written at all, so a caller can skip building one. */
    val enabled: Boolean = false,
    private val output: (String) -> Unit = ::println,
) {
    fun event(area: String, message: () -> String) {
        if (enabled) output("ViveNotes DEBUG [$area] ${message()}")
    }

    /**
     * One line naming [error] and, when it wraps a different one, the innermost cause: a refusal
     * such as "this file is damaged" is otherwise all the log says about a SQLite or I/O fault.
     */
    fun failure(area: String, operation: String, error: Throwable) {
        event(area) {
            val shown = error.summary()
            val root = generateSequence(error.cause) { it.cause }.take(MAX_CAUSE_DEPTH).lastOrNull()
                ?.summary()?.takeIf { it != shown }
            "$operation failed: $shown" + root?.let { " (cause $it)" }.orEmpty()
        }
    }

    private fun Throwable.summary(): String =
        "${this::class.simpleName}: ${message.orEmpty().replace('\n', ' ').replace('\r', ' ').take(160)}"

    private companion object {
        /** Bounds a cause chain that loops back on itself. */
        const val MAX_CAUSE_DEPTH = 16
    }
}
