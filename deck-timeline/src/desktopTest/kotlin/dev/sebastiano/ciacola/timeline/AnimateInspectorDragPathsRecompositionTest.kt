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
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The bar drags that [AnimateInspectorSectionsDragRecompositionTest] does not make: a drag on
 * several selected bars, a drag on the slide transition's bar, a drag on one element's Magic Move
 * bar, and a drag on a build that repeats or loops. Each one edits the document on every pointer move, and the Animate inspector shows the
 * dragged bars. Only a field that shows a time the drag changes may recompose.
 *
 * Before this, a drag on several selected bars recomposed the whole multi-track pane on every move,
 * and so did a drag on a transition bar: the pane compared their track refs with their times.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeRuntimeApi::class)
class AnimateInspectorDragPathsRecompositionTest {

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

    /** What recomposed during the counted moves of a drag. */
    private class DragCounts(
        val sections: Map<String, Int>,
        val rows: Map<String, Int>,
        val grids: Map<String, Int>,
        val choices: Map<String, Int>,
        val fields: Map<String, Int>,
        val scopes: Map<String, Int>,
    ) {
        override fun toString() = "sections=$sections rows=$rows grids=$grids choices=$choices fields=$fields scopes=$scopes"
    }

    private fun counted(prefix: String): Map<String, Int> =
        probes.filterKeys { it.startsWith("$prefix:") }.mapValues { it.value.get() }.filterValues { it > 0 }

