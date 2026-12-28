@file:OptIn(ExperimentalFoundationApi::class, ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.welcome

import androidx.compose.foundation.ContextMenuState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.inspector.design.revealInFileManagerLabel
import dev.sebastiano.ciacola.ui.CiacolaContextMenuArea
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import dev.sebastiano.ciacola.ui.RovingFocusState
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.rememberRovingFocusState
import dev.sebastiano.ciacola.ui.rovingFocusGroup
import dev.sebastiano.ciacola.ui.rovingFocusItem
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.shortcut
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.DefaultErrorBanner
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.GroupHeader
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.SimpleListItem
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.VerticallyScrollableContainer
import org.jetbrains.jewel.ui.component.banner.BannerIconActionScope
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.typography

/** Test tags of the welcome window. */
internal object WelcomeTestTags {
    const val NEW_DECK = "ciacola-welcome-new-deck"
    const val OPEN_DECK = "ciacola-welcome-open-deck"
    const val LIST = "ciacola-welcome-list"
    const val NO_RECENT = "ciacola-welcome-no-recent"
    const val PROBLEM = "ciacola-welcome-problem"
    const val OPENING = "ciacola-welcome-opening"
    const val MENU_REVEAL = "ciacola-welcome-menu-reveal"
    const val MENU_REMOVE = "ciacola-welcome-menu-remove"

    fun recent(path: String) = "ciacola-welcome-recent-$path"

    fun example(id: String) = "ciacola-welcome-example-$id"
}

/** What the controls of the welcome window do. */
internal class WelcomeActions(
    val onNewDeck: () -> Unit,
    val onOpenDeck: () -> Unit,
    val onOpenRecent: (RecentDeckItem) -> Unit,
    val onRemoveRecent: (RecentDeckItem) -> Unit,
    val onRevealRecent: (RecentDeckItem) -> Unit,
    val onOpenExample: (DeckEntry) -> Unit,
    val onDismissProblem: () -> Unit,
)

/** One row of the welcome list. */
private sealed interface WelcomeRow {
    val key: String
    val title: String

    data class Recent(val item: RecentDeckItem) : WelcomeRow {
        override val key get() = "recent:${item.deck.path}"
        override val title get() = item.deck.title
    }

    data class Example(val deck: DeckEntry) : WelcomeRow {
        override val key get() = "example:${deck.id}"
        override val title get() = deck.title
    }
}

/**
 * The content of the welcome window: New Deck and Open, and one list with the recent decks and the
 * examples. The list is one Tab stop. It takes the keyboard as soon as [recentDecks] are loaded, with
 * the latest deck selected, so Enter opens it.
 */
@Composable
internal fun WelcomeScreen(
    recentDecks: List<RecentDeckItem>,
    isLoaded: Boolean,
    examples: List<DeckEntry>,
    openingDeck: String?,
    problem: WelcomeProblem?,
    actions: WelcomeActions,
    modifier: Modifier = Modifier,
) {
    // The window paints nothing itself: fill it with the theme's panel colour.
    Column(modifier.fillMaxSize().background(JewelTheme.globalColors.panelBackground)) {
        if (problem != null) ProblemBanner(problem, actions.onDismissProblem)
        Row(Modifier.fillMaxWidth().weight(1f)) {
            Column(
                modifier = Modifier.width(190.dp).fillMaxHeight().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Ciacola", style = JewelTheme.typography.h2TextStyle, modifier = Modifier.semantics { heading() })
                Spacer(Modifier.height(2.dp))
                DefaultButton(onClick = actions.onNewDeck, modifier = Modifier.testTag(WelcomeTestTags.NEW_DECK)) {
                    Text(StudioActions.NewDeck.title)
                }
                OutlinedButton(onClick = actions.onOpenDeck, modifier = Modifier.testTag(WelcomeTestTags.OPEN_DECK)) {
                    Text(StudioActions.OpenDeck.title)
                }
                Spacer(Modifier.weight(1f))
                if (openingDeck != null) {
                    Text(
                        text = "Opening “$openingDeck”…",
                        color = JewelTheme.globalColors.text.info,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag(WelcomeTestTags.OPENING),
                    )
                }
            }
            Divider(Orientation.Vertical, Modifier.fillMaxHeight())
            // Nothing for the short time until the list is read, so no wrong "no recent decks" shows.
            if (isLoaded) DeckList(recentDecks, examples, actions, Modifier.weight(1f).fillMaxHeight())
        }
    }
}

@Composable
private fun ProblemBanner(problem: WelcomeProblem, onDismiss: () -> Unit) {
    // Jewel remembers banner actions from the first composition, so the action reads the latest value.
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val dismiss: BannerIconActionScope.() -> Unit = {
        iconAction(AllIconsKeys.Actions.Close, "Dismiss message", "Dismiss") { latestOnDismiss() }
    }
    key(problem.seq) {
        DefaultErrorBanner(modifier = Modifier.fillMaxWidth().testTag(WelcomeTestTags.PROBLEM), iconActions = dismiss) {
            Text(problem.message)
        }
    }
}

@Composable
private fun DeckList(
    recentDecks: List<RecentDeckItem>,
    examples: List<DeckEntry>,
    actions: WelcomeActions,
    modifier: Modifier,
) {
    val rows = remember(recentDecks, examples) {
        recentDecks.map { WelcomeRow.Recent(it) } + examples.map { WelcomeRow.Example(it) }
    }
    val roving = rememberRovingFocusState()
    val focus = remember { FocusRequester() }
    val scroll = rememberScrollState()
    val menuRequest = remember { mutableStateOf<String?>(null) }
    fun open(row: WelcomeRow) = when (row) {
        is WelcomeRow.Recent -> actions.onOpenRecent(row.item)
        is WelcomeRow.Example -> actions.onOpenExample(row.deck)
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(roving, scroll) {
        // The heading above the first row comes back into view too.
        snapshotFlow { roving.current }.collect { if (it == 0) scroll.scrollTo(0) }
    }

    VerticallyScrollableContainer(scrollState = scroll, modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
                .focusRequester(focus)
                .shortcut(StudioActions.ShowContextMenu, enabled = roving.current < recentDecks.size) {
                    menuRequest.value = rows.getOrNull(roving.current)?.key
                }
                .rovingFocusGroup(
                    state = roving,
                    count = rows.size,
                    name = "Decks",
                    columns = 1,
                    // Coming back with Tab, the list is where the user left it.
                    startIndex = { roving.current },
                    itemKeys = rows.map { it.key },
                    itemLabel = { index -> rows.getOrNull(index)?.let(::rowLabel).orEmpty() },
                ) { index, _ -> rows.getOrNull(index)?.let(::open) }
                .testTag(WelcomeTestTags.LIST),
        ) {
            GroupHeader("Recent", modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp).semantics { heading() })
            if (recentDecks.isEmpty()) {
                Text(
                    text = "No recent decks. Create a new deck, open a deck file, or try an example.",
                    color = JewelTheme.globalColors.text.info,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp).testTag(WelcomeTestTags.NO_RECENT),
                )
            }
            rows.forEachIndexed { index, row ->
                if (index == recentDecks.size) {
                    GroupHeader("Examples", modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp).semantics { heading() })
                }
                key(row.key) {
                    DeckRow(
                        row = row,
                        index = index,
                        roving = roving,
                        menuRequest = menuRequest,
                        actions = actions,
                        onSelect = {
                            roving.current = index
                            focus.requestFocus()
                        },
                        onOpen = { open(row) },
                    )
                }
            }
        }
    }
}

