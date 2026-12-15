@file:OptIn(ComposeToolingApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.tooling.ComposeToolingApi
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.qa.findSkiaLayer
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import java.lang.ref.Reference
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.jetbrains.skiko.toBufferedImage
import org.junit.Rule

/**
 * Two #152 items in a real Studio window on the foundation sample deck, in the dark and the light theme.
 *
 * The Overview's `Strip | Grid` control is Jewel's stock segmented control. A real click switches
 * the layout. Real Tab presses reach the control as one stop, and real `←` / `→` presses switch
 * the layout and keep the keyboard on it.
 *
 * The bottom dock's `Timeline | Issues` tabs stay in the header band when the dock collapses. A
 * click on Issues in the collapsed band opens the Issues tab. Its Collapse control collapses the
 * dock again: the tabs stay, and the Issues body is gone. A click on Timeline shows the tracks.
 *
 * Crops go to the capture directory (`CIACOLA_SPECTRE_CAPTURE_DIR`, else the QA evidence
 * directory). Each path is printed as `OVERVIEW_DOCK_EVIDENCE`.
 */
class OverviewToggleAndDockTabsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun overviewToggleAndCollapsedDockTabsInTheDarkTheme(): Unit = runSpectreTest(timeout = 180.seconds) {
        drive(DeckThemePreset.StageDark, "dark")
    }

    @Test
    fun overviewToggleAndCollapsedDockTabsInTheLightTheme(): Unit = runSpectreTest(timeout = 180.seconds) {
        drive(DeckThemePreset.KeynoteLight, "light")
    }

    private suspend fun drive(preset: DeckThemePreset, theme: String) {
        val studio = qa.launchStudio(
            preset = preset,
            windowSize = DpSize(1360.dp, 860.dp),
            deckId = "foundation",
            timelineDocked = true,
            timelineExpanded = false,
            worker = "overview-dock-tabs-$theme",
        )
        try {
            with(studio) {
                restOnBeat(sceneIndex = 0, frameIndex = 0)
                settle()
                checkCollapsedDockTabs(theme)
                checkOverviewToggle(theme)
            }
        } finally {
            studio.close()
        }
    }

    private suspend fun QaStudio.checkCollapsedDockTabs(theme: String) {
        assertFalse(timelineWindow.timelineExpanded, "Studio opens with the dock collapsed")
        automator.waitForNode(tag = "ciacola-timeline-collapsed-bar", timeout = 5.seconds)
        waitForWindowVisualIdle()
        saveCrop("$theme-dock-collapsed.png", "ciacola-timeline-collapsed-bar")

        assertNotNull(automator.findOneByTestTag("ciacola-bottom-dock-tabs"), "the dock tabs stay in the collapsed header band")
        assertEquals(true, selected("ciacola-bottom-dock-tab-timeline"), "collapsed, the band is the timeline's: Timeline is selected")

        // Issues, from the collapsed band.
        automator.click(automator.waitForNode(tag = "ciacola-bottom-dock-tab-issues", timeout = 5.seconds))
        automator.waitUntil(description = "the Issues tab opens from the collapsed band", timeout = 5.seconds) {
            studioWorkspace.issuesDockOpen && automator.findOneByTestTag("ciacola-issues-dock") != null
        }
        settle()
        waitForWindowVisualIdle()
        saveCrop("$theme-dock-issues.png", "ciacola-bottom-dock-alternate")

        // Collapse from Issues: the tabs stay, and the Issues body is gone.
        automator.click(automator.waitForNode(tag = "ciacola-issues-dock-close", timeout = 5.seconds))
        automator.waitUntil(description = "the dock collapses from the Issues tab", timeout = 5.seconds) {
            !studioWorkspace.issuesDockOpen && !timelineWindow.timelineExpanded
        }
        settle()
        assertEquals(null, automator.findOneByTestTag("ciacola-issues-dock"), "a collapsed dock composes no Issues body")
        assertNotNull(automator.findOneByTestTag("ciacola-bottom-dock-tabs"), "the dock tabs stay after a collapse")

        // Timeline, from the collapsed band, shows the tracks.
        automator.click(automator.waitForNode(tag = "ciacola-bottom-dock-tab-timeline", timeout = 5.seconds))
        automator.waitUntil(description = "the Timeline tab shows the tracks", timeout = 5.seconds) {
            timelineWindow.timelineExpanded && !studioWorkspace.issuesDockOpen
        }
        settle()
        automator.waitForNode(tag = "ciacola-doc-timeline-ruler", timeout = 5.seconds)
        onUi { timelineWindow.timelineExpanded = false }
        settle()
    }

    private suspend fun QaStudio.checkOverviewToggle(theme: String) {
        automator.click(automator.waitForNode(tag = "ciacola-app-bar-overview", timeout = 5.seconds))
        automator.waitUntil(description = "the App Bar opens the Overview", timeout = 5.seconds) { studioWorkspace.overview.isVisible }
        automator.waitForNode(tag = "easel-overview-grid-toggle", timeout = 6.seconds)
        settle()
        waitForWindowVisualIdle()
        saveCrop("$theme-overview-toggle.png", "easel-overview-strip-toggle", "easel-overview-grid-toggle", "ciacola-overview-layout", "easel-overview-quick-jump-trigger", "easel-overview-slide-badge")

        assertNotNull(unmergedNode("ciacola-overview-layout"), "the Overview layout control is Jewel's segmented control")
        assertEquals(true, selected("easel-overview-strip-toggle"), "the small sample deck opens in Strip")

        // A real click switches the layout.
        automator.click(automator.waitForNode(tag = "easel-overview-grid-toggle", timeout = 5.seconds))
        automator.waitUntil(description = "a click selects Grid", timeout = 5.seconds) { selected("easel-overview-grid-toggle") == true }
        automator.waitForNode(tag = "easel-overview-grid", timeout = 5.seconds)
        settle()
        assertFalse(layoutControlFocused(), "a click gives the keyboard to the slides, not the control")

        // Real Tab presses reach the control as one stop.
        val keys = inputFor(window)
        var presses = 0
        while (!layoutControlFocused() && presses < 20) {
            keys.tap(KeyEvent.VK_TAB)
            settle()
            presses++
        }
        assertTrue(layoutControlFocused(), "Tab reaches the Overview layout control in $presses presses")
        waitForWindowVisualIdle()
        saveCrop("$theme-overview-toggle-focused.png", "easel-overview-strip-toggle", "easel-overview-grid-toggle", "ciacola-overview-layout", "easel-overview-quick-jump-trigger", "easel-overview-slide-badge")

        // ← and → switch the layout and keep the keyboard on the control.
        keys.tap(KeyEvent.VK_LEFT)
        automator.waitUntil(description = "← selects Strip", timeout = 5.seconds) { selected("easel-overview-strip-toggle") == true }
        settle()
        assertTrue(layoutControlFocused(), "the control keeps the keyboard after ←")
        keys.tap(KeyEvent.VK_RIGHT)
        automator.waitUntil(description = "→ selects Grid", timeout = 5.seconds) { selected("easel-overview-grid-toggle") == true }
        settle()
        assertTrue(layoutControlFocused(), "the control keeps the keyboard after →")
        assertTrue(studioWorkspace.overview.isVisible, "the arrows on the control leave the Overview open")
        onUi { studioWorkspace.overview.isVisible = false }
        settle()
    }

    /** The selection state of the node tagged [tag], or `null` when the node or its state is missing. */
    private fun QaStudio.selected(tag: String): Boolean? = onEdt {
        unmergedNodeOnEdt(tag)?.config?.getOrNull(SemanticsProperties.Selected)
    }

    /** Whether the Overview layout control (Jewel puts its focus target inside the tagged node) holds the keyboard. */
    private fun QaStudio.layoutControlFocused(): Boolean = onEdt {
        fun focused(node: SemanticsNode): Boolean =
            node.config.getOrNull(SemanticsProperties.Focused) == true || node.children.any(::focused)
        unmergedNodeOnEdt("ciacola-overview-layout")?.let(::focused) == true
    }

    private fun QaStudio.unmergedNode(tag: String): SemanticsNode? = onEdt { unmergedNodeOnEdt(tag) }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun QaStudio.unmergedNodeOnEdt(tag: String): SemanticsNode? {
        fun find(node: SemanticsNode): SemanticsNode? =
            if (node.config.getOrNull(SemanticsProperties.TestTag) == tag) node else node.children.firstNotNullOfOrNull(::find)
        return window.semanticsOwners.firstNotNullOfOrNull { find(it.unmergedRootSemanticsNode) }
    }

    /**
     * Crops the window's own surface to the union of the nodes tagged [tags], with a margin. The
     * bounds are read now, from the window as it is at this moment.
     */
    private suspend fun QaStudio.saveCrop(name: String, vararg tags: String) {
        settle()
        val rects: List<Rect> = onEdt { tags.mapNotNull { tag -> unmergedNodeOnEdt(tag)?.boundsInWindow } }
        check(rects.isNotEmpty()) { "the nodes ${tags.toList()} have bounds" }
        val image = onEdt { windowSurface() } ?: error("the window has a surface to capture")
        val margin = 16
        val x0 = (rects.minOf { it.left }.roundToInt() - margin).coerceIn(0, image.width - 1)
        val y0 = (rects.minOf { it.top }.roundToInt() - margin).coerceIn(0, image.height - 1)
        val x1 = (rects.maxOf { it.right }.roundToInt() + margin).coerceIn(x0 + 1, image.width)
        val y1 = (rects.maxOf { it.bottom }.roundToInt() + margin).coerceIn(y0 + 1, image.height)
        val file = File(captureDir ?: evidenceDir, name).also { it.parentFile.mkdirs() }
        ImageIO.write(image.getSubimage(x0, y0, x1 - x0, y1 - y0), "png", file)
        println("OVERVIEW_DOCK_EVIDENCE ${file.absolutePath}")
    }

    private fun QaStudio.windowSurface(): BufferedImage? {
        val bitmap = findSkiaLayer(window)?.screenshot() ?: return null
        return try {
            val raw = bitmap.toBufferedImage()
            BufferedImage(raw.width, raw.height, BufferedImage.TYPE_INT_ARGB).also { argb ->
                val g = argb.createGraphics()
                try {
                    g.drawImage(raw, 0, 0, null)
                } finally {
                    g.dispose()
                }
            }
        } finally {
            Reference.reachabilityFence(bitmap)
            bitmap.close()
        }
    }

    private fun <T> onEdt(block: () -> T): T {
        if (SwingUtilities.isEventDispatchThread()) return block()
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }
}
