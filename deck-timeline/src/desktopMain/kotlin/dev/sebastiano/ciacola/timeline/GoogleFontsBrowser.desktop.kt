@file:OptIn(ExperimentalComposeUiApi::class)

package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import dev.bnorm.storyboard.easel.isEnterKey
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontCategory
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontFamily
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsException
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsPickerSource
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsProgress
import dev.sebastiano.ciacola.core.fonts.google.PreparedGoogleFontFamily
import dev.sebastiano.ciacola.ui.FocusPopupWindowOnOpen
import dev.sebastiano.ciacola.ui.GoogleFontPreviewRow
import dev.sebastiano.ciacola.ui.LocalGoogleFontPreviews
import dev.sebastiano.ciacola.ui.NoTouchSelectionHandles
import dev.sebastiano.ciacola.ui.RefocusClearedSearch
import dev.sebastiano.ciacola.ui.rememberGoogleFontsOffline
import dev.sebastiano.ciacola.ui.shortcut.EscapeHoldLatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.HorizontalProgressBar
import org.jetbrains.jewel.ui.component.InlineErrorBanner
import org.jetbrains.jewel.ui.component.InlineWarningBanner
import org.jetbrains.jewel.ui.component.ListItemState
import org.jetbrains.jewel.ui.component.PopupContainer
import org.jetbrains.jewel.ui.component.SearchTextField
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.rememberSearchTextFieldState
import org.jetbrains.jewel.ui.theme.simpleListItemStyle

/** What the Google Fonts search popup is doing with the family the author picked. */
@Immutable
internal sealed interface GoogleFontsBrowserStatus {
    /** Nothing picked yet, or the last pick was cancelled. */
    data object Idle : GoogleFontsBrowserStatus

    /** [family] is downloading or being copied into the deck; [progress] is `null` until the first file. */
    data class Adding(val family: String, val progress: GoogleFontsProgress?) : GoogleFontsBrowserStatus

    /** Adding [family] failed with [message]. [offline] is true when the computer has no network. */
    data class Failed(val family: GoogleFontFamily, val message: String, val offline: Boolean) : GoogleFontsBrowserStatus
}

/** The most families the popup lists at once: enough to browse, few enough to stay quick. */
internal const val GOOGLE_FONTS_RESULT_LIMIT = 60

/** The line under a family's name: its first category, and whether adding it needs a download. */
internal fun googleFontCaption(family: GoogleFontFamily, downloaded: Boolean): String {
    val category = when (family.categories.firstOrNull()) {
        GoogleFontCategory.SansSerif -> "Sans serif"
        GoogleFontCategory.Serif -> "Serif"
        GoogleFontCategory.Display -> "Display"
        GoogleFontCategory.Handwriting -> "Handwriting"
        GoogleFontCategory.Monospace -> "Monospace"
        null -> null
    }
    return listOfNotNull(category, if (downloaded) "Downloaded" else null).joinToString(" · ")
}

/** The progress line while [status] adds a family. */
internal fun googleFontsProgressText(status: GoogleFontsBrowserStatus.Adding): String {
    val progress = status.progress
    return if (progress == null || progress.total <= 0) {
        "Adding ${status.family}…"
    } else {
        "Downloading ${status.family}: ${progress.done} of ${progress.total} files"
    }
}

/**
 * A search of the Google Fonts catalog, in a popup anchored to the font picker that opens it.
 * The catalog is offline, so the search works with no network; only picking a family that is not
 * downloaded yet needs the network.
 *
 * Picking a family downloads it when needed and copies it into the deck, off the UI thread, while
 * the popup shows the progress. Then [onAdd] commits it on the UI thread and the popup closes.
 * Closing the popup first stops the download and removes any copied files. A failure stays in the
 * popup with Try again. With no network, families that need a download are disabled until it is back.
 *
 * Keys: typing filters, `↑`/`↓` move the active row, Enter picks it once the list
 * shows the matches of the typed text. The first Esc clears the
 * search, the next closes the popup on its key-up (#513).
 */
