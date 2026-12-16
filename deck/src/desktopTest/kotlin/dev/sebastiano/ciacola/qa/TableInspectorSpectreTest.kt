package dev.sebastiano.ciacola.qa

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorUi
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.CiacolaJewelWindow
import dev.sebastiano.spectre.testing.runSpectreTest
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import kotlin.concurrent.thread
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.Rule

/**
 * The Design tab's `Table` section in a real window, in both themes (#166), for the table on the
 * charts sample deck. The section shows the table's size, and its `Banded rows` checkbox turns
 * banding off with a click.
 *
 * Set `CIACOLA_SPECTRE_CAPTURE_DIR` to save a crop of the section from the window's own surface.
 */
class TableInspectorSpectreTest {

    @get:Rule
    val automatorRule = qaAutomatorRule()

    @Test
    fun tableSectionInDarkTheme(): Unit = OsMouseEventFilter.isolate {
        runSpectreTest(timeout = 120.seconds) { exercise(isDark = true, name = "dark") }
    }

    @Test
    fun tableSectionInLightTheme(): Unit = OsMouseEventFilter.isolate {
        runSpectreTest(timeout = 120.seconds) { exercise(isDark = false, name = "light") }
    }

    private suspend fun exercise(isDark: Boolean, name: String) {
        val fixture = listOf(File("docs/decks/charts.deck.json"), File("../docs/decks/charts.deck.json")).first { it.isFile }
        val document = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(fixture.readText())).document
        val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        val windowRef = AtomicReference<ComposeWindow?>()
        val exitRef = AtomicReference<(() -> Unit)?>()
        thread(name = "table-inspector", isDaemon = true) {
            application(exitProcessOnExit = false) {
                exitRef.set(::exitApplication)
                CiacolaJewelTheme(isDark = isDark) {
                    CiacolaJewelWindow(
                        onCloseRequest = ::exitApplication,
                        state = rememberWindowState(position = WindowPosition(420.dp, 30.dp), size = DpSize(400.dp, 1000.dp)),
                        title = "Table inspector",
                    ) {
                        windowRef.set(window)
                        Box(Modifier.fillMaxSize().background(JewelTheme.globalColors.panelBackground)) {
                            val controller = remember {
                                DocumentElementInspectorController(store).apply {
                                    // The table enters on build step 1.
                                    selectLocation("table", 1)
                                    selectNode("times")
                                }
                            }
                            DocumentElementInspectorUi(controller = controller, onCopyText = { true }, modifier = Modifier.width(380.dp).fillMaxHeight())
                        }
                    }
                }
            }
        }
        val automator = automatorRule.automator
        try {
            automator.waitUntil(description = "window shown", timeout = 10.seconds) { windowRef.get()?.isShowing == true }
            val window = checkNotNull(windowRef.get())
            runCatching { automator.waitForNode(tag = "ciacola-doc-table-section", timeout = 10.seconds) }.onFailure {
                defaultSpectreCaptureDir()?.let { dir -> ImageIO.write(screenshot(window), "png", File(dir, "table-inspector-$name-failure.png")) }
                throw it
            }
            settle()
            assertTrue(automator.findByText("4 rows × 4 columns", exact = true).isNotEmpty(), "the section shows the table's size")
            saveSection(window, "table-inspector-$name.png")

            fun banded() = store.document.slides.first { it.id == "table" }.nodes.first { it.id == "times" }.table!!.banded
            assertTrue(banded(), "the sample table starts banded")
            automator.click(checkNotNull(automator.findOneByTestTag("ciacola-table-banded")))
            automator.waitUntil(description = "banding turned off", timeout = 5.seconds) { !banded() }
            assertEquals(false, banded())
        } finally {
            exitRef.get()?.invoke()
        }
    }

    private suspend fun settle() {
        delay(500)
        automatorRule.automator.waitForIdle()
    }

    /** Saves the `Table` section, cropped from the window's own surface (never the screen). */
    private suspend fun saveSection(window: ComposeWindow, fileName: String) {
        val dir = defaultSpectreCaptureDir() ?: return
        val section = checkNotNull(automatorRule.automator.findOneByTestTag("ciacola-doc-table-section")?.boundsOnScreen)
        val surface = screenshot(window)
        val (origin, layerWidth) = runOnEdt { checkNotNull(findSkiaLayer(window)).let { it.locationOnScreen to it.width } }
        val scale = surface.width.toDouble() / layerWidth
        val x = ((section.x - origin.x - 8) * scale).roundToInt().coerceAtLeast(0)
        val y = ((section.y - origin.y - 8) * scale).roundToInt().coerceAtLeast(0)
        val w = ((section.width + 16) * scale).roundToInt().coerceAtMost(surface.width - x)
        val h = ((section.height + 16) * scale).roundToInt().coerceAtMost(surface.height - y)
        val file = File(dir, fileName)
        ImageIO.write(surface.getSubimage(x, y, w, h), "png", file)
        println("TABLE_INSPECTOR_EVIDENCE ${file.absolutePath}")
    }
}
