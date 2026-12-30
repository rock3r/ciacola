package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.bnorm.storyboard.easel.DesktopExportActions
import dev.sebastiano.ciacola.inspector.sync.ExportStoppingLeave
import dev.sebastiano.ciacola.inspector.sync.RunningExportDialog

/**
 * Asks before Close Deck or Quit stops a running export. The export belongs to the Studio window, so it cannot go on
 * without it. Opening another deck keeps the window, and the export already has its own copy of the slides, so that
 * does not ask.
 *
 * Only the UI thread uses it. [RunningExportDialogHost] must be composed while Studio shows a deck.
 */
@Stable
internal class RunningExportGuard(private val exports: () -> DesktopExportActions?) {
    private class Question(val leave: ExportStoppingLeave, val onLeave: () -> Unit)

    private var question: Question? by mutableStateOf(null)

    /** The author chose to stop the export, and it still removes its unfinished file. */
    private var isStopping = false

    /** Whether an export runs, also while it asks for its file. */
    val isExporting: Boolean
        get() = exports()?.isExporting?.invoke() == true

    /** What the open question is about, or `null` when there is none. It goes away when the export ends. */
    val asksAbout: ExportStoppingLeave?
        get() = question?.leave?.takeIf { isExporting }

    /**
     * Calls [onLeave], at once or when the author chooses to stop the export. Call it before anything is saved or
     * closed. A second leave takes the place of the one that the open question is about.
     */
    fun askBefore(leave: ExportStoppingLeave, onLeave: () -> Unit) {
        if (isExporting && !isStopping) {
            question = Question(leave, onLeave)
        } else {
            question = null
            onLeave()
        }
    }

    fun stopAndLeave() {
        val answered = question ?: return
        question = null
        // It ended just before the click. The author stays, to see how it ended.
        if (!isExporting) return
        isStopping = true
        exports()?.cancelExport?.invoke()
        answered.onLeave()
    }

    /** Closes the question. The deck stays open, and the export goes on. */
    fun keepExporting() {
        question = null
    }

    /** The export ended. The author stays in the deck, where Studio says how it ended. */
    fun exportEnded() {
        isStopping = false
        question = null
    }
}

/** The dialog of [guard], while it asks. */
@Composable
internal fun RunningExportDialogHost(guard: RunningExportGuard) {
    val isExporting = guard.isExporting
    LaunchedEffect(guard, isExporting) { if (!isExporting) guard.exportEnded() }
    val leave = guard.asksAbout ?: return
    RunningExportDialog(leave, onStopAndLeave = guard::stopAndLeave, onKeepExporting = guard::keepExporting)
}
