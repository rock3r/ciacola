package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.setContent
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.studio.StudioMenuActions
import dev.sebastiano.ciacola.studio.StudioMenuSections
import dev.sebastiano.ciacola.studio.StudioMenus
import dev.sebastiano.ciacola.studio.setSlideSkipped
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.core.ComposeAutomator
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.InputEvent
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import javax.swing.JMenuBar
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * In a real Studio window, in the dark and the light theme, an author sees no internal id and no
 * code-export action (#180):
 * - the slide menu on the timeline names an untitled skipped slide by its place (`Unskip slide 2`);
 * - the element menu on the stage, the Design tab and the Animate tab show no element or slide id,
 *   and no Kotlin or Copy ID action;
 * - after Duplicate, the App Bar Undo tooltip and the Edit menu name the element, not its id.
 *
 * Crops go to `CIACOLA_180_EVIDENCE_DIR` when set, else to the QA evidence directory; each path is
 * printed as `NO_RAW_IDS_EVIDENCE`.
 */
class AuthorUiNoRawIdsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun authorSurfacesShowNoRawIds(): Unit = runSpectreTest(timeout = 300.seconds) {
        val menuHost = mutableStateOf<(@Composable () -> Unit)?>(null)
        val bar = JMenuBar()
        val studio = qa.launchStudio(
            worker = "no-raw-ids-180",
            deckId = "foundation",
            windowSize = DpSize(1360.dp, 900.dp),
            storyWindowOverlay = { menuHost.value?.invoke() },
        )
        with(studio) {
            onUi { menuHost.value = { EditMenuInto(bar, studio) } }
            openTimeline()

            // The second slide loses its title and is skipped: the first slide's menu offers to unskip it.
            val untitled = store.document.slides[1].id
            onUi {
                store.edit("Clear title") { doc -> doc.copy(slides = doc.slides.map { if (it.id == untitled) it.copy(title = null) else it }) }
            }
            settle()
            val forbidden = forbiddenTexts(untitled)

            for (preset in listOf(DeckThemePreset.StageDark, DeckThemePreset.KeynoteLight)) {
                val theme = if (preset == DeckThemePreset.StageDark) "dark" else "light"
                setThemePreset(preset)
                onUi { studioWorkspace.setSlideSkipped(true, untitled) }
                restOnBeat(sceneIndex = 0, frameIndex = 1)
                onUi { studioWorkspace.activeTab = StudioInspectorTab.Design }
                settle()

                // Slide menu on the timeline's slide band.
                val first = store.document.slides.first().id
                val tick0 = checkNotNull(automator.waitForNode(tag = "ciacola-header-beat-$first-0", timeout = 5.seconds).boundsOnScreen)
                val tick1 = checkNotNull(automator.waitForNode(tag = "ciacola-header-beat-$first-1", timeout = 5.seconds).boundsOnScreen)
                val bandPoint = Point(((tick0.centerX + tick1.centerX) / 2).roundToInt(), tick0.centerY.roundToInt())
                awtClick(bandPoint, buttonMask = InputEvent.BUTTON3_DOWN_MASK)
                val unskip = automator.waitUntilNotNull("the slide menu offers Unskip") {
                    automator.allNodes().firstOrNull { node -> node.allTexts().any { it.startsWith("Unskip") } }
                }
                val unskipText = unskip.allTexts().first { it.startsWith("Unskip") }
                println("NO_RAW_IDS $theme slide menu '$unskipText'")
                crop("$theme-slide-menu", Rectangle(bandPoint.x - 40, bandPoint.y - 20, 420, 360))
                assertEquals("Unskip slide 2", unskipText)
                assertNoForbidden(forbidden, "$theme slide menu")
                // Choosing the item closes the menu and unskips the slide it named.
                automator.click(unskip)
                automator.waitUntil(description = "the untitled slide plays again", timeout = 5.seconds) {
                    store.document.slides.single { it.id == untitled }.skipped.not()
                }
                settle()

                // Element menu on the stage, over the prose (build 2 of slide 1 shows it).
                restOnBeat(sceneIndex = 0, frameIndex = 1)
                settle()
                val stage: Rectangle = checkNotNull(automator.waitForNode(tag = "ciacola-doc-stage-direct-edit", timeout = 10.seconds).boundsOnScreen)
                val unitsPerPoint = store.document.stage.width.toDouble() / stage.width
                val proseBounds = automator.waitUntilNotNull("the prose is on stage") { elementController.nodeStageBounds(PROSE) }
                val prose = Point(
                    stage.x + (proseBounds.center.x.toDouble() / unitsPerPoint).roundToInt(),
                    stage.y + (proseBounds.center.y.toDouble() / unitsPerPoint).roundToInt(),
                )
                awtClick(prose)
                settle()
                awtClick(prose, buttonMask = InputEvent.BUTTON3_DOWN_MASK)
                val duplicate = automator.waitUntilNotNull("the element menu opens") { automator.findOneByText("Duplicate") }
                crop("$theme-element-menu", Rectangle(prose.x - 40, prose.y - 40, 460, 520))
                assertNoForbidden(forbidden, "$theme element menu")

                // Duplicate: Undo names the element in the App Bar tooltip and the Edit menu.
                automator.click(duplicate)
                settle()
                val undoTooltip = hoverTooltip("ciacola-app-bar-undo", "$theme-undo-tooltip")
                val undoItem = onUi { editMenuFirstItem(bar) }
                println("NO_RAW_IDS $theme undo tooltip='$undoTooltip' edit menu='$undoItem'")
                assertTrue(undoTooltip.orEmpty().startsWith("Undo Duplicate"), "Undo tooltip: $undoTooltip")
                assertEquals(undoTooltip, undoItem, "The Edit menu and the App Bar name the change the same way")
                forbidden.forEach { assertTrue(it !in undoTooltip.orEmpty(), "Undo names the raw id $it: $undoTooltip") }
                onUi { studioWorkspace.undo() }
                settle()

                // Design and Animate tabs for the prose.
                onUi { elementController.selectNode(PROSE) }
                settle()
                val inspector = checkNotNull(automator.waitForNode(tag = "ciacola-studio-unified-inspector", timeout = 5.seconds).boundsOnScreen)
                crop("$theme-design-tab", inspector)
                assertNoForbidden(forbidden, "$theme Design tab")
                onUi { studioWorkspace.activeTab = StudioInspectorTab.Animate }
                settle()
                crop("$theme-animate-tab", inspector)
                assertNoForbidden(forbidden, "$theme Animate tab")
                onUi { studioWorkspace.activeTab = StudioInspectorTab.Design }
                settle()
            }
        }
    }

    /** Every element id of the deck that reads as an id (it has `:`, `/`, `-` or `_`), the untitled slide's id, and the dev actions. */
    private fun QaStudio.forbiddenTexts(untitledSlideId: String): Set<String> {
        fun ids(nodes: List<NodeSpec>): List<String> = nodes.flatMap { listOf(it.id) + ids(it.children) }
        val nodeIds = store.document.slides.flatMap { ids(it.nodes) }.filter { id -> id.any { it in ":/-_" } }
        return (nodeIds + untitledSlideId + listOf("Copy ID", "Copy Curve", "Kotlin")).toSet()
    }

    private fun QaStudio.assertNoForbidden(forbidden: Set<String>, where: String) {
        val texts = automator.allNodes().flatMap { it.allTexts() }
        val leaks = texts.filter { text -> forbidden.any { it in text } }
        assertTrue(leaks.isEmpty(), "$where shows raw ids or developer actions: $leaks")
    }

    private fun AutomatorNode.allTexts(): List<String> = listOfNotNull(text) + this.texts

    /** Hovers [tag] and returns the tooltip's description, cropping the area as [evidence]. */
    private suspend fun QaStudio.hoverTooltip(tag: String, evidence: String): String? {
        val target = checkNotNull(automator.findOneByTestTag(tag)?.boundsOnScreen) { "no $tag" }
        val input = inputFor(window)
        input.mouseMove(target.x + target.width / 2, target.y + target.height / 2)
        var description: String? = null
        repeat(30) {
            if (description == null) {
                delay(100)
                automator.waitForIdle()
                description = automator.findOneByTestTag("ciacola-tooltip-description")?.text
            }
        }
        crop(evidence, Rectangle(target.x - 220, target.y - 6, 440, 90))
        input.mouseMove(window.x + window.width / 2, window.y + window.height / 2)
        delay(400)
        automator.waitForIdle()
        return description
    }

    private suspend fun QaStudio.crop(name: String, region: Rectangle) {
        val image = screenshot(window)
        val (origin, width) = runOnEdt {
            val layer = checkNotNull(findSkiaLayer(window)) { "no Compose surface in the window" }
            layer.locationOnScreen to layer.width
        }
        val scale = image.width.toDouble() / width
        val x = ((region.x - origin.x) * scale).toInt().coerceIn(0, image.width - 1)
        val y = ((region.y - origin.y) * scale).toInt().coerceIn(0, image.height - 1)
        val w = (region.width * scale).toInt().coerceIn(1, image.width - x)
        val h = (region.height * scale).toInt().coerceIn(1, image.height - y)
        val out: BufferedImage = image.getSubimage(x, y, w, h)
        val dir = System.getenv("CIACOLA_180_EVIDENCE_DIR")?.let(::File) ?: evidenceDir
        dir.mkdirs()
        val file = File(dir, "$name.png")
        ImageIO.write(out, "png", file)
        println("NO_RAW_IDS_EVIDENCE ${file.absolutePath}")
    }

    private suspend fun <T : Any> ComposeAutomator.waitUntilNotNull(description: String, block: () -> T?): T {
        var found: T? = null
        waitUntil(description = description, timeout = 5.seconds) { block().also { found = it } != null }
        return checkNotNull(found)
    }

    private fun editMenuFirstItem(bar: JMenuBar): String {
        val edit = (0 until bar.menuCount).map { bar.getMenu(it) }.single { it.text == "Edit" }
        return edit.getItem(0).text
    }

    private companion object {
        const val PROSE = "s1:prose"
    }
}

/** Composes Studio's menus into [bar], a detached menu bar the test can read. */
@Composable
private fun EditMenuInto(bar: JMenuBar, studio: QaStudio) {
    val actions = StudioMenuActions(
        onOpenDeck = {},
        onExportPdf = {},
        onExportVideo = {},
        onExportSlideImage = {},
        isExporting = false,
        reducedMotion = false,
        onToggleReducedMotion = {},
        ambientLoopsPaused = false,
        onToggleAmbientLoopsPaused = {},
    )
    val sections = StudioMenuSections({}, {}, {}, {}, {}, {}, {}, {}, {})
    val parent = rememberCompositionContext()
    DisposableEffect(bar) {
        val composition = bar.setContent(parent) { StudioMenus(studio.studioWorkspace, actions, sections) }
        onDispose { composition.dispose() }
    }
}
