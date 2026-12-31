package dev.sebastiano.ciacola.presenter

import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.window.WindowPlacement
import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import java.awt.Component
import java.awt.Dimension
import java.awt.EventQueue
import java.awt.GraphicsDevice
import java.awt.GraphicsEnvironment
import java.awt.HeadlessException
import java.awt.Rectangle
import java.awt.Window as AwtWindow
import java.awt.event.ComponentEvent
import javax.swing.Timer

/** Connected physical/logical display metadata from AWT [GraphicsEnvironment]. */
data class DisplayScreenInfo(
    val id: String,
    val label: String,
    val bounds: Rectangle,
    val isPrimary: Boolean,
    val device: GraphicsDevice? = null,
    /** `true` for the laptop's own screen, `false` for an external one, `null` when unknown. */
    val isBuiltIn: Boolean? = null,
)

/** A one-line, log-safe description of this screen: label, id, bounds, and whether it is built in. */
fun DisplayScreenInfo.logDescription(): String =
    "$label [id $id, bounds ${bounds.logDescription()}, primary $isPrimary, built-in ${isBuiltIn ?: "unknown"}]"

internal fun Rectangle.logDescription(): String = "${x},${y} ${width}x${height}"

/** Abstracts connected display discovery and window routing for testability. */
interface DisplayRoutingAdapter {
    fun screens(): List<DisplayScreenInfo>
    fun presentStoryOn(screen: DisplayScreenInfo): Boolean
    fun swapAudienceAndPresenter(): Boolean

    /** Moves the presenter view to [screen], waiting briefly for it to open. */
    fun placePresenterOn(screen: DisplayScreenInfo): Boolean = false

    /**
     * The id of the screen [swapAudienceAndPresenter] would move the slides to now, or `null` when
     * a swap is not possible.
     */
    fun swapSlidesDestinationId(): String? = null

    /**
     * The id of the screen the presenter view is on now, or `null` when it is not open, is still
     * moving, or is on no known screen.
     */
    fun presenterScreenId(): String? = null

    /** Leaves full screen on the Story window. */
    fun exitStoryFullscreen(): Boolean = false
}

internal interface DisplayWindowTarget {
    val key: Any
    val title: String
    val isShowing: Boolean
    val isDisplayable: Boolean
    var placement: WindowPlacement
    val bounds: Rectangle
    val minimumSize: Dimension?
    val screenDevice: GraphicsDevice?
    fun setBounds(x: Int, y: Int, width: Int, height: Int)
}

internal fun interface ScheduledHandle {
    fun cancel()
}

internal interface DisplayTransitionScheduler {
    fun runOnEdt(block: () -> Unit)
    fun scheduleOnce(delayMs: Int, block: () -> Unit): ScheduledHandle
}

internal data class DisplayTransitionTimings(
    val exitPollIntervalMs: Int = 40,
    val exitTimeoutMs: Long = 2_000L,
    val postExitSettleMs: Int = 120,
    val relocateSettleMs: Int = 150,
    val presenterShowPollMs: Int = 50,
    val presenterShowAttempts: Int = 40,
    /** On macOS, the earliest a size restore after leaving full screen may run (the exit animates). */
    val restoreMinDelayMs: Int = 600,
    /** How many polls in a row the window must stand still before the restore acts or checks. */
    val restoreStablePolls: Int = 5,
    /** macOS ignores a request to leave full screen this long after a request to enter it (the entry animates). */
    val enterAnimationMs: Long = 1_000L,
    /** When a show ended during that time, how long after its end the window is looked at once more. */
    val exitRetryAfterMs: Long = 1_500L,
)

private class ComposeDisplayWindowTarget(
    private val window: ComposeWindow,
) : DisplayWindowTarget {
    override val key: Any get() = window
    override val title: String get() = window.title
    override val isShowing: Boolean get() = window.isShowing
    override val isDisplayable: Boolean get() = window.isDisplayable
    override var placement: WindowPlacement
        get() = window.placement
        set(value) {
            changePlacement(window, isMacOsPlatform(), window::placement) { window.placement = value }
        }
    override val bounds: Rectangle get() = window.bounds
    override val minimumSize: Dimension? get() = window.minimumSize
    override val screenDevice: GraphicsDevice? get() = window.graphicsConfiguration?.device

    override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
        window.setBounds(x, y, width, height)
    }
}

/**
 * Runs [change], and tells the listeners of [window] when it changed the placement.
 *
 * Compose reads the placement again only when the window changes its size. A window that is already as large as the
 * screen keeps its size when it goes full screen, and Compose would then still show it as a normal window. macOS
 * needs no help: it animates the change, and the window has other sizes on the way.
 */
internal fun changePlacement(
    window: Component,
    isMacOs: Boolean,
    placement: () -> WindowPlacement,
    change: () -> Unit,
) {
    val before = placement()
    change()
    if (!isMacOs && placement() != before) {
        window.dispatchEvent(ComponentEvent(window, ComponentEvent.COMPONENT_RESIZED))
    }
}

private object SwingEdtTransitionScheduler : DisplayTransitionScheduler {
    override fun runOnEdt(block: () -> Unit) {
        if (EventQueue.isDispatchThread()) {
            block()
        } else {
            EventQueue.invokeLater(block)
        }
    }

