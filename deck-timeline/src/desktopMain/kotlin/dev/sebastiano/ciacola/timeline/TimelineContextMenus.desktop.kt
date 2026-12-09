package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.ContextMenuState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import dev.sebastiano.ciacola.review.ReviewAgentRequester
import dev.sebastiano.ciacola.review.askAgentAboutAnimationEntry
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import java.util.WeakHashMap
import dev.sebastiano.ciacola.ui.joinContextMenuSections
import dev.sebastiano.ciacola.ui.shortcut.StageEditingShortcuts
import dev.sebastiano.ciacola.ui.shortcut.shortcutText

/**
 * The right-click menu of a timeline track row: add an animation to its element, duplicate or
 * delete a build (`Delete` / `Backspace` also delete it), open a loop (#170). Deleting keeps the
 * element selected. On a row that is part of a multi-row selection the menu acts on the whole
 * selection instead (see [multiRowMenuEntries]).
 *
 * With an [askAgent] requester, a build or transition bar also offers "Ask Agent…" about that
 * animation, last and on its own, as the stage and Layers menus do. [elementLabel] is the row's
 * element name and [anchor] the clicked bar, where the composer opens.
 */
internal fun trackRowMenuEntries(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef?,
    askAgent: ReviewAgentRequester? = null,
    elementLabel: String = "",
    anchor: TimelineMenuAnchor? = null,
): List<CiacolaContextMenuEntry> {
    if (ref != null && controller.hasMultiRowSelection && ref.trackId in controller.selectedTrackIds) {
        return multiRowMenuEntries(controller)
    }
    val build = (ref as? DocumentTimelineTrackRef.SlideBuildTrack)?.takeIf { !controller.store.isReadOnly }
    val addAnimation = controller.onAddAnimationRequest
    return joinContextMenuSections(
        listOf(
            buildList {
                if (build != null && addAnimation != null) {
                    add(
                        CiacolaContextMenuEntry.Action(
                            label = "Add Animation…",
                            shortcutHint = shortcutText(StageEditingShortcuts.AddAnimation),
                            testTag = "ciacola-track-menu-add-animation",
                        ) { addAnimation(build.nodeId) },
                    )
                }
                if (build != null) {
                    add(
                        CiacolaContextMenuEntry.Action(label = "Duplicate", testTag = "ciacola-track-menu-duplicate") {
                            controller.duplicateBuild(build.slideId, build.nodeId, build.buildIndex)
                        },
                    )
                }
                if (ref is DocumentTimelineTrackRef.LoopTrackBar) {
                    add(CiacolaContextMenuEntry.Action(label = "Open Loop Timeline") { controller.enterLoopSubComp(ref.loopId) })
                }
            },
            listOfNotNull(
                build?.let {
                    CiacolaContextMenuEntry.Action(
                        label = "Delete",
                        shortcutHint = shortcutText(StageEditingShortcuts.Delete),
                        testTag = "ciacola-track-menu-delete",
                    ) { controller.deleteBuild(it.slideId, it.nodeId, it.buildIndex) }
                },
            ),
            listOfNotNull(
                askAgentAboutAnimationEntry(askAgent, askAgent?.let { controller.askAgentRequestFor(ref, elementLabel, anchor) }),
            ),
        ),
    )
}

/**
 * The right-click menu of a row inside a multi-row selection: delete every selected animation in
 * one undo step. Rows that are not animations (transitions, specimen tracks, loops) have nothing
 * to delete, so a selection of only those gets an empty menu.
 */
private fun multiRowMenuEntries(controller: DocumentTimelineController): List<CiacolaContextMenuEntry> {
    if (controller.store.isReadOnly) return emptyList()
    val count = controller.selectedBuildTracks().size
    if (count == 0) return emptyList()
    return listOf(
        CiacolaContextMenuEntry.Action(
            label = if (count == 1) "Delete 1 Animation" else "Delete $count Animations",
            shortcutHint = shortcutText(StageEditingShortcuts.Delete),
            testTag = "ciacola-track-menu-delete-selected",
        ) { controller.deleteSelectedBuilds() },
    )
}

