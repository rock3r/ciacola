package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.observeReads
import dev.bnorm.storyboard.easel.export.OffscreenSceneThread
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import java.awt.EventQueue
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LintBackdropSceneHostTest {

    private fun deck(background: String) = DeckDocument(
        id = "shared-scene-deck",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(
                id = "slide",
                background = Fill.Solid(background),
                nodes = listOf(
                    NodeSpec(
                        id = "caption",
                        frame = FrameSpec(180.0, 180.0, 640.0, 120.0),
                        text = TextPayload(value = RichTextValue.Plain("Caption"), color = "#FFFFFF", size = 44.0),
                    ),
                ),
            ),
        ),
    )

    private fun DocumentDeckLintBackdropRenderer.render(document: DeckDocument): RealSlideRenderResult =
        assertNotNull(renderRealSlideBackdropBuffer(document, document.slides.single(), 0, "dark", null, null))

    private fun pixels(result: RealSlideRenderResult) =
        IntArray(LINT_AUDIT_WIDTH * LINT_AUDIT_HEIGHT) { i -> result.buffer.getArgb(i % LINT_AUDIT_WIDTH, i / LINT_AUDIT_WIDTH) }

    @Test
    fun `renderers of different engines share one scene and render the same pixels as a new scene`() {
        closeSharedDeckCheckScenes()
        val created = LintBackdropSceneHost.scenesCreated
        val first = DocumentDeckLintBackdropRenderer(DeckSpecimenRegistry.Empty)
        val red = first.use { pixels(it.render(deck("#C02020"))) }
        DocumentDeckLintBackdropRenderer(DeckSpecimenRegistry.Empty).use { second ->
            pixels(second.render(deck("#2040C0")))
            val redAgain = second.render(deck("#C02020"))
            assertEquals(created + 1, LintBackdropSceneHost.scenesCreated, "the second engine uses the first engine's scene")
            assertTrue(red.contentEquals(pixels(redAgain)), "a reused scene renders what a new scene renders")
            assertTrue(redAgain.glyphBoundsByNodeId.containsKey("caption"), "glyph bounds come from the shared scene too")
        }
        assertEquals(LINT_AUDIT_WIDTH.toLong() * LINT_AUDIT_HEIGHT * 4L, LintBackdropSceneHost.estimatedBytes())

        closeSharedDeckCheckScenes()
        assertEquals(0L, LintBackdropSceneHost.estimatedBytes(), "closing frees the shared surface")
        DocumentDeckLintBackdropRenderer(DeckSpecimenRegistry.Empty).use { third ->
            assertTrue(red.contentEquals(pixels(third.render(deck("#C02020")))))
        }
        assertEquals(created + 2, LintBackdropSceneHost.scenesCreated, "a check after closing creates a new scene")
        closeSharedDeckCheckScenes()
    }

    @Test
    fun `shared scenes refuse calls from other threads than the AWT event thread`() {
        val spec = LintBackdropSceneHost.SceneSpec(8, 8, 1f)
        assertFailsWith<IllegalStateException> { LintBackdropSceneHost.withScene(spec, content = {}) { } }
        // A failed render closes its scene, so the next call starts from a new one.
        val created = LintBackdropSceneHost.scenesCreated
        runCatching { OffscreenSceneThread.invokeAndWait { LintBackdropSceneHost.withScene(spec, content = {}) { error("render failed") } } }
        OffscreenSceneThread.invokeAndWait { LintBackdropSceneHost.withScene(spec, content = {}) { } }
        assertEquals(created + 2, LintBackdropSceneHost.scenesCreated)
        closeSharedDeckCheckScenes()
    }

    /** Observes [state] like a modifier of a slide does, and records whether it hears of a change on the event thread. */
    private class ReadProbe(var state: State<Int>, var heardOnEventThread: MutableList<Boolean>) :
        Modifier.Node(), ObserverModifierNode {
        override fun onAttach() {
            observeReads { state.value }
        }

        override fun onObservedReadsChanged() {
            heardOnEventThread += EventQueue.isDispatchThread()
        }
    }

    private data class ReadProbeElement(val state: State<Int>, val heardOnEventThread: MutableList<Boolean>) :
        ModifierNodeElement<ReadProbe>() {
        override fun create() = ReadProbe(state, heardOnEventThread)

        override fun update(node: ReadProbe) {
            node.state = state
            node.heardOnEventThread = heardOnEventThread
        }
    }

    @Test
    fun `a state that a background thread changes invalidates a shared scene on the event thread`() {
        closeSharedDeckCheckScenes()
        val state = mutableIntStateOf(0)
        val heard = CopyOnWriteArrayList<Boolean>()
        try {
            OffscreenSceneThread.invokeAndWait {
                LintBackdropSceneHost.withScene(
                    LintBackdropSceneHost.SceneSpec(8, 8, 1f),
                    content = { Box(Modifier.fillMaxSize().then(ReadProbeElement(state, heard))) },
                ) { it.render(0L).close() }
            }
            // This test thread is not the event thread, like the threads that save and reload a deck.
            Snapshot.withMutableSnapshot { state.intValue++ }
            // Work that was posted to the event thread before this call has run when it returns.
            OffscreenSceneThread.invokeAndWait { }
            assertEquals(listOf(true), heard.toList())
        } finally {
            closeSharedDeckCheckScenes()
        }
    }
}
