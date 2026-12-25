package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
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
import dev.sebastiano.ciacola.document.MagicMoveElementSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The Animate pane's motion controls show what plays, and each edit writes what the control says. */
@OptIn(ExperimentalTestApi::class)
class MotionInspectorEditsTest {

    private fun deck(vararg slides: SlideSpec) = DeckDocument(
        id = "motion-edits",
        title = "Motion edits",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = slides.toList(),
    )

    private fun controller(doc: DeckDocument) =
        DocumentTimelineController(store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))

    private fun words(id: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(0.0, 0.0, 800.0, 80.0),
        text = TextPayload(RichTextValue.Plain("one two three")),
        builds = builds.toList(),
    )

    private fun box(id: String, x: Double, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(x, 100.0, 80.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = builds.toList(),
    )

    /** One slide whose nodes play on step 1. */
    private fun stepSlide(vararg nodes: NodeSpec, stagger: Stagger? = null) =
        SlideSpec(id = "a", beats = listOf(BeatSpec(), BeatSpec(stagger = stagger)), nodes = nodes.toList())

    private fun wordsEnter(stagger: Stagger, durationMs: Int? = 300) =
        Build.Enter(beat = 1, effect = "fadeMove", durationMs = durationMs, by = DeliveryBy.Word, stagger = stagger)

    private fun DocumentTimelineController.build(nodeId: String) = snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
        .single { it.nodeId == nodeId }

    private fun DocumentTimelineController.bar(nodeId: String, kind: TrackKind) = snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
        .single { it.nodeId == nodeId && it.trackPlan.kind == kind }

    private fun DocumentTimelineController.enterStagger(nodeId: String) =
        (store.document.slides[0].nodes.single { it.id == nodeId }.builds.single() as Build.Enter).stagger

    private fun ComposeUiTest.show(controller: DocumentTimelineController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 1400.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.enter(field: String, text: String) {
        val node = onNodeWithTag("ciacola-scrub-input-$field", useUnmergedTree = true)
        node.performScrollTo().performClick()
        waitForIdle()
        node.performTextReplacement(text)
        node.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
    }

    private fun ComposeUiTest.shown(field: String): String =
        onNodeWithTag("ciacola-scrub-input-$field", useUnmergedTree = true)
            .fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    // ── Manual piece delays ──────────────────────────────────────────────────────────────────────

    @Test
    fun `Reset manual clears every piece delay in one undo step`() = runComposeUiTest {
        val c = controller(deck(stepSlide(words("t", wordsEnter(Stagger(ms = 40))))))
        val (first, second) = c.fragmentSlotsFor(c.build("t")).map { it.address }
        c.setFragmentManualDelay(c.build("t"), first, 120)
        c.setFragmentManualDelay(c.build("t"), second, 260)
        c.updatePresentedLocation("a", sceneIndex = 0, beatIndex = 1)
        c.selectTrack(c.build("t").trackId)
        show(c)
        onNodeWithTag("ciacola-fragment-reset-all", useUnmergedTree = true).performScrollTo().performClick()
        waitForIdle()
        assertEquals(Stagger(ms = 40), c.enterStagger("t"))
        runOnIdle { c.store.undo() }
        assertEquals(mapOf(first to 120, second to 260), c.enterStagger("t")?.manual, "one undo brings both back")
    }

    @Test
    fun `resetting the last piece delay keeps a stagger set by its total`() {
        val c = controller(deck(stepSlide(words("t", wordsEnter(Stagger(totalMs = 400))))))
        val first = c.fragmentSlotsFor(c.build("t")).first().address
        c.setFragmentManualDelay(c.build("t"), first, 120)
        assertTrue(c.resetFragmentManualDelay(c.build("t"), first))
        assertEquals(Stagger(totalMs = 400), c.enterStagger("t"))
    }

    // ── Stagger and phases ───────────────────────────────────────────────────────────────────────

    @Test
    fun `a typed stagger plays even when the deck set a total spread`() {
        val dissolve = Build.Enter(beat = 1, effect = "dissolve", durationMs = 300)
        val c = controller(deck(stepSlide(box("one", 0.0, dissolve), box("two", 200.0, dissolve), stagger = Stagger(totalMs = 400))))
        assertEquals(400, c.build("two").trackPlan.startMs)
        assertTrue(c.updateBeatStagger("a", 1, ms = 100))
        assertEquals(100, c.build("two").trackPlan.startMs)

        val pieces = controller(deck(stepSlide(words("t", wordsEnter(Stagger(totalMs = 400))))))
        assertTrue(pieces.updateTextMorphStagger(pieces.build("t"), ms = 50))
        assertEquals(listOf(0, 50, 100), pieces.fragmentSlotsFor(pieces.build("t")).map { it.startMs })
    }

    @Test
    fun `the Enter phase of a build in words times one word, so moving the phase keeps the word's length`() {
        val c = controller(deck(stepSlide(words("t", wordsEnter(Stagger(ms = 100), durationMs = null)))))
        val wordMs = c.fragmentSlotsFor(c.build("t")).first().durationMs
        val phase = c.resolvedBeatPhases("a", 1).enter
        assertEquals(wordMs, phase.durationMs, "not the whole cascade")

        // The phase bar writes its delay with the duration it shows.
        assertTrue(c.updateBeatPhaseTiming("a", 1, SlotPhase.Enter, delayMs = 150, durationMs = phase.durationMs, curve = phase.curve))
        assertEquals(wordMs, c.fragmentSlotsFor(c.build("t")).first().durationMs)
        assertEquals(150, c.build("t").trackPlan.startMs)
    }

    // ── Transition pane ──────────────────────────────────────────────────────────────────────────

    private fun transitionDeck(transition: TransitionSpec) = deck(SlideSpec(id = "a", transition = transition), SlideSpec(id = "b"))

    @Test
    fun `a Push without its own curve can be given Ease`() = runComposeUiTest {
        val c = controller(transitionDeck(TransitionSpec(type = TransitionType.Push, durationMs = 500)))
        val played = c.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>().single().trackPlan.curve
        assertNotEquals(Curve.EaseInOut, played, "a push plays its own curve")
        c.selectTransitionHeader("a", "b")
        show(c)
        // Showing Ease as already chosen made this click do nothing.
        onNodeWithTag("ciacola-inspector-curve-ease", useUnmergedTree = true).performScrollTo().performClick()
        waitForIdle()
        assertEquals(Curve.EaseInOut, c.store.document.slides[0].transition?.curve)
    }

    @Test
    fun `the transition duration leaves out the delay`() = runComposeUiTest {
        val c = controller(transitionDeck(TransitionSpec(type = TransitionType.Dissolve, delayMs = 300)))
        val plan = c.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>().single().trackPlan
        assertEquals(300, plan.startMs)
        c.selectTransitionHeader("a", "b")
        show(c)
        assertEquals(plan.durationMs.toString(), shown("transition-duration"))
    }

    // ── Several elements ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `a shared duration gives text morphs that length`() = runComposeUiTest {
        val morph = Build.Change(
            beat = 1,
            set = buildJsonObject { put("text", buildJsonObject { put("value", "one four three") }) },
            durationMs = 500,
        )
        val c = controller(deck(stepSlide(words("t", morph), box("one", 0.0, Build.Enter(beat = 1, effect = "dissolve", durationMs = 300)))))
        assertTrue(c.build("t").isTextMorph)
        c.updatePresentedLocation("a", sceneIndex = 0, beatIndex = 1)
        c.stageSelectionIds = listOf("t", "one")
        show(c)
        enter("multi-duration", "800")
        assertEquals(listOf(800, 800), listOf("t", "one").map { c.build(it).trackPlan.durationMs })
        assertEquals("800", shown("multi-duration"), "one shared value, not Mixed")
    }

    private fun springAnd(second: Curve?): DocumentTimelineController {
        fun enter(curve: Curve?) = Build.Enter(beat = 1, effect = "dissolve", durationMs = 300, curve = curve)
        val c = controller(deck(stepSlide(box("one", 0.0, enter(Curve.Spring(0.8, 420.0))), box("two", 200.0, enter(second)))))
        c.updatePresentedLocation("a", sceneIndex = 0, beatIndex = 1)
        c.stageSelectionIds = listOf("one", "two")
        return c
    }

    private fun DocumentTimelineController.storedDurations() =
        store.document.slides[0].nodes.map { (it.builds.single() as Build.Enter).durationMs }

    @Test
    fun `a shared duration leaves animations with a spring alone`() = runComposeUiTest {
        val c = springAnd(second = null)
        show(c)
        enter("multi-duration", "800")
        assertEquals(listOf<Int?>(300, 800), c.storedDurations())
    }

    @Test
    fun `the shared duration is off when a spring times every animation`() = runComposeUiTest {
        val c = springAnd(second = Curve.Spring(0.5, 200.0))
        show(c)
        onNodeWithTag("ciacola-scrub-input-multi-duration", useUnmergedTree = true).performScrollTo().assertIsNotEnabled()
        assertEquals(listOf<Int?>(300, 300), c.storedDurations())
    }

    // ── Magic Move ───────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a new unmatched effect drops a direction it does not have`() {
        val c = controller(
            deck(
                SlideSpec(id = "a", transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600), nodes = listOf(box("shared", 0.0))),
                SlideSpec(id = "b", nodes = listOf(box("shared", 400.0), box("new", 600.0))),
            ),
        )
        fun ref() = c.bar("new", TrackKind.TransitionEnter)
        fun direction() = c.store.document.slides[1].nodes.single { it.id == "new" }.magicMove?.enter?.direction
        MagicMoveUnmatchedEdits.setEffect(c, ref(), "moveIn")
        MagicMoveUnmatchedEdits.setDirection(c, ref(), "downLeft")
        MagicMoveUnmatchedEdits.setEffect(c, ref(), "wipe")
        assertEquals("downLeft", direction(), "a wipe has the same directions")
        MagicMoveUnmatchedEdits.setEffect(c, ref(), "iris")
        assertNull(direction(), "an iris only opens or closes")
    }

    /** An element that moved by 400 when it got an arc down, 120 high; now it starts at [fromX] and ends at 400. */
    private fun arcDown(fromX: Double): DocumentTimelineController {
        val down = assertNotNull(MagicMovePathPresets.build(MagicMovePathPreset.ArcDown, 400.0, 0.0, 120))
        val c = controller(
            deck(
                SlideSpec(
                    id = "a",
                    transition = TransitionSpec(
                        type = TransitionType.MagicMove,
                        durationMs = 600,
                        elements = mapOf("shared" to MagicMoveElementSpec(path = down)),
                    ),
                    nodes = listOf(box("shared", fromX)),
                ),
                SlideSpec(id = "b", nodes = listOf(box("shared", 400.0))),
            ),
        )
        c.updatePresentedLocation("a", sceneIndex = 0, beatIndex = 0)
        c.selectTrack(c.bar("shared", TrackKind.TransitionMove).trackId)
        return c
    }

    private fun DocumentTimelineController.sharedPath() = store.document.slides[0].transition?.elements?.get("shared")?.path

    @Test
    fun `an arc bent down stays down when its height is typed as 0`() = runComposeUiTest {
        val c = arcDown(fromX = 0.0)
        show(c)
        enter("mm-element-arc-height", "0")
        assertEquals(MagicMovePathPreset.ArcDown, MagicMovePathPresets.read(c.sharedPath(), 400.0, 0.0).preset)
    }

    @Test
    fun `the height of an arc can change when the element ends where it started`() = runComposeUiTest {
        val c = arcDown(fromX = 400.0)
        show(c)
        enter("mm-element-arc-height", "200")
        assertEquals(MagicMovePathShape(MagicMovePathPreset.ArcDown, 200), MagicMovePathPresets.read(c.sharedPath(), 400.0, 0.0))
    }
}
