package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Typed text that Studio holds outside the document for a while: a field that saves when it loses
 * focus or is disposed, or a draft saved after typing pauses. Quitting, closing the window, switching
 * or opening a deck, and starting Present do none of those first. So every such field registers its
 * flush here with [RegisterPendingTextEdit], and those flows call [flushAll] before they save or move on.
 *
 * Moving to another slide or element needs no call: the fields are keyed by what they edit, so the
 * move disposes them, and they save on dispose.
 *
 * Once a leave has flushed the fields, it may still wait (for the file to save, or for the author
 * to answer an unsaved-changes prompt), and nothing flushes again. So while [isLeaving] is `true`,
 * every registered field is read-only: [RegisterPendingTextEdit] returns it for the field to use.
 * When the leave is cancelled, [isLeaving] turns `false` and the fields can be edited again.
 */
@Stable
class PendingTextEdits {
    private class Entry(val flush: () -> Unit)

    private val entries = LinkedHashSet<Entry>()

    /**
     * Whether a leave (quitting, closing the window, switching or opening a deck) is in progress.
     * The window sets it to the same check that stops the Presenter's notes from being edited. It
     * reads Compose state, so a field that reads [isLeaving] updates when the leave starts or ends.
     */
    var leavingProvider: () -> Boolean by mutableStateOf<() -> Boolean>({ false })

    /** Whether registered fields must not take typed text now (see [leavingProvider]). */
    val isLeaving: Boolean
        get() = leavingProvider()

    /** How many fields are registered now. */
    val size: Int
        get() = entries.size

    /** Registers [flush]; call the returned function to unregister it. */
    fun register(flush: () -> Unit): () -> Unit {
        val entry = Entry(flush)
        entries += entry
        return { entries -= entry }
    }

    /** Saves every registered field's pending text now, in registration order. */
    fun flushAll() {
        for (entry in entries.toList()) entry.flush()
    }
}

/** The [PendingTextEdits] of the Studio window; `null` where nothing leaves (previews, tests). */
val LocalPendingTextEdits = staticCompositionLocalOf<PendingTextEdits?> { null }

/**
 * Registers [flush] with [LocalPendingTextEdits] while this call is in the composition. Returns
 * whether a leave is in progress; the field must then be read-only (see [PendingTextEdits.isLeaving]).
 */
@Composable
fun RegisterPendingTextEdit(flush: () -> Unit): Boolean {
    val registry = LocalPendingTextEdits.current ?: return false
    val latestFlush by rememberUpdatedState(flush)
    DisposableEffect(registry) {
        val unregister = registry.register { latestFlush() }
        onDispose { unregister() }
    }
    return registry.isLeaving
}
