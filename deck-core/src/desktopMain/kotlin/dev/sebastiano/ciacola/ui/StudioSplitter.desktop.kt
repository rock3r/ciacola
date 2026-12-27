package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** How far one Resize Panel key moves a Studio splitter, in dp (#200). */
const val STUDIO_SPLITTER_KEY_STEP_DP: Float = 16f

/** How long a splitter stays lit after a Resize Panel key moved it. */
const val STUDIO_SPLITTER_KEY_CUE_MS: Long = 900L

/**
 * Lights a splitter after a Resize Panel key moves it (#200).
 *
 * Studio splitters never take focus, as in IntelliJ. The panel that has focus moves its splitter
 * instead. So the splitter shows the move with Jewel's focus colour for a short time: the cue stands
 * in for a focus indicator. The panel calls [pulse]; the splitter reads [isLit].
 */
@Stable
class StudioSplitterKeyCue {
    /** How many times a key moved the splitter. */
    var pulses: Int by mutableIntStateOf(0)
        private set

    /** A key moved the splitter. */
    fun pulse() {
        pulses++
    }
}

/** Whether the splitter is lit because a key moved it less than [STUDIO_SPLITTER_KEY_CUE_MS] ago. */
@Composable
fun StudioSplitterKeyCue.isLit(): Boolean {
    var lit by remember(this) { mutableStateOf(false) }
    val count = pulses
    LaunchedEffect(this, count) {
        if (count == 0) return@LaunchedEffect
        lit = true
        delay(STUDIO_SPLITTER_KEY_CUE_MS)
        lit = false
    }
    return lit
}

/**
 * One drag of a splitter. It adds up the pointer's moves without the splitter's limits, and the caller
 * limits only the size that it sets. So a splitter that the pointer pulled past a limit waits there
 * until the pointer comes back to it.
 */
class StudioSplitterDrag {
    private var size = 0f

    /** The drag starts with the splitter at [size]. */
    fun start(size: Float) {
        this.size = size
    }

    /** The size under the pointer after a move of [delta], which can be past the splitter's limits. */
    fun moveBy(delta: Float): Float {
        size += delta
        return size
    }
}

/**
 * The accessible role, name and value of a Studio splitter (#200).
 *
 * Compose has no splitter role, so the splitter is a slider for assistive technology: it has the
 * name [name] (such as "Inspector width"), the value [value] in [range], and the readable value
 * [valueText] (such as "388 dp"). A screen reader can set the value directly; [onSetValue] gets it
 * already clamped to [range]. [value] is read when the semantics are read, so a drag does not
 * recompose the splitter.
 */
fun Modifier.studioSplitterSemantics(
    name: String,
    value: () -> Float,
    range: ClosedFloatingPointRange<Float>,
    valueText: (Float) -> String,
    onSetValue: (Float) -> Unit,
): Modifier = semantics {
    val current = value().coerceIn(range.start, range.endInclusive)
    contentDescription = name
    progressBarRangeInfo = ProgressBarRangeInfo(current, range)
    stateDescription = valueText(current)
    setProgress { target ->
        onSetValue(target.coerceIn(range.start, range.endInclusive))
        true
    }
}

/** The readable value of a splitter that sets a size in dp: `388 dp`. */
fun splitterDpText(valueDp: Float): String = "${valueDp.roundToInt()} dp"

/** The readable value of a splitter that sets a share of the space: `34 %`. */
fun splitterPercentText(fraction: Float): String = "${(fraction * 100f).roundToInt()} %"
