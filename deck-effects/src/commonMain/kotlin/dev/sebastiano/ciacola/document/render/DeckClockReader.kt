package dev.sebastiano.ciacola.document.render

import androidx.compose.animation.core.Transition
import dev.bnorm.storyboard.easel.SegmentValueChangeMemo
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.RootSegment
import dev.sebastiano.ciacola.document.rootSegment

/**
 * Reads the live [DeckClock] of one animated document mount.
 *
 * Every animated node reads the clock in every frame, so one frame calls [read] many times with
 * the same inputs. The reader still reads the root transition on every call, with the same snapshot
 * reads as before, so each caller observes the same state and sees a change at once. Two things are
 * cached:
 *
 * - whether each animation changes its value in the segment ([SegmentValueChangeMemo]), so the walk
 *   over the transition tree does not allocate;
 * - the last [DeckClock], reused while the [RootSegment] and the render cache are equal to the last
 *   ones. [deckClockFor] depends only on those two inputs, so the reused clock equals a new one.
 *
 * A deck edit makes a new [DocumentRenderCache], which is a different key, so the clock is computed
 * again for the edited document.
 */
internal class DeckClockReader(
    private val rootTransition: Transition<*>?,
    var cache: DocumentRenderCache,
) {
    private val memo = SegmentValueChangeMemo()
    private var lastRoot: RootSegment? = null
    private var lastCache: DocumentRenderCache? = null
    private var lastClock: DeckClock? = null

    /** A stable function reference that composables and caches can hold. */
    val read: () -> DeckClock? = { readClock() }

    private fun readClock(): DeckClock? {
        val root = rootTransition?.rootSegment(memo) ?: return null
        val currentCache = cache
        val previous = lastRoot
        if (previous != null && currentCache === lastCache && root == previous) return lastClock
        if (previous != null && (previous.from != root.from || previous.to != root.to)) {
            // A new segment brings new animations: forget the ones of the last segment.
            memo.clear()
        }
        val clock = currentCache.deckClockFor(root)
        lastRoot = root
        lastCache = currentCache
        lastClock = clock
        return clock
    }
}
