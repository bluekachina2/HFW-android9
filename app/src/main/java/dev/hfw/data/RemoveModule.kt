package dev.hfw.data

/** What the hook reported after "Remove module". */
data class RemoveReport(
    /** The overlay work and launcher signals queued by the removal had finished when the hook answered. */
    val settled: Boolean,
    val overlaysRemoved: Int,
    /** Overlays that were found but could not be unregistered. */
    val overlaysLeft: Int,
    /** False when this Android version would not list the module's overlays, so leftovers cannot be ruled out. */
    val overlaysListed: Boolean,
    val filesDeleted: Int,
    val filesLeft: Int,
) {
    val clean: Boolean get() = settled && overlaysLeft == 0 && filesLeft == 0
}

enum class RemoveFailure {
    /** The hook did not answer (not loaded, or an older hook that does not know the command: reboot after updating the app). */
    UNREACHABLE,

    /** The hook answered but could not clear its state; nothing was changed. */
    REFUSED,
}

sealed interface RemoveState {
    data object Idle : RemoveState
    data object Running : RemoveState

    /** [localCleared] is false when the app's own copy could not be cleared (it does not matter once the app is uninstalled). */
    data class Done(val report: RemoveReport, val localCleared: Boolean) : RemoveState
    data class Failed(val reason: RemoveFailure) : RemoveState
}
