@file:OptIn(ExperimentalFoundationApi::class)

package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import dev.bnorm.storyboard.easel.LocalPresentingFullscreen
import dev.sebastiano.ciacola.document.ConflictKind
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.WriteFailure
import dev.sebastiano.ciacola.inspector.design.revealInFileManager
import dev.sebastiano.ciacola.inspector.design.revealInFileManagerLabel
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.jetbrains.jewel.ui.component.DefaultErrorBanner
import org.jetbrains.jewel.ui.component.DefaultInformationBanner
import org.jetbrains.jewel.ui.component.DefaultSuccessBanner
import org.jetbrains.jewel.ui.component.DefaultWarningBanner
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.component.banner.BannerIconActionScope
import org.jetbrains.jewel.ui.component.banner.BannerLinkActionScope
import org.jetbrains.jewel.ui.icons.AllIconsKeys

object SyncUiTestTags {
    const val STICKY_BANNER = "sync-sticky-banner"
    const val STATUS_NOTICE_BANNER = "sync-status-notice-banner"
    const val BTN_OVERWRITE_INVALID = "sync-overwrite-invalid"
    const val BTN_OPEN_RECOVERY = "sync-open-recovery"
    const val RECOVERY_PICKER = "sync-recovery-picker"
    const val BTN_RECOVERY_CLOSE = "sync-recovery-close"
    const val CLOSE_GUARD_DIALOG = "sync-close-guard-dialog"

    fun recoveryEntryOpen(index: Int): String = "sync-recovery-open-$index"
    const val BTN_SAVE_RECOVERY_AND_CLOSE = "sync-save-recovery-and-close"
    const val BTN_CANCEL_CLOSE = "sync-cancel-close"
    const val LOAD_INVALID_SCREEN = "sync-load-invalid-screen"
    const val LOAD_INVALID_ERROR_BOX = "sync-load-invalid-error-box"
    const val LOAD_NEWER_FORMAT_SCREEN = "sync-load-newer-format-screen"
}

/** Text of the sync banners and their link actions, shared with tests. */
object SyncBannerLabels {
    const val DISMISS = "Dismiss"
    const val DISMISS_MESSAGE = "Dismiss message"
    const val CONFLICT_UNWRITTEN_TEXT = "The deck file changed on disk while Studio had unsaved edits."
    const val CONFLICT_OVERWROTE_TEXT = "Studio saved over a change made on disk. The other version is in a recovery copy."
    const val KEEP_STUDIO_VERSION = "Keep Studio Version"
    const val RELOAD_FROM_DISK = "Reload from Disk"
    const val LOAD_EXTERNAL_VERSION = "Load Other Version"
    const val OPEN_RECOVERY = "Open Recovery Copy…"
    const val WRITE_FAILED_TEXT = "Studio could not save the deck file. Your edits are still in Studio."
    const val FILE_MISSING_TEXT = "The deck file was moved or deleted. Your edits are still in Studio. “Save as New File” puts them in a new file in the same folder."
    const val FOLDER_MISSING_TEXT =
        "The folder of the deck file was moved or deleted. Your edits are still in Studio. Put the folder back, then choose “Save as New File”."
    const val CLEANUP_FAILED_TEXT = "Studio saved the deck file, but could not clean up the previous copy."
    const val STUDIO_FILES_MISSING_TEXT =
        "Studio’s own files for this deck are missing, so it cannot save. Close the deck to keep your edits in a recovery copy."
    const val RETRY = "Retry"
    const val SAVE_AS_NEW_FILE = "Save as New File"
    const val READ_ONLY_TEXT = "The deck is open read-only, so Studio does not save changes."
    const val VIEWED_COPY_TEXT = "You see a recovery copy. The deck is open read-only, so the copy is for viewing only."
    const val SHOW_DECK_FILE = "Back to Deck File"
}

/**
 * Edge-to-edge stock Jewel `Default*Banner` shown above the stage while [SyncState] is `Conflict`,
 * `ExternalInvalid`, `WriteFailed`, or `ReadOnly`, plus action feedback notices. Every banner is one line with at most three link actions; longer detail is in
 * a tooltip on the text, or in the invalid-JSON Details popup.
 */
