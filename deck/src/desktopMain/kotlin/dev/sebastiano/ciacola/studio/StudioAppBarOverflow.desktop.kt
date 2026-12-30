package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import dev.sebastiano.ciacola.document.InsertElementKind
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import dev.sebastiano.ciacola.ui.DesktopClipboard
import dev.sebastiano.ciacola.ui.clipDisabledFilter
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltipContent
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import kotlin.math.ceil
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.ActionButton
import org.jetbrains.jewel.ui.component.MenuScope
import org.jetbrains.jewel.ui.component.separator
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.typography

/**
 * The App Bar's right-hand actions, in display order. When the bar runs out of room they move into
 * `⋯` in [collapseRank] order (0 first). Presenter is the last to go; the inspector toggle goes before
 * Issues and Timeline because `⋯` always lists Show / Hide Inspector anyway. Save state never
 * moves into `⋯`: it is pinned (see `AppBarOverflowRow`'s `isPinned`), so at worst it loses its
 * label, and a save warning never has to wait for room. The agent status is always pinned too:
 * whether anybody is listening must stay visible, so at worst it shrinks to its status dot.
 */
internal enum class AppBarSlot(val collapseRank: Int) {
    SaveState(0),
    Undo(3),
    Redo(2),
    Theme(1),
    Insert(5),
    Issues(8),
    Agent(1),
    Timeline(7),
    Presenter(9),
    Inspector(4),
}

/**
 * The slots that leave the bar with this one. Undo and Redo are one group: the bar never shows one
 * without the other (#515).
 */
internal val AppBarSlot.collapseGroup: Set<AppBarSlot>
    get() = when (this) {
        AppBarSlot.Undo, AppBarSlot.Redo -> UndoRedoGroup
        else -> setOf(this)
    }

private val UndoRedoGroup = setOf(AppBarSlot.Undo, AppBarSlot.Redo)

/** What the last layout pass chose: which labelled slots went icon-only, and which slots moved into `⋯`. */
@Stable
internal class AppBarOverflowState {
    var unlabelled: Set<AppBarSlot> by mutableStateOf(emptySet())
        internal set
    var hidden: Set<AppBarSlot> by mutableStateOf(emptySet())
        internal set
}

/**
 * Holds the App Bar's layout while one of its popups or menus is open, or a mouse button is down on it.
 *
 * A background deck check changes the Issues entry's width, and [AppBarOverflowRow] then gives other
 * actions their labels back or takes them away. The controls move, and an open popup would no longer
 * sit under the control that opened it. While the layout is held, [AppBarOverflowRow] keeps the forms
 * and the `⋯` contents it last chose. When the last hold ends, it lays the bar out again at once.
 * A press holds it too (see [holdAppBarLayoutWhilePressed]): a button that moves while it is pressed
 * loses its click. The holds are counted, so a press and the popup it opens can overlap.
 * A change of the bar's width (a window resize) still lays it out again, popup or not. The save state
 * and the agent status never leave the bar and keep one width in every state, so a save warning shows
 * at once without moving anything. If the kept choice ever stops fitting, the row chooses again.
 */
@Stable
internal class AppBarLayoutHold {
    private var holders by mutableIntStateOf(0)

    /** Whether a popup, a menu or a press holds the layout. A snapshot read: a layout that reads it runs again when it changes. */
    val held: Boolean
        get() = holders > 0

    fun acquire() {
        holders++
    }

    fun release() {
        holders--
    }
}

/** The App Bar's [AppBarLayoutHold], or `null` outside the App Bar. */
internal val LocalAppBarLayoutHold = staticCompositionLocalOf<AppBarLayoutHold?> { null }

/**
 * Holds the App Bar's layout while this call stays in the composition. Call it from the branch that
 * shows an App Bar popup or menu.
 */
