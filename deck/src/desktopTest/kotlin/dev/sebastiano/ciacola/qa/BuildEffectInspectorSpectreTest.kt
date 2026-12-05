package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildStart
import dev.sebastiano.ciacola.document.BuildStartEdits
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * The Animate pane's Effect and Timing sections in a real Studio window:
 * - at the minimum and at a medium inspector width, every `Deliver by` and `Start` option can be
 *   seen whole (segments never clip; a row that does not fit is a dropdown) and selecting it edits
 *   the build;
 * - a typed Duration is committed when Tab or a click on the stage takes the focus away.
 *
 * Screenshots go to the QA evidence directory; each path is printed as `EFFECT_INSPECTOR_EVIDENCE`.
 */
class BuildEffectInspectorSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun fixture(): DeckDocument = DeckDocument(
        id = "effect-inspector-fixture",
        title = "Effect Inspector Fixture",
        slides = listOf(
            SlideSpec(
                id = "s",
                title = "Builds",
                background = Fill.Solid("#111827"),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "first",
                        frame = FrameSpec(x = 160.0, y = 160.0, w = 900.0, h = 140.0),
                        text = TextPayload(value = RichTextValue.Plain("First build"), size = 72.0),
                        builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 400)),
                    ),
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(x = 160.0, y = 420.0, w = 1400.0, h = 400.0),
                        text = TextPayload(value = RichTextValue.Plain("Pop goes the title\nAnd a second paragraph"), size = 72.0),
                        builds = listOf(Build.Enter(beat = 1, effect = "pop", durationMs = 683)),
                    ),
                ),
            ),
        ),
    )

    private fun QaStudio.titleBuild(): Build =
        store.document.slides.first().nodes.first { it.id == "title" }.builds.single()

    private fun QaStudio.titleStart(): BuildStart? = BuildStartEdits.startOf(store.document.slides.first(), "title", 0)

    private suspend fun QaStudio.selectTitleBuild(widthDp: Float) {
        onUi {
            studioWorkspace.inspectorWidthDp = widthDp
            val track = controller.snapshot.trackRefsByTrackId.values
                .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                .single { it.nodeId == "title" }
            controller.selectTrack(track.trackId)
            studioWorkspace.activeTab = StudioInspectorTab.Animate
        }
        settle()
        automator.waitForNode(tag = "ciacola-animate-section-track-effect", timeout = 5.seconds)
        settle()
    }

    private suspend fun QaStudio.shot(name: String) {
        val file = saveScreenshot(name)
        println("EFFECT_INSPECTOR_EVIDENCE ${file.absolutePath}")
    }

    /**
     * Selects [optionTag] in the choice row [controlTag], as a hand does: a segment is clicked
     * directly, after checking that it shows whole inside the section; a dropdown is opened first.
     * Returns whether the row showed segments.
     */
    private suspend fun QaStudio.choose(controlTag: String, optionTag: String, label: String): Boolean {
        val section = checkNotNull(automator.waitForNode(tag = "ciacola-animate-section-track-effect", timeout = 5.seconds).boundsOnScreen)
        val segments = automator.findOneByTestTag("$controlTag-segments")
        if (segments != null) {
            val box: Rectangle = checkNotNull(segments.boundsOnScreen)
            assertTrue(box.x + box.width <= section.x + section.width, "$controlTag ($box) stays inside the section ($section)")
            // A segment merges its text into the segment's own node, so it is found by its text.
            val option = assertNotNull(
                automator.findByText(label, true).firstOrNull { it.boundsOnScreen?.let { b -> box.contains(b.centerX, b.centerY) } == true },
                "$optionTag ($label) is in its segments",
            )
            val bounds: Rectangle = checkNotNull(option.boundsOnScreen)
            assertTrue(box.contains(bounds), "$optionTag ($bounds) shows whole inside its segments ($box)")
            automator.click(option)
        } else {
            val menu = assertNotNull(automator.findOneByTestTag("$controlTag-menu"), "$controlTag is segments or a dropdown")
            val box: Rectangle = checkNotNull(menu.boundsOnScreen)
            assertTrue(box.x + box.width <= section.x + section.width, "$controlTag ($box) stays inside the section ($section)")
            // The menu is a native popup window: its items are found by their text. A click that
            // lands while the previous popup is still closing opens nothing, so try again.
            var item: dev.sebastiano.spectre.core.AutomatorNode? = null
            for (attempt in 1..3) {
                automator.click(checkNotNull(automator.findOneByTestTag("$controlTag-menu")))
                settle()
                item = runCatching { automator.waitForNode(text = label, timeout = 2.seconds) }.getOrNull()
                if (item != null) break
                delay(300)
            }
            automator.click(assertNotNull(item, "the $controlTag menu offers $label"))
        }
        settle()
        return segments != null
    }

    private suspend fun QaStudio.exerciseChoices(widthLabel: String) {
        shot("effect-inspector-$widthLabel")
        val units = listOf(DeliveryBy.Paragraph, DeliveryBy.Word, DeliveryBy.Character, DeliveryBy.Whole)
        for (unit in units) {
            val segmented = choose("ciacola-track-by", "ciacola-track-by-${unit.name.lowercase()}", if (unit == DeliveryBy.Whole) "Object" else unit.name)
            assertEquals(unit, (titleBuild() as Build.Enter).by, "Deliver by ${unit.name} at $widthLabel")
            println("EFFECT_INSPECTOR deliverBy=$unit width=$widthLabel segments=$segmented")
        }
        val available = BuildStartEdits.available(store.document.slides.first(), "title", 0)
        for (start in listOf(BuildStart.AfterPrevious, BuildStart.WithPrevious, BuildStart.OnClick).filter { it in available }) {
            // Changing the start can move the build to another step: select it again first.
            selectTitleBuild(studioWorkspace.inspectorWidthDp)
            val segmented = choose("ciacola-track-start", "ciacola-track-start-${start.name.lowercase()}", start.label)
            assertEquals(start, titleStart(), "Start ${start.name} at $widthLabel")
            println("EFFECT_INSPECTOR start=$start width=$widthLabel segments=$segmented")
        }
        selectTitleBuild(studioWorkspace.inspectorWidthDp)
        shot("effect-inspector-$widthLabel-after")
    }

    @Test
    fun everyDeliverByAndStartOptionShowsWholeAndSelectsAtMinimumAndMediumWidths(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(worker = "effect-inspector", documentFactory = { fixture() to deckSpecimens { } })
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            selectTitleBuild(widthDp = 320f)
            exerciseChoices("min-320dp")
            selectTitleBuild(widthDp = 420f)
            exerciseChoices("medium-420dp")
        }
    }

    private suspend fun QaStudio.typeDuration(digits: String) {
        val input = automator.waitForNode(tag = "ciacola-scrub-input-track-duration", timeout = 5.seconds)
        automator.click(input)
        automator.waitUntil(description = "the Duration field holds the keyboard", timeout = 5.seconds) {
            automator.findOneByTestTag("ciacola-scrub-input-track-duration")?.isFocused == true
        }
        val keys = inputFor(window)
        // A click on a field that already has the keyboard only moves the caret: select all first.
        keys.keyPress(KeyEvent.VK_META)
        keys.keyPress(KeyEvent.VK_A)
        keys.keyRelease(KeyEvent.VK_A)
        keys.keyRelease(KeyEvent.VK_META)
        delay(40)
        for (c in digits) {
            keys.keyPress(KeyEvent.VK_0 + (c - '0'))
            keys.keyRelease(KeyEvent.VK_0 + (c - '0'))
            delay(40)
        }
        settle()
        val shown = automator.findOneByTestTag("ciacola-scrub-input-track-duration")?.let { it.editableText ?: it.text }
        assertEquals(digits, shown, "the field shows what was typed")
    }

    @Test
    fun aTypedDurationIsKeptWhenTabOrAStageClickTakesTheFocus(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(worker = "effect-inspector-timing", documentFactory = { fixture() to deckSpecimens { } })
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            selectTitleBuild(widthDp = 388f)
            assertEquals(683, titleBuild().durationMs)

            // Shift+Tab to Delay, the field above Duration.
            typeDuration("350")
            inputFor(window).run {
                keyPress(KeyEvent.VK_SHIFT)
                keyPress(KeyEvent.VK_TAB)
                keyRelease(KeyEvent.VK_TAB)
                keyRelease(KeyEvent.VK_SHIFT)
            }
            settle()
            automator.waitUntil(description = "Shift+Tab moves the keyboard to Delay", timeout = 5.seconds) {
                automator.findOneByTestTag("ciacola-scrub-input-track-delay")?.isFocused == true
            }
            shot("effect-inspector-duration-after-tab")
            assertEquals(350, titleBuild().durationMs, "Tab to Delay keeps the typed duration")

            // A click on the stage.
            selectTitleBuild(widthDp = 388f)
            typeDuration("420")
            val stage: Rectangle = checkNotNull(automator.waitForNode(tag = "ciacola-doc-stage-direct-edit", timeout = 5.seconds).boundsOnScreen)
            awtClick(java.awt.Point(stage.x + stage.width - 20, stage.y + stage.height - 20))
            settle()
            delay(300)
            shot("effect-inspector-duration-after-stage-click")
            assertEquals(420, titleBuild().durationMs, "a stage click keeps the typed duration")

            // A click on another element on the stage, which selects it.
            restOnBeat(sceneIndex = 0, frameIndex = 1)
            selectTitleBuild(widthDp = 388f)
            typeDuration("510")
            val unitsPerPoint = 1920.0 / stage.width
            awtClick(java.awt.Point(stage.x + (600.0 / unitsPerPoint).toInt(), stage.y + (230.0 / unitsPerPoint).toInt()))
            settle()
            delay(300)
            println("EFFECT_INSPECTOR afterElementClick selected=${elementController.selectedNodeIds}")
            shot("effect-inspector-duration-after-element-click")
            assertEquals(510, titleBuild().durationMs, "selecting another element keeps the typed duration")
            assertEquals(400, store.document.slides.first().nodes.first { it.id == "first" }.builds.single().durationMs)
        }
    }
}
