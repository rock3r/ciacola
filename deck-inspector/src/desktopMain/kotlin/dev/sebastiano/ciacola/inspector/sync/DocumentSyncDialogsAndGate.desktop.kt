@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.inspector.sync

import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.bnorm.storyboard.easel.LocalPresentingFullscreen
import dev.sebastiano.ciacola.document.CloseFlushResult
import dev.sebastiano.ciacola.document.ConflictKind
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DocumentIssue
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.VerticallyScrollableContainer
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.foundation.shortcut.shortcut
import dev.sebastiano.ciacola.ui.shortcut.StudioActions

private val RecoveryTimeFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())

/**
 * Recovery copy picker listing BOTH `quarantine/` beside the deck AND app-data recovery copies
 * (`…/ciacola/recovery/<deckId>/`).
 */
@Composable
fun DocumentRecoveryPickerPanel(
    controller: DocumentSyncController,
    modifier: Modifier = Modifier,
    isTopModal: Boolean = true,
    listState: LazyListState = rememberLazyListState(),
    entries: List<RecoveryCopyEntry> = controller.recoveryEntries,
) {
    if (!controller.recoveryPickerOpen) return
    val scope = rememberCoroutineScope()
    val palette = rememberSyncBannerPalette()
    val baseTextStyle = JewelTheme.defaultTextStyle
    val buttonTextStyle = baseTextStyle.copy(fontSize = 11.sp)
    val closeFocusRequester = remember { FocusRequester() }
    val firstRowFocusRequester = remember { FocusRequester() }
    val lastRowFocusRequester = remember { FocusRequester() }
    var pendingLastRowFocusSeq by remember { mutableIntStateOf(0) }
    var lastRowAttached by remember { mutableStateOf(false) }

    LaunchedEffect(pendingLastRowFocusSeq, lastRowAttached, entries.size) {
        if (pendingLastRowFocusSeq > 0 && entries.isNotEmpty() && lastRowAttached) {
            pendingLastRowFocusSeq = 0
            runCatching { lastRowFocusRequester.requestFocus() }
        }
    }

    SyncModalDialogScaffold(
        testTag = SyncUiTestTags.RECOVERY_PICKER,
        borderColor = palette.dialogBorder,
        palette = palette,
        modifier = modifier,
        dialogModifier = Modifier
            .widthIn(min = 460.dp, max = 720.dp)
            .heightIn(max = 520.dp),
        padding = 16.dp,
        isTopModal = isTopModal,
        dismissEnabled = true,
        isBusy = false,
        onDismissRequest = { controller.closeRecoveryPicker() },
        initialFocusRequester = closeFocusRequester,
        onFocusWrapExit = { direction ->
            when (direction) {
                FocusDirection.Previous -> {
                    if (entries.isEmpty()) {
                        scope.launch { runCatching { closeFocusRequester.requestFocus() } }
                    } else {
                        pendingLastRowFocusSeq++
                        scope.launch {
                            listState.scrollToItem(entries.lastIndex)
                        }
                    }
                }

                FocusDirection.Next -> {
                    scope.launch { runCatching { closeFocusRequester.requestFocus() } }
                }

                else -> Unit
            }
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.weight(1f).padding(end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Open recovery copy",
                    style = baseTextStyle.copy(
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textNormal,
                    ),
                )
                Text(
                    text = "Includes external copies in quarantine/ and Studio app-data recovery copies.",
                    style = baseTextStyle.copy(
                        fontSize = 11.sp,
                        color = palette.textSecondary,
                    ),
                )
            }
            OutlinedButton(
                onClick = { controller.closeRecoveryPicker() },
                modifier = Modifier
                    .focusRequester(closeFocusRequester)
                    .testTag(SyncUiTestTags.BTN_RECOVERY_CLOSE),
            ) {
                Text("Close", style = buttonTextStyle)
            }
        }

        if (entries.isEmpty()) {
            Text(
                text = "No recovery or quarantine copies found for this deck.",
                style = baseTextStyle.copy(
                    fontSize = 12.sp,
                    color = palette.textSecondary,
                ),
                modifier = Modifier.padding(vertical = 12.dp),
            )
        } else {
            val hasScrollbar = listState.canScrollForward || listState.canScrollBackward
            VerticallyScrollableContainer(
                scrollState = listState,
                modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = if (hasScrollbar) 10.dp else 0.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    itemsIndexed(items = entries, key = { _, entry -> entry.id }) { idx, entry ->
                        if (idx == entries.lastIndex) {
                            DisposableEffect(entry.id) {
                                lastRowAttached = true
                                onDispose { lastRowAttached = false }
                            }
                        }
                        val baseOpenMod = when {
                            idx == 0 && idx == entries.lastIndex ->
                                Modifier.focusRequester(firstRowFocusRequester).focusRequester(lastRowFocusRequester)
                            idx == 0 -> Modifier.focusRequester(firstRowFocusRequester)
                            idx == entries.lastIndex -> Modifier.focusRequester(lastRowFocusRequester)
                            else -> Modifier
                        }
                        val openMod = baseOpenMod.testTag(SyncUiTestTags.recoveryEntryOpen(idx))
                        RecoveryEntryRow(
                            entry = entry,
                            palette = palette,
                            openButtonModifier = openMod,
                            onOpen = {
                                controller.openRecoveryEntry(entry)
                                controller.closeRecoveryPicker()
                            },
                            onDismiss = { scope.launch { controller.dismissQuarantineEntry(entry) } },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RecoveryEntryRow(
    entry: RecoveryCopyEntry,
    palette: SyncBannerPalette,
    openButtonModifier: Modifier = Modifier,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
) {
    val baseTextStyle = JewelTheme.defaultTextStyle
    val buttonTextStyle = baseTextStyle.copy(fontSize = 11.sp)

    val sourceIcon = when (entry.source) {
        RecoverySource.Quarantine -> AllIconsKeys.General.Warning
        RecoverySource.AppDataRecovery -> AllIconsKeys.General.Information
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(palette.cardSurface, RoundedCornerShape(6.dp))
            .border(1.dp, palette.cardBorder, RoundedCornerShape(6.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    key = sourceIcon,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = entry.source.label,
                    style = baseTextStyle.copy(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.textSecondary,
                    ),
                )
                Text(
                    text = entry.label,
                    style = baseTextStyle.copy(
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = palette.textNormal,
                    ),
                )
            }
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(color = palette.textNormal, fontSize = 11.sp, fontWeight = FontWeight.Medium)) {
                        append(formatMillis(entry.modifiedMillis))
                    }
                    withStyle(SpanStyle(color = palette.textSecondary, fontSize = 11.sp)) {
                        append("  \u2022  ")
                        append(entry.path.toString())
                    }
                },
                style = baseTextStyle.copy(fontSize = 11.sp),
            )
        }
        if (entry.canDismiss) {
            OutlinedButton(onClick = onDismiss) {
                Text("Dismiss", style = buttonTextStyle)
            }
        }
        OutlinedButton(
            onClick = onOpen,
            modifier = openButtonModifier,
        ) {
            Text("Open", style = buttonTextStyle)
        }
    }
}

/**
 * Close-hold confirmation dialog shown when closing or switching decks while an unresolved
 * conflict, write failure, or external invalid file remains.
 */
@Composable
fun DocumentCloseGuardDialog(
    controller: DocumentSyncController,
    onAllowClose: () -> Unit,
    modifier: Modifier = Modifier,
    isTopModal: Boolean = true,
) {
    val guard = controller.closeGuard as? CloseGuardState.Confirming ?: return
    val scope = rememberCoroutineScope()
    val palette = rememberSyncBannerPalette()
    val baseTextStyle = JewelTheme.defaultTextStyle
    val buttonTextStyle = baseTextStyle.copy(fontSize = 11.sp)
    val cancelFocusRequester = remember { FocusRequester() }
    val saveAndCloseFocusRequester = remember { FocusRequester() }

    val reasonText = when (val r = guard.flushResult) {
        is CloseFlushResult.HeldConflict -> {
            val kindLabel = when (r.conflict.kind) {
                ConflictKind.Unwritten -> "unsaved edit"
                ConflictKind.Overwrote -> "external change"
            }
            val cleanReason = r.conflict.reason.trim().trimEnd('.')
            "An unresolved $kindLabel conflict remains ($cleanReason)."
        }

        is CloseFlushResult.HeldWriteFailed ->
            "Saving to disk failed: ${r.failure.message}"

        is CloseFlushResult.HeldExternalInvalid ->
            "The file on disk is currently invalid (${r.errors.size} error(s)), so your latest edits were not saved to it."

        CloseFlushResult.Clean -> return
    }

    SyncModalDialogScaffold(
        testTag = SyncUiTestTags.CLOSE_GUARD_DIALOG,
        borderColor = palette.closeGuardBorder,
        palette = palette,
        modifier = modifier,
        dialogModifier = Modifier.widthIn(min = 420.dp, max = 560.dp),
        padding = 18.dp,
        isTopModal = isTopModal,
        dismissEnabled = !controller.isBusy,
        isBusy = controller.isBusy,
        onDismissRequest = {
            if (!controller.isBusy) {
                controller.cancelCloseGuard()
            }
        },
        initialFocusRequester = cancelFocusRequester,
        onFocusWrapExit = { direction ->
            val target = when (direction) {
                FocusDirection.Next -> cancelFocusRequester
                FocusDirection.Previous -> saveAndCloseFocusRequester
                else -> null
            }
            if (target != null) {
                scope.launch {
                    runCatching { target.requestFocus() }
                }
            }
        },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                key = AllIconsKeys.General.Error,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = "Unsaved changes couldn\u2019t be saved",
                style = baseTextStyle.copy(
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textNormal,
                ),
            )
        }
        Text(
            text = reasonText,
            style = baseTextStyle.copy(
                fontSize = 12.sp,
                color = palette.textNormal,
            ),
        )
        if (guard.errorMessage != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    key = AllIconsKeys.General.Error,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = guard.errorMessage,
                    style = baseTextStyle.copy(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.textNormal,
                    ),
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = { controller.cancelCloseGuard() },
                enabled = !controller.isBusy,
                modifier = Modifier
                    .focusRequester(cancelFocusRequester)
                    .testTag(SyncUiTestTags.BTN_CANCEL_CLOSE),
            ) {
                Text("Cancel", style = buttonTextStyle)
            }
            DefaultButton(
                onClick = {
                    scope.launch { controller.saveRecoveryCopyAndClose(onAllowClose) }
                },
                enabled = !controller.isBusy,
                modifier = Modifier
                    .focusRequester(saveAndCloseFocusRequester)
                    .testTag(SyncUiTestTags.BTN_SAVE_RECOVERY_AND_CLOSE),
            ) {
                Text("Save Recovery Copy and Close", style = buttonTextStyle)
            }
        }
    }
}