@Composable
internal fun GoogleFontsBrowserPopup(
    source: GoogleFontsPickerSource,
    declaredFamilies: List<String>,
    tagPrefix: String,
    onAdd: (PreparedGoogleFontFamily) -> Unit,
    onDismiss: () -> Unit,
) {
    val searchState = rememberSearchTextFieldState(rememberTextFieldState())
    val query = searchState.textFieldState.text.toString()
    var results by remember { mutableStateOf<List<GoogleFontFamily>?>(null) }
    // The search that [results] answers: until a new one is done, the list still shows the ones before.
    var resultsQuery by remember { mutableStateOf<String?>(null) }
    var downloaded by remember { mutableStateOf(emptySet<String>()) }
    var status by remember { mutableStateOf<GoogleFontsBrowserStatus>(GoogleFontsBrowserStatus.Idle) }
    val failure = status as? GoogleFontsBrowserStatus.Failed
    val offline = rememberGoogleFontsOffline(source, failure, failedOffline = failure?.offline == true)
    var activeIndex by remember { mutableStateOf(0) }
    var job by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val searchFocus = remember { FocusRequester() }
    val escapeLatch = remember { EscapeHoldLatch() }
    val currentOnAdd by rememberUpdatedState(onAdd)
    val currentOnDismiss by rememberUpdatedState(onDismiss)

    // The first preview should not wait for the HTTP client, so it is built now, off the UI thread.
    LaunchedEffect(source) { withContext(Dispatchers.IO) { source.previews?.warmUp() } }
    LaunchedEffect(source, query, declaredFamilies) {
        // The first search loads the catalog, so it runs off the UI thread.
        val found = withContext(Dispatchers.Default) { source.search(query, declaredFamilies, GOOGLE_FONTS_RESULT_LIMIT) }
        results = found
        resultsQuery = query
        activeIndex = 0
        listState.scrollToItem(0)
        downloaded = withContext(Dispatchers.IO) { found.filter { source.isDownloaded(it) }.map { it.slug }.toSet() }
    }

    RefocusClearedSearch(query, searchFocus)

    val families = results.orEmpty()
    val adding = status is GoogleFontsBrowserStatus.Adding
    fun canPick(family: GoogleFontFamily) = !adding && (!offline || family.slug in downloaded)

    fun pick(family: GoogleFontFamily) {
        if (!canPick(family)) return
        status = GoogleFontsBrowserStatus.Adding(family.family, null)
        job = scope.launch {
            var prepared: PreparedGoogleFontFamily? = null
            var added = false
            try {
                // An interrupt stops a download when the popup closes.
                runInterruptible(Dispatchers.IO) {
                    source.prepare(family) { progress -> status = GoogleFontsBrowserStatus.Adding(family.family, progress) }
                        .also { prepared = it }
                }
                currentOnAdd(checkNotNull(prepared))
                added = true
                status = GoogleFontsBrowserStatus.Idle
                currentOnDismiss()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val nowOffline = withContext(Dispatchers.IO) { source.isOffline() }
                val message = when {
                    nowOffline -> "This computer is offline. Connect to the internet and try again."
                    error is GoogleFontsException -> error.message ?: "The font could not be added."
                    else -> error.message ?: error.javaClass.simpleName
                }
                status = GoogleFontsBrowserStatus.Failed(family, message, nowOffline)
            } finally {
                if (!added) prepared?.discard()
            }
        }
    }

    fun move(step: Int) {
        val enabled = families.indices.filter { canPick(families[it]) }
        if (enabled.isEmpty()) return
        val next = if (step > 0) enabled.firstOrNull { it > activeIndex } ?: enabled.last() else enabled.lastOrNull { it < activeIndex } ?: enabled.first()
        activeIndex = next
        scope.launch {
            val info = listState.layoutInfo
            val shown = info.visibleItemsInfo.firstOrNull { it.index == next }
            if (shown == null || shown.offset < info.viewportStartOffset || shown.offset + shown.size > info.viewportEndOffset) {
                listState.scrollToItem((next - 1).coerceAtLeast(0))
            }
        }
    }

    fun onKey(ev: KeyEvent): Boolean {
        if (escapeLatch.isHeldRepeat(ev)) return true
        if (ev.type != KeyEventType.KeyDown) return false
        return when {
            ev.key == Key.DirectionDown -> { move(1); true }
            ev.key == Key.DirectionUp -> { move(-1); true }
            ev.key == Key.Escape -> {
                if (query.isNotEmpty()) {
                    searchState.textFieldState.clearText()
                    escapeLatch.latch()
                } else {
                    escapeLatch.latch(onRelease = { currentOnDismiss() })
                }
                true
            }
            ev.key.isEnterKey() -> {
                // The typed text can be newer than this composition, so it is read from the field.
                if (resultsQuery == searchState.textFieldState.text.toString()) results?.getOrNull(activeIndex)?.let(::pick)
                true
            }
            else -> false
        }
    }

    PopupContainer(
        onDismissRequest = { onDismiss() },
        horizontalAlignment = Alignment.Start,
        popupProperties = PopupProperties(focusable = true, dismissOnBackPress = true, dismissOnClickOutside = true),
        modifier = Modifier.width(BROWSER_WIDTH).testTag("$tagPrefix-popup"),
    ) {
        FocusPopupWindowOnOpen(onFirstFocus = { runCatching { searchFocus.requestFocus() } }) {
            Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                NoTouchSelectionHandles {
                    SearchTextField(
                        state = searchState,
                        placeholder = { Text("Search Google Fonts", style = studioLabelStyle()) },
                        undecorated = false,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(searchFocus)
                            .onPreviewKeyEvent(::onKey)
                            .studioTextInputFocus()
                            .testTag("$tagPrefix-search"),
                    )
                }
                GoogleFontsStatus(status, offline, tagPrefix, onRetry = ::pick)
                when {
                    results == null -> InfoLine("Loading the Google Fonts catalog…", "$tagPrefix-loading")
                    families.isEmpty() -> InfoLine("No Google Fonts family matches “$query”.", "$tagPrefix-no-results")
                    else -> LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxWidth().heightIn(max = LIST_MAX_HEIGHT).testTag("$tagPrefix-list"),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        items(families, key = { it.slug }) { family ->
                            val index = families.indexOf(family)
                            val isDownloaded = family.slug in downloaded
                            CompositionLocalProvider(LocalGoogleFontPreviews provides source.previews) {
                                GoogleFontRow(
                                    family = family,
                                    caption = googleFontCaption(family, isDownloaded),
                                    disabledReason = if (offline && !isDownloaded) "Needs a download" else null,
                                    enabled = canPick(family),
                                    isActive = index == activeIndex,
                                    tag = "$tagPrefix-family-${family.slug}",
                                    onPoint = { activeIndex = index },
                                    onClick = { pick(family) },
                                )
                            }
                        }
                    }
                }
                val footnote = if (families.size >= GOOGLE_FONTS_RESULT_LIMIT) {
                    "Showing the $GOOGLE_FONTS_RESULT_LIMIT most popular matches. A family you add is copied into the deck with its license."
                } else {
                    "A family you add is copied into the deck with its license."
                }
                Text(footnote, style = studioCaptionStyle(), color = JewelTheme.globalColors.text.info)
            }
        }
    }
}

