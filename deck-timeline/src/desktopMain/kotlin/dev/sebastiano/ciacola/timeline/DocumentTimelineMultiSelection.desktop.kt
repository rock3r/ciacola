package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.ui.InspectorEmptyState
import dev.sebastiano.ciacola.ui.InspectorSection
import org.jetbrains.jewel.ui.component.InfoText
import org.jetbrains.jewel.ui.component.Link

private val IS_MAC: Boolean = System.getProperty("os.name").orEmpty().lowercase().let { "mac" in it || "darwin" in it }

/** `⌘` on macOS, `Ctrl` on Linux and Windows, held alone (the other one not held). */
internal fun PointerKeyboardModifiers.isPrimaryModifierPressed(isMac: Boolean = IS_MAC): Boolean =
    if (isMac) isMetaPressed && !isCtrlPressed else isCtrlPressed && !isMetaPressed

/** Whether a click with these modifiers changes the row multi-selection (`⌘`/`Ctrl` or `Shift`). */
internal fun PointerKeyboardModifiers.isMultiSelectClick(): Boolean = isPrimaryModifierPressed() || isShiftPressed

/**
 * The desktop multi-selection clicks on a timeline row: `⌘`-click (`Ctrl`-click on Linux and
 * Windows) toggles the row, `Shift`-click selects the range from the anchor row. Both take the
 * whole click on the initial pass, so the row's plain click (single selection) and the bar's drag
 * do not also run. Apply it before the row's `clickable`.
 *
 * [orderedRows] are the rows the panel shows, in order. A selected bar of a merged row counts as
 * that row, so it can be the `Shift` anchor and a `⌘`-click on its row deselects it.
 */
internal fun Modifier.timelineRowMultiSelectClicks(
    controller: DocumentTimelineController,
    trackId: String,
    orderedRows: () -> List<TimelineTrackRow>,
): Modifier = pointerInput(controller, trackId) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val event = currentEvent
        if (!event.buttons.isPrimaryPressed) return@awaitEachGesture
        val modifiers = event.keyboardModifiers
        if (!modifiers.isMultiSelectClick()) return@awaitEachGesture
        val range = modifiers.isShiftPressed && !modifiers.isPrimaryModifierPressed()
        down.consume()
        while (true) {
            val next = awaitPointerEvent(PointerEventPass.Initial)
            val change = next.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
            change.consume()
            if (!change.pressed) break
        }
        val rows = orderedRows()
        val rowIds = rows.map { it.trackId }
        val rowOf = { id: String -> rows.rowIdShowing(id) }
        if (range) {
            controller.selectTrackRange(trackId, rowIds, rowOf)
        } else {
            controller.toggleTrackInSelection(trackId, rowIds, rowOf)
        }
        controller.onPointerSelection?.invoke()
    }
}

/** The selected element animations (slide builds), each one once: the animations Delete removes. */
internal fun DocumentTimelineController.selectedBuildTracks(): List<DocumentTimelineTrackRef.SlideBuildTrack> =
    selectedTrackRefs().filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>().oncePerBuild()

/**
 * One track for each animation: its first one in this list. A chart or table that enters piece by
 * piece over several steps (`perBeat`) has a bar on each step, but it is one animation.
 */
internal fun List<DocumentTimelineTrackRef.SlideBuildTrack>.oncePerBuild(): List<DocumentTimelineTrackRef.SlideBuildTrack> =
    distinctBy { Triple(it.slideId, it.nodeId, it.buildIndex) }

/** `"1 animation"`, `"3 animations"`. */
internal fun animationsLabel(count: Int): String = if (count == 1) "1 animation" else "$count animations"

/**
 * Removes every selected animation as one undo step. Other selected rows (transitions, specimen
 * tracks, loops) are not animations and stay. With one animation selected this is
 * [DocumentTimelineController.deleteBuild], which keeps the element selected; with several the
 * timeline selection clears and the elements stay selected on stage. `false` when nothing was removed.
 */
