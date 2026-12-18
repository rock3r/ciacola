package dev.sebastiano.ciacola.qa

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Window
import java.nio.file.Files
import java.time.Duration
import javax.swing.JDialog
import jdk.jfr.Recording
import jdk.jfr.consumer.RecordingFile
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.JewelFlags
import org.junit.Rule

/**
 * The first Insights popup does not start the runtime API in the frame that opens it.
 *
 * Jewel shows each popup in a native window. The first time, its renderer asks the JetBrains
 * Runtime API whether the runtime supports rounded corners, and that first call starts the API:
 * about 170 classes, about 25 ms of the frame. Studio now starts the API on a background thread
 * once it has settled (`prewarmNativePopups`).
 *
 * The test opens the popup from the App Bar chevron, as a user does, in a real Story window with
 * native popups. It records every class that loads while the popup opens, and fails when a runtime
 * API class loads on the UI thread. If an earlier test in the same JVM already started the API,
 * nothing loads and the check passes; run the test on its own to check the warm-up.
 */
class InsightsPopupFirstOpenSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun theFirstInsightsPopupDoesNotStartTheRuntimeApiOnTheUiThread() {
        val previous = JewelFlags.useCustomPopupRenderer
        JewelFlags.useCustomPopupRenderer = true
        try {
            runSpectreTest(timeout = 180.seconds) { openTheFirstPopup() }
        } finally {
            JewelFlags.useCustomPopupRenderer = previous
        }
    }

    private suspend fun openTheFirstPopup() {
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            windowSize = DpSize(1440.dp, 920.dp),
            deckId = "not-just-plain-text-2024",
            worker = "insights-popup-first-open",
            nativePopups = true,
        )
        with(studio) {
            settle()
            waitForWindowVisualIdle()
            // A person opens the popup some seconds after Studio starts. The warm-up starts two
            // seconds after the first composition.
            delay(STARTUP_IDLE_MS)

            val recording = Recording().apply {
                enable("jdk.ClassLoad").withThreshold(Duration.ZERO)
                start()
            }
            val chevron = checkNotNull(automator.findOneByTestTag("ciacola-app-bar-insights-menu"))
            automator.click(chevron)
            automator.waitUntil(description = "the Insights popup opens", timeout = 5.seconds) {
                popupShowing()
            }
            delay(500)
            recording.stop()

            val file = Files.createTempFile("insights-popup-first-open", ".jfr")
            val onUiThread = try {
                recording.dump(file)
                RecordingFile.readAllEvents(file)
                    .filter { it.eventType.name == "jdk.ClassLoad" && it.thread?.javaName?.startsWith("AWT-EventQueue") == true }
                    .mapNotNull { it.getClass("loadedClass")?.name }
            } finally {
                recording.close()
                Files.deleteIfExists(file)
            }
            val runtimeApi = onUiThread.filter { it.startsWith("com.jetbrains.") }
            println("INSIGHTS_POPUP_FIRST_OPEN classes loaded on the UI thread: ${onUiThread.size}, runtime API: ${runtimeApi.size}")

            automator.click(checkNotNull(automator.findOneByTestTag("ciacola-app-bar-mode-edit")))
            automator.waitUntil(description = "the Insights popup closes", timeout = 5.seconds) { !popupShowing() }

            assertTrue(
                runtimeApi.isEmpty(),
                "the first Insights popup started the runtime API on the UI thread: ${runtimeApi.take(10)}",
            )
        }
    }

    private fun QaStudio.popupShowing(): Boolean =
        Window.getWindows().any { it is JDialog && it.isShowing && it.owner === window }

    private companion object {
        const val STARTUP_IDLE_MS = 5_000L
    }
}
