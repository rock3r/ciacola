@file:OptIn(ComposeToolingApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.tooling.ComposeToolingApi
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.qa.createWritableDecksTempCopy
import dev.sebastiano.ciacola.qa.findSkiaLayer
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Window
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import java.lang.ref.Reference
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.jetbrains.skiko.toBufferedImage
import org.junit.Rule

/**
 * Three small Deck Theme and Review fixes, in a real Studio window on the foundation sample deck in
 * the light theme.
 *
 * - Motion defaults: the Duration slider starts at the same x as the Curve and Transition boxes, and
 *   its "modified" dot resets the duration.
 * - Slide palettes: the empty state has an Add Palette button next to its sentence, and the button
 *   adds a palette.
 * - Review mode draws the 1dp stage hairline, so the slide edge shows when the slide background
 *   matches the canvas around it.
 *
 * Each step saves a crop to the capture directory (`CIACOLA_SPECTRE_CAPTURE_DIR`, else the QA
 * evidence directory) before it checks anything, and prints its path as `POLISH_EVIDENCE`.
 */
class DeckThemeAndReviewPolishSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun motionDefaultsPalettesAndReviewStageEdge(): Unit = runSpectreTest(timeout = 180.seconds) {
        val decks = createWritableDecksTempCopy("ciacola-theme-polish-")
        try {
            val studio = qa.launchStudio(
                preset = DeckThemePreset.KeynoteLight,
                windowSize = DpSize(1360.dp, 860.dp),
                deckId = "foundation",
                decksDir = decks,
                worker = "theme-review-polish",
            )
            val failures = mutableListOf<String>()
            fun expect(ok: Boolean, message: String) {
                if (!ok) failures += message
            }
            with(studio) {
                restOnBeat(sceneIndex = 1, frameIndex = 0)
                onUi { review.stageFocusRequester.requestFocus() }
                automator.waitUntil(description = "the stage holds the keyboard", timeout = 5.seconds) { review.stageHasFocus }
                settle()

                inputFor(window).tap(KeyEvent.VK_F7)
                val dialog = awaitThemeDialog()

                // Motion defaults.
                clickNode(dialog, "ciacola-doc-theme-tab-motion")
                automator.waitForNode(tag = "ciacola-doc-theme-motion-curve", timeout = 5.seconds)
                settle()
                saveCrop(dialog, "ciacola-doc-theme-motion-section", "motion-defaults.png")
                val slider = checkNotNull(boundsOf(dialog, "ciacola-doc-theme-motion-duration-slider"))
                val curve = checkNotNull(boundsOf(dialog, "ciacola-doc-theme-motion-curve"))
                val transition = checkNotNull(boundsOf(dialog, "ciacola-doc-theme-motion-transition"))
                println("POLISH_MOTION_LEFT slider=${slider.left} curve=${curve.left} transition=${transition.left}")
                expect(abs(slider.left - curve.left) <= 1f, "Duration starts where Curve starts (${slider.left} vs ${curve.left})")
                expect(abs(transition.left - curve.left) <= 1f, "Transition starts where Curve starts (${transition.left} vs ${curve.left})")
                assertNotNull(onUi { themeController.currentThemeSpec().motion?.durationMs }, "the foundation deck sets a duration")
                clickNode(dialog, "ciacola-doc-theme-motion-duration-modified-dot")
                val reset = runCatching {
                    automator.waitUntil(description = "the dot resets the duration", timeout = 3.seconds) {
                        themeController.currentThemeSpec().motion?.durationMs == null
                    }
                }.isSuccess
                expect(reset, "the Duration dot resets the duration")
                if (reset) expect(boundsOf(dialog, "ciacola-doc-theme-motion-duration-modified-dot") == null, "the dot goes away after the reset")

                // Slide palettes.
                clickNode(dialog, "ciacola-doc-theme-tab-palettes")
                automator.waitForNode(tag = "ciacola-doc-theme-palettes-section", timeout = 5.seconds)
                settle()
                saveCrop(dialog, "ciacola-doc-theme-palettes-section", "palettes-empty-state.png")
                assertTrue(onUi { store.document.palettes.isEmpty() }, "the foundation deck has no slide palettes")
                val addButton = boundsOf(dialog, "ciacola-doc-palette-empty-add")
                expect(addButton != null, "the empty state has an Add Palette button")
                if (addButton != null) {
                    clickNode(dialog, "ciacola-doc-palette-empty-add")
                    automator.waitUntil(description = "Add Palette adds a palette", timeout = 5.seconds) { store.document.palettes.size == 1 }
                    automator.waitForNode(tag = "ciacola-doc-palette-selector", timeout = 5.seconds)
                }

                // The keyboard stays in the dialog after the button goes away, so one Esc closes it.
                inputFor(dialog).tap(KeyEvent.VK_ESCAPE)
                automator.waitUntil(description = "Esc closes the Deck Theme dialog", timeout = 5.seconds) { !dialog.isShowing }

                // Review mode: the slide edge shows.
                onUi { studioWorkspace.switchMode(StudioMode.Review) }
                settle()
                waitForWindowVisualIdle()
                val stage = checkNotNull(onUi { studioWorkspace.timelineWindow?.stageViewportBoundsInWindow }) { "the stage has bounds" }
                val surface = checkNotNull(onEdt { surfaceOf(window) }) { "the window has a surface" }
                val crop = cropOf(surface, stage, padding = 0)
                save(crop, "review-stage-edge.png")
                val lines = edgeLines(crop)
                println("POLISH_REVIEW_EDGE_LINES $lines")
                expect(lines >= 2, "Review draws a line along the slide edge (found $lines)")
            }
            assertTrue(failures.isEmpty(), failures.joinToString("\n"))
        } finally {
            decks.toFile().deleteRecursively()
        }
    }

    /**
     * The rows and columns of [image] that look like a 1px edge: at least 60% of their pixels are darker
     * than the pixels just inside and just outside them. Slide content never draws such a long, thin line
     * on the foundation deck's second slide.
     */
    private fun edgeLines(image: BufferedImage): Int {
        fun luma(x: Int, y: Int): Int {
            val rgb = image.getRGB(x, y)
            return ((rgb shr 16 and 0xFF) * 299 + (rgb shr 8 and 0xFF) * 587 + (rgb and 0xFF) * 114) / 1000
        }
        var lines = 0
        for (y in 1 until image.height - 1) {
            val dark = (0 until image.width).count { x -> luma(x, y) + 6 < luma(x, y - 1) || luma(x, y) + 6 < luma(x, y + 1) }
            if (dark >= image.width * 0.6) lines++
        }
        for (x in 1 until image.width - 1) {
            val dark = (0 until image.height).count { y -> luma(x, y) + 6 < luma(x - 1, y) || luma(x, y) + 6 < luma(x + 1, y) }
            if (dark >= image.height * 0.6) lines++
        }
        // The very edge of the crop has only one neighbour: check it against the row or column inside it.
        fun rowDark(y: Int, inner: Int) = (0 until image.width).count { x -> luma(x, y) + 6 < luma(x, inner) } >= image.width * 0.6
        fun colDark(x: Int, inner: Int) = (0 until image.height).count { y -> luma(x, y) + 6 < luma(inner, y) } >= image.height * 0.6
        if (rowDark(0, 1)) lines++
        if (rowDark(image.height - 1, image.height - 2)) lines++
        if (colDark(0, 1)) lines++
        if (colDark(image.width - 1, image.width - 2)) lines++
        return lines
    }

    private suspend fun QaStudio.awaitThemeDialog(): ComposeDialog {
        var dialog: ComposeDialog? = null
        automator.waitUntil(description = "the Deck Theme dialog is shown", timeout = 10.seconds) {
            dialog = Window.getWindows().filterIsInstance<ComposeDialog>().firstOrNull { it.title == DECK_THEME_DIALOG_TITLE && it.isShowing }
            dialog != null
        }
        settle()
        return checkNotNull(dialog)
    }

    private suspend fun QaStudio.clickNode(dialog: ComposeDialog, tag: String) {
        val node = automator.waitForNode(tag = tag, timeout = 5.seconds)
        val center = checkNotNull(node.centerOnScreen) { "$tag has no bounds" }
        val input = inputFor(dialog)
        input.mouseMove(center.x, center.y)
        input.mousePress()
        input.mouseRelease()
        settle()
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun boundsOf(dialog: ComposeDialog, tag: String): Rect? = onEdt {
        fun find(node: SemanticsNode): SemanticsNode? =
            if (node.config.getOrNull(SemanticsProperties.TestTag) == tag) node else node.children.firstNotNullOfOrNull(::find)
        dialog.semanticsOwners.firstNotNullOfOrNull { find(it.unmergedRootSemanticsNode) }?.boundsInWindow
    }

    private suspend fun QaStudio.saveCrop(dialog: ComposeDialog, tag: String, name: String) {
        settle()
        val bounds = checkNotNull(boundsOf(dialog, tag)) { "$tag has bounds" }
        val image = checkNotNull(onEdt { surfaceOf(dialog) }) { "the dialog has a surface" }
        save(cropOf(image, bounds, padding = 8), name)
    }

    private fun cropOf(image: BufferedImage, bounds: Rect, padding: Int): BufferedImage {
        val x0 = (bounds.left.roundToInt() - padding).coerceIn(0, image.width - 1)
        val y0 = (bounds.top.roundToInt() - padding).coerceIn(0, image.height - 1)
        val x1 = (bounds.right.roundToInt() + padding).coerceIn(x0 + 1, image.width)
        val y1 = (bounds.bottom.roundToInt() + padding).coerceIn(y0 + 1, image.height)
        return image.getSubimage(x0, y0, x1 - x0, y1 - y0)
    }

    private fun QaStudio.save(image: BufferedImage, name: String) {
        val file = File(captureDir ?: evidenceDir, name).also { it.parentFile.mkdirs() }
        ImageIO.write(image, "png", file)
        println("POLISH_EVIDENCE ${file.absolutePath}")
    }

    private fun surfaceOf(window: Window): BufferedImage? {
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
