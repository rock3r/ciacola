package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ExperimentalComposeRuntimeApi
import androidx.compose.runtime.RecomposeScope
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.tooling.CompositionObserver
import androidx.compose.runtime.tooling.ObservableComposition
import androidx.compose.runtime.tooling.setObserver
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A bar drag on the Timeline writes the dragged build's delay, or its step's hand-placed offset, on
 * every pointer move. The planner then moves that build and the later ones. The Animate inspector
 * shows the dragged build, but only its Delay field shows a value that changes. So no section,
 * row, field grid, choice or other field recomposes per move, and no Animate inspector composable
 * other than the Delay field does either. Before this, every section of the pane recomposed on
 * every move: about 120 recompose scopes per move in this pane.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeRuntimeApi::class)
class AnimateInspectorSectionsDragRecompositionTest {

    private val probes = ConcurrentHashMap<String, AtomicInteger>()

    /** Composables of the Animate inspector (this package) that really recomposed, by name. */
    private val inspectorScopes = ConcurrentHashMap<String, AtomicInteger>()

    @Volatile
    private var counting = false

    @AfterTest
    fun removeListener() {
        StudioCompositionProbe.listener = null
    }

    private val observer = object : CompositionObserver {
        override fun onScopeEnter(scope: RecomposeScope) {
            if (!counting) return
            val stack = Thread.currentThread().stackTrace
            val enter = stack.indexOfFirst { it.methodName == "onScopeEnter" }
            // The runtime also enters a scope to re-read a derived state whose value did not
            // change. That is not a recomposition: no composable runs.
            if (stack.getOrNull(enter + 1)?.methodName == "recomposeToGroupEnd") return
            val composable = stack.drop(enter + 1).firstOrNull { !it.className.startsWith("androidx.compose.runtime.") } ?: return
            if (composable.className.startsWith(javaClass.packageName + ".") && !composable.className.contains("Test")) {
                val name = "${composable.className.substringAfterLast('.')}.${composable.methodName}"
                inspectorScopes.computeIfAbsent(name) { AtomicInteger() }.incrementAndGet()
            }
        }

        override fun onBeginComposition(composition: ObservableComposition) = Unit
        override fun onReadInScope(scope: RecomposeScope, value: Any) = Unit
        override fun onScopeExit(scope: RecomposeScope) = Unit
        override fun onEndComposition(composition: ObservableComposition) = Unit
        override fun onScopeInvalidated(scope: RecomposeScope, value: Any?) = Unit
        override fun onScopeDisposed(scope: RecomposeScope) = Unit
    }

    @Composable
    private fun ObserveComposition() {
        val composition = currentComposer.composition
        DisposableEffect(composition) {
            val handle = composition.setObserver(observer)
            onDispose { handle?.dispose() }
        }
    }

    /** Like slide 27 of the talk deck: lines that enter one per step, then dim together on the last. */
    private fun deck(): DeckDocument = DeckDocument(
        id = "animate-sections-drag",
        title = "Animate sections drag",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(
                id = "s",
                beats = List(5) { BeatSpec() },
                nodes = listOf(
                    line("first", "First line of text", 100.0, beat = 1, dimDelayMs = 100),
                    line("second", "Second line of text", 200.0, beat = 2, dimDelayMs = 200),
                    line("third", "Third line of text", 300.0, beat = 3, dimDelayMs = 300),
                ),
            ),
        ),
    )

    private fun line(id: String, value: String, y: Double, beat: Int, dimDelayMs: Int) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 120.0, y = y, w = 900.0, h = 80.0),
        text = TextPayload(value = RichTextValue.Plain(value), style = "body"),
        builds = listOf(
            Build.Enter(beat = beat, effect = "fadeMove", durationMs = 300, curve = Curve.Bezier(0.25, 0.1, 0.25, 1.0)),
            Build.Change(beat = 4, set = buildJsonObject { put("opacity", JsonPrimitive(0.56)) }, delayMs = dimDelayMs, durationMs = 300),
        ),
    )

    private fun counted(prefix: String): Map<String, Int> =
        probes.filterKeys { it.startsWith("$prefix:") }.mapValues { it.value.get() }.filterValues { it > 0 }

    /**
     * Shows the Animate pane for the first line's Enter, starts a drag, and makes its first move
     * before counting: the press selects the bar and the first move can add a hand-placed offset,
     * which the pane shows once. Then [move] runs [MOVES] times.
     */
    private fun dragAndCount(move: (DocumentTimelineController, DocumentTimelineTrackRef.SlideBuildTrack, Int) -> Unit) = runComposeUiTest {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store, specimens = TimelineFixtures.specimens())
        val ref = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.nodeId == "first" && it.buildIndex == 0 }
        controller.selectTrack(ref.trackId)
        StudioCompositionProbe.listener = { if (counting) probes.computeIfAbsent(it) { AtomicInteger() }.incrementAndGet() }
        setKeymapContent {
            ObserveComposition()
            CiacolaJewelTheme(isDark = true) {
                Column(Modifier.size(360.dp, 3000.dp)) { DocumentTimelineRightInspector(controller = controller) }
            }
        }
        waitForIdle()
        runOnIdle { controller.beginGesture("Move bar") }
        runOnIdle { move(controller, ref, 0) }
        waitForIdle()

        counting = true
        for (i in 1..MOVES) {
            runOnIdle { move(controller, ref, i) }
            waitForIdle()
        }
        counting = false
        runOnIdle { controller.commitActiveGesture() }
        waitForIdle()

        val sections = counted(StudioCompositionProbe.InspectorSection)
        val rows = counted(StudioCompositionProbe.InspectorRow)
        val grids = counted(StudioCompositionProbe.InspectorFieldGrid)
        val choices = counted(StudioCompositionProbe.InspectorChoiceControl)
        val fields = counted(StudioCompositionProbe.InspectorNumberField)
        val scopes = inspectorScopes.mapValues { it.value.get() }
        println("Animate inspector in $MOVES moves: sections=$sections rows=$rows grids=$grids choices=$choices fields=$fields scopes=$scopes")

        // The probes count composition entries, so each of these maps must be empty.
        assertEquals(emptyMap(), sections, "no section recomposes")
        assertEquals(emptyMap(), rows, "no row recomposes")
        assertEquals(emptyMap(), grids, "no field grid recomposes")
        assertEquals(emptyMap(), choices, "no choice control recomposes")
        assertEquals(emptyMap(), fields.filterKeys { it != "${StudioCompositionProbe.InspectorNumberField}:track-delay" }, "only the Delay field may recompose")
        assertTrue((fields["${StudioCompositionProbe.InspectorNumberField}:track-delay"] ?: 0) <= MOVES, "the Delay field recomposes at most once per move: $fields")
        assertEquals(emptyMap(), scopes.filterKeys { !it.startsWith("BuildEffectInspector_desktopKt.BuildDelayField") }, "only the Delay field recomposes")
    }

    @Test
    fun `dragging a bar that writes the build's delay recomposes only the Delay field`() = dragAndCount { controller, ref, i ->
        controller.updateBuildTiming(ref.slideId, ref.nodeId, ref.buildIndex, delayMs = 20 + i * 20, useActiveGesture = true)
    }

    @Test
    fun `dragging a bar that writes its step's offset recomposes no section`() = dragAndCount { controller, ref, i ->
        controller.dragTrackBarStart(ref, newRelativeStartMs = 40 + i * 20, useActiveGesture = true)
    }

    private companion object {
        const val MOVES = 8
    }
}
