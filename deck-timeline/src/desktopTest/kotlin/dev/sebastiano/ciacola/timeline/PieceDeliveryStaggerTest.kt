package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.StaggerOrder
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A build delivered by paragraph, word or character edits its own piece stagger in the Animate pane. */
@OptIn(ExperimentalTestApi::class)
class PieceDeliveryStaggerTest {

    /** The fixture deck with its prose line delivered by word, like a Fade move by word. */
    private fun wordDeliveryDeck(stagger: Stagger? = null): DeckDocument {
        val doc = TimelineFixtures.deck()
        return doc.copy(
            slides = doc.slides.map { slide ->
                slide.copy(
                    nodes = slide.nodes.map { node ->
                        if (node.id != "s1:prose") {
                            node
                        } else {
                            node.copy(
                                builds = listOf(
                                    Build.Enter(
                                        beat = 1,
                                        effect = "fadeMove",
                                        durationMs = 300,
                                        by = DeliveryBy.Word,
                                        stagger = stagger,
                                    ),
                                ),
                            )
                        }
                    },
                )
            },
        )
    }

    private fun DocumentTimelineController.prose(): Build.Enter =
        assertIs(store.document.slides.first { it.id == "s001" }.nodes.first { it.id == "s1:prose" }.builds.single())

    private fun DocumentTimelineController.proseTrack(): DocumentTimelineTrackRef.SlideBuildTrack =
        snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.slideId == "s001" && it.nodeId == "s1:prose" }

    private fun ComposeUiTest.showProse(doc: DeckDocument = wordDeliveryDeck()): DocumentTimelineController {
        val controller = TimelineFixtures.controller(doc)
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selectTrack(controller.proseTrack().trackId)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 700.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        return controller
    }

    @Test
    fun `the summary names the delivery unit and the cascade`() {
        assertEquals("9 words · together", deliverySummaryLabel(9, DeliveryBy.Word, null))
        assertEquals("9 words · 40ms cascade", deliverySummaryLabel(9, DeliveryBy.Word, Stagger(ms = 40)))
        assertEquals("1 character · together", deliverySummaryLabel(1, DeliveryBy.Character, Stagger()))
        assertEquals("2 paragraphs · 15ms cascade", deliverySummaryLabel(2, DeliveryBy.Paragraph, Stagger(ms = 15)))
        assertEquals("3 elements · together", deliverySummaryLabel(3, DeliveryBy.Child, null))
    }

    @Test
    fun `chart and table pieces without a stagger play one after another`() {
        assertEquals("5 rows · one after another", deliverySummaryLabel(5, DeliveryBy.Row, null))
        assertEquals("4 series · one after another", deliverySummaryLabel(4, DeliveryBy.Series, Stagger(reverse = true)))
        assertEquals("5 rows · 40ms cascade", deliverySummaryLabel(5, DeliveryBy.Row, Stagger(ms = 40)))
    }

    @Test
    fun `only a build delivered in pieces counts as a piece delivery build`() {
        val byWord = TimelineFixtures.controller(wordDeliveryDeck())
        byWord.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        assertNotNull(byWord.pieceDeliveryBuild(byWord.proseTrack()))

        val whole = TimelineFixtures.controller()
        whole.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        assertNull(whole.pieceDeliveryBuild(whole.proseTrack()), "a whole-object build has no pieces to stagger")
    }

    @Test
    fun `typing a stagger sets the build's stagger in one undo step and updates the summary`() = runComposeUiTest {
        val controller = showProse()
        val words = controller.fragmentSlotsFor(controller.proseTrack()).size
        onNodeWithTag("ciacola-delivery-stagger-controls", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        onNodeWithTag("ciacola-fragment-summary", useUnmergedTree = true).assertTextEquals("$words words · together")

        val field = onNodeWithTag("ciacola-scrub-input-delivery-stagger", useUnmergedTree = true)
        field.performScrollTo()
        field.performClick()
        field.performTextReplacement("40")
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()

        assertEquals(40, controller.prose().stagger?.ms)
        onNodeWithTag("ciacola-fragment-summary", useUnmergedTree = true).assertTextEquals("$words words · 40ms cascade")

        runOnIdle { controller.store.undo() }
        waitForIdle()
        assertEquals(0, controller.prose().stagger?.ms ?: 0, "one undo step restores the stagger")
        onNodeWithTag("ciacola-fragment-summary", useUnmergedTree = true).assertTextEquals("$words words · together")
    }

    @Test
    fun `dragging the Stagger label scrubs the build's stagger in one undo step`() = runComposeUiTest {
        val controller = showProse()
        val undoDepth = controller.store.undoHistoryLabels().size
        onNodeWithTag("ciacola-scrub-label-delivery-stagger", useUnmergedTree = true).performScrollTo().performMouseInput {
            moveTo(center)
            press()
            advanceEventTime(50)
            repeat(4) {
                moveBy(Offset(20f, 0f))
                advanceEventTime(30)
            }
            release()
        }
        waitForIdle()
        val ms = controller.prose().stagger?.ms ?: 0
        assertTrue(ms > 0, "the drag raised the stagger, was $ms")
        assertEquals(undoDepth + 1, controller.store.undoHistoryLabels().size, "the whole drag is one undo step")
    }

    @Test
    fun `order and reverse edit the build's stagger`() = runComposeUiTest {
        val controller = showProse()
        onNodeWithTag("ciacola-delivery-order-${StaggerOrder.ReadingOrder.name}", useUnmergedTree = true).performScrollTo().performClick()
        waitForIdle()
        assertEquals(StaggerOrder.ReadingOrder, controller.prose().stagger?.order)
        onNodeWithTag("ciacola-delivery-stagger-reverse", useUnmergedTree = true).performScrollTo().performClick()
        waitForIdle()
        assertEquals(true, controller.prose().stagger?.reverse)
    }

    @Test
    fun `manual piece offsets survive a stagger change and can still be reset`() = runComposeUiTest {
        val controller = showProse()
        val first = controller.fragmentSlotsFor(controller.proseTrack()).first().address
        runOnIdle { controller.setFragmentManualDelay(controller.proseTrack(), first, 120) }
        waitForIdle()
        onNodeWithTag("ciacola-fragment-reset-all", useUnmergedTree = true).performScrollTo().assertIsDisplayed()

        val field = onNodeWithTag("ciacola-scrub-input-delivery-stagger", useUnmergedTree = true)
        field.performScrollTo()
        field.performClick()
        field.performTextReplacement("25")
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()

        val stagger = assertNotNull(controller.prose().stagger)
        assertEquals(25, stagger.ms)
        assertEquals(mapOf(first to 120), stagger.manual, "a manual bar keeps its own offset")

        onNodeWithTag("ciacola-fragment-reset-all", useUnmergedTree = true).performScrollTo().performClick()
        waitForIdle()
        assertTrue(controller.prose().stagger?.manual.orEmpty().isEmpty(), "Reset clears the manual offsets")
        assertEquals(25, controller.prose().stagger?.ms, "and keeps the stagger")
    }

    @Test
    fun `only text offers fragment bars`() = runComposeUiTest {
        val doc = TimelineFixtures.deck().let { doc ->
            val list = NodeSpec(
                id = "list",
                frame = FrameSpec(0.0, 0.0, 400.0, 200.0),
                stack = ContainerPayload(
                    children = listOf("one", "two").map { NodeSpec(id = it, text = TextPayload(value = RichTextValue.Plain(it))) },
                ),
                builds = listOf(Build.Enter(beat = 1, effect = "rise", by = DeliveryBy.Child)),
            )
            doc.copy(slides = doc.slides.map { if (it.id == "s001") it.copy(nodes = it.nodes + list) else it })
        }
        val controller = TimelineFixtures.controller(doc)
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        val listTrack = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.nodeId == "list" }
        controller.selectTrack(listTrack.trackId)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 700.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-fragment-summary", useUnmergedTree = true).assertTextEquals("2 elements · together")
        onNodeWithTag("ciacola-fragment-toggle-subrows", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText("Text fragments", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText("Pieces", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `table cells offer a stagger and a reverse but no order`() = runComposeUiTest {
        val doc = TimelineFixtures.deck().let { doc ->
            val table = NodeSpec(
                id = "table",
                frame = FrameSpec(0.0, 0.0, 400.0, 200.0),
                table = TablePayload(rows = listOf(listOf("a", "b"), listOf("c", "d"))),
                builds = listOf(Build.Enter(beat = 1, effect = "rise", by = DeliveryBy.Cell)),
            )
            doc.copy(slides = doc.slides.map { if (it.id == "s001") it.copy(nodes = it.nodes + table) else it })
        }
        val controller = TimelineFixtures.controller(doc)
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selectTrack(
            controller.snapshot.trackRefsByTrackId.values
                .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                .single { it.nodeId == "table" }
                .trackId,
        )
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 700.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-scrub-input-delivery-stagger", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-delivery-stagger-reverse", useUnmergedTree = true).assertExists()
        onNodeWithText("Order", useUnmergedTree = true).assertDoesNotExist()
        for (order in StaggerOrder.entries) {
            onNodeWithTag("ciacola-delivery-order-${order.name}", useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun `text delivered by word offers its fragment bars`() = runComposeUiTest {
        val controller = showProse()
        onNodeWithTag("ciacola-fragment-toggle-subrows", useUnmergedTree = true).performScrollTo().performClick()
        waitForIdle()
        assertEquals(controller.proseTrack().trackId, controller.expandedTextTrackId)
    }
}
