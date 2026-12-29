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
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Phases
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.ZoomPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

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

    /** Shows [deck] with [select]: [tag] shows [value], and is disabled only when the deck is read-only. */
    private fun assertDisabledOnlyWhenReadOnly(tag: String, value: String, deck: DeckDocument, select: DocumentTimelineController.() -> Unit) {
        for (readOnly in listOf(false, true)) runComposeUiTest {
            val sync = if (readOnly) SyncState.ReadOnly("Read-only fixture") else SyncState.Saved
            val controller = DocumentTimelineController(
                store = DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded, initialSync = sync),
                specimens = TimelineFixtures.specimens(),
            )
            controller.select()
            setContent {
                CiacolaJewelTheme(isDark = true) {
                    Column(Modifier.size(380.dp, 2400.dp)) { DocumentTimelineRightInspector(controller = controller) }
                }
            }
            waitForIdle()
            val control = onNodeWithTag(tag, useUnmergedTree = true)
            if (readOnly) control.assertIsNotEnabled() else control.assertIsEnabled()
            control.assert(hasText(value) or hasAnyDescendant(hasText(value)))
        }
    }

    @Test
    fun `the curve of a phase is disabled only when read-only`() {
        val deck = TimelineFixtures.deck().let { deck ->
            val step = BeatSpec(phases = Phases(exit = Timing(curve = Curve.Linear)))
            deck.copy(slides = listOf(deck.slides.first().copy(beats = listOf(BeatSpec(), step))) + deck.slides.drop(1))
        }
        assertDisabledOnlyWhenReadOnly("ciacola-beat-phase-exit-curve", "Linear", deck) { selectBeatHeader("s001", 1) }
    }

    /** The fixture deck, whose first slide zooms into the second one through a zoom node. */
    private fun zoomDeck() = TimelineFixtures.deck().let { deck ->
        val card = NodeSpec(id = "details", frame = FrameSpec(100.0, 300.0, 480.0, 270.0), zoom = ZoomPayload(target = "s002"))
        val hub = deck.slides.first().let { it.copy(nodes = it.nodes + card, transition = TransitionSpec(type = TransitionType.Zoom, via = "details")) }
        deck.copy(slides = listOf(hub) + deck.slides.drop(1))
    }

    @Test
    fun `the node a zoom goes through is disabled only when read-only`() =
        assertDisabledOnlyWhenReadOnly("ciacola-transition-zoom-via", "Details", zoomDeck()) { selectTransitionHeader("s001", "s002") }

    @Test
    fun `the return to the hub is disabled only when read-only`() =
        assertDisabledOnlyWhenReadOnly("ciacola-transition-zoom-return", "Return to hub after this section", zoomDeck()) {
            selectTransitionHeader("s001", "s002")
        }

    /** The fixture deck with a node that only plays [build], whose track is then selected. */
    private fun assertBuildControlDisabledOnlyWhenReadOnly(tag: String, value: String, build: Build) {
        val deck = TimelineFixtures.deck().let { deck ->
            val node = NodeSpec(id = "car", frame = FrameSpec(100.0, 300.0, 80.0, 40.0), shape = ShapePayload(geometry = ShapeGeometry.Rect), builds = listOf(build))
            val slide = deck.slides.first()
            deck.copy(slides = listOf(slide.copy(nodes = slide.nodes + node)) + deck.slides.drop(1))
        }
        assertDisabledOnlyWhenReadOnly(tag, value, deck) {
            selectTrack(snapshot.trackRefsByTrackId.values.first { it is DocumentTimelineTrackRef.SlideBuildTrack && it.nodeId == "car" }.trackId)
        }
    }

    private val pulse = Build.Emphasis(beat = 1, effect = "pulse", durationMs = 400)

    @Test
    fun `the loop of an emphasis is disabled only when read-only`() =
        assertBuildControlDisabledOnlyWhenReadOnly("ciacola-track-repeat-loop", "Loop while the build step is held", pulse)

    @Test
    fun `the auto-reverse of an emphasis is disabled only when read-only`() =
        assertBuildControlDisabledOnlyWhenReadOnly("ciacola-track-repeat-auto-reverse", "Auto-reverse", pulse)

    /** A move along a path the node is already aligned to, so both path checkboxes show. */
    private val alongPath = Build.Change(
        beat = 1,
        set = buildJsonObject { put("frame", buildJsonObject { put("x", 500); put("y", 400) }) },
        path = "M 0 0 C 0.3 0.6 0.7 0.6 1 1",
        alignToPath = true,
    )

    @Test
    fun `align to path is disabled only when read-only`() =
        assertBuildControlDisabledOnlyWhenReadOnly("ciacola-track-path-align", "Align to path", alongPath)

    @Test
    fun `face along the path is disabled only when read-only`() =
        assertBuildControlDisabledOnlyWhenReadOnly("ciacola-track-path-face", "Face along the path", alongPath)

    @Test
    fun `rolling numbers is disabled only when read-only`() {
        val count = Build.Change(beat = 1, set = buildJsonObject { put("text", buildJsonObject { put("value", "20 slides") }) }, durationMs = 400)
        val deck = TimelineFixtures.deck().let { deck ->
            val node = NodeSpec(
                id = "count",
                frame = FrameSpec(100.0, 500.0, 600.0, 90.0),
                text = TextPayload(RichTextValue.Plain("10 slides")),
                builds = listOf(count),
            )
            val slide = deck.slides.first()
            deck.copy(slides = listOf(slide.copy(nodes = slide.nodes + node)) + deck.slides.drop(1))
        }
        assertDisabledOnlyWhenReadOnly("ciacola-animate-text-morph-digits", "Roll numbers like an odometer", deck) {
            selectTrack(snapshot.trackRefsByTrackId.values.first { it is DocumentTimelineTrackRef.SlideBuildTrack && it.nodeId == "count" }.trackId)
        }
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
