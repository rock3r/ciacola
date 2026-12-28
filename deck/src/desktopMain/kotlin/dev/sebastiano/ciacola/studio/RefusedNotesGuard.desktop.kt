package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.sebastiano.ciacola.inspector.sync.RefusedNotesDialog
import dev.sebastiano.ciacola.presenter.PresenterController
import dev.sebastiano.ciacola.ui.DesktopClipboard

/**
 * Asks before Studio leaves a deck that refuses typed speaker notes, for example because it became
 * read-only. The deck has no unsaved edit then, so its own close guard lets it close, and the notes would
 * be lost. The author can copy them and leave, leave without them, or stay.
 *
 * The notes stay where they are until the deck is really left. So they are still there when the author
 * stays, or cancels the leave at the unsaved-changes dialog that can follow.
 */
@Stable
internal class RefusedNotesGuard(
    private val workspace: StudioWorkspaceController,
    private val copyText: (String) -> Boolean = DesktopClipboard::copyText,
    private val presenter: () -> PresenterController?,
) {
    private var heldLeave: (() -> Unit)? by mutableStateOf(null)

    /** The notes that the author chose to leave behind, so that one leave asks once. */
    private var leftBehind: String? = null

    /** Whether the dialog is open. */
    val isAsking: Boolean
        get() = heldLeave != null

    /** Whether the last try to copy the notes failed. */
    var copyFailed: Boolean by mutableStateOf(false)
        private set

    /** Saves everything typed, as [prepareToLeaveDeck] does. */
    fun saveTypedText() = prepareToLeaveDeck(workspace, workspace.elementController, presenter())

    /** The typed notes that the deck refused, or `null`. Call [saveTypedText] first. */
    fun refusedNotes(): String? =
        (workspace.pendingTextEdits.textRefusedBy(workspace.store) + listOfNotNull(presenter()?.refusedNotes))
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString("\n\n")
            .ifEmpty { null }

    /** Starts a leave: saves everything typed, then calls [onLeave], at once or when the author chooses to leave. */
    fun leaveDeck(onLeave: () -> Unit) {
        leftBehind = null
        if (!asksBeforeLeaving(onLeave)) onLeave()
    }

    /**
     * Saves everything typed. Returns `true` when it asks first about notes that the author did not choose to
     * leave behind in this leave. It then calls [onLeave] if the author leaves.
     */
    fun asksBeforeLeaving(onLeave: () -> Unit): Boolean {
        saveTypedText()
        val notes = refusedNotes()
        if (notes == null || notes == leftBehind) return false
        copyFailed = false
        heldLeave = onLeave
        return true
    }

    /** Copies the notes and leaves. Stays, with [copyFailed], when they cannot be copied. */
    fun copyAndLeave() {
        if (!isAsking) return
        val notes = refusedNotes()
        copyFailed = notes != null && !copyText(notes)
        if (!copyFailed) leaveWithoutNotes()
    }

    fun leaveWithoutNotes() {
        val leave = heldLeave ?: return
        leftBehind = refusedNotes()
        heldLeave = null
        leave()
    }

    fun stay() {
        heldLeave = null
    }
}

/** The dialog of [guard], while it asks. */
@Composable
internal fun RefusedNotesDialogHost(guard: RefusedNotesGuard) {
    if (!guard.isAsking) return
    RefusedNotesDialog(
        copyFailed = guard.copyFailed,
        onCopyAndLeave = guard::copyAndLeave,
        onLeave = guard::leaveWithoutNotes,
        onStay = guard::stay,
    )
}
