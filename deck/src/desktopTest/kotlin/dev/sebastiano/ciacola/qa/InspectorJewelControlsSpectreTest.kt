@file:OptIn(ComposeToolingApi::class)

package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.tooling.ComposeToolingApi
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.awt.event.KeyEvent
import java.io.File
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * The Design pane's stock Jewel controls (#152, #201) in a real Studio window on the foundation sample
 * deck, in the dark and the light theme:
 * - The Layout section (Apply to, the align and distribute icons, and the Rotation and Scale fields),
 *   the text alignment buttons, the code Fit control and the shape Geometry and Cap controls are cropped
 *   to the capture directory (`CIACOLA_SPECTRE_CAPTURE_DIR`, else the QA evidence directory). Each path
 *   is printed as `INSPECTOR_JEWEL_EVIDENCE`.
 * - The Rotation and Scale labels are icons, with no text glyph.
 * - The Fit control is one Tab stop: Right picks the next fit.
 * - The text alignment buttons are one Tab stop: Right moves the highlight, Space and Enter pick it.
 */
class InspectorJewelControlsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun theInspectorControlsWorkInTheDarkTheme(): Unit = runSpectreTest(timeout = 240.seconds) {
        drive(DeckThemePreset.StageDark, "dark")
    }

    @Test
    fun theInspectorControlsWorkInTheLightTheme(): Unit = runSpectreTest(timeout = 240.seconds) {
        drive(DeckThemePreset.KeynoteLight, "light")
    }

    private suspend fun drive(preset: DeckThemePreset, theme: String) {
        val studio = qa.launchStudio(preset = preset, deckId = "foundation", worker = "inspector-jewel-$theme")
        try {
            with(studio) {
                // Captures first, so they exist even if a later check fails.
                restOnBeat(0, 1)
                select("s1:eyebrow")
                scrollTo("ciacola-doc-inspector-frame-section")
                saveCrop("$theme-layout.png", checkNotNull(tagBounds("ciacola-doc-inspector-frame-section")))
                scrollTo("ciacola-doc-text-align-start")
                saveCrop("$theme-text-align.png", rowBounds("ciacola-doc-text-align-start"))

                restOnBeat(3, 0)
                select("s4:code")
                scrollTo("ciacola-doc-code-fit-default")
                saveCrop("$theme-code-fit.png", rowBounds("ciacola-doc-code-fit-default"))

                // The callout and the strikeout appear on later builds: the last build shows both.
                restOnBeat(4, 4)
                select("s5:warp-callout")
                scrollTo("ciacola-doc-shape-geometry-rect")
                saveCrop("$theme-shape-geometry.png", rowBounds("ciacola-doc-shape-geometry-rect"))
                select("s5:headline-strikeout")
                scrollTo("ciacola-doc-shape-stroke-cap-round")
                saveCrop("$theme-shape-cap.png", rowBounds("ciacola-doc-shape-stroke-cap-round"))

                // The Rotation and Scale labels are icons: no glyph text is drawn for them.
                restOnBeat(0, 0)
                select("s1:eyebrow")
                scrollTo("ciacola-doc-inspector-frame-section")
                for (tag in listOf("ciacola-scrub-label-ciacola-doc-rotation", "ciacola-scrub-label-ciacola-doc-scale")) {
                    val label = assertNotNull(unmergedNode(tag), "$tag is in the Layout section")
                    assertNull(onEdt { label.textUnder() }, "$tag draws an icon, not a text glyph")
                }

                // Text alignment: one Tab stop, Right moves the highlight, Space and Enter pick it.
                scrollTo("ciacola-doc-text-align-start")
                val align = assertNotNull(unmergedNode("ciacola-doc-text-align"), "the text alignment group")
                onEdt { align.config[SemanticsActions.RequestFocus].action?.invoke(); Unit }
                settle()
                automator.pressKey(KeyEvent.VK_RIGHT)
                automator.pressKey(KeyEvent.VK_SPACE)
                settle()
                delay(200)
                assertEquals("center", node(0, "s1:eyebrow").text?.align, "Right then Space picks Align center")
                saveCrop("$theme-text-align-keys.png", rowBounds("ciacola-doc-text-align-start"))
                automator.pressKey(KeyEvent.VK_RIGHT)
                automator.pressKey(KeyEvent.VK_ENTER)
                settle()
                delay(200)
                assertEquals("end", node(0, "s1:eyebrow").text?.align, "Right then Enter picks Align right")

                // Code Fit: one Tab stop, and Right picks the next fit.
                restOnBeat(3, 0)
                select("s4:code")
                scrollTo("ciacola-doc-code-fit-default")
                val fit = assertNotNull(segmentedControlHolding("ciacola-doc-code-fit-default"), "the Fit segments")
                onEdt { fit.config[SemanticsActions.RequestFocus].action?.invoke(); Unit }
                settle()
                // The sample deck's code block starts on Fill width.
                assertEquals("fillWidth", node(3, "s4:code").code?.fit, "the sample code block starts on Fill width")
                automator.pressKey(KeyEvent.VK_RIGHT)
                settle()
                delay(200)
                assertEquals("compact", node(3, "s4:code").code?.fit, "Right moves Fit from Fill width to Compact, one step")
                saveCrop("$theme-code-fit-keys.png", rowBounds("ciacola-doc-code-fit-default"))
                automator.pressKey(KeyEvent.VK_LEFT)
                settle()
                delay(200)
                assertEquals("fillWidth", node(3, "s4:code").code?.fit, "Left moves Fit back to Fill width")
            }
        } finally {
            studio.close()
        }
    }

    private suspend fun QaStudio.select(nodeId: String) {
        onUi {
            studioWorkspace.activeTab = StudioInspectorTab.Design
            elementController.selectNode(nodeId)
        }
        settle()
    }

    private fun QaStudio.node(slide: Int, id: String): NodeSpec {
        fun find(nodes: List<NodeSpec>): NodeSpec? = nodes.firstNotNullOfOrNull { if (it.id == id) it else find(it.children) }
        return checkNotNull(find(store.document.slides[slide].nodes)) { "$id is on slide ${slide + 1}" }
    }

    private fun SemanticsNode.textUnder(): String? {
        val own = config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
        return own ?: children.firstNotNullOfOrNull { it.textUnder() }
    }

    /** The node tagged [tag] in the unmerged semantics tree, where tags inside merged controls stay visible. */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun QaStudio.unmergedNode(tag: String): SemanticsNode? = onEdt {
        fun find(node: SemanticsNode): SemanticsNode? =
            if (node.config.getOrNull(SemanticsProperties.TestTag) == tag) node else node.children.firstNotNullOfOrNull(::find)
        window.semanticsOwners.firstNotNullOfOrNull { find(it.unmergedRootSemanticsNode) }
    }

    /** The focusable segmented control (a selectable group) that holds the node tagged [tag]. */
    private fun QaStudio.segmentedControlHolding(tag: String): SemanticsNode? = onEdt {
        var node = unmergedNode(tag)
        while (node != null && !(node.config.contains(SemanticsProperties.SelectableGroup) && node.config.contains(SemanticsActions.RequestFocus))) {
            node = node.parent
        }
        node
    }

    /** Screen bounds of the node tagged [tag], read from the unmerged tree. */
    private fun QaStudio.tagBounds(tag: String): Rectangle? {
        val node = unmergedNode(tag) ?: return null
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

    /** The inspector's width, at the height of the node tagged [tag]. */
    private suspend fun QaStudio.rowBounds(tag: String): Rectangle {
        val inspector = checkNotNull(automator.findOneByTestTag("ciacola-studio-unified-inspector")?.boundsOnScreen)
        val node = tagBounds(tag) ?: run {
            saveCrop("debug-missing-$tag.png", inspector, padding = 0)
            error("$tag is on screen; selected ${elementController.selectedNodeIds}")
        }
        return Rectangle(inspector.x, node.y, inspector.width, node.height)
    }

    /** Scrolls the Design pane until the node tagged [tag] is whole and clear of the window's lower part. */
    private suspend fun QaStudio.scrollTo(tag: String) {
        val pane = checkNotNull(automator.findOneByTestTag("ciacola-doc-element-inspector")?.boundsOnScreen)
        val content = window.contentPane.let { Rectangle(it.locationOnScreen, it.size) }
        val wheel = inputFor(window)
        wheel.mouseMove(pane.x + pane.width / 2, pane.y + 80)
        repeat(30) { wheel.mouseWheel(-1) }
        delay(100)
        settle()
        repeat(40) {
            val box = tagBounds(tag)
            if (box != null && box.height > 4 && box.y > pane.y + 8 && box.y + box.height < content.y + content.height - 280) return
            wheel.mouseMove(pane.x + pane.width / 2, pane.y + 80)
            wheel.mouseWheel(1)
            delay(60)
            settle()
        }
    }

    private suspend fun QaStudio.saveCrop(name: String, area: Rectangle, padding: Int = 8) {
        // Rest the pointer on the stage, away from the inspector, so no hover tooltip covers the crop.
        val stage = automator.findOneByTestTag("ciacola-preview-viewport")?.boundsOnScreen
        if (stage != null) inputFor(window).mouseMove(stage.x + 4, stage.y + stage.height - 4)
        delay(400)
        settle()
        val image = screenshot()
        val origin = window.contentPane.locationOnScreen
        val scale = image.width.toDouble() / window.contentPane.width
        fun px(v: Int) = (v * scale).roundToInt()
        val left = px(area.x - origin.x - padding).coerceIn(0, image.width - 1)
        val top = px(area.y - origin.y - padding).coerceIn(0, image.height - 1)
        val right = px(area.x + area.width - origin.x + padding).coerceIn(left + 1, image.width)
        val bottom = px(area.y + area.height - origin.y + padding).coerceIn(top + 1, image.height)
        val file = File(captureDir ?: evidenceDir, name).also { it.parentFile.mkdirs() }
        ImageIO.write(image.getSubimage(left, top, right - left, bottom - top), "png", file)
        println("INSPECTOR_JEWEL_EVIDENCE ${file.absolutePath}")
    }

    private fun <T> onEdt(block: () -> T): T {
        if (SwingUtilities.isEventDispatchThread()) return block()
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }
}
