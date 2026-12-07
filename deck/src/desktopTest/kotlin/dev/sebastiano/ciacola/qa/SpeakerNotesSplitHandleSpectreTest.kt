package dev.sebastiano.ciacola.qa

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.studio.SpeakerNotesPanelTags
import dev.sebastiano.ciacola.studio.StudioInspectorPaneTags
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Component
import java.awt.Container
import java.awt.Cursor
import java.awt.Point
import java.awt.Rectangle
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * The divider above Speaker Notes, in a real Studio window, in both themes:
 * - every row of its 8 dp handle takes the drag and shows the resize cursor, the rows under the
 *   divider line too, where the Speaker Notes header starts;
 * - a double-click on the divider never collapses or moves the notes;
 * - in a small window (1000 x 700 dp) the tab pane keeps 160 dp and the notes keep 100 dp at the
 *   ends of the drag.
 *
 * Screenshots and 8x zooms of the divider go to the QA evidence directory; each path is printed as
 * `NOTES_HANDLE_EVIDENCE`.
 */
class SpeakerNotesSplitHandleSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun everyRowOfTheHandleTakesTheDragInDarkTheme(): Unit = runSpectreTest(timeout = 120.seconds) {
        everyRowOfTheHandleTakesTheDrag(DeckThemePreset.StageDark)
    }

    @Test
    fun everyRowOfTheHandleTakesTheDragInLightTheme(): Unit = runSpectreTest(timeout = 120.seconds) {
        everyRowOfTheHandleTakesTheDrag(DeckThemePreset.KeynoteLight)
    }

    @Test
    fun minimumHeightsHoldInASmallWindowInDarkTheme(): Unit = runSpectreTest(timeout = 120.seconds) {
        minimumHeightsHoldInASmallWindow(DeckThemePreset.StageDark)
    }

    @Test
    fun minimumHeightsHoldInASmallWindowInLightTheme(): Unit = runSpectreTest(timeout = 120.seconds) {
        minimumHeightsHoldInASmallWindow(DeckThemePreset.KeynoteLight)
    }

    private suspend fun everyRowOfTheHandleTakesTheDrag(preset: DeckThemePreset) {
        val theme = preset.label()
        with(qa.launchStudio(preset = preset, worker = "notes-handle-$theme")) {
            showNotesSplit()
            val notes = boundsOf(StudioInspectorPaneTags.NOTES_PANE)
            val tab = boundsOf(StudioInspectorPaneTags.TAB_PANE)
            // The divider line sits between the two panes. Jewel centres the 8 dp handle on its top edge.
            val dividerTop = tab.y + tab.height
            println("NOTES_HANDLE $theme tab=$tab notes=$notes dividerTop=$dividerTop")
            val x = notes.x + notes.width / 3

            // Hover every one-point row of the handle and read the cursor Compose sets there.
            val handleRows = (dividerTop - HANDLE_HALF_DP until dividerTop + HANDLE_HALF_DP).toList()
            val cursors = handleRows.associateWith { y ->
                pointerTo(Point(x, y))
                cursorTypeAt()
            }
            pointerTo(Point(x, dividerTop - 40))
            println("NOTES_HANDLE $theme cursor by row: " + cursors.entries.joinToString { (y, c) -> "${y - dividerTop}:$c" })
            saveDividerZoom("notes-handle-$theme-hit-map-8x.png", dividerTop, cursors)
            val missed = cursors.filterValues { it != Cursor.N_RESIZE_CURSOR }.keys.map { it - dividerTop }
            assertTrue(missed.isEmpty(), "every row of the 8 dp handle shows the resize cursor; rows (from the divider) that do not: $missed")

            // One row in the upper half of the handle (above the line) and one in the lower half
            // (under the line, where the notes pane starts).
            val rows = listOf("upper" to dividerTop - 3, "lower" to notes.y + 2)
            for ((name, y) in rows) {
                val start = boundsOf(StudioInspectorPaneTags.NOTES_PANE)
                pointerTo(Point(x, y))
                val cursor = cursorTypeAt()
                awtDrag(Point(x, y), Point(x, y - 120), steps = 16)
                settle()
                delay(500)
                settle()
                val expanded = automator.findOneByTestTag(StudioInspectorPaneTags.NOTES_SPLIT) != null
                val after = automator.findOneByTestTag(StudioInspectorPaneTags.NOTES_PANE)?.boundsOnScreen
                println("NOTES_HANDLE $theme $name row y=$y cursor=$cursor expanded=$expanded notes $start -> $after")
                assertTrue(expanded, "a drag on the $name row of the handle leaves the notes expanded")
                assertEquals(Cursor.N_RESIZE_CURSOR, cursor, "the $name row of the handle shows the resize cursor")
                assertNotNull(after)
                assertTrue(after.height >= start.height + 100, "a drag on the $name row of the handle grows the notes: $start -> $after")
                // Put the divider back near its old place for the next row.
                val back = after.y - 3
                awtDrag(Point(x, back), Point(x, back + 120), steps = 16)
                settle()
                delay(400)
            }

            // A double-click on either row is not a click on the Speaker Notes header.
            for ((name, y) in listOf("upper" to { tabBottom() - 3 }, "lower" to { boundsOf(StudioInspectorPaneTags.NOTES_PANE).y + 2 })) {
                val before = boundsOf(StudioInspectorPaneTags.NOTES_PANE)
                val at = Point(x, y())
                awtClick(at)
                delay(60)
                awtClick(at)
                settle()
                delay(400)
                settle()
                val after = automator.findOneByTestTag(StudioInspectorPaneTags.NOTES_PANE)?.boundsOnScreen
                println("NOTES_HANDLE $theme double-click $name row: $before -> $after")
                assertNotNull(after, "a double-click on the $name row of the handle leaves the notes expanded")
                assertTrue(abs(after.y - before.y) <= 2, "a double-click on the $name row does not move the divider: $before -> $after")
            }
            println("NOTES_HANDLE_EVIDENCE ${saveScreenshot("notes-handle-$theme-window.png").absolutePath}")
        }
    }

    private suspend fun minimumHeightsHoldInASmallWindow(preset: DeckThemePreset) {
        val theme = preset.label()
        with(qa.launchStudio(preset = preset, worker = "notes-small-$theme", windowSize = DpSize(1000.dp, 700.dp))) {
            showNotesSplit()
            val notes = boundsOf(StudioInspectorPaneTags.NOTES_PANE)
            val x = notes.x + notes.width / 3
            println("NOTES_SMALL $theme default tab=${boundsOf(StudioInspectorPaneTags.TAB_PANE)} notes=$notes")
            println("NOTES_HANDLE_EVIDENCE ${saveScreenshot("notes-small-$theme-1-default.png").absolutePath}")

            // Far up: the tab pane stops at its minimum.
            awtDrag(Point(x, tabBottom() - 3), Point(x, window.y + 10), steps = 24)
            settle()
            delay(500)
            settle()
            val tabAtTop = boundsOf(StudioInspectorPaneTags.TAB_PANE)
            println("NOTES_SMALL $theme dragged up: tab=$tabAtTop notes=${boundsOf(StudioInspectorPaneTags.NOTES_PANE)}")
            println("NOTES_HANDLE_EVIDENCE ${saveScreenshot("notes-small-$theme-2-up.png").absolutePath}")
            // Screen bounds are in points, which are dp here.
            assertTrue(abs(tabAtTop.height.toDouble() - 160.0) <= 2.0, "the tab pane stops at 160 dp: $tabAtTop")

            // Far down: the notes stop at their minimum.
            awtDrag(Point(x, tabBottom() - 3), Point(x, window.y + window.height - 5), steps = 24)
            settle()
            delay(500)
            settle()
            val notesAtBottom = boundsOf(StudioInspectorPaneTags.NOTES_PANE)
            println("NOTES_SMALL $theme dragged down: tab=${boundsOf(StudioInspectorPaneTags.TAB_PANE)} notes=$notesAtBottom")
            println("NOTES_HANDLE_EVIDENCE ${saveScreenshot("notes-small-$theme-3-down.png").absolutePath}")
            assertTrue(abs(notesAtBottom.height.toDouble() - 100.0) <= 2.0, "the notes stop at 100 dp: $notesAtBottom")
            val header = boundsOf("${SpeakerNotesPanelTags.SECTION}-header")
            assertTrue(header.y >= notesAtBottom.y, "the notes header stays inside the notes pane: $header in $notesAtBottom")
        }
    }

    private suspend fun QaStudio.showNotesSplit() {
        restOnBeat(sceneIndex = 0, frameIndex = 0)
        onUi { studioWorkspace.activeTab = StudioInspectorTab.Design }
        settle()
        automator.waitForNode(tag = StudioInspectorPaneTags.NOTES_SPLIT, timeout = 5.seconds)
        settle()
        delay(300)
    }

    private fun QaStudio.boundsOf(tag: String): Rectangle =
        checkNotNull(automator.findOneByTestTag(tag)?.boundsOnScreen) { "$tag is on screen" }

    private fun QaStudio.tabBottom(): Int = boundsOf(StudioInspectorPaneTags.TAB_PANE).let { it.y + it.height }

    private suspend fun QaStudio.pointerTo(at: Point) {
        input.mouseMove(at.x - 1, at.y)
        delay(30)
        input.mouseMove(at.x, at.y)
        delay(120)
        settle()
    }

    /** The cursor Compose set on the window for the last pointer position. */
    private fun QaStudio.cursorTypeAt(): Int {
        val types = mutableListOf<Int>()
        fun walk(c: Component) {
            if (c.isCursorSet) types += c.cursor.type
            if (c is Container) c.components.forEach(::walk)
        }
        walk(window)
        return types.lastOrNull { it != Cursor.DEFAULT_CURSOR } ?: Cursor.DEFAULT_CURSOR
    }

    /**
     * An 8x zoom of the 24 points around the divider, across the left of the inspector. A strip on
     * the left marks each handle row from [cursors]: green where it shows the resize cursor, red
     * where it does not.
     */
    private suspend fun QaStudio.saveDividerZoom(name: String, dividerTop: Int, cursors: Map<Int, Int>) {
        val image = screenshot()
        val origin = window.contentPane.locationOnScreen
        val scale = image.width.toDouble() / window.contentPane.width
        val inspector = boundsOf("ciacola-studio-unified-inspector")
        fun px(v: Double) = (v * scale).roundToInt()
        val left = px((inspector.x - origin.x).toDouble()).coerceAtLeast(0)
        val width = px(minOf(inspector.width, 160).toDouble()).coerceAtMost(image.width - left)
        val top = px((dividerTop - origin.y - 12).toDouble()).coerceAtLeast(0)
        val height = px(24.0).coerceAtMost(image.height - top)
        val crop = image.getSubimage(left, top, width, height)
        val zoom = 8
        val out = BufferedImage(width * zoom, height * zoom, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        g.drawImage(crop.getScaledInstance(width * zoom, height * zoom, java.awt.Image.SCALE_REPLICATE), 0, 0, null)
        val rowPx = scale * zoom
        for ((y, cursor) in cursors) {
            val rowTop = ((y - origin.y) * scale - top) * zoom
            g.color = if (cursor == Cursor.N_RESIZE_CURSOR) java.awt.Color(0x22, 0xC5, 0x5E) else java.awt.Color(0xEF, 0x44, 0x44)
            g.fillRect(0, rowTop.roundToInt() + 1, 6 * zoom, rowPx.roundToInt() - 2)
        }
        g.dispose()
        val file = File(evidenceDir, name).also { it.parentFile.mkdirs() }
        ImageIO.write(out, "png", file)
        println("NOTES_HANDLE_EVIDENCE ${file.absolutePath}")
    }

    private fun DeckThemePreset.label(): String = if (this == DeckThemePreset.KeynoteLight) "light" else "dark"

    private companion object {
        /** Half of the 8 dp handle; screen points are dp here. */
        const val HANDLE_HALF_DP = 4
    }
}
