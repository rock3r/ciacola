package dev.sebastiano.ciacola.qa

import androidx.compose.ui.input.key.nativeKeyCode
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.ui.STUDIO_SPLITTER_KEY_CUE_MS
import dev.sebastiano.ciacola.ui.STUDIO_SPLITTER_KEY_STEP_DP
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.event.KeyEvent
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import org.junit.Rule

/**
 * The Resize Panel keys in a real Studio window, in both themes (#200): with the focus in the
 * inspector they move the inspector divider, and with the focus in the timeline they move the
 * splitter above the dock and the layer column splitter. Each splitter lights in Jewel's focus colour
 * while the keys move it.
 *
 * Screenshots go to `before/` and `after/` under `CIACOLA_SPLITTER_EVIDENCE_DIR` when it is set, or
 * to the QA evidence directory. Each path is printed as `SPLITTER_EVIDENCE`.
 */
class SplitterKeyboardSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun resizePanelKeysMoveTheSplittersInDarkTheme(): Unit = runSpectreTest(timeout = 120.seconds) {
        resizePanelKeysMoveTheSplitters(DeckThemePreset.StageDark)
    }

    @Test
    fun resizePanelKeysMoveTheSplittersInLightTheme(): Unit = runSpectreTest(timeout = 120.seconds) {
        resizePanelKeysMoveTheSplitters(DeckThemePreset.KeynoteLight)
    }

    private suspend fun resizePanelKeysMoveTheSplitters(preset: DeckThemePreset) {
        val theme = if (preset == DeckThemePreset.KeynoteLight) "light" else "dark"
        with(qa.launchStudio(preset = preset, worker = "splitter-keys-$theme", timelineExpanded = true)) {
            val root = System.getenv("CIACOLA_SPLITTER_EVIDENCE_DIR")?.takeIf { it.isNotBlank() }?.let(::File)
            val before = root?.let { File(it, "before") } ?: evidenceDir
            val after = root?.let { File(it, "after") } ?: evidenceDir
            suspend fun shot(dir: File, name: String) {
                println("SPLITTER_EVIDENCE ${saveScreenshot("$name-$theme.png", dir = dir).absolutePath}")
            }
            suspend fun press(action: JewelAction, times: Int = 1) {
                val stroke = assertNotNull(studioWorkspace.keymap.strokeFor(action), "${action.title} has a key")
                val modifiers = buildList {
                    if (stroke.meta) add(KeyEvent.VK_META)
                    if (stroke.ctrl) add(KeyEvent.VK_CONTROL)
                    if (stroke.alt) add(KeyEvent.VK_ALT)
                    if (stroke.shift) add(KeyEvent.VK_SHIFT)
                }
                repeat(times) {
                    modifiers.forEach { awtKey(true, it) }
                    awtKey(true, stroke.key.nativeKeyCode)
                    delay(30)
                    awtKey(false, stroke.key.nativeKeyCode)
                    modifiers.asReversed().forEach { awtKey(false, it) }
                    delay(60)
                }
                settle()
            }
            settle()

            // The inspector: opened with its key, it takes focus.
            press(StudioActions.Inspector)
            press(StudioActions.Inspector)
            assertTrue(studioWorkspace.isInspectorVisible)
            val width = studioWorkspace.inspectorWidthDp
            shot(before, "inspector-splitter")
            press(StudioActions.ResizePanelLeft, times = 3)
            assertEquals(width + 3 * STUDIO_SPLITTER_KEY_STEP_DP, studioWorkspace.inspectorWidthDp)
            // Lit while the keys move it, then at rest at its new place.
            shot(after, "inspector-splitter-1-lit")
            delay(STUDIO_SPLITTER_KEY_CUE_MS + 300)
            settle()
            shot(after, "inspector-splitter-2-moved")

            // The timeline: a press in the panel gives it the focus. Here, on the scope label beside the ruler.
            assertTrue(timelineWindow.timelineExpanded)
            val panel = assertNotNull(automator.findOneByTestTag("ciacola-doc-timeline-panel")).boundsOnScreen
            awtClick(Point(panel.x + 40, panel.y + 52))
            settle()
            val split = timelineWindow.splitFraction
            val layerColumn = controller.viewport.layerColumnWidthDp
            shot(before, "timeline-splitters")
            press(StudioActions.ResizePanelUp, times = 4)
            assertTrue(timelineWindow.splitFraction < split, "Up grows the timeline: $split -> ${timelineWindow.splitFraction}")
            shot(after, "timeline-dock-splitter-1-lit")
            delay(STUDIO_SPLITTER_KEY_CUE_MS + 300)
            press(StudioActions.ResizePanelRight, times = 4)
            assertEquals(layerColumn + 4 * STUDIO_SPLITTER_KEY_STEP_DP, controller.viewport.layerColumnWidthDp)
            shot(after, "timeline-layer-column-splitter-1-lit")
            delay(STUDIO_SPLITTER_KEY_CUE_MS + 300)
            settle()
            shot(after, "timeline-splitters-2-moved")
        }
    }
}
