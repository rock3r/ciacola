package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.snapshotFlow
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Keeps [DocumentTimelineController.snapshot] in step with the document, the theme, reduced motion
 * and the specimens.
 *
 * There are two ways to re-plan:
 * - [refreshNow] plans on the calling thread. Edits use it, so the timeline shows an edit at once.
 * - [keepInSync] follows the store. It plans an external change (a reload of the deck file) on a
 *   background dispatcher. A burst of reloads (a script that rewrites the deck file many times)
 *   gives at most one plan in flight and one for the latest document: the reloads in between are
 *   skipped. The UI thread only swaps in the finished snapshot. It plans a local edit (undo, an
 *   inspector field) on the UI thread at once, as before, and never queues it behind a reload.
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
        // The store revision the document was read at. Read before the document, so a reload between
        // the two reads makes it older than the document, never newer.
        val revision: Long,
        val themeName: String?,
        val specimens: DeckSpecimenRegistry,
    ) {
        // By reference: a deep comparison of two large documents is itself slow.
        fun sameAs(other: Inputs?): Boolean = other != null &&
            document === other.document &&
            themeName == other.themeName &&
            specimens === other.specimens
    }

    /** A store change, compared by revision and document reference only. [external] marks a reload. */
    private class StoreChange(val revision: Long, val document: DeckDocument, val external: Boolean) {
        override fun equals(other: Any?): Boolean =
            other is StoreChange && revision == other.revision && document === other.document

        override fun hashCode(): Int = 31 * revision.hashCode() + System.identityHashCode(document)
    }

    private val backgroundPlanner = DocumentTimelinePlannerCache()

    // Studio and the timeline panel can both follow the store. Only one follower runs at a time; the
    // others wait here and take over, from the store's current state, if it is cancelled.
    private val followerLock = Mutex()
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
        revision = controller.store.revision,
        document = controller.store.document,
        themeName = controller.activeThemeName,
        specimens = controller.specimens,
    )

    private fun plan(inputs: Inputs, planner: DocumentTimelinePlannerCache): DocumentTimelineSnapshot = synchronized(planner) {
        planCount.incrementAndGet()
        onPlanForTesting?.invoke()
        planner.buildSnapshot(
            document = inputs.document,
            themeName = inputs.themeName,
            specimens = inputs.specimens,
            effects = controller.effects,
        )
    }

    private fun apply(inputs: Inputs, built: DocumentTimelineSnapshot, planNanos: Long): DocumentTimelineSnapshot {
        val planned = applied?.document
        val takesReload = isBehindStore()
        val before = controller.snapshot
        applied = inputs
        appliedGeneration++
        val shown = controller.applyPlannedSnapshot(inputs.document, built, planNanos)
        if (planned != null && planned !== inputs.document) {
            controller.keepSelectionOnSameBuilds(before, planned, inputs.document)
            controller.editedTimings.follow(controller, before, planned, inputs.document)
        }
        // Undo and Redo prune the rows themselves. After a reload nobody else does.
        if (takesReload) controller.pruneMissingSelection()
        return shown
    }

    /**
     * Keeps the applied snapshot when it was planned from the same document and settings as
     * [inputs], but records the newer revision. An undo of a reload restores the earlier document
     * instance, and without this the snapshot would stay behind the store forever.
     */
    private fun reuse(inputs: Inputs): DocumentTimelineSnapshot {
        applied = inputs
        return controller.snapshot
    }

    /**
     * True when the store took an external change (a reload of the deck file) after the revision the
     * applied snapshot was planned from, so that reload is still being planned in the background.
     */
    fun isBehindStore(): Boolean = (applied?.revision ?: -1L) < controller.store.externalChangeRevision

    /**
     * Brings the snapshot up to date before an edit. Returns true when the edit must be refused: the
     * snapshot was behind a reload and the document changed, so the edit's refs can be stale. When
     * the document is unchanged (a reload undone before it was planned), the refs are still right.
     */
    fun catchUpBeforeEdit(): Boolean {
        if (!isBehindStore()) return false
        val planned = applied?.document
        refreshNow(force = false)
        return applied?.document !== planned
    }

    /** Plans on the calling thread when the inputs changed since the last applied snapshot, or when [force] is set. */
    fun refreshNow(force: Boolean): DocumentTimelineSnapshot {
        val inputs = currentInputs()
        if (!force && inputs.sameAs(applied)) return reuse(inputs)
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
        if (inputs.sameAs(applied)) return reuse(inputs)
        val generation = appliedGeneration
        val t0 = System.nanoTime()
        val built = withContext(dispatcher) { plan(inputs, backgroundPlanner) }
        // A superseded plan must not move the playhead or the presented slide: the store change that
        // superseded it is already queued in [keepInSync], which plans the latest document next.
        if (appliedGeneration != generation || !inputs.sameAs(currentInputs())) return controller.snapshot
        return apply(inputs, built, System.nanoTime() - t0)
    }

    /**
     * Re-plans after every store change until the calling coroutine is cancelled: reloads on
     * [dispatcher], local edits on the calling thread.
     */
    suspend fun keepInSync(dispatcher: CoroutineDispatcher) = followerLock.withLock {
        val changes = snapshotFlow {
            val store = controller.store
            // A gesture's preview keeps the revision of the change before it, which can be a reload.
            val external = store.externalChangeRevision == store.revision && !store.hasOpenTransaction
            StoreChange(store.revision, store.document, external)
        }
        coroutineScope {
            launch { changes.filter { !it.external }.collect { refreshNow(force = false) } }
            changes.filter { it.external }.conflate().collect { refreshInBackground(dispatcher) }
        }
    }
}

/**
 * Refuses a timeline edit while [DocumentTimelineController.snapshot] is behind a reload that changed
 * the document. The edit's track refs (slide, node and build index) come from that snapshot, so against
 * the newer document they can point at a different build. Re-plans on the calling thread first, so the
 * next edit uses fresh refs. Never refuses twice in a row: after the re-plan the snapshot is current.
 */
internal fun DocumentTimelineController.refuseEditOnStaleSnapshot(): Boolean = snapshotSync.catchUpBeforeEdit()

/** Runs inside every timeline plan, on the thread that plans it. For tests only. */
var DocumentTimelineController.onTimelinePlanForTesting: (() -> Unit)?
    get() = snapshotSync.onPlanForTesting
    set(value) {
        snapshotSync.onPlanForTesting = value
    }
