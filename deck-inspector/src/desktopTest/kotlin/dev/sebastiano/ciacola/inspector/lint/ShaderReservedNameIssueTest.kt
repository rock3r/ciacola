package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** A user shader that declares a Metal reserved word shows up as a warning in the Issues panel. */
@OptIn(ExperimentalTestApi::class)
class ShaderReservedNameIssueTest {

    private val specimens = deckSpecimens {
        specimen("sample.stripes", label = "Stripes") {
            sksl(
                """
                float stripe(float x) {
                    float thread = fract(x * 8.0);
                    return step(0.5, thread);
                }
                half4 main(float2 p) { return half4(half(stripe(p.x / 400.0)), 0.3, 0.6, 1.0); }
                """.trimIndent(),
            )
            content { Box(Modifier.fillMaxSize()) }
        }
    }

    private val deck = DeckDocument(
        id = "shader-sample",
        title = "Shader sample",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("canvas" to "#111827", "ink" to "#F8FAFC"))),
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "Stripes",
                background = Fill.Solid("#111827"),
                nodes = listOf(
                    NodeSpec(
                        id = "stripes",
                        frame = FrameSpec(x = 200.0, y = 200.0, w = 800.0, h = 400.0),
                        specimen = SpecimenPayload(ref = "sample.stripes"),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun `the Issues panel lists the reserved word as a warning`() = runComposeUiTest {
        val store = DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded, specimens = specimens)
        val controller = DocumentDeckLintController(store, specimens)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_100.dp, 320.dp)) {
                    DocumentDeckLintPanel(controller = controller, autoAuditCurrentSlide = false)
                }
            }
        }
        runBlocking { controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark")) }
        waitForIdle()
        val issue = controller.issues.single { it.code == "SKSL_METAL_RESERVED_NAME" }
        assertEquals(LintSeverity.Warning, issue.severity)
        val sentence = plainLintSentence(issue, deck)
        assertTrue(sentence.startsWith("Rename the shader local variable 'thread' (line 2), for example to 'threadValue'."), sentence)
        assertTrue("reserved word in Metal" in sentence, sentence)
        onNodeWithText("Rename the shader local variable 'thread'", substring = true, useUnmergedTree = true).assertExists()
    }

    /** Saves the Issues panel with the warning when `CIACOLA_SHOTS_DIR` is set (evidence only). */
    @Test
    fun `save shader warning screenshots`() {
        val dir = System.getenv("CIACOLA_SHOTS_DIR")?.let(::File) ?: return
        dir.mkdirs()
        for (dark in listOf(true, false)) runComposeUiTest {
            val store = DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded, specimens = specimens)
            val controller = DocumentDeckLintController(store, specimens)
            setContent {
                CiacolaJewelTheme(isDark = dark) {
                    Box(Modifier.size(1_000.dp, 220.dp)) {
                        DocumentDeckLintPanel(controller = controller, autoAuditCurrentSlide = false)
                    }
                }
            }
            runBlocking { controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark")) }
            waitForIdle()
            val theme = if (dark) "dark" else "light"
            ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", File(dir, "issues-shader-reserved-word-$theme.png"))
        }
    }
}
