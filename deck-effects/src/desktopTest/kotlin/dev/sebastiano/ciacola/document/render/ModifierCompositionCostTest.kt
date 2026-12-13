package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ExperimentalComposeRuntimeApi
import androidx.compose.runtime.RecomposeScope
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.tooling.CompositionData
import androidx.compose.runtime.tooling.CompositionGroup
import androidx.compose.runtime.tooling.CompositionObserver
import androidx.compose.runtime.tooling.LocalInspectionTables
import androidx.compose.runtime.tooling.ObservableComposition
import androidx.compose.runtime.tooling.setObserver
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Measures what a document slide with many nodes costs Compose: composition groups, recompose
 * scopes entered while scrubbing its build steps and while changing slides, and the wall time of
 * a slide change. Every node carries the stage modifiers (`loupeVisibilityAlpha`, build effects
 * that provide the stage alpha, clipped containers with `loupeClipBoundary`).
 *
 * It asserts only that the numbers were collected: it is a measurement, run before and after a
 * change to compare. The numbers go to standard output with the `[modifier-cost]` prefix.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeRuntimeApi::class)
class ModifierCompositionCostTest {

    @Test
    fun aManyNodeSlideReportsItsCompositionCost() = runComposeUiTest {
        val store = DeckDocumentStore(initialDocument = manyNodeDeck(), initialLoad = DeckLoadState.Loaded)
        val counter = ScopeCounter()
        val tables: MutableSet<CompositionData> = Collections.newSetFromMap(IdentityHashMap())
        lateinit var rootData: CompositionData
        lateinit var animatic: Animatic
        lateinit var scope: CoroutineScope

        setContent {
            val composition = currentComposer.composition
            rootData = currentComposer.compositionData
            DisposableEffect(composition) {
                val handle = composition.setObserver(counter)
                onDispose { handle?.dispose() }
            }
            CompositionLocalProvider(LocalInspectionTables provides tables) {
                val session = remember { RenderSession.forPresent(store, freeClockMillis = { 0L }) }
                val storyboard = rememberDocumentStoryboard(
                    session = session,
                    config = DocumentRenderConfig(themeName = "dark"),
                )
                scope = rememberCoroutineScope()
                Box(Modifier.size(960.dp, 540.dp)) {
                    animatic = rememberAnimatic(storyboard = { storyboard })
                    Easel(animatic)
                }
            }
        }
        waitForIdle()

        fun jump(slide: Int, beat: Int) {
            runOnIdle { scope.launch { animatic.jumpTo(Storyboard.Index(slide, beat)) } }
            waitForIdle()
        }

        // Warm up: show the slide once, so class loading and caches do not count.
        jump(1, 0)
        jump(0, 0)
        jump(1, 0)

        val groupsOnSlide = countGroups(listOf(rootData) + tables)

        // Scrub: step through every build step and back, several times.
        counter.reset()
        repeat(SCRUB_ROUNDS) {
            for (beat in 1..BEATS) jump(1, beat)
            for (beat in BEATS - 1 downTo 0) jump(1, beat)
        }
        val scrubScopes = counter.scopesEntered
        val scrubCompositions = counter.compositions
        val scrubTop = counter.topScopes(TOP_SCOPES)

        // Slide change: leave the slide and come back, timing each arrival.
        counter.reset()
        val arrivalNanos = LongArray(SLIDE_CHANGES)
        for (i in 0 until SLIDE_CHANGES) {
            jump(0, 0)
            val start = System.nanoTime()
            jump(1, 0)
            arrivalNanos[i] = System.nanoTime() - start
        }
        val slideChangeScopes = counter.scopesEntered
        arrivalNanos.sort()
        val medianArrivalMs = arrivalNanos[SLIDE_CHANGES / 2] / 1_000_000.0

        val report = buildString {
            appendLine("[modifier-cost] nodes=$NODE_COUNT containers=$CONTAINERS beats=$BEATS")
            appendLine("[modifier-cost] slotTableGroupsOnSlide=$groupsOnSlide")
            appendLine(
                "[modifier-cost] scrub rounds=$SCRUB_ROUNDS steps=${SCRUB_ROUNDS * BEATS * 2} " +
                    "scopesEntered=$scrubScopes compositions=$scrubCompositions",
            )
            scrubTop.forEach { (name, count) -> appendLine("[modifier-cost] scrubScope $count $name") }
            appendLine("[modifier-cost] slideChanges=$SLIDE_CHANGES scopesEntered=$slideChangeScopes")
            appendLine("[modifier-cost] slideArrivalMedianMs=${"%.2f".format(medianArrivalMs)}")
        }
        print(report)
        assertTrue(groupsOnSlide > 0 && slideChangeScopes > 0, report)
    }