    /**
     * Shows the Animate pane for what [select] selects, checks that it shows [shownTag], and starts
     * a drag with [beginDrag], which returns the move to make. The first move is not counted: it can
     * add a hand-placed offset or a transition of the slide's own, which the pane shows once. Then
     * the move runs [MOVES] times, and [verify] gets what recomposed. [afterMove] checks what the pane
     * shows after each counted move. Each drag makes the deck longer.
     */
    private fun dragAndCount(
        deck: DeckDocument,
        shownTag: String,
        select: (DocumentTimelineController) -> Unit,
        beginDrag: (DocumentTimelineController) -> (Int) -> Unit,
        afterMove: ComposeUiTest.(Int) -> Unit = {},
        verify: (DragCounts) -> Unit,
    ) = runComposeUiTest {
        probes.clear()
        inspectorScopes.clear()
        val store = DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store, specimens = TimelineFixtures.specimens())
        select(controller)
        StudioCompositionProbe.listener = { if (counting) probes.computeIfAbsent(it) { AtomicInteger() }.incrementAndGet() }
        setKeymapContent {
            ObserveComposition()
            CiacolaJewelTheme(isDark = true) {
                Column(Modifier.size(360.dp, 3000.dp)) { DocumentTimelineRightInspector(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag(shownTag, useUnmergedTree = true).assertExists("the pane shows what the drag edits")
        val totalBefore = runOnIdle { controller.snapshot.snapshot.totalDurationMs }
        val move = runOnIdle { beginDrag(controller) }
        runOnIdle { move(0) }
        waitForIdle()

        counting = true
        for (i in 1..MOVES) {
            runOnIdle { move(i) }
            waitForIdle()
            afterMove(i)
        }
        counting = false
        val totalAfter = runOnIdle { controller.snapshot.snapshot.totalDurationMs }
        runOnIdle { controller.commitActiveGesture() }
        waitForIdle()

        assertTrue(totalAfter > totalBefore, "the drag moved the bars: the deck went from $totalBefore to $totalAfter ms")
        val counts = DragCounts(
            sections = counted(StudioCompositionProbe.InspectorSection),
            rows = counted(StudioCompositionProbe.InspectorRow),
            grids = counted(StudioCompositionProbe.InspectorFieldGrid),
            choices = counted(StudioCompositionProbe.InspectorChoiceControl),
            fields = counted(StudioCompositionProbe.InspectorNumberField),
            scopes = inspectorScopes.mapValues { it.value.get() },
        )
        println("Animate inspector in $MOVES moves of a ${deck.id} drag: $counts")
        verify(counts)
    }

    private fun line(id: String, y: Double, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 120.0, y = y, w = 900.0, h = 80.0),
        text = TextPayload(value = RichTextValue.Plain("Line $id"), style = "body"),
        builds = builds.toList(),
    )

    private fun deck(id: String, slides: List<SlideSpec>) = DeckDocument(
        id = id,
        title = id,
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = slides,
    )

    private fun DocumentTimelineController.buildRef(nodeId: String, buildIndex: Int = 0): DocumentTimelineTrackRef.SlideBuildTrack =
        snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.nodeId == nodeId && it.buildIndex == buildIndex }

    /**
     * Step 1 plays `first` on the click, then `second` and `third` with it. Both are selected and
     * dragged later together, so step 1 gets longer and step 2 starts later. The drag writes their
     * hand-placed offsets and no delay, so the shared Delay, Duration and Curve stay as they are.
     */
    @Test
    fun `dragging several selected bars recomposes nothing in the pane`() = dragAndCount(
        deck = deck(
            "multi-select",
            listOf(
                SlideSpec(
                    id = "s",
                    beats = List(3) { BeatSpec() },
                    nodes = listOf(
                        line("first", 100.0, Build.Enter(beat = 1, effect = "fadeMove", durationMs = 300)),
                        line("second", 200.0, Build.Enter(beat = 1, effect = "fadeMove", durationMs = 300)),
                        line("third", 300.0, Build.Enter(beat = 1, effect = "fadeMove", durationMs = 300)),
                        line("fourth", 400.0, Build.Enter(beat = 2, effect = "fadeMove", durationMs = 300)),
                    ),
                ),
            ),
        ),
        shownTag = "ciacola-animate-section-multi-track-timing",
        select = { c ->
            val rows = listOf(c.buildRef("second").trackId, c.buildRef("third").trackId)
            c.selectRow(rows[0])
            c.toggleTrackInSelection(rows[1], rows)
            assertTrue(c.hasMultiRowSelection, "both rows are selected")
        },
        beginDrag = { c ->
            val group = assertNotNull(c.groupBarEditFor(c.buildRef("second").trackId, TimelineBarEdge.Move), "a group move")
            assertEquals(2, group.members.count { it.takesStart }, "both selected bars move: ${group.members}")
            c.beginGesture(group.label())
            val move: (Int) -> Unit = { i -> group.apply(c, 40 + i * 20) }
            move
        },
    ) { counts ->
        assertEquals(emptyMap(), counts.sections, "no section recomposes: $counts")
        assertEquals(emptyMap(), counts.rows, "no row recomposes: $counts")
        assertEquals(emptyMap(), counts.grids, "no field grid recomposes: $counts")
        assertEquals(emptyMap(), counts.choices, "no choice control recomposes: $counts")
        assertEquals(emptyMap(), counts.fields, "no field recomposes, because no delay changes: $counts")
        assertEquals(emptyMap(), counts.scopes, "no Animate inspector composable recomposes: $counts")
    }

    /**
     * A dissolve out of slide `a`. The drag on its bar writes the transition's delay, so the
     * transition starts and ends later and the deck gets longer. Only the Start field shows that.
     */
    @Test
    fun `dragging the slide transition's bar recomposes only its Start field`() = dragAndCount(
        deck = deck(
            "transition",
            listOf(
                SlideSpec(
                    id = "a",
                    nodes = listOf(line("title", 100.0)),
                    transition = TransitionSpec(type = TransitionType.Dissolve, durationMs = 500),
                ),
                SlideSpec(id = "b", nodes = listOf(line("next", 100.0))),
            ),
        ),
        shownTag = "ciacola-animate-section-track-timing",
        select = { c -> c.selectTrack(c.slideTransitionRef().trackId) },
        beginDrag = { c ->
            val ref = c.slideTransitionRef()
            c.beginGesture("Move transition")
            val move: (Int) -> Unit = { i -> c.dragTrackBarStart(ref, newRelativeStartMs = 40 + i * 20, useActiveGesture = true) }
            move
        },
    ) { counts ->
        assertEquals(emptyMap(), counts.sections, "no section recomposes: $counts")
        assertEquals(emptyMap(), counts.rows, "no row recomposes: $counts")
        assertEquals(emptyMap(), counts.grids, "no field grid recomposes: $counts")
        assertEquals(emptyMap(), counts.choices, "no choice control recomposes: $counts")
        val start = "${StudioCompositionProbe.InspectorNumberField}:track-start"
        assertEquals(emptyMap(), counts.fields.filterKeys { it != start }, "only the Start field may recompose: $counts")
        assertTrue((counts.fields[start] ?: 0) in 1..MOVES, "the Start field shows each new start, once per move: $counts")
        assertEquals(emptyMap(), counts.scopes, "no Animate inspector composable recomposes: $counts")
    }

    private fun DocumentTimelineController.slideTransitionRef(): DocumentTimelineTrackRef.TransitionTrackBar =
        snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
            .single { it.trackPlan.kind == TrackKind.TransitionSlide }

    private fun box(id: String, x: Double, y: Double) =
        NodeSpec(id = id, frame = FrameSpec(x, y, 80.0, 40.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))

    /** `shared` travels from slide `a` to slide `b`; `hook` and `twin` are only on `b`, and `twin` arrives at 110 ms. */
    private fun magicMoveDeck(id: String) = deck(
        id,
        listOf(
            SlideSpec(
                id = "a",
                nodes = listOf(box("shared", 0.0, 100.0)),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600, stagger = Stagger(manual = mapOf("twin" to 110))),
            ),
            SlideSpec(id = "b", nodes = listOf(box("shared", 400.0, 100.0), box("hook", 400.0, 300.0), box("twin", 400.0, 500.0))),
        ),
    )

