@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.review

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.search.SpeedSearchMatcher
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.ProvideSearchMatchState
import org.jetbrains.jewel.ui.component.SpeedSearchState
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.search.highlightSpeedSearchMatches
import org.jetbrains.jewel.ui.component.search.highlightTextSearch
import org.jetbrains.jewel.ui.component.styling.SearchMatchStyle
import org.jetbrains.jewel.ui.typography

/**
 * Feeds the comment notes to [speedSearch], so a typed search matches against each comment's note.
 * The notes stay in memory: the search never logs them.
 */
@Composable
internal fun ReviewCommentSpeedSearchSync(speedSearch: SpeedSearchState, notes: List<String>) {
    val entries = remember { MutableStateFlow<List<String?>>(emptyList()) }
    SideEffect { entries.value = notes }
    LaunchedEffect(speedSearch) {
        // Matching runs on the UI dispatcher: a review has at most a few hundred comments.
        val dispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        speedSearch.attach(entries, dispatcher)
    }
}

/**
 * The comments that the list shows: every comment while the speed search is empty, and only the
 * comments whose note matches while it has text. Each comment keeps its position in [comments], so
 * its card number does not change while the list is filtered.
 */
internal fun reviewCommentsMatchingSearch(
    comments: List<SlideReviewComment>,
    speedSearch: SpeedSearchState,
): List<IndexedValue<SlideReviewComment>> {
    val all = comments.withIndex().toList()
    if (!speedSearch.isVisible || speedSearch.searchText.isEmpty()) return all
    return all.filter { speedSearch.matchResultForText(it.value.note) is SpeedSearchMatcher.MatchResult.Match }
}

/** A comment's note, with the speed search matches highlighted as in other Jewel lists. */
@Composable
internal fun ReviewCommentNote(
    note: String,
    speedSearch: SpeedSearchState,
    searchMatchStyle: SearchMatchStyle,
    modifier: Modifier = Modifier,
) {
    ProvideSearchMatchState(speedSearch, note, searchMatchStyle) {
        var noteLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
        Text(
            text = note.highlightTextSearch(),
            style = JewelTheme.typography.regular,
            color = JewelTheme.globalColors.text.normal,
            onTextLayout = { noteLayout = it },
            modifier = modifier.padding(top = 2.dp).highlightSpeedSearchMatches(noteLayout),
        )
    }
}