    private class ScopeCounter : CompositionObserver {
        var scopesEntered = 0
            private set
        var compositions = 0
            private set

        private val byBlock = HashMap<String, Int>()

        fun reset() {
            scopesEntered = 0
            compositions = 0
            byBlock.clear()
        }

        /** The scopes entered most often, named by the class of their restart lambda. */
        fun topScopes(limit: Int): List<Pair<String, Int>> =
            byBlock.entries.sortedByDescending { it.value }.take(limit).map { it.key to it.value }

        override fun onBeginComposition(composition: ObservableComposition) {
            compositions++
        }

        override fun onScopeEnter(scope: RecomposeScope) {
            scopesEntered++
            val name = blockName(scope)
            byBlock[name] = (byBlock[name] ?: 0) + 1
        }

        /**
         * Names a scope by the composable function that entered it: the first stack frame
         * outside the Compose runtime. A scope without a restart lambda yet is being composed
         * for the first time, so it is tagged `new`.
         */
        private fun blockName(scope: RecomposeScope): String {
            val block = runCatching {
                scope.javaClass.getDeclaredField("block").apply { isAccessible = true }.get(scope)
            }.getOrNull()
            val frame = Thread.currentThread().stackTrace.firstOrNull { frame ->
                !frame.className.startsWith("androidx.compose.runtime.") &&
                    !frame.className.startsWith("java.") &&
                    !frame.className.contains("ModifierCompositionCostTest")
            }
            val where = frame?.let { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
            return (if (block == null) "new " else "re ") + where
        }

        override fun onReadInScope(scope: RecomposeScope, value: Any) = Unit

        override fun onScopeExit(scope: RecomposeScope) = Unit

        override fun onEndComposition(composition: ObservableComposition) = Unit

        override fun onScopeInvalidated(scope: RecomposeScope, value: Any?) = Unit

        override fun onScopeDisposed(scope: RecomposeScope) = Unit
    }

    private fun countGroups(data: Iterable<CompositionData>): Int {
        var count = 0
        fun visit(group: CompositionGroup) {
            count++
            group.compositionGroups.forEach(::visit)
        }
        data.forEach { it.compositionGroups.forEach(::visit) }
        return count
    }

    private fun manyNodeDeck(): DeckDocument {
        val perContainer = NODE_COUNT / CONTAINERS
        val containers = (0 until CONTAINERS).map { c ->
            NodeSpec(
                id = "c$c",
                frame = FrameSpec(x = 40.0 + (c % 5) * 370.0, y = 60.0 + (c / 5) * 500.0, w = 340.0, h = 460.0),
                stack = ContainerPayload(
                    clip = true,
                    children = (0 until perContainer).map { i ->
                        NodeSpec(
                            id = "c$c-n$i",
                            frame = FrameSpec(x = (i % 5) * 66.0, y = (i / 5) * 110.0, w = 60.0, h = 100.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#38BDF8")),
                            builds = listOf(Build.Enter(beat = 1 + (i % BEATS), effect = "fade", durationMs = 300)),
                        )
                    },
                ),
            )
        }
        return DeckDocument(
            id = "modifier-cost",
            defaultTheme = "dark",
            themes = mapOf(
                "dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("canvas" to "#111827", "ink" to "#F8FAFC")),
            ),
            slides = listOf(
                SlideSpec(id = "s1", title = "Empty", background = Fill.Solid("#111827")),
                SlideSpec(
                    id = "s2",
                    title = "Many nodes",
                    background = Fill.Solid("#111827"),
                    beats = List(BEATS + 1) { BeatSpec() },
                    nodes = containers,
                ),
            ),
        )
    }

    private companion object {
        const val NODE_COUNT = 200
        const val CONTAINERS = 10
        const val BEATS = 4
        const val SCRUB_ROUNDS = 3
        const val SLIDE_CHANGES = 9
        const val TOP_SCOPES = 25
    }
}