@Composable
private fun SyncModalDialogScaffold(
    testTag: String,
    borderColor: Color,
    palette: SyncBannerPalette,
    modifier: Modifier = Modifier,
    dialogModifier: Modifier = Modifier,
    padding: Dp = 16.dp,
    isTopModal: Boolean = true,
    dismissEnabled: Boolean = true,
    isBusy: Boolean = false,
    onDismissRequest: () -> Unit,
    initialFocusRequester: FocusRequester,
    onFocusWrapExit: (FocusDirection) -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val busyFocusRequester = remember { FocusRequester() }

    SideEffect {
        if (isTopModal && isBusy) {
            runCatching { busyFocusRequester.requestFocus() }
        }
    }

    LaunchedEffect(isTopModal, isBusy) {
        if (isTopModal) {
            if (isBusy) {
                runCatching { busyFocusRequester.requestFocus() }
            } else {
                runCatching { initialFocusRequester.requestFocus() }
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(palette.overlayScrim)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        event.changes.forEach { it.consume() }
                    }
                }
            }
            .padding(24.dp)
            .testTag(testTag),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = dialogModifier
                .clip(RoundedCornerShape(8.dp))
                .background(palette.dialogSurface, RoundedCornerShape(8.dp))
                .border(1.dp, borderColor, RoundedCornerShape(8.dp))
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                        }
                    }
                }
                // Esc dismisses the dialog when it can be dismissed, and never reaches what is behind it.
                .shortcut(StudioActions.Cancel) { if (dismissEnabled) onDismissRequest() }
                .focusProperties {
                    onExit = {
                        if (isTopModal) {
                            if (isBusy) {
                                runCatching { busyFocusRequester.requestFocus() }
                                cancelFocusChange()
                            } else if (
                                requestedFocusDirection == FocusDirection.Next ||
                                requestedFocusDirection == FocusDirection.Previous
                            ) {
                                onFocusWrapExit(requestedFocusDirection)
                                cancelFocusChange()
                            }
                        }
                    }
                }
                .focusGroup()
                .padding(padding),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Non-visual focus anchor kept focusable only while busy so disabled buttons never
            // drop focus behind the modal scrim.
            Box(
                modifier = Modifier
                    .size(0.dp)
                    .focusRequester(busyFocusRequester)
                    .focusProperties { canFocus = isBusy }
                    .focusable(),
            )
            content()
        }
    }
}

