package dev.sebastiano.ciacola.inspector.lint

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
}