fun DocumentTimelineController.deleteSelectedBuilds(): Boolean {
    if (store.isReadOnly) return false
    val builds = selectedBuildTracks()
    if (builds.isEmpty()) return false
    if (builds.size == 1) {
        val build = builds.single()
        return deleteBuild(build.slideId, build.nodeId, build.buildIndex)
    }
    val places = saveTypingBeforeBuildEdits(builds.map { BuildPlace(it.slideId, it.nodeId, it.buildIndex) }).filterNotNull()
    if (places.isEmpty()) return false
    // A node's later builds move down when an earlier one goes, so remove the highest index first.
    val ordered = places.sortedWith(compareBy<BuildPlace>({ it.slideId }, { it.nodeId }).thenByDescending { it.index })
    val ok = applyDocumentMutation("Delete ${animationsLabel(places.size)}", useActiveGesture = false) { doc ->
        ordered.fold(doc) { acc, build -> DeckStructureEdits.deleteBuild(acc, build.slideId, build.nodeId, build.index) }
    }
    if (ok) clearTrackSelectionForBuildDelete()
    return ok
}

/**
 * The Animate tab with several timeline rows selected: "N animations selected", the delay, duration
 * and curve the selected animations share (`Mixed` when they differ; each edit changes all of them
 * in one undo step), a list of the selected rows (a click selects that row alone), and Delete.
 */
@Composable
internal fun MultiTrackAnimateInspector(controller: DocumentTimelineController, refs: List<DocumentTimelineTrackRef>) {
    val buildBars = refs.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
    val builds = buildBars.oncePerBuild()
    // The row and element names in one derived read: a drag on the selected bars leaves them equal.
    val names by remember(controller, refs) { derivedStateOf { multiTrackNames(controller, refs) } }
    val allBuilds = buildBars.size == refs.size
    val title = if (allBuilds) "${animationsLabel(builds.size)} selected" else "${refs.size} tracks selected"
    val elementNames = names.elements

    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("ciacola-animate-multi-track")) {
        AnimateInspectorHeader(
            title = title,
            caption = elementNames.joinToString(", ").takeIf { it.isNotBlank() },
            tag = "ciacola-animate-multi-track-header",
        )
        val overflow = if (builds.isNotEmpty() && !controller.store.isReadOnly) {
            listOf(
                Triple("Delete ${animationsLabel(builds.size)}", "ciacola-multi-track-delete", { controller.deleteSelectedBuilds(); Unit }),
            )
        } else {
            emptyList()
        }
        InspectorSection(
            title = "Timing",
            testTag = "ciacola-animate-section-multi-track-timing",
            trailing = { SectionOverflowMenu("multi-track", overflow, targetKey = refs.map { it.trackId }) },
        ) {
            if (builds.isEmpty()) {
                InspectorEmptyState(
                    message = "These tracks share no settings. Select one of them to edit it.",
                    testTag = "ciacola-animate-multi-track-no-shared",
                )
            } else {
                SharedStepFields(controller, builds, showDelay = true)
                if (!allBuilds) {
                    InfoText(
                        "Changes apply to the ${animationsLabel(builds.size)}. The other selected tracks keep their timing.",
                        modifier = Modifier.testTag("ciacola-animate-multi-track-partial"),
                    )
                }
            }
        }
        InspectorSection(title = "Selected", testTag = "ciacola-animate-section-multi-track-rows") {
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for ((index, ref) in refs.withIndex()) {
                    Link(
                        text = names.rows[index],
                        onClick = { controller.selectRow(ref.trackId) },
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("ciacola-animate-multi-track-row-${ref.trackId}"),
                    )
                }
            }
        }
    }
}

/** The names the Animate tab shows for several selected rows: one per row, and their elements. */
@Immutable
internal data class MultiTrackNames(val rows: List<String>, val elements: List<String>)

internal fun multiTrackNames(controller: DocumentTimelineController, refs: List<DocumentTimelineTrackRef>): MultiTrackNames {
    val rows = controller.snapshot.snapshot.tracks.associateBy { it.trackId }
    val rowNames = refs.map { ref -> rows[ref.trackId]?.label ?: TimelineDisplayNames.humanizeId(ref.referencedNodeId() ?: ref.trackId) }
    val elementNames = refs.mapNotNull { ref -> ref.referencedNodeId() }.distinct().map { id ->
        val slideId = (refs.firstOrNull { it.referencedNodeId() == id } as? DocumentTimelineTrackRef.SlideBuildTrack)?.slideId
        slideId?.let { stageNodeName(controller, it, id) } ?: TimelineDisplayNames.humanizeId(id)
    }
    return MultiTrackNames(rowNames, elementNames)
}