/**
 * Full-window load-state gate covering `Loading`, `Invalid(errors)` (no stage),
 * `ReadOnlyNewerFormat`, and `Loaded` with sticky sync banner + recovery picker + close guard.
 */
@Composable
fun DocumentLoadStateGate(
    store: DeckDocumentStore,
    controller: DocumentSyncController,
    onAllowClose: () -> Unit,
    onRetryLoad: () -> Unit = {},
    modifier: Modifier = Modifier,
    isAudiencePresentingProvider: () -> Boolean = { false },
    targetFilePath: String = controller.fileSync.targetFile.toString(),
    reloadShimmerState: ExternalReloadShimmerState = remember(controller) { ExternalReloadShimmerState() },
    loadedContent: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val palette = rememberSyncBannerPalette()
    val baseTextStyle = JewelTheme.defaultTextStyle
    val closeGuardOpen = controller.closeGuard is CloseGuardState.Confirming
    val pickerIsTop = controller.recoveryPickerOpen && !closeGuardOpen
    val anyModalOpen = controller.recoveryPickerOpen || closeGuardOpen
    val backgroundFocusRequester = remember { FocusRequester() }
    var wasModalOpen by remember { mutableStateOf(false) }

    LaunchedEffect(anyModalOpen) {
        if (wasModalOpen && !anyModalOpen) {
            val restored = runCatching { backgroundFocusRequester.restoreFocusedChild() }.getOrDefault(false)
            if (!restored) {
                runCatching { backgroundFocusRequester.requestFocus() }
            }
        }
        wasModalOpen = anyModalOpen
    }

    // A clean external reload shows a short border sweep, never while presenting: then the driver is
    // not composed, so no reload state is read and no animation runs.
    val showReloadShimmer = store.load == DeckLoadState.Loaded &&
        !isAudiencePresentingProvider() && !LocalPresentingFullscreen.current
    if (showReloadShimmer) {
        ExternalReloadShimmerDriver(reloadCount = { controller.externalReloadCount }, state = reloadShimmerState)
    }
    val shimmerAccent = rememberExternalReloadShimmerAccent()
    val shimmerModifier = if (showReloadShimmer) {
        Modifier.externalReloadShimmer(reloadShimmerState, shimmerAccent)
    } else {
        Modifier
    }

    Box(modifier = modifier.fillMaxSize().then(shimmerModifier)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .focusRequester(backgroundFocusRequester)
                .focusGroup()
                .onFocusChanged { state ->
                    if (!anyModalOpen && state.hasFocus) {
                        runCatching { backgroundFocusRequester.saveFocusedChild() }
                    }
                }
                // These properties reach the nearest focus target below, in the loaded content. Only
                // block it while a modal is open: `canFocus = true` would also make a focus group
                // there focusable, so it took focus itself instead of its first control (#513).
                .focusProperties { if (anyModalOpen) canFocus = false },
        ) {
            when (val load = store.load) {
                DeckLoadState.Loading -> {
                    Box(
                        modifier = Modifier.fillMaxSize().background(palette.windowBackground),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Loading deck ${controller.fileSync.targetFile.fileName}…",
                            style = baseTextStyle.copy(
                                fontSize = 13.sp,
                                color = palette.textSecondary,
                            ),
                        )
                    }
                }

                is DeckLoadState.Invalid -> {
                    DocumentInvalidLoadScreen(
                        targetFilePath = targetFilePath,
                        errors = load.errors,
                        onRetry = {
                            scope.launch { controller.pollNow() }
                            onRetryLoad()
                        },
                        onOpenRecovery = { scope.launch { controller.openRecoveryPicker() } },
                    )
                }

                is DeckLoadState.ReadOnlyNewerFormat -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag(SyncUiTestTags.LOAD_NEWER_FORMAT_SCREEN)
                            .background(palette.windowBackground)
                            .padding(32.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                key = AllIconsKeys.General.Information,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = "Newer deck format (v${load.foundVersion} > supported v${load.supportedVersion})",
                                style = baseTextStyle.copy(
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.textInfoAccent,
                                ),
                            )
                        }
                        Text(
                            text = load.message,
                            style = baseTextStyle.copy(
                                fontSize = 12.sp,
                                color = palette.textNormal,
                            ),
                        )
                        OutlinedButton(
                            onClick = { scope.launch { controller.openRecoveryPicker() } },
                        ) {
                            Text("Open Recovery Copy\u2026", style = baseTextStyle.copy(fontSize = 12.sp))
                        }
                    }
                }

                DeckLoadState.Loaded -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        DocumentSyncStatusBanner(
                            controller = controller,
                            isAudiencePresenting = isAudiencePresentingProvider(),
                            targetFilePath = targetFilePath,
                        )
                        DocumentRejectedEditBanner(
                            store = store,
                            isAudiencePresenting = isAudiencePresentingProvider(),
                        )
                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            loadedContent()
                        }
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .focusProperties {
                    onEnter = {
                        if (closeGuardOpen) cancelFocusChange()
                    }
                }
                .focusGroup(),
        ) {
            DocumentRecoveryPickerPanel(
                controller = controller,
                isTopModal = pickerIsTop,
            )
        }
        DocumentCloseGuardDialog(
            controller = controller,
            onAllowClose = onAllowClose,
            isTopModal = closeGuardOpen,
        )
    }
}

