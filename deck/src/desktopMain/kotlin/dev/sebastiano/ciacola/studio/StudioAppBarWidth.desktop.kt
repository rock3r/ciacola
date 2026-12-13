package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.ui.unit.Dp
import dev.sebastiano.ciacola.ui.WindowRelativeWidth
import dev.sebastiano.ciacola.ui.rememberWindowWidthClass

/** Which App Bar layout a bar width gets: tighter spacing below one breakpoint, no breadcrumb below another. */
@Immutable
internal data class AppBarWidthClass(val narrow: Boolean, val showBreadcrumb: Boolean) {
    companion object {
        fun of(width: Dp, narrowBelow: Dp, breadcrumbFrom: Dp): AppBarWidthClass =
            AppBarWidthClass(narrow = width < narrowBelow, showBreadcrumb = width >= breadcrumbFrom)
    }
}

/**
 * The App Bar's [AppBarWidthClass], without a `BoxWithConstraints` subcomposition (#236).
 *
 * The class is predicted from the window's content width, less the inset that
 * `measureWindowInset` measures on the bar. In Studio the bar spans the window, so the inset starts
 * at 0 and the class is right in the first frame and during a live resize. When the inset changes
 * (a bar hosted in a narrower box) the class is right one frame later. The bar recomposes only when
 * the class changes, not on every pixel of a resize.
 */
@Composable
internal fun rememberAppBarWidthClass(
    width: WindowRelativeWidth,
    narrowBelow: Dp,
    breadcrumbFrom: Dp,
): State<AppBarWidthClass> {
    val wide = AppBarWidthClass(narrow = false, showBreadcrumb = true)
    return rememberWindowWidthClass(width, unmeasured = wide) { AppBarWidthClass.of(it, narrowBelow, breadcrumbFrom) }
}
