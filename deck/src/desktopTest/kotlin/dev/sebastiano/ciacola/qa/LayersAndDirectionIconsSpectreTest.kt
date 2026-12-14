@file:OptIn(ComposeToolingApi::class)

package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.tooling.ComposeToolingApi
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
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
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * The Layers tree's row icons and the Animate pane's Direction icons (#201) in a real Studio window,
 * on slide 5 of the foundation sample deck, in the dark and the light theme:
 * - The Layers section and the Direction row are cropped to the capture directory
 *   (`CIACOLA_SPECTRE_CAPTURE_DIR`, else the QA evidence directory). Each path is printed as
 *   `GLYPH_ICONS_EVIDENCE`.
 * - Every Layers row on the slide draws an icon and no text glyph for its kind.
 * - Each Direction segment draws an icon, no text, and has the direction's name as its accessible name.
 * - The Direction control is one Tab stop: Right picks the next direction and Left picks it back.
 */
class LayersAndDirectionIconsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun layersAndDirectionIconsInTheDarkTheme(): Unit = runSpectreTest(timeout = 240.seconds) {
        drive(DeckThemePreset.StageDark, "dark")
    }

    @Test
    fun layersAndDirectionIconsInTheLightTheme(): Unit = runSpectreTest(timeout = 240.seconds) {
        drive(DeckThemePreset.KeynoteLight, "light")
    }

    private suspend fun drive(preset: DeckThemePreset, theme: String) {
        val studio = qa.launchStudio(preset = preset, deckId = "foundation", worker = "glyph-icons-$theme")
        try {
            with(studio) {
                // Captures first, so they exist even if a later check fails. The last build shows every layer.
                restOnBeat(SLIDE, 4)
                onUi {
                    studioWorkspace.activeTab = StudioInspectorTab.Design
                    elementController.selectNode(BUILD_NODE)
                }
                settle()
                automator.waitForNode(tag = "ciacola-doc-node-item-$BUILD_NODE", timeout = 5.seconds)
                val layers = checkNotNull(automator.findOneByTestTag("ciacola-doc-inspector-node-picker")?.boundsOnScreen) { "the Layers section" }
                saveCrop("$theme-layers.png", layers)
                val shownRows = rowIds().filter { unmergedNode("ciacola-doc-node-item-$it") != null }

                selectBuildTrack()
                val direction = assertNotNull(tagBounds("ciacola-track-direction"), "the Direction row")
                saveCrop("$theme-direction.png", direction)

                // Every Layers row draws an icon for its kind, and no text glyph beside its name.
                onUi {
                    studioWorkspace.activeTab = StudioInspectorTab.Design
                    elementController.selectNode(BUILD_NODE)
                }
                settle()
                automator.waitForNode(tag = "ciacola-doc-node-item-$BUILD_NODE", timeout = 5.seconds)
                check(shownRows.size >= 5) { "the Layers section shows the slide's rows: $shownRows" }
                for (id in shownRows) {
                    val icon = assertNotNull(unmergedNode("ciacola-doc-node-icon-$id"), "the $id row draws an icon")
                    assertNull(onEdt { icon.textUnder() }, "the $id row's icon is not text")
                    val row = assertNotNull(unmergedNode("ciacola-doc-node-item-$id"), "the $id row")
                    val name = onEdt { row.config.getOrNull(SemanticsProperties.ContentDescription) }.orEmpty().joinToString()
                    check(name.contains(", ")) { "the $id row's accessible name says its name and kind: '$name'" }
                }

                // Each Direction segment is an icon with the direction's name.
                selectBuildTrack()
                assertNotNull(unmergedNode("ciacola-track-direction-segments"), "the Direction row shows segments")
                for ((id, name) in DIRECTIONS) {
                    val segment = assertNotNull(unmergedNode("ciacola-track-direction-$id"), "the $id segment")
                    assertNull(onEdt { segment.textUnder() }, "the $id segment draws an icon, not a text glyph")
                    assertEquals(
                        listOf(name),
                        onEdt { segment.config.getOrNull(SemanticsProperties.ContentDescription) },
                        "the $id segment's accessible name",
                    )
                }

                // One Tab stop: Right picks the next direction, Left picks it back.
                assertEquals("up", buildDirection(), "the sample build moves up")
                val control = assertNotNull(segmentedControlHolding("ciacola-track-direction-up"), "the Direction segments")
                onEdt { control.config[SemanticsActions.RequestFocus].action?.invoke(); Unit }
                settle()
                automator.pressKey(KeyEvent.VK_RIGHT)
                settle()
                delay(200)
                assertEquals("right", buildDirection(), "Right picks the next direction")
                saveCrop("$theme-direction-keys.png", checkNotNull(tagBounds("ciacola-track-direction")))
                automator.pressKey(KeyEvent.VK_LEFT)
                settle()
                delay(200)
                assertEquals("up", buildDirection(), "Left picks the direction back")
            }
        } finally {
            studio.close()
        }
    }

    private suspend fun QaStudio.selectBuildTrack() {
        onUi {
            val track = controller.snapshot.trackRefsByTrackId.values
                .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                .single { it.nodeId == BUILD_NODE && it.buildIndex == 0 }
            controller.selectTrack(track.trackId)
            studioWorkspace.activeTab = StudioInspectorTab.Animate
        }
        settle()
        automator.waitForNode(tag = "ciacola-animate-section-track-effect", timeout = 5.seconds)
        settle()
    }

    private fun QaStudio.buildDirection(): String? {
        fun find(nodes: List<NodeSpec>): NodeSpec? = nodes.firstNotNullOfOrNull { if (it.id == BUILD_NODE) it else find(it.children) }
        return (checkNotNull(find(store.document.slides[SLIDE].nodes)).builds.first() as Build.Enter).direction
    }

    private fun QaStudio.rowIds(): List<String> {
        val out = ArrayList<String>()
        fun visit(nodes: List<NodeSpec>) {
            nodes.forEach { out += it.id; visit(it.children) }
        }
        visit(store.document.slides[SLIDE].nodes)
        return out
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
        println("GLYPH_ICONS_EVIDENCE ${file.absolutePath}")
    }

    private fun <T> onEdt(block: () -> T): T {
        if (SwingUtilities.isEventDispatchThread()) return block()
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    private companion object {
        /** Slide 5 of the foundation deck: a loupe, text, a line, a rectangle, specimens, code and a connector. */
        const val SLIDE = 4

        /** A specimen that enters with Fade move, upwards: its effect has all eight directions. */
        const val BUILD_NODE = "s5:row-web"

        val DIRECTIONS = listOf(
            "left" to "Left", "up" to "Up", "right" to "Right", "down" to "Down",
            "upLeft" to "Up left", "upRight" to "Up right", "downLeft" to "Down left", "downRight" to "Down right",
        )
    }
}
