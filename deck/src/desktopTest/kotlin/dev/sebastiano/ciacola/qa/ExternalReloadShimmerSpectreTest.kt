package dev.sebastiano.ciacola.qa

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.inspector.sync.SyncUiTestTags
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.skiko.hostOs
import org.junit.Rule

/**
 * Real-window check of the routine external reload (for example, a coding agent saving the deck
 * file): no banner appears, a short border sweep runs just inside the window edge in both themes
 * and then disappears, and the undo shortcut puts Studio's previous version back.
 */
@OptIn(ExperimentalPathApi::class)
class ExternalReloadShimmerSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun externalReloadSweepsTheBorderWithoutABannerAndUndoRestoresStudioVersion(): Unit = runSpectreTest(timeout = 180.seconds) {
        val decks = createWritableDecksTempCopy("ciacola-reload-shimmer-decks-")
        try {
            val studio = qa.launchStudio(
                preset = DeckThemePreset.StageDark,
                windowSize = DpSize(1280.dp, 800.dp),
                deckId = "foundation",
                decksDir = decks,
                mountSyncGate = true,
                worker = "reload-shimmer",
            )
            val deckFile = decks.resolve("foundation.deck.json")
            with(studio) {
                restOnBeat(sceneIndex = 0, frameIndex = 0)
                waitForWindowVisualIdle()
                val original = store.document

                for ((preset, label) in listOf(DeckThemePreset.StageDark to "dark", DeckThemePreset.KeynoteLight to "light")) {
                    setThemePreset(preset)
                    waitForWindowVisualIdle()
                    val before = screenshot()
                    val agentText = "Edited by an agent ($label)"
                    var peak = 0
                    var after: BufferedImage? = null
                    record(name = "reload-shimmer-$label", fps = 30) {
                        delay(300)
                        writeAtomically(deckFile, withFirstText(store.document, agentText))
                        automator.waitUntil(description = "deck reloaded from disk", timeout = 5.seconds) {
                            firstText(store.document) == agentText
                        }
                        // Sample the window edge while the sweep runs.
                        repeat(8) {
                            peak = max(peak, borderDifference(before, screenshot(settleDelayMs = 0L)))
                            delay(40)
                        }
                        delay(900)
                        after = screenshot()
                    }
                    assertTrue(peak > 8, "the border sweeps after a reload in the $label theme (peak edge change $peak)")
                    assertTrue(
                        borderDifference(before, after!!) <= 3,
                        "the sweep is gone after a second in the $label theme",
                    )
                    assertNull(automator.findOneByTestTag(SyncUiTestTags.STICKY_BANNER), "a routine reload shows no banner")
                    assertNull(automator.findOneByTestTag(SyncUiTestTags.STATUS_NOTICE_BANNER))
                }
                saveScreenshot("reload-shimmer-after-light.png")

                // The reload is the latest undo step: the primary-modifier + Z shortcut restores Studio's version.
                val beforeUndo = firstText(store.document)
                onUi { runCatching { review.stageFocusRequester.requestFocus() } }
                settle()
                withHeldKey(if (hostOs.isMacOS) KeyEvent.VK_META else KeyEvent.VK_CONTROL) {
                    input.keyPress(KeyEvent.VK_Z)
                    delay(16)
                    input.keyRelease(KeyEvent.VK_Z)
                }
                automator.waitUntil(description = "undo restores the version before the reload", timeout = 5.seconds) {
                    firstText(store.document) != beforeUndo
                }
                assertEquals("Edited by an agent (dark)", firstText(store.document))
                assertTrue(firstText(original) != firstText(store.document))
            }
        } finally {
            decks.deleteRecursively()
        }
    }

    private fun writeAtomically(target: Path, doc: DeckDocument) {
        val tmp = target.resolveSibling(".agent-${System.nanoTime()}.tmp")
        Files.writeString(tmp, CanonicalJson.print(doc))
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private fun firstTextNodeIndex(doc: DeckDocument): Int =
        doc.slides.first().nodes.indexOfFirst { it.text?.value is RichTextValue.Plain }

    private fun firstText(doc: DeckDocument): String? =
        (doc.slides.first().nodes.getOrNull(firstTextNodeIndex(doc))?.text?.value as? RichTextValue.Plain)?.text

    private fun withFirstText(doc: DeckDocument, text: String): DeckDocument {
        val slide = doc.slides.first()
        val index = firstTextNodeIndex(doc)
        check(index >= 0) { "The first slide has no plain text node" }
        val nodes = slide.nodes.toMutableList()
        val node = nodes[index]
        nodes[index] = node.copy(text = node.text!!.copy(value = RichTextValue.Plain(text)))
        return doc.copy(slides = listOf(slide.copy(nodes = nodes)) + doc.slides.drop(1))
    }

    /** Largest per-channel change in the 4-pixel strip along the left, right and bottom window edges. */
    private fun borderDifference(a: BufferedImage, b: BufferedImage): Int {
        val w = minOf(a.width, b.width)
        val h = minOf(a.height, b.height)
        val strip = 4
        var worst = 0
        fun compare(x: Int, y: Int) {
            val p = a.getRGB(x, y)
            val q = b.getRGB(x, y)
            for (shift in intArrayOf(0, 8, 16)) {
                worst = max(worst, abs(((p shr shift) and 0xFF) - ((q shr shift) and 0xFF)))
            }
        }
        for (y in h / 4 until h - strip) {
            for (x in 0 until strip) {
                compare(x, y)
                compare(w - 1 - x, y)
            }
        }
        for (y in h - strip until h) for (x in 0 until w) compare(x, y)
        return worst
    }
}