@Composable
fun DocumentSyncStatusBanner(
    controller: DocumentSyncController,
    modifier: Modifier = Modifier,
    isAudiencePresenting: Boolean = false,
    handoff: DeckErrorAgentHandoff = LocalDeckErrorAgentHandoff.current,
    targetFilePath: String = controller.deckFile.toString(),
) {
    // Jewel 0.42 remembers banner link and icon actions from the first composition only, so the
    // actions read the latest controller through state, and banners whose labels change are keyed.
    val latestController by rememberUpdatedState(controller)
    val sync = controller.syncState
    val statusNotice = controller.statusNotice
    val hideForAudience = isAudiencePresenting || LocalPresentingFullscreen.current
    val dismissNotice = dismissNoticeAction { latestController.clearStatusMessage() }

    if (!controller.shouldShowStickyBanner) {
        if (hideForAudience) return
        Column(modifier = modifier.fillMaxWidth()) {
            // A routine clean reload shows no banner: the window border shimmers once instead
            // (externalReloadShimmer), and Undo restores Studio's previous version.
            if (statusNotice != null) {
                SyncStatusNoticeBanner(statusNotice, Modifier, dismissNotice)
            }
            CopyWithUnsavedEditsBanner(controller)
        }
        return
    }

    val bannerModifier = Modifier
        .fillMaxWidth()
        .testTag(SyncUiTestTags.STICKY_BANNER)
    val openRecovery = { if (!latestController.isBusy) latestController.startOpenRecoveryPicker() }

    Column(modifier = modifier.fillMaxWidth()) {
        when (sync) {
            is SyncState.ExternalInvalid -> DocumentInvalidJsonBanner(
                filePath = targetFilePath,
                fileForAgent = controller.fileSync.targetFile.toString(),
                errors = sync.errors,
                document = controller.store.document,
                isBusy = controller.isBusy,
                onReload = { latestController.startPollNow() },
                onOverwrite = { latestController.startOverwriteExternalInvalid() },
                onOpenRecovery = { openRecovery() },
                handoff = handoff,
                modifier = bannerModifier,
            )

            is SyncState.Conflict -> {
                val isUnwritten = sync.info.kind == ConflictKind.Unwritten
                val detail = if (isUnwritten) {
                    "${conflictText(sync.info)} The file on disk has the other version."
                } else {
                    "${conflictText(sync.info)} It is at ${sync.info.theirsPath}."
                }
                key(sync.info.kind) {
                    DefaultWarningBanner(
                        modifier = bannerModifier,
                        linkActions = {
                            action(SyncBannerLabels.KEEP_STUDIO_VERSION) {
                                if (!latestController.isBusy) latestController.startKeepMine()
                            }
                            action(
                                if (isUnwritten) SyncBannerLabels.RELOAD_FROM_DISK else SyncBannerLabels.LOAD_EXTERNAL_VERSION,
                            ) {
                                if (!latestController.isBusy) latestController.startTakeTheirs()
                            }
                            action(SyncBannerLabels.OPEN_RECOVERY) { openRecovery() }
                        },
                    ) {
                        BannerLine(
                            text = if (isUnwritten) {
                                SyncBannerLabels.CONFLICT_UNWRITTEN_TEXT
                            } else {
                                SyncBannerLabels.CONFLICT_OVERWROTE_TEXT
                            },
                            detail = detail,
                        )
                    }
                }
            }

            is SyncState.WriteFailed -> {
                val failure = sync.failure
                // The missing file can be Studio's own unpacked one. A new file does not help then.
                val canSaveAsNewFile = failure is WriteFailure.FileMissing && !controller.areStudioFilesMissing
                val missingText = when {
                    failure !is WriteFailure.FileMissing -> ""
                    !canSaveAsNewFile -> SyncBannerLabels.STUDIO_FILES_MISSING_TEXT
                    failure.folderMissing -> SyncBannerLabels.FOLDER_MISSING_TEXT
                    else -> SyncBannerLabels.FILE_MISSING_TEXT
                }
                val detail = when (failure) {
                    is WriteFailure.BeforeExchange -> withReason(SyncBannerLabels.WRITE_FAILED_TEXT, saveFailureReason(failure))
                    is WriteFailure.AfterExchange ->
                        withReason(SyncBannerLabels.CLEANUP_FAILED_TEXT, saveFailureReason(failure)) + " The previous copy is at ${failure.displacedAt}."
                    is WriteFailure.FileMissing -> if (canSaveAsNewFile) "$missingText The file was at $targetFilePath." else missingText
                }
                val links: BannerLinkActionScope.() -> Unit = {
                    action(if (canSaveAsNewFile) SyncBannerLabels.SAVE_AS_NEW_FILE else SyncBannerLabels.RETRY) {
                        if (!latestController.isBusy) latestController.startRetryWrite()
                    }
                    action(SyncBannerLabels.OPEN_RECOVERY) { openRecovery() }
                }
                key(canSaveAsNewFile) {
                    when (failure) {
                        is WriteFailure.BeforeExchange -> DefaultErrorBanner(modifier = bannerModifier, linkActions = links) {
                            BannerLine(SyncBannerLabels.WRITE_FAILED_TEXT, detail)
                        }

                        is WriteFailure.FileMissing -> DefaultErrorBanner(modifier = bannerModifier, linkActions = links) {
                            BannerLine(missingText, detail)
                        }

                        is WriteFailure.AfterExchange -> DefaultWarningBanner(modifier = bannerModifier, linkActions = links) {
                            BannerLine(SyncBannerLabels.CLEANUP_FAILED_TEXT, detail)
                        }
                    }
                }
            }

            is SyncState.ReadOnly -> {
                val copy = controller.store.viewedCopy
                val reason = readOnlyReasonText(sync.reason)
                key(copy != null) {
                    DefaultInformationBanner(
                        modifier = bannerModifier,
                        linkActions = {
                            if (copy != null) action(SyncBannerLabels.SHOW_DECK_FILE) { latestController.showDeckFile() }
                            action(SyncBannerLabels.OPEN_RECOVERY) { openRecovery() }
                        },
                    ) {
                        BannerLine(
                            text = when {
                                copy != null -> SyncBannerLabels.VIEWED_COPY_TEXT
                                // The reason names the document and is written for this line.
                                controller.documentCopy != null -> reason
                                else -> SyncBannerLabels.READ_ONLY_TEXT
                            },
                            detail = if (copy != null) "The copy is ${copy.fileName}. $reason" else reason,
                        )
                    }
                }
            }

            SyncState.Saved, SyncState.Dirty -> Unit
        }
        // Feedback from a banner action (for example a failed Keep Studio Version) stacks below.
        if (statusNotice != null) {
            SyncStatusNoticeBanner(statusNotice, Modifier, dismissNotice)
        }
    }
}

