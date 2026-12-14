@file:OptIn(ComposeToolingApi::class)

package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.tooling.ComposeToolingApi
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.io.File
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Real-window check of the Layers tree (#167, #235) on a slide of a sample deck with 44 layers in 9
 * groups, in the dark and the light Studio theme: a stage selection opens its group and scrolls its
 * row into view, the arrows move the ring, typing finds a layer, Enter selects it, `Shift+F10`
 * and a right-click open the row's menu, `Shift+Click` selects a range, a `⌘`/`Ctrl+Click` toggles a
 * row, and `Shift+F6` renames a layer in place. Each step saves a crop of the Layers section, printed
 * as `LAYERS_EVIDENCE`, and a few save the whole Studio window.
 */
class LayersTreeSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun layersTreeKeyboardSearchAndMenuInTheDarkTheme(): Unit = runSpectreTest(timeout = 180.seconds) {
        walkTheTree(DeckThemePreset.StageDark)
    }

    @Test
    fun layersTreeKeyboardSearchAndMenuInTheLightTheme(): Unit = runSpectreTest(timeout = 180.seconds) {
        walkTheTree(DeckThemePreset.KeynoteLight)
    }

    private suspend fun walkTheTree(preset: DeckThemePreset) {
        val theme = if (preset == DeckThemePreset.KeynoteLight) "light" else "dark"
        with(
            qa.launchStudio(
                preset = preset,
                windowSize = DpSize(1440.dp, 920.dp),
                deckId = DECK,
                worker = "layers-tree-$theme",
            ),
        ) {
            restOnBeat(sceneIndex = SLIDE_INDEX, frameIndex = 0)
            onUi {
                studioWorkspace.activeTab = StudioInspectorTab.Design
                elementController.selectNode(SELECTED)
            }
            settle()
            waitForWindowVisualIdle()
            automator.waitForNode(tag = "ciacola-doc-node-item-$SELECTED", timeout = 5.seconds)
            saveLayersCrop("layers-$theme-1-stage-selection-revealed.png")

            // Focus the tree (one Tab stop): the ring starts on the selected row.
            val list = checkNotNull(unmergedNode("ciacola-doc-layers-list")) { "the Layers list" }
            onEdt { list.config[SemanticsActions.RequestFocus].action?.invoke(); Unit }
            settle()
            automator.waitUntil(description = "the Layers tree holds the keyboard", timeout = 5.seconds) {
                elementController.layersTreeHasFocus
            }
            assertTrue(listState().startsWith("Blockquote"), "the ring starts on the selected row: ${listState()}")
            automator.pressKey(KeyEvent.VK_DOWN)
            automator.pressKey(KeyEvent.VK_DOWN)
            settle()
            delay(250)
            saveLayersCrop("layers-$theme-2-focused-row-after-arrows.png")

            automator.typeText("bull")
            settle()
            delay(250)
            assertTrue(listState().startsWith("Bullet list"), "typing finds the layer: ${listState()}")
            saveLayersCrop("layers-$theme-3-speed-search.png", extraHeight = 40)
            automator.pressKey(KeyEvent.VK_ENTER)
            settle()
            assertEquals("bullet-list", elementController.selectedNodeId, "Enter selects the match")

            automator.pressKey(KeyEvent.VK_F10, InputEvent.SHIFT_DOWN_MASK)
            settle()
            automator.waitUntil(description = "Shift+F10 opens the row's menu", timeout = 5.seconds) {
                automator.findOneByText("Duplicate") != null
            }
            delay(250)
            saveLayersCrop("layers-$theme-4-menu-from-keyboard.png", extraHeight = MENU_HEIGHT)
            automator.pressKey(KeyEvent.VK_ESCAPE)
            settle()
            automator.waitUntil(description = "Esc closes the menu", timeout = 5.seconds) {
                automator.findOneByText("Duplicate") == null
            }
            automator.waitUntil(description = "the closed menu gives the keyboard back to the tree", timeout = 5.seconds) {
                elementController.layersTreeHasFocus
            }

            // A row in view: the list composes only those.
            val row = automator.waitForNode(tag = "ciacola-doc-node-item-image-label", timeout = 5.seconds)
            awtClick(row.centerOnScreen, buttonMask = InputEvent.BUTTON3_DOWN_MASK)
            settle()
            automator.waitUntil(description = "a right-click opens the row's menu", timeout = 5.seconds) {
                automator.findOneByText("Duplicate") != null
            }
            assertEquals("image-label", elementController.selectedNodeId, "a right-click selects the row's layer")
            delay(250)
            saveLayersCrop("layers-$theme-5-menu-from-right-click.png", extraHeight = MENU_HEIGHT)
            saveScreenshot("layers-$theme-5-window-menu.png")
            assertTrue(automator.findOneByText("Rename") != null, "the row's menu offers Rename")
            automator.pressKey(KeyEvent.VK_ESCAPE)
            settle()

            // Shift-click selects every row from the last clicked one; ⌘-click (Ctrl elsewhere) toggles one.
            awtClick(automator.waitForNode(tag = "ciacola-doc-node-item-blockquote-label", timeout = 5.seconds).centerOnScreen)
            settle()
            awtClick(
                automator.waitForNode(tag = "ciacola-doc-node-item-image-label", timeout = 5.seconds).centerOnScreen,
                modifierKeys = listOf(KeyEvent.VK_SHIFT),
            )
            settle()
            assertEquals(setOf("blockquote-label", "image", "image-label"), elementController.selectedNodeIds, "Shift-click selects the range")
            delay(250)
            saveScreenshot("layers-$theme-6-window-shift-click-range.png")
            val toggleKey = if (System.getProperty("os.name").orEmpty().lowercase().contains("mac")) KeyEvent.VK_META else KeyEvent.VK_CONTROL
            awtClick(
                automator.waitForNode(tag = "ciacola-doc-node-item-image", timeout = 5.seconds).centerOnScreen,
                modifierKeys = listOf(toggleKey),
            )
            settle()
            assertEquals(setOf("blockquote-label", "image-label"), elementController.selectedNodeIds, "a primary-key click toggles one row")

            // Shift+F6 renames the highlighted layer in place; Enter saves it.
            awtClick(automator.waitForNode(tag = "ciacola-doc-node-item-image-label", timeout = 5.seconds).centerOnScreen)
            settle()
            automator.pressKey(KeyEvent.VK_F6, InputEvent.SHIFT_DOWN_MASK)
            settle()
            automator.waitForNode(tag = "ciacola-doc-layer-rename-field", timeout = 5.seconds)
            automator.typeText("Caption")
            settle()
            delay(250)
            saveLayersCrop("layers-$theme-7-rename-field.png")
            saveScreenshot("layers-$theme-7-window-rename-field.png")
            automator.pressKey(KeyEvent.VK_ENTER)
            settle()
            automator.waitUntil(description = "Enter saves the name", timeout = 5.seconds) {
                automator.findOneByTestTag("ciacola-doc-layer-rename-field") == null
            }
            fun find(nodes: List<NodeSpec>): NodeSpec? = nodes.firstNotNullOfOrNull { if (it.id == "image-label") it else find(it.children) }
            assertEquals("Caption", find(store.document.slides[SLIDE_INDEX].nodes)?.name, "the typed name is saved")
            automator.waitUntil(description = "Enter gives the keyboard back to the tree", timeout = 5.seconds) {
                elementController.layersTreeHasFocus
            }
            delay(250)
            saveLayersCrop("layers-$theme-8-renamed.png")
        }
    }

    /** The Layers list's state description: the highlighted row and its place, as a screen reader hears it. */
    private fun QaStudio.listState(): String =
        onEdt { unmergedNode("ciacola-doc-layers-list")?.config?.getOrNull(SemanticsProperties.StateDescription) }.orEmpty()

    @OptIn(ExperimentalComposeUiApi::class)
    private fun QaStudio.unmergedNode(tag: String): SemanticsNode? = onEdt {
        fun find(node: SemanticsNode): SemanticsNode? =
            if (node.config.getOrNull(SemanticsProperties.TestTag) == tag) node else node.children.firstNotNullOfOrNull(::find)
        window.semanticsOwners.firstNotNullOfOrNull { find(it.unmergedRootSemanticsNode) }
    }

    /** Saves the Layers section, [extraHeight] points taller to take in a menu or the search field below it. */
    private suspend fun QaStudio.saveLayersCrop(name: String, extraHeight: Int = 0) {
        val section = checkNotNull(automator.findOneByTestTag("ciacola-doc-inspector-node-picker")?.boundsOnScreen) { "the Layers section" }
        val area = Rectangle(section.x, section.y, section.width, section.height + extraHeight)
        val image = screenshot()
        val origin = window.contentPane.locationOnScreen
        val scale = image.width.toDouble() / window.contentPane.width
        fun px(v: Int) = (v * scale).roundToInt()
        val pad = 8
        val left = px(area.x - origin.x - pad).coerceIn(0, image.width - 1)
        val top = px(area.y - origin.y - pad).coerceIn(0, image.height - 1)
        val right = px(area.x + area.width - origin.x + pad).coerceIn(left + 1, image.width)
        val bottom = px(area.y + area.height - origin.y + pad).coerceIn(top + 1, image.height)
        val file = File(evidenceDir, name).also { it.parentFile.mkdirs() }
        ImageIO.write(image.getSubimage(left, top, right - left, bottom - top), "png", file)
        println("LAYERS_EVIDENCE ${file.absolutePath}")
    }

    private fun <T> onEdt(block: () -> T): T {
        if (SwingUtilities.isEventDispatchThread()) return block()
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    private companion object {
        const val DECK = "not-just-plain-text-2024"

        /** Slide `s096`: 44 layers, 9 of them groups, more than the list shows at once. */
        const val SLIDE_INDEX = 95
        const val SELECTED = "blockquote-label"
        const val MENU_HEIGHT = 340
    }
}
