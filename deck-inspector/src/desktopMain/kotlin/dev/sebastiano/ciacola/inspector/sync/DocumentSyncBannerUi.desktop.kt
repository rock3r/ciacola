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
    const val EXTERNAL_RELOAD_BANNER = "sync-external-reload-banner"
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
    const val EXTERNAL_RELOAD_TEXT = "The deck file changed on disk, so Studio reloaded it."
    const val UNDO_RELOAD = "Undo Reload"
    const val DISMISS = "Dismiss"
    const val DISMISS_RELOAD_NOTICE = "Dismiss reload notice"
    const val DISMISS_MESSAGE = "Dismiss message"
    const val CONFLICT_UNWRITTEN_TEXT = "The deck file changed on disk while Studio had unsaved edits."
    const val CONFLICT_OVERWROTE_TEXT = "Studio saved over a change made on disk. The other version is in a recovery copy."
    const val KEEP_STUDIO_VERSION = "Keep Studio Version"
    const val RELOAD_FROM_DISK = "Reload from Disk"
    const val LOAD_EXTERNAL_VERSION = "Load External Version"
    const val OPEN_RECOVERY = "Open Recovery Copy…"
    const val WRITE_FAILED_TEXT = "Studio could not save the deck file. Your edits are still in Studio."
    const val CLEANUP_FAILED_TEXT = "Studio saved the deck file, but could not clean up the previous copy."
    const val RETRY = "Retry"
    const val READ_ONLY_TEXT = "The deck is open read-only, so Studio does not save changes."
}

/**
 * Edge-to-edge stock Jewel `Default*Banner` shown above the stage while [SyncState] is `Conflict`,
 * `ExternalInvalid`, `WriteFailed`, or `ReadOnly`, plus the transient external-reload and action
 * feedback notices. Every banner is one line with at most three link actions; longer detail is in
 * a tooltip on the text, or in the invalid-JSON Details popup.
 */