@Composable
internal fun HoldAppBarLayout() {
    val hold = LocalAppBarLayoutHold.current ?: return
    DisposableEffect(hold) {
        hold.acquire()
        onDispose { hold.release() }
    }
}

/**
 * Keeps the value it had when the App Bar's layout became held (see [AppBarLayoutHold]) until the
 * hold ends. The Issues entry shows its counts from a held model, so a check that finishes while a
 * popup is open does not change the entry's width. Not state: [pick] is called in composition, and
 * the caller reads [AppBarLayoutHold.held] there.
 */
internal class HeldWhileOpen<T>(private var value: T) {
    fun pick(live: T, held: Boolean): T {
        if (!held) value = live
        return value
    }
}

/** The row width of [AppBarOverflowRow]'s last choice. Not state: read and written in measure. */
private class ChosenAtWidth {
    var width: Int = -1
}

/**
 * Lays out [slots] right-aligned with `⋯` ([overflow]) pinned at the end. Slots that [hasLabel] are
 * composed in both forms. Each pass measures everything once, then, while the row does not fit, drops
 * labels one slot at a time and after that leaves whole slots unplaced, both lowest
 * [AppBarSlot.collapseRank] first. [lateLabels] drop just before the first slot above rank 0 would
 * leave. A slot leaves with its whole [AppBarSlot.collapseGroup]. Nothing clips and nothing is
 * subcomposed; [state] records the choice for the `⋯` menu and for semantics. While [held] is
 * true and the row keeps its width, the row keeps its last choice (see [AppBarLayoutHold]).
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun AppBarOverflowRow(
    state: AppBarOverflowState,
    slots: List<AppBarSlot>,
    spacing: Dp,
    hasLabel: (AppBarSlot) -> Boolean,
    modifier: Modifier = Modifier,
    isPinned: (AppBarSlot) -> Boolean = { false },
    /**
     * Labelled slots that keep their label while the other labels drop. They lose it once the
     * quietest slots (collapse rank 0) have left, before any other slot leaves the bar.
     */
    lateLabels: Set<AppBarSlot> = emptySet(),
    /** Whether a popup or a press holds the layout; read in measure. */
    held: () -> Boolean = { false },
    slotContent: @Composable (slot: AppBarSlot, labelled: Boolean, visible: Boolean) -> Unit,
    overflow: @Composable () -> Unit,
) {
    val collapseOrder = remember(slots) { slots.indices.sortedBy { slots[it].collapseRank } }
    val labelledSlots = remember(slots) { slots.map(hasLabel) }
    val chosenAt = remember { ChosenAtWidth() }

    @Composable
    fun SlotForm(slot: AppBarSlot, labelled: Boolean, visible: Boolean) {
        // An unplaced form keeps its semantics and focus targets unless suppressed, so hide both
        // explicitly; `⋯` lists the slot instead.
        Row(
            modifier = if (visible) {
                Modifier
            } else {
                Modifier
                    .clearAndSetSemantics {}
                    .focusProperties {
                        canFocus = false
                        onEnter = { cancelFocusChange() }
                    }
            },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing),
        ) {
            slotContent(slot, labelled, visible)
        }
    }

    Layout(
        content = {
            slots.forEachIndexed { index, slot ->
                key(slot) {
                    val shown = slot !in state.hidden
                    val labelled = slot !in state.unlabelled
                    if (labelledSlots[index]) {
                        SlotForm(slot, labelled = true, visible = shown && labelled)
                        SlotForm(slot, labelled = false, visible = shown && !labelled)
                    } else {
                        SlotForm(slot, labelled = false, visible = shown)
                    }
                }
            }
            overflow()
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val gap = spacing.roundToPx()
        var next = 0
        val full = ArrayList<Placeable>(slots.size)
        val iconOnly = ArrayList<Placeable>(slots.size)
        for (index in slots.indices) {
            val first = measurables[next++].measure(loose)
            full += first
            iconOnly += if (labelledSlots[index]) measurables[next++].measure(loose) else first
        }
        val more = measurables[next].measure(loose)
        fun usedWidth(items: List<Placeable>, shown: BooleanArray): Int =
            items.indices.sumOf { if (shown[it]) items[it].width + gap else 0 } + more.width

        val shown = BooleanArray(slots.size) { full[it].width > 0 }
        val items = full.toMutableList()
        var keep = held() && chosenAt.width == constraints.maxWidth
        if (keep) {
            // A popup is open or a button is down: keep the forms and `⋯` contents chosen before, so nothing moves.
            for (index in slots.indices) {
                if (slots[index] in state.hidden) shown[index] = false
                if (labelledSlots[index] && slots[index] in state.unlabelled) items[index] = iconOnly[index]
            }
            // The pinned slots keep one width in every state, so the kept choice still fits. If it
            // ever does not, choose again: the row never places anything outside itself.
            if (usedWidth(items, shown) > constraints.maxWidth) {
                keep = false
                shown.indices.forEach { shown[it] = full[it].width > 0 }
                items.indices.forEach { items[it] = full[it] }
            }
        }
        if (!keep) {
            chooseForms(slots, collapseOrder, labelledSlots, lateLabels, isPinned, iconOnly, items, shown) { usedWidth(items, shown) <= constraints.maxWidth }
            chosenAt.width = constraints.maxWidth
            val hidden = slots.filterIndexed { index, _ -> !shown[index] && full[index].width > 0 }.toSet()
            val unlabelled = slots.filterIndexed { index, _ -> labelledSlots[index] && items[index] === iconOnly[index] }.toSet()
            if (state.unlabelled != unlabelled) state.unlabelled = unlabelled
            if (state.hidden != hidden) state.hidden = hidden
        }

        val used = usedWidth(items, shown)
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else used
        val height = maxOf(more.height, items.maxOfOrNull { it.height } ?: 0).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            var x = width - used
            items.forEachIndexed { index, placeable ->
                if (!shown[index]) return@forEachIndexed
                placeable.placeRelative(x, (height - placeable.height) / 2)
                x += placeable.width + gap
            }
            more.placeRelative(x, (height - more.height) / 2)
        }
    }
}

