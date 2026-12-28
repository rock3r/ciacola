package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.ContextMenuState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import dev.sebastiano.ciacola.document.Build

/**
 * The animation a menu was opened for. The menu's actions name an animation by its position in the
 * element's list, and an agent or a reload can change that list while the menu is open. So the menu
 * remembers the list and finds its animation again in each new one. It compares a new list with the
 * last one, not with the list it was opened with: an animation that was edited can then be told from
 * a new one that looks as the edited one did before.
 */
internal class OpenMenuBuild(
    private val controller: DocumentTimelineController,
    val slideId: String,
    val nodeId: String,
    openedIndex: Int,
) {
    // Not snapshot state: they only cache what follows from the document, which [index] reads.
    private var lastBuilds: List<Build> = builds()
    private var lastIndex: Int = if (openedIndex in lastBuilds.indices) openedIndex else -1
    private val openedBeat: Int? = lastBuilds.getOrNull(lastIndex)?.beat

    private fun builds(): List<Build> =
        DocumentTimelineMutationSupport.findNodeOnSlide(controller.store.document, slideId, nodeId)?.builds.orEmpty()

    /** Where the animation is now, or `null` when it is gone. One that is gone does not come back. */
    fun index(): Int? {
        if (lastIndex < 0) return null
        val now = builds()
        if (now != lastBuilds) {
            lastIndex = matchBuilds(lastBuilds, now)[lastIndex]
            lastBuilds = now
        }
        return lastIndex.takeIf { it >= 0 }
    }

    /** The bar of the animation now, or `null` when it is gone. [opened] is the bar the menu was opened on. */
    fun track(opened: DocumentTimelineTrackRef.SlideBuildTrack): DocumentTimelineTrackRef.SlideBuildTrack? {
        val index = index() ?: return null
        // A delivery over several steps has a bar on each of them, so the bar moves as far as the build did.
        val beat = opened.beatIndex + lastBuilds[index].beat - (openedBeat ?: return null)
        return controller.snapshot.trackRefsByTrackId.values.firstNotNullOfOrNull { ref ->
            (ref as? DocumentTimelineTrackRef.SlideBuildTrack)?.takeIf {
                it.slideId == slideId && it.nodeId == nodeId && it.buildIndex == index && it.beatIndex == beat
            }
        } ?: opened.copy(buildIndex = index, beatIndex = beat)
    }
}

/**
 * What the open context menu of a timeline row acts on: the bar found by [target] when the menu
 * opened. The result gives that bar as it is now, or `null` when its animation is gone.
 */
@Composable
internal fun rememberOpenRowMenuTarget(
    controller: DocumentTimelineController,
    menu: ContextMenuState,
    target: () -> DocumentTimelineTrackRef?,
): () -> DocumentTimelineTrackRef? {
    val status = menu.status
    return remember(controller, menu, status) {
        if (status !is ContextMenuState.Status.Open) return@remember { null }
        // Not observed: the row must not recompose with every new plan.
        val opened = Snapshot.withoutReadObservation(target)
        if (opened !is DocumentTimelineTrackRef.SlideBuildTrack) return@remember { opened }
        val build = Snapshot.withoutReadObservation {
            OpenMenuBuild(controller, opened.slideId, opened.nodeId, opened.buildIndex)
        };
        { build.track(opened) }
    }
}

/**
 * Whether the slide [slideId] still has the Build Steps it had when [menu] opened. Steps have no
 * ids, so after one was added or removed the menu cannot know which step it was opened for.
 */
@Composable
internal fun rememberBuildStepsUnchanged(
    controller: DocumentTimelineController,
    menu: ContextMenuState,
    slideId: String,
): () -> Boolean {
    fun steps() = controller.store.document.slides.firstOrNull { it.id == slideId }?.beats?.size
    val status = menu.status
    return remember(controller, menu, status, slideId) {
        val opened = Snapshot.withoutReadObservation { steps() };
        { steps() == opened }
    }
}

/**
 * The slide that the open [menu] of the slide band acts on: the one [slideAtPointer] found when the
 * menu opened, or `null` while it is closed. Playback pages the band, and an agent can change the
 * times of the slides, so another slide can be at that point later.
 */
@Composable
internal fun rememberOpenMenuSlide(
    controller: DocumentTimelineController,
    menu: ContextMenuState,
    slideAtPointer: () -> String?,
): String? {
    val status = menu.status
    return remember(controller, menu, status) {
        if (status is ContextMenuState.Status.Open) Snapshot.withoutReadObservation(slideAtPointer) else null
    }
}
