package dev.sebastiano.ciacola.presenter

import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * The Presenter window's ticking clock state.
 *
 * [PresenterDashboard] calls [tick] every 250 ms. A tick changes state only when the wall clock text
 * changes or the talk timer runs. Only the leaf composables that show the time read this state, so a
 * tick recomposes those leaves and not the whole Presenter window.
 */
@Stable
internal class PresenterClock(private val controller: PresenterController) {
    private var tickCount by mutableIntStateOf(0)

    /** Wall clock text; it changes once a minute, so equal writes do not invalidate readers. */
    var wallClock: String by mutableStateOf(controller.wallClockText())
        private set

    /** Elapsed talk seconds; readers recompose only when the whole second changes. */
    val elapsedSeconds: State<Long> = derivedStateOf {
        // Reading the tick count re-evaluates the elapsed time on every tick.
        tickCount
        controller.timer.elapsedSeconds()
    }

    fun tick() {
        wallClock = controller.wallClockText()
        // A stopped or paused timer does not change with time, and its state is snapshot state that
        // the elapsed time already reads. A tick then writes nothing, so an idle window draws nothing.
        if (controller.timer.runState == TimerRunState.Running) tickCount++
    }
}

/**
 * Test hook called each time a Presenter composable body runs, with the name of that composable
 * (see [PresenterCompositionSites]). `null` in production.
 */
val LocalPresenterCompositionProbe = staticCompositionLocalOf<((String) -> Unit)?> { null }

/** Names reported to [LocalPresenterCompositionProbe]. */
object PresenterCompositionSites {
    const val DASHBOARD = "dashboard"
    const val TOP_BAR = "top-bar"
    const val PREVIEW_COLUMN = "preview-column"
    const val NOTES_PANE = "notes-pane"
    const val WALL_CLOCK = "wall-clock"
    const val ELAPSED = "elapsed"
}
