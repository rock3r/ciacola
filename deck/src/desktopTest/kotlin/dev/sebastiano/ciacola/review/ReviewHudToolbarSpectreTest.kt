@file:OptIn(ComposeToolingApi::class)

package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.tooling.ComposeToolingApi
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.qa.SyntheticInput
import dev.sebastiano.ciacola.qa.defaultSpectreCaptureDir
import dev.sebastiano.ciacola.qa.qaAutomatorRule
import dev.sebastiano.ciacola.qa.runOnEdt
import dev.sebastiano.ciacola.qa.screenshot
import dev.sebastiano.ciacola.ui.CiacolaJewelWindow
import dev.sebastiano.ciacola.ui.decorateInTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioShortcutRoot
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost
import java.awt.event.KeyEvent
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import kotlin.concurrent.thread
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.JewelFlags
import org.junit.Rule

/**
 * The full Review HUD toolbar (the one the stage shows when the App Bar does not own it, as while
 * presenting full screen with Inspect on) on stock Jewel controls (#152, #201), in a real window in
 * the dark and the light theme:
 * - It is cropped to `CIACOLA_SPECTRE_CAPTURE_DIR` as `<theme>-review-hud-toolbar.png`.
 * - Inspect and Timeline are toggles that report their state; no `●` glyph marks the timeline.
 * - The toolbar is one Tab stop (#240): it takes the keyboard, the arrows and `Home` highlight a
 *   toggle, and Space toggles the highlighted one. The highlighted toggle is cropped as
 *   `<theme>-review-hud-toolbar-highlighted.png`.
 */
@OptIn(ExperimentalJewelApi::class)
class ReviewHudToolbarSpectreTest {

    @get:Rule
    val automatorRule = qaAutomatorRule()

    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    @Test
    fun theHudTogglesWorkInTheDarkTheme(): Unit = runSpectreTest { drive(isDark = true, theme = "dark") }

    @Test
    fun theHudTogglesWorkInTheLightTheme(): Unit = runSpectreTest { drive(isDark = false, theme = "light") }