@Composable
private fun DocumentInvalidLoadScreen(
    targetFilePath: String,
    errors: List<DocumentIssue>,
    onRetry: () -> Unit,
    onOpenRecovery: () -> Unit,
) {
    val palette = rememberSyncBannerPalette()
    val baseTextStyle = JewelTheme.defaultTextStyle
    val errorListState = rememberLazyListState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag(SyncUiTestTags.LOAD_INVALID_SCREEN)
            .background(palette.windowBackground)
            .padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                key = AllIconsKeys.General.Error,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = "Deck file could not be loaded",
                style = baseTextStyle.copy(
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textNormal,
                ),
            )
        }
        Text(
            text = targetFilePath,
            style = baseTextStyle.copy(
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                color = palette.textSecondary,
            ),
        )
        Text(
            text = "Fix the errors below and save the file — Studio watches the file and reloads automatically.",
            style = baseTextStyle.copy(
                fontSize = 12.sp,
                color = palette.textNormal,
            ),
        )
        VerticallyScrollableContainer(
            scrollState = errorListState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .heightIn(max = 440.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(palette.errorContainerSurface, RoundedCornerShape(8.dp))
                .border(1.dp, palette.errorContainerBorder, RoundedCornerShape(8.dp))
                .testTag(SyncUiTestTags.LOAD_INVALID_ERROR_BOX),
        ) {
            val hasScrollbar = errorListState.canScrollForward || errorListState.canScrollBackward
            LazyColumn(
                state = errorListState,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp)
                    .padding(end = if (hasScrollbar) 8.dp else 0.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(items = errors) { err ->
                    val loc = if (err.line != null) "Line ${err.line}, Col ${err.column ?: 1}" else err.address
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "[$loc] ${err.code}",
                            style = baseTextStyle.copy(
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.Monospace,
                                color = palette.textNormal,
                            ),
                        )
                        Text(
                            text = err.message,
                            style = baseTextStyle.copy(
                                fontSize = 11.sp,
                                color = palette.textNormal,
                            ),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(2.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DefaultButton(onClick = onRetry) {
                Text("Re-read File", style = baseTextStyle.copy(fontSize = 12.sp))
            }
            OutlinedButton(onClick = onOpenRecovery) {
                Text("Open Recovery Copy\u2026", style = baseTextStyle.copy(fontSize = 12.sp))
            }
        }
    }
}

private fun formatMillis(epochMs: Long): String =
    if (epochMs > 0L) RecoveryTimeFormatter.format(Instant.ofEpochMilli(epochMs)) else "unknown time"
