package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import dev.sebastiano.ciacola.ui.RovingFocusState
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.rovingFocusGroup
import dev.sebastiano.ciacola.ui.rovingFocusItem
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import org.jetbrains.jewel.foundation.shortcut.JewelAction

/**
 * The App Bar's controls that take part in its keyboard groups, with the name a screen reader reads
 * for the highlighted one. The left group is the deck switcher, Overview and the breadcrumb; the
 * right group is the actions. The `Edit | Review | Present` switch between them is a Tab stop of
 * its own.
 */
internal enum class AppBarItem(val label: String) {
    DeckSwitcher("Switch deck"),
    Overview("Show Overview"),
    Breadcrumb("Jump to slide"),
    Undo("Undo"),
    Redo("Redo"),
    Theme("Deck theme"),
    Insert("Insert"),
    Issues("Issues"),
    InsightsOptions("Insights options"),
    Agent("Agent status"),
    Timeline("Timeline tracks"),
    Presenter("Presenter View"),
    Inspector("Inspector"),
    More("More actions"),
}

/**
 * The App Bar's two roving focus groups (#240). Like IntelliJ's main toolbar, the bar has a left,
 * a center and a right part, and each part is one Tab stop. Inside a group, the arrow keys, `Home`
 * and `End` move a highlight between the controls, and `Enter` or `Space` runs the highlighted one.
 *
 * The controls inside a group are not focusable. A control that opens a popup reads its open
 * requests with [AppBarOpenRequests]: the group asks for the popup, and the popup takes the keyboard
 * as it does after a click.
 */
@Stable
internal class AppBarRoving {
    val left = RovingFocusState()
    val right = RovingFocusState()

    /** The left group's items. The bar sets them while composing, before its controls read them. */
    var leftItems: List<AppBarItem> by mutableStateOf(emptyList())
        internal set

    /** The right group's items, set like [leftItems]. */
    var rightItems: List<AppBarItem> by mutableStateOf(emptyList())
        internal set

    private val openRequests = mutableStateMapOf<AppBarItem, Int>()

    fun openRequests(item: AppBarItem): Int = openRequests[item] ?: 0

    fun requestOpen(item: AppBarItem) {
        openRequests[item] = openRequests(item) + 1
    }

    fun stateFor(item: AppBarItem): RovingFocusState = if (item in LeftItems) left else right

    fun indexOf(item: AppBarItem): Int = (if (item in LeftItems) leftItems else rightItems).indexOf(item)

    /** Moves the highlight to [item], so a click and the keyboard agree on the current control. */
    fun highlight(item: AppBarItem) {
        val index = indexOf(item)
        if (index >= 0) stateFor(item).current = index
    }

    private companion object {
        val LeftItems = setOf(AppBarItem.DeckSwitcher, AppBarItem.Overview, AppBarItem.Breadcrumb)
    }
}

/** The App Bar's roving groups, or `null` outside the App Bar (a control then stays a Tab stop of its own). */
internal val LocalAppBarRoving = compositionLocalOf<AppBarRoving?> { null }

/**
 * Marks this control as [item] of the App Bar's roving groups: not a Tab stop, and ringed while its
 * group has focus and highlights it. Outside the App Bar it changes nothing.
 */
@Composable
internal fun Modifier.appBarItem(item: AppBarItem?): Modifier {
    val roving = LocalAppBarRoving.current ?: return this
    if (item == null) return this
    return rovingFocusItem(roving.stateFor(item), roving.indexOf(item), rememberAccessibleFocusRingColor())
}

/** Whether a control for [item] is a Tab stop of its own: only outside the App Bar's roving groups. */
@Composable
internal fun appBarItemFocusable(item: AppBarItem?): Boolean = item == null || LocalAppBarRoving.current == null

/**
 * Calls [onOpen] each time the App Bar's group asks [item] to open its popup. A control that
 * leaves the bar and comes back does not repeat an old request.
 */
@Composable
internal fun AppBarOpenRequests(item: AppBarItem, onOpen: () -> Unit) {
    val roving = LocalAppBarRoving.current ?: return
    val requests = roving.openRequests(item)
    val seen = remember(roving) { mutableIntStateOf(requests) }
    val open by rememberUpdatedState(onOpen)
    LaunchedEffect(requests) {
        if (requests != seen.intValue) {
            seen.intValue = requests
            open()
        }
    }
}

/** The left group's controls, in display order. */
internal fun appBarLeftItems(hasDeckSwitcher: Boolean, hasOverview: Boolean, hasBreadcrumbButton: Boolean): List<AppBarItem> =
    buildList {
        if (hasDeckSwitcher) add(AppBarItem.DeckSwitcher)
        if (hasOverview) add(AppBarItem.Overview)
        if (hasBreadcrumbButton) add(AppBarItem.Breadcrumb)
    }

/**
 * The right group's controls, in display order: the [slots] still on the bar (not [hidden] in `⋯`),
 * with the Issues entry as two controls (the badge and its Insights options), then `⋯`. The save
 * state is not a control, so it is not an item.
 */
internal fun appBarRightItems(slots: List<AppBarSlot>, hidden: Set<AppBarSlot>, hasAgent: Boolean): List<AppBarItem> =
    buildList {
        for (slot in slots) {
            if (slot in hidden) continue
            when (slot) {
                AppBarSlot.SaveState -> Unit
                AppBarSlot.Undo -> add(AppBarItem.Undo)
                AppBarSlot.Redo -> add(AppBarItem.Redo)
                AppBarSlot.Theme -> add(AppBarItem.Theme)
                AppBarSlot.Insert -> add(AppBarItem.Insert)
                AppBarSlot.Issues -> {
                    add(AppBarItem.Issues)
                    add(AppBarItem.InsightsOptions)
                }
                AppBarSlot.Agent -> if (hasAgent) add(AppBarItem.Agent)
                AppBarSlot.Timeline -> add(AppBarItem.Timeline)
                AppBarSlot.Presenter -> add(AppBarItem.Presenter)
                AppBarSlot.Inspector -> add(AppBarItem.Inspector)
            }
        }
        add(AppBarItem.More)
    }

/**
 * Whether [item] can run now. The arrows skip a disabled item. A deck with nothing to show disables
 * the items whose command needs a slide ([StudioNoUsableDeck.allows]).
 */
internal fun appBarItemEnabled(item: AppBarItem, model: StudioAppBarModel, actions: StudioAppBarActions): Boolean = when (item) {
    AppBarItem.Undo -> model.canUndo && model.noUsableDeck.allows(StudioActions.Undo)
    AppBarItem.Redo -> model.canRedo && model.noUsableDeck.allows(StudioActions.Redo)
    AppBarItem.Insert -> canInsertFromAppBar(model, actions)
    else -> item.command?.let { model.noUsableDeck.allows(it) } ?: true
}

/** The command an App Bar item runs, for the no-usable-deck rule; `null` for items that need no deck. */
internal val AppBarItem.command: JewelAction?
    get() = when (this) {
        AppBarItem.Overview -> StudioActions.Overview
        AppBarItem.Breadcrumb -> StudioActions.JumpToSlide
        AppBarItem.Undo -> StudioActions.Undo
        AppBarItem.Redo -> StudioActions.Redo
        AppBarItem.Theme -> StudioActions.DeckTheme
        AppBarItem.Insert -> StudioActions.InsertSlide
        AppBarItem.Issues, AppBarItem.InsightsOptions -> StudioActions.Issues
        AppBarItem.Timeline -> StudioActions.Timeline
        AppBarItem.Presenter -> StudioActions.PresenterView
        AppBarItem.Inspector -> StudioActions.Inspector
        AppBarItem.DeckSwitcher, AppBarItem.Agent, AppBarItem.More -> null
    }

/**
 * What `Enter` or `Space` does on a highlighted [item]: the same action as a click. A control with
 * a popup opens it; the popup then has the keyboard.
 */
internal fun AppBarRoving.activate(item: AppBarItem, model: StudioAppBarModel, actions: StudioAppBarActions) {
    when (item) {
        AppBarItem.DeckSwitcher, AppBarItem.Insert, AppBarItem.InsightsOptions, AppBarItem.Agent, AppBarItem.More -> requestOpen(item)
        AppBarItem.Overview -> actions.onToggleOverview?.invoke()
        AppBarItem.Breadcrumb -> actions.onOpenQuickJump?.invoke()
        AppBarItem.Undo -> actions.onUndo()
        AppBarItem.Redo -> actions.onRedo()
        AppBarItem.Theme -> actions.onToggleTheme()
        AppBarItem.Issues -> issuesBadgeClick(model, actions)
        AppBarItem.Timeline -> actions.onToggleTimeline()
        AppBarItem.Presenter -> actions.onTogglePresenter()
        AppBarItem.Inspector -> actions.onToggleInspector()
    }
}

/** Makes this node the Tab stop of the App Bar's group of [items] held by [state]. */
internal fun Modifier.appBarGroup(
    state: RovingFocusState,
    items: List<AppBarItem>,
    name: String,
    isEnabled: (AppBarItem) -> Boolean,
    onActivate: (AppBarItem) -> Unit,
): Modifier = rovingFocusGroup(
    state = state,
    count = items.size,
    name = name,
    isItemEnabled = { items.getOrNull(it)?.let(isEnabled) == true },
    itemKeys = items,
    itemLabel = { items.getOrNull(it)?.label.orEmpty() },
) { index, _ -> items.getOrNull(index)?.let(onActivate) }
