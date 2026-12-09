package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.snapshotFlow
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext

/**
 * Keeps [DocumentTimelineController.snapshot] in step with the document, the theme, reduced motion
 * and the specimens.
 *
 * There are two ways to re-plan:
 * - [refreshNow] plans on the calling thread. Edits use it, so the timeline shows an edit at once.
 * - [keepInSync] follows the store and plans every document change on a background dispatcher.
 *   A burst of changes (a script that rewrites the deck file many times) gives at most one plan in
 *   flight and one for the latest document: the changes in between are skipped. The UI thread
 *   only swaps in the finished snapshot.
 *
 * The two ways use separate planner caches, [DocumentTimelineController.plannerCache] and
 * [backgroundPlanner], so an edit never waits for a slow background plan to finish. Each cache
 * stays incremental on its own: slides compare by value, so a cache re-plans only the slides that
 * changed since the document it planned last. A planner cache is not thread-safe, so each plan
 * holds that cache's lock. The other fields are only read and written on the UI thread.
 */
internal class TimelineSnapshotSync(private val controller: DocumentTimelineController) {

    private class Inputs(
        val document: DeckDocument,
        val themeName: String?,
        val reducedMotion: Boolean,
        val specimens: DeckSpecimenRegistry,
    ) {
        // By reference: a deep comparison of two large documents is itself slow.
        fun sameAs(other: Inputs?): Boolean = other != null &&
            document === other.document &&
            themeName == other.themeName &&
            reducedMotion == other.reducedMotion &&
            specimens === other.specimens
    }

    /** A store change, compared by revision and document reference only. */
    private class StoreChange(val revision: Long, val document: DeckDocument) {
        override fun equals(other: Any?): Boolean =
            other is StoreChange && revision == other.revision && document === other.document

        override fun hashCode(): Int = 31 * revision.hashCode() + System.identityHashCode(document)
    }

    private val backgroundPlanner = DocumentTimelinePlannerCache()
    private var applied: Inputs? = null

    // Counts applied snapshots, so a background plan can tell that a newer one landed meanwhile.
    private var appliedGeneration: Long = 0L

    private val planCount = AtomicInteger()

    /** How many plans ran, for tests. */
    internal val planCountForTesting: Int get() = planCount.get()

    /** Runs inside every plan, on the planning thread, for tests. */
    @Volatile
    internal var onPlanForTesting: (() -> Unit)? = null

    private fun currentInputs(): Inputs = Inputs(
        document = controller.store.document,
        themeName = controller.activeThemeName,
        reducedMotion = controller.isReducedMotion,
        specimens = controller.specimens,
    )

    private fun plan(inputs: Inputs, planner: DocumentTimelinePlannerCache): DocumentTimelineSnapshot = synchronized(planner) {
        planCount.incrementAndGet()
        onPlanForTesting?.invoke()
        planner.buildSnapshot(
            document = inputs.document,
            themeName = inputs.themeName,
            reducedMotion = inputs.reducedMotion,
            specimens = inputs.specimens,
            effects = controller.effects,
        )
    }

    private fun apply(inputs: Inputs, built: DocumentTimelineSnapshot, planNanos: Long): DocumentTimelineSnapshot {
        applied = inputs
        appliedGeneration++
        return controller.applyPlannedSnapshot(inputs.document, built, planNanos)
    }

    /** Plans on the calling thread when the inputs changed since the last applied snapshot, or when [force] is set. */
    fun refreshNow(force: Boolean): DocumentTimelineSnapshot {
        val inputs = currentInputs()
        if (!force && inputs.sameAs(applied)) return controller.snapshot
        val t0 = System.nanoTime()
        val built = plan(inputs, controller.plannerCache)
        return apply(inputs, built, System.nanoTime() - t0)
    }

    /**
     * Plans on [dispatcher] when the inputs changed, then applies the result on the caller's
     * thread. Drops the result when the inputs changed while it was planned, or when another
     * snapshot was applied meanwhile (an edit's, which is at least as new).
     */
    suspend fun refreshInBackground(dispatcher: CoroutineDispatcher): DocumentTimelineSnapshot {
        val inputs = currentInputs()
        if (inputs.sameAs(applied)) return controller.snapshot
        val generation = appliedGeneration
        val t0 = System.nanoTime()
        val built = withContext(dispatcher) { plan(inputs, backgroundPlanner) }
        // A superseded plan must not move the playhead or the presented slide: the store change that
        // superseded it is already queued in [keepInSync], which plans the latest document next.
        if (appliedGeneration != generation || !inputs.sameAs(currentInputs())) return controller.snapshot
        return apply(inputs, built, System.nanoTime() - t0)
    }

    /** Re-plans in the background after every store change until the calling coroutine is cancelled. */
    suspend fun keepInSync(dispatcher: CoroutineDispatcher) {
        snapshotFlow { StoreChange(controller.store.revision, controller.store.document) }
            .conflate()
            .collect { refreshInBackground(dispatcher) }
    }
}
