package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield

/** The display stays awake while a show runs, and only then. No test here starts a real process. */
@OptIn(ExperimentalTestApi::class)
class ShowDisplayAwakeTest {

    private class FakeLauncher(private val onStart: () -> Unit = {}) : DisplayAwakeLauncher {
        val started = AtomicInteger()
        val stopped = AtomicInteger()
        val running: Int get() = started.get() - stopped.get()

        override fun start(): AutoCloseable {
            onStart()
            started.incrementAndGet()
            return AutoCloseable { stopped.incrementAndGet() }
        }
    }

    /** Equal only to itself, so Compose cannot skip a call that gets a new one. */
    private class ForwardingLauncher(private val target: DisplayAwakeLauncher) : DisplayAwakeLauncher {
        override fun start(): AutoCloseable? = target.start()
    }

    private fun workspace(): StudioWorkspaceController {
        val store = createLoadedTestDeckStore()
        return StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store),
            elementController = DocumentElementInspectorController(store),
            themeController = DocumentThemeInspectorController(store),
            lintController = DocumentDeckLintController(store),
        )
    }

    @Test
    fun onlyAShowKeepsTheDisplayAwake() = runComposeUiTest {
        val workspace = workspace()
        val launcher = FakeLauncher()
        setContent { KeepDisplayAwakeDuringShow(workspace, launcher, Dispatchers.Unconfined) }
        waitForIdle()
        runOnIdle { workspace.isPresenterVisibleProvider = { true } }
        waitForIdle()
        runOnIdle { workspace.switchMode(StudioMode.Review) }
        waitForIdle()
        assertEquals(0, launcher.started.get(), "Edit and Review, also with Presenter View open")

        runOnIdle { workspace.switchMode(StudioMode.Present) }
        waitForIdle()
        assertEquals(1, launcher.running, "a show runs")

        runOnIdle { workspace.switchMode(StudioMode.Edit) }
        waitForIdle()
        assertEquals(1, launcher.started.get())
        assertEquals(0, launcher.running, "the show ended")

        runOnIdle { workspace.switchMode(StudioMode.Present) }
        waitForIdle()
        assertEquals(1, launcher.running, "a second show")
        runOnIdle { workspace.switchMode(StudioMode.Edit) }
        waitForIdle()

        runOnIdle { workspace.isFullscreenPresenting = true }
        waitForIdle()
        assertEquals(1, launcher.running, "full screen from Edit")
        runOnIdle { workspace.isFullscreenPresenting = false }
        waitForIdle()
        assertEquals(0, launcher.running, "full screen ended")
    }

    @Test
    fun aShowKeepsOneRequestUntilStudioCloses() = runComposeUiTest {
        val workspace = workspace().apply { switchMode(StudioMode.Present) }
        val launcher = FakeLauncher()
        var frame by mutableIntStateOf(0)
        var open by mutableStateOf(true)
        var compositions = 0
        setContent {
            val current = frame
            SideEffect { if (current >= 0) compositions++ }
            if (open) KeepDisplayAwakeDuringShow(workspace, ForwardingLauncher(launcher), Dispatchers.Unconfined)
        }
        waitForIdle()
        assertEquals(1, launcher.running, "Studio starts in Present mode")

        repeat(5) {
            runOnIdle { frame++ }
            waitForIdle()
        }
        assertTrue(compositions > 5, "it recomposed: $compositions")
        assertEquals(1, launcher.started.get(), "one request for the whole show")

        runOnIdle { open = false }
        waitForIdle()
        assertEquals(0, launcher.running, "Studio closed during the show")
    }

    @Test
    fun theRequestStartsOffTheUiThread() = runComposeUiTest {
        val workspace = workspace()
        val uiThread = AtomicReference<Thread>()
        val startThread = AtomicReference<Thread>()
        val launcher = FakeLauncher { startThread.set(Thread.currentThread()) }
        setContent {
            LaunchedEffect(Unit) { uiThread.set(Thread.currentThread()) }
            KeepDisplayAwakeDuringShow(workspace, launcher)
        }
        runOnIdle { workspace.switchMode(StudioMode.Present) }
        waitUntil(timeoutMillis = 5_000) { launcher.running == 1 }
        assertNotNull(uiThread.get())
        assertNotEquals(uiThread.get(), startThread.get())

        runOnIdle { workspace.switchMode(StudioMode.Edit) }
        waitUntil(timeoutMillis = 5_000) { launcher.running == 0 }
    }

    @Test
    fun aLauncherThatFailsDoesNotDisturbTheShow() = runComposeUiTest {
        val workspace = workspace()
        val attempts = AtomicInteger()
        val failing = DisplayAwakeLauncher {
            attempts.incrementAndGet()
            throw IOException("no such tool")
        }
        setContent { KeepDisplayAwakeDuringShow(workspace, failing, Dispatchers.Unconfined) }
        repeat(2) { show ->
            runOnIdle { workspace.switchMode(StudioMode.Present) }
            waitForIdle()
            assertEquals(StudioMode.Present, workspace.mode)
            assertEquals(show + 1, attempts.get(), "one attempt for each show")
            runOnIdle { workspace.switchMode(StudioMode.Edit) }
            waitForIdle()
        }
    }

    @Test
    fun aShowThatEndsWhileTheRequestStartsLeavesNone() = runBlocking {
        val starting = CountDownLatch(1)
        val mayFinish = CountDownLatch(1)
        val launcher = FakeLauncher {
            starting.countDown()
            mayFinish.await(5, TimeUnit.SECONDS)
        }
        val show = launch(Dispatchers.Default) { keepDisplayAwake(launcher) }
        assertTrue(starting.await(5, TimeUnit.SECONDS), "the launcher was called")
        show.cancel()
        mayFinish.countDown()
        withTimeout(5_000) { show.join() }
        assertEquals(1, launcher.started.get())
        assertEquals(0, launcher.running)
    }

    @Test
    fun fastSwitchingLeavesNone() = runBlocking {
        val launcher = FakeLauncher()
        withTimeout(20_000) {
            repeat(200) { round ->
                val show = launch(Dispatchers.Default) { keepDisplayAwake(launcher) }
                repeat(round % 4) { yield() }
                show.cancelAndJoin()
                assertEquals(0, launcher.running, "round $round")
            }
        }
    }

    @Test
    fun everySystemGetsItsOwnLauncher() {
        fun launcher(osName: String, setting: String? = null) =
            displayAwakeLauncher(osName, setting?.let { mapOf("CIACOLA_KEEP_DISPLAY_AWAKE" to it) }.orEmpty())

        assertSame(CaffeinateLauncher, launcher("Mac OS X"))
        assertSame(CaffeinateLauncher, launcher("Mac OS X", setting = "true"))
        assertSame(WindowsDisplayAwakeLauncher, launcher("Windows 11"))
        assertIs<LinuxDisplayAwakeLauncher>(launcher("Linux"))
        assertNull(launcher("SunOS").start())
        listOf("Mac OS X", "Windows 11", "Linux").forEach { osName ->
            assertNull(launcher(osName, setting = "false").start(), osName)
        }
    }

    @Test
    fun theMacCommandEndsWithTheApp() {
        assertEquals(listOf("/usr/bin/caffeinate", "-d", "-i", "-w", "42"), caffeinateCommand(pid = 42))
    }
}
