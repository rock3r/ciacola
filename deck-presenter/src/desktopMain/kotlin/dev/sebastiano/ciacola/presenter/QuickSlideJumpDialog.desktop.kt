@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.presenter

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.toMainKeyboardKey
import dev.bnorm.storyboard.easel.overview.foldForSlideSearch
import dev.sebastiano.ciacola.ui.CiacolaDialogWindow
import dev.sebastiano.ciacola.ui.NoTouchSelectionHandles
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioPopupShortcutRoot
import dev.sebastiano.ciacola.ui.shortcut.yieldShortcutsToEditor
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import java.awt.GraphicsEnvironment
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Outline
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.InfoText
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.jewel.ui.typography

/** Title of the Quick Slide Jump dialog's window. */
const val QUICK_SLIDE_JUMP_TITLE: String = "Jump to Slide"

/** Size of the Quick Slide Jump dialog's window, title bar included. */
internal val QuickSlideJumpDialogSize = DpSize(420.dp, 400.dp)

/**
 * `true` draws the Quick Slide Jump dialog inside the composition that opens it instead of in a
 * native dialog window. Only for UI tests that have no window to own a dialog. The app never sets
 * it. In a headless JVM the dialog always draws inline, because AWT cannot create a window there.
 */
val LocalQuickSlideJumpDrawsInline = staticCompositionLocalOf { false }

/**
 * The `⌘G` / `Ctrl+G` Quick Slide Jump: a modal dialog in its own native window that jumps to a slide
 * by number (`1..N`) or by a fuzzy title query.
 *
 * The window that composes this owns the dialog, so it opens over that window, on its screen. `Esc`
 * ([StudioActions.Cancel]) cancels it, `Enter` jumps, and the arrow keys move through the results,
 * from the current slide on. `Enter` on the current slide in the full list only closes the dialog.
 * While it is open the owner window gets no input. When it closes, the owner gets the keyboard back.
 */
