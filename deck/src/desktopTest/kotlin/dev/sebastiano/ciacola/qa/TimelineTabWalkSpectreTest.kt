@file:OptIn(ComposeToolingApi::class)

package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.tooling.ComposeToolingApi
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.awt.event.KeyEvent
import java.io.File
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * Tab from the stage to the inspector in a real Studio window, with the 5-slide sample deck and the
 * timeline expanded (#510). Each press logs the node that holds the keyboard, as the issue measured.
 * The timeline's header band and its track list must be one stop each, so the inspector's tab strip
 * comes after a small, fixed number of presses. The strip is a Jewel `TabStrip`: it is one Tab stop,
 * and the arrow keys move between Design and Animate inside it (#152).
 *
 * The walk goes to `TAB_WALK_LOG` in the QA evidence directory. Crops of the focused header band
 * and track list go there too; each path is printed as `TAB_WALK_EVIDENCE`.
 */
class TimelineTabWalkSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun tabFromTheStageReachesTheInspectorTabStripPastOneHeaderStopAndOneTrackStop(): Unit = runSpectreTest(timeout = 180.seconds) {
        with(qa.launchStudio(worker = "tab-walk", timelineExpanded = true)) {
            onUi { studioWorkspace.activeTab = StudioInspectorTab.Design }
            settle()
            onEdt { review.stageFocusRequester.requestFocus() }
            automator.waitUntil(description = "the stage holds the keyboard", timeout = 5.seconds) { review.stageHasFocus }
            settle()

            val walk = mutableListOf<String>()
            var stripAt = -1
            var bandCaptured = false
            var tracksCaptured = false
            for (press in 1..MAX_PRESSES) {
                automator.pressKey(KeyEvent.VK_TAB)
                settle()
                val node = focusedNode()
                val tag = node?.config?.getOrNull(SemanticsProperties.TestTag)
                walk += "$press ${node.describe()}"
                if (!bandCaptured && (tag == BAND || tag?.startsWith("ciacola-header-") == true)) {
                    bandCaptured = true
                    // Move once inside the band, so the ring sits on a build step, not on its first item.
                    if (tag == BAND) automator.pressKey(KeyEvent.VK_RIGHT)
                    settle()
                    saveCrop("tab-walk-header-band.png", checkNotNull(boundsOf(BAND)), padding = 6)
                }
                if (!tracksCaptured && (tag == TRACKS || tag?.startsWith("ciacola-doc-track-row-") == true)) {
                    tracksCaptured = true
                    saveCrop("tab-walk-track-list.png", checkNotNull(boundsOf(TRACKS)), padding = 6)
                }
                if (tag == STRIP) {
                    stripAt = press
                    break
                }
            }
            check(stripAt > 0) { "Tab reaches the inspector tab strip within $MAX_PRESSES presses: $walk" }

            // Inside the strip, the arrows move the selection and the keyboard stays on the strip.
            val startTab = onUi { studioWorkspace.activeTab }
            automator.pressKey(KeyEvent.VK_RIGHT)
            settle()
            val afterRight = onUi { studioWorkspace.activeTab }
            val focusAfterRight = focusedNode()?.config?.getOrNull(SemanticsProperties.TestTag)
            walk += "→ ${focusedNode().describe()}"
            automator.pressKey(KeyEvent.VK_LEFT)
            settle()
            val afterLeft = onUi { studioWorkspace.activeTab }
            val focusAfterLeft = focusedNode()?.config?.getOrNull(SemanticsProperties.TestTag)
            walk += "← ${focusedNode().describe()}"

            // The next Tab leaves the strip: Design and Animate are not separate stops.
            automator.pressKey(KeyEvent.VK_TAB)
            settle()
            val next = focusedNode()
            val nextTag = next?.config?.getOrNull(SemanticsProperties.TestTag)
            walk += "${stripAt + 1} ${next.describe()}"
            val log = File(evidenceDir, "tab-walk.txt").also { it.parentFile.mkdirs() }
            log.writeText(walk.joinToString("\n", postfix = "\n"))
            println("TAB_WALK_LOG ${log.absolutePath}")
            walk.forEach { println("TAB_WALK $it") }
            println("TAB_WALK strip=$stripAt start=$startTab right=$afterRight left=$afterLeft next=$nextTag")

            assertEquals(StudioInspectorTab.Design, startTab, "the walk starts on the Design tab")
            assertEquals(StudioInspectorTab.Animate, afterRight, "→ in the strip selects Animate")
            assertEquals(StudioInspectorTab.Design, afterLeft, "← in the strip selects Design again")
            assertEquals(STRIP, focusAfterRight, "the strip keeps the keyboard after →")
            assertEquals(STRIP, focusAfterLeft, "the strip keeps the keyboard after ←")
            assertTrue(
                nextTag != STRIP && nextTag?.startsWith("ciacola-studio-tab-") != true,
                "the next Tab leaves the strip, so the tabs are one stop: $nextTag",
            )
            assertEquals(1, walk.count { it.contains(" $BAND") }, "the header band is one Tab stop")
            assertEquals(1, walk.count { it.contains(" $TRACKS") }, "the track list is one Tab stop")
            val items = walk.filter { it.contains(" ciacola-header-") || it.contains(" ciacola-doc-track-row-") || it.contains("insert-beat") }
            assertTrue(items.isEmpty(), "no header item or track row is a Tab stop of its own: $items")
            assertTrue(stripAt <= MAX_STOPS_TO_STRIP, "the inspector tab strip is $stripAt presses from the stage")
        }
    }

    /** The node that holds the keyboard, in the unmerged tree. */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun QaStudio.focusedNode(): SemanticsNode? = onEdt {
        fun focused(node: SemanticsNode): SemanticsNode? =
            if (node.config.getOrNull(SemanticsProperties.Focused) == true) node else node.children.firstNotNullOfOrNull(::focused)
        window.semanticsOwners.firstNotNullOfOrNull { focused(it.unmergedRootSemanticsNode) }
    }

    private fun SemanticsNode?.describe(): String {
        if (this == null) return "(nothing)"
        val tag = config.getOrNull(SemanticsProperties.TestTag)
        val name = config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
            ?: config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
        val state = config.getOrNull(SemanticsProperties.StateDescription)
        return listOfNotNull(tag, name, state?.let { "[$it]" }).joinToString(" ").ifEmpty { "(untagged)" }
    }

    private fun QaStudio.boundsOf(tag: String): Rectangle? = automator.findOneByTestTag(tag)?.boundsOnScreen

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
        println("TAB_WALK_EVIDENCE ${file.absolutePath}")
    }

    private fun <T> onEdt(block: () -> T): T {
        if (SwingUtilities.isEventDispatchThread()) return block()
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    private companion object {
        const val BAND = "ciacola-timeline-header-band"
        const val TRACKS = "ciacola-doc-timeline-track-list"
        const val STRIP = "ciacola-studio-tab-row"

        /** As many presses as the issue's measurement. */
        const val MAX_PRESSES = 60

        /** The stops between the stage and the inspector tab strip that do not depend on the deck, with room to spare. */
        const val MAX_STOPS_TO_STRIP = 25
    }
}
