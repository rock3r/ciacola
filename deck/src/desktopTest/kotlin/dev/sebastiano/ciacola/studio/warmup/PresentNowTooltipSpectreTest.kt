@file:OptIn(ExperimentalFoundationApi::class)

package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.awt.ComposeWindow
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.qa.findSkiaLayer
import dev.sebastiano.ciacola.qa.runOnEdt
import dev.sebastiano.ciacola.qa.screenshot
import java.awt.Rectangle
import java.awt.Window
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.JewelFlags
import org.jetbrains.jewel.ui.component.styling.TooltipMetrics
import org.junit.Rule

/**
 * Real-window checks of the note on Present now in the warm-up notice. The pointer rests on the
 * button, and the note opens in its own native popup window, as in the app
 * (`JewelFlags.useCustomPopupRenderer`). It must open sooner than Jewel's default tooltip delay, and
 * hovering must not pause, resume or present anything.
 *
 * The screenshots show the notice with the note, in a dark and a light theme, and in a window at the
 * Story window's minimum size.
 */
class PresentNowTooltipSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun theNoteShowsAtOnceInDarkTheme(): Unit = runSpectreTest(DeckThemePreset.StageDark, "dark")

    @Test
    fun theNoteShowsAtOnceInLightTheme(): Unit = runSpectreTest(DeckThemePreset.KeynoteLight, "light")

    @Test
    fun theNoteShowsAtOnceAtTheMinimumWindowSize(): Unit =
        runSpectreTest(DeckThemePreset.StageDark, "min-size", minimumWindow = true)

    private fun runSpectreTest(preset: DeckThemePreset, name: String, minimumWindow: Boolean = false) {
        val previous = JewelFlags.useCustomPopupRenderer
        JewelFlags.useCustomPopupRenderer = true
        try {
            dev.sebastiano.spectre.testing.runSpectreTest(timeout = 180.seconds) {
                val studio = qa.launchStudio(
                    preset = preset,
                    deckId = DeckCatalog.FOUNDATION_ID,
                    timelineDocked = true,
                    worker = "present-now-tooltip-$name",
                    presentationWarmUp = true,
                    nativePopups = true,
                )
                studio.hoverPresentNow(name, minimumWindow)
            }
        } finally {
            JewelFlags.useCustomPopupRenderer = previous
        }
    }

    private suspend fun QaStudio.hoverPresentNow(name: String, minimumWindow: Boolean) {
        restOnBeat(sceneIndex = 0, frameIndex = 0)
        automator.waitUntil(description = "the warm-up starts in Studio", timeout = 15.seconds) {
            warmUpController.phase == WarmUpPhase.Warming && (warmUpController.progress?.completedUnits ?: 0) > 0
        }
        // A long plan, held by Pause, keeps the notice on screen in its warming state.
        onUi {
            val plan = PresentationWarmUpPlanner.plan(animatic.stateDescriptors)
            warmUpController.reset()
            warmUpController.schedule((0 until 8).flatMap { copy -> plan.map { it.copy(key = copy to it.key) } })
        }
        automator.click(automator.waitForNode(tag = "ciacola-warmup-pause", timeout = 10.seconds))
        automator.waitUntil(description = "Pause holds the run", timeout = 5.seconds) { warmUpController.userPaused }
        if (minimumWindow) {
            onUi { window.setSize(STORY_WINDOW_MINIMUM.width, STORY_WINDOW_MINIMUM.height) }
            settle()
            // The notice moves back inside the smaller window: wait for its new place on screen.
            automator.waitUntil(description = "the notice fits the smaller window", timeout = 5.seconds) {
                val notice = automator.findOneByTestTag("ciacola-warmup-notice")?.boundsOnScreen
                notice != null && window.bounds.contains(notice)
            }
            assertEquals(STORY_WINDOW_MINIMUM, onUi { window.size }, "the window is at its minimum size")
        }
        // Rest the pointer away from the notice first, so the hover below is a fresh enter.
        input.mouseMove(window.x + 40, window.y + window.height / 2)
        delay(200)
        settle()

        val button = checkNotNull(automator.waitForNode(tag = "ciacola-warmup-present-now", timeout = 10.seconds).boundsOnScreen)
        val before = onUi { Window.getWindows().filter { it.isShowing }.toSet() }
        val startedAt = System.nanoTime()
        input.mouseMove(button.x + button.width / 2, button.y + button.height / 2)
        fun tooltipWindow(): Window? = Window.getWindows()
            .firstOrNull { it.isShowing && it !in before && it !is ComposeWindow && it.width > 20 && it.height > 10 }
        automator.waitUntil(description = "the note on Present now opens", timeout = 5.seconds) { tooltipWindow() != null }
        val openedAfterMs = (System.nanoTime() - startedAt) / 1_000_000L
        val defaultDelayMs = TooltipMetrics.defaults().showDelay.inWholeMilliseconds
        println("PRESENT_NOW_TOOLTIP $name opened after $openedAfterMs ms (Jewel default show delay: $defaultDelayMs ms)")
        assertTrue(
            openedAfterMs < defaultDelayMs,
            "The note opens before Jewel's default tooltip delay ($openedAfterMs ms, default $defaultDelayMs ms)",
        )

        // Size, position and corner clipping are applied after the first frame.
        delay(600)
        automator.waitForIdle()
        val text = checkNotNull(automator.waitForNode(tag = "ciacola-warmup-present-now-tooltip", timeout = 5.seconds))
        assertEquals(PRESENT_NOW_TOOLTIP, text.text, "the note's copy")
        val popup = checkNotNull(runOnEdt { tooltipWindow()?.bounds }) { "the note closed" }
        val notice = checkNotNull(automator.findOneByTestTag("ciacola-warmup-notice")?.boundsOnScreen)
        println("PRESENT_NOW_TOOLTIP $name tooltip=$popup notice=$notice button=$button")
        val cursor = java.awt.Point(button.x + button.width / 2, button.y + button.height / 2)
        assertTrue(
            Rectangle(popup).apply { grow(40, 40) }.contains(cursor),
            "the note opens next to the pointer on Present now (note $popup, pointer $cursor)",
        )
        assertTrue(popup.maxY <= button.y, "the note ends above Present now, so it never covers it (note $popup, button $button)")
        val screen = onUi { window.graphicsConfiguration.bounds }
        assertTrue(screen.contains(popup), "the note stays on the screen (note $popup, screen $screen)")
        saveComposite(popup, area = if (minimumWindow) null else notice, fileName = "present-now-tooltip-$name.png")

        assertTrue(warmUpController.userPaused, "hovering does not resume the warm-up")
        assertEquals(WarmUpPhase.Warming, warmUpController.phase, "hovering does not end the warm-up")
        assertTrue(!warmUpController.presenting, "hovering does not present")

        // Moving off the button closes the note.
        input.mouseMove(window.x + 40, window.y + window.height / 2)
        automator.waitUntil(description = "the note closes", timeout = 5.seconds) { tooltipWindow() == null }
    }

    /**
     * Saves [area] of the Studio window (or the whole window), with the note's popup window pasted on
     * top as the screen shows it. The window comes from its own surface, so no other app shows up.
     */
    private suspend fun QaStudio.saveComposite(popup: Rectangle, area: Rectangle?, fileName: String) {
        val surface = screenshot(window)
        val (origin, layerWidth, layerHeight) = runOnEdt {
            checkNotNull(findSkiaLayer(window)).let { Triple(it.locationOnScreen, it.width, it.height) }
        }
        val scale = surface.width.toDouble() / layerWidth
        fun px(points: Int) = (points * scale).roundToInt()
        val region = if (area == null) {
            Rectangle(origin.x, origin.y, layerWidth, layerHeight).union(popup)
        } else {
            area.union(popup).apply { grow(24, 24) }
        }
        val popupImage = automator.screenshotAtDeviceScale(popup)
        val out = BufferedImage(px(region.width), px(region.height), BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        g.drawImage(surface, -px(region.x - origin.x), -px(region.y - origin.y), null)
        g.drawImage(popupImage, px(popup.x - region.x), px(popup.y - region.y), px(popup.width), px(popup.height), null)
        g.dispose()
        val file = File(evidenceDir, fileName).also { it.parentFile.mkdirs() }
        ImageIO.write(out, "png", file)
        println("PRESENT_NOW_TOOLTIP_EVIDENCE ${file.absolutePath}")
    }

    private companion object {
        /** The Story window's minimum size (`StoryWindowMinimumSize` in `DesktopEasel`). */
        val STORY_WINDOW_MINIMUM = java.awt.Dimension(640, 420)
    }
}
