@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.window.MenuScope
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps
import dev.sebastiano.ciacola.timeline.canDeleteSelectedMotionPathPoint
import dev.sebastiano.ciacola.timeline.deleteSelectedMotionPathPoint
import dev.sebastiano.ciacola.timeline.hasSelectedMotionPathPoint
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelAction

/**
 * Edit ▸ Cut, Copy, Paste, Duplicate, Delete and Select All, and the Arrange submenu, for the
 * elements selected on the stage in Edit mode. Each item is disabled when it has nothing to act on: Cut,
 * Duplicate and Delete also when the active build shows none of the selected elements.
 *
 * An item carries its keymap accelerator only while the stage's own binding for that key is on
 * ([stageEditKeysLive]). Elsewhere the key belongs to whatever has focus (a text field cuts text,
 * the focused timeline selects its tracks with `⌘A`), so the menu must not take it. Both routes run
 * through [StudioWorkspaceController.runCommand], so a press that both see runs once.
 */
@Composable
internal fun MenuScope.ClipboardItems(workspace: StudioWorkspaceController) {
    val element = workspace.elementController
    val canEdit = workspace.mode == StudioMode.Edit && workspace.isElementPickingEnabled && !workspace.isStageCoveredByOverview &&
        !workspace.isTextEditingActive && !workspace.isKeyboardCapturedBySpecimen
    val writable = canEdit && !workspace.store.isReadOnly
    val hasSelection = element.selectedNodeIds.isNotEmpty()
    // Derived: a drag edits the slide on every move, and the answer stays the same.
    val showsSelection by remember(element) { derivedStateOf { DocumentElementArrangeOps.presentTargetIds(element).isNotEmpty() } }
    val keysLive = workspace.stageEditKeysLive()

    @Composable
    fun item(action: JewelAction, text: String, enabled: Boolean, withShortcut: Boolean = keysLive, run: () -> Unit) =
        CommandItem(workspace, action, text = text, enabled = enabled, withShortcut = withShortcut) {
            run()
            workspace.timelineController.refreshSnapshot()
        }

    item(StudioActions.CutElements, "Cut", writable && showsSelection) { DocumentElementArrangeOps.cutSelectedNodes(element) }
    item(StudioActions.CopyElements, "Copy", canEdit && hasSelection) { DocumentElementArrangeOps.copySelectedNodes(element) }
    item(StudioActions.PasteElements, "Paste", writable && DocumentElementArrangeOps.canPasteNodes(element, workspace.media.isMediaOnClipboard)) {
        DocumentElementArrangeOps.pasteNodes(element)
    }
    item(StudioActions.DuplicateElements, "Duplicate", writable && showsSelection) {
        DocumentElementArrangeOps.duplicateSelectedNodes(element)
    }
    // A selected motion path point takes Delete from the element, as the stage key does (#375).
    if (workspace.timelineController.hasSelectedMotionPathPoint(element.selectedNodeIds)) {
        val deletable = workspace.timelineController.canDeleteSelectedMotionPathPoint(element.selectedNodeIds)
        item(StudioActions.DeletePathPoint, "Delete Point", writable && deletable) {
            workspace.timelineController.deleteSelectedMotionPathPoint(element.selectedNodeIds)
        }
    } else {
        item(StudioActions.DeleteElements, "Delete", writable && showsSelection) { DocumentElementArrangeOps.deleteSelectedNodes(element) }
    }
    // The stage binds ⌘A on the Design tab only; the Animate tab's timeline keeps it for its tracks.
    item(
        StudioActions.SelectAllElements,
        "Select All",
        canEdit,
        withShortcut = keysLive && workspace.activeTab == StudioInspectorTab.Design,
    ) { element.selectAllOnCurrentSlide() }
    Menu("Arrange", enabled = writable && hasSelection) {
        val forward = writable && DocumentElementArrangeOps.canBringSelectedNodesForward(element)
        val backward = writable && DocumentElementArrangeOps.canSendSelectedNodesBackward(element)
        val toFront = writable && DocumentElementArrangeOps.canBringSelectedNodesToFront(element)
        val toBack = writable && DocumentElementArrangeOps.canSendSelectedNodesToBack(element)
        item(StudioActions.BringElementsToFront, "Bring to Front", toFront) {
            DocumentElementArrangeOps.bringSelectedNodesToFront(element)
        }
        item(StudioActions.BringElementsForward, "Bring Forward", forward) {
            DocumentElementArrangeOps.bringSelectedNodesForward(element)
        }
        item(StudioActions.SendElementsBackward, "Send Backward", backward) {
            DocumentElementArrangeOps.sendSelectedNodesBackward(element)
        }
        item(StudioActions.SendElementsToBack, "Send to Back", toBack) {
            DocumentElementArrangeOps.sendSelectedNodesToBack(element)
        }
    }
}