    private suspend fun drive(isDark: Boolean, theme: String) {
        val automator = automatorRule.automator
        val previousFlag = JewelFlags.useCustomPopupRenderer
        JewelFlags.useCustomPopupRenderer = true
        val dir = Files.createTempDirectory("ciacola-review-hud-toolbar")
        val reviewStore = reviewStores.track(ReviewCommentStore(storyboardDir = dir.resolve(".storyboard"), workspaceRoot = dir))
        val windowRef = AtomicReference<ComposeWindow?>()
        val exitRef = AtomicReference<(() -> Unit)?>()
        val coordinatorRef = AtomicReference<ReviewStageCoordinator?>()
        var timelineDocked by mutableStateOf(false)
        thread(name = "review-hud-toolbar-$theme", isDaemon = true) {
            application(exitProcessOnExit = false) {
                exitRef.set(::exitApplication)
                CiacolaJewelWindow(
                    onCloseRequest = ::exitApplication,
                    state = rememberWindowState(position = WindowPosition(80.dp, 60.dp), size = DpSize(960.dp, 600.dp)),
                    title = "Review HUD toolbar",
                ) {
                    windowRef.set(window)
                    val coordinator = rememberReviewStageCoordinator()
                    coordinatorRef.set(coordinator)
                    val deck = remember { buildFoundationTestStoryboard(stageDecorator = coordinator.stageDecorator) }
                    val animatic = rememberAnimatic(storyboard = { deck })
                    val review = rememberSlideReviewWindow(
                        animatic = animatic,
                        store = reviewStore,
                        stageCoordinator = coordinator,
                        timelineDockedProvider = { timelineDocked },
                        onToggleTimeline = { timelineDocked = !timelineDocked },
                    )
                    // As in the Story window: one shortcut root, so the HUD's group can claim its keys.
                    StudioShortcutRoot(rememberStudioShortcutHost()) {
                        review.decorator.decorateInTheme(isDark = isDark) {
                            Box(Modifier.fillMaxSize()) { Easel(animatic) }
                        }
                    }
                }
            }
        }
        try {
            automator.waitUntil(description = "window shown", timeout = 15.seconds) { windowRef.get()?.isShowing == true }
            val window = checkNotNull(windowRef.get())
            automator.waitForNode(tag = "ciacola-hud-toolbar", timeout = 15.seconds)
            delay(500)
            saveCrop(window, "ciacola-hud-toolbar", "$theme-review-hud-toolbar.png")

            assertTrue(allText(window).none { "●" in it }, "no '●' glyph marks the timeline state")
            assertEquals(ToggleableState.Off, toggleState(window, "ciacola-hud-toggle-timeline"), "Timeline starts off")
            assertEquals(ToggleableState.Off, toggleState(window, "ciacola-hud-toggle-inspect"), "Inspect starts off")

            val hud = "ciacola-hud-toolbar"
            focusAndPress(window, hud, KeyEvent.VK_RIGHT)
            assertEquals("Timeline, 2 of 2", stateDescription(window, hud), "Right highlights Timeline")
            saveCrop(window, hud, "$theme-review-hud-toolbar-highlighted.png")
            SyntheticInput(window).tap(KeyEvent.VK_SPACE)
            delay(400)
            assertTrue(timelineDocked, "Space toggles the timeline")
            assertEquals(ToggleableState.On, toggleState(window, "ciacola-hud-toggle-timeline"), "Timeline reads On")

            SyntheticInput(window).tap(KeyEvent.VK_HOME)
            delay(400)
            assertEquals("Inspect, 1 of 2", stateDescription(window, hud), "Home highlights Inspect")
            SyntheticInput(window).tap(KeyEvent.VK_SPACE)
            delay(400)
            assertEquals(true, coordinatorRef.get()?.inspectModeEnabled, "Space turns Inspect on")
            assertEquals(ToggleableState.On, toggleState(window, "ciacola-hud-toggle-inspect"), "Inspect reads On")
            saveCrop(window, "ciacola-hud-toolbar", "$theme-review-hud-toolbar-on.png")
        } finally {
            exitRef.get()?.invoke()
            JewelFlags.useCustomPopupRenderer = previousFlag
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private suspend fun unmergedNode(window: ComposeWindow, tag: String): SemanticsNode? = runOnEdt {
        fun find(node: SemanticsNode): SemanticsNode? =
            if (node.config.getOrNull(SemanticsProperties.TestTag) == tag) node else node.children.firstNotNullOfOrNull(::find)
        window.semanticsOwners.firstNotNullOfOrNull { find(it.unmergedRootSemanticsNode) }
    }

    private suspend fun toggleState(window: ComposeWindow, tag: String): ToggleableState? {
        val node = unmergedNode(window, tag) ?: return null
        return runOnEdt { node.config.getOrNull(SemanticsProperties.ToggleableState) }
    }

    private suspend fun stateDescription(window: ComposeWindow, tag: String): String? {
        val node = unmergedNode(window, tag) ?: return null
        return runOnEdt { node.config.getOrNull(SemanticsProperties.StateDescription) }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private suspend fun allText(window: ComposeWindow): List<String> = runOnEdt {
        val out = mutableListOf<String>()
        fun visit(node: SemanticsNode) {
            node.config.getOrNull(SemanticsProperties.Text)?.forEach { out += it.text }
            node.children.forEach(::visit)
        }
        window.semanticsOwners.forEach { visit(it.unmergedRootSemanticsNode) }
        out
    }

    private suspend fun focusAndPress(window: ComposeWindow, tag: String, key: Int) {
        val node = checkNotNull(unmergedNode(window, tag)) { "$tag is on screen" }
        runOnEdt { node.config[SemanticsActions.RequestFocus].action?.invoke(); Unit }
        delay(200)
        SyntheticInput(window).tap(key)
        delay(400)
    }

    private suspend fun saveCrop(window: ComposeWindow, tag: String, name: String, padding: Int = 12) {
        val dir = defaultSpectreCaptureDir() ?: return
        val node = checkNotNull(unmergedNode(window, tag))
        val r = runOnEdt { node.boundsInWindow }
        val image = screenshot(window)
        val left = (r.left.roundToInt() - padding).coerceIn(0, image.width - 1)
        val top = (r.top.roundToInt() - padding).coerceIn(0, image.height - 1)
        val right = (r.right.roundToInt() + padding).coerceIn(left + 1, image.width)
        val bottom = (r.bottom.roundToInt() + padding).coerceIn(top + 1, image.height)
        val file = File(dir, name)
        ImageIO.write(image.getSubimage(left, top, right - left, bottom - top), "png", file)
        println("CHROME_JEWEL_EVIDENCE ${file.absolutePath}")
    }

    private fun runSpectreTest(block: suspend () -> Unit) =
        dev.sebastiano.spectre.testing.runSpectreTest(timeout = 120.seconds) { block() }
}
