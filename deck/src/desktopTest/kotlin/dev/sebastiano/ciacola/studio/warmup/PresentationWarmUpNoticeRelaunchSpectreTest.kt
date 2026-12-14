package dev.sebastiano.ciacola.studio.warmup

import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.studio.bindWarmUpNoticePersistence
import dev.sebastiano.ciacola.studio.loadPersistedWarmUpNoticePosition
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.core.AutomatorTree
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Component
import java.awt.Container
import java.awt.Cursor
import java.awt.Point
import java.awt.Rectangle
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * The warm-up notice in a real Studio window, beyond the drag itself
 * ([PresentationWarmUpNoticeDragSpectreTest]):
 * - in the light theme its frame draws and its title shows the move cursor;
 * - the place it was dragged to survives closing Studio and opening it again on the same
 *   `.storyboard` folder, through the same session wiring the app uses at start-up
 *   ([bindWarmUpNoticePersistence]);
 * - with the Issues dock open, it stays fully inside the window's content when the window shrinks.
 *
 * Screenshots go to the QA evidence directory; each path is printed as `WARMUP_EVIDENCE`.
 */
class PresentationWarmUpNoticeRelaunchSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun theLightNoticeKeepsItsPlaceAcrossARelaunch(): Unit = runSpectreTest(timeout = 240.seconds) {
        val sessionRoot = Files.createTempDirectory("ciacola-warmup-relaunch-")
        try {
            val first = launch(DeckThemePreset.KeynoteLight, "warmup-relaunch-1")
            val saved: WarmUpNoticePosition
            val placed: Rectangle
            with(first) {
                holdNoticeOnScreen(sessionRoot)
                shot("warmup-light-1-default.png")
                saveNoticeCrop("warmup-light-notice-frame.png")

                // Hovering the title shows the move cursor.
                val title = handle().centerOnScreen
                input.mouseMove(title.x - 1, title.y)
                delay(30)
                input.mouseMove(title.x, title.y)
                delay(150)
                settle()
                assertEquals(Cursor.MOVE_CURSOR, cursorType(), "the title shows the move cursor")

                // Drag it up and left, away from both edges.
                awtDrag(title, Point(title.x - 420, title.y - 300), steps = 24)
                settle()
                delay(300)
                saved = studioWorkspace.warmUpNoticePosition
                placed = notice().boundsOnScreen!!.relativeTo(window.contentPane.locationOnScreen)
                println("WARMUP saved=$saved placed=$placed")
                assertNotEquals(WarmUpNoticePosition.Default, saved, "the drag moved the notice")
                assertEquals(saved, loadPersistedWarmUpNoticePosition(sessionRoot), "the position is in the session file")
                shot("warmup-light-2-moved.png")
            }
            first.close()
            first.automator.waitUntil(description = "the first Studio window closed", timeout = 10.seconds) { !first.window.isShowing }

            // Open Studio again on the same session folder, as the app does at start-up.
            with(launch(DeckThemePreset.KeynoteLight, "warmup-relaunch-2")) {
                holdNoticeOnScreen(sessionRoot)
                assertEquals(saved, studioWorkspace.warmUpNoticePosition, "the position loads back after the relaunch")
                val again = notice().boundsOnScreen!!.relativeTo(window.contentPane.locationOnScreen)
                println("WARMUP relaunched placed=$again")
                assertTrue(abs(again.x - placed.x) <= 2 && abs(again.y - placed.y) <= 2, "the notice opens where it was left: $placed -> $again")
                shot("warmup-light-3-relaunched.png")
            }
        } finally {
            sessionRoot.toFile().deleteRecursively()
        }
    }

    @Test
    fun theNoticeStaysInsideWhenTheWindowShrinksWithIssuesOpenInDarkTheme(): Unit = runSpectreTest(timeout = 180.seconds) {
        staysInsideWithIssuesOpen(DeckThemePreset.StageDark)
    }

    @Test
    fun theNoticeStaysInsideWhenTheWindowShrinksWithIssuesOpenInLightTheme(): Unit = runSpectreTest(timeout = 180.seconds) {
        staysInsideWithIssuesOpen(DeckThemePreset.KeynoteLight)
    }

    private suspend fun staysInsideWithIssuesOpen(preset: DeckThemePreset) {
        val theme = if (preset == DeckThemePreset.KeynoteLight) "light" else "dark"
        val sessionRoot = Files.createTempDirectory("ciacola-warmup-issues-")
        try {
            with(launch(preset, "warmup-issues-$theme")) {
                holdNoticeOnScreen(sessionRoot)
                onUi { studioWorkspace.issuesDockOpen = true }
                settle()
                delay(300)
                shot("warmup-issues-$theme-1-open.png")
                val bounds = onUi { window.bounds }
                for ((dw, dh) in listOf(300 to 200, 420 to 330)) {
                    onUi { window.setSize(bounds.width - dw, bounds.height - dh) }
                    settle()
                    delay(400)
                    settle()
                    val content = window.contentPane.let { Rectangle(it.locationOnScreen, it.size) }
                    val box = checkNotNull(notice().boundsOnScreen)
                    println("WARMUP $theme shrunk by $dw x $dh: notice=$box content=$content")
                    assertTrue(content.contains(box), "the notice stays inside the window content ($box in $content)")
                    shot("warmup-issues-$theme-2-shrunk-${dw}x$dh.png")
                }
                onUi { window.bounds = bounds }
                settle()
            }
        } finally {
            sessionRoot.toFile().deleteRecursively()
        }
    }

    private fun launch(preset: DeckThemePreset, worker: String): QaStudio = qa.launchStudio(
        preset = preset,
        deckId = DeckCatalog.FOUNDATION_ID,
        timelineDocked = true,
        worker = worker,
        presentationWarmUp = true,
    )

    /**
     * Wires the session file in [sessionRoot] as the app does at start-up, and holds the notice in
     * its warming state: a long plan, paused.
     */
    private suspend fun QaStudio.holdNoticeOnScreen(sessionRoot: Path) {
        restOnBeat(sceneIndex = 0, frameIndex = 0)
        automator.waitUntil(description = "the warm-up starts in Studio", timeout = 15.seconds) {
            warmUpController.phase == WarmUpPhase.Warming && (warmUpController.progress?.completedUnits ?: 0) > 0
        }
        onUi {
            bindWarmUpNoticePersistence(studioWorkspace, sessionRoot)
            val plan = PresentationWarmUpPlanner.plan(animatic.stateDescriptors)
            warmUpController.reset()
            warmUpController.schedule((0 until 8).flatMap { copy -> plan.map { it.copy(key = copy to it.key) } })
        }
        // The bind restores a saved position, and the notice moves there on the next frame. Let it
        // move first: a click at the button's old place hits nothing.
        settle()
        // The Pause button of this Studio window. The window closed just before is still tracked, and
        // after a relaunch its notice sits at the same place, so match the window, not its bounds.
        var pause: AutomatorNode? = null
        automator.waitUntil(description = "the Pause button shows in this window", timeout = 10.seconds) {
            pause = pauseButton(this)
            pause != null
        }
        automator.click(checkNotNull(pause))
        automator.waitUntil(description = "Pause holds the run", timeout = 5.seconds) { warmUpController.userPaused }
        settle()
        delay(200)
    }

    private fun QaStudio.pauseButton(tree: AutomatorTree): AutomatorNode? =
        tree.windows().firstOrNull { it.window === window }?.findByTestTag("ciacola-warmup-pause")?.firstOrNull()

    private fun QaStudio.notice(): AutomatorNode = checkNotNull(automator.findOneByTestTag("ciacola-warmup-notice"))

    private fun QaStudio.handle(): AutomatorNode = checkNotNull(automator.findOneByTestTag("ciacola-warmup-drag-handle"))

    private fun Rectangle.relativeTo(origin: Point) = Rectangle(x - origin.x, y - origin.y, width, height)

    /** The cursor Compose set on the window for the last pointer position. */
    private fun QaStudio.cursorType(): Int {
        val types = mutableListOf<Int>()
        fun walk(c: Component) {
            if (c.isCursorSet) types += c.cursor.type
            if (c is Container) c.components.forEach(::walk)
        }
        walk(window)
        return types.lastOrNull { it != Cursor.DEFAULT_CURSOR } ?: Cursor.DEFAULT_CURSOR
    }

    private suspend fun QaStudio.shot(name: String) {
        println("WARMUP_EVIDENCE ${saveScreenshot(name).absolutePath}")
    }

    /** The notice and the stage under it, with room for its shadow. */
    private suspend fun QaStudio.saveNoticeCrop(name: String) {
        val image = screenshot()
        val origin = window.contentPane.locationOnScreen
        val scale = image.width.toDouble() / window.contentPane.width
        val box = checkNotNull(notice().boundsOnScreen)
        fun px(v: Int) = (v * scale).roundToInt()
        val pad = 20
        val left = px(box.x - origin.x - pad).coerceAtLeast(0)
        val top = px(box.y - origin.y - pad).coerceAtLeast(0)
        val right = px(box.x + box.width - origin.x + pad).coerceAtMost(image.width)
        val bottom = px(box.y + box.height - origin.y + pad).coerceAtMost(image.height)
        val file = File(evidenceDir, name).also { it.parentFile.mkdirs() }
        ImageIO.write(image.getSubimage(left, top, right - left, bottom - top), "png", file)
        println("WARMUP_EVIDENCE ${file.absolutePath}")
    }
}
