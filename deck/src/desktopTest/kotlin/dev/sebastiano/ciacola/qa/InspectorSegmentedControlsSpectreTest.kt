@file:OptIn(ComposeToolingApi::class)

package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.tooling.ComposeToolingApi
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextVerticalAligns
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.studio.clippedTextViolations
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.awt.event.KeyEvent
import java.io.File
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * The inspector's segmented controls in a real Studio window, in both themes, at inspector widths of
 * 388, 360 and 320 dp:
 * - Layout and Vertical (a text area), Geometry (a shape), Fit (a code block), and Morph by (a
 *   text area) and Repeat (a loop) in the Animate pane draw every label whole. The check reads the text layout each
 *   label produced ([clippedTextViolations]) while the inspector scrolls past every control.
 * - Repeat shows segments at 388 dp. Narrower, it shows segments only while they fit whole.
 * - Tab moves keyboard focus into the Vertical control, which shows a focus ring, and the arrow
 *   keys change its value. The Animate pane's Morph by control takes focus, and the arrow keys
 *   change its value too.
 *
 * Crops of each control go to the QA evidence directory; each path is printed as
 * `SEGMENTED_EVIDENCE`.
 */
class InspectorSegmentedControlsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun labelsStayWholeAtEveryWidthInDarkTheme(): Unit = runSpectreTest(timeout = 240.seconds) {
        labelsStayWholeAtEveryWidth(DeckThemePreset.StageDark)
    }

    @Test
    fun labelsStayWholeAtEveryWidthInLightTheme(): Unit = runSpectreTest(timeout = 240.seconds) {
        labelsStayWholeAtEveryWidth(DeckThemePreset.KeynoteLight)
    }

    @Test
    fun keyboardFocusReachesAndChangesTheControlsInDarkTheme(): Unit = runSpectreTest(timeout = 120.seconds) {
        keyboardFocusReachesAndChangesTheControls(DeckThemePreset.StageDark)
    }

    @Test
    fun keyboardFocusReachesAndChangesTheControlsInLightTheme(): Unit = runSpectreTest(timeout = 120.seconds) {
        keyboardFocusReachesAndChangesTheControls(DeckThemePreset.KeynoteLight)
    }

    private suspend fun labelsStayWholeAtEveryWidth(preset: DeckThemePreset) {
        val theme = preset.label()
        with(launch(preset, "segmented-$theme")) {
            val loopId = controller.snapshot.trackRefsByTrackId.values
                .filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>().first().loopId
            val found = mutableListOf<String>()
            for (width in listOf(388, 360, 320)) {
                onUi { studioWorkspace.inspectorWidthDp = width.toFloat() }
                settle()
                val inspector = boundsOf("ciacola-studio-unified-inspector")
                println("SEGMENTED $theme width=$width inspector=$inspector")
                assertTrue(abs(inspector.width - width) <= 1, "the inspector is $width dp wide: $inspector")

                for (nodeId in listOf("area", "shape", "code")) {
                    onUi {
                        studioWorkspace.activeTab = StudioInspectorTab.Design
                        elementController.selectNode(nodeId)
                    }
                    settle()
                    found += scanForClippedLabels("$theme ${width}dp, $nodeId selected", "ciacola-doc-element-inspector")
                }
                cropRows("segmented-$theme-$width-area", "area", "ciacola-doc-text-vertical-top", "ciacola-doc-text-layout-area")

                // Morph by lives in the Animate pane's Morph section (#596).
                onUi {
                    studioWorkspace.activeTab = StudioInspectorTab.Animate
                    elementController.selectNode("area")
                }
                settle()
                val morphBy = automator.waitForNode(tag = "ciacola-animate-section-text-morph", timeout = 5.seconds)
                println("SEGMENTED $theme width=$width morph=${morphBy.boundsOnScreen}")
                found += scanForClippedLabels("$theme ${width}dp, area selected in Animate", "ciacola-studio-inspector-tab-pane")
                // Narrower, Morph by may become a dropdown, so crop the whole Morph section.
                scrollTo("ciacola-animate-section-text-morph", "ciacola-studio-inspector-tab-pane")
                saveCrop("segmented-$theme-$width-morph-by.png", rowBounds("ciacola-animate-section-text-morph"), padding = 6)

                onUi {
                    studioWorkspace.activeTab = StudioInspectorTab.Animate
                    controller.selectLoop(loopId)
                }
                settle()
                val forever = unmergedNode("ciacola-loop-repeat-forever-$loopId")
                val repeat = automator.waitForNode(tag = "ciacola-loop-repeat-$loopId", timeout = 5.seconds)
                println("SEGMENTED $theme width=$width repeat=${repeat.boundsOnScreen} segments=${forever != null}")
                // Narrower, Repeat shows segments while they fit whole and a dropdown when they do not:
                // with the real window's fonts they still fit at 360 dp. The scan below checks either way.
                if (width == 388) assertNotNull(forever, "Repeat shows segments at 388 dp")
                found += scanForClippedLabels("$theme ${width}dp, loop selected", "ciacola-studio-inspector-tab-pane")
                saveCrop("segmented-$theme-$width-repeat.png", checkNotNull(repeat.boundsOnScreen), padding = 6)
            }
            assertTrue(found.isEmpty(), "Inspector labels drawn cut off:\n" + found.distinct().joinToString("\n"))
        }
    }

    private suspend fun keyboardFocusReachesAndChangesTheControls(preset: DeckThemePreset) {
        val theme = preset.label()
        with(launch(preset, "segmented-keys-$theme")) {
            onUi {
                studioWorkspace.activeTab = StudioInspectorTab.Design
                elementController.selectNode("area")
            }
            settle()
            scrollTo("ciacola-doc-text-vertical-top", "ciacola-doc-element-inspector")

            // Focus the Layout control, then Tab: focus moves to the Vertical control.
            val layout = checkNotNull(segmentedControlHolding("ciacola-doc-text-layout-area")) { "the Layout segments" }
            onEdt { layout.config[SemanticsActions.RequestFocus].action?.invoke(); Unit }
            settle()
            assertTrue(focusedNodeTexts().contains("Text area"), "the Layout control takes focus: ${focusedNodeTexts()}")
            automator.pressKey(KeyEvent.VK_TAB)
            settle()
            assertTrue(focusedNodeTexts().containsAll(listOf("Top", "Middle", "Bottom")), "Tab moves focus to the Vertical control: ${focusedNodeTexts()}")
            saveCrop("segmented-keys-$theme-1-vertical-focused.png", rowBounds("ciacola-doc-text-vertical-top"), padding = 8)
            automator.pressKey(KeyEvent.VK_RIGHT)
            settle()
            delay(200)
            assertEquals(TextVerticalAligns.BOTTOM, textOf("area")?.verticalAlign, "Right moves Vertical from Middle to Bottom")
            saveCrop("segmented-keys-$theme-2-vertical-bottom.png", rowBounds("ciacola-doc-text-vertical-top"), padding = 8)

            // Morph by lives in the Animate pane's Morph section (#596). It takes focus, and Right
            // moves it from Whole to Paragraph.
            onUi {
                studioWorkspace.activeTab = StudioInspectorTab.Animate
                elementController.selectNode("area")
            }
            settle()
            automator.waitForNode(tag = "ciacola-animate-section-text-morph", timeout = 5.seconds)
            scrollTo("ciacola-animate-text-morph-by-whole", "ciacola-studio-inspector-tab-pane")
            val morphBy = checkNotNull(segmentedControlHolding("ciacola-animate-text-morph-by-whole")) { "the Morph by segments" }
            onEdt { morphBy.config[SemanticsActions.RequestFocus].action?.invoke(); Unit }
            settle()
            assertTrue(focusedNodeTexts().containsAll(listOf("Whole", "Paragraph")), "the Morph by control takes focus: ${focusedNodeTexts()}")
            saveCrop("segmented-keys-$theme-3-morph-focused.png", rowBounds("ciacola-animate-text-morph-by-whole"), padding = 8)
            automator.pressKey(KeyEvent.VK_RIGHT)
            settle()
            delay(200)
            assertEquals(MorphBy.Paragraph, textOf("area")?.morph?.by, "Right moves Morph by from Whole to Paragraph")
            saveCrop("segmented-keys-$theme-4-morph-paragraph.png", rowBounds("ciacola-animate-text-morph-by-whole"), padding = 8)
        }
    }

    private fun launch(preset: DeckThemePreset, worker: String): QaStudio =
        qa.launchStudio(preset = preset, worker = worker, documentFactory = { fixture() to specimens })

    private fun fixture(): DeckDocument = DeckDocument(
        id = "segmented-controls-fixture",
        title = "Segmented Controls Fixture",
        defaultTheme = "dark",
        themes = mapOf(
            "dark" to DeckThemeSpec(preset = "stageDark"),
            "light" to DeckThemeSpec(preset = "keynoteLight"),
        ),
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "Controls",
                background = Fill.Solid("#111827"),
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "area",
                        frame = FrameSpec(x = 100.0, y = 100.0, w = 800.0, h = 300.0),
                        text = TextPayload(
                            value = RichTextValue.Plain("A text area"),
                            size = 48.0,
                            layout = TextLayouts.AREA,
                            verticalAlign = TextVerticalAligns.MIDDLE,
                        ),
                    ),
                    NodeSpec(
                        id = "shape",
                        frame = FrameSpec(x = 1000.0, y = 100.0, w = 300.0, h = 200.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#4B5563")),
                    ),
                    NodeSpec(
                        id = "code",
                        frame = FrameSpec(x = 1000.0, y = 400.0, w = 700.0, h = 300.0),
                        code = CodePayload(value = "fun main() = println(\"hi\")", language = "kotlin"),
                    ),
                    NodeSpec(
                        id = "pulse",
                        frame = FrameSpec(x = 100.0, y = 600.0, w = 300.0, h = 200.0),
                        specimen = SpecimenPayload(ref = "demo.pulse"),
                    ),
                ),
            ),
        ),
    )

    private val specimens = deckSpecimens {
        specimen("demo.pulse", "Pulse field") {
            loop(name = "ambient", label = "Ambient pulse", periodMs = 4_000L)
            content {}
        }
    }

    private fun QaStudio.textOf(nodeId: String): TextPayload? =
        store.document.slides.first().nodes.first { it.id == nodeId }.text

    private fun QaStudio.boundsOf(tag: String): Rectangle =
        checkNotNull(automator.findOneByTestTag(tag)?.boundsOnScreen) { "$tag is on screen" }

    /**
     * Scrolls the pane tagged [paneTag] from its top to its end. At each step it collects the labels
     * inside the inspector that [clippedTextViolations] reports as cut.
     */
    private suspend fun QaStudio.scanForClippedLabels(state: String, paneTag: String): List<String> {
        val inspector = boundsOf("ciacola-studio-unified-inspector")
        val pane = automator.findOneByTestTag(paneTag)?.boundsOnScreen ?: inspector
        val wheel = inputFor(window)
        wheel.mouseMove(pane.x + pane.width / 2, pane.y + 80)
        repeat(30) { wheel.mouseWheel(-1) }
        delay(100)
        settle()
        val out = mutableListOf<String>()
        var lastSignature = ""
        for (step in 0 until 40) {
            val (violations, signature) = onEdt { auditInspector() }
            out += violations.map { "[$state] $it" }
            if (signature == lastSignature && step > 0) break
            lastSignature = signature
            wheel.mouseMove(pane.x + pane.width / 2, pane.y + 80)
            wheel.mouseWheel(2)
            delay(60)
            settle()
        }
        return out
    }

    /**
     * The cut labels in the inspector, and a signature of where its labels sit (so a scan stops once
     * scrolling no longer moves them).
     */
    private fun QaStudio.auditInspector(): Pair<List<String>, String> {
        val inspector = checkNotNull(unmergedNode("ciacola-studio-unified-inspector")) { "the inspector" }
        val labels = mutableListOf<String>()
        fun visit(node: SemanticsNode) {
            val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
            if (!text.isNullOrBlank()) labels += "$text@${node.boundsInRoot.top.roundToInt()}"
            node.children.forEach(::visit)
        }
        visit(inspector)
        return clippedTextViolations(inspector) to labels.joinToString("|")
    }

    /**
     * The node tagged [tag] in the unmerged semantics tree. A tag on the text inside a Jewel segment
     * is merged away in the tree the automator reads, because the segment merges its descendants.
     */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun QaStudio.unmergedNode(tag: String): SemanticsNode? = onEdt {
        fun find(node: SemanticsNode): SemanticsNode? =
            if (node.config.getOrNull(SemanticsProperties.TestTag) == tag) node else node.children.firstNotNullOfOrNull(::find)
        window.semanticsOwners.firstNotNullOfOrNull { find(it.unmergedRootSemanticsNode) }
    }

    /** Screen bounds of the node tagged [tag], read from the unmerged tree (see [unmergedNode]). */
    private fun QaStudio.tagBounds(tag: String): Rectangle? {
        automator.findOneByTestTag(tag)?.boundsOnScreen?.let { return it }
        val node = unmergedNode(tag) ?: return null
        // Map window pixels to screen points with a node both trees know.
        val anchor = checkNotNull(automator.findOneByTestTag("ciacola-studio-unified-inspector"))
        val screen = checkNotNull(anchor.boundsOnScreen)
        val inWindow = anchor.boundsInWindow
        val scale = screen.width / inWindow.width.toDouble()
        val r = onEdt { node.boundsInWindow }
        if (r.width <= 0f || r.height <= 0f) return null
        return Rectangle(
            (screen.x + (r.left - inWindow.left) * scale).roundToInt(),
            (screen.y + (r.top - inWindow.top) * scale).roundToInt(),
            (r.width * scale).roundToInt(),
            (r.height * scale).roundToInt(),
        )
    }

    /** The focusable segmented control (a selectable group) that holds the node tagged [tag]. */
    private fun QaStudio.segmentedControlHolding(tag: String): SemanticsNode? = onEdt {
        var node = unmergedNode(tag)
        while (node != null && !(node.config.contains(SemanticsProperties.SelectableGroup) && node.config.contains(SemanticsActions.RequestFocus))) {
            node = node.parent
        }
        node
    }

    /** The texts under the focused node, or an empty list when nothing in the window has focus. */
    @OptIn(ExperimentalComposeUiApi::class)
    private suspend fun QaStudio.focusedNodeTexts(): List<String> = onEdt {
        fun texts(node: SemanticsNode): List<String> =
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + node.children.flatMap(::texts)
        fun focused(node: SemanticsNode): SemanticsNode? =
            if (node.config.getOrNull(SemanticsProperties.Focused) == true) node else node.children.firstNotNullOfOrNull(::focused)
        window.semanticsOwners.firstNotNullOfOrNull { focused(it.unmergedRootSemanticsNode) }?.let(::texts).orEmpty()
    }

    /** The row of the control that holds the node tagged [tag]: the inspector's width, at that node's height. */
    private fun QaStudio.rowBounds(tag: String): Rectangle {
        val inspector = boundsOf("ciacola-studio-unified-inspector")
        val node = checkNotNull(tagBounds(tag)) { "$tag is on screen" }
        return Rectangle(inspector.x, node.y, inspector.width, node.height)
    }

    private suspend fun QaStudio.scrollTo(tag: String, paneTag: String) {
        val pane = boundsOf(paneTag)
        val content = window.contentPane.let { Rectangle(it.locationOnScreen, it.size) }
        val wheel = inputFor(window)
        repeat(40) {
            val box = tagBounds(tag)
            if (box != null && box.height > 4 && box.y > pane.y + 40 && box.y + box.height < content.y + content.height - 280) return
            wheel.mouseMove(pane.x + pane.width / 2, pane.y + 80)
            wheel.mouseWheel(1)
            delay(60)
            settle()
        }
    }

    private suspend fun QaStudio.cropRows(name: String, nodeId: String, vararg tags: String) {
        scrollTo(tags.first(), "ciacola-doc-element-inspector")
        val boxes = tags.mapNotNull { tagBounds(it) }
        if (boxes.isEmpty()) return
        val inspector = boundsOf("ciacola-studio-unified-inspector")
        val top = boxes.minOf { it.y }
        val bottom = boxes.maxOf { it.y + it.height }
        saveCrop("$name.png", Rectangle(inspector.x, top, inspector.width, bottom - top), padding = 8)
        println("SEGMENTED crop $nodeId $name")
    }

    private suspend fun QaStudio.saveCrop(name: String, area: Rectangle, padding: Int) {
        val image = screenshot()
        val origin = window.contentPane.locationOnScreen
        val scale = image.width.toDouble() / window.contentPane.width
        fun px(v: Int) = (v * scale).roundToInt()
        val left = px(area.x - origin.x - padding).coerceIn(0, image.width - 1)
        val top = px(area.y - origin.y - padding).coerceIn(0, image.height - 1)
        val right = px(area.x + area.width - origin.x + padding).coerceIn(left + 1, image.width)
        val bottom = px(area.y + area.height - origin.y + padding).coerceIn(top + 1, image.height)
        val file = File(evidenceDir, name).also { it.parentFile.mkdirs() }
        ImageIO.write(image.getSubimage(left, top, right - left, bottom - top), "png", file)
        println("SEGMENTED_EVIDENCE ${file.absolutePath}")
    }

    private fun <T> onEdt(block: () -> T): T {
        if (SwingUtilities.isEventDispatchThread()) return block()
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    private fun DeckThemePreset.label(): String = if (this == DeckThemePreset.KeynoteLight) "light" else "dark"
}
