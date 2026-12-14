package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.runtime.snapshots.Snapshot
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A stage move drag writes only a preview until release, so it opens no store transaction. It is
 * still an undoable gesture, so [WarmUpHoldPolicy.ActiveGesture] must hold the warm-up while it is
 * open, and a snapshot observer of the hold must see it start and end.
 */
class StageDragGestureHoldTest {

    private fun workspace(): StudioWorkspaceController {
        val store = createLoadedTestDeckStore()
        val specimens = AllDocumentDecks.foundation.specimens
        return StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store, specimens = specimens),
            elementController = DocumentElementInspectorController(store = store, specimens = specimens),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store, specimens = specimens),
        )
    }

    private fun StudioWorkspaceController.holds(): Boolean =
        WarmUpHoldPolicy.ActiveGesture.holds(StudioMode.Edit, { true }, { hasAnyActiveGesture })

    @Test
    fun `an open stage drag holds the warm-up until it is committed`() {
        val workspace = workspace()
        val element = workspace.elementController
        element.selectNode("s1:eyebrow")
        assertFalse(workspace.holds(), "a selection alone does not hold")

        element.beginMultiDrag("s1:eyebrow")
        element.updateMultiDrag(12.0, 8.0)
        assertFalse(workspace.store.hasOpenTransaction, "a stage drag opens no store transaction")
        assertTrue(workspace.hasAnyActiveGesture, "an open stage drag is an active gesture")
        assertTrue(workspace.holds(), "ActiveGesture holds during the drag")

        assertTrue(element.commitMultiDrag(12.0, 8.0), "the drag moves the element")
        assertTrue(workspace.store.canUndo)
        assertFalse(workspace.holds(), "the hold ends when the drag is committed")
    }

    @Test
    fun `a cancelled stage drag ends the hold`() {
        val workspace = workspace()
        val element = workspace.elementController
        element.selectNode("s1:eyebrow")
        element.beginMultiDrag("s1:eyebrow")
        assertTrue(workspace.holds())
        element.cancelStageDragPreview()
        assertFalse(workspace.holds())
    }

    @Test
    fun `a snapshot observer of the hold sees the stage drag start and end`() {
        val workspace = workspace()
        val element = workspace.elementController
        element.selectNode("s1:eyebrow")
        Snapshot.sendApplyNotifications()

        var changes = 0
        val reads = HashSet<Any>()
        val readObserver: (Any) -> Unit = { reads += it }
        Snapshot.observe(readObserver = readObserver) { workspace.holds() }
        val handle = Snapshot.registerApplyObserver { changed, _ -> if (changed.any { it in reads }) changes++ }
        try {
            element.beginMultiDrag("s1:eyebrow")
            Snapshot.sendApplyNotifications()
            assertTrue(changes > 0, "the observer is told when the drag starts")

            changes = 0
            element.cancelStageDragPreview()
            Snapshot.sendApplyNotifications()
            assertTrue(changes > 0, "the observer is told when the drag ends")
        } finally {
            handle.dispose()
        }
    }
}
