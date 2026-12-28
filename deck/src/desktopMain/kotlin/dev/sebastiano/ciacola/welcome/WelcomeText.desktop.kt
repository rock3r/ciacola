package dev.sebastiano.ciacola.welcome

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import org.jetbrains.jewel.ui.component.Text

/** The path of [file], with the home folder as `~`. It ends with the file name: one folder can hold two versions of a deck. */
internal fun displayPath(file: String, home: String? = System.getProperty("user.home")): String {
    val path = pathOrNull(file) ?: return file
    val homeFolder = home?.takeIf { it.isNotBlank() }?.let(::pathOrNull) ?: return path.toString()
    if (path == homeFolder || !path.startsWith(homeFolder)) return path.toString()
    return "~" + path.fileSystem.separator + homeFolder.relativize(path)
}

/** When a deck was opened, in local time: the time for today, else the day. */
internal fun openedAtText(
    openedAtMillis: Long,
    nowMillis: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String {
    val opened = Instant.ofEpochMilli(openedAtMillis).atZone(zone)
    val today: LocalDate = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    return when (opened.toLocalDate()) {
        today -> "Today, " + DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).format(opened)
        today.minusDays(1) -> "Yesterday"
        else -> DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(opened)
    }
}

/** [text] in at most [maxLength] characters, with an ellipsis in the middle when it is longer. */
internal fun shortenInMiddle(text: String, maxLength: Int): String = shortenInMiddle(text) { it.length <= maxLength }

/**
 * The longest form of [text] that [fits]: all of it, or its start and its end with an ellipsis between
 * them. A path so keeps its first folders and its last one. When nothing fits, the answer is "…".
 */
internal inline fun shortenInMiddle(text: String, fits: (String) -> Boolean): String {
    if (fits(text)) return text
    var longest = "…"
    var low = 1
    var high = text.length - 1
    while (low <= high) {
        val kept = (low + high) / 2
        val candidate = keepEnds(text, kept)
        if (fits(candidate)) {
            longest = candidate
            low = kept + 1
        } else {
            high = kept - 1
        }
    }
    return longest
}

/** [kept] characters of [text]: half from its start and half from its end. No character pair is cut in two. */
internal fun keepEnds(text: String, kept: Int): String {
    var start = kept / 2
    var end = text.length - (kept - start)
    if (start > 0 && text[start - 1].isHighSurrogate()) start--
    if (end < text.length && text[end].isLowSurrogate()) end++
    return text.substring(0, start) + "…" + text.substring(end)
}

/**
 * One line of [text] with the ellipsis in the middle. Compose Desktop draws `TextOverflow.MiddleEllipsis`
 * with the ellipsis at the end, which would hide the last folder of a path, so this measures the text itself.
 */
@Composable
internal fun MiddleEllipsisText(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier) {
        val width = constraints.maxWidth
        val shown = remember(text, style, width, measurer) {
            shortenInMiddle(text) { measurer.measure(it, style, softWrap = false, maxLines = 1).size.width <= width }
        }
        Text(shown, style = style, color = color, softWrap = false, maxLines = 1)
    }
}
