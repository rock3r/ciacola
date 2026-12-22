package dev.sebastiano.ciacola.qa

import androidx.compose.ui.awt.ComposeWindow
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.studio.DECK_THEME_DIALOG_TITLE
import dev.sebastiano.ciacola.studio.StudioSettingsDialogTags
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.awt.Window
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.JewelFlags
import org.junit.Rule

/**
 * The colour popovers in the full Studio window (not a standalone inspector host), in both themes:
 * the element colour popover (Text ▸ Color) and the theme colour picker in the Deck Theme dialog open in
 * a native popup window with rounded corners, never opaque black ones, and the element popover's
 * theme colour list opens scrolled to the selected colour (Danger, below the list's first screen).
 *
 * The popover captures and 8x corner zooms go to the QA evidence directory; each path is printed
 * as `COLOR_POPOVER_EVIDENCE`.
 */
class ColorPopoverStudioSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun elementColorPopoverInStudioInDarkTheme(): Unit = runSpectreTest(timeout = 120.seconds) {
        elementColorPopover(DeckThemePreset.StageDark)
    }

    @Test
    fun elementColorPopoverInStudioInLightTheme(): Unit = runSpectreTest(timeout = 120.seconds) {
        elementColorPopover(DeckThemePreset.KeynoteLight)
    }

    @Test
    fun themeColorPickerInStudioInDarkTheme(): Unit = runSpectreTest(timeout = 120.seconds) {
        themeColorPicker(DeckThemePreset.StageDark)
    }

    @Test
    fun themeColorPickerInStudioInLightTheme(): Unit = runSpectreTest(timeout = 120.seconds) {
        themeColorPicker(DeckThemePreset.KeynoteLight)
    }

    private suspend fun elementColorPopover(preset: DeckThemePreset) = withNativePopups {
        val theme = preset.label()
        with(qa.launchStudio(preset = preset, worker = "color-popover-$theme", documentFactory = { fixture() to deckSpecimens { } }, nativePopups = true)) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            onUi {
                studioWorkspace.activeTab = StudioInspectorTab.Design
                elementController.selectNode("title")
            }
            settle()
            val opener = scrollIntoView("ciacola-doc-text-color-token-dropdown", paneTag = "ciacola-doc-element-inspector")
            println("COLOR_POPOVER opener=${opener.boundsOnScreen}")
            automator.click(opener)
            moveOffTheOpener()
            val popup = awaitPopupWindow("ciacola-doc-text-color-popover")
            checkCorners(popup, "element-color-$theme")

            val list = checkNotNull(automator.findOneByTestTag("ciacola-doc-text-color-token-list")?.boundsOnScreen)
            val row = checkNotNull(automator.findOneByTestTag("ciacola-doc-text-color-token-danger")?.boundsOnScreen)
            println("COLOR_POPOVER $theme list=$list selected=$row")
            assertTrue(row.y >= list.y - 1 && row.y + row.height <= list.y + list.height + 1, "the selected Danger row ($row) is inside the visible list ($list)")
            pressEscape()
        }
    }

    private suspend fun themeColorPicker(preset: DeckThemePreset) = withNativePopups {
        val theme = preset.label()
        with(qa.launchStudio(preset = preset, worker = "theme-color-$theme", documentFactory = { fixture() to deckSpecimens { } }, nativePopups = true)) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            onUi { studioWorkspace.themeSheetOpen = true }
            settle()
            // The Deck Theme dialog is a window of its own (#193): scroll inside it.
            var dialog: java.awt.Window? = null
            automator.waitUntil(description = "the Deck Theme dialog is shown", timeout = 10.seconds) {
                dialog = java.awt.Window.getWindows().firstOrNull {
                    it is java.awt.Dialog && it.title == DECK_THEME_DIALOG_TITLE && it.isShowing
                }
                dialog != null
            }
            settle()
            val opener = scrollIntoView(
                "ciacola-doc-theme-color-swatch-accent",
                paneTag = StudioSettingsDialogTags.DECK_THEME,
                target = checkNotNull(dialog),
                bottomMargin = 80,
            )
            println("COLOR_POPOVER opener=${opener.boundsOnScreen}")
            automator.click(opener)
            // The modal dialog blocks the Studio window: move within the dialog, over its footer.
            moveOffTheOpener(checkNotNull(dialog))
            val popup = awaitPopupWindow("design-color-accent-popover")
            checkCorners(popup, "theme-color-$theme")
            pressEscape()
        }
    }

    private fun fixture(): DeckDocument = DeckDocument(
        id = "color-popover-studio",
        title = "Colour Popover Studio",
        defaultTheme = "dark",
        themes = mapOf(
            "dark" to DeckThemeSpec(preset = "stageDark"),
            "light" to DeckThemeSpec(preset = "keynoteLight"),
        ),
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "Colour",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(x = 100.0, y = 100.0, w = 800.0, h = 200.0),
                        // Danger sits near the end of the theme colours, below the list's first screen.
                        text = TextPayload(value = RichTextValue.Plain("Title"), style = "body", color = "danger"),
                    ),
                ),
            ),
        ),
    )

    /**
     * Scrolls the pane tagged [paneTag] in [target] until the node tagged [tag] is fully on screen,
     * [bottomMargin] above the bottom of the window (in the Studio window, above the Speaker Notes).
     */
    private suspend fun QaStudio.scrollIntoView(
        tag: String,
        paneTag: String,
        target: java.awt.Window = window,
        bottomMargin: Int = 280,
    ): dev.sebastiano.spectre.core.AutomatorNode {
        automator.waitForNode(tag = tag, timeout = 10.seconds)
        val pane = checkNotNull(automator.waitForNode(tag = paneTag, timeout = 10.seconds).boundsOnScreen)
        val content = (target as javax.swing.RootPaneContainer).contentPane.let { Rectangle(it.locationOnScreen, it.size) }
        val wheel = inputFor(target)
        repeat(40) {
            val box = automator.findOneByTestTag(tag)?.boundsOnScreen
            if (box != null && box.height > 4 && box.y > content.y + 80 && box.y + box.height < content.y + content.height - bottomMargin) {
                return checkNotNull(automator.findOneByTestTag(tag))
            }
            wheel.mouseMove(pane.x + pane.width / 2, pane.y + 120)
            wheel.mouseWheel(1)
            delay(60)
            settle()
        }
        return checkNotNull(automator.findOneByTestTag(tag)) { "$tag is on screen" }
    }

    /** Moves the pointer off the opener, so its tooltip does not cover the popover. */
    private suspend fun QaStudio.moveOffTheOpener(target: java.awt.Window = window) {
        inputFor(target).mouseMove(target.x + 40, target.y + target.height - 40)
        delay(100)
    }

    private suspend fun QaStudio.pressEscape() {
        automator.pressKey(java.awt.event.KeyEvent.VK_ESCAPE)
        settle()
    }

    /** Bounds on screen of the native popup window that holds the node tagged [popoverTag]. */
    private suspend fun QaStudio.awaitPopupWindow(popoverTag: String): Rectangle {
        automator.waitForNode(tag = popoverTag, timeout = 10.seconds)
        fun content(): Rectangle? = automator.findOneByTestTag(popoverTag)?.boundsOnScreen
        fun popups(): List<Rectangle> = Window.getWindows()
            .filter { it.isShowing && it !is ComposeWindow && it.width > 40 && it.height > 40 }
            .map { it.bounds }
        // The window moves to its place after the first frame, so the content is read again each time.
        fun find(): Rectangle? = content()?.let { c -> popups().firstOrNull { it.contains(c.x + c.width / 2, c.y + c.height / 2) } }
        try {
            automator.waitUntil(description = "the popover's native window", timeout = 10.seconds) { find() != null }
        } catch (e: IllegalStateException) {
            throw IllegalStateException("no window holds the popover: content=${content()} windows=${popups()}", e)
        }
        // Size, position and corner clipping are applied after the first frame.
        delay(600)
        automator.waitForIdle()
        val bounds = checkNotNull(find()) { "the popover window closed" }
        println("COLOR_POPOVER window=$bounds content=${content()}")
        return bounds
    }

    private suspend fun QaStudio.checkCorners(bounds: Rectangle, name: String) {
        val image = automator.screenshotAtDeviceScale(bounds)
        val scale = image.width.toDouble() / bounds.width
        save(image, "$name-popover.png")
        saveCornerZooms(image, scale, name)
        // The pixels on each corner's diagonal, within one point of the window corner, lie outside
        // any rounded shape. A rectangular, opaque popup window paints them black.
        val reach = scale.roundToInt().coerceAtLeast(1)
        val corners = mapOf<String, (Int) -> Pair<Int, Int>>(
            "top-left" to { d -> d to d },
            "top-right" to { d -> image.width - 1 - d to d },
            "bottom-left" to { d -> d to image.height - 1 - d },
            "bottom-right" to { d -> image.width - 1 - d to image.height - 1 - d },
        )
        val black = corners
            .mapValues { (_, at) -> (0 until reach).map(at).filter { (x, y) -> isOpaqueBlack(image.getRGB(x, y)) } }
            .filterValues { it.isNotEmpty() }
        assertTrue(
            black.isEmpty(),
            "$name: popover window corners are opaque black: " +
                black.map { (corner, points) -> "$corner ${points.map { (x, y) -> "%06X".format(image.getRGB(x, y) and 0xFFFFFF) }}" },
        )
    }

    private fun isOpaqueBlack(argb: Int): Boolean {
        val r = argb shr 16 and 0xFF
        val g = argb shr 8 and 0xFF
        val b = argb and 0xFF
        return maxOf(r, g, b) < 14
    }

    private fun QaStudio.save(image: BufferedImage, fileName: String) {
        val file = File(evidenceDir, fileName).also { it.parentFile.mkdirs() }
        ImageIO.write(image, "png", file)
        println("COLOR_POPOVER_EVIDENCE ${file.absolutePath}")
    }

    /** 8x nearest-neighbour zooms of a 20-point square at each corner of the popover window. */
    private fun QaStudio.saveCornerZooms(image: BufferedImage, scale: Double, name: String) {
        val side = (20 * scale).roundToInt().coerceAtMost(minOf(image.width, image.height))
        val zoom = 8
        val origins = listOf(0 to 0, image.width - side to 0, 0 to image.height - side, image.width - side to image.height - side)
        val sheet = BufferedImage(side * zoom * 2 + zoom, side * zoom * 2 + zoom, BufferedImage.TYPE_INT_RGB)
        val g = sheet.createGraphics()
        g.color = java.awt.Color.MAGENTA
        g.fillRect(0, 0, sheet.width, sheet.height)
        origins.forEachIndexed { index, (ox, oy) ->
            val crop = image.getSubimage(ox, oy, side, side)
            val dx = (index % 2) * (side * zoom + zoom)
            val dy = (index / 2) * (side * zoom + zoom)
            g.drawImage(crop.getScaledInstance(side * zoom, side * zoom, java.awt.Image.SCALE_REPLICATE), dx, dy, null)
        }
        g.dispose()
        save(sheet, "$name-corners-8x.png")
    }

    private fun DeckThemePreset.label(): String = if (this == DeckThemePreset.KeynoteLight) "light" else "dark"

    /** Runs [block] with Jewel popups in their own native windows, as `main()` sets them up. */
    @OptIn(ExperimentalJewelApi::class)
    private inline fun withNativePopups(block: () -> Unit) {
        val previous = JewelFlags.useCustomPopupRenderer
        JewelFlags.useCustomPopupRenderer = true
        try {
            block()
        } finally {
            JewelFlags.useCustomPopupRenderer = previous
        }
    }
}
