@file:OptIn(ComposeToolingApi::class)

package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.tooling.ComposeToolingApi
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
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
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * The timeline transport bar's keyboard groups (#240), in a real Studio window on the foundation
 * sample deck, with real key presses:
 * - the transport group (Previous, Play, Next, the readout) is one Tab stop: `Home` skips the
 *   disabled Previous, `→` moves the highlight, and `Enter` on Next steps the playhead without
 *   playing;
 * - Tab leaves the group for the playback toggles;
 * - the zoom group (Zoom out, Zoom in) is one Tab stop, and `Enter` on Zoom in zooms in.
 *
 * The bar with each group highlighted is cropped to the capture directory
 * (`CIACOLA_SPECTRE_CAPTURE_DIR`, else the QA evidence directory). Each path is printed as
 * `TRANSPORT_KEYBOARD_EVIDENCE`.
 */
class TimelineTransportKeyboardSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun theTransportBarButtonGroupsAreOneTabStopEach(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(preset = DeckThemePreset.StageDark, deckId = "foundation", worker = "transport-keyboard")
        try {
            with(studio) {
                openTimeline()
                onUi { controller.seekToMs(0) }
                settle()
                val keys = inputFor(window)

                // The transport group takes the keyboard as one Tab stop.
                focusGroup(TRANSPORT)
                keys.tap(KeyEvent.VK_HOME)
                settle()
                assertTrue(state(TRANSPORT).startsWith("Play, "), "Home skips the disabled Previous: ${state(TRANSPORT)}")
                keys.tap(KeyEvent.VK_RIGHT)
                settle()
                assertTrue(state(TRANSPORT).startsWith("Next Build Step, "), "Right highlights Next: ${state(TRANSPORT)}")
                saveCrop("transport-group-next-highlighted.png", checkNotNull(tagBounds(BAR)))

                val before = controller.playheadMs
                keys.tap(KeyEvent.VK_ENTER)
                settle()
                delay(300)
                settle()
                assertTrue(controller.playheadMs > before, "Enter on Next steps the playhead: $before -> ${controller.playheadMs}")
                assertFalse(controller.isPlaying, "Enter on Next does not play")
                assertEquals(TRANSPORT, focusedTag(), "the group keeps the keyboard")

                // One Tab leaves the whole group.
                keys.tap(KeyEvent.VK_TAB)
                settle()
                assertEquals("ciacola-timeline-playback-toggles", focusedTag(), "Tab leaves the transport group")

                // The zoom group: Zoom out and Zoom in are one Tab stop too.
                focusGroup(ZOOM)
                keys.tap(KeyEvent.VK_END)
                settle()
                assertTrue(state(ZOOM).startsWith("Zoom in, "), "End highlights Zoom in: ${state(ZOOM)}")
                saveCrop("transport-zoom-group-zoom-in-highlighted.png", checkNotNull(tagBounds(BAR)))
                val zoomBefore = onUi { controller.viewport.dpPerMs }
                keys.tap(KeyEvent.VK_ENTER)
                settle()
                delay(500)
                settle()
                val zoomAfter = onUi { controller.viewport.dpPerMs }
                assertTrue(zoomAfter > zoomBefore, "Enter on Zoom in zooms in: $zoomBefore -> $zoomAfter")
                keys.tap(KeyEvent.VK_TAB)
                settle()
                assertEquals("ciacola-timeline-zoom-slider", focusedTag(), "the zoom slider is the next Tab stop")
            }
        } finally {
            studio.close()
        }
    }

    private suspend fun QaStudio.focusGroup(tag: String) {
        val node = checkNotNull(unmergedNode(tag)) { "$tag is on screen" }
        assertEquals(true, onEdt { node.config[SemanticsActions.RequestFocus].action?.invoke() }, "$tag takes the keyboard")
        settle()
        assertEquals(tag, focusedTag(), "$tag keeps the keyboard")
    }

    private fun QaStudio.state(tag: String): String =
        unmergedNode(tag)?.let { node -> onEdt { node.config.getOrNull(SemanticsProperties.StateDescription) } }.orEmpty()

    /** The test tag of the focused node, or of its nearest tagged ancestor. */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun QaStudio.focusedTag(): String? = onEdt {
        fun find(node: SemanticsNode): SemanticsNode? =
            if (node.config.getOrNull(SemanticsProperties.Focused) == true) node else node.children.firstNotNullOfOrNull(::find)
        var node = window.semanticsOwners.firstNotNullOfOrNull { find(it.unmergedRootSemanticsNode) }
        var tag: String? = null
        while (node != null && tag == null) {
            tag = node.config.getOrNull(SemanticsProperties.TestTag)
            node = node.parent
        }
        tag
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun QaStudio.unmergedNode(tag: String): SemanticsNode? = onEdt {
        fun find(node: SemanticsNode): SemanticsNode? =
            if (node.config.getOrNull(SemanticsProperties.TestTag) == tag) node else node.children.firstNotNullOfOrNull(::find)
        window.semanticsOwners.firstNotNullOfOrNull { find(it.unmergedRootSemanticsNode) }
    }

    private fun QaStudio.tagBounds(tag: String): Rectangle? {
        val node = unmergedNode(tag) ?: return null
        val r = onEdt { node.boundsInWindow }
        if (r.width <= 0f || r.height <= 0f) return null
        return Rectangle(r.left.roundToInt(), r.top.roundToInt(), r.width.roundToInt(), r.height.roundToInt())
    }

    private suspend fun QaStudio.saveCrop(name: String, area: Rectangle, padding: Int = 8) {
        // Rest the pointer in a corner of the window, so no hover tooltip covers the crop.
        val content = window.contentPane
        inputFor(window).mouseMove(content.locationOnScreen.x + 2, content.locationOnScreen.y + content.height - 2)
        delay(400)
        settle()
        val image = screenshot(targetWindow = window)
        val left = (area.x - padding).coerceIn(0, image.width - 1)
        val top = (area.y - padding).coerceIn(0, image.height - 1)
        val right = (area.x + area.width + padding).coerceIn(left + 1, image.width)
        val bottom = (area.y + area.height + padding).coerceIn(top + 1, image.height)
        val file = File(captureDir ?: evidenceDir, name).also { it.parentFile.mkdirs() }
        ImageIO.write(image.getSubimage(left, top, right - left, bottom - top), "png", file)
        println("TRANSPORT_KEYBOARD_EVIDENCE ${file.absolutePath}")
    }

    private fun <T> onEdt(block: () -> T): T {
        if (SwingUtilities.isEventDispatchThread()) return block()
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    private companion object {
        const val BAR = "ciacola-doc-timeline-toolbar"
        const val TRANSPORT = "ciacola-timeline-transport-group"
        const val ZOOM = "ciacola-timeline-zoom-group"
    }
}
