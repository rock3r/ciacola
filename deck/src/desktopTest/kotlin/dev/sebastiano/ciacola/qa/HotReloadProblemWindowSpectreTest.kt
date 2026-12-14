package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.window.application
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.studio.ActiveDeckSession
import dev.sebastiano.ciacola.studio.HotReloadProblemWindow
import dev.sebastiano.ciacola.studio.HotReloadSupervisor
import dev.sebastiano.ciacola.studio.HotReloadUiTestTags
import dev.sebastiano.ciacola.studio.StudioDeckSessionHolder
import dev.sebastiano.ciacola.studio.StudioSafeExit
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.core.AutomatorTree
import dev.sebastiano.spectre.core.ComposeAutomator
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Frame
import java.awt.Window
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import kotlin.concurrent.thread
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.intui.standalone.theme.darkThemeDefinition
import org.jetbrains.jewel.intui.standalone.theme.lightThemeDefinition
import org.junit.Rule

/**
 * The separate "Hot reload problem" window in a real window, with the same wiring as the app
 * (`Main.kt`): Retry asks the supervisor to retry, and Restart App saves the deck before it restarts.
 *
 * It covers the banner's actions (Retry, Dismiss, Restart App), each shown once, and the path where
 * the deck cannot be saved, because its folder is read-only: the window then says so and offers, in
 * one row, to save a recovery copy first or to restart without saving. In both themes the window
 * background must be the theme's panel colour.
 *
 * It does not run a real hot-reload build. The composition error comes from the supervisor's own
 * entry point, [HotReloadSupervisor.onCompositionError], which the composition watchdog calls in the
 * app. Restart counts the restart request instead of ending the test process.
 *
 * Set `CIACOLA_SPECTRE_CAPTURE_DIR` to save screenshots of the window.
 */
@OptIn(ExperimentalPathApi::class)
class HotReloadProblemWindowSpectreTest {

    @get:Rule
    val automatorRule = qaAutomatorRule()

    @Test
    fun theProblemWindowActionsWorkInDarkTheme(): Unit = runSpectreTest(timeout = 120.seconds) { actions(isDark = true) }

    @Test
    fun theProblemWindowActionsWorkInLightTheme(): Unit = runSpectreTest(timeout = 120.seconds) { actions(isDark = false) }

    @Test
    fun aFailedSaveCanRestartWithoutSavingInDarkTheme(): Unit = runSpectreTest(timeout = 120.seconds) {
        failedSave(isDark = true, saveCopy = false)
    }

    @Test
    fun aFailedSaveCanRestartAfterARecoveryCopyInLightTheme(): Unit = runSpectreTest(timeout = 120.seconds) {
        failedSave(isDark = false, saveCopy = true)
    }

    private suspend fun actions(isDark: Boolean) = withProblemWindow(isDark) { host ->
        val theme = if (isDark) "dark" else "light"
        val automator = host.automator

        host.raise("first")
        automator.waitForNode(tag = HotReloadUiTestTags.STACK_TRACE, timeout = 5.seconds)
        host.capture("hot-reload-$theme-problem.png")
        host.assertThemeBackground()
        // Retry and Restart App show once each, as the banner's links: no second row of buttons.
        for (label in listOf("Retry", "Restart App")) {
            assertEquals(1, visibleWithText(automator, label).size, "\"$label\" shows once")
        }

        // The Retry link in the banner.
        automator.click(onlyWithText(automator, "Retry"))
        host.awaitClosed()
        assertEquals(1, host.retries.get(), "the banner's Retry link retries")

        // Dismiss closes the window and keeps the error reported.
        host.raise("second")
        val dismiss = automator.findByContentDescription("Dismiss").firstOrNull()
        automator.click(checkNotNull(dismiss) { "the banner has a Dismiss action" })
        host.awaitClosed()
        assertNull(host.supervisor.problem)
        assertEquals(1, host.retries.get(), "Dismiss does not retry")

        // The banner's Restart App link saves the pending edit, then restarts.
        host.raise("third")
        host.session.store.edit { it.copy(title = "talk v2") }
        automator.click(onlyWithText(automator, "Restart App"))
        automator.waitUntil(description = "the restart runs", timeout = 10.seconds) { host.restarts.get() == 1 }
        assertTrue(Files.readString(host.deckFile).contains("talk v2"), "Restart App saved the edit before it restarted")
        assertNull(host.safeExit.saveFailure)
    }

