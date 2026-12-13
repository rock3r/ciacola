package dev.sebastiano.ciacola.effects

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ExperimentalComposeRuntimeApi
import androidx.compose.runtime.RecomposeScope
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.tooling.CompositionData
import androidx.compose.runtime.tooling.CompositionGroup
import androidx.compose.runtime.tooling.CompositionObserver
import androidx.compose.runtime.tooling.ObservableComposition
import androidx.compose.runtime.tooling.setObserver
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.modifier.modifierLocalConsumer
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.inspector.LocalStageDragPreview
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.ModifierLocalStageAlpha
import dev.sebastiano.ciacola.inspector.StageDragPreview
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.provideStageVisibilityAlpha
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The stage modifiers that moved from `composed {}` to `Modifier.Node` (#234) behave as before:
 * alpha locals multiply down the tree and follow their lambdas without recomposition, clip
 * boundaries chain, bitmap sources register with the loupe, and `editableBox` records, offsets
 * and removes its node.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeRuntimeApi::class)
class StageModifierNodesTest {

    @Test
    fun stageVisibilityAlphaMultipliesDownTheTreeAndFollowsItsLambdaWithoutRecomposition() = runComposeUiTest {
        var inner by mutableFloatStateOf(0.5f)
        var read: (() -> Float)? = null
        var compositions = 0
        setContent {
            compositions++
            Box(Modifier.provideStageVisibilityAlpha { 0.5f }) {
                Box(Modifier.provideStageVisibilityAlpha { inner }) {
                    Box(Modifier.size(10.dp).modifierLocalConsumer { read = ModifierLocalStageAlpha.current })
                }
            }
        }
        waitForIdle()
        assertEquals(0.25f, assertNotNull(read)(), 1e-6f)
        runOnIdle { inner = 0.2f }
        waitForIdle()
        assertEquals(0.1f, read!!(), 1e-6f)
        runOnIdle { inner = 4f }
        waitForIdle()
        assertEquals(1f, read!!(), 1e-6f, "the product is clamped to 0..1, as before")
        assertEquals(1, compositions, "changing the alpha recomposes nothing")
    }

    @Test
    fun stageVisibilityAlphaSeesAnAncestorProviderThatIsAddedLater() = runComposeUiTest {
        var outer by mutableStateOf(false)
        var read: (() -> Float)? = null
        setContent {
            val outerMod = if (outer) Modifier.provideStageVisibilityAlpha { 0.5f } else Modifier
            Box(outerMod) {
                Box(Modifier.provideStageVisibilityAlpha { 0.8f }) {
                    Box(Modifier.size(10.dp).modifierLocalConsumer { read = ModifierLocalStageAlpha.current })
                }
            }
        }
        waitForIdle()
        assertEquals(0.8f, read!!(), 1e-6f)
        runOnIdle { outer = true }
        waitForIdle()
        assertEquals(0.4f, read!!(), 1e-6f)
    }

    @Test
    fun loupeVisibilityAlphaClampsEachLevelAndMultiplies() = runComposeUiTest {
        var level by mutableFloatStateOf(0.5f)
        var read: (() -> Float)? = null
        setContent {
            Box(Modifier.loupeVisibilityAlpha { 2f }) {
                Box(Modifier.loupeVisibilityAlpha { level }) {
                    Box(Modifier.size(10.dp).modifierLocalConsumer { read = ModifierLocalLoupeAlpha.current })
                }
            }
        }
        waitForIdle()
        assertEquals(0.5f, read!!(), 1e-6f, "2 is clamped to 1, then times 0.5")
        runOnIdle { level = -1f }
        waitForIdle()
        assertEquals(0f, read!!(), 1e-6f)
    }

    @Test
    fun bitmapSourcesRegisterWithTheLoupeAndReadAlphaAndClipsOfTheirAncestors() = runComposeUiTest {
        val registry = LoupeBitmapRegistry()
        var shown by mutableStateOf(true)
        setContent {
            CompositionLocalProvider(LocalLoupeBitmapRegistry provides registry) {
                Box(Modifier.size(100.dp).loupeClipBoundary(RectangleShape).loupeVisibilityAlpha { 0.5f }) {
                    Box(Modifier.size(50.dp).loupeClipBoundary().provideStageVisibilityAlpha { 0.5f }) {
                        if (shown) {
                            Box(
                                Modifier.size(20.dp).loupeBitmapSource(
                                    bitmap = null,
                                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                ),
                            )
                        }
                    }
                }
            }
        }
        waitForIdle()
        val entry = registry.snapshot().single()
        assertEquals(0.25f, entry.alpha(), 1e-6f, "stage alpha times node alpha")
        assertEquals(2, entry.clips.size, "both clip boundaries, outermost first")
        assertTrue(entry.clips.all { it.coordinates != null })
        assertNotNull(entry.coordinates)
        assertEquals(androidx.compose.ui.layout.ContentScale.Crop, entry.contentScale)
        runOnIdle { shown = false }
        waitForIdle()
        assertEquals(0, registry.size, "the entry leaves the loupe with its node")
    }