@Composable
private fun DeckRow(
    row: WelcomeRow,
    index: Int,
    roving: RovingFocusState,
    menuRequest: MutableState<String?>,
    actions: WelcomeActions,
    onSelect: () -> Unit,
    onOpen: () -> Unit,
) {
    val latestOnSelect by rememberUpdatedState(onSelect)
    val latestOnOpen by rememberUpdatedState(onOpen)
    val isCurrent = roving.current == index
    val bringIntoView = remember { BringIntoViewRequester() }
    LaunchedEffect(isCurrent) { if (isCurrent) bringIntoView.bringIntoView() }
    val isMissing = (row as? WelcomeRow.Recent)?.item?.isMissing == true
    val label = rowLabel(row)
    val rowModifier = Modifier
        .bringIntoViewRequester(bringIntoView)
        .rovingFocusItem(roving, index, rememberAccessibleFocusRingColor())
        .selectAndOpenGestures(row.key, onSelect = { latestOnSelect() }, onOpen = { latestOnOpen() })
        .semantics {
            role = Role.Button
            contentDescription = label
            if (isMissing) disabled()
            onClick(label = "Open") {
                latestOnOpen()
                true
            }
        }
    when (row) {
        is WelcomeRow.Example -> SimpleListItem(
            selected = isCurrent,
            active = roving.hasFocus,
            modifier = rowModifier.testTag(WelcomeTestTags.example(row.deck.id)),
            height = 28.dp,
        ) {
            Text(row.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        is WelcomeRow.Recent -> RecentDeckMenu(row, menuRequest, actions) {
            SimpleListItem(
                selected = isCurrent,
                active = roving.hasFocus,
                modifier = rowModifier.testTag(WelcomeTestTags.recent(row.item.deck.path)),
                height = RECENT_ROW_HEIGHT,
            ) {
                RecentDeckText(row.item, isSelected = isCurrent)
            }
        }
    }
}

@Composable
private fun RecentDeckText(item: RecentDeckItem, isSelected: Boolean) {
    val colors = JewelTheme.globalColors.text
    // The info color is too weak on the blue of a selected row.
    val detailColor = if (isSelected) colors.normal else colors.info
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = item.deck.title,
                color = if (item.isMissing) colors.disabled else colors.normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            MiddleEllipsisText(
                text = displayFolder(item.deck.path),
                style = JewelTheme.typography.small,
                color = if (item.isMissing) colors.disabled else detailColor,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Text(
            text = if (item.isMissing) FILE_NOT_FOUND else openedAtText(item.deck.openedAtMillis),
            style = JewelTheme.typography.small,
            color = detailColor,
            maxLines = 1,
        )
    }
}

/** The menu of a recent deck, on a right-click and on the context menu key ([menuRequest]). */
@Composable
private fun RecentDeckMenu(
    row: WelcomeRow.Recent,
    menuRequest: MutableState<String?>,
    actions: WelcomeActions,
    content: @Composable () -> Unit,
) {
    val state = remember(row.key) { ContextMenuState() }
    val density = LocalDensity.current
    LaunchedEffect(row.key, menuRequest) {
        snapshotFlow { menuRequest.value }.collect { requested ->
            if (requested != row.key) return@collect
            menuRequest.value = null
            val anchor = with(density) { Offset(16.dp.toPx(), RECENT_ROW_HEIGHT.toPx()) }
            state.status = ContextMenuState.Status.Open(Rect(anchor, Size.Zero))
        }
    }
    val entries = remember(row, actions) {
        {
            listOf(
                CiacolaContextMenuEntry.Action(
                    label = revealInFileManagerLabel(),
                    enabled = !row.item.isMissing,
                    testTag = WelcomeTestTags.MENU_REVEAL,
                ) { actions.onRevealRecent(row.item) },
                CiacolaContextMenuEntry.Action(
                    label = "Remove from Recent",
                    testTag = WelcomeTestTags.MENU_REMOVE,
                ) { actions.onRemoveRecent(row.item) },
            )
        }
    }
    CiacolaContextMenuArea(entries = entries, state = state, content = content)
}

/** Selects on a press of either button, and opens on the second click of a double click. */
private fun Modifier.selectAndOpenGestures(key: Any, onSelect: () -> Unit, onOpen: () -> Unit): Modifier = this
    .pointerInput(key) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) onSelect()
            }
        }
    }
    .pointerInput(key) {
        var lastClickAt: Long? = null
        awaitEachGesture {
            val down = awaitFirstDown()
            onSelect()
            val isSecond = lastClickAt?.let { down.uptimeMillis - it <= viewConfiguration.doubleTapTimeoutMillis } == true
            val up = waitForUpOrCancellation()
            lastClickAt = up?.uptimeMillis?.takeUnless { isSecond }
            if (up != null && isSecond) onOpen()
        }
    }

/** What a screen reader says for [row]. */
private fun rowLabel(row: WelcomeRow): String = when (row) {
    is WelcomeRow.Example -> "${row.title}, example"
    is WelcomeRow.Recent -> {
        val state = if (row.item.isMissing) FILE_NOT_FOUND else "opened ${openedAtText(row.item.deck.openedAtMillis)}"
        "${row.title}, ${displayFolder(row.item.deck.path)}, $state"
    }
}

internal const val FILE_NOT_FOUND = "File not found"
private val RECENT_ROW_HEIGHT = 44.dp