/**
 * Only the feedback notice of [controller], for a window that shows no deck: the deck file cannot be
 * opened, and [DocumentSyncStatusBanner] is not on screen.
 */
@Composable
internal fun DocumentStatusNoticeBanner(controller: DocumentSyncController, isAudiencePresenting: Boolean) {
    val latestController by rememberUpdatedState(controller)
    if (isAudiencePresenting || LocalPresentingFullscreen.current) return
    val notice = controller.statusNotice ?: return
    SyncStatusNoticeBanner(notice, Modifier, dismissNoticeAction { latestController.clearStatusMessage() })
}

internal fun dismissNoticeAction(onDismiss: () -> Unit): BannerIconActionScope.() -> Unit = {
    iconAction(AllIconsKeys.Actions.Close, SyncBannerLabels.DISMISS_MESSAGE, SyncBannerLabels.DISMISS) { onDismiss() }
}

@Composable
internal fun SyncStatusNoticeBanner(
    notice: SyncStatusNotice,
    modifier: Modifier,
    dismiss: BannerIconActionScope.() -> Unit,
    onShowFile: (Path) -> Unit = ::revealInFileManager,
) {
    val scope = rememberCoroutineScope()
    val latestOnShowFile by rememberUpdatedState(onShowFile)
    val copy = notice.savedCopy
    val detail = if (copy == null) notice.message else "${notice.message} $copy. To open it, choose File ▸ ${StudioActions.OpenDeck.title}"
    val noticeModifier = modifier
        .fillMaxWidth()
        .testTag(SyncUiTestTags.STATUS_NOTICE_BANNER)
    val showCopy: (BannerLinkActionScope.() -> Unit)? = copy?.let {
        // The file system can be slow to answer.
        { action(revealInFileManagerLabel(), onClick = { scope.launch(Dispatchers.IO) { latestOnShowFile(copy) } }) }
    }
    key(copy) {
        when (notice.severity) {
            SyncStatusSeverity.Error -> DefaultErrorBanner(noticeModifier, linkActions = showCopy, iconActions = dismiss) {
                BannerLine(notice.message, detail)
            }

            SyncStatusSeverity.Success -> DefaultSuccessBanner(noticeModifier, linkActions = showCopy, iconActions = dismiss) {
                BannerLine(notice.message, detail)
            }

            SyncStatusSeverity.Info -> DefaultInformationBanner(noticeModifier, linkActions = showCopy, iconActions = dismiss) {
                BannerLine(notice.message, detail)
            }
        }
    }
}

/** One line of banner text, ellipsized; the full [detail] is in a tooltip. */
@Composable
internal fun BannerLine(text: String, detail: String) {
    Tooltip(tooltip = { Text(detail) }) {
        Text(text = text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
