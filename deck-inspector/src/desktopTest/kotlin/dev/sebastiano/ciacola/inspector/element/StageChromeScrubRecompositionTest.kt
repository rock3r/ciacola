package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ExperimentalComposeRuntimeApi
import androidx.compose.runtime.RecomposeScope
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.tooling.CompositionObserver
import androidx.compose.runtime.tooling.ObservableComposition
import androidx.compose.runtime.tooling.setObserver
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageNodeSnapshot
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A scrub or playback re-records the stage nodes in the inspection registry on every segment. The
 * stage chrome with nothing selected must not recompose for that: its per-node test boxes read the
 * node bounds in the layout phase. Before this was the case, every re-record recomposed one box per
 * node, which made the chrome the largest source of recompose scopes on a scrub.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeRuntimeApi::class)
class StageChromeScrubRecompositionTest {

    private class ScopeCounter : CompositionObserver {
        val scopes = AtomicInteger()

        @Composable
        fun Attach() {
            val composition = currentComposer.composition
            DisposableEffect(composition) {
                val handle = composition.setObserver(this@ScopeCounter)
                onDispose { handle?.dispose() }
            }
        }

        override fun onScopeEnter(scope: RecomposeScope) {
            scopes.incrementAndGet()
        }

        override fun onBeginComposition(composition: ObservableComposition) = Unit
        override fun onEndComposition(composition: ObservableComposition) = Unit
        override fun onReadInScope(scope: RecomposeScope, value: Any) = Unit
        override fun onScopeExit(scope: RecomposeScope) = Unit
        override fun onScopeInvalidated(scope: RecomposeScope, value: Any?) = Unit
        override fun onScopeDisposed(scope: RecomposeScope) = Unit
    }

    private fun frameOf(i: Int) = FrameSpec(x = 40.0 + (i % 10) * 180.0, y = 40.0 + (i / 10) * 160.0, w = 120.0, h = 100.0)

    private fun doc() = DeckDocument(
        id = "stage-chrome-scrub",
        title = "Stage chrome scrub",
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = List(2) { BeatSpec() },
                nodes = (0 until NODES).map { i ->
                    NodeSpec(
                        id = "n$i",
                        // No x or y: the node is placed where the stage measured it, as a flow child is.
                        frame = FrameSpec(w = 120.0, h = 100.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#38BDF8")),
                    )
                },
            ),
        ),
    )

    /** Records every node, moved [dy] stage units down, as the renderer does on a new segment. */
    private fun StageInspectionRegistry.recordAll(dy: Float, alpha: Float) {
        for (i in 0 until NODES) {
            val f = frameOf(i)
            val top = f.y!!.toFloat() + dy
            record(
                StageNodeSnapshot(
                    elementId = "n$i",
                    kind = "shape",
                    label = "n$i",
                    sceneIndex = 0,
                    beatIndex = 0,
                    stageBounds = Rect(f.x!!.toFloat(), top, (f.x!! + f.w!!).toFloat(), top + f.h!!.toFloat()),
                    effectiveAlpha = alpha,
                ),
            )
        }
    }

    private fun ComposeUiTest.scopesDuring(counter: ScopeCounter, change: () -> Unit): Int {
        waitForIdle()
        val start = counter.scopes.get()
        runOnIdle { change() }
        waitForIdle()
        return counter.scopes.get() - start
    }

    @Test
    fun `re-recording the stage nodes does not recompose the chrome of each node`() = runComposeUiTest {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store).apply { selectLocation("s1", 0) }
        val registry = StageInspectionRegistry().apply { recordAll(dy = 0f, alpha = 1f) }
        val counter = ScopeCounter()
        setContent {
            counter.Attach()
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalStageInspectionRegistry provides registry) {
                    Box(Modifier.size(1920.dp, 1080.dp)) {
                        DocumentStageDirectEditOverlay(controller = controller, stageScale = 1f / density.density)
                    }
                }
            }
        }
        waitForIdle()
        val before = onNodeWithTag("ciacola-doc-stage-node-n0").getBoundsInRoot()

        // Ten segments of a scrub: every node moves and fades a little.
        val perSegment = (1..SEGMENTS).map { step ->
            scopesDuring(counter) { registry.recordAll(dy = step.toFloat(), alpha = 1f - step / 100f) }
        }
        println("Stage chrome scopes per re-record of $NODES nodes: $perSegment")
        perSegment.forEachIndexed { step, scopes ->
            assertTrue(scopes <= MAX_SCOPES_PER_SEGMENT, "segment ${step + 1} entered $scopes scopes, more than $MAX_SCOPES_PER_SEGMENT")
        }

        // The boxes still follow the nodes: they read the bounds when they are laid out.
        val after = onNodeWithTag("ciacola-doc-stage-node-n0").getBoundsInRoot()
        assertEquals(before.left, after.left, "the box keeps its x")
        assertEquals(before.top + SEGMENTS.dp, after.top, "the box moved with its node")
    }

    private companion object {
        const val NODES = 60
        const val SEGMENTS = 10

        /** Far below one scope per node: the boxes do not recompose when the nodes move. */
        const val MAX_SCOPES_PER_SEGMENT = 10
    }
}