    @Test
    fun aBitmapSourceMovesToANewRegistry() = runComposeUiTest {
        val first = LoupeBitmapRegistry()
        val second = LoupeBitmapRegistry()
        var current by mutableStateOf(first)
        setContent {
            CompositionLocalProvider(LocalLoupeBitmapRegistry provides current) {
                Box(Modifier.size(20.dp).loupeBitmapSource(bitmap = null, contentScale = androidx.compose.ui.layout.ContentScale.Fit))
            }
        }
        waitForIdle()
        assertEquals(1, first.size)
        runOnIdle { current = second }
        waitForIdle()
        assertEquals(0, first.size)
        assertEquals(1, second.size)
    }

    @Test
    fun editableBoxRecordsOffsetsAndRemovesItsNode() = runComposeUiTest {
        val registry = StageInspectionRegistry()
        val drag = StageDragPreview()
        var alpha by mutableFloatStateOf(0.5f)
        var shown by mutableStateOf(true)
        setContent {
            CompositionLocalProvider(
                LocalStageInspectionRegistry provides registry,
                LocalStageDragPreview provides drag,
            ) {
                Box(Modifier.size(400.dp).provideStageVisibilityAlpha { alpha }) {
                    if (shown) {
                        EditableBox(
                            elementId = "box",
                            modifier = Modifier.offset(20.dp, 30.dp).size(100.dp, 50.dp),
                            defaultFill = Color.Red,
                        ) {}
                    }
                }
            }
        }
        waitForIdle()
        val before = assertNotNull(registry.nodes["box"]).stageBounds
        assertEquals(100f, before.width, 0.5f)
        assertEquals(50f, before.height, 0.5f)
        assertEquals(0.5f, registry.effectiveAlphaOf("box"), 1e-6f)
        assertEquals(Color.Red, registry.metadataFor("box")?.defaultFillColor)

        runOnIdle { alpha = 0.2f }
        waitForIdle()
        assertEquals(0.2f, registry.effectiveAlphaOf("box"), 1e-6f, "alpha is read live")

        runOnIdle { drag.offsets["box"] = DpOffset(10.dp, 5.dp) }
        waitForIdle()
        val moved = registry.nodes["box"]!!.stageBounds
        assertEquals(before.left + 10f * density.density, moved.left, 0.5f)
        assertEquals(before.top + 5f * density.density, moved.top, 0.5f)

        runOnIdle { shown = false }
        waitForIdle()
        assertFalse("box" in registry.nodes, "the box leaves the registry with its node")
    }

    /**
     * Measures 200 [EditableBox]es: composition groups and recompose scopes entered while the
     * selection (one box's fill) changes. A measurement, printed with the `[modifier-cost]` prefix.
     */
    @Test
    fun manyEditableBoxesReportTheirCompositionCost() = runComposeUiTest {
        val registry = StageInspectionRegistry()
        var selected by mutableIntStateOf(0)
        val counter = ScopeCounter()
        lateinit var rootData: CompositionData
        setContent {
            val composition = currentComposer.composition
            rootData = currentComposer.compositionData
            DisposableEffect(composition) {
                val handle = composition.setObserver(counter)
                onDispose { handle?.dispose() }
            }
            CompositionLocalProvider(LocalStageInspectionRegistry provides registry) {
                Column(Modifier.provideStageVisibilityAlpha { 1f }) {
                    repeat(BOXES) { i ->
                        EditableBox(
                            elementId = "b$i",
                            modifier = Modifier.size(4.dp),
                            defaultFill = if (i == selected) Color.Red else Color.Blue,
                        ) {}
                    }
                }
            }
        }
        waitForIdle()
        val groups = countGroups(rootData)
        counter.reset()
        val nanos = LongArray(SELECTIONS)
        for (i in 0 until SELECTIONS) {
            val start = System.nanoTime()
            runOnIdle { selected = (selected + 37) % BOXES }
            waitForIdle()
            nanos[i] = System.nanoTime() - start
        }
        nanos.sort()
        val report = buildString {
            appendLine("[modifier-cost] editableBoxes=$BOXES slotTableGroups=$groups")
            appendLine(
                "[modifier-cost] editableBox selectionChanges=$SELECTIONS scopesEntered=${counter.scopesEntered} " +
                    "medianMs=${"%.2f".format(nanos[SELECTIONS / 2] / 1_000_000.0)}",
            )
        }
        print(report)
        assertEquals(BOXES, registry.nodes.size, report)
    }

    private class ScopeCounter : CompositionObserver {
        var scopesEntered = 0
            private set

        fun reset() {
            scopesEntered = 0
        }

        override fun onBeginComposition(composition: ObservableComposition) = Unit

        override fun onScopeEnter(scope: RecomposeScope) {
            scopesEntered++
        }

        override fun onReadInScope(scope: RecomposeScope, value: Any) = Unit

        override fun onScopeExit(scope: RecomposeScope) = Unit

        override fun onEndComposition(composition: ObservableComposition) = Unit

        override fun onScopeInvalidated(scope: RecomposeScope, value: Any?) = Unit

        override fun onScopeDisposed(scope: RecomposeScope) = Unit
    }

    private fun countGroups(data: CompositionData): Int {
        var count = 0
        fun visit(group: CompositionGroup) {
            count++
            group.compositionGroups.forEach(::visit)
        }
        data.compositionGroups.forEach(::visit)
        return count
    }

    private companion object {
        const val BOXES = 200
        const val SELECTIONS = 15
    }
}
