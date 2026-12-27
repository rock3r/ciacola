package dev.sebastiano.ciacola.document

/** The deck's `motionBlur`: how long the shutter is open, as a part of a frame of 1/60 second. */
object LiveMotionBlur {
    /** The longest shutter: open for the whole frame. */
    const val MAX_SHUTTER: Double = 1.0

    private const val FRAME_MS = 1000.0 / 60.0

    /**
     * How long the shutter of [document] is open, in milliseconds. It is 0 without `motionBlur` and with a
     * value out of range. It does not depend on the screen or on the frame rate of a video, so the same
     * moment looks the same everywhere.
     */
    fun shutterMs(document: DeckDocument): Float {
        val shutter = document.motionBlur ?: return 0f
        return if (isValid(shutter)) (shutter * FRAME_MS).toFloat() else 0f
    }

    internal fun isValid(shutter: Double): Boolean = shutter > 0.0 && shutter <= MAX_SHUTTER
}

/** Checks `motionBlur` of a deck. */
internal object LiveMotionBlurValidation {
    fun validate(document: DeckDocument, issues: MutableList<DocumentIssue>) {
        val shutter = document.motionBlur ?: return
        if (LiveMotionBlur.isValid(shutter)) return
        issues += DocumentIssue(
            IssueSeverity.LintError,
            "MOTION_BLUR_INVALID",
            "<root>/motionBlur",
            "'motionBlur' must be more than 0 and at most 1 (got $shutter). The deck has no motion blur. " +
                "To turn it off, remove 'motionBlur'.",
        )
    }
}
