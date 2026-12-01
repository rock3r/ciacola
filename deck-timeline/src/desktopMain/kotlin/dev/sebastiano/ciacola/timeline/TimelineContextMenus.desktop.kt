package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import dev.sebastiano.ciacola.ui.joinContextMenuSections
import dev.sebastiano.ciacola.ui.shortcut.StageEditingShortcuts
import dev.sebastiano.ciacola.ui.shortcut.shortcutText

/**
 * The right-click menu of a timeline track row: add an animation to its element, duplicate or
 * delete a build (`Delete` / `Backspace` also delete it), open a loop, copy the id (#170).
 * Deleting keeps the element selected.
 */
internal fun trackRowMenuEntries(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef?,
    rawId: String,
): List<CiacolaContextMenuEntry> {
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
            listOf(
                CiacolaContextMenuEntry.Action(label = "Copy ID", testTag = "ciacola-track-menu-copy-id") {
                    controller.clipboardWriter(rawId)
                },
            ),
        ),
    )
}

/**
 * The right-click menu of a beat tick: add a beat after it, and delete it unless it is the slide's
 * first beat, so even the first tick has something to offer (#170).
 */
internal fun beatTickMenuEntries(
    controller: DocumentTimelineController,
    slideId: String,
    beatIndex: Int,
): List<CiacolaContextMenuEntry> {
    if (controller.store.isReadOnly) return emptyList()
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
        ),
    )
}
