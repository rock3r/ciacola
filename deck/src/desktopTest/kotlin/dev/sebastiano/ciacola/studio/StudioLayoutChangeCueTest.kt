package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.TimelineCueSpan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * When Studio shows a change cue (#514): a timeline click that swaps the inspector tab, and Add
 * Build Step, Undo and Redo when they re-plan build steps. Changes the user makes in place show none.
 */
class StudioLayoutChangeCueTest {

    private fun workspace(): StudioWorkspaceController {
        val store = DeckDocumentStore(loadFoundationTestDocument(), initialLoad = DeckLoadState.Loaded)
        val timeline = DocumentTimelineController(store).also { it.refreshSnapshot() }
        return StudioWorkspaceController(
            store = store,
            timelineController = timeline,
            elementController = DocumentElementInspectorController(store),
            themeController = DocumentThemeInspectorController(store),
            lintController = DocumentDeckLintController(store),
        )
    }

    @Test
    fun `a timeline click that swaps Design for Animate cues the Animate tab`() {
        val workspace = workspace()
        workspace.timelineController.onPointerSelection?.invoke()
        assertEquals(StudioInspectorTab.Animate, workspace.activeTab)
        assertEquals(1, workspace.inspectorTabCue.requestCount)
        assertEquals(StudioInspectorTab.Animate, workspace.inspectorTabCue.target)
    }

    @Test
    fun `a timeline click with Animate already open shows no cue`() {
        val workspace = workspace()
        workspace.activeTab = StudioInspectorTab.Animate
        workspace.timelineController.onPointerSelection?.invoke()
        assertEquals(0, workspace.inspectorTabCue.requestCount)
    }

    @Test
    fun `choosing a tab directly or clicking outside Edit shows no cue`() {
        val workspace = workspace()
        workspace.selectTabInStudio(StudioInspectorTab.Animate)
        workspace.activeTab = StudioInspectorTab.Design
        workspace.switchMode(StudioMode.Review)
        workspace.timelineController.onPointerSelection?.invoke()
        assertEquals(0, workspace.inspectorTabCue.requestCount)
    }

    @Test
    fun `Add Build Step cues the new step, and Undo and Redo cue the slide they change`() {
        val workspace = workspace()
        val timeline = workspace.timelineController
        val slideId = checkNotNull(timeline.currentPresentedSlideId)
        val stepsBefore = timeline.snapshot.beatHeaders.count { it.slideId == slideId }

        assertTrue(workspace.addBuildStep())
        val added = timeline.snapshot.beatHeaders.filter { it.slideId == slideId }
        assertEquals(stepsBefore + 1, added.size)
        val newStep = added.maxBy { it.beatIndex }
        assertEquals(1, timeline.replanCue.requestCount)
        assertEquals(listOf(TimelineCueSpan(newStep.startMs, newStep.startMs + newStep.segmentMs)), timeline.replanCue.target)

        assertTrue(workspace.undo())
        assertEquals(2, timeline.replanCue.requestCount)
        val slide = timeline.snapshot.beatHeaders.filter { it.slideId == slideId }
        val slideSpan = TimelineCueSpan(slide.minOf { it.startMs }, slide.maxOf { it.startMs + it.segmentMs })
        assertEquals(listOf(slideSpan), timeline.replanCue.target, "Undo cues the slide that lost the step")

        assertTrue(workspace.redo())
        assertEquals(3, timeline.replanCue.requestCount)
        assertEquals(listOf(TimelineCueSpan(newStep.startMs, newStep.startMs + newStep.segmentMs)), timeline.replanCue.target)
    }

    @Test
    fun `Undo of a change that moves no build step shows no cue`() {
        val workspace = workspace()
        assertTrue(workspace.store.edit("Rename deck") { it.copy(title = it.title + " (renamed)") })
        assertTrue(workspace.undo())
        assertEquals(0, workspace.timelineController.replanCue.requestCount)
    }
}
