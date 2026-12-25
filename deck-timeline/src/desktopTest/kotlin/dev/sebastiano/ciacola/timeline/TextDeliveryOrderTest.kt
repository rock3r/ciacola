package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.StaggerOrder
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The Order control offers only the orders that do something for the pieces of the selected animation. */
@OptIn(ExperimentalTestApi::class)
class TextDeliveryOrderTest {

    private val oneLine = "one two three"
    private val twoLines = "one two\nthree four"

    private fun deck(vararg slides: SlideSpec) = DeckDocument(
        id = "orders",
        title = "Orders",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = slides.toList(),
    )

    private fun slide(vararg nodes: NodeSpec) = SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList())

    private fun text(id: String, value: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 100.0, y = 100.0, w = 900.0, h = 200.0),
        text = TextPayload(RichTextValue.Plain(value)),
        builds = builds.toList(),
    )

    private fun delivered(value: String, by: DeliveryBy, order: StaggerOrder = StaggerOrder.Document, ms: Int = 100) =
        deck(slide(text("title", value, Build.Enter(beat = 1, effect = "dissolve", by = by, stagger = Stagger(ms = ms, order = order)))))

    private fun morphed(from: String, to: String, order: StaggerOrder = StaggerOrder.Document) = deck(
        slide(
            text(
                "title",
                from,
                Build.Change(
                    beat = 1,
                    set = buildJsonObject { put("text", buildJsonObject { put("value", to) }) },
                    durationMs = 600,
                    morph = TextMorphSpec(by = MorphBy.Word, stagger = Stagger(ms = 100, order = order)),
                ),
            ),
        ),
    )

    private fun ComposeUiTest.show(doc: DeckDocument, pick: (DocumentTimelineTrackRef) -> Boolean): DocumentTimelineController {
        val controller = TimelineFixtures.controller(doc)
        controller.updatePresentedLocation("s", sceneIndex = 0, beatIndex = 1)
        controller.selectTrack(controller.snapshot.trackRefsByTrackId.values.single(pick).trackId)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 700.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        return controller
    }

    private fun ComposeUiTest.showBuild(doc: DeckDocument): DocumentTimelineController =
        show(doc) { it is DocumentTimelineTrackRef.SlideBuildTrack && it.nodeId == "title" }

    private fun ComposeUiTest.assertOffered(prefix: String, vararg orders: StaggerOrder) {
        val shown = StaggerOrder.entries.filter {
            onAllNodesWithTag("ciacola-$prefix-order-${it.name}", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(orders.toList(), shown)
    }

    private fun ComposeUiTest.assertPicked(prefix: String, order: StaggerOrder) {
        onNode(isSelected() and hasAnyDescendant(hasTestTag("ciacola-$prefix-order-${order.name}")), useUnmergedTree = true).assertExists()
    }

    private fun ComposeUiTest.pick(prefix: String, order: StaggerOrder) {
        onNodeWithTag("ciacola-$prefix-order-${order.name}", useUnmergedTree = true).performScrollTo().assertIsDisplayed().performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.assertSummary(expected: String) {
        onNodeWithTag("ciacola-fragment-summary", useUnmergedTree = true).assertTextEquals(expected)
    }

    private fun DocumentTimelineController.enterOrder(): StaggerOrder? =
        (store.document.slides.first().nodes.single().builds.single() as Build.Enter).stagger?.order

    private fun DocumentTimelineController.titlePieces() =
        fragmentSlotsFor(snapshot.trackRefsByTrackId.values.single { it is DocumentTimelineTrackRef.SlideBuildTrack && it.nodeId == "title" })

    private val textOrders = arrayOf(StaggerOrder.Document, StaggerOrder.TopToBottom, StaggerOrder.ReadingOrder)

    @Test
    fun `text delivered by word has no From Left`() = runComposeUiTest {
        showBuild(delivered(twoLines, DeliveryBy.Word))
        assertOffered("delivery", *textOrders)
    }

    @Test
    fun `text delivered by character has no From Left`() = runComposeUiTest {
        showBuild(delivered(twoLines, DeliveryBy.Character))
        assertOffered("delivery", *textOrders)
    }

    @Test
    fun `text delivered by paragraph has no From Left and can use From Top`() = runComposeUiTest {
        val controller = showBuild(delivered(twoLines, DeliveryBy.Paragraph))
        assertOffered("delivery", *textOrders)
        pick("delivery", StaggerOrder.TopToBottom)
        assertEquals(StaggerOrder.TopToBottom, controller.enterOrder())
        assertSummary("2 paragraphs · 100ms cascade")
    }

    @Test
    fun `a text morph on a Build Step has no From Left`() = runComposeUiTest {
        showBuild(morphed(twoLines, "one two\nthree five"))
        assertOffered("text-morph", *textOrders)
    }

    @Test
    fun `a stored From Left stays in sight until another order is picked`() = runComposeUiTest {
        val doc = delivered(twoLines, DeliveryBy.Word, StaggerOrder.LeftToRight)
        val controller = showBuild(doc)
        assertOffered("delivery", *StaggerOrder.entries.toTypedArray())
        assertPicked("delivery", StaggerOrder.LeftToRight)
        assertEquals(doc, controller.store.document, "showing it changes nothing")

        pick("delivery", StaggerOrder.ReadingOrder)
        assertEquals(StaggerOrder.ReadingOrder, controller.enterOrder())
        assertOffered("delivery", *textOrders)
    }

    @Test
    fun `From Left kept from another unit is in sight after a change to Word`() = runComposeUiTest {
        val controller = showBuild(delivered(twoLines, DeliveryBy.Whole, StaggerOrder.LeftToRight))
        if (onAllNodesWithTag("ciacola-track-by-word", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()) {
            onNodeWithTag("ciacola-track-by-menu", useUnmergedTree = true).performScrollTo().assertIsDisplayed().performClick()
            waitForIdle()
        } else {
            onNodeWithTag("ciacola-track-by-word", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        }
        onNodeWithTag("ciacola-track-by-word", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(StaggerOrder.LeftToRight, controller.enterOrder())
        assertPicked("delivery", StaggerOrder.LeftToRight)
    }

    @Test
    fun `From Top cannot be picked for words with no line break`() = runComposeUiTest {
        val controller = showBuild(delivered(oneLine, DeliveryBy.Word))
        assertOffered("delivery", *textOrders)
        pick("delivery", StaggerOrder.TopToBottom)
        assertEquals(StaggerOrder.Document, controller.enterOrder())
    }

    @Test
    fun `the faded From Top says why in its tooltip`() = runComposeUiTest {
        showBuild(delivered(oneLine, DeliveryBy.Word))
        val fromTop = onNodeWithTag("ciacola-delivery-order-TopToBottom", useUnmergedTree = true)
        fromTop.performScrollTo().assertIsDisplayed()
        fromTop.performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(2_000)
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("No line break between the pieces", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun `From Top can be picked for words on two lines`() = runComposeUiTest {
        val controller = showBuild(delivered(twoLines, DeliveryBy.Word))
        pick("delivery", StaggerOrder.TopToBottom)
        assertEquals(StaggerOrder.TopToBottom, controller.enterOrder())
        assertSummary("4 words · 100ms cascade")
    }

    @Test
    fun `a stored From Top with no line break stays in sight and the summary says together`() = runComposeUiTest {
        val controller = showBuild(delivered(oneLine, DeliveryBy.Word, StaggerOrder.TopToBottom))
        val starts = controller.titlePieces().map { it.startMs }
        assertEquals(listOf(0, 0, 0), starts, "this is how the planner plays it")
        assertPicked("delivery", StaggerOrder.TopToBottom)
        assertSummary("3 words · together")

        pick("delivery", StaggerOrder.Document)
        assertSummary("3 words · 100ms cascade")
    }

    @Test
    fun `From Top follows the text the build plays on, not the first one`() = runComposeUiTest {
        // A change on the same Build Step, before the emphasis, gives the text its second line.
        val change = Build.Change(beat = 1, set = buildJsonObject { put("text", buildJsonObject { put("value", twoLines) }) })
        val pulse = Build.Emphasis(beat = 1, effect = "pulse", by = DeliveryBy.Word, stagger = Stagger(ms = 100, order = StaggerOrder.TopToBottom))
        show(deck(slide(text("title", oneLine, change, pulse)))) {
            it is DocumentTimelineTrackRef.SlideBuildTrack && it.buildIndex == 1
        }
        assertSummary("4 words · 100ms cascade")
    }

    @Test
    fun `a one-line morph with From Top says together`() = runComposeUiTest {
        val controller = showBuild(morphed(oneLine, "one two four", StaggerOrder.TopToBottom))
        val pieces = controller.titlePieces().size
        assertPicked("text-morph", StaggerOrder.TopToBottom)
        assertSummary("$pieces words · together")
    }

    @Test
    fun `a Magic Move text has no From Left and no useless From Top`() = runComposeUiTest {
        val first = slide(text("title", oneLine)).copy(
            transition = TransitionSpec(
                type = TransitionType.MagicMove,
                durationMs = 600,
                text = mapOf("title" to TextMorphSpec(by = MorphBy.Word, stagger = Stagger(ms = 100))),
            ),
        )
        val second = SlideSpec(id = "t", beats = listOf(BeatSpec()), nodes = listOf(text("title", "one two four")))
        val controller = show(deck(first, second)) { it is DocumentTimelineTrackRef.TransitionTrackBar && it.nodeId == "title" }
        assertOffered("text-morph", *textOrders)
        pick("text-morph", StaggerOrder.TopToBottom)
        assertEquals(StaggerOrder.Document, controller.store.document.slides.first().transition?.text?.get("title")?.stagger?.order)
    }

    @Test
    fun `the children of a container keep all orders`() = runComposeUiTest {
        val list = NodeSpec(
            id = "title",
            frame = FrameSpec(0.0, 0.0, 400.0, 200.0),
            stack = ContainerPayload(children = listOf("a", "b").map { NodeSpec(id = it, text = TextPayload(RichTextValue.Plain(it))) }),
            builds = listOf(Build.Enter(beat = 1, effect = "rise", by = DeliveryBy.Child, stagger = Stagger(ms = 100))),
        )
        val controller = showBuild(deck(slide(list)))
        assertOffered("delivery", *StaggerOrder.entries.toTypedArray())
        for (order in listOf(StaggerOrder.LeftToRight, StaggerOrder.TopToBottom)) {
            pick("delivery", order)
            assertEquals(order, controller.enterOrder())
        }
    }
}
