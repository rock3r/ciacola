package dev.sebastiano.ciacola.inspector.element

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The selection marquee in progress on the stage, if any, so that Esc can cancel it (step 3 of the
 * Esc rule in the `ciacola-ux` skill). Only one pointer drags at a time, so there is at most one.
 *
 * After [cancel] the marquee is no longer drawn, and releasing the button selects nothing.
 */
object StageMarquees {
    private var active: StageMarquee? by mutableStateOf(null)

    /** Whether a marquee is being dragged and is not cancelled. */
    val isDragging: Boolean
        get() = active != null

    /** Starts a marquee, when its drag passes the touch slop. */
    fun begin(): StageMarquee = StageMarquee().also { active = it }

    /** Ends [marquee] when the button is released or its handler goes away. */
    fun end(marquee: StageMarquee) {
        if (active === marquee) active = null
    }

    /** Cancels the marquee in progress; returns `false` when there is none. */
    fun cancel(): Boolean {
        val marquee = active ?: return false
        marquee.cancelled = true
        active = null
        return true
    }
}

/** One marquee started with [StageMarquees.begin]. */
class StageMarquee internal constructor() {
    /** Set when Esc cancelled the marquee while the button was down. */
    var cancelled: Boolean = false
        internal set
}
