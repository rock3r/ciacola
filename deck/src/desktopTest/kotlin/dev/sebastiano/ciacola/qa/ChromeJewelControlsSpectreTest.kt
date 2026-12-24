@file:OptIn(ComposeToolingApi::class)

package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.tooling.ComposeToolingApi
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.presenter.StageCurtain
import dev.sebastiano.ciacola.studio.StudioMode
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
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Studio chrome on stock Jewel controls and icons (#152, #201), in a real Studio window on the
 * foundation sample deck, in the dark and the light theme:
 * - The App Bar, the Review mode HUD, the Presenter toolbar and a timeline row with a repeating,
 *   auto-reversing emphasis and a manual stagger override are cropped to the capture directory
 *   (`CIACOLA_SPECTRE_CAPTURE_DIR`, else the QA evidence directory). Each path is printed as
 *   `CHROME_JEWEL_EVIDENCE`.
 * - No surface draws a text glyph for a state (`●`, `⇄`, the `M` badge, `·` between issue counts).
 * - The App Bar's Tracks toggle, the Review HUD's Inspect toggle and the Presenter's Blackout toggle
 *   report their state, and Space toggles each one from the keyboard.
 */
class ChromeJewelControlsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun theChromeControlsWorkInTheDarkTheme(): Unit = runSpectreTest(timeout = 240.seconds) {
        drive(DeckThemePreset.StageDark, "dark")
    }

    @Test
    fun theChromeControlsWorkInTheLightTheme(): Unit = runSpectreTest(timeout = 240.seconds) {
        drive(DeckThemePreset.KeynoteLight, "light")
    }

    private suspend fun drive(preset: DeckThemePreset, theme: String) {
        val studio = qa.launchStudio(preset = preset, deckId = "foundation", worker = "chrome-jewel-$theme")
        try {
            with(studio) {
                // A repeating, auto-reversing emphasis with a manual stagger delay on slide 1, step 1.
                onUi {
                    controller.addBuild(
                        slideId = SLIDE,
                        nodeId = NODE,
                        build = Build.Emphasis(
                            beat = 1,
                            effect = "pulse",
                            durationMs = 600,
                            repeat = BuildRepeat.Count(2),
                            autoReverse = true,
                        ),
                    )
                    controller.setBeatNodeManualDelay(SLIDE, beatIndex = 1, nodeId = NODE, delayMs = 120)
                }
                settle()
                openTimeline()
                restOnBeat(0, 1)
                val trackId = emphasisTrackId()

                // Captures first, so they exist even if a later check fails.
                saveCrop("$theme-app-bar.png", checkNotNull(tagBounds("ciacola-studio-app-bar")))
                val bar = checkNotNull(tagBounds("ciacola-doc-track-bar-$trackId")) { "the emphasis bar is on screen" }
                val row = checkNotNull(tagBounds("ciacola-doc-track-row-$trackId") ?: rowHolding(trackId))
                saveCrop("$theme-timeline-lane.png", Rectangle(row.x, row.y, row.width, maxOf(row.height, bar.height)))

                onUi { studioWorkspace.switchMode(StudioMode.Review) }
                settle()
                automator.waitForNode(tag = "ciacola-review-mode-hud", timeout = 5.seconds)
                settle()
                saveCrop("$theme-review-hud.png", checkNotNull(tagBounds("ciacola-review-mode-hud")))
                onUi { studioWorkspace.switchMode(StudioMode.Edit) }
                settle()

                // No glyph stands in for a state anywhere in the chrome.
                for (glyph in listOf("●", "⇄")) {
                    assertTrue(allText().none { glyph in it }, "no '$glyph' text is drawn in the Story window")
                }
                val issuesText = textUnder(checkNotNull(unmergedNode("ciacola-app-bar-issues")))
                assertTrue("·" !in issuesText, "the Issues button separates its counts with space, not '·': $issuesText")
                val rowNode = checkNotNull(unmergedNode("ciacola-doc-track-row-$trackId") ?: rowNodeHolding(trackId))
                val rowText = textUnder(rowNode)
                assertTrue("M" !in rowText, "the manual override is an icon, not an 'M' badge: $rowText")
                assertNotNull(unmergedNode("ciacola-doc-track-autoreverse-$trackId"), "the auto-reversing bar draws its icon")
                // The row merges the element's builds, so the icon carries the row's track id.
                val manualIcon = onEdt { descendants(rowNode).firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("ciacola-track-manual-badge-") == true } }
                assertEquals(
                    "Manual stagger override",
                    manualIcon?.config?.getOrNull(SemanticsProperties.ContentDescription)?.single(),
                    "the manual override is an icon with a name",
                )

                // App Bar: Tracks is a real toggle, and Space flips it. It is a control of the App Bar's
                // actions group (#240): the group takes the keyboard, and the arrows highlight Tracks.
                val tracksBefore = toggleState("ciacola-app-bar-timeline")
                highlightAppBarAction("Timeline tracks")
                saveCrop("$theme-app-bar-tracks-highlighted.png", checkNotNull(tagBounds("ciacola-app-bar-right")))
                inputFor(window).tap(KeyEvent.VK_SPACE)
                settle()
                delay(200)
                settle()
                assertEquals(tracksBefore.flipped(), toggleState("ciacola-app-bar-timeline"), "Space toggles Tracks")
                assertEquals(ToggleableState.Off, toggleState("ciacola-app-bar-issues"), "the Issues button is a closed toggle")

                // Review mode HUD: Inspect is a real toggle. The HUD is one Tab stop (#240): the HUD takes
                // the keyboard with Inspect highlighted, so Space flips it.
                // ChromeLeftoversSpectreTest covers Tab, the arrows, Enter and the stage's focus reclaim.
                onUi { studioWorkspace.switchMode(StudioMode.Review) }
                settle()
                automator.waitForNode(tag = "ciacola-review-mode-inspect", timeout = 5.seconds)
                assertEquals(ToggleableState.On, toggleState("ciacola-review-mode-inspect"), "Review mode starts with Inspect on")
                focusAndPress("ciacola-review-mode-hud", KeyEvent.VK_SPACE)
                assertEquals(ToggleableState.Off, toggleState("ciacola-review-mode-inspect"), "Space turns Inspect off")
                focusAndPress("ciacola-review-mode-hud", KeyEvent.VK_SPACE)
                assertEquals(ToggleableState.On, toggleState("ciacola-review-mode-inspect"), "Space turns Inspect back on")
                saveCrop("$theme-review-hud-inspect-highlighted.png", checkNotNull(tagBounds("ciacola-review-mode-hud")))
                // The curtains work only on the clean stage.
                onUi { studioWorkspace.switchMode(StudioMode.Present) }
                settle()

                // Presenter: Blackout is a real toggle, and Space flips it on and off. The Presenter
                // window opens last, so it does not take the keyboard from the Story window above.
                val presenterWindow = openPresenterWindow()
                val jump = checkNotNull(tagBounds("ciacola-presenter-jump-button", presenterWindow))
                saveCrop(
                    "$theme-presenter-toolbar.png",
                    Rectangle(0, jump.y - 8, presenterWindow.contentPane.width * 4, jump.height + 16),
                    presenterWindow,
                )

                val blackout = "ciacola-presenter-blackout-button"
                assertEquals(ToggleableState.Off, toggleState(blackout, presenterWindow))
                focusAndPress(blackout, KeyEvent.VK_SPACE, presenterWindow)
                assertEquals(StageCurtain.Blackout, presenter.curtain, "Space turns Blackout on")
                assertEquals(ToggleableState.On, toggleState(blackout, presenterWindow))
                focusAndPress(blackout, KeyEvent.VK_SPACE, presenterWindow)
                assertEquals(StageCurtain.None, presenter.curtain, "Space turns Blackout off")
                closePresenterWindow()
            }
        } finally {
            studio.close()
        }
    }

    private fun QaStudio.emphasisTrackId(): String = controller.snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
        .single { it.nodeId == NODE && it.beatIndex == 1 && it.slideId == SLIDE && store.document.slides[0].nodes.first { n -> n.id == NODE }.builds[it.buildIndex] is Build.Emphasis }
        .trackId

    /** The timeline row whose bars include [trackId]'s bar, when rows are merged per element. */
    private fun QaStudio.rowNodeHolding(trackId: String): SemanticsNode? = onEdt {
        var node = unmergedNode("ciacola-doc-track-bar-$trackId")
        while (node != null && node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("ciacola-doc-track-row-") != true) {
            node = node.parent
        }
        node
    }

    private fun QaStudio.rowHolding(trackId: String): Rectangle? = rowNodeHolding(trackId)?.let { boundsOf(it, window) }

    private fun QaStudio.toggleState(tag: String, target: ComposeWindow = window): ToggleableState? = onEdt {
        unmergedNode(tag, target)?.let { node -> node.config.getOrNull(SemanticsProperties.ToggleableState) }
    }

    /**
     * Gives the App Bar's actions group the keyboard, then moves its highlight to the control named
     * [label] with real `Home` and `→` presses.
     */
    private suspend fun QaStudio.highlightAppBarAction(label: String) {
        val group = "ciacola-app-bar-right"
        fun state(): String = unmergedNode(group)?.let { node -> onEdt { node.config.getOrNull(SemanticsProperties.StateDescription) } }.orEmpty()
        val keys = inputFor(window)
        val node = checkNotNull(unmergedNode(group)) { "the App Bar's actions are on screen" }
        assertEquals(true, onEdt { node.config[SemanticsActions.RequestFocus].action?.invoke() }, "the App Bar's actions take the keyboard")
        settle()
        keys.tap(KeyEvent.VK_HOME)
        settle()
        repeat(16) {
            if (state().startsWith("$label, ")) return
            keys.tap(KeyEvent.VK_RIGHT)
            settle()
        }
        assertTrue(state().startsWith("$label, "), "the arrows reach $label: ${state()}")
    }

    /** Gives [tag] the keyboard, then presses [key]. */
    private suspend fun QaStudio.focusAndPress(tag: String, key: Int, target: ComposeWindow = window) {
        val node = checkNotNull(unmergedNode(tag, target)) { "$tag is on screen" }
        val focused = onEdt { node.config[SemanticsActions.RequestFocus].action?.invoke() }
        assertEquals(true, focused, "$tag takes the keyboard")
        settle()
        assertEquals(true, onEdt { unmergedNode(tag, target)?.config?.getOrNull(SemanticsProperties.Focused) }, "$tag keeps the keyboard")
        // The Story window's focused element would otherwise take a key meant for another window.
        if (target === window) inputFor(target).tap(key) else inputFor(target).tapInRootWindow(key)
        settle()
        delay(200)
        settle()
    }

    private fun ToggleableState?.flipped(): ToggleableState =
        if (this == ToggleableState.On) ToggleableState.Off else ToggleableState.On

    private fun QaStudio.allText(target: ComposeWindow = window): List<String> = onEdt {
        val out = mutableListOf<String>()
        fun visit(node: SemanticsNode) {
            node.config.getOrNull(SemanticsProperties.Text)?.forEach { out += it.text }
            node.children.forEach(::visit)
        }
        @OptIn(ExperimentalComposeUiApi::class)
        target.semanticsOwners.forEach { visit(it.unmergedRootSemanticsNode) }
        out
    }

    private fun descendants(node: SemanticsNode): Sequence<SemanticsNode> =
        sequenceOf(node) + node.children.asSequence().flatMap(::descendants)

    private fun textUnder(node: SemanticsNode): String = onEdt {
        val out = StringBuilder()
        fun visit(n: SemanticsNode) {
            n.config.getOrNull(SemanticsProperties.Text)?.forEach { out.append(it.text).append(' ') }
            n.children.forEach(::visit)
        }
        visit(node)
        out.toString()
    }

    /** The node tagged [tag] in the unmerged semantics tree, where tags inside merged controls stay visible. */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun QaStudio.unmergedNode(tag: String, target: ComposeWindow = window): SemanticsNode? = onEdt {
        fun find(node: SemanticsNode): SemanticsNode? =
            if (node.config.getOrNull(SemanticsProperties.TestTag) == tag) node else node.children.firstNotNullOfOrNull(::find)
        target.semanticsOwners.firstNotNullOfOrNull { find(it.unmergedRootSemanticsNode) }
    }

    /** The bounds of the node tagged [tag], in [target]'s window pixels (the screenshot's pixels). */
    private fun QaStudio.tagBounds(tag: String, target: ComposeWindow = window): Rectangle? =
        unmergedNode(tag, target)?.let { boundsOf(it, target) }

    private fun boundsOf(node: SemanticsNode, target: ComposeWindow): Rectangle? {
        val r = onEdt { node.boundsInWindow }
        if (r.width <= 0f || r.height <= 0f) return null
        return Rectangle(r.left.roundToInt(), r.top.roundToInt(), r.width.roundToInt(), r.height.roundToInt())
    }

    private suspend fun QaStudio.saveCrop(name: String, area: Rectangle, target: ComposeWindow = window, padding: Int = 12) {
        // Rest the pointer in a corner of the window, so no hover tooltip covers the crop.
        val content = target.contentPane
        inputFor(target).mouseMove(content.locationOnScreen.x + 2, content.locationOnScreen.y + content.height - 2)
        delay(400)
        settle()
        val image = screenshot(targetWindow = target)
        val left = (area.x - padding).coerceIn(0, image.width - 1)
        val top = (area.y - padding).coerceIn(0, image.height - 1)
        val right = (area.x + area.width + padding).coerceIn(left + 1, image.width)
        val bottom = (area.y + area.height + padding).coerceIn(top + 1, image.height)
        val file = File(captureDir ?: evidenceDir, name).also { it.parentFile.mkdirs() }
        ImageIO.write(image.getSubimage(left, top, right - left, bottom - top), "png", file)
        println("CHROME_JEWEL_EVIDENCE ${file.absolutePath}")
    }

    private fun <T> onEdt(block: () -> T): T {
        if (SwingUtilities.isEventDispatchThread()) return block()
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    private companion object {
        const val SLIDE = "beats"
        const val NODE = "s1:prose"
    }
}
