package dev.bnorm.storyboard.easel

/**
 * How [Animatic.advance] steps backward. Forward steps always animate.
 *
 * Scrubbing ([Animatic.seekToSegment]) and [Animatic.jumpTo] are not affected.
 */
enum class BackwardNavigation {
    /**
     * A backward step rests directly on the previous beat, with no reverse animation, the way
     * Keynote steps back. A backward press while a forward segment plays lands on the beat that
     * segment started from. This is the default for presenting and editing.
     */
    Instant,

    /**
     * A backward step plays every segment between the two beats in reverse. The video export uses
     * this to render reverse playback on purpose.
     */
    Animated,
}
