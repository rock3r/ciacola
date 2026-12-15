@file:OptIn(dev.sebastiano.spectre.core.InternalSpectreApi::class)

package dev.sebastiano.ciacola.qa

import dev.sebastiano.spectre.core.ComposeAutomator
import dev.sebastiano.spectre.core.RobotDriver
import dev.sebastiano.spectre.core.WindowTracker
import java.awt.EventQueue
import java.awt.Frame
import java.awt.Window
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The windows that one test creates.
 *
 * One test JVM runs many Spectre tests. A window from an earlier test can stay displayable after
 * that test ends. Spectre's default window tracker lists every displayable window that it has not
 * yet seen showing, so a new automator would read those leftover windows too. When a leftover
 * window's Compose panel is already gone, every later semantics read fails.
 *
 * The scope records the windows that exist when the test starts. [createdWindows] returns only the
 * windows that appeared after that point, and [disposeCreatedWindows] disposes them at teardown.
 */
internal class QaTestWindowScope private constructor(baseline: Array<Window>) {

    private val baseline: MutableSet<Window> =
        Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<Window, Boolean>())).apply {
            baseline.forEach(::add)
        }

    /** Every window that this test created, plus Swing's shared owner frame for owner-less dialogs. */
    fun createdWindows(): Array<Window> =
        Window.getWindows().filter { it.isSwingSharedOwnerFrame() || it !in baseline }.toTypedArray()

    /**
     * Disposes every window this test created, then waits until none of them is displayable, so the
     * next test starts without them.
     */
    fun disposeCreatedWindows(timeout: Duration = WINDOW_DISPOSE_TIMEOUT) {
        val created = Window.getWindows().filter { !it.isSwingSharedOwnerFrame() && it !in baseline }
        disposeWindowsAndAwait(created, timeout, what = "the test's windows")
    }

    companion object {
        /** Starts a scope from the windows that exist now. */
        fun begin(): QaTestWindowScope = QaTestWindowScope(Window.getWindows())
    }
}

/**
 * Builds an in-process automator that sees only the windows of [scope].
 *
 * Spectre 0.10 builds its window tracker only from `Window.getWindows()`. The constructors that take
 * another window source, and the semantics reader, are internal to Spectre, so this calls them by
 * reflection. If a later Spectre version changes them, this fails with a clear message instead of
 * reading the wrong windows.
 */
internal fun qaComposeAutomator(
    scope: QaTestWindowScope,
    robotDriver: RobotDriver = RobotDriver.synthetic(),
): ComposeAutomator {
    val source: () -> Array<Window> = scope::createdWindows
    val tracker = runCatching {
        WindowTracker::class.java
            .getConstructor(Function0::class.java, Boolean::class.javaPrimitiveType)
            .newInstance(source, true)
    }.getOrElse { cause ->
        throw IllegalStateException("Spectre's WindowTracker(windows, requiresEdt) constructor is not available", cause)
    }
    return runCatching {
        val readerClass = Class.forName("dev.sebastiano.spectre.core.SemanticsReader")
        val reader = readerClass.getConstructor().newInstance()
        val markerClass = Class.forName("kotlin.jvm.internal.DefaultConstructorMarker")
        ComposeAutomator::class.java
            .getConstructor(WindowTracker::class.java, readerClass, RobotDriver::class.java, markerClass)
            .newInstance(tracker, reader, robotDriver, null)
    }.getOrElse { cause ->
        throw IllegalStateException("Spectre's ComposeAutomator(tracker, reader, driver) constructor is not available", cause)
    }
}

/**
 * Disposes each of [windows] on the EDT, then polls until none of them is displayable. It fails
 * when a window is still displayable after [timeout], or when the EDT does not answer in time.
 */
internal fun disposeWindowsAndAwait(windows: Collection<Window>, timeout: Duration, what: String) {
    if (windows.isEmpty()) return
    val deadline = TimeSource.Monotonic.markNow() + timeout
    while (true) {
        val remaining = runOnEdtWithin(EDT_STEP_TIMEOUT) {
            windows.filter { it.isDisplayable }.onEach { runCatching { it.dispose() } }.filter { it.isDisplayable }
        }
        if (remaining != null && remaining.isEmpty()) return
        if (deadline.hasPassedNow()) {
            val detail = remaining?.joinToString { it.describe() } ?: "the EDT did not answer"
            error("Teardown: $what were still displayable after $timeout: $detail")
        }
        Thread.sleep(DISPOSE_POLL_MS)
    }
}

/**
 * Runs [block] on the EDT and returns its result, or null when the EDT does not run it within
 * [timeout]. Teardown uses it so a busy or blocked EDT cannot hang the test JVM.
 */
internal fun <T> runOnEdtWithin(timeout: Duration, block: () -> T): T? {
    if (EventQueue.isDispatchThread()) return block()
    val result = AtomicReference<Result<T>?>(null)
    val done = CountDownLatch(1)
    EventQueue.invokeLater {
        result.set(runCatching(block))
        done.countDown()
    }
    if (!done.await(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)) return null
    return checkNotNull(result.get()).getOrThrow()
}

private fun Window.isSwingSharedOwnerFrame(): Boolean = javaClass.name == "javax.swing.SwingUtilities\$SharedOwnerFrame"

private fun Window.describe(): String {
    val title = (this as? Frame)?.title ?: (this as? java.awt.Dialog)?.title
    return "${javaClass.simpleName}(\"${title.orEmpty()}\", showing=$isShowing)"
}

internal val WINDOW_DISPOSE_TIMEOUT: Duration = 10.seconds
private val EDT_STEP_TIMEOUT: Duration = 5.seconds
private const val DISPOSE_POLL_MS = 50L

/**
 * The part of the main screen that windows can use, in AWT points: the screen without the menu bar
 * and the Dock. Tests that place several windows use it so the windows fit on a small display too.
 * macOS moves or shrinks a window that does not fit, and it can then cover another test window.
 */
internal fun usableScreenBounds(): java.awt.Rectangle =
    java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
