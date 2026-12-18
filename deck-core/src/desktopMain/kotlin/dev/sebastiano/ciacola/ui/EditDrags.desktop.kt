package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The pointer drag in progress that writes through an edit gesture: a slider, a curve handle, a
 * phase bar or a colour picker. Esc and Undo roll the gesture back while the mouse button is still
 * down (step 3 of the Esc rule in the `ciacola-ux` skill). Without this, every later move of the
 * same drag would write again with no gesture open, and each move would become an undo step of
 * its own. Only one pointer drags at a time, so there is at most one drag.
 *
 * A drag calls [begin] when it opens its gesture, writes nothing once [EditDrag.cancelled] is set,
 * and calls [end] when the button is released. A cancelled drag does not commit or cancel its
 * gesture again: the gesture is already gone.
 *
 * The controllers call [cancel] each time they roll back an open gesture, whatever asked for it.
 * [cancel] also stops a numeric field's label scrub ([NumberFieldScrubs]).
 */
object EditDrags {
    private var active: EditDrag? = null

    /** Starts a drag. A drag still marked active (its release was lost) is cancelled first. */
    fun begin(): EditDrag {
        active?.cancelled = true
        return EditDrag().also { active = it }
    }

    /** Ends [drag] when the button is released or the drag's handler goes away. */
    fun end(drag: EditDrag) {
        if (active === drag) active = null
    }

    /**
     * Stops the drag in progress and any numeric label scrub: they change nothing more until the
     * button is released. Returns `false` when there was nothing to stop.
     */
    fun cancel(): Boolean {
        val scrubCancelled = NumberFieldScrubs.cancel()
        val drag = active ?: return scrubCancelled
        active = null
        if (drag.cancelled) return scrubCancelled
        drag.cancelled = true
        return true
    }
}

/** One drag started with [EditDrags.begin]. */
class EditDrag internal constructor() {
    /** Set when Esc or Undo rolled the drag's gesture back. It is snapshot state, so a control can redraw. */
    var cancelled: Boolean by mutableStateOf(false)
        internal set
}
