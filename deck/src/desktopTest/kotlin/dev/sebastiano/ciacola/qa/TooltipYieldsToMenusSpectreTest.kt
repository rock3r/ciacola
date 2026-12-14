package dev.sebastiano.ciacola.qa

import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.core.ComposeAutomator
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.Rectangle
import java.awt.Window
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import java.lang.ref.Reference
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.JewelFlags
import org.jetbrains.skiko.toBufferedImage
import org.junit.Rule

/**
 * Real-window checks that a hover tooltip gets out of the way of a menu, on the foundation sample
 * deck, with popups in native windows as in the app (`JewelFlags.useCustomPopupRenderer`).
 *
 * - Layers: the pointer rests on a row until its tooltip shows, then `Shift+F10` opens the row's
 *   menu. Jewel hides a tooltip only on a press or when the pointer leaves, so before the fix the
 *   tooltip stayed on top of the menu.
 * - Timeline: the pointer rests on the header's `+` until its tooltip shows, then a click opens the
 *   `+` menu. The click hides the tooltip, but the next pointer move over `+` started it again, and
 *   it showed on top of the menu.
 *
 * - Timeline header band: the pointer rests on a beat tick or a transition pill until its tooltip
 *   shows, then a right-click opens its context menu.
 * - Timeline transport bar, in a narrow window: the pointer rests on the View menu button (`⋯`)
 *   until its tooltip shows, then a click opens the View menu.
 * - App Bar: the pointer rests on Insert, or on `⋯`, until its tooltip shows, then a click opens its
 *   menu.
 *
 * The header band and App Bar sites once hid their tooltips with their own flags. Now only the
 * window-wide rule in `ProvideTooltipsYieldToPopups` does it, so these cases prove that it covers
 * them. They run in the dark theme only: the theme does not change which popups open.
 *
 * In every case, the menu stays open while the pointer rests on the control and then moves into the
 * menu, each time for longer than the tooltip delay. The only popup window on screen must be the menu.
 *
 * Each step saves a window-only picture: the Studio window with its popup windows pasted on top in
 * the order they were made. Set `CIACOLA_SPECTRE_CAPTURE_DIR` to choose the folder.
 */
class TooltipYieldsToMenusSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun layersRowMenuHidesTheRowTooltipInDarkTheme(): Unit = runWithNativePopups { layersRowMenu(DeckThemePreset.StageDark, "dark") }

    @Test
    fun layersRowMenuHidesTheRowTooltipInLightTheme(): Unit = runWithNativePopups { layersRowMenu(DeckThemePreset.KeynoteLight, "light") }

    @Test
    fun timelineAddMenuHidesTheButtonTooltipInDarkTheme(): Unit = runWithNativePopups { timelineAddMenu(DeckThemePreset.StageDark, "dark") }

    @Test
    fun timelineAddMenuHidesTheButtonTooltipInLightTheme(): Unit = runWithNativePopups { timelineAddMenu(DeckThemePreset.KeynoteLight, "light") }

    @Test
    fun headerBeatTickMenuHidesTheTickTooltip(): Unit = runWithNativePopups {
        val studio = launch("header-beat")
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            openTimeline()
            // Not a slide's first beat: that tick can share its spot with a transition pill.
            val tick = automator.waitUntilNotNull("a beat tick in the header band") {
                automator.allNodes().firstOrNull {
                    val tag = it.testTag
                    tag != null && tag.startsWith(BEAT_TICK_TAG_PREFIX) && !tag.endsWith("-0") && it.boundsOnScreen != null
                }
            }
            val tickBounds = checkNotNull(tick.boundsOnScreen)
            hoverUntilTooltip(tickBounds.center(), "header-beat")

            val before = popupWindows()
            awtClick(tickBounds.center(), buttonMask = InputEvent.BUTTON3_DOWN_MASK)
            automator.waitUntilNotNull("a right-click opens the tick's menu") { automator.findOneByText(ADD_BUILD_STEP_AFTER) }
            checkOnlyTheMenuShows(before, tickBounds, ADD_BUILD_STEP_AFTER, "header-beat")
            automator.pressKey(KeyEvent.VK_ESCAPE)
            settle()
        }
    }

    @Test
    fun headerTransitionPillMenuHidesThePillTooltip(): Unit = runWithNativePopups {
        val studio = launch("header-transition")
        with(studio) {
            openTimeline()
            // The first transition the header band draws as a pill. Its menu offers Ask Agent.
            val info = controller.snapshot.transitionHeaders.first {
                it.transitionSpec.type != TransitionType.None && it.segmentMs > 0
            }
            val pill = automator.waitForNode(tag = "ciacola-header-transition-${info.fromSlideId}-${info.toSlideId}", timeout = 5.seconds)
            val pillBounds = checkNotNull(pill.boundsOnScreen)
            hoverUntilTooltip(pillBounds.center(), "header-transition")

            val before = popupWindows()
            awtClick(pillBounds.center(), buttonMask = InputEvent.BUTTON3_DOWN_MASK)
            automator.waitUntilNotNull("a right-click opens the pill's menu") { automator.findOneByText(ASK_AGENT) }
            checkOnlyTheMenuShows(before, pillBounds, ASK_AGENT, "header-transition")
            automator.pressKey(KeyEvent.VK_ESCAPE)
            settle()
        }
    }

    @Test
    fun transportViewMenuHidesTheButtonTooltip(): Unit = runWithNativePopups {
        // Narrow enough that the transport bar folds zoom and Fit into the View menu.
        val studio = launch("view-menu", windowSize = NARROW_WINDOW)
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            openTimeline()
            clickToOpenMenu(VIEW_MENU_TAG, ZOOM_IN, "view-menu")
        }
    }

    @Test
    fun appBarInsertMenuHidesTheButtonTooltip(): Unit = runWithNativePopups {
        val studio = launch("app-bar-insert")
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            clickToOpenMenu(INSERT_BUTTON_TAG, SHAPE, "app-bar-insert")
        }
    }

    @Test
    fun appBarOverflowMenuHidesTheButtonTooltip(): Unit = runWithNativePopups {
        val studio = launch("app-bar-overflow")
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            clickToOpenMenu(OVERFLOW_BUTTON_TAG, EXPORT_PDF, "app-bar-overflow")
        }
    }

    private fun launch(name: String, windowSize: DpSize = DpSize(1360.dp, 900.dp)): QaStudio = qa.launchStudio(
        preset = DeckThemePreset.StageDark,
        windowSize = windowSize,
        deckId = DeckCatalog.FOUNDATION_ID,
        initialMode = StudioMode.Edit,
        worker = "tooltip-menu-$name",
        nativePopups = true,
    )

    /** Rests the pointer on the button tagged [tag] until its tooltip shows, then clicks it to open its menu. */
    private suspend fun QaStudio.clickToOpenMenu(tag: String, menuItemText: String, name: String) {
        val button = automator.waitForNode(tag = tag, timeout = 5.seconds)
        val buttonBounds = checkNotNull(button.boundsOnScreen)
        hoverUntilTooltip(buttonBounds.center(), name)

        val before = popupWindows()
        awtClick(buttonBounds.center())
        automator.waitUntilNotNull("a click opens the menu of $tag") { automator.findOneByText(menuItemText) }
        checkOnlyTheMenuShows(before, buttonBounds, menuItemText, name)
        automator.pressKey(KeyEvent.VK_ESCAPE)
        settle()
    }

    private fun runWithNativePopups(block: suspend () -> Unit) {
        val previous = JewelFlags.useCustomPopupRenderer
        JewelFlags.useCustomPopupRenderer = true
        try {
            runSpectreTest(timeout = 180.seconds) { block() }
        } finally {
            JewelFlags.useCustomPopupRenderer = previous
        }
    }

    private suspend fun layersRowMenu(preset: DeckThemePreset, theme: String) {
        val studio = qa.launchStudio(
            preset = preset,
            deckId = DeckCatalog.FOUNDATION_ID,
            worker = "tooltip-menu-layers-$theme",
            nativePopups = true,
        )
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            onUi { studioWorkspace.activeTab = StudioInspectorTab.Design }
            settle()
            val row = automator.waitUntilNotNull("a Layers row") {
                automator.allNodes().firstOrNull { it.testTag?.startsWith(ROW_TAG_PREFIX) == true && it.boundsOnScreen != null }
            }
            val rowTag = checkNotNull(row.testTag)
            // A click selects the row and gives the Layers tree the keyboard, for Shift+F10 below.
            awtClick(checkNotNull(row.boundsOnScreen).center())
            settle()
            automator.waitUntil(description = "the Layers tree has the keyboard", timeout = 5.seconds) {
                elementController.layersTreeHasFocus
            }
            // The selection can move the rows: read the row's place again.
            val rowBounds = checkNotNull(automator.waitForNode(tag = rowTag, timeout = 5.seconds).boundsOnScreen)
            hoverUntilTooltip(rowBounds.center(), "layers-$theme")

            val before = popupWindows()
            automator.pressKey(KeyEvent.VK_F10, InputEvent.SHIFT_DOWN_MASK)
            automator.waitUntilNotNull("Shift+F10 opens the row's menu") { automator.findOneByText(DUPLICATE) }
            checkOnlyTheMenuShows(before, rowBounds, DUPLICATE, "layers-$theme")
            automator.pressKey(KeyEvent.VK_ESCAPE)
            settle()
        }
    }

    private suspend fun timelineAddMenu(preset: DeckThemePreset, theme: String) {
        val studio = qa.launchStudio(
            preset = preset,
            deckId = DeckCatalog.FOUNDATION_ID,
            worker = "tooltip-menu-timeline-$theme",
            nativePopups = true,
        )
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            openTimeline()
            val button = automator.waitForNode(tag = ADD_BUTTON_TAG, timeout = 5.seconds)
            val buttonBounds = checkNotNull(button.boundsOnScreen)
            hoverUntilTooltip(buttonBounds.center(), "timeline-$theme")

            val before = popupWindows()
            awtClick(buttonBounds.center())
            automator.waitUntilNotNull("a click opens the + menu") { automator.findOneByText(ADD_BUILD_STEP) }
            checkOnlyTheMenuShows(before, buttonBounds, ADD_BUILD_STEP, "timeline-$theme")
            automator.pressKey(KeyEvent.VK_ESCAPE)
            settle()
        }
    }

    /** Rests the pointer away from [target], then on it, until a tooltip window shows. */
    private suspend fun QaStudio.hoverUntilTooltip(target: Point, name: String) {
        input.mouseMove(window.x + 40, window.y + window.height / 2)
        delay(200)
        settle()
        input.mouseMove(target.x, target.y)
        delay(16)
        input.mouseMove(target.x + 1, target.y)
        automator.waitUntil(description = "the tooltip shows on hover", timeout = 5.seconds) {
            popupWindows().isNotEmpty()
        }
        // A native popup window takes its place on screen after its first frame.
        delay(300)
        saveComposite(Rectangle(target.x - 40, target.y - 40, 80, 80), "tooltip-menu-$name-0-tooltip.png")
    }

    /**
     * With the menu open, the pointer first rests on [anchor], then moves onto the menu row that
     * shows [menuItemText]. Each wait is longer than the tooltip delay. The menu must be the only
     * popup window on screen all that time.
     */
    private suspend fun QaStudio.checkOnlyTheMenuShows(
        before: List<Window>,
        anchor: Rectangle,
        menuItemText: String,
        name: String,
    ) {
        settle()
        delay(300)
        val menuItem = checkNotNull(automator.findOneByText(menuItemText)?.boundsOnScreen) { "the menu row '$menuItemText'" }
        val itemCenter = menuItem.center()
        // The menu's window is the first one made after it opened that holds the row. A tooltip that
        // comes back is made after the menu.
        val menuWindow = popupWindows().firstOrNull { it !in before && it.bounds.contains(itemCenter) }
        checkNotNull(menuWindow) { "no new popup window holds the menu row: ${popupWindows().map { it.bounds }}" }

        // A resting pointer still gets moves: Compose sends one when the layout under it changes.
        input.mouseMove(anchor.centerX.toInt() + 2, anchor.centerY.toInt())
        delay(TOOLTIP_WAIT_MS)
        saveComposite(anchor, "tooltip-menu-$name-1-menu-open.png")
        assertOnlyMenu(menuWindow, "with the pointer resting on the control")

        input.mouseMove(itemCenter.x, itemCenter.y)
        delay(TOOLTIP_WAIT_MS)
        saveComposite(anchor, "tooltip-menu-$name-2-pointer-on-menu.png")
        assertOnlyMenu(menuWindow, "with the pointer on the menu")
    }

    private fun assertOnlyMenu(menuWindow: Window, situation: String) {
        val showing = popupWindows()
        assertTrue(menuWindow in showing, "the menu is still open $situation")
        assertEquals(
            listOf(menuWindow.bounds),
            showing.map { it.bounds },
            "the menu is the only popup on screen $situation; another popup is a tooltip drawn over it",
        )
    }

    /** Native popup windows on screen: tooltips and menus. Studio windows are ComposeWindows. */
    private fun popupWindows(): List<Window> {
        if (SwingUtilities.isEventDispatchThread()) return popupWindowsOnEdt()
        var windows: List<Window> = emptyList()
        SwingUtilities.invokeAndWait { windows = popupWindowsOnEdt() }
        return windows
    }

    /**
     * Saves the Studio window around [anchor] with every popup window pasted on top in the order the
     * windows were made. Each window comes from its own drawing surface, so no other app shows up.
     */
    private suspend fun QaStudio.saveComposite(anchor: Rectangle, fileName: String) {
        val base = screenshot(window)
        val popups = runOnEdt { popupWindowsOnEdt().mapNotNull { popup -> captureSurface(popup)?.let { popup.bounds to it } } }
        val (origin, layerWidth) = runOnEdt { checkNotNull(findSkiaLayer(window)).let { it.locationOnScreen to it.width } }
        val scale = base.width.toDouble() / layerWidth
        fun px(points: Int) = (points * scale).roundToInt()
        val windowArea = Rectangle(origin.x, origin.y, layerWidth, (base.height / scale).roundToInt())
        val region = popups.fold(Rectangle(anchor)) { acc, (bounds, _) -> acc.union(bounds) }
            .apply { grow(48, 48) }
            .intersection(windowArea)
        val out = BufferedImage(px(region.width), px(region.height), BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        g.drawImage(base, -px(region.x - origin.x), -px(region.y - origin.y), null)
        for ((bounds, image) in popups) {
            g.drawImage(image, px(bounds.x - region.x), px(bounds.y - region.y), px(bounds.width), px(bounds.height), null)
        }
        g.dispose()
        val file = File(captureDir ?: evidenceDir, fileName).also { it.parentFile.mkdirs() }
        ImageIO.write(out, "png", file)
        println("TOOLTIP_MENU_EVIDENCE ${file.absolutePath} popups=${popups.map { it.first }}")
    }

    private fun popupWindowsOnEdt(): List<Window> =
        Window.getWindows().filter { it.isShowing && it !is ComposeWindow && it.width > 4 && it.height > 4 }

    private fun captureSurface(popup: Window): BufferedImage? {
        val bitmap = findSkiaLayer(popup)?.screenshot() ?: return null
        return try {
            val raw = bitmap.toBufferedImage()
            BufferedImage(raw.width, raw.height, BufferedImage.TYPE_INT_ARGB).also { argb ->
                argb.createGraphics().apply { drawImage(raw, 0, 0, null) }.dispose()
            }
        } finally {
            Reference.reachabilityFence(bitmap)
            bitmap.close()
        }
    }

    private suspend fun <T : Any> ComposeAutomator.waitUntilNotNull(
        description: String,
        timeout: Duration = 5.seconds,
        block: () -> T?,
    ): T {
        var found: T? = null
        waitUntil(description = description, timeout = timeout) { block().also { found = it } != null }
        return checkNotNull(found)
    }

    private fun Rectangle.center() = Point(centerX.toInt(), centerY.toInt())

    private companion object {
        const val ROW_TAG_PREFIX = "ciacola-doc-node-item-"
        const val ADD_BUTTON_TAG = "ciacola-doc-timeline-insert-beat"
        const val DUPLICATE = "Duplicate"
        const val ADD_BUILD_STEP = "Add Build Step"
        const val BEAT_TICK_TAG_PREFIX = "ciacola-header-beat-"
        const val ADD_BUILD_STEP_AFTER = "Add Build Step After"
        const val ASK_AGENT = "Ask Agent\u2026"
        const val VIEW_MENU_TAG = "ciacola-doc-timeline-zoom-menu"
        const val ZOOM_IN = "Zoom in"
        const val INSERT_BUTTON_TAG = "ciacola-app-bar-insert"
        const val SHAPE = "Shape"
        const val OVERFLOW_BUTTON_TAG = "ciacola-app-bar-overflow"
        const val EXPORT_PDF = "Export PDF\u2026"
        val NARROW_WINDOW = DpSize(760.dp, 900.dp)

        /** Longer than Jewel's tooltip show delay, so a tooltip that would come back has time to. */
        const val TOOLTIP_WAIT_MS = 1_500L
    }
}
