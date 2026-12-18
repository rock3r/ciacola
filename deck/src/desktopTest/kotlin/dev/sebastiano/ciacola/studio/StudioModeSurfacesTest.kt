package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Each Studio window and overlay belongs to its modes, and a mode change closes and restores them. */
class StudioModeSurfacesTest {

    /** A fake Review panel window wired the way the Studio root wires the real one. */
    private class FakePanel {
        var visible = false
        var opens = 0
    }

    private fun workspace(panel: FakePanel): StudioWorkspaceController {
        val store = createLoadedTestDeckStore()
        val specimens = AllDocumentDecks.foundation.specimens
        return StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store, specimens = specimens),
            elementController = DocumentElementInspectorController(store = store, specimens = specimens),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store, specimens = specimens),
            keymap = StudioKeymap(isMac = false),
        ).apply {
            isReviewPanelOpenProvider = { panel.visible }
            onToggleReviewPanel = { panel.visible = !panel.visible }
            onOpenReviewPanel = {
                panel.opens++
                panel.visible = true
            }
        }
    }

    @Test
    fun presentHidesTheReviewPanelAndReviewRestoresIt() {
        val panel = FakePanel()
        val workspace = workspace(panel)
        workspace.switchMode(StudioMode.Review)
        assertTrue(panel.visible, "Review opens the Review panel")

        workspace.switchMode(StudioMode.Present)
        assertFalse(panel.visible, "Present shows no Review panel")
        assertTrue(workspace.modeSurfaces.willRestore(StudioSurface.ReviewPanel))

        workspace.switchMode(StudioMode.Review)
        assertTrue(panel.visible, "back in Review, the panel the user had open is open again")
        assertFalse(workspace.modeSurfaces.willRestore(StudioSurface.ReviewPanel))
    }

    @Test
    fun editNeverShowsTheReviewPanelOnItsOwn() {
        val panel = FakePanel()
        val workspace = workspace(panel)
        workspace.switchMode(StudioMode.Review)
        workspace.switchMode(StudioMode.Edit)
        assertFalse(panel.visible, "leaving Review for Edit closes the panel Review opened")

        workspace.switchMode(StudioMode.Present)
        workspace.switchMode(StudioMode.Edit)
        assertFalse(panel.visible, "Edit does not bring the panel back from Present")

        // Opening it on purpose in Edit works, and the next mode change outside Review closes it.
        workspace.onToggleReviewPanel?.invoke()
        assertTrue(panel.visible)
        workspace.switchMode(StudioMode.Present)
        assertFalse(panel.visible, "Present closes a panel opened in Edit")
        workspace.switchMode(StudioMode.Edit)
        assertFalse(panel.visible, "a panel opened outside Review does not come back in Edit")
    }

    @Test
    fun presentClosesTheEditToolsAndEditRestoresTheIssuesDock() {
        val workspace = workspace(FakePanel())
        workspace.issuesDockOpen = true
        workspace.switchMode(StudioMode.Present)
        assertFalse(workspace.issuesDockOpen, "Present closes the Issues dock")
        workspace.switchMode(StudioMode.Edit)
        assertTrue(workspace.issuesDockOpen, "Edit brings back the Issues dock that was open")

        workspace.themeSheetOpen = true
        workspace.switchMode(StudioMode.Review)
        assertFalse(workspace.themeSheetOpen, "Review closes the Deck Theme dialog")
        workspace.switchMode(StudioMode.Edit)
        assertFalse(workspace.themeSheetOpen, "a modal dialog never opens again by itself")
    }

    @Test
    fun theMarkPresentPathClosesTheSameSurfaces() {
        val panel = FakePanel()
        val workspace = workspace(panel)
        workspace.switchMode(StudioMode.Review)
        // The Presenter view's readiness banner enters Present without switchMode.
        workspace.markPresentMode()
        assertEquals(StudioMode.Present, workspace.mode)
        assertFalse(panel.visible, "every path into Present closes the Review panel")
    }

    @Test
    fun theCoordinatorClosesOnlyWhatIsOpenAndRestoresOnlyWhatItClosed() {
        val surfaces = StudioModeSurfaces()
        var dock = false
        var sets = 0
        surfaces.bind(StudioSurface.IssuesDock, { dock }) {
            dock = it
            sets++
        }
        surfaces.onModeChanged(StudioMode.Edit, StudioMode.Present)
        surfaces.onModeChanged(StudioMode.Present, StudioMode.Edit)
        assertEquals(0, sets, "a closed surface is never touched")
        assertFalse(dock)

        dock = true
        surfaces.onModeChanged(StudioMode.Edit, StudioMode.Review)
        assertTrue(dock, "the dock belongs to Review too")
        surfaces.onModeChanged(StudioMode.Review, StudioMode.Present)
        assertFalse(dock)
        surfaces.onModeChanged(StudioMode.Present, StudioMode.Review)
        assertTrue(dock)
    }

    @Test
    fun f7InPresentThenCloseToolsClosesTheSideWindows() {
        val panel = FakePanel()
        val workspace = workspace(panel)
        var themeWindow = false
        var issuesWindow = false
        workspace.designSidecarVisibleProvider = { themeWindow }
        workspace.setDesignSidecarVisible = { themeWindow = it }
        workspace.lintSidecarVisibleProvider = { issuesWindow }
        workspace.setLintSidecarVisible = { issuesWindow = it }

        workspace.switchMode(StudioMode.Present)
        workspace.toggleDesignSystemEditor() // F7 in Present opens the Deck Theme side window.
        workspace.toggleDeckLinter() // The Issues toggle opens the Issues side window.
        assertEquals(StudioMode.Present, workspace.mode)
        assertTrue(themeWindow && issuesWindow, "Present may open its own side windows")
        assertTrue(workspace.isAnyAuthoringToolOpen, "the Presenter view warns about them")

        // The Presenter view's Close Tools button: Clean Show Mode while Studio is already in Present.
        workspace.markPresentMode()
        assertFalse(themeWindow, "Close Tools closes the Deck Theme side window")
        assertFalse(issuesWindow, "Close Tools closes the Issues side window")
        assertFalse(workspace.isAnyAuthoringToolOpen, "nothing is left for the readiness warning")
    }

    @Test
    fun presentCannotOpenTheReviewPanel() {
        val panel = FakePanel()
        val workspace = workspace(panel)
        workspace.switchMode(StudioMode.Present)
        assertEquals(null, workspace.reviewPanelToggle, "the shortcut and menu item cannot open the panel in Present")

        workspace.switchMode(StudioMode.Edit)
        val toggle = workspace.reviewPanelToggle
        assertTrue(toggle != null, "Edit may open the panel on purpose")
        toggle()
        assertTrue(panel.visible)
    }

    @Test
    fun cleanShowClosesEverySurfaceEvenWhenTheModeDoesNotChange() {
        val surfaces = StudioModeSurfaces()
        val open = StudioSurface.entries.associateWith { true }.toMutableMap()
        for (surface in StudioSurface.entries) {
            surfaces.bind(surface, { open.getValue(surface) }) { open[surface] = it }
        }
        surfaces.onModeChanged(StudioMode.Present, StudioMode.Present)
        surfaces.cleanShow()
        assertEquals(
            listOf(StudioSurface.PresenterWindow),
            open.filterValues { it }.keys.toList(),
            "Clean Show Mode leaves nothing open but the Presenter window, which is made for Present",
        )
    }

    @Test
    fun everySurfaceDeclaresItsModesAndPresentOpensOnlyItsSideWindows() {
        val surfaces = StudioModeSurfaces()
        val presentForms = setOf(StudioSurface.DeckThemeSideWindow, StudioSurface.IssuesSideWindow, StudioSurface.PresenterWindow)
        for (surface in StudioSurface.entries) {
            assertTrue(surface.modes.isNotEmpty(), "$surface belongs to at least one mode")
            assertEquals(surface in presentForms, surface.belongsTo(StudioMode.Present), "$surface in Present")
            assertEquals(surface in presentForms, surfaces.mayOpen(surface, StudioMode.Present), "$surface opens in Present")
            assertTrue(surfaces.mayOpen(surface, StudioMode.Edit), "$surface opens on purpose in Edit")
            assertTrue(surfaces.mayOpen(surface, StudioMode.Review), "$surface opens on purpose in Review")
        }
        assertEquals(setOf(StudioMode.Review), StudioSurface.ReviewPanel.modes)
    }
}
