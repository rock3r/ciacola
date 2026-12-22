package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.element.ScopeCounter
import dev.sebastiano.ciacola.inspector.element.setKeymapContent
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * A drag on a Timeline bar edits the document on every pointer move. The issue badges on the stage
 * show none of the timing, so they must not recompose for it, and must still follow what they show.
 */
@OptIn(ExperimentalTestApi::class)
class StageIssueBadgesDragTest {

    private fun text(id: String, value: String, x: Double, y: Double, color: String = "#F8FAFC") = NodeSpec(
        id = id,
        frame = FrameSpec(x = x, y = y, w = 400.0, h = 80.0),
        text = TextPayload(value = RichTextValue.Plain(value), color = color, size = 40.0),
    )

    private fun doc() = DeckDocument(
        id = "badges-drag",
        title = "Badges drag",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                background = Fill.Solid("#111827"),
                beats = List(2) { BeatSpec() },
                nodes = listOf(
                    text("dim", "Barely visible", x = 200.0, y = 400.0, color = "#111827"),
                    text("edge", "Off the edge", x = 1800.0, y = 900.0),
                    text("line", "Arrives later", x = 200.0, y = 200.0)
                        .copy(builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 300))),
                ),
            ),
            SlideSpec(
                id = "s2",
                background = Fill.Solid("#111827"),
                nodes = listOf(text("faint", "Hard to see", x = 200.0, y = 400.0, color = "#111827")),
            ),
        ),
    )

    private val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
    private val controller = DocumentDeckLintController(store)
    private val counter = ScopeCounter()
    private var slideId by mutableStateOf("s1")

    private fun ComposeUiTest.showBadges() {
        check(0)
        setKeymapContent {
            counter.Attach()
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    DocumentDeckLintStageOverlay(
                        controller = controller,
                        activeSlideId = slideId,
                        activeBeatIndex = 0,
                        isInspectionVisible = true,
                        stageFormatSize = IntSize(1920, 1080),
                    )
                }
            }
        }
        waitForIdle()
    }

    private fun check(slideIndex: Int) = runBlocking { controller.lintSlideNow(slideIndex = slideIndex, themeNames = listOf("dark")) }

    private fun badge(nodeId: String, code: String): String =
        "ciacola-lint-stage-tag-" + controller.issues.first { it.nodeId == nodeId && it.code == code }.id

    private fun editNode(id: String, change: (NodeSpec) -> NodeSpec) = store.edit("Edit $id") { d ->
        d.copy(slides = d.slides.map { s -> s.copy(nodes = s.nodes.map { if (it.id == id) change(it) else it }) })
    }

    @Test
    fun `dragging a build's bar recomposes no stage badge`() = runComposeUiTest {
        showBadges()
        onNodeWithTag(badge("dim", "LOW_CONTRAST"), useUnmergedTree = true).assertExists()
        val scopesBefore = counter.scopes.get()

        val drag = checkNotNull(store.begin("Move build start"))
        repeat(MOVES) { move ->
            runOnIdle {
                drag.update { d ->
                    val slide = d.slides[0]
                    val beats = listOf(slide.beats[0], BeatSpec(stagger = Stagger(manual = mapOf("line" to 20 * (move + 1)))))
                    d.copy(slides = listOf(slide.copy(beats = beats)) + d.slides.drop(1))
                }
            }
            waitForIdle()
        }
        runOnIdle { drag.commit() }
        waitForIdle()

        val badges = counter.scopes.get() - scopesBefore
        println("Stage badges over $MOVES moves of a build's bar: $badges scopes")
        // Compose still enters one scope per edit, to check that the sentences are equal. It runs none of
        // its content: that would enter a scope for each badge too.
        assertTrue(badges <= MOVES + 1, "$badges scopes entered for $MOVES moves and a commit")
    }

    @Test
    fun `the stage badges follow the issues, the element's name and place, and the slide`() = runComposeUiTest {
        showBadges()
        val dim = badge("dim", "LOW_CONTRAST")

        runOnIdle { editNode("dim") { it.copy(text = it.text?.copy(value = RichTextValue.Plain("Now renamed"))) } }
        onNodeWithTag(dim, useUnmergedTree = true).assertContentDescriptionContains("Now renamed", substring = true)

        val before = onNodeWithTag(badge("edge", "STAGE_OUT_OF_BOUNDS"), useUnmergedTree = true).getBoundsInRoot()
        runOnIdle { editNode("edge") { it.copy(frame = it.frame?.copy(y = 300.0)) } }
        check(0)
        waitForIdle()
        val after = onNodeWithTag(badge("edge", "STAGE_OUT_OF_BOUNDS"), useUnmergedTree = true).getBoundsInRoot()
        // 600 stage units up, on a stage drawn at half size.
        assertEquals(before.top - 300.dp, after.top, "the badge moved with its element")

        runOnIdle { editNode("dim") { it.copy(text = it.text?.copy(color = "#F8FAFC")) } }
        check(0)
        waitForIdle()
        onNodeWithTag(dim, useUnmergedTree = true).assertDoesNotExist()

        check(1)
        val faint = badge("faint", "LOW_CONTRAST")
        onNodeWithTag(faint, useUnmergedTree = true).assertDoesNotExist()
        runOnIdle { slideId = "s2" }
        onNodeWithTag(faint, useUnmergedTree = true).assertExists()
    }

    private companion object {
        const val MOVES = 8
    }
}