@Composable
fun DocumentSyncStatusBanner(
    controller: DocumentSyncController,
    modifier: Modifier = Modifier,
    isAudiencePresenting: Boolean = false,
    handoff: DeckErrorAgentHandoff = LocalDeckErrorAgentHandoff.current,
    targetFilePath: String = controller.fileSync.targetFile.toString(),
) {
    // Jewel 0.42 remembers banner link and icon actions from the first composition only, so the
    // actions read the latest controller through state, and banners whose labels change are keyed.
    val latestController by rememberUpdatedState(controller)
    val sync = controller.syncState
    val scope = rememberCoroutineScope()
    val statusNotice = controller.statusNotice
    val hideForAudience = isAudiencePresenting || LocalPresentingFullscreen.current
    val dismissNotice: BannerIconActionScope.() -> Unit = {
        iconAction(AllIconsKeys.Actions.Close, SyncBannerLabels.DISMISS_MESSAGE, SyncBannerLabels.DISMISS) {
            latestController.clearStatusMessage()
        }
    }

    if (!controller.shouldShowStickyBanner) {
        if (hideForAudience) return
        Column(modifier = modifier.fillMaxWidth()) {
            if (controller.externalReloadNotice != null) {
                // Not timed: it stays until the user dismisses it, undoes the reload, or edits the deck.
                DefaultInformationBanner(
                    text = SyncBannerLabels.EXTERNAL_RELOAD_TEXT,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(SyncUiTestTags.EXTERNAL_RELOAD_BANNER),
                    linkActions = {
                        action(SyncBannerLabels.UNDO_RELOAD) {
                            if (!latestController.isBusy) scope.launch { latestController.keepStudioVersionAfterExternalReload() }
                        }
                    },
                    iconActions = {
                        iconAction(
                            AllIconsKeys.Actions.Close,
                            SyncBannerLabels.DISMISS_RELOAD_NOTICE,
                            SyncBannerLabels.DISMISS,
                        ) {
                            latestController.dismissExternalReloadNotice()
                        }
                    },
                )
            }
            if (statusNotice != null) {
                SyncStatusNoticeBanner(statusNotice, Modifier, dismissNotice)
            }
        }
        return
    }

    val bannerModifier = Modifier
        .fillMaxWidth()
        .testTag(SyncUiTestTags.STICKY_BANNER)
    val openRecovery = { if (!latestController.isBusy) scope.launch { latestController.openRecoveryPicker() } }

    Column(modifier = modifier.fillMaxWidth()) {
        when (sync) {
            is SyncState.ExternalInvalid -> DocumentInvalidJsonBanner(
                filePath = targetFilePath,
                errors = sync.errors,
                document = controller.store.document,
                isBusy = controller.isBusy,
                onReload = { scope.launch { latestController.pollNow() } },
                onOverwrite = { scope.launch { latestController.overwriteExternalInvalid() } },
                onOpenRecovery = { openRecovery() },
                handoff = handoff,
                modifier = bannerModifier,
            )

            is SyncState.Conflict -> {
                val isUnwritten = sync.info.kind == ConflictKind.Unwritten
                val detail = if (isUnwritten) {
                    "${sync.info.reason} The file on disk currently holds the external version."
                } else {
                    "${sync.info.reason} External version saved to recovery at ${sync.info.theirsPath}."
                }
                key(sync.info.kind) {
                    DefaultWarningBanner(
                        modifier = bannerModifier,
                        linkActions = {
                            action(SyncBannerLabels.KEEP_STUDIO_VERSION) {
                                if (!latestController.isBusy) scope.launch { latestController.keepMine() }
                            }
                            action(
                                if (isUnwritten) SyncBannerLabels.RELOAD_FROM_DISK else SyncBannerLabels.LOAD_EXTERNAL_VERSION,
                            ) {
                                if (!latestController.isBusy) scope.launch { latestController.takeTheirs() }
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
                val detail = when (failure) {
                    is WriteFailure.BeforeExchange -> failure.message
                    is WriteFailure.AfterExchange -> "${failure.message} Previous copy saved at ${failure.displacedAt}."
                }
                val links: BannerLinkActionScope.() -> Unit = {
                    action(SyncBannerLabels.RETRY) {
                        if (!latestController.isBusy) scope.launch { latestController.retryWrite() }
                    }
                    action(SyncBannerLabels.OPEN_RECOVERY) { openRecovery() }
                }
                if (failure is WriteFailure.BeforeExchange) {
                    DefaultErrorBanner(modifier = bannerModifier, linkActions = links) {
                        BannerLine(SyncBannerLabels.WRITE_FAILED_TEXT, detail)
                    }
                } else {
                    DefaultWarningBanner(modifier = bannerModifier, linkActions = links) {
                        BannerLine(SyncBannerLabels.CLEANUP_FAILED_TEXT, detail)
                    }
                }
            }

            is SyncState.ReadOnly -> DefaultInformationBanner(
                modifier = bannerModifier,
                linkActions = { action(SyncBannerLabels.OPEN_RECOVERY) { openRecovery() } },
            ) {
                BannerLine(SyncBannerLabels.READ_ONLY_TEXT, sync.reason)
            }

            SyncState.Saved, SyncState.Dirty -> Unit
        }
        // Feedback from a banner action (for example a failed Keep Studio Version) stacks below.
        if (statusNotice != null) {
            SyncStatusNoticeBanner(statusNotice, Modifier, dismissNotice)
        }
    }
}

@Composable
private fun SyncStatusNoticeBanner(
    notice: SyncStatusNotice,
    modifier: Modifier,
    dismiss: BannerIconActionScope.() -> Unit,
) {
    val noticeModifier = modifier
        .fillMaxWidth()
        .testTag(SyncUiTestTags.STATUS_NOTICE_BANNER)
    when (notice.severity) {
        SyncStatusSeverity.Error -> DefaultErrorBanner(noticeModifier, iconActions = dismiss) {
            BannerLine(notice.message, notice.message)
        }

        SyncStatusSeverity.Success -> DefaultSuccessBanner(noticeModifier, iconActions = dismiss) {
            BannerLine(notice.message, notice.message)
        }

        SyncStatusSeverity.Info -> DefaultInformationBanner(noticeModifier, iconActions = dismiss) {
            BannerLine(notice.message, notice.message)
        }
    }
}

/** One line of banner text, ellipsized; the full [detail] is in a tooltip. */
@Composable
private fun BannerLine(text: String, detail: String) {
    Tooltip(tooltip = { Text(detail) }) {
        Text(text = text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