    override fun scheduleOnce(delayMs: Int, block: () -> Unit): ScheduledHandle {
        val timer = Timer(delayMs.coerceAtLeast(0)) { block() }.apply {
            isRepeats = false
            start()
        }
        return ScheduledHandle { timer.stop() }
    }
}

private fun isMacOsPlatform(): Boolean =
    System.getProperty("os.name").orEmpty().contains("mac", ignoreCase = true)

/**
 * The connected screens as AWT reports them now. Present plans its screens from this list, so other code
 * that must predict where Present goes reads it too.
 */
fun awtDisplayScreens(): List<DisplayScreenInfo> = try {
    val env = GraphicsEnvironment.getLocalGraphicsEnvironment()
    val primary = runCatching { env.defaultScreenDevice }.getOrNull()
    env.screenDevices.mapIndexed { index, device ->
        val bounds = device.defaultConfiguration.bounds
        val isPrimary = device === primary
        val suffix = if (isPrimary) " · Primary" else ""
        DisplayScreenInfo(
            id = device.iDstring ?: "display-$index",
            label = "Display ${index + 1} (${bounds.width}×${bounds.height}$suffix)",
            bounds = bounds,
            isPrimary = isPrimary,
            device = device,
        )
    }
} catch (_: HeadlessException) {
    emptyList()
}

/**
 * Default AWT/Swing display router backed by [GraphicsEnvironment] and open [ComposeWindow]s.
 *
 * On macOS, exiting `WindowPlacement.Fullscreen` triggers an asynchronous Cocoa Space transition
 * (~700-1000 ms). Relocating and re-entering fullscreen must wait until the window leaves the old
 * fullscreen bounds and settles, rather than running on an immediate nested `EventQueue.invokeLater`.
 */
