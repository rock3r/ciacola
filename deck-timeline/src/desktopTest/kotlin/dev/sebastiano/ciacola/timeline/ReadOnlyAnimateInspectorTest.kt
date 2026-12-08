package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertTrue

/** On a read-only deck the Animate inspector shows its values but offers no edit (#179). */
@OptIn(ExperimentalTestApi::class)
class ReadOnlyAnimateInspectorTest {

    private fun readOnlyController() = DocumentTimelineController(
        store = DeckDocumentStore(
            TimelineFixtures.deck(),
            initialLoad = DeckLoadState.Loaded,
            initialSync = SyncState.ReadOnly("Read-only fixture"),
        ),
        specimens = TimelineFixtures.specimens(),
    )

    private fun ComposeUiTest.enabledEditControls(controller: DocumentTimelineController): List<String> {
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Column(Modifier.size(380.dp, 2400.dp)) { DocumentTimelineRightInspector(controller = controller) }
            }
        }
        waitForIdle()
        return readOnlyViolations(onRoot(useUnmergedTree = true).fetchSemanticsNode())
    }

    @Test
    fun `a build track's controls are all disabled`() = runComposeUiTest {
        val controller = readOnlyController()
        assertTrue(controller.store.isReadOnly)
        val track = controller.snapshot.trackRefsByTrackId.entries.first { it.value is DocumentTimelineTrackRef.SlideBuildTrack }
        controller.selectTrack(track.key)
        val enabled = enabledEditControls(controller)
        assertTrue(enabled.isEmpty(), "Enabled edit controls on a read-only deck: $enabled")
    }

    @Test
    fun `a loop's controls are all disabled`() = runComposeUiTest {
        val controller = readOnlyController()
        val loop = controller.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>().first()
        controller.selectLoop(loop.loopId)
        val enabled = enabledEditControls(controller)
        assertTrue(enabled.isEmpty(), "Enabled edit controls on a read-only deck: $enabled")
        // Opening the loop's own timeline only navigates, so it stays usable.
        onNodeWithTag("ciacola-loop-open-subcomp-${loop.loopId}", useUnmergedTree = true).assertIsEnabled()
    }

    @Test
    fun `a transition's controls are all disabled`() = runComposeUiTest {
        val controller = readOnlyController()
        val transition = controller.snapshot.trackRefsByTrackId.entries.first { it.value is DocumentTimelineTrackRef.TransitionTrackBar }
        controller.selectTrack(transition.key)
        val enabled = enabledEditControls(controller)
        assertTrue(enabled.isEmpty(), "Enabled edit controls on a read-only deck: $enabled")
    }
}

/**
 * Every node under [root] that would edit the deck and is not disabled: clickable, text-setting or
 * progress-setting nodes, minus navigation (tabs and section headers) that stays usable read-only.
 */
internal fun readOnlyViolations(root: SemanticsNode): List<String> {
    val out = mutableListOf<String>()
    fun walk(node: SemanticsNode) {
        val c = node.config
        val acts = c.getOrNull(SemanticsActions.OnClick) != null ||
            c.getOrNull(SemanticsActions.SetText) != null ||
            c.getOrNull(SemanticsActions.SetProgress) != null
        val disabled = c.getOrNull(SemanticsProperties.Disabled) != null
        if (acts && !disabled && !isNavigation(node)) {
            val tag = c.getOrNull(SemanticsProperties.TestTag)
            val text = c.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
                ?: c.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
            out += tag ?: text ?: "node#${node.id}"
        }
        node.children.forEach(::walk)
    }
    walk(root)
    return out
}

private fun isNavigation(node: SemanticsNode): Boolean {
    val tag = node.config.getOrNull(SemanticsProperties.TestTag).orEmpty()
    val role = node.config.getOrNull(SemanticsProperties.Role)
    // Section headers fold, build rows and sub-comps select or open, copy and overflow menus only read
    // (the menus' edit items are gated themselves): none of them edits the deck.
    // An InspectorSection's header and chevron are tagged `<section>-header` and `<section>-chevron`.
    val sectionToggle = (tag.startsWith("ciacola-animate-section-") || tag.startsWith("ciacola-animate-animations")) &&
        (tag.endsWith("-header") || tag.endsWith("-chevron"))
    return role == androidx.compose.ui.semantics.Role.Tab || sectionToggle ||
        listOf("section-header", "-build-row-", "copy", "-overflow-", "-subcomp-", "fragment-toggle", "-open-transition").any { it in tag }
}