/**
 * Drops labels, then whole slots, lowest [AppBarSlot.collapseRank] first, until [fits]. Writes the
 * choice into [items] (a slot's full or [iconOnly] form) and [shown].
 */
private fun chooseForms(
    slots: List<AppBarSlot>,
    collapseOrder: List<Int>,
    labelledSlots: List<Boolean>,
    lateLabels: Set<AppBarSlot>,
    isPinned: (AppBarSlot) -> Boolean,
    iconOnly: List<Placeable>,
    items: MutableList<Placeable>,
    shown: BooleanArray,
    fits: () -> Boolean,
) {
    for (index in collapseOrder) {
        if (fits()) break
        if (labelledSlots[index] && slots[index] !in lateLabels) items[index] = iconOnly[index]
    }
    var lateLabelsDropped = false
    for (index in collapseOrder) {
        if (fits()) break
        if (isPinned(slots[index]) || !shown[index]) continue
        if (!lateLabelsDropped && slots[index].collapseRank > 0) {
            lateLabelsDropped = true
            for (late in slots.indices) {
                if (labelledSlots[late] && slots[late] in lateLabels) items[late] = iconOnly[late]
            }
            if (fits()) break
        }
        val group = slots[index].collapseGroup
        for (other in slots.indices) {
            if (slots[other] in group && !isPinned(slots[other])) shown[other] = false
        }
    }
}

/** [breadcrumb] without its trailing ` · Build Step N of M` segment, the first part to go when space runs out. */
internal fun breadcrumbWithoutBuild(breadcrumb: String): String =
    breadcrumb.replace(Regex(""" · Build Step \d+ of \d+$"""), "")