    private fun DocumentTimelineController.magicMoveRef(nodeId: String, kind: TrackKind): DocumentTimelineTrackRef.TransitionTrackBar =
        snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
            .single { it.nodeId == nodeId && it.trackPlan.kind == kind }

    /** Where the Magic Move drags put the bar on move [i], after the transition's start. */
    private fun startOnMove(i: Int): Int = 40 + i * 20

    private fun beginMagicMoveDrag(c: DocumentTimelineController, nodeId: String, kind: TrackKind): (Int) -> Unit {
        val ref = c.magicMoveRef(nodeId, kind)
        c.beginGesture("Move bar")
        return { i -> c.dragTrackBarStart(ref, newRelativeStartMs = startOnMove(i), useActiveGesture = true) }
    }

    private fun ComposeUiTest.shownNumber(field: String): String =
        onNodeWithTag("ciacola-scrub-input-$field", useUnmergedTree = true)
            .fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun ComposeUiTest.shownText(tag: String): String =
        onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("") { it.text }

    /**
     * The bar of an element that travels in a Magic Move. The drag writes the element's stagger
     * offset, which the Delay field shows. Before this, the section read the whole document, so every
     * move recomposed all of it.
     */
    @Test
    fun `dragging a travelling element's Magic Move bar recomposes only its Delay field`() = dragAndCount(
        deck = magicMoveDeck("magic-move-element"),
        shownTag = "ciacola-animate-section-magic-move-element",
        select = { c -> c.selectTrack(c.magicMoveRef("shared", TrackKind.TransitionMove).trackId) },
        beginDrag = { c -> beginMagicMoveDrag(c, "shared", TrackKind.TransitionMove) },
        afterMove = { i ->
            assertEquals("${startOnMove(i)}", shownNumber("mm-element-delay"), "the Delay field shows move $i")
            assertEquals("600", shownNumber("mm-element-duration"), "the duration stays on move $i")
        },
    ) { counts ->
        assertOnlyFieldRecomposes(counts, "mm-element-delay", "MagicMoveElementInspector_desktopKt.MagicMoveElementDelayField")
    }

    /**
     * The bar of an element that only the next slide has. The drag writes its stagger offset, which
     * the Stagger field shows, and moves it past `twin`, which the order caption shows.
     */
    @Test
    fun `dragging an unmatched element's Magic Move bar recomposes only its Stagger field and order`() = dragAndCount(
        deck = magicMoveDeck("magic-move-unmatched"),
        shownTag = "ciacola-animate-section-magic-move-unmatched",
        select = { c -> c.selectTrack(c.magicMoveRef("hook", TrackKind.TransitionEnter).trackId) },
        beginDrag = { c -> beginMagicMoveDrag(c, "hook", TrackKind.TransitionEnter) },
        afterMove = { i ->
            assertEquals("${startOnMove(i)}", shownNumber("mm-unmatched-stagger"), "the Stagger field shows move $i")
            assertEquals("0", shownNumber("mm-unmatched-delay"), "the element's own delay stays on move $i")
            val place = if (startOnMove(i) < 110) "1st" else "2nd"
            assertEquals("$place of 2 unmatched objects to arrive", shownText("ciacola-mm-unmatched-order"), "the order on move $i")
        },
    ) { counts ->
        val order = "MagicMoveUnmatchedInspector_desktopKt.MagicMoveUnmatchedOrder"
        assertOnlyFieldRecomposes(counts, "mm-unmatched-stagger", "MagicMoveUnmatchedInspector_desktopKt.MagicMoveUnmatchedStaggerField", order)
        assertEquals(1, counts.scopes.filterKeys { it.startsWith(order) }.values.sum(), "the order recomposes once, when it changes: $counts")
    }

