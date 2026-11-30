package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.buildDocumentStoryboard
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.InspectorSectionState
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Collapsed inspector sections and each tab's scroll survive a tab switch, and collapse persists (#181). */
@OptIn(ExperimentalTestApi::class)
class InspectorSectionStateTest {

    private val layout = "ciacola-doc-inspector-frame-section"

    private fun ComposeUiTest.showInspector(height: Int = 680): StudioWorkspaceController {
        val doc = loadFoundationTestDocument()
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val elementController = DocumentElementInspectorController(store)
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store),
            elementController = elementController,
            themeController = DocumentThemeInspectorController(store),
            lintController = DocumentDeckLintController(store),
        )
        elementController.selectLocation(doc.slides.first().id, 0)
        elementController.selectNode(doc.slides.first().nodes.first().id)
        val storyboard = buildDocumentStoryboard(session = RenderSession.forStill(doc), config = DocumentRenderConfig())
        setContent {
            val animatic = rememberAnimatic(storyboard = { storyboard })
            val scope = rememberCoroutineScope()
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(440.dp, height.dp)) { StudioUnifiedInspectorPane(workspace = workspace, animatic = animatic, scope = scope) }
            }
        }
        waitForIdle()
        return workspace
    }

    private fun ComposeUiTest.roundTripTabs() {
        onNodeWithTag("ciacola-studio-tab-animate", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-studio-tab-design", useUnmergedTree = true).performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.layoutState(): String =
        onNodeWithTag("$layout-header", useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    @Test
    fun `a collapsed section stays collapsed after a tab round-trip`() = runComposeUiTest {
        val workspace = showInspector()
        onNodeWithTag("$layout-header", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("Collapsed", layoutState())
        roundTripTabs()
        assertEquals("Collapsed", layoutState(), "Layout stays collapsed after Animate → Design")
        assertFalse(workspace.inspectorSections.isExpanded(layout), "the workspace holds the section's state")
    }

    @Test
    fun `each tab keeps its scroll position`() = runComposeUiTest {
        showInspector(height = 320)
        onNodeWithTag("ciacola-doc-element-inspector", useUnmergedTree = true).performTouchInput { swipeUp() }
        waitForIdle()
        val scrolled = onNodeWithTag("$layout-header", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
        roundTripTabs()
        val after = onNodeWithTag("$layout-header", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
        assertEquals(scrolled, after, "the Design tab comes back where it was scrolled")
    }

    @Test
    fun `collapsed sections persist with the inspector layout`() {
        val root = Files.createTempDirectory("ciacola-sections-")
        try {
            val first = InspectorSectionState()
            bindInspectorSectionPersistence(first, root)
            first.setExpanded(layout, false)
            first.setExpanded("ciacola-animate-section-track-curve", false)
            first.setExpanded("ciacola-animate-section-track-curve", true)

            val restored = InspectorSectionState()
            bindInspectorSectionPersistence(restored, root)
            assertFalse(restored.isExpanded(layout), "Layout is restored collapsed")
            assertTrue(restored.isExpanded("ciacola-animate-section-track-curve"), "a re-expanded section is restored expanded")
            assertTrue(restored.isExpanded("never-touched"))
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