/**
 * The App Bar breadcrumb: a Jewel [ActionButton] that opens Quick Jump when [onOpenQuickJump] is set.
 * When the full text does not fit it drops the build segment first, then ellipsizes.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AppBarBreadcrumb(
    text: String,
    onOpenQuickJump: (() -> Unit)?,
    modifier: Modifier = Modifier,
    /** Why Quick Jump is disabled (a deck with no slide to jump to), or `null` when it is enabled. */
    disabledReason: String? = null,
) {
    val short = remember(text) { breadcrumbWithoutBuild(text) }
    if (onOpenQuickJump == null) {
        BreadcrumbText(text, short, modifier.testTag("ciacola-app-bar-breadcrumb"))
        return
    }
    val roving = LocalAppBarRoving.current
    ActionButton(
        onClick = {
            roving?.highlight(AppBarItem.Breadcrumb)
            onOpenQuickJump()
        },
        enabled = disabledReason == null,
        tooltip = { ShortcutTooltipContent("Jump to Slide…", StudioKeymap.Default.shortcutText(StudioActions.JumpToSlide), disabledReason) },
        focusable = appBarItemFocusable(AppBarItem.Breadcrumb),
        modifier = modifier.appBarItem(AppBarItem.Breadcrumb).testTag("ciacola-app-bar-breadcrumb").clipDisabledFilter(),
    ) {
        BreadcrumbText(text, short)
    }
}

/**
 * The parts of a breadcrumb [short] (one without its build segment) that has a slide title:
 * `Slide 1 of 5 · “`, the title, and the closing `”`. `null` when it has no title.
 */
internal fun breadcrumbTitleParts(short: String): Triple<String, String, String>? {
    val open = short.indexOf(" · \u201C")
    val close = short.lastIndexOf('\u201D')
    if (open < 0 || close <= open + 3) return null
    return Triple(short.substring(0, open + 4), short.substring(open + 4, close), short.substring(close))
}

/** Which form of the breadcrumb [BreadcrumbText] draws. */
internal enum class BreadcrumbForm { Full, Short, CutTitle, SlideOnly }

/**
 * Picks the breadcrumb form for [maxWidth]: the full text, then the text without its build segment,
 * then the title cut inside its quote marks when the quotes ([quotesWidth], `null` without a title)
 * and at least [minimalTitleWidth] (one letter and an ellipsis) fit, else the slide position alone.
 */
internal fun breadcrumbForm(maxWidth: Int, fullWidth: Int, shortWidth: Int, quotesWidth: Int?, minimalTitleWidth: Int): BreadcrumbForm = when {
    fullWidth <= maxWidth -> BreadcrumbForm.Full
    shortWidth <= maxWidth -> BreadcrumbForm.Short
    quotesWidth != null && maxWidth - quotesWidth >= minimalTitleWidth -> BreadcrumbForm.CutTitle
    else -> BreadcrumbForm.SlideOnly
}

/**
 * Shows [full] when it fits on one line, then [short]. When [short] does not fit either, the title is
 * cut by width inside its quote marks (`Slide 1 of 5 · “A long ti…”`), and when not even one letter
 * of it fits, only `Slide 1 of 5` shows: never a lone quote mark (#515). Only the chosen form is placed.
 */