    /** Only the number field [field] recomposed, at most once per move, and only [composables] of the inspector ran. */
    private fun assertOnlyFieldRecomposes(counts: DragCounts, field: String, vararg composables: String) {
        assertEquals(emptyMap(), counts.sections, "no section recomposes: $counts")
        assertEquals(emptyMap(), counts.rows, "no row recomposes: $counts")
        assertEquals(emptyMap(), counts.grids, "no field grid recomposes: $counts")
        assertEquals(emptyMap(), counts.choices, "no choice control recomposes: $counts")
        val key = "${StudioCompositionProbe.InspectorNumberField}:$field"
        assertEquals(emptyMap(), counts.fields.filterKeys { it != key }, "only $field may recompose: $counts")
        assertTrue((counts.fields[key] ?: 0) in 1..MOVES, "$field shows each new value, once per move: $counts")
        val others = counts.scopes.filterKeys { name -> composables.none { name.startsWith(it) } }
        assertEquals(emptyMap(), others, "no other Animate inspector composable recomposes: $counts")
    }

    /**
     * An emphasis that repeats on step 2, as a count and as a loop while the step is held. The drag
     * writes its delay, so step 2 gets longer. The Repeat section shows the count and the loop, which
     * the drag does not change, so only the Delay field recomposes, as for any other build.
     */
    @Test
    fun `dragging a repeating or looping build recomposes only its Delay field`() {
        for (repeat in listOf(BuildRepeat.Count(3), BuildRepeat.Loop)) {
            dragAndCount(
                deck = deck(
                    "repeat-${if (repeat == BuildRepeat.Loop) "loop" else "count"}",
                    listOf(
                        SlideSpec(
                            id = "s",
                            beats = List(3) { BeatSpec() },
                            nodes = listOf(
                                line(
                                    "pulse",
                                    100.0,
                                    Build.Enter(beat = 1, effect = "dissolve", durationMs = 300),
                                    Build.Emphasis(beat = 2, effect = "pulse", durationMs = 400, repeat = repeat, autoReverse = true),
                                ),
                                line("other", 300.0, Build.Enter(beat = 1, effect = "dissolve", durationMs = 300)),
                            ),
                        ),
                    ),
                ),
                shownTag = "ciacola-animate-section-track-repeat",
                select = { c -> c.selectTrack(c.buildRef("pulse", buildIndex = 1).trackId) },
                beginDrag = { c ->
                    val ref = c.buildRef("pulse", buildIndex = 1)
                    c.beginGesture("Move bar")
                    val move: (Int) -> Unit = { i ->
                        c.updateBuildTiming(ref.slideId, ref.nodeId, ref.buildIndex, delayMs = 20 + i * 20, useActiveGesture = true)
                    }
                    move
                },
            ) { counts ->
                assertEquals(emptyMap(), counts.sections, "$repeat: no section recomposes: $counts")
                assertEquals(emptyMap(), counts.rows, "$repeat: no row recomposes: $counts")
                assertEquals(emptyMap(), counts.grids, "$repeat: no field grid recomposes: $counts")
                assertEquals(emptyMap(), counts.choices, "$repeat: no choice control recomposes: $counts")
                val delay = "${StudioCompositionProbe.InspectorNumberField}:track-delay"
                assertEquals(emptyMap(), counts.fields.filterKeys { it != delay }, "$repeat: only the Delay field may recompose: $counts")
                assertTrue((counts.fields[delay] ?: 0) <= MOVES, "$repeat: the Delay field recomposes at most once per move: $counts")
                assertEquals(
                    emptyMap(),
                    counts.scopes.filterKeys { !it.startsWith("BuildEffectInspector_desktopKt.BuildDelayField") },
                    "$repeat: only the Delay field recomposes: $counts",
                )
            }
        }
    }

    private companion object {
        const val MOVES = 8
    }
}
