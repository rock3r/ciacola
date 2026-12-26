package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * In a real Studio window, dark and light, the two quick fixes for a text frame whose text does not
 * fit are applied from the Issues panel: `Fix` opens a menu, `Fit frame to text` makes the first
 * frame a text box and `Reduce font size to fit` makes the second frame's text smaller. Each fix is one
 * undo step named after the element, and each removes the issue row and the stage marker.
 *
 * Crops of the Issues panel and of the stage around each frame are saved before and after each fix.
 * Their paths are printed as `TEXT_OVERFLOW_FIX_EVIDENCE`.
 */
private const val OverflowCode = "TEXT_EXCEEDS_FRAME"

class TextOverflowQuickFixSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private val copy = "A heading that runs well past the end of its second line, onto a third and a fourth"

    private fun headline(id: String, name: String, x: Double) = NodeSpec(
        id = id,
        name = name,
        frame = FrameSpec(x = x, y = 240.0, w = 760.0, h = 170.0),
        text = TextPayload(value = RichTextValue.Plain(copy), size = 72.0),
    )

    private fun fixture(themeName: String): DeckDocument = DeckDocument(
        id = "text-overflow-fix-fixture",
        title = "Text Overflow Fix Fixture",
        defaultTheme = themeName,
        themes = mapOf(themeName to DeckThemeSpec(preset = if (themeName == "light") "keynoteLight" else "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s",
                title = "Overflowing headlines",
                beats = listOf(BeatSpec()),
                nodes = listOf(headline("left", "Opening headline", 120.0), headline("right", "Closing headline", 1040.0)),
            ),
        ),
    )

    @Test
    fun quickFixesApplyFromTheIssuesPanelInDarkTheme(): Unit = runSpectreTest(timeout = 180.seconds) {
        applyBothFixes(DeckThemePreset.StageDark)
    }

    @Test
    fun quickFixesApplyFromTheIssuesPanelInLightTheme(): Unit = runSpectreTest(timeout = 180.seconds) {
        applyBothFixes(DeckThemePreset.KeynoteLight)
    }

    private suspend fun applyBothFixes(preset: DeckThemePreset) {
        val themeName = if (preset == DeckThemePreset.KeynoteLight) "light" else "dark"
        val studio = qa.launchStudio(
            preset = preset,
            worker = "text-overflow-fix-$themeName",
            useDeckDefaultTheme = true,
            documentFactory = { fixture(themeName) to deckSpecimens { } },
        )
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            onUi {
                studioWorkspace.showIssuesDock()
                lintController.checkSlide(0, listOf(themeName))
            }
            automator.waitUntil(description = "the check finds both overflowing frames", timeout = 20.seconds) {
                !lintController.isAuditing && lintController.issues.count { it.code == OverflowCode } == 2
            }
            settle()

            applyFix(themeName, nodeId = "left", fixId = "fit-frame", optionLabel = "Fit frame to text")
            val left = store.document.slides.single().nodes.single { it.id == "left" }
            assertEquals(TextLayouts.BOX, left.text?.layout, "the first frame is a text box now")
            assertNull(left.frame?.h)
            assertEquals("Fit “Opening headline” frame to text", store.undoHistoryLabels().last())

            applyFix(themeName, nodeId = "right", fixId = "shrink-text", optionLabel = "Reduce font size to fit")
            val right = store.document.slides.single().nodes.single { it.id == "right" }
            val size = checkNotNull(right.text?.size)
            assertTrue(size < 72.0 && size >= 28.0, "the second frame's text shrank to $size")
            assertEquals(170.0, right.frame?.h, "the second frame keeps its height")
            assertEquals("Reduce “Closing headline” font size to fit", store.undoHistoryLabels().last())
            assertEquals(2, store.undoHistoryLabels().size, "one undo step per fix")
            assertTrue(lintController.issues.none { it.code == OverflowCode })
        }
    }

    /** Selects [nodeId], opens its row's `Fix` menu, picks [fixId], and checks the row and the marker are gone. */
    private suspend fun QaStudio.applyFix(themeName: String, nodeId: String, fixId: String, optionLabel: String) {
        val issueId = "text-overflow:s:$nodeId:$themeName"
        onUi { elementController.selectNode(nodeId) }
        settle()
        val markerTag = "ciacola-stage-text-overflow-$nodeId"
        automator.waitForNode(tag = markerTag, timeout = 10.seconds) // the marker shows before the fix
        // Read the frame's bounds now: the window can move a moment after it shows.
        val frameBefore = stageCropBounds(nodeId)
        saveCrop("before", "$themeName-$fixId-stage", frameBefore)
        saveCrop("before", "$themeName-$fixId-issues", panelBounds())

        val row = checkNotNull(automator.findOneByTestTag("ciacola-doc-lint-issue-$issueId")) { "the issue row shows" }
        automator.moveTo(row)
        settle()
        val fix = automator.waitForNode(tag = "ciacola-doc-lint-fix-$issueId", timeout = 5.seconds)
        awtClick(fix.centerOnScreen)
        val menu = checkNotNull(automator.waitForNode(tag = "ciacola-doc-lint-fix-menu-$issueId", timeout = 8.seconds).boundsOnScreen)
        saveCrop("before", "$themeName-$fixId-menu", Rectangle(menu.x - 120, menu.y - 60, menu.width + 240, menu.height + 120))
        // The menu item merges its text; only pick the option inside the open menu.
        val option = automator.findByText(optionLabel, exact = true).first { node ->
            node.boundsOnScreen?.let { menu.contains(it.x + it.width / 2, it.y + it.height / 2) } == true
        }
        awtClick(option.centerOnScreen)

        automator.waitUntil(description = "$optionLabel removes the issue row", timeout = 10.seconds) {
            automator.findOneByTestTag("ciacola-doc-lint-issue-$issueId") == null
        }
        onUi { elementController.selectNode(nodeId) }
        settle()
        assertNull(automator.findOneByTestTag(markerTag), "the marker is gone after $optionLabel")
        saveCrop("after", "$themeName-$fixId-stage", stageCropBounds(nodeId))
        saveCrop("after", "$themeName-$fixId-issues", panelBounds())
    }

    private suspend fun QaStudio.stageCropBounds(nodeId: String): Rectangle {
        val frame: Rectangle = checkNotNull(automator.waitForNode(tag = "ciacola-doc-stage-handles-$nodeId", timeout = 10.seconds).boundsOnScreen)
        // Room below the frame for the spilled text and the marker.
        return Rectangle(frame.x - 40, frame.y - 40, frame.width + 80, frame.height * 3 + 80)
    }

    private fun QaStudio.panelBounds(): Rectangle =
        checkNotNull(checkNotNull(automator.findOneByTestTag("ciacola-doc-lint-panel")) { "the Issues panel shows" }.boundsOnScreen)

    /** Saves the part of the window inside [bounds] (screen coordinates) as `<phase>/text-overflow-fix-<name>.png`. */
    private suspend fun QaStudio.saveCrop(phase: String, name: String, bounds: Rectangle) {
        val image = screenshot()
        val origin = window.contentPane.locationOnScreen
        val scale = image.width.toDouble() / window.contentPane.width
        fun px(v: Int) = (v * scale).roundToInt()
        val left = px(bounds.x - origin.x).coerceIn(0, image.width - 1)
        val top = px(bounds.y - origin.y).coerceIn(0, image.height - 1)
        val right = px(bounds.x + bounds.width - origin.x).coerceIn(left + 1, image.width)
        val bottom = px(bounds.y + bounds.height - origin.y).coerceIn(top + 1, image.height)
        val file = File(evidenceDir, "$phase/text-overflow-fix-$name.png").also { it.parentFile.mkdirs() }
        ImageIO.write(image.getSubimage(left, top, right - left, bottom - top), "png", file)
        println("TEXT_OVERFLOW_FIX_EVIDENCE ${file.absolutePath}")
    }
}