    private suspend fun failedSave(isDark: Boolean, saveCopy: Boolean) = withProblemWindow(isDark) { host ->
        val theme = if (isDark) "dark" else "light"
        val automator = host.automator
        host.raise("save")
        host.session.store.edit { it.copy(title = "talk v2") }
        assertTrue(host.deckDir.toFile().setWritable(false), "the test needs a folder it cannot write to")

        automator.click(onlyWithText(automator, "Restart App"))
        automator.waitUntil(description = "the save fails", timeout = 10.seconds) { host.safeExit.saveFailure != null }
        automator.waitForNode(tag = HotReloadUiTestTags.SAVE_FAILURE, timeout = 5.seconds)
        assertTrue(automator.findByText("The deck could not be saved, so Studio did not restart.", true).isNotEmpty())
        assertEquals(0, host.restarts.get(), "a deck that was not saved does not restart")
        delay(300)
        host.capture("hot-reload-$theme-save-failed.png")
        host.assertThemeBackground()
        // The 720 x 360 window holds the expanded stack trace too: every action must still show whole,
        // and each one only once.
        val window = checkNotNull(host.problemWindow()).bounds
        for (label in listOf("Save a recovery copy and restart", "Restart without saving", "Retry", "Restart App")) {
            val control = checkNotNull(onlyWithText(automator, label).boundsOnScreen)
            assertTrue(!control.isEmpty && window.contains(control), "\"$label\" shows whole in the window: $control in $window")
        }
        // The two recovery choices share one row.
        val choices = listOf("Save a recovery copy and restart", "Restart without saving").map { onlyWithText(automator, it).boundsOnScreen!! }
        assertTrue(abs(choices[0].centerY - choices[1].centerY) <= 2, "the recovery choices are in one row: $choices")

        if (saveCopy) {
            automator.click(onlyWithText(automator, "Save a recovery copy and restart"))
            automator.waitUntil(description = "the restart runs", timeout = 10.seconds) { host.restarts.get() == 1 }
            val copies = Files.walk(host.recoveryDir).use { paths -> paths.filter { Files.isRegularFile(it) }.toList() }
            assertTrue(copies.any { Files.readString(it).contains("talk v2") }, "the recovery copy holds the unsaved edit")
        } else {
            automator.click(onlyWithText(automator, "Restart without saving"))
            automator.waitUntil(description = "the restart runs", timeout = 10.seconds) { host.restarts.get() == 1 }
            assertTrue(host.session.store.isDirty, "nothing was written")
        }
        assertNull(host.safeExit.saveFailure)
    }

    private fun visibleWithText(automator: ComposeAutomator, text: String): List<AutomatorNode> =
        automator.findByText(text, true).filter { it.boundsOnScreen?.isEmpty == false }

    private fun onlyWithText(automator: ComposeAutomator, text: String): AutomatorNode =
        visibleWithText(automator, text).also { check(it.size == 1) { "expected one \"$text\" control, found ${it.size}" } }.single()

    private class Host(
        val automator: ComposeAutomator,
        val supervisor: HotReloadSupervisor,
        val safeExit: StudioSafeExit,
        val session: ActiveDeckSession,
        val deckDir: Path,
        val deckFile: Path,
        val recoveryDir: Path,
    ) {
        val retries = AtomicInteger()
        val restarts = AtomicInteger()

        /** The panel colour of the window's theme, as the Studio window paints its panels. */
        val panelBackground = AtomicInteger()

        /** The showing problem window, among the windows this test created. */
        suspend fun problemWindow(): Window? = runOnEdt { automator.tree() }.problemWindow()

        /**
         * Samples the window content in its bottom-left padding, where only the window background
         * shows, and compares it with the theme's panel colour.
         */
        suspend fun assertThemeBackground() {
            val image = frame()
            val scale = image.width.toDouble() / checkNotNull(problemWindow() as? ComposeWindow).contentPane.width
            // 20 points in and 3 points up: clear of the content above the 8-point padding.
            val sampled = image.getRGB((20 * scale).toInt(), image.height - 1 - (3 * scale).toInt()) and 0xFFFFFF
            val expected = panelBackground.get() and 0xFFFFFF
            println("HOT_RELOAD_BACKGROUND sampled=%06X panel=%06X".format(sampled, expected))
            val close = listOf(16, 8, 0).all { shift -> abs((sampled shr shift and 0xFF) - (expected shr shift and 0xFF)) <= 6 }
            assertTrue(close, "the window background %06X is the theme's panel colour %06X".format(sampled, expected))
        }

        suspend fun raise(label: String) {
            supervisor.onCompositionError(IllegalStateException("Forced composition error ($label)"))
            automator.waitUntil(description = "the problem window opens", timeout = 10.seconds) { this.problemWindow() != null }
            automator.waitForNode(tag = HotReloadUiTestTags.PROBLEM_WINDOW, timeout = 5.seconds)
            delay(300)
            automator.waitForIdle()
        }

        suspend fun awaitClosed() {
            automator.waitUntil(description = "the problem window closes", timeout = 10.seconds) { this.problemWindow() == null }
        }

        /**
         * The window's own rendered frame, without the native title bar. It does not depend on what
         * else is on the screen.
         */
        suspend fun frame(): BufferedImage {
            val window = checkNotNull(problemWindow() as? ComposeWindow)
            return checkNotNull(runOnEdt { captureSkiaWindowFrameOnEdt(window) }) { "the problem window has no frame yet" }
        }

        suspend fun capture(name: String) {
            val dir = defaultSpectreCaptureDir() ?: return
            val image = frame()
            val file = File(dir, name)
            ImageIO.write(image, "png", file)
            println("HOT_RELOAD_EVIDENCE ${file.absolutePath}")
        }
    }

