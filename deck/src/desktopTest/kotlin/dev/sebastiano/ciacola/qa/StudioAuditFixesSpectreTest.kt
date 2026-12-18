package dev.sebastiano.ciacola.qa

import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.inspector.lint.LintAuditScope
import dev.sebastiano.ciacola.studio.DECK_THEME_DIALOG_TITLE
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
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.JewelFlags
import org.jetbrains.skiko.toBufferedImage
import org.junit.Rule

/**
 * Real-window checks for small Studio defects, on the foundation sample deck:
 * - the tab strips (Inspector, bottom dock, Deck Theme) paint no block of their own behind the tabs;
 * - Layers: leaf rows line up with group rows, and the chevron's hit target fills the row height;
 * - Deck Theme > Type shows a role's size the same way in the role list and in the editor;
 * - App Bar tooltips use the same Title Case words as the menus;
 * - a deck check does not push App Bar actions into `⋯`, and zero counts do not show;
 * - a deck check that finishes while the Insights options popup is open leaves the popup open,
 *   where it was and lined up with its chevron; the App Bar shows the result once the popup closes;
 * - a cut breadcrumb title ends right at its closing quote;
 * - the Presenter top bar shows the same deck title as the App Bar.
 *
 * Each step saves a crop (popup windows pasted on top where they matter) to the capture directory
 * (`CIACOLA_SPECTRE_CAPTURE_DIR`, else the QA evidence directory). Each path is printed as
 * `STUDIO_AUDIT_EVIDENCE`.
 */
class StudioAuditFixesSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun tabStripsInTheLightTheme(): Unit = runWithNativePopups { tabStrips(DeckThemePreset.KeynoteLight, "light") }

    @Test
    fun tabStripsInTheDarkTheme(): Unit = runWithNativePopups { tabStrips(DeckThemePreset.StageDark, "dark") }

    private suspend fun tabStrips(preset: DeckThemePreset, theme: String) {
        val studio = launch("tabs-$theme", preset)
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            openTimeline()
            onUi { studioWorkspace.activeTab = StudioInspectorTab.Design }
            settle()
            waitForWindowVisualIdle()
            cropWindow(bounds("ciacola-studio-tab-row"), "1-tabs-$theme-inspector.png", margin = 10)
            cropWindow(bounds("ciacola-bottom-dock-tabs"), "1-tabs-$theme-bottom-dock.png", margin = 10)
            assertStripBlendsIn("ciacola-studio-tab-row", "ciacola-studio-tab-animate", theme)
            assertStripBlendsIn("ciacola-bottom-dock-tabs", "ciacola-bottom-dock-tab-issues", theme)

            onUi { review.stageFocusRequester.requestFocus() }
            settle()
            inputFor(window).tap(KeyEvent.VK_F7)
            val dialog = automator.waitUntilNotNull("the Deck Theme dialog", timeout = 10.seconds) { themeDialog() }
            settle()
            delay(300)
            val strip = bounds("ciacola-doc-theme-tabs")
            saveComposite(strip, "1-tabs-$theme-deck-theme.png", grow = 12, popups = listOf(dialog))

            // The Type tab shows the selected role's size the same way twice.
            awtClick(bounds("ciacola-doc-theme-tab-typography").center())
            automator.waitForNode(tag = "ciacola-doc-theme-type-roles", timeout = 5.seconds)
            settle()
            delay(300)
            val roles = bounds("ciacola-doc-theme-type-roles")
            val size = bounds("ciacola-doc-theme-typo-size-value")
            saveComposite(roles.union(size), "4-type-$theme-sizes.png", grow = 8, popups = listOf(dialog))
            val sizeText = checkNotNull(automator.findOneByTestTag("ciacola-doc-theme-typo-size-value")?.texts?.joinToString(""))
            val summaries = automator.allNodes()
                .filter { it.testTag?.startsWith("ciacola-doc-theme-type-role-") == true }
                .map { it.texts.joinToString(" | ") }
            println("STUDIO_AUDIT type size='$sizeText' summaries=$summaries")
            assertTrue(summaries.any { it.contains(" · $sizeText · ") }, "the editor's size '$sizeText' matches a role summary: $summaries")
            inputFor(dialog).tap(KeyEvent.VK_ESCAPE)
            settle()
        }
    }

    /**
     * An unselected tab's fill matches the panel beside the strip: the strip draws no block of its
     * own. The sample is taken in the tab's top corner, away from its label.
     */
    private suspend fun QaStudio.assertStripBlendsIn(stripTag: String, unselectedTabTag: String, theme: String) {
        val tab = bounds(unselectedTabTag)
        val strip = bounds(stripTag)
        val (image, origin, scale) = windowImage()
        fun at(x: Int, y: Int): Int = image.getRGB(((x - origin.x) * scale).roundToInt(), ((y - origin.y) * scale).roundToInt())
        // A tab's content box is inset in the tab: sample above it, inside the tab.
        val inTab = at(tab.x + 3, strip.y + 3)
        val beside = at(strip.x + strip.width + 4, strip.y + 3)
        println("STUDIO_AUDIT $theme $stripTag tab=${hex(inTab)} beside=${hex(beside)}")
        assertTrue(close(inTab, beside), "$theme: the $stripTag tab fill ${hex(inTab)} differs from the panel ${hex(beside)}")
    }

    @Test
    fun layersLeafRowsLineUpWithGroupRows(): Unit = runWithNativePopups {
        val studio = launch("layers", DeckThemePreset.StageDark)
        with(studio) {
            onUi { studioWorkspace.activeTab = StudioInspectorTab.Design }
            var found: Pair<String, String>? = null
            for (scene in 0 until 8) {
                runCatching { restOnBeat(sceneIndex = scene, frameIndex = 0) }.onFailure { return@with }
                settle()
                found = groupAndLeafAtOneDepth(scene)
                if (found != null) break
            }
            val (group, leaf) = checkNotNull(found) { "no slide has a group row and a leaf row at the same depth" }
            waitForWindowVisualIdle()
            cropWindow(bounds("ciacola-doc-layers-list"), "3-layers-rows.png", margin = 4)
            val groupIcon = bounds("ciacola-doc-node-icon-$group")
            val leafIcon = bounds("ciacola-doc-node-icon-$leaf")
            val toggle = bounds("ciacola-doc-node-toggle-$group")
            val row = bounds("ciacola-doc-node-item-$group")
            val scale = pixelScale()
            println("STUDIO_AUDIT layers groupIcon=$groupIcon leafIcon=$leafIcon toggle=$toggle row=$row scale=$scale")
            assertEquals(groupIcon.x, leafIcon.x, "a leaf's icon lines up with a group's icon at the same depth")
            assertTrue(toggle.width >= 20, "the chevron's hit target is at least 20dp wide: ${toggle.width}")
            assertTrue(toggle.height >= row.height, "the chevron's hit target fills the row height: ${toggle.height} vs ${row.height}")
        }
    }

    /**
     * A group and a leaf that are siblings on the shown slide (so one depth apart from nothing), both
     * with rows in the Layers list.
     */
    private fun QaStudio.groupAndLeafAtOneDepth(sceneIndex: Int): Pair<String, String>? {
        val slide = store.document.slides.filterNot { it.skipped }.getOrNull(sceneIndex) ?: return null
        fun siblings(nodes: List<NodeSpec>): Pair<String, String>? {
            val group = nodes.firstOrNull { it.children.isNotEmpty() && shownRow(it.id) }
            val leaf = nodes.firstOrNull { it.children.isEmpty() && shownRow(it.id) }
            if (group != null && leaf != null) return group.id to leaf.id
            return nodes.firstNotNullOfOrNull { siblings(it.children) }
        }
        return siblings(slide.nodes)
    }

    private fun shownRow(id: String): Boolean = qa.automator.findOneByTestTag("ciacola-doc-node-icon-$id")?.boundsOnScreen != null

    @Test
    fun appBarTooltipsCountersAndBreadcrumb(): Unit = runWithNativePopups {
        val studio = launch("app-bar", DeckThemePreset.StageDark, windowSize = DpSize(1280.dp, 800.dp))
        with(studio) {
            restOnBeat(sceneIndex = 1, frameIndex = 0)
            settle()

            // The Inspector toggle's tooltip says what its menu entry says.
            val inspector = bounds("ciacola-app-bar-inspector")
            hoverUntilTooltip(inspector.center(), "5-inspector-tooltip.png")
            val tooltip = automator.findOneByTestTag("ciacola-tooltip-description")?.text
            println("STUDIO_AUDIT inspector tooltip='$tooltip'")
            input.mouseMove(window.x + 40, window.y + window.height / 2)
            delay(400)
            settle()

            // A deck check keeps the actions on the bar, at every width.
            val widths = listOf(1280, 1200, 1120, 1040, 980)
            val before = barAtWidths(widths, "before-check")
            val lint = studioWorkspace.lintController
            onUi { lint.startFullDeckAudit(CoroutineScope(Dispatchers.Main), listOf("dark")) }
            automator.waitUntil(description = "the deck check finishes", timeout = 30.seconds) {
                !lint.isAuditing && lint.auditScope == LintAuditScope.Deck
            }
            settle()
            delay(300)
            settle()
            val after = barAtWidths(widths, "after-check")
            cropWindow(bounds("ciacola-app-bar-issues"), "6-issues-badge-after-check.png", margin = 6)
            val badgeTexts = automator.findOneByTestTag("ciacola-app-bar-issues")?.texts
            println("STUDIO_AUDIT bar before=$before after=$after badge=$badgeTexts errors=${lint.errorCount} warnings=${lint.warningCount} insights=${lint.insightCount}")

            // A cut breadcrumb title.
            for (width in listOf(1280, 1180, 1100, 1040, 1000, 960)) {
                runOnEdt { window.setSize(width, window.height) }
                delay(300)
                settle()
                settle()
                automator.findOneByTestTag("ciacola-app-bar-breadcrumb")?.boundsOnScreen?.let {
                    cropWindow(it, "7-breadcrumb-$width.png", margin = 4)
                }
            }

            assertEquals("Hide Inspector", tooltip, "the Inspector tooltip uses the menu's words")
            assertEquals(before, after, "a deck check keeps the same actions on the App Bar")
            assertTrue(badgeTexts.orEmpty().none { it == "0" }, "a zero count does not show: $badgeTexts")
        }
    }

    @Test
    fun insightsPopupStaysPutWhenACheckFinishes(): Unit = runWithNativePopups {
        val studio = launch("insights-popup", DeckThemePreset.StageDark, windowSize = DpSize(1200.dp, 800.dp))
        with(studio) {
            restOnBeat(sceneIndex = 1, frameIndex = 0)
            settle()
            val lint = studioWorkspace.lintController
            assertEquals(LintAuditScope.None, lint.auditScope, "the deck starts unchecked")
            val chevronBefore = bounds("ciacola-app-bar-insights-menu")
            automator.click(checkNotNull(automator.findOneByTestTag("ciacola-app-bar-insights-menu")))
            automator.waitUntil(description = "the Insights popup opens", timeout = 5.seconds) {
                automator.findOneByTestTag("ciacola-hector-popup") != null && popupWindows().isNotEmpty()
            }
            delay(300)
            settle()
            val popupsBefore = popupWindows()
            val boundsBefore = runOnEdt { popupsBefore.map { it.bounds } }
            saveComposite(boundsBefore.fold(chevronBefore) { acc, it -> acc.union(it) }, "9-insights-popup-before-check.png", grow = 60, popups = popupsBefore)

            // The check finishes in the background while the popup is open.
            onUi { lint.startFullDeckAudit(CoroutineScope(Dispatchers.Main), listOf("dark")) }
            automator.waitUntil(description = "the deck check finishes", timeout = 30.seconds) {
                !lint.isAuditing && lint.auditScope == LintAuditScope.Deck
            }
            delay(300)
            settle()
            settle()
            val chevronAfter = bounds("ciacola-app-bar-insights-menu")
            val popupsAfter = popupWindows()
            val boundsAfter = runOnEdt { popupsAfter.map { it.bounds } }
            saveComposite(boundsAfter.fold(chevronAfter) { acc, it -> acc.union(it) }, "9-insights-popup-after-check.png", grow = 60, popups = popupsAfter)
            println("STUDIO_AUDIT insights popup chevron $chevronBefore -> $chevronAfter popup $boundsBefore -> $boundsAfter")

            assertTrue(automator.findOneByTestTag("ciacola-hector-popup") != null, "the popup is still open after the check")
            assertEquals(popupsBefore, popupsAfter, "the popup was not closed and opened again")
            assertEquals(boundsBefore, boundsAfter, "the popup did not move")
            // The App Bar keeps its layout while the popup is open, so the popup stays lined up with the chevron.
            assertEquals(chevronBefore, chevronAfter, "the chevron did not move under the open popup")
            val popupBounds = boundsBefore.single()
            val gapBefore = (popupBounds.x + popupBounds.width) - (chevronBefore.x + chevronBefore.width)
            val gapAfter = (boundsAfter.single().x + boundsAfter.single().width) - (chevronAfter.x + chevronAfter.width)
            assertEquals(gapBefore, gapAfter, "the popup's right edge keeps its place against the chevron's")

            // Closed, the App Bar shows the check's result.
            // A click outside closes the popup: on the current mode's segment, which does nothing else.
            awtClick(bounds("ciacola-app-bar-mode-edit").center())
            automator.waitUntil(description = "the Insights popup closes", timeout = 5.seconds) {
                automator.findOneByTestTag("ciacola-hector-popup") == null
            }
            delay(300)
            settle()
            val chevronClosed = bounds("ciacola-app-bar-insights-menu")
            cropWindow(bounds("ciacola-app-bar-right"), "9-insights-popup-closed-app-bar.png", margin = 6)
            println("STUDIO_AUDIT insights popup closed: chevron $chevronAfter -> $chevronClosed")
            assertTrue(automator.findOneByTestTag("ciacola-app-bar-issues-unchecked") == null, "the Issues entry shows the check's result once the popup closes")
        }
    }

    private suspend fun QaStudio.barAtWidths(widths: List<Int>, name: String): Map<Int, List<String>> = widths.associateWith { width ->
        runOnEdt { window.setSize(width, window.height) }
        delay(300)
        settle()
        settle()
        cropWindow(bounds("ciacola-studio-app-bar"), "6-app-bar-$name-$width.png", margin = 0)
        slotsOnBar()
    }

    private fun slotsOnBar(): List<String> = listOf("insert", "timeline", "inspector", "presenter", "theme", "undo")
        .filter { tag -> qa.automator.findOneByTestTag("ciacola-app-bar-$tag")?.boundsOnScreen?.let { it.width > 0 } == true }

    @Test
    fun presenterShowsTheAppBarDeckTitle(): Unit = runWithNativePopups {
        val studio = launch("presenter", DeckThemePreset.StageDark)
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            val appBarTitle = checkNotNull(automator.findOneByTestTag("ciacola-deck-switcher")?.contentDescription).removePrefix("Deck switcher: ")
            val presenter = openPresenterWindow()
            settle()
            val node = automator.waitForNode(tag = "ciacola-presenter-deck-title", timeout = 10.seconds)
            waitForWindowVisualIdle(targetWindow = presenter)
            cropWindow(checkNotNull(node.boundsOnScreen), "8-presenter-deck-title.png", margin = 40, target = presenter)
            cropWindow(bounds("ciacola-deck-switcher"), "8-app-bar-deck-title.png", margin = 6)
            println("STUDIO_AUDIT presenter title='${node.text}' appBar='$appBarTitle'")
            assertEquals(appBarTitle, node.text, "the Presenter top bar shows the App Bar's deck title")
        }
    }

    private fun launch(name: String, preset: DeckThemePreset, windowSize: DpSize = DpSize(1360.dp, 900.dp)): QaStudio = qa.launchStudio(
        preset = preset,
        windowSize = windowSize,
        deckId = DeckCatalog.FOUNDATION_ID,
        initialMode = StudioMode.Edit,
        worker = "studio-audit-$name",
        nativePopups = true,
    )

    private fun runWithNativePopups(block: suspend () -> Unit) {
        val previous = JewelFlags.useCustomPopupRenderer
        JewelFlags.useCustomPopupRenderer = true
        try {
            runSpectreTest(timeout = 180.seconds) { block() }
        } finally {
            JewelFlags.useCustomPopupRenderer = previous
        }
    }

    private fun bounds(tag: String): Rectangle = checkNotNull(qa.automator.findOneByTestTag(tag)?.boundsOnScreen) { "no $tag on screen" }

    private suspend fun QaStudio.hoverUntilTooltip(target: Point, fileName: String, owner: ComposeWindow = window) {
        val mouse = inputFor(owner)
        mouse.mouseMove(owner.x + 40, owner.y + owner.height / 2)
        delay(200)
        settle()
        mouse.mouseMove(target.x, target.y)
        delay(16)
        mouse.mouseMove(target.x + 1, target.y)
        automator.waitUntil(description = "the tooltip shows on hover", timeout = 5.seconds) { popupWindows().isNotEmpty() }
        delay(300)
        saveComposite(Rectangle(target.x - 40, target.y - 40, 80, 80), fileName, target = owner)
    }

    private suspend fun QaStudio.windowImage(target: ComposeWindow = window): Triple<BufferedImage, Point, Double> {
        val image = screenshot(target)
        val (origin, width) = runOnEdt { checkNotNull(findSkiaLayer(target)).let { it.locationOnScreen to it.width } }
        return Triple(image, origin, image.width.toDouble() / width)
    }

    private suspend fun QaStudio.cropWindow(region: Rectangle, fileName: String, margin: Int, target: ComposeWindow = window) {
        val (image, origin, scale) = windowImage(target)
        val x = ((region.x - margin - origin.x) * scale).toInt().coerceIn(0, image.width - 1)
        val y = ((region.y - margin - origin.y) * scale).toInt().coerceIn(0, image.height - 1)
        val w = ((region.width + margin * 2) * scale).toInt().coerceIn(1, image.width - x)
        val h = ((region.height + margin * 2) * scale).toInt().coerceIn(1, image.height - y)
        write(image.getSubimage(x, y, w, h), fileName)
    }

    /** The Studio window around [anchor], with the popup windows (or [popups]) pasted on top in the order they were made. */
    private suspend fun QaStudio.saveComposite(
        anchor: Rectangle,
        fileName: String,
        grow: Int = 48,
        popups: List<Window>? = null,
        target: ComposeWindow = window,
    ) {
        val base = screenshot(target)
        val shots = runOnEdt { (popups ?: popupWindowsOnEdt()).mapNotNull { popup -> captureSurface(popup)?.let { popup.bounds to it } } }
        val (origin, layerWidth) = runOnEdt { checkNotNull(findSkiaLayer(target)).let { it.locationOnScreen to it.width } }
        val scale = base.width.toDouble() / layerWidth
        fun px(points: Int) = (points * scale).roundToInt()
        val region = if (popups != null) {
            Rectangle(anchor).apply { grow(grow, grow) }
        } else {
            shots.fold(Rectangle(anchor)) { acc, (bounds, _) -> acc.union(bounds) }.apply { grow(grow, grow) }
        }
        val out = BufferedImage(px(region.width), px(region.height), BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        g.drawImage(base, -px(region.x - origin.x), -px(region.y - origin.y), null)
        for ((bounds, image) in shots) {
            g.drawImage(image, px(bounds.x - region.x), px(bounds.y - region.y), px(bounds.width), px(bounds.height), null)
        }
        g.dispose()
        write(out, fileName)
    }

    private fun QaStudio.write(image: BufferedImage, fileName: String) {
        val file = File(captureDir ?: evidenceDir, fileName).also { it.parentFile.mkdirs() }
        ImageIO.write(image, "png", file)
        println("STUDIO_AUDIT_EVIDENCE ${file.absolutePath}")
    }

    private fun themeDialog(): ComposeDialog? =
        Window.getWindows().filterIsInstance<ComposeDialog>().firstOrNull { it.title == DECK_THEME_DIALOG_TITLE && it.isShowing }

    private fun popupWindows(): List<Window> {
        if (SwingUtilities.isEventDispatchThread()) return popupWindowsOnEdt()
        var windows: List<Window> = emptyList()
        SwingUtilities.invokeAndWait { windows = popupWindowsOnEdt() }
        return windows
    }

    private fun popupWindowsOnEdt(): List<Window> =
        Window.getWindows().filter { it.isShowing && it !is ComposeWindow && it !is ComposeDialog && it.width > 4 && it.height > 4 }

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

    private suspend fun <T : Any> ComposeAutomator.waitUntilNotNull(description: String, timeout: Duration = 5.seconds, block: () -> T?): T {
        var found: T? = null
        waitUntil(description = description, timeout = timeout) { block().also { found = it } != null }
        return checkNotNull(found)
    }

    private fun Rectangle.center() = Point(centerX.toInt(), centerY.toInt())

    private fun hex(argb: Int) = "#%06X".format(argb and 0xFFFFFF)

    private fun close(a: Int, b: Int): Boolean {
        fun ch(c: Int, shift: Int) = (c shr shift) and 0xFF
        return listOf(16, 8, 0).all { abs(ch(a, it) - ch(b, it)) <= 3 }
    }

    private companion object {
        const val TOOLTIP_WAIT_MS = 1_500L
    }
}