/** The offline, progress or failure state above the list; nothing when the popup is idle and online. */
@Composable
private fun GoogleFontsStatus(
    status: GoogleFontsBrowserStatus,
    offline: Boolean,
    tagPrefix: String,
    onRetry: (GoogleFontFamily) -> Unit,
) {
    when (status) {
        is GoogleFontsBrowserStatus.Adding -> Column(
            modifier = Modifier.fillMaxWidth().testTag("$tagPrefix-progress"),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(googleFontsProgressText(status), style = studioLabelStyle())
            val progress = status.progress
            HorizontalProgressBar(
                progress = if (progress == null || progress.total <= 0) 0f else progress.done.toFloat() / progress.total,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        is GoogleFontsBrowserStatus.Failed -> InlineErrorBanner(
            text = status.message,
            title = "Could not add ${status.family.family}",
            textStyle = studioLabelStyle(),
            modifier = Modifier.fillMaxWidth().testTag("$tagPrefix-failed"),
            linkActions = if (offline) null else ({ action("Try again", onClick = { onRetry(status.family) }) }),
        )
        GoogleFontsBrowserStatus.Idle -> if (offline) {
            InlineWarningBanner(
                text = "This computer is offline. You can add only the families that Studio already downloaded.",
                textStyle = studioLabelStyle(),
                modifier = Modifier.fillMaxWidth().testTag("$tagPrefix-offline"),
            )
        }
    }
}

@Composable
private fun InfoLine(text: String, tag: String) {
    Text(
        text,
        style = studioLabelStyle(),
        color = JewelTheme.globalColors.text.info,
        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp).testTag(tag),
    )
}

/** One family: its name (drawn in its own font when a preview exists) and its caption, or why it cannot be picked. The active row is highlighted. */
@Composable
private fun GoogleFontRow(
    family: GoogleFontFamily,
    caption: String,
    disabledReason: String?,
    enabled: Boolean,
    isActive: Boolean,
    tag: String,
    onPoint: () -> Unit,
    onClick: () -> Unit,
) {
    val listStyle = JewelTheme.simpleListItemStyle
    val highlighted = isActive && enabled
    val state = ListItemState(isSelected = highlighted, isActive = highlighted)
    val shape = RoundedCornerShape(listStyle.metrics.selectionBackgroundCornerSize)
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(listStyle.colors.backgroundFor(state).value, shape)
            // The search field keeps the keyboard, so Esc, the arrows and Enter still work after a click.
            .focusProperties { canFocus = false }
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick)
            .onPointerEvent(PointerEventType.Move) { onPoint() }
            .semantics {
                selected = highlighted
                contentDescription = disabledReason?.let { "${family.family}, $it" } ?: family.family
                if (!enabled) disabled()
            }
            .padding(horizontal = 6.dp, vertical = 4.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            // The name in its own font when a preview is cached or can be fetched; plain text otherwise.
            GoogleFontPreviewRow(
                family,
                textStyle = studioLabelStyle(),
                color = if (enabled) Color.Unspecified else JewelTheme.globalColors.text.disabled,
            )
            val secondary = disabledReason ?: caption
            if (secondary.isNotEmpty()) {
                Text(secondary, style = studioCaptionStyle(), color = JewelTheme.globalColors.text.info, maxLines = 1)
            }
        }
    }
}

private val BROWSER_WIDTH = 320.dp
private val LIST_MAX_HEIGHT = 320.dp