class AwtDisplayRouter internal constructor(
    private val targetLister: () -> List<DisplayWindowTarget>,
    private val screensProvider: () -> List<DisplayScreenInfo>,
    private val scheduler: DisplayTransitionScheduler,
    private val clockMillis: () -> Long,
    private val isMacOs: Boolean,
    private val timings: DisplayTransitionTimings = DisplayTransitionTimings(),
) : DisplayRoutingAdapter {

    constructor(
        windowLister: () -> List<ComposeWindow> = {
            runCatching {
                AwtWindow.getWindows().filterIsInstance<ComposeWindow>().filter { it.isShowing }
            }.getOrDefault(emptyList())
        },
    ) : this(
        targetLister = { windowLister().map(::ComposeDisplayWindowTarget) },
        screensProvider = ::awtDisplayScreens,
        scheduler = SwingEdtTransitionScheduler,
        clockMillis = System::currentTimeMillis,
        isMacOs = isMacOsPlatform(),
    )

    private class PendingTransition(
        val targetBounds: Rectangle,
        val targetFullscreen: Boolean,
        var scheduledHandle: ScheduledHandle? = null,
        var cancelled: Boolean = false,
    ) {
        fun cancel() {
            cancelled = true
            scheduledHandle?.cancel()
            scheduledHandle = null
        }
    }

    private data class ActiveExitState(
        val sourceBounds: Rectangle,
        var startedAtMs: Long,
        var postExitSettleDeadlineMs: Long? = null,
        /** The window was still going full screen, so macOS may have ignored the exit. */
        var mayBeIgnored: Boolean = false,
    )

    /**
     * Where the Story window was before presenting took it full screen. [bounds] are its bounds in
     * [placement], which is floating or maximized, and [screens] the screens connected then.
     */
    private class StoryPlace(
        val placement: WindowPlacement,
        val bounds: Rectangle,
        val screens: Set<Rectangle>,
        /** The bounds a maximized window goes back to when it is un-maximized, when known. */
        var floatingBounds: Rectangle? = null,
    ) {
        /** What a maximized window measured shortly before it moves. Still the same then: the animation is over. */
        var unmaximizedBounds: Rectangle? = null
    }

    /**
     * What [restoreAfterExit] works towards: a floating window at [bounds], or, with [maximizeOn], a
     * window that is maximized on that screen and un-maximizes to [bounds].
     */
    private class StoryRestore(
        val bounds: Rectangle?,
        val maximizeOn: Rectangle?,
        var startedAtMs: Long,
        var moved: Boolean = false,
    ) {
        /** The show ended while the window was still going full screen, so macOS may have ignored the exit. */
        var exitMayBeIgnored: Boolean = false
    }

    // Accessed only on the EDT via scheduler.runOnEdt / Swing Timer callbacks.
    private val pendingTransitions = mutableMapOf<Any, PendingTransition>()
    private val activeExits = mutableMapOf<Any, ActiveExitState>()

    // The last exit that ending a show asked for. macOS still reports the window as full screen while
    // it runs, so a show that starts again must wait for it.
    private var lastShowExit: Pair<Any, ActiveExitState>? = null

    // The Story window's place from before presenting took it full screen, restored by
    // exitStoryFullscreen. Leaving full screen alone can leave the window at the screen's size.
    private val storyPlaceBeforeFullscreen = mutableMapOf<Any, StoryPlace>()
    private var boundsRestore: ScheduledHandle? = null

    // The Story window when a show starts while it is in a full screen of the author's own. Its place
    // shows only once it leaves that full screen, to go to the screen of the show.
    private var storyWithUnknownPlace: Any? = null
    private var lastFullscreenRequestMs: Long? = null
    private var lastFullscreenExitMs: Long? = null
    private val entryChecks = mutableMapOf<Any, ScheduledHandle>()

    override fun screens(): List<DisplayScreenInfo> = screensProvider()

    override fun presentStoryOn(screen: DisplayScreenInfo): Boolean {
        val storyWin = findStoryWindow() ?: return false
        val targetBounds = Rectangle(screen.bounds)
        scheduler.runOnEdt {
            val resolvedStory = findStoryWindow() ?: storyWin
            CiacolaLoggers.Present.info(
                "Slides window going full screen on {} (window bounds {}, placement {})",
                screen.logDescription(),
                resolvedStory.bounds.logDescription(),
                resolvedStory.placement,
            )
            rememberStoryPlace(resolvedStory)
            // The end of the show before this one can still be putting the window back. The saved place stays.
            boundsRestore?.cancel()
            boundsRestore = null
            moveAndFullscreen(resolvedStory, targetBounds)
        }
        return true
    }

    override fun swapAudienceAndPresenter(): Boolean {
        if (screens().size < 2) return false
        if (findStoryWindow() == null || findPresenterWindow() == null) return false

        scheduler.runOnEdt {
            val allScreens = screens()
            if (allScreens.size < 2) return@runOnEdt
            val storyWin = findStoryWindow() ?: return@runOnEdt
            val presenterWin = findPresenterWindow() ?: return@runOnEdt

            val storyPending = pendingTransitions[storyWin.key]
            val (currentStoryScreen, currentPresenterScreen) = swapScreens(storyWin, presenterWin, allScreens)

            val storyWasFullscreen = storyPending?.targetFullscreen
                ?: (storyWin.placement == WindowPlacement.Fullscreen)

            moveWindowToBounds(presenterWin, Rectangle(currentStoryScreen.bounds), fullscreen = false)
            if (storyWasFullscreen) {
                moveAndFullscreen(storyWin, Rectangle(currentPresenterScreen.bounds))
            } else {
                moveWindowToBounds(storyWin, Rectangle(currentPresenterScreen.bounds), fullscreen = false)
            }
        }
        return true
    }

    override fun placePresenterOn(screen: DisplayScreenInfo): Boolean {
        val targetBounds = Rectangle(screen.bounds)
        scheduler.runOnEdt { placePresenterWhenShown(targetBounds, attempt = 0) }
        return true
    }

    // The presenter view may have been made visible just now; its window appears a few frames later.
    private fun placePresenterWhenShown(targetBounds: Rectangle, attempt: Int) {
        val presenterWin = findPresenterWindow()
        if (presenterWin != null) {
            CiacolaLoggers.Present.info(
                "Presenter view placed on the screen at {} (window bounds {})",
                targetBounds.logDescription(),
                presenterWin.bounds.logDescription(),
            )
            moveWindowToBounds(presenterWin, targetBounds, fullscreen = false)
            return
        }
        if (attempt >= timings.presenterShowAttempts) {
            CiacolaLoggers.Present.warn(
                "Presenter view did not open in time to be placed on the screen at {}",
                targetBounds.logDescription(),
            )
            return
        }
        scheduler.scheduleOnce(timings.presenterShowPollMs) { placePresenterWhenShown(targetBounds, attempt + 1) }
    }

    override fun swapSlidesDestinationId(): String? {
        val allScreens = screens()
        if (allScreens.size < 2) return null
        val storyWin = findStoryWindow() ?: return null
        val presenterWin = findPresenterWindow() ?: return null
        return swapScreens(storyWin, presenterWin, allScreens).second.id
    }

    override fun presenterScreenId(): String? {
        val presenterWin = findPresenterWindow() ?: return null
        if (!isWindowAlive(presenterWin) || pendingTransitions.containsKey(presenterWin.key)) return null
        return screenForWindow(presenterWin, screens())?.id
    }

    /**
     * The `(story, presenter)` screens a swap starts from, counting pending moves. The presenter
     * screen is always a different screen than the story one: the slides move there.
     */
    private fun swapScreens(
        storyWin: DisplayWindowTarget,
        presenterWin: DisplayWindowTarget,
        allScreens: List<DisplayScreenInfo>,
    ): Pair<DisplayScreenInfo, DisplayScreenInfo> {
        val storyPending = pendingTransitions[storyWin.key]
        val presenterPending = pendingTransitions[presenterWin.key]
        val storyScreen = storyPending?.let { screenForBounds(it.targetBounds, allScreens) }
            ?: screenForWindow(storyWin, allScreens)
            ?: allScreens.first()
        val presenterScreen = (presenterPending?.let { screenForBounds(it.targetBounds, allScreens) }
            ?: screenForWindow(presenterWin, allScreens))
            ?.takeIf { it.id != storyScreen.id }
            ?: allScreens.first { it.id != storyScreen.id }
        return storyScreen to presenterScreen
    }

    override fun exitStoryFullscreen(): Boolean {
        if (findStoryWindow() == null) return false
        scheduler.runOnEdt {
            val storyWin = findStoryWindow() ?: return@runOnEdt
            CiacolaLoggers.Present.info(
                "Slides window leaving full screen (window bounds {}, placement {}, restoring {})",
                storyWin.bounds.logDescription(),
                storyWin.placement,
                storyPlaceBeforeFullscreen[storyWin.key]?.let { "${it.placement} ${it.bounds.logDescription()}" } ?: "nothing",
            )
            pendingTransitions.remove(storyWin.key)?.cancel()
            activeExits.remove(storyWin.key)
            entryChecks.remove(storyWin.key)?.cancel()
            storyWithUnknownPlace = null
            leaveFullscreen(storyWin)
            // Kept until a restore completes, so presenting again mid-restore cannot replace it with
            // the transitional, screen-sized bounds.
            val place = storyPlaceBeforeFullscreen[storyWin.key] ?: return@runOnEdt
            val restore = planRestore(storyWin, place)
            restore.exitMayBeIgnored = canExitBeIgnored()
            restoreAfterExit(storyWin, restore)
        }
        return true
    }

    /** Whether a window can still be going full screen. macOS ignores a request to leave until that ends. */
    private fun canExitBeIgnored(): Boolean {
        val requestedAt = lastFullscreenRequestMs ?: return false
        return isMacOs && clockMillis() - requestedAt < timings.enterAnimationMs
    }

    /** Asks a full screen Story window to leave full screen, and remembers when. */
    private fun leaveFullscreen(window: DisplayWindowTarget) {
        if (window.placement != WindowPlacement.Fullscreen) return
        val source = screenForWindow(window, screensProvider())?.bounds ?: window.bounds
        lastShowExit = window.key to ActiveExitState(
            sourceBounds = Rectangle(source),
            startedAtMs = clockMillis(),
            mayBeIgnored = canExitBeIgnored(),
        )
        lastFullscreenExitMs = clockMillis()
        window.placement = WindowPlacement.Floating
    }

    /** Where [window] goes back to: the screen it was on before presenting may be gone (unplugged) or smaller now. */
    private fun planRestore(window: DisplayWindowTarget, place: StoryPlace): StoryRestore {
        val screens = screensProvider()
        val fallback = screenForWindow(window, screens)
            ?: screens.firstOrNull { it.isPrimary }
            ?: screens.firstOrNull()
        val home = if (place.placement == WindowPlacement.Maximized) {
            (screenForBounds(place.bounds, screens) ?: fallback)?.bounds
        } else {
            null
        }
        if (home != null) {
            val floating = place.floatingBounds?.let { known ->
                // Maximizing uses the screen that the window is on, so the window must be on this one.
                boundsOnConnectedScreens(known, listOf(home), home).takeIf { isCenteredOn(it, home) }
                    ?: centredOn(home, known.width, known.height)
            }
            return StoryRestore(bounds = floating, maximizeOn = home, startedAtMs = clockMillis())
        }
        // With the same screens as before, the window goes back exactly, whatever its size.
        val target = if (connectedBounds() == place.screens) {
            place.bounds
        } else {
            boundsOnConnectedScreens(place.bounds, screens.map { it.bounds }, fallback?.bounds)
        }
        if (target != place.bounds) {
            CiacolaLoggers.Present.info(
                "Bounds from before presenting ({}) do not fit the connected screens; restoring to {}",
                place.bounds.logDescription(),
                target.logDescription(),
            )
        }
        return StoryRestore(bounds = target, maximizeOn = null, startedAtMs = clockMillis())
    }

    /**
     * Saves the window's place before it goes full screen. A place saved earlier is kept while the
     * window can still be on its way in or out of full screen, because it then reports transitional
     * bounds. Otherwise the author left full screen another way (the Easel menu or the window's own
     * button), and may have moved or maximized the window since, so the old place is replaced.
     */
    private fun rememberStoryPlace(window: DisplayWindowTarget) {
        val earlier = storyPlaceBeforeFullscreen[window.key]
        if (earlier != null && isInFullscreenTransition(window)) return
        val placement = window.placement
        storyWithUnknownPlace = window.key.takeIf { earlier == null && placement == WindowPlacement.Fullscreen }
        if (placement == WindowPlacement.Fullscreen || pendingTransitions.containsKey(window.key)) return
        val bounds = window.bounds
        if (bounds.width <= 0 || bounds.height <= 0) return
        storyPlaceBeforeFullscreen[window.key] = StoryPlace(
            placement = placement,
            bounds = Rectangle(bounds),
            screens = connectedBounds(),
            floatingBounds = earlier?.let { if (it.placement == WindowPlacement.Floating) it.bounds else it.floatingBounds },
        )
    }

    private fun connectedBounds(): Set<Rectangle> = screensProvider().mapTo(mutableSetOf()) { Rectangle(it.bounds) }

    /** Saves the place of a window that left the author's own full screen, before the show moves it. */
    private fun rememberPlaceAfterOwnFullscreen(window: DisplayWindowTarget) {
        if (storyWithUnknownPlace != window.key) return
        storyWithUnknownPlace = null
        val bounds = window.bounds
        val screens = connectedBounds()
        if (window.placement != WindowPlacement.Floating || screens.any { isBoundsFillingDisplay(bounds, it) }) return
        if (window.key !in storyPlaceBeforeFullscreen) {
            storyPlaceBeforeFullscreen[window.key] = StoryPlace(WindowPlacement.Floating, Rectangle(bounds), screens)
        }
    }

    /**
     * Presenting un-maximizes a maximized window before it moves or goes full screen. That shows the
     * floating bounds it had, unless the animation still runs or the window still fills its screen.
     */
    private fun rememberUnmaximizedBounds(window: DisplayWindowTarget) {
        val place = storyPlaceBeforeFullscreen[window.key] ?: return
        val measured = place.unmaximizedBounds ?: return
        place.unmaximizedBounds = null
        val bounds = window.bounds
        if (window.placement != WindowPlacement.Floating || bounds != measured) return
        val home = place.screens.firstOrNull { isCenteredOn(place.bounds, it) } ?: return
        if (isCenteredOn(bounds, home) && !isBoundsFillingDisplay(bounds, home)) place.floatingBounds = Rectangle(bounds)
    }

    private fun isInFullscreenTransition(window: DisplayWindowTarget): Boolean {
        if (boundsRestore != null) return true
        val requestedAt = lastFullscreenRequestMs
        if (requestedAt != null && clockMillis() - requestedAt <= timings.exitTimeoutMs) return true
        // Leaving full screen can end with a floating window of the screen's size. A maximized window
        // always has that size, and is what the author sees now.
        return window.placement != WindowPlacement.Maximized &&
            screensProvider().any { isBoundsFillingDisplay(window.bounds, it.bounds) }
    }

    private fun enterFullscreen(window: DisplayWindowTarget) {
        lastFullscreenRequestMs = clockMillis()
        window.placement = WindowPlacement.Fullscreen
        val exitedAt = lastFullscreenExitMs ?: return
        if (isMacOs && clockMillis() - exitedAt < timings.exitTimeoutMs) checkEntry(window, attemptsLeft = 2)
    }

    /**
     * macOS ignores a request to go full screen while it still animates the exit before it, and it can report
     * the window as floating before that animation ends. So this looks again after a while, and asks again.
     */
    private fun checkEntry(window: DisplayWindowTarget, attemptsLeft: Int) {
        entryChecks.remove(window.key)?.cancel()
        entryChecks[window.key] = scheduler.scheduleOnce(timings.enterAnimationMs.toInt()) {
            entryChecks.remove(window.key)
            if (!isWindowAlive(window) || window.placement == WindowPlacement.Fullscreen) return@scheduleOnce
            CiacolaLoggers.Present.info("Slides window did not go full screen; asking again")
            lastFullscreenRequestMs = clockMillis()
            window.placement = WindowPlacement.Fullscreen
            if (attemptsLeft > 1) checkEntry(window, attemptsLeft - 1)
        }
    }

    /**
     * Puts the window back after leaving full screen. macOS animates the exit (and, when it ends the
     * exit maximized, the un-maximize too), and `setBounds` during an animation fights it frame by
     * frame. So this only acts once the window has stood still for
     * [DisplayTransitionTimings.restoreStablePolls] polls: it takes one step ([restoreStep]), then
     * waits for the next still period and looks again. A `setBounds` that macOS ignores changes
     * nothing on screen, and the next still period tries again, until the exit timeout plus
     * [DisplayTransitionTimings.restoreMinDelayMs] has passed.
     */
    private fun restoreAfterExit(
        window: DisplayWindowTarget,
        restore: StoryRestore,
        lastSeen: Pair<WindowPlacement, Rectangle>? = null,
        stillPolls: Int = 0,
    ) {
        boundsRestore?.cancel()
        boundsRestore = scheduler.scheduleOnce(timings.exitPollIntervalMs) {
            boundsRestore = null
            if (!isWindowAlive(window)) {
                storyPlaceBeforeFullscreen.remove(window.key)
                return@scheduleOnce
            }
            // Presenting again: keep the saved place for the next exit.
            if (pendingTransitions.containsKey(window.key)) return@scheduleOnce
            val elapsed = clockMillis() - restore.startedAtMs
            if (elapsed > timings.exitTimeoutMs + timings.restoreMinDelayMs) {
                storyPlaceBeforeFullscreen.remove(window.key)
                return@scheduleOnce
            }
            val seen = window.placement to window.bounds
            val still = if (seen == lastSeen) stillPolls + 1 else 0
            val minDelay = if (isMacOs) timings.restoreMinDelayMs else 0
            if (elapsed < minDelay || still < timings.restoreStablePolls) {
                restoreAfterExit(window, restore, seen, still)
                return@scheduleOnce
            }
            if (restore.exitMayBeIgnored && elapsed >= timings.exitRetryAfterMs) {
                restore.exitMayBeIgnored = false
                if (seen.first == WindowPlacement.Fullscreen) {
                    CiacolaLoggers.Present.info("Slides window is still full screen after the show; leaving again")
                    leaveFullscreen(window)
                    restore.startedAtMs = clockMillis()
                    restoreAfterExit(window, restore)
                    return@scheduleOnce
                }
            }
            // The window can still report its old place while it goes full screen, so that is not the end yet.
            if (restoreStep(window, restore, seen.first, seen.second) && !restore.exitMayBeIgnored) {
                storyPlaceBeforeFullscreen.remove(window.key)
                return@scheduleOnce
            }
            // Wait for the window to stand still again before checking the result.
            restoreAfterExit(window, restore)
        }
    }

    /** Takes the next step towards [restore] for a window that stands still. Returns `true` when it is there. */
    private fun restoreStep(
        window: DisplayWindowTarget,
        restore: StoryRestore,
        placement: WindowPlacement,
        bounds: Rectangle,
    ): Boolean {
        if (placement == WindowPlacement.Fullscreen) return false
        val home = restore.maximizeOn
        val onHome = home != null && isCenteredOn(bounds, home)
        if (placement == WindowPlacement.Maximized) {
            if (onHome) return true
            window.placement = WindowPlacement.Floating
            return false
        }
        val target = restore.bounds ?: home?.takeIf { !onHome }?.let { centredOn(it, bounds.width, bounds.height) }
        // macOS can adjust the bounds a little. Before maximizing, the right screen is enough then.
        if (target != null && bounds != target && !(restore.moved && onHome)) {
            restore.moved = true
            window.setBounds(target.x, target.y, target.width, target.height)
            return false
        }
        if (home == null) return true
        window.placement = WindowPlacement.Maximized
        return false
    }

    private fun findStoryWindow(): DisplayWindowTarget? =
        targetLister().firstOrNull { it.title.endsWith(" - Story") }

    private fun findPresenterWindow(): DisplayWindowTarget? =
        targetLister().firstOrNull { it.title.endsWith(" - Presenter") }

    private fun screenForWindow(window: DisplayWindowTarget, screens: List<DisplayScreenInfo>): DisplayScreenInfo? {
        val device = window.screenDevice
        if (device != null) {
            screens.firstOrNull { it.device === device }?.let { return it }
        }
        return screenForBounds(window.bounds, screens)
    }

    private fun screenForBounds(bounds: Rectangle, screens: List<DisplayScreenInfo>): DisplayScreenInfo? {
        if (bounds.width <= 0 || bounds.height <= 0) return null
        val centerX = bounds.x + bounds.width / 2
        val centerY = bounds.y + bounds.height / 2
        screens.firstOrNull { it.bounds.contains(centerX, centerY) }?.let { return it }
        return screens.maxByOrNull { screen ->
            val intersection = screen.bounds.intersection(bounds)
            if (intersection.isEmpty) 0L else intersection.width.toLong() * intersection.height.toLong()
        }?.takeIf { !it.bounds.intersection(bounds).isEmpty }
    }

    private fun moveAndFullscreen(window: DisplayWindowTarget, targetBounds: Rectangle) {
        moveWindowToBounds(window, targetBounds, fullscreen = true)
    }

    private fun moveWindowToBounds(window: DisplayWindowTarget, targetBounds: Rectangle, fullscreen: Boolean) {
        pendingTransitions.remove(window.key)?.cancel()
        entryChecks.remove(window.key)?.cancel()

        if (!isWindowAlive(window)) {
            activeExits.remove(window.key)
            return
        }

        lastShowExit?.let { (key, exit) ->
            if (key != window.key) return@let
            lastShowExit = null
            val running = window.placement == WindowPlacement.Fullscreen &&
                clockMillis() - exit.startedAtMs < timings.exitTimeoutMs
            if (running) activeExits.putIfAbsent(key, exit)
        }

        val existingExit = activeExits[window.key]
        if (fullscreen &&
            existingExit == null &&
            window.placement == WindowPlacement.Fullscreen &&
            isBoundsFillingDisplay(window.bounds, targetBounds)
        ) {
            return
        }

        if (existingExit == null) {
            val currentPlacement = window.placement
            if (currentPlacement == WindowPlacement.Fullscreen) {
                // Capture source bounds before exiting; macOS keeps placement == Fullscreen while animating.
                val oldDisplayBounds = screenForWindow(window, screensProvider())?.bounds
                    ?: window.bounds.takeIf { it.width > 0 && it.height > 0 }
                if (oldDisplayBounds != null) {
                    activeExits[window.key] = ActiveExitState(
                        sourceBounds = Rectangle(oldDisplayBounds),
                        startedAtMs = clockMillis(),
                        mayBeIgnored = canExitBeIgnored(),
                    )
                }
                window.placement = WindowPlacement.Floating
            } else if (currentPlacement != WindowPlacement.Floating) {
                window.placement = WindowPlacement.Floating
                if (isMacOs && timings.postExitSettleMs > 0) {
                    activeExits[window.key] = ActiveExitState(
                        sourceBounds = Rectangle(),
                        startedAtMs = clockMillis(),
                        postExitSettleDeadlineMs = clockMillis() + timings.postExitSettleMs,
                    )
                    storyPlaceBeforeFullscreen[window.key]?.let { place ->
                        scheduler.scheduleOnce(timings.postExitSettleMs - timings.exitPollIntervalMs) {
                            place.unmaximizedBounds = window.bounds
                        }
                    }
                } else {
                    // Nothing animates here, and the window moves at once.
                    storyPlaceBeforeFullscreen[window.key]?.let { it.unmaximizedBounds = window.bounds }
                }
            }
        }

        val exitState = activeExits[window.key]
        if (exitState != null) {
            val transition = PendingTransition(
                targetBounds = Rectangle(targetBounds),
                targetFullscreen = fullscreen,
            )
            pendingTransitions[window.key] = transition
            continuePendingExit(window, exitState, transition)
            return
        }

        relocateAndMaybeFullscreen(window, targetBounds, fullscreen, existingTransition = null)
    }

    private fun continuePendingExit(
        window: DisplayWindowTarget,
        exitState: ActiveExitState,
        transition: PendingTransition,
    ) {
        if (!isFullscreenOrFillingOldDisplay(window, exitState.sourceBounds)) {
            schedulePostExitSettleAndRelocate(window, exitState, transition)
        } else {
            pollExitThenRelocate(window, exitState, transition)
        }
    }

    private fun schedulePostExitSettleAndRelocate(
        window: DisplayWindowTarget,
        exitState: ActiveExitState,
        transition: PendingTransition,
    ) {
        if (!isMacOs || timings.postExitSettleMs <= 0) {
            activeExits.remove(window.key)
            relocateAndMaybeFullscreen(window, transition.targetBounds, transition.targetFullscreen, transition)
            return
        }

        val now = clockMillis()
        val deadline = exitState.postExitSettleDeadlineMs ?: (now + timings.postExitSettleMs).also {
            exitState.postExitSettleDeadlineMs = it
        }
        val remainingMs = (deadline - now).coerceAtLeast(0L).toInt()
        if (remainingMs == 0) {
            activeExits.remove(window.key)
            relocateAndMaybeFullscreen(window, transition.targetBounds, transition.targetFullscreen, transition)
            return
        }

        transition.scheduledHandle = scheduler.scheduleOnce(remainingMs) {
            if (transition.cancelled) return@scheduleOnce
            if (!isWindowAlive(window)) {
                cleanupDeadWindow(window.key, transition)
                return@scheduleOnce
            }
            activeExits.remove(window.key)
            relocateAndMaybeFullscreen(window, transition.targetBounds, transition.targetFullscreen, transition)
        }
    }

    private fun pollExitThenRelocate(
        window: DisplayWindowTarget,
        exitState: ActiveExitState,
        transition: PendingTransition,
    ) {
        transition.scheduledHandle = scheduler.scheduleOnce(timings.exitPollIntervalMs) {
            if (transition.cancelled) return@scheduleOnce
            if (!isWindowAlive(window)) {
                cleanupDeadWindow(window.key, transition)
                return@scheduleOnce
            }

            if (!isFullscreenOrFillingOldDisplay(window, exitState.sourceBounds)) {
                schedulePostExitSettleAndRelocate(window, exitState, transition)
                return@scheduleOnce
            }

            val elapsedMs = (clockMillis() - exitState.startedAtMs).coerceAtLeast(0L)
            if (exitState.mayBeIgnored && elapsedMs >= timings.exitRetryAfterMs) {
                exitState.mayBeIgnored = false
                if (window.placement == WindowPlacement.Fullscreen) {
                    if (transition.targetFullscreen && isBoundsFillingDisplay(window.bounds, transition.targetBounds)) {
                        // The window never left the screen where it must be full screen now.
                        activeExits.remove(window.key)
                        cleanupWindow(window.key, transition)
                        return@scheduleOnce
                    }
                    CiacolaLoggers.Present.info("The window is still full screen; asking it to leave again")
                    exitState.startedAtMs = clockMillis()
                    lastFullscreenExitMs = clockMillis()
                    window.placement = WindowPlacement.Floating
                }
            }
            if (clockMillis() - exitState.startedAtMs >= timings.exitTimeoutMs) {
                activeExits.remove(window.key)
                if (window.placement == WindowPlacement.Fullscreen) {
                    cleanupWindow(window.key, transition)
                } else {
                    relocateAndMaybeFullscreen(
                        window,
                        transition.targetBounds,
                        transition.targetFullscreen,
                        transition,
                    )
                }
                return@scheduleOnce
            }

            pollExitThenRelocate(window, exitState, transition)
        }
    }

    private fun relocateAndMaybeFullscreen(
        window: DisplayWindowTarget,
        targetBounds: Rectangle,
        fullscreen: Boolean,
        existingTransition: PendingTransition?,
    ) {
        if (!isWindowAlive(window)) {
            cleanupDeadWindow(window.key, existingTransition)
            return
        }

        rememberUnmaximizedBounds(window)
        rememberPlaceAfterOwnFullscreen(window)

        // Already on the target screen: go full screen from where the window is. Moving it first
        // makes it visibly jump before the full screen animation starts.
        if (fullscreen && isCenteredOn(window.bounds, targetBounds)) {
            // A restore from an earlier exit must not keep polling (and drop the saved bounds).
            boundsRestore?.cancel()
            boundsRestore = null
            enterFullscreen(window)
            cleanupWindow(window.key, existingTransition)
            return
        }

        relocateCentered(window, targetBounds)
        if (!fullscreen) {
            cleanupWindow(window.key, existingTransition)
            return
        }

        val transition = existingTransition ?: PendingTransition(
            targetBounds = Rectangle(targetBounds),
            targetFullscreen = true,
        ).also { pendingTransitions[window.key] = it }

        scheduleFullscreenAfterRelocate(window, targetBounds, transition, relocateRetryCount = 0)
    }

    private fun scheduleFullscreenAfterRelocate(
        window: DisplayWindowTarget,
        targetBounds: Rectangle,
        transition: PendingTransition,
        relocateRetryCount: Int,
    ) {
        transition.scheduledHandle = scheduler.scheduleOnce(timings.relocateSettleMs) {
            if (transition.cancelled) return@scheduleOnce
            if (!isWindowAlive(window)) {
                cleanupDeadWindow(window.key, transition)
                return@scheduleOnce
            }

            if (!isCenteredOn(window.bounds, targetBounds) && relocateRetryCount < 1) {
                relocateCentered(window, targetBounds)
                scheduleFullscreenAfterRelocate(window, targetBounds, transition, relocateRetryCount + 1)
                return@scheduleOnce
            }

            enterFullscreen(window)
            cleanupWindow(window.key, transition)
        }
    }

    private fun relocateCentered(window: DisplayWindowTarget, targetBounds: Rectangle) {
        val minSize = window.minimumSize
        val minW = (minSize?.width ?: 640).coerceAtLeast(320)
        val minH = (minSize?.height ?: 420).coerceAtLeast(240)
        val currentBounds = window.bounds
        val w = currentBounds.width.coerceIn(minW, targetBounds.width.coerceAtLeast(minW))
        val h = currentBounds.height.coerceIn(minH, targetBounds.height.coerceAtLeast(minH))
        val x = targetBounds.x + ((targetBounds.width - w) / 2).coerceAtLeast(0)
        val y = targetBounds.y + ((targetBounds.height - h) / 2).coerceAtLeast(0)
        window.setBounds(x, y, w, h)
    }

    private fun isCenteredOn(bounds: Rectangle, targetBounds: Rectangle): Boolean =
        bounds.width > 0 && bounds.height > 0 &&
            targetBounds.contains(bounds.x + bounds.width / 2, bounds.y + bounds.height / 2)

    private fun isWindowAlive(window: DisplayWindowTarget): Boolean =
        window.isShowing && window.isDisplayable

    private fun isFullscreenOrFillingOldDisplay(window: DisplayWindowTarget, oldDisplayBounds: Rectangle): Boolean =
        window.placement == WindowPlacement.Fullscreen || isBoundsFillingDisplay(window.bounds, oldDisplayBounds)

    private fun cleanupWindow(key: Any, transition: PendingTransition?) {
        if (transition != null) {
            if (pendingTransitions[key] === transition) {
                pendingTransitions.remove(key)
            }
            transition.scheduledHandle = null
        } else {
            pendingTransitions.remove(key)?.cancel()
        }
    }

    private fun cleanupDeadWindow(key: Any, transition: PendingTransition?) {
        cleanupWindow(key, transition)
        activeExits.remove(key)
    }

    companion object {
        /** The height of a macOS title bar, in points: the part of a window the user drags it by. */
        private const val TITLE_BAR_HEIGHT = 28
        private const val MIN_VISIBLE_TITLE_BAR_WIDTH = 64

        /**
         * [saved] when its title bar is on one of [screens], so the user can still see and drag the
         * window. It is shrunk to the screen that shows most of it when it is larger than that screen,
         * unless it spans two connected screens. When the title bar is on no screen, this returns
         * [saved]'s size, shrunk to fit, centred on [fallback]. This happens when the screen the window
         * was on before presenting is unplugged, or moves or shrinks. macOS does not fix such bounds
         * well: it keeps only a small corner of the window on screen. Returns [saved] when there is
         * no screen to put it on.
         */
        internal fun boundsOnConnectedScreens(
            saved: Rectangle,
            screens: List<Rectangle>,
            fallback: Rectangle?,
        ): Rectangle {
            if (saved.width <= 0 || saved.height <= 0) return saved
            val titleBar = Rectangle(saved.x, saved.y, saved.width, minOf(TITLE_BAR_HEIGHT, saved.height))
            val titleBarVisible = screens.any { screen ->
                val visible = screen.intersection(titleBar)
                !visible.isEmpty &&
                    visible.width >= minOf(MIN_VISIBLE_TITLE_BAR_WIDTH, saved.width) &&
                    visible.height >= titleBar.height
            }
            if (titleBarVisible) return shrinkToScreen(saved, screens)
            val screen = fallback?.takeIf { it.width > 0 && it.height > 0 } ?: return saved
            return centredOn(screen, saved.width, saved.height)
        }

        private fun shrinkToScreen(saved: Rectangle, screens: List<Rectangle>): Rectangle {
            val shown = screens.map { it to it.intersection(saved) }.filter { (_, part) ->
                part.width >= MIN_VISIBLE_TITLE_BAR_WIDTH && part.height >= TITLE_BAR_HEIGHT
            }
            val screen = shown.maxByOrNull { (_, part) -> part.width.toLong() * part.height }?.first ?: return saved
            if (saved.width <= screen.width && saved.height <= screen.height) return saved
            val all = shown.map { it.first }.reduce { a, b -> a.union(b) }
            if (shown.size > 1 && saved.width <= all.width && saved.height <= all.height) return saved
            val w = minOf(saved.width, screen.width)
            val h = minOf(saved.height, screen.height)
            return Rectangle(
                saved.x.coerceIn(screen.x, screen.x + screen.width - w),
                saved.y.coerceIn(screen.y, screen.y + screen.height - h),
                w,
                h,
            )
        }

        /** A window of this size, shrunk to fit, in the middle of [screen]. */
        private fun centredOn(screen: Rectangle, width: Int, height: Int): Rectangle {
            val w = minOf(width, screen.width)
            val h = minOf(height, screen.height)
            return Rectangle(screen.x + (screen.width - w) / 2, screen.y + (screen.height - h) / 2, w, h)
        }

        internal fun isBoundsFillingDisplay(windowBounds: Rectangle, displayBounds: Rectangle): Boolean {
            if (windowBounds.width <= 0 || windowBounds.height <= 0 ||
                displayBounds.width <= 0 || displayBounds.height <= 0
            ) {
                return false
            }
            val centerX = windowBounds.x + windowBounds.width / 2
            val centerY = windowBounds.y + windowBounds.height / 2
            if (!displayBounds.contains(centerX, centerY)) return false

            val minFillWidth = (displayBounds.width * 0.98).toInt()
            val minFillHeight = (displayBounds.height * 0.90).toInt()
            return windowBounds.width >= minFillWidth && windowBounds.height >= minFillHeight
        }
    }
}