@Composable
internal fun QuickSlideJumpDialog(
    controller: PresenterController,
    navigationScope: CoroutineScope,
    onDismiss: () -> Unit,
) {
    if (LocalQuickSlideJumpDrawsInline.current || GraphicsEnvironment.isHeadless()) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            QuickSlideJumpContent(
                controller = controller,
                navigationScope = navigationScope,
                onDismiss = onDismiss,
                modifier = Modifier
                    .width(380.dp)
                    .height(360.dp)
                    .background(JewelTheme.globalColors.panelBackground)
                    .border(1.dp, JewelTheme.globalColors.borders.normal),
            )
        }
        return
    }
    CiacolaDialogWindow(
        title = QUICK_SLIDE_JUMP_TITLE,
        size = QuickSlideJumpDialogSize,
        onCloseRequest = onDismiss,
    ) {
        // The dialog runs in its own window: its keys need a shortcut host of their own.
        StudioPopupShortcutRoot(modifier = Modifier.fillMaxSize()) {
            QuickSlideJumpContent(
                controller = controller,
                navigationScope = navigationScope,
                onDismiss = onDismiss,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/**
 * The Quick Slide Jump dialog's content: a field that filters the slide list as the speaker types,
 * the results, and the Cancel and Jump buttons.
 */
@Composable
internal fun QuickSlideJumpContent(
    controller: PresenterController,
    navigationScope: CoroutineScope,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val globalColors = JewelTheme.globalColors
    val slideCount = controller.slideCount.coerceAtLeast(1)
    // Follows the deck: a reload while the dialog is open can move or rename slides.
    val allEntries by remember(controller) { derivedStateOf { controller.slideJumpEntries() } }
    val inputState = rememberTextFieldState(initialText = "")
    var validationError by remember { mutableStateOf<String?>(null) }
    // The result picked with the arrow keys, or null before that.
    var picked by remember { mutableStateOf<PickedSlide?>(null) }
    val listState = rememberLazyListState()
    val focusRequester = remember { FocusRequester() }
    var cancelFocused by remember { mutableStateOf(false) }

    fun currentQuery(): String = inputState.text.toString().trim()
    val query = currentQuery()
    var previousQuery by remember { mutableStateOf(query) }
    val matches = remember(query, allEntries) { filterJumpEntries(query, allEntries) }

    /** What stays the same when a reload moves slide [slideNum]: its id, or its number without a document. */
    fun slideKey(slideNum: Int): Any =
        controller.documentProvider?.invoke()?.slides?.filterNot { it.skipped }?.getOrNull(slideNum - 1)?.id ?: slideNum

    /** The row of the picked slide in [matches], or null when nothing in the results of [query] is picked. */
    fun pickedIndex(query: String, matches: List<Pair<Int, String>>): Int? {
        val slide = picked?.takeIf { it.query == query }?.slide ?: return null
        return matches.indexOfFirst { (slideNum, _) -> slideKey(slideNum) == slide }.takeIf { it >= 0 }
    }

    /** Without a picked result: the current slide in the full list, or the first match of a query. */
    fun highlightedIndex(query: String, matches: List<Pair<Int, String>>): Int = pickedIndex(query, matches)
        ?: if (query.isEmpty()) matches.indexOfFirst { (slide, _) -> slide == controller.currentSceneIndex + 1 }.coerceAtLeast(0) else 0

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    LaunchedEffect(query) {
        if (query != previousQuery) {
            previousQuery = query
            if (validationError != null) {
                validationError = null
            }
            if (picked?.query != query) picked = null
        }
    }

    val highlightedIndex = highlightedIndex(query, matches)
    LaunchedEffect(highlightedIndex, matches.size) {
        if (highlightedIndex in matches.indices) {
            val layoutInfo = listState.layoutInfo
            val completelyVisible = layoutInfo.visibleItemsInfo.any { item ->
                item.index == highlightedIndex &&
                    item.offset >= layoutInfo.viewportStartOffset &&
                    item.offset + item.size <= layoutInfo.viewportEndOffset
            }
            if (!completelyVisible) {
                listState.scrollToItem(highlightedIndex)
            }
        }
    }

    fun moveHighlight(by: Int) {
        val now = currentQuery()
        val results = filterJumpEntries(now, allEntries)
        if (results.isEmpty()) return
        val (slideNum, _) = results[(highlightedIndex(now, results) + by).coerceIn(results.indices)]
        picked = PickedSlide(now, slideKey(slideNum))
    }

    fun submitJump() {
        // Enter can come before the dialog draws the last typed letter, so nothing here is what it shows.
        val query = currentQuery()
        val matches = filterJumpEntries(query, allEntries)
        val numeric = query.toIntOrNull()
        if (numeric != null && pickedIndex(query, matches) == null) {
            if (numeric in 1..slideCount) {
                controller.jumpToSlide(navigationScope, numeric)
                return
            }
            if (matches.isEmpty()) {
                validationError = "Enter a slide number from 1 to $slideCount"
                return
            }
        }
        val target = matches.getOrNull(highlightedIndex(query, matches).coerceIn(0, (matches.size - 1).coerceAtLeast(0)))?.first
        // Already there: a jump would go back to the slide's first Build Step.
        if (query.isEmpty() && target == controller.currentSceneIndex + 1) {
            onDismiss()
            return
        }
        if (target == null || target !in 1..slideCount) {
            validationError = "No matching slides"
            return
        }
        controller.jumpToSlide(navigationScope, target)
    }

    Column(
        modifier = modifier
            // Before the dialog's focusable fields and buttons. Like a modal dialog, it keeps every key
            // from outer keymap bindings (where the dialog draws inline, the presenting keys would take
            // Enter, Space and the arrows from its results and buttons), except Esc, which closes it
            // once per press.
            .yieldShortcutsToEditor(except = setOf(StudioActions.Cancel))
            .shortcut(StudioActions.Cancel, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease, onInvoke = onDismiss)
            .padding(14.dp)
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown) {
                    when (ev.key.toMainKeyboardKey()) {
                        Key.DirectionDown -> {
                            moveHighlight(1)
                            true
                        }

                        Key.DirectionUp -> {
                            moveHighlight(-1)
                            true
                        }

                        // Enter jumps, except on the Cancel button, which it presses.
                        Key.Enter -> if (cancelFocused) {
                            false
                        } else {
                            submitJump()
                            true
                        }

                        else -> false
                    }
                } else {
                    false
                }
            }
            .testTag("ciacola-presenter-jump-dialog"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        InfoText("Enter slide number (1..$slideCount) or title:")

        // Code focuses this field after a click: keep ⌘A from showing touch handles (CMP-8946).
        NoTouchSelectionHandles {
            TextField(
                state = inputState,
                outline = if (validationError != null) Outline.Error else Outline.None,
                placeholder = { Text("Slide # or title…") },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .trackAuthoringTextInputFocus()
                    .testTag("ciacola-presenter-jump-input"),
            )
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .testTag("ciacola-presenter-jump-results"),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            itemsIndexed(matches, key = { _, (slideNum, _) -> slideNum }) { idx, (slideNum, title) ->
                val isHighlighted = idx == highlightedIndex
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(4.dp))
                        .background(
                            if (isHighlighted) {
                                globalColors.outlines.focused.copy(alpha = 0.16f)
                            } else {
                                Color.Transparent
                            },
                        )
                        // The arrow keys pick a result. Enter jumps to that one, so no other row may have the focus.
                        .focusProperties { canFocus = false }
                        .clickable { controller.jumpToSlide(navigationScope, slideNum) }
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                        .testTag("ciacola-presenter-jump-option-$slideNum"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "#$slideNum",
                        style = JewelTheme.typography.small.copy(fontWeight = FontWeight.SemiBold),
                        color = if (isHighlighted) globalColors.text.normal else globalColors.text.info,
                    )
                    Text(
                        text = title,
                        style = JewelTheme.typography.regular,
                        color = globalColors.text.normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        val err = validationError
        if (err != null) {
            Text(
                text = err,
                style = JewelTheme.typography.small,
                color = globalColors.text.error,
                modifier = Modifier.testTag("ciacola-presenter-jump-error"),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier
                    .onFocusChanged { cancelFocused = it.hasFocus }
                    .testTag("ciacola-presenter-jump-cancel"),
            ) {
                Text("Cancel")
            }
            Spacer(Modifier.width(8.dp))
            DefaultButton(
                onClick = ::submitJump,
                modifier = Modifier.testTag("ciacola-presenter-jump-confirm"),
            ) {
                Text("Jump", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** The slide that the arrow keys picked in the results of [query]. */
private data class PickedSlide(val query: String, val slide: Any)

internal fun filterJumpEntries(query: String, entries: List<Pair<Int, String>>): List<Pair<Int, String>> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return entries
    val numeric = trimmed.toIntOrNull()
    if (numeric != null) {
        val byNumber = entries.filter { (num, _) -> num == numeric || num.toString().startsWith(trimmed) }
        // No slide has this number, but a title can hold it, such as "2026 roadmap".
        return byNumber.ifEmpty { entries.filter { (_, title) -> title.contains(trimmed) } }
    }
    val folded = trimmed.foldForSlideSearch()
    val exactOrPrefix = entries.filter { (_, title) -> title.foldForSlideSearch().contains(folded) }
    if (exactOrPrefix.isNotEmpty()) return exactOrPrefix
    return entries.filter { (_, title) -> isSubsequenceMatch(folded, title.foldForSlideSearch()) }
}

private fun isSubsequenceMatch(needle: String, haystack: String): Boolean {
    if (needle.isEmpty()) return true
    var ni = 0
    for (ch in haystack) {
        if (ch == needle[ni]) {
            ni++
            if (ni == needle.length) return true
        }
    }
    return false
}
