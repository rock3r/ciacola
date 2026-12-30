package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import dev.sebastiano.ciacola.ui.PendingTextEdits
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * A segmented control takes no focus on a click, so a value typed in a field beside it is still unsaved.
 * The click must win: the typed value is saved before it, never after it.
 */
@OptIn(ExperimentalTestApi::class)
class TypedValueThenChoiceTest {
    private val typing = PendingTextEdits()

    private fun ComposeUiTest.show(widthDp: Int = 400, content: @Composable () -> Unit) {
        setKeymapContent {
            CompositionLocalProvider(LocalPendingTextEdits provides typing) {
                CiacolaJewelTheme(isDark = true) { Box(Modifier.size(widthDp.dp, 1400.dp)) { content() } }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.type(field: String, text: String) {
        val node = onNodeWithTag("ciacola-scrub-input-$field", useUnmergedTree = true)
        node.performClick()
        waitForIdle()
        node.performTextReplacement(text)
        waitForIdle()
    }

    /** Clicks the option [tag]. The field then goes away or turns off, and saves what is still typed. */
    private fun ComposeUiTest.choose(tag: String) {
        onNodeWithTag(tag, useUnmergedTree = true).performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.curvesAfter(start: Curve, field: String, text: String, pick: String): List<Curve> {
        var curve by mutableStateOf(start)
        val saved = mutableListOf<Curve>()
        show {
            DocumentTimelineCurveEditor(
                targetKey = "track",
                curve = curve,
                onBeginGesture = {},
                onCommitGesture = {},
                onCancelGesture = {},
                onCurveChanged = { next, _ ->
                    saved += next
                    curve = next
                },
            )
        }
        type(field, text)
        assertEquals(emptyList(), saved, "nothing is saved while typing")
        choose("ciacola-inspector-curve-$pick")
        return saved
    }

    @Test
    fun `a quick curve replaces a spring whose damping was typed and not saved yet`() = runComposeUiTest {
        val spring = Curve.Spring(damping = 0.72, stiffness = 380.0)
        val saved = curvesAfter(spring, field = "spring-damping", text = "0.5", pick = "ease")
        assertEquals(listOf(spring.copy(damping = 0.5), Curve.Preset("easeInOut")), saved)
    }

    @Test
    fun `a quick curve replaces a bezier whose point was typed and not saved yet`() = runComposeUiTest {
        val bezier = Curve.Bezier(0.3, 0.1, 0.6, 0.9)
        val saved = curvesAfter(bezier, field = "bezier-x1", text = "0.2", pick = "linear")
        assertEquals(listOf(bezier.copy(x1 = 0.2), Curve.Preset("linear")), saved)
    }

    @Test
    fun `Auto wins over a start that was typed and not saved yet`() = runComposeUiTest {
        val card = NodeSpec(
            id = "card",
            frame = FrameSpec(100.0, 100.0, 80.0, 40.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect),
            builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 300)),
        )
        val deck = DeckDocument(
            id = "typed-start",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s",
                    beats = listOf(BeatSpec(), BeatSpec(stagger = Stagger(ms = 120, manual = mapOf("card" to 640)))),
                    nodes = listOf(card),
                ),
            ),
        )
        val store = DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        fun manual() = store.document.slides.single().beats[1].stagger?.manual?.get("card")
        show { DocumentMotionStaggerInspector(controller = controller, selection = DocumentTimelineSelection.BeatHeader("s", 1)) }

        type("node-card", "300")
        assertEquals(640, manual(), "nothing is saved while typing")
        choose("ciacola-stagger-delay-mode-card-auto")

        assertNull(manual(), "the start follows the stagger again")
    }

    @Test
    fun `Forever wins over a repeat count that was typed and not saved yet`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        fun loop() = controller.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>().first()
        val loopId = loop().loopId
        controller.selectLoop(loopId)
        controller.setLoopIterations(loopId, 3)
        show { DocumentTimelineRightInspector(controller = controller) }

        type("loop-repeat-count", "5")
        assertEquals(3, loop().effectiveIterations, "nothing is saved while typing")
        choose("ciacola-loop-repeat-forever-$loopId")

        assertNull(loop().effectiveIterations, "the loop repeats forever")

        choose("ciacola-loop-repeat-count-$loopId")
        assertEquals(5, loop().effectiveIterations, "Count returns to the typed count")
    }

    /** Types 400 in the Stagger field of a text that enters word by word with [effect], then picks "Object" in "Deliver by". */
    private fun ComposeUiTest.typeStaggerThenDeliverWhole(effect: String): DocumentTimelineController {
        val words = NodeSpec(
            id = "words",
            frame = FrameSpec(0.0, 0.0, 800.0, 80.0),
            text = TextPayload(RichTextValue.Plain("one two three")),
            builds = listOf(Build.Enter(beat = 1, effect = effect, by = DeliveryBy.Word, stagger = Stagger(ms = 120))),
        )
        val deck = DeckDocument(
            id = "typed-stagger",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(words))),
        )
        val controller = DocumentTimelineController(DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded))
        // As the Studio workspace does.
        controller.onBeforeBuildStepEdit = { typing.flushAll() }
        controller.updatePresentedLocation("s", sceneIndex = 0, beatIndex = 1)
        controller.selectTrack(controller.wordsTrack().trackId)
        show(widthDp = 480) { DocumentTimelineMotionInspector(controller = controller) }
        // A menu would take the focus, and so save the typed value before the choice.
        onNodeWithTag("ciacola-track-by-segments", useUnmergedTree = true).assertExists()

        onNodeWithTag("ciacola-scrub-input-delivery-stagger", useUnmergedTree = true).performScrollTo()
        type("delivery-stagger", "400")
        assertEquals(120, controller.wordsBuild().stagger?.ms, "nothing is saved while typing")
        onNodeWithTag("ciacola-track-by-whole", useUnmergedTree = true).performScrollTo()
        choose("ciacola-track-by-whole")
        assertEquals(DeliveryBy.Whole, controller.wordsBuild().by)
        return controller
    }

    private fun DocumentTimelineController.wordsTrack() =
        snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>().single()

    private fun DocumentTimelineController.wordsBuild() =
        store.document.slides.single().nodes.single().builds.single() as Build.Enter

    @Test
    fun `typing that plays whole keeps its speed after a stagger that was typed and not saved yet`() = runComposeUiTest {
        val controller = typeStaggerThenDeliverWhole("keyboard")
        assertNull(controller.wordsBuild().stagger, "the typing speed sets the gaps again")

        runOnIdle { controller.store.undo() }
        assertEquals(DeliveryBy.Word, controller.wordsBuild().by, "the choice is the last undo step")
        assertEquals(400, controller.wordsBuild().stagger?.ms, "the typed value was saved before it")
    }

    @Test
    fun `another effect that plays whole keeps a stagger that was typed and not saved yet`() = runComposeUiTest {
        val controller = typeStaggerThenDeliverWhole("dissolve")
        assertEquals(Stagger(ms = 400), controller.wordsBuild().stagger, "the gap waits for the next pieces")
    }
}