/**
 * The right-click menu of a beat tick: add a beat after it, and delete it unless it is the slide's
 * first beat, so even the first tick has something to offer (#170). With an [askAgent] requester
 * it also offers "Ask Agent…" about that Build Step, opening the composer at [anchor].
 */
internal fun beatTickMenuEntries(
    controller: DocumentTimelineController,
    slideId: String,
    beatIndex: Int,
    askAgent: ReviewAgentRequester? = null,
    sceneIndex: Int = 0,
    anchor: TimelineMenuAnchor? = null,
): List<CiacolaContextMenuEntry> {
    if (controller.store.isReadOnly) return emptyList()
    val askEntry = askAgentAboutAnimationEntry(
        askAgent,
        askAgent?.let { controller.askAgentRequestForBeat(slideId, sceneIndex, beatIndex, anchor) },
    )
    return joinContextMenuSections(
        listOf(
            listOf(
                CiacolaContextMenuEntry.Action(label = "Add Build Step After", testTag = "ciacola-beat-menu-add-after") {
                    controller.insertBeat(slideId, beatIndex + 1)
                },
            ),
            listOfNotNull(
                if (beatIndex >= 1) {
                    CiacolaContextMenuEntry.Action(
                        label = "Delete Build Step",
                        shortcutHint = shortcutText(StageEditingShortcuts.Delete),
                        testTag = "ciacola-beat-menu-delete",
                    ) { controller.deleteBeat(slideId, beatIndex) }
                } else {
                    null
                },
            ),
            listOfNotNull(askEntry),
        ),
    )
}

/**
 * The right-click menu of a slide transition pill in the header band: "Ask Agent…" about that
 * whole transition, opening the composer at [anchor]. The pill has no other actions; a seam with
 * no transition, a read-only deck, or no [askAgent] requester give an empty menu.
 */
internal fun transitionPillMenuEntries(
    controller: DocumentTimelineController,
    info: DocumentTransitionHeaderInfo,
    askAgent: ReviewAgentRequester?,
    anchor: TimelineMenuAnchor?,
): List<CiacolaContextMenuEntry> = listOfNotNull(
    askAgentAboutAnimationEntry(askAgent, askAgent?.let { controller.askAgentRequestForTransition(info, anchor) }),
)

/**
 * The slide operations a host offers on the timeline's slide band (insert, duplicate, skip, move,
 * delete…), per controller. The Studio registers them; without a registration the band has no menu.
 */
object TimelineSlideMenus {
    private val providers = WeakHashMap<DocumentTimelineController, (slideId: String) -> List<CiacolaContextMenuEntry>>()

    fun register(controller: DocumentTimelineController, entries: (slideId: String) -> List<CiacolaContextMenuEntry>) {
        synchronized(providers) { providers[controller] = entries }
    }

    /** The menu for [slideId] on [controller]'s slide band; empty when nothing is registered. */
    fun entriesFor(controller: DocumentTimelineController, slideId: String): List<CiacolaContextMenuEntry> =
        synchronized(providers) { providers[controller] }?.invoke(slideId).orEmpty()
}

/**
 * Keeps a header-band target's Jewel tooltip out of the way of its context menu. Pass [menuState]
 * to the target's `CiacolaContextMenuArea` and [tooltipEnabled] to its `Tooltip`. The tooltip is
 * hidden while the menu is open, and stays hidden after the menu closes until the pointer leaves
 * the target ([onPointerExit]), so it never covers the menu or pops up again under a resting pointer.
 */
@Stable
internal class MenuTooltipGate {
    val menuState = ContextMenuState()
    private var hiddenUntilPointerExit by mutableStateOf(false)

    val menuOpen: Boolean get() = menuState.status is ContextMenuState.Status.Open

    val tooltipEnabled: Boolean get() = !menuOpen && !hiddenUntilPointerExit

    fun onMenuOpened() {
        hiddenUntilPointerExit = true
    }

    fun onPointerExit() {
        if (!menuOpen) hiddenUntilPointerExit = false
    }
}

@Composable
internal fun rememberMenuTooltipGate(key: Any?): MenuTooltipGate {
    val gate = remember(key) { MenuTooltipGate() }
    LaunchedEffect(gate) {
        snapshotFlow { gate.menuOpen }.collect { open -> if (open) gate.onMenuOpened() }
    }
    return gate
}
