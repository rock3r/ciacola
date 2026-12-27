package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.stepAfterChange

/**
 * The Build Step that the inspector edits. A step has only a number, which changes when another program adds or
 * removes a step before it. The controller moves [beat] along then, so a field that keeps this object
 * saves what was typed in it on the step where it was typed. Moving to another step makes a new object.
 */
class EditedStep internal constructor(beat: Int) {
    // Not snapshot state: a reload moves it off the UI thread, and a conflict there would refuse the reload.
    @Volatile
    var beat: Int = beat
        private set

    /** Whether a reload removed the step, or left no way to tell which one it is. */
    @Volatile
    var isGone: Boolean = false
        private set

    /** Another program changed the slide of this step from [before] to [after]. */
    internal fun follow(before: SlideSpec, after: SlideSpec) {
        val now = stepAfterChange(before, beat, after)
        if (now == null) isGone = true else beat = now
    }
}
