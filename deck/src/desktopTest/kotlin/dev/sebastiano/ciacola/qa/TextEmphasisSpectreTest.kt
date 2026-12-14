package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.document.AxisEffects
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.EmphasisPresetDeclarations
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.JewelFlags
import org.junit.Rule

/**
 * The text emphasis pack in a real Studio window: the sample slide steps through every effect, and
 * the effect browser lists `weightPulse` disabled ("only for variable fonts") on a static font but
 * enabled on a variable one. Screenshots and the clip print as `TEXT_EMPHASIS_EVIDENCE`.
 */
class TextEmphasisSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun fixture(): DeckDocument {
        val file = listOf(File("../docs/decks/text-emphasis.deck.json"), File("docs/decks/text-emphasis.deck.json"))
            .first { it.isFile }
        val sample = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(file.readText())).document
        // A second slide set in a static font, where axis effects cannot move the text.
        val staticSlide = SlideSpec(
            id = "static",
            title = "Static font",
            beats = listOf(BeatSpec()),
            nodes = listOf(
                NodeSpec(
                    id = "static:title",
                    frame = FrameSpec(x = 160.0, y = 400.0, w = 1600.0, h = 200.0),
                    text = TextPayload(value = RichTextValue.Plain("Static Inter"), font = "Inter", size = 140.0, weight = 700),
                ),
            ),
        )
        return sample.copy(fonts = sample.fonts + BundledFontCatalog.Inter, slides = sample.slides + staticSlide)
    }

    private suspend fun QaStudio.shot(name: String) {
        println("TEXT_EMPHASIS_EVIDENCE ${saveScreenshot(name).absolutePath}")
    }

    private suspend fun QaStudio.typeSearch(searchTag: String, text: String) {
        automator.click(automator.waitForNode(tag = searchTag, timeout = 5.seconds))
        settle()
        val keys = inputFor(window)
        for (c in text.uppercase()) {
            keys.keyPress(c.code)
            keys.keyRelease(c.code)
            delay(40)
        }
        settle()
    }

    private suspend fun QaStudio.openAddAnimation(slideId: String, nodeId: String, sceneIndex: Int) {
        restOnBeat(sceneIndex = sceneIndex, frameIndex = 0)
        onUi {
            studioWorkspace.inspectorWidthDp = 400f
            elementController.activeSlideId = slideId
            elementController.selectNode(nodeId)
            studioWorkspace.openAddAnimationForNode(nodeId)
        }
        settle()
        check(onUi { elementController.activeSlide()?.id } == slideId) { "the browser opens on slide $slideId" }
        val menu = checkNotNull(automator.waitForNode(tag = "ciacola-animate-add-menu", timeout = 10.seconds).boundsOnScreen)
        // The segment's own tag is merged away in the tree the automator reads, so pick it by label.
        val emphasis = automator.findByText("Emphasis", exact = true).first { node ->
            node.boundsOnScreen?.let { menu.contains(it.centerX.toInt(), it.centerY.toInt()) } == true
        }
        automator.click(emphasis)
        settle()
        typeSearch("ciacola-add-anim-search", "weight")
        automator.waitForNode(tag = "ciacola-add-anim-emphasis-weightPulse", timeout = 5.seconds)
        settle()
        delay(400)
    }

    private fun QaStudio.buildsOf(slideId: String, nodeId: String): List<Build> =
        store.document.slides.first { it.id == slideId }.nodes.first { it.id == nodeId }.builds

    private suspend fun QaStudio.escape() {
        inputFor(window).run {
            keyPress(java.awt.event.KeyEvent.VK_ESCAPE)
            keyRelease(java.awt.event.KeyEvent.VK_ESCAPE)
        }
        settle()
    }

    @Test
    fun emphasisPackPlaysAndAxisEffectsNeedVariableFonts(): Unit = runSpectreTest(timeout = 300.seconds) {
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            worker = "text-emphasis",
            useDeckDefaultTheme = true,
            documentFactory = { fixture() to deckSpecimens { } },
        )
        with(studio) {
            // Step through every emphasis on the sample slide.
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            shot("text-emphasis-rest-before")
            val durations = store.document.slides.first().nodes.flatMap { it.builds }
                .filterIsInstance<Build.Emphasis>().map { it.durationMs ?: 1000 }
            assertEquals(EmphasisPresetDeclarations.ids.size + 1, durations.size, "one sample per effect, sheen included")
            val clip = record(name = "text-emphasis-pack", fps = 30) {
                delay(600)
                for (ms in durations) {
                    onUi { controller.stepBeat(1) }
                    delay(ms + 700L)
                }
            }
            println("TEXT_EMPHASIS_EVIDENCE ${clip.mp4EvidencePath} ${clip.gifEvidencePath}")
            assertEquals(durations.size, onUi { controller.currentPresentedBeatIndex }, "every beat played")
            shot("text-emphasis-rest-after")

            // The effect browser is drawn inside the window so the automator can read it.
            val previousPopupRenderer = JewelFlags.useCustomPopupRenderer
            JewelFlags.useCustomPopupRenderer = false
            try {
                // On a static font the axis effect is listed, greyed, with its reason, and cannot be added.
                val staticBefore = buildsOf("static", "static:title")
                openAddAnimation("static", "static:title", sceneIndex = 1)
                assertTrue(
                    automator.findByText(AxisEffects.UNAVAILABLE_REASON, exact = true).isNotEmpty(),
                    "the disabled entry says why",
                )
                shot("text-emphasis-weight-pulse-disabled")
                automator.click(automator.waitForNode(tag = "ciacola-add-anim-emphasis-weightPulse", timeout = 5.seconds))
                settle()
                delay(300)
                assertEquals(staticBefore, buildsOf("static", "static:title"), "a disabled entry adds nothing")
                // Esc takes one step per press (#556): the first clears the search, the next closes.
                escape()
                automator.waitUntil(description = "the first Esc clears the search", timeout = 5.seconds) {
                    automator.findByTestTag("ciacola-add-anim-search").singleOrNull()?.editableText?.isEmpty() == true
                }
                assertEquals(1, automator.findByTestTag("ciacola-animate-add-menu").size, "the first Esc keeps the browser open")
                escape()
                automator.waitUntil(description = "the second Esc closes the first browser", timeout = 5.seconds) {
                    automator.findByTestTag("ciacola-animate-add-menu").isEmpty()
                }

                // On the variable sample font it is enabled and adds the build.
                val variableBefore = buildsOf("emphasis", "emphasis:bounce")
                openAddAnimation("emphasis", "emphasis:bounce", sceneIndex = 0)
                shot("text-emphasis-weight-pulse-enabled")
                val menus = automator.findByTestTag("ciacola-animate-add-menu").size
                val reasons = automator.findByText(AxisEffects.UNAVAILABLE_REASON, exact = true).size
                println("TEXT_EMPHASIS_EVIDENCE variable font: menus=$menus reasons=$reasons")
                assertEquals(1, menus, "only the new browser is open")
                assertEquals(0, reasons, "no reason on a variable font")
                automator.click(automator.waitForNode(tag = "ciacola-add-anim-emphasis-weightPulse", timeout = 5.seconds))
                settle()
                delay(300)
                val added = buildsOf("emphasis", "emphasis:bounce")
                assertEquals(variableBefore.size + 1, added.size)
                assertEquals(EmphasisPresetDeclarations.WEIGHT_PULSE, assertIs<Build.Emphasis>(added.last()).effect)
            } finally {
                JewelFlags.useCustomPopupRenderer = previousPopupRenderer
            }
        }
    }
}