    private suspend fun withProblemWindow(isDark: Boolean, block: suspend (Host) -> Unit) {
        val root = Files.createTempDirectory("ciacola-hot-reload-window-")
        val deckDir = Files.createDirectories(root.resolve("deck"))
        val deckFile = deckDir.resolve("talk.deck.json")
        Files.writeString(deckFile, CanonicalJson.print(loadFoundationTestDocument().copy(title = "talk v1")))
        val store = DeckDocumentStore()
        val sync = DeckFileSync(
            targetFile = deckFile,
            recoveryRootDir = root.resolve("recovery"),
            store = store,
            pollIntervalMs = 60_000L,
            specimenRegistry = AllDocumentDecks.foundation.specimens,
        )
        runBlocking { assertEquals(DeckLoadState.Loaded, sync.open()) }
        val session = ActiveDeckSession(
            entry = DeckEntry(id = "talk", title = "talk", externalFilePath = deckFile.toString()),
            source = DeckSource.File(deckFile, assetsDir = null),
            store = store,
            fileSync = sync,
            loadToken = 0,
        )
        val supervisor = HotReloadSupervisor()
        val safeExit = StudioSafeExit(StudioDeckSessionHolder(session, closeSync = {}))
        val host = Host(automatorRule.automator, supervisor, safeExit, session, deckDir, deckFile, root.resolve("recovery"))
        // The theme definition CiacolaJewelTheme uses, and so the panel colour of the Studio window.
        val theme = if (isDark) JewelTheme.darkThemeDefinition() else JewelTheme.lightThemeDefinition()
        host.panelBackground.set(theme.globalColors.panelBackground.toArgb())
        val exitRef = AtomicReference<(() -> Unit)?>()
        // The test raises problems from its own thread. A state change applied while the first
        // composition runs, before that composition has read the state, is not seen by the
        // recomposer: the window would then never open. So the test starts only after the first
        // composition has been applied.
        val composed = CompletableDeferred<Unit>()
        thread(name = "hot-reload-problem-window", isDaemon = true) {
            application(exitProcessOnExit = false) {
                exitRef.set(::exitApplication)
                val scope = rememberCoroutineScope()
                // The app always has its Studio window open. Here nothing else is open while no problem
                // shows, so this keeps the application running until the test ends it.
                LaunchedEffect(Unit) {
                    composed.complete(Unit)
                    awaitCancellation()
                }
                HotReloadProblemWindow(
                    supervisor = supervisor,
                    safeExit = safeExit,
                    isDark = isDark,
                    onRetry = {
                        host.retries.incrementAndGet()
                        supervisor.onRetry()
                    },
                    onRestart = { safeExit.saveThenExit(scope, restart = true) { host.restarts.incrementAndGet() } },
                )
            }
        }
        try {
            withTimeout(10.seconds) { composed.await() }
            block(host)
        } finally {
            supervisor.dismissProblem()
            safeExit.cancelHeldExit()
            exitRef.get()?.invoke()
            deckDir.toFile().setWritable(true)
            runCatching { sync.close() }
            root.deleteRecursively()
        }
    }

    private companion object {
        /**
         * The showing problem window among the automator's tracked windows. They are only the windows
         * this test created, so a problem window left over from an earlier test never counts.
         */
        fun AutomatorTree.problemWindow(): Window? = windows()
            .filter { !it.isPopup }
            .map { it.window }
            .firstOrNull { it is Frame && it.isShowing && it.title == "Hot reload problem" }
    }
}
