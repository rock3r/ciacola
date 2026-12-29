package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A morph phase time goes to the text change it was typed for. A click in a detached timeline selects
 * another text change and leaves the focus in the main window's field, and two text changes have the
 * same phase times until someone edits them.
 */
@OptIn(ExperimentalTestApi::class)
class TextMorphPhaseTargetTest {
    private fun text(id: String, y: Double) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 0.0, y = y, w = 900.0, h = 100.0),
        text = TextPayload(RichTextValue.Plain("It is just alpha"), morph = TextMorphSpec(by = MorphBy.Word)),
        builds = listOf(
            Build.Change(
                beat = 1,
                set = buildJsonObject { put("text", buildJsonObject { put("value", "It is not alpha") }) },
                durationMs = 600,
            ),
        ),
    )

    private val controller = DocumentTimelineController(
        store = DeckDocumentStore(
            DeckDocument(
                id = "morph-targets",
                defaultTheme = "dark",
                themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
                slides = listOf(
                    SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(text("one", 0.0), text("two", 300.0))),
                ),
            ),
            initialLoad = DeckLoadState.Loaded,
        ),
    )

    private fun trackId(nodeId: String) = controller.snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
        .single { it.nodeId == nodeId }
        .trackId

    /** The Enter duration that the text change of [nodeId] sets itself. */
    private fun enterMs(nodeId: String): Int? {
        val change = controller.store.document.slides.single().nodes.single { it.id == nodeId }.builds.single() as Build.Change
        return change.morph?.phases?.enter?.durationMs
    }

    private fun ComposeUiTest.field() = onNodeWithTag("ciacola-scrub-input-text-morph-phase-enter-duration", useUnmergedTree = true)

    private fun ComposeUiTest.shown() = field().fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun ComposeUiTest.type(text: String) {
        field().performClick()
        waitForIdle()
        field().performTextReplacement(text)
        waitForIdle()
    }

    @Test
    fun `a phase time goes to the text change that is selected when it is typed`() = runComposeUiTest {
        controller.selectTrack(trackId("one"))
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Column(Modifier.size(380.dp, 2400.dp)) { DocumentTimelineRightInspector(controller = controller) }
            }
        }
        waitForIdle()
        val planned = shown()
        type("710")
        assertNull(enterMs("one"), "nothing is saved while typing")

        runOnIdle { controller.selectTrack(trackId("two")) }
        waitForIdle()
        assertEquals(planned, shown(), "the field shows the time of the second text")
        assertEquals(710, enterMs("one"))
        assertNull(enterMs("two"))

        type("820")
        field().performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(820, enterMs("two"))
        assertEquals(710, enterMs("one"))
    }
}
