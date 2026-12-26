package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.inspector.insights.VisualCritiqueRunState
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.typography

/** `true` while a visual critique is rendering, calibrating or critiquing. */
fun VisualCritiqueRunState.isActive(): Boolean = when (this) {
    is VisualCritiqueRunState.Capturing,
    VisualCritiqueRunState.Calibrating,
    is VisualCritiqueRunState.Critiquing,
    -> true
    else -> false
}

/** One-line plain-English status shown under `Visual critique…`, or `null` when idle. */
fun visualCritiqueStatusText(state: VisualCritiqueRunState): String? = when (state) {
    VisualCritiqueRunState.Idle -> null
    is VisualCritiqueRunState.Capturing ->
        if (state.total > 0) "Rendering slides… ${state.done}/${state.total}" else "Rendering slides…"
    VisualCritiqueRunState.Calibrating -> "Checking the model…"
    is VisualCritiqueRunState.Critiquing ->
        if (state.total > 0) "Critiquing slides… ${state.done}/${state.total}" else "Critiquing slides…"
    is VisualCritiqueRunState.Completed -> buildString {
        append(
            when (state.findingCount) {
                0 -> "No visual findings"
                1 -> "1 visual finding"
                else -> "${state.findingCount} visual findings"
            },
        )
        if (!state.usedDeckBrief) append(" · no deck brief")
        if (state.undrawnSlides.isNotEmpty()) {
            append(if (state.undrawnSlides.size == 1) " · could not draw slide " else " · could not draw slides ")
            append(state.undrawnSlides.joinToString())
        }
    }
    is VisualCritiqueRunState.Cancelled ->
        if (state.byPresentMode) "Paused while presenting" else "Visual critique cancelled"
    is VisualCritiqueRunState.Failed -> state.message
}

/**
 * Hector popup row for the on-demand visual critique: the `Visual critique…` action, then a quiet
 * status line with progress and a `Cancel` link while it runs.
 */
@Composable
internal fun HectorVisualCritiqueSection(
    state: VisualCritiqueRunState,
    available: Boolean,
    onStart: () -> Unit,
    onCancel: () -> Unit,
) {
    val running = state.isActive()
    HectorPopupActionRow(
        label = "Visual critique…",
        testTag = "ciacola-hector-visual-critique",
        onClick = onStart,
        enabled = available && !running,
    )
    val status = visualCritiqueStatusText(state) ?: return
    val isDark = JewelTheme.isDark
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 10.dp, end = 10.dp, bottom = 6.dp)
            .testTag("ciacola-hector-visual-critique-status"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = status,
                style = JewelTheme.typography.small,
                color = if (state is VisualCritiqueRunState.Failed) {
                    insightsErrorTextColor(isDark)
                } else {
                    insightsSecondaryTextColor(isDark)
                },
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (running) {
                Link(
                    text = "Cancel",
                    onClick = onCancel,
                    textStyle = JewelTheme.typography.small.copy(color = insightsLinkTextColor(isDark)),
                    modifier = Modifier
                        .padding(start = 8.dp)
                        .testTag("ciacola-hector-visual-critique-cancel"),
                )
            }
        }
    }
}
