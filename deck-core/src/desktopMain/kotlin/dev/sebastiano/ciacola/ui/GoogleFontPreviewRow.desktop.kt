package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontFamily
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontPreview
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontPreviews
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.foundation.theme.LocalContentColor
import org.jetbrains.jewel.ui.component.Text

/** The Google Fonts previews a font browser shows. Tests provide one with a fake transport. */
val LocalGoogleFontPreviews = staticCompositionLocalOf { GoogleFontPreviews.shared }

/** At most this many previews download at once, so a fast scroll does not open dozens of connections. */
private val PreviewDownloads = Dispatchers.IO.limitedParallelism(4)

/** What a preview row shows. */
private sealed interface PreviewState {
    /** Looking on disk or downloading: the family name in muted text. */
    data object Pending : PreviewState

    /** The family name drawn in its own font. */
    class Ready(val preview: GoogleFontPreview) : PreviewState

    /** No preview (offline, or a family that cannot show its name): the family name in plain text. */
    data object PlainText : PreviewState
}

/**
 * The name of a Google Fonts [family] drawn in its own font, for one row of a font browser.
 *
 * The image comes from [LocalGoogleFontPreviews]: memory first, then the PNG on disk, then a tiny
 * download. It is a white mask tinted with [LocalContentColor], so it follows the theme and a
 * selected row's colour. While it loads, the row shows the family name in muted text. When there
 * is no preview, such as offline for a family not cached yet, it shows the name in plain text, with
 * no error.
 *
 * The row is at least [minHeight] tall, so rows do not jump when a preview arrives.
 */
@Composable
fun GoogleFontPreviewRow(family: GoogleFontFamily, modifier: Modifier = Modifier, minHeight: Dp = 22.dp) {
    val previews = LocalGoogleFontPreviews.current
    var state by remember(family.key, previews) {
        mutableStateOf(previews.memoryCached(family)?.let { PreviewState.Ready(it) } ?: PreviewState.Pending)
    }
    LaunchedEffect(family.key, previews) {
        if (state is PreviewState.Ready) return@LaunchedEffect
        // A cached PNG is read first and on its own, so it never waits behind downloads of other rows.
        val preview = withContext(Dispatchers.IO) { previews.cached(family) }
            ?: withContext(PreviewDownloads) { previews.load(family) }
        state = preview?.let { PreviewState.Ready(it) } ?: PreviewState.PlainText
    }
    Box(modifier.heightIn(min = minHeight).testTag("google-font-preview:${family.key}"), contentAlignment = Alignment.CenterStart) {
        when (val current = state) {
            is PreviewState.Ready -> Image(
                bitmap = current.preview.bitmap,
                contentDescription = family.family,
                modifier = Modifier.size(current.preview.widthDp.dp, current.preview.heightDp.dp),
                colorFilter = ColorFilter.tint(LocalContentColor.current),
                filterQuality = FilterQuality.High,
            )
            PreviewState.Pending -> Text(
                family.family,
                color = JewelTheme.globalColors.text.info,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            PreviewState.PlainText -> Text(family.family, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