@Composable
private fun BreadcrumbText(full: String, short: String, modifier: Modifier = Modifier) {
    val style = JewelTheme.typography.regular
    val color = JewelTheme.globalColors.text.info
    val parts = remember(short) { breadcrumbTitleParts(short) }
    // Where the cut title's text ends. An ellipsized Text is as wide as the room it was given, and
    // the cut falls on a whole glyph, so the visible text can end short of that width.
    val titleEnd = remember { CutTitleEnd() }
    Layout(
        content = {
            Text(full, style = style, color = color, maxLines = 1, softWrap = false)
            Text(short, style = style, color = color, maxLines = 1, softWrap = false)
            if (parts != null) {
                val (prefix, title, suffix) = parts
                Text(prefix, style = style, color = color, maxLines = 1, softWrap = false)
                Text(
                    title,
                    style = style,
                    color = color,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = {
                        titleEnd.right = it.getLineRight(0)
                        titleEnd.ellipsized = it.isLineEllipsized(0)
                    },
                )
                Text(suffix, style = style, color = color, maxLines = 1, softWrap = false)
                Text(title.take(1) + "\u2026", style = style, maxLines = 1, softWrap = false)
                Text(prefix.removeSuffix(" · \u201C"), style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("\u2026", style = style, maxLines = 1, softWrap = false)
            } else {
                Text(short, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        // Whichever form is drawn, assistive tech and tests read the full breadcrumb once.
        modifier = modifier.clearAndSetSemantics { text = AnnotatedString(full) },
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0)
        val unbounded = loose.copy(maxWidth = Constraints.Infinity)
        val maxWidth = constraints.maxWidth
        fun single(placeable: Placeable) = layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }

        val fullPlaceable = measurables[0].measure(unbounded)
        val shortPlaceable = measurables[1].measure(unbounded)
        val prefix = if (parts != null) measurables[2].measure(unbounded) else null
        val suffix = if (parts != null) measurables[4].measure(unbounded) else null
        val form = breadcrumbForm(
            maxWidth = maxWidth,
            fullWidth = fullPlaceable.width,
            shortWidth = shortPlaceable.width,
            quotesWidth = if (prefix != null && suffix != null) prefix.width + suffix.width else null,
            minimalTitleWidth = if (parts != null) measurables[5].measure(unbounded).width else 0,
        )
        when (form) {
            BreadcrumbForm.Full -> return@Layout single(fullPlaceable)
            BreadcrumbForm.Short -> return@Layout single(shortPlaceable)
            BreadcrumbForm.SlideOnly -> return@Layout single(measurables[if (parts != null) 6 else 2].measure(loose))
            BreadcrumbForm.CutTitle -> Unit
        }
        val open = checkNotNull(prefix)
        val close = checkNotNull(suffix)
        val title = measurables[3].measure(loose.copy(maxWidth = maxWidth - open.width - close.width))
        // The closing quote follows the ellipsis directly, with no gap.
        val ellipsisWidth = if (titleEnd.ellipsized) measurables[7].measure(unbounded).width else 0
        val titleWidth = cutTitleVisibleWidth(title.width, titleEnd.right, ellipsisWidth)
        val height = maxOf(open.height, title.height, close.height)
        layout(open.width + titleWidth + close.width, height) {
            open.placeRelative(0, 0)
            title.placeRelative(open.width, 0)
            close.placeRelative(open.width + titleWidth, 0)
        }
    }
}

/**
 * The end of the cut breadcrumb title's line and whether an ellipsis follows it, written when its
 * text is laid out. Not state: read in the same measure pass.
 */
private class CutTitleEnd {
    var right: Float = Float.NaN
    var ellipsized: Boolean = false
}

/**
 * How much of a cut title's [measuredWidth] its text uses: up to [lineRight], the end of its one
 * line's text, plus the [ellipsisWidth] drawn after it, rounded up. An unknown line end keeps the
 * measured width.
 */
internal fun cutTitleVisibleWidth(measuredWidth: Int, lineRight: Float, ellipsisWidth: Int): Int =
    if (lineRight.isNaN()) measuredWidth else (ceil(lineRight).toInt() + ellipsisWidth).coerceIn(0, measuredWidth)

/**
 * `⋯` entries for the right-hand actions [AppBarOverflowRow] had no room for, in bar order, followed by
 * a separator. [onDone] closes the menu before an entry runs.
 */
internal fun MenuScope.hiddenSlotItems(
    hidden: Set<AppBarSlot>,
    model: StudioAppBarModel,
    actions: StudioAppBarActions,
    onDone: () -> Unit,
) {
    if (hidden.isEmpty()) return
    val keymap = StudioKeymap.Default
    fun item(
        slot: AppBarSlot,
        title: String,
        selected: Boolean = false,
        enabled: Boolean = true,
        shortcut: String? = null,
        onClick: () -> Unit,
    ) = selectableItem(
        selected = selected,
        enabled = enabled,
        keybinding = shortcut?.let { setOf(it) },
        onClick = {
            onDone()
            onClick()
        },
    ) {
        Text(title, style = JewelTheme.typography.regular, modifier = Modifier.testTag("ciacola-overflow-${slot.name.lowercase()}"))
    }
    for (slot in AppBarSlot.entries) {
        if (slot !in hidden) continue
        when (slot) {
            // Save state never moves into `⋯`: it stays on the bar as an icon, or leaves it when there is nothing to report.
            AppBarSlot.SaveState -> Unit
            // Always pinned (see AppBarSlot): it never moves into `⋯`.
            AppBarSlot.Agent -> Unit
            AppBarSlot.Undo -> item(slot, model.undoTitle, enabled = appBarItemEnabled(AppBarItem.Undo, model, actions), shortcut = keymap.shortcutText(StudioActions.Undo), onClick = actions.onUndo)
            AppBarSlot.Redo -> item(slot, model.redoTitle, enabled = appBarItemEnabled(AppBarItem.Redo, model, actions), shortcut = keymap.shortcutText(StudioActions.Redo), onClick = actions.onRedo)
            AppBarSlot.Theme -> item(
                slot,
                "Deck Theme…",
                selected = model.themeOpen,
                enabled = model.noUsableDeck.allows(StudioActions.DeckTheme),
                shortcut = keymap.shortcutText(StudioActions.DeckTheme),
                onClick = actions.onToggleTheme,
            )
            AppBarSlot.Insert -> {
                val canInsert = canInsertFromAppBar(model, actions)
                val canInsertContent = canInsertContentFromAppBar(model, actions)
                submenu(
                    enabled = canInsert,
                    submenu = {
                        selectableItem(
                            selected = false,
                            enabled = canInsertContent,
                            onClick = {
                                onDone()
                                actions.onInsertElement?.invoke(InsertElementKind.Text)
                            },
                        ) { Text("Text", style = JewelTheme.typography.regular, modifier = Modifier.testTag("ciacola-overflow-insert-text")) }
                        selectableItem(
                            selected = false,
                            enabled = canInsertContent,
                            onClick = {
                                onDone()
                                actions.onInsertElement?.invoke(InsertElementKind.Shape)
                            },
                        ) { Text("Shape", style = JewelTheme.typography.regular, modifier = Modifier.testTag("ciacola-overflow-insert-shape")) }
                        selectableItem(
                            selected = false,
                            enabled = canInsertContent,
                            onClick = {
                                onDone()
                                actions.onInsertElement?.invoke(InsertElementKind.Image)
                            },
                        ) { Text("Image\u2026", style = JewelTheme.typography.regular, modifier = Modifier.testTag("ciacola-overflow-insert-image")) }
                        separator()
                        selectableItem(
                            selected = false,
                            enabled = canInsert && actions.onInsertSlide != null,
                            onClick = {
                                onDone()
                                actions.onInsertSlide?.invoke()
                            },
                        ) { Text("Slide", style = JewelTheme.typography.regular, modifier = Modifier.testTag("ciacola-overflow-insert-slide")) }
                    },
                ) {
                    Text(
                        text = "Insert",
                        style = JewelTheme.typography.regular,
                        modifier = Modifier.testTag("ciacola-overflow-insert"),
                    )
                }
            }
            AppBarSlot.Issues -> {
                val issuesAvailable = model.noUsableDeck.allows(StudioActions.Issues)
                item(
                    slot,
                    if (model.issuesOpen) "Hide Issues" else "Show Issues",
                    enabled = issuesAvailable,
                    shortcut = keymap.shortcutText(StudioActions.Issues),
                    onClick = actions.onToggleIssues,
                )
                // The Issues entry's Insights options, so they stay reachable when the entry is in `⋯`.
                submenu(
                    enabled = issuesAvailable && actions.onSelectInsightsLevel != null,
                    submenu = {
                        for (level in InsightsLevel.entries) {
                            selectableItem(
                                selected = model.insightsLevel == level,
                                onClick = {
                                    onDone()
                                    actions.onSelectInsightsLevel?.invoke(level)
                                },
                            ) {
                                Text(
                                    insightsLevelLabel(level),
                                    style = JewelTheme.typography.regular,
                                    modifier = Modifier.testTag("ciacola-overflow-insights-level-${level.name.lowercase()}"),
                                )
                            }
                        }
                    },
                ) {
                    Text("Insights Level", style = JewelTheme.typography.regular, modifier = Modifier.testTag("ciacola-overflow-insights-level"))
                }
                selectableItem(selected = false, enabled = issuesAvailable && actions.onCheckDeckInsights != null && !model.isCheckingInsights, onClick = {
                    onDone()
                    actions.onCheckDeckInsights?.invoke()
                }) { Text("Check Deck", style = JewelTheme.typography.regular, modifier = Modifier.testTag("ciacola-overflow-check-deck")) }
                selectableItem(selected = false, enabled = issuesAvailable && actions.onOpenInsightsSettings != null, onClick = {
                    onDone()
                    actions.onOpenInsightsSettings?.invoke()
                }) { Text("Insights Settings…", style = JewelTheme.typography.regular, modifier = Modifier.testTag("ciacola-overflow-insights-settings")) }
            }
            AppBarSlot.Timeline -> item(
                slot,
                if (model.timelineOpen) "Collapse Timeline Tracks" else "Expand Timeline Tracks",
                enabled = model.noUsableDeck.allows(StudioActions.Timeline),
                shortcut = keymap.shortcutText(StudioActions.Timeline),
                onClick = actions.onToggleTimeline,
            )
            AppBarSlot.Presenter -> item(
                slot,
                if (model.presenterOpen) "Close Presenter View" else "Open Presenter View",
                enabled = model.noUsableDeck.allows(StudioActions.PresenterView),
                shortcut = keymap.shortcutText(StudioActions.PresenterView),
                onClick = actions.onTogglePresenter,
            )
            // The inspector entry below the separator is always present, so the slot adds nothing here.
            AppBarSlot.Inspector -> Unit
        }
    }
    separator()
}

/**
 * Sources for the `⋯ ▸ Developer` submenu: tools for people who drive Studio with an agent or work
 * on it, kept out of the author's panels (#180). The Design tab shows no raw ids.
 */
class StudioDeveloperActions(
    /** The selected element's `slideId/nodeId` reference, or `null` when no element is selected. Read when the menu opens. */
    val elementReference: () -> String?,
    val copyText: (String) -> Unit = { DesktopClipboard.copyText(it) },
)

/** The `Developer` submenu at the end of `⋯`. [onDone] closes the menu before an entry runs. */
internal fun MenuScope.developerSubmenu(actions: StudioDeveloperActions, onDone: () -> Unit) {
    val reference = actions.elementReference()
    submenu(
        submenu = {
            selectableItem(
                selected = false,
                enabled = reference != null,
                onClick = {
                    onDone()
                    reference?.let(actions.copyText)
                },
            ) {
                Text(
                    "Copy Element Reference",
                    style = JewelTheme.typography.regular,
                    modifier = Modifier.testTag("ciacola-overflow-developer-copy-element-reference"),
                )
            }
        },
    ) {
        Text("Developer", style = JewelTheme.typography.regular, modifier = Modifier.testTag("ciacola-overflow-developer"))
    }
}
