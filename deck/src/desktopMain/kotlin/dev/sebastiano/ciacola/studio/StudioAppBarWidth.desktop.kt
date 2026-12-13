package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.unit.Dp

/** Which App Bar layout a bar width gets: tighter spacing below one breakpoint, no breadcrumb below another. */
@Immutable
internal data class AppBarWidthClass(val narrow: Boolean, val showBreadcrumb: Boolean) {
    companion object {
        fun of(width: Dp, narrowBelow: Dp, breadcrumbFrom: Dp): AppBarWidthClass =
            AppBarWidthClass(narrow = width < narrowBelow, showBreadcrumb = width >= breadcrumbFrom)
    }
}

/**
 * How much narrower the App Bar is than its window's content, as last measured. In Studio the bar
 * spans the window, so it is 0.
 */
@Stable
internal class AppBarWindowInset {
    var px: Int by mutableIntStateOf(0)
        private set

    fun update(px: Int) {
        // Compare without a read, so this write does not schedule a second measure of the bar.
        if (Snapshot.withoutReadObservation { this.px } != px) this.px = px
    }
}

/**
 * The App Bar's [AppBarWidthClass], without a `BoxWithConstraints` subcomposition (#236).
 *
 * The window's content width changes in the same frame as the bar's constraints, so the class is
 * predicted from it, less the [inset] that [appBarWindowInset] measured. The prediction is right in
 * the first frame and during a live resize whenever the inset holds, which it does in Studio. When
 * the inset changes (a bar hosted in a narrower box) the class is right one frame later. The bar
 * recomposes only when the class changes, not on every pixel of a resize.
 */
@Composable
internal fun rememberAppBarWidthClass(
    inset: AppBarWindowInset,
    narrowBelow: Dp,
    breadcrumbFrom: Dp,
): State<AppBarWidthClass> {
    val windowInfo = LocalWindowInfo.current
    val density = LocalDensity.current
    return remember(windowInfo, density, inset, narrowBelow, breadcrumbFrom) {
        derivedStateOf {
            val widthPx = windowInfo.containerSize.width - inset.px
            AppBarWidthClass.of(with(density) { widthPx.toDp() }, narrowBelow, breadcrumbFrom)
        }
    }
}

/** Measures the bar's [inset] from its window's content width in the layout pass. */
internal fun Modifier.appBarWindowInset(inset: AppBarWindowInset, windowInfo: WindowInfo): Modifier =
    layout { measurable, constraints ->
        inset.update(windowInfo.containerSize.width - constraints.maxWidth)
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }
