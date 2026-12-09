package dev.sebastiano.ciacola.studio.warmup

import dev.sebastiano.ciacola.studio.StudioMode

/**
 * Decides when Studio holds the background presentation warm-up for the user's work. Pause,
 * Present, a hidden Studio window and the re-plan after an edit always hold it. This policy adds no
 * other hold, or one more.
 *
 * Mouse moves, clicks, the wheel and key presses never hold the warm-up by themselves.
 */
enum class WarmUpHoldPolicy {
    /** The warm-up never holds for the user's work. */
    None,

    /**
     * The warm-up holds while an element is selected in Edit mode. It goes on when the selection is
     * cleared or Studio leaves Edit mode.
     */
    EditSelection,

    /**
     * The warm-up holds while an undoable gesture is open: from the start of a stage drag, a scrub on
     * a field label or a curve-handle drag, until the gesture is committed or cancelled.
     */
    ActiveGesture,
    ;

    /**
     * `true` when the warm-up must hold. [mode] is the Studio mode, [hasSelection] tells whether an
     * element is selected, and [gestureActive] tells whether an undoable gesture is open. The policy
     * reads only the signals it needs, so a snapshot observer of this call watches nothing more.
     */
    fun holds(mode: StudioMode, hasSelection: () -> Boolean, gestureActive: () -> Boolean): Boolean =
        when (this) {
            None -> false
            EditSelection -> mode == StudioMode.Edit && hasSelection()
            ActiveGesture -> gestureActive()
        }
}

/**
 * The hold that Studio uses. Set it to [WarmUpHoldPolicy.EditSelection] or
 * [WarmUpHoldPolicy.ActiveGesture] to hold the warm-up while the user works.
 */
val STUDIO_WARM_UP_HOLD_POLICY: WarmUpHoldPolicy = WarmUpHoldPolicy.None
