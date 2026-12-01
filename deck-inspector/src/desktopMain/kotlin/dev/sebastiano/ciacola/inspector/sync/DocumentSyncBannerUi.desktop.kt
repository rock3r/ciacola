package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.bnorm.storyboard.easel.LocalPresentingFullscreen
import dev.sebastiano.ciacola.document.ConflictKind
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.WriteFailure
import dev.sebastiano.ciacola.inspector.element.copyTextToSystemClipboard
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.InlineErrorBanner
import org.jetbrains.jewel.ui.component.InlineInformationBanner
import org.jetbrains.jewel.ui.component.InlineSuccessBanner
import org.jetbrains.jewel.ui.component.InlineWarningBanner
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.icons.AllIconsKeys

object SyncUiTestTags {
    const val STICKY_BANNER = "sync-sticky-banner"
    const val BTN_KEEP_MINE = "sync-keep-mine"
    const val BTN_TAKE_THEIRS = "sync-take-theirs"
    const val EXTERNAL_RELOAD_BANNER = "sync-external-reload-banner"
    const val BTN_EXTERNAL_RELOAD_KEEP_STUDIO = "sync-external-reload-keep-studio"
    const val BTN_EXTERNAL_RELOAD_DISMISS = "sync-external-reload-dismiss"
    const val STATUS_NOTICE_BANNER = "sync-status-notice-banner"
    const val BTN_OVERWRITE_INVALID = "sync-overwrite-invalid"
    const val BTN_RETRY_WRITE = "sync-retry-write"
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

/**
 * Sticky, non-dismissing status bar shown whenever [SyncState] is `Conflict`, `ExternalInvalid`,
 * `WriteFailed`, or `ReadOnly`, plus transient external-reload and action feedback notices.
 */
@Composable
fun DocumentSyncStatusBanner(
    controller: DocumentSyncController,
    modifier: Modifier = Modifier,
    isAudiencePresenting: Boolean = false,
    onCopyText: (String) -> Boolean = ::copyTextToSystemClipboard,
    targetFilePath: String = controller.fileSync.targetFile.toString(),
) {
    val sync = controller.syncState
    val scope = rememberCoroutineScope()
    val statusNotice = controller.statusNotice
    val hideForAudience = isAudiencePresenting || LocalPresentingFullscreen.current
    val palette = rememberSyncBannerPalette()
    val baseTextStyle = JewelTheme.defaultTextStyle
    val buttonTextStyle = baseTextStyle.copy(fontSize = 11.sp)

    if (!controller.shouldShowStickyBanner) {
        if (hideForAudience) return
        val reloadNotice = controller.externalReloadNotice
        if (reloadNotice != null) {
            InlineInformationBanner(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp)
                    .testTag(SyncUiTestTags.EXTERNAL_RELOAD_BANNER),
                title = "Deck updated on disk — reloaded",
                style = palette.informationBannerStyle,
            ) {
                BannerBodyWithActions(
                    detail = "External changes were reloaded while Studio held local undo history.",
                    palette = palette,
                    statusNotice = statusNotice,
                ) {
                    OutlinedButton(
                        onClick = { scope.launch { controller.keepStudioVersionAfterExternalReload() } },
                        enabled = !controller.isBusy,
                        modifier = Modifier.testTag(SyncUiTestTags.BTN_EXTERNAL_RELOAD_KEEP_STUDIO),
                    ) {
                        Text("Keep Studio Version", style = buttonTextStyle)
                    }
                    OutlinedButton(
                        onClick = { controller.dismissExternalReloadNotice() },
                        enabled = !controller.isBusy,
                        modifier = Modifier.testTag(SyncUiTestTags.BTN_EXTERNAL_RELOAD_DISMISS),
                    ) {
                        Text("Dismiss", style = buttonTextStyle)
                    }
                }
            }
            return
        }
        if (statusNotice != null) {
            val noticeModifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .testTag(SyncUiTestTags.STATUS_NOTICE_BANNER)
            val noticeBody: @Composable () -> Unit = {
                BannerBodyWithActions(
                    detail = statusNotice.message,
                    palette = palette,
                ) {
                    OutlinedButton(onClick = { controller.clearStatusMessage() }) {
                        Text("Dismiss", style = buttonTextStyle)
                    }
                }
            }
            when (statusNotice.severity) {
                SyncStatusSeverity.Error -> InlineErrorBanner(
                    modifier = noticeModifier,
                    style = palette.errorBannerStyle,
                    content = noticeBody,
                )

                SyncStatusSeverity.Success -> InlineSuccessBanner(
                    modifier = noticeModifier,
                    style = palette.successBannerStyle,
                    content = noticeBody,
                )

                SyncStatusSeverity.Info -> InlineInformationBanner(
                    modifier = noticeModifier,
                    style = palette.informationBannerStyle,
                    content = noticeBody,
                )
            }
        }
        return
    }

    val bannerModifier = modifier
        .fillMaxWidth()
        .padding(horizontal = 8.dp, vertical = 6.dp)

    when (sync) {
        is SyncState.ExternalInvalid -> {
            Box(modifier = bannerModifier.testTag(SyncUiTestTags.STICKY_BANNER)) {
                DocumentInvalidJsonBanner(
                    filePath = targetFilePath,
                    errors = sync.errors,
                    isBusy = controller.isBusy,
                    onRetry = { scope.launch { controller.pollNow() } },
                    onOverwrite = { scope.launch { controller.overwriteExternalInvalid() } },
                    onOpenRecovery = { scope.launch { controller.openRecoveryPicker() } },
                    onCopyText = onCopyText,
                    statusMessage = statusNotice?.message,
                    statusSeverity = statusNotice?.severity ?: SyncStatusSeverity.Info,
                )
            }
        }

        is SyncState.Conflict -> {
            val isUnwritten = sync.info.kind == ConflictKind.Unwritten
            val title = if (isUnwritten) {
                "External change conflict (unsaved Studio edits)"
            } else {
                "External change conflict (Studio version saved on disk)"
            }
            val detail = if (isUnwritten) {
                "${sync.info.reason} The file on disk currently holds the external version."
            } else {
                "${sync.info.reason} External version saved to recovery at ${sync.info.theirsPath}."
            }
            InlineWarningBanner(
                modifier = bannerModifier.testTag(SyncUiTestTags.STICKY_BANNER),
                title = title,
                style = if (isUnwritten) palette.warningBannerStyle else palette.severeWarningBannerStyle,
            ) {
                BannerBodyWithActions(
                    detail = detail,
                    palette = palette,
                    statusNotice = statusNotice,
                ) {
                    DefaultButton(
                        onClick = { scope.launch { controller.keepMine() } },
                        enabled = !controller.isBusy,
                        modifier = Modifier.testTag(SyncUiTestTags.BTN_KEEP_MINE),
                    ) {
                        Text("Keep Studio Version", style = buttonTextStyle)
                    }
                    OutlinedButton(
                        onClick = { scope.launch { controller.takeTheirs() } },
                        enabled = !controller.isBusy,
                        modifier = Modifier.testTag(SyncUiTestTags.BTN_TAKE_THEIRS),
                    ) {
                        Text(
                            if (isUnwritten) "Reload from Disk" else "Load External Version",
                            style = buttonTextStyle,
                        )
                    }
                    OutlinedButton(
                        onClick = { scope.launch { controller.openRecoveryPicker() } },
                        enabled = !controller.isBusy,
                        modifier = Modifier.testTag(SyncUiTestTags.BTN_OPEN_RECOVERY),
                    ) {
                        Text("Open Recovery Copy\u2026", style = buttonTextStyle)
                    }
                }
            }
        }

        is SyncState.WriteFailed -> {
            val failure = sync.failure
            val isBeforeExchange = failure is WriteFailure.BeforeExchange
            val title = if (isBeforeExchange) {
                "Save failed before replacing deck file"
            } else {
                "Studio\u2019s version is on disk, but cleanup failed"
            }
            val detail = when (failure) {
                is WriteFailure.BeforeExchange -> failure.message
                is WriteFailure.AfterExchange -> "${failure.message} Previous copy saved at ${failure.displacedAt}."
            }
            val actions: @Composable () -> Unit = {
                DefaultButton(
                    onClick = { scope.launch { controller.retryWrite() } },
                    enabled = !controller.isBusy,
                    modifier = Modifier.testTag(SyncUiTestTags.BTN_RETRY_WRITE),
                ) {
                    Text("Retry", style = buttonTextStyle)
                }
                OutlinedButton(
                    onClick = { scope.launch { controller.openRecoveryPicker() } },
                    enabled = !controller.isBusy,
                    modifier = Modifier.testTag(SyncUiTestTags.BTN_OPEN_RECOVERY),
                ) {
                    Text("Open Recovery Copy\u2026", style = buttonTextStyle)
                }
            }
            if (isBeforeExchange) {
                InlineErrorBanner(
                    modifier = bannerModifier.testTag(SyncUiTestTags.STICKY_BANNER),
                    title = title,
                    style = palette.errorBannerStyle,
                ) {
                    BannerBodyWithActions(
                        detail = detail,
                        palette = palette,
                        statusNotice = statusNotice,
                        actions = actions,
                    )
                }
            } else {
                InlineWarningBanner(
                    modifier = bannerModifier.testTag(SyncUiTestTags.STICKY_BANNER),
                    title = title,
                    style = palette.severeWarningBannerStyle,
                ) {
                    BannerBodyWithActions(
                        detail = detail,
                        palette = palette,
                        statusNotice = statusNotice,
                        actions = actions,
                    )
                }
            }
        }

        is SyncState.ReadOnly -> {
            InlineInformationBanner(
                modifier = bannerModifier.testTag(SyncUiTestTags.STICKY_BANNER),
                title = "Deck opened read-only",
                style = palette.informationBannerStyle,
            ) {
                BannerBodyWithActions(
                    detail = sync.reason,
                    palette = palette,
                    statusNotice = statusNotice,
                ) {
                    OutlinedButton(
                        onClick = { scope.launch { controller.openRecoveryPicker() } },
                        enabled = !controller.isBusy,
                        modifier = Modifier.testTag(SyncUiTestTags.BTN_OPEN_RECOVERY),
                    ) {
                        Text("Open Recovery Copy\u2026", style = buttonTextStyle)
                    }
                }
            }
        }

        SyncState.Saved, SyncState.Dirty -> return
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BannerBodyWithActions(
    detail: String,
    palette: SyncBannerPalette,
    statusNotice: SyncStatusNotice? = null,
    actions: @Composable () -> Unit,
) {
    val baseTextStyle = JewelTheme.defaultTextStyle
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = detail,
            style = baseTextStyle.copy(
                fontSize = 12.sp,
                color = palette.textNormal,
            ),
        )
        if (statusNotice != null) {
            val statusIcon = when (statusNotice.severity) {
                SyncStatusSeverity.Error -> AllIconsKeys.General.Error
                SyncStatusSeverity.Success -> AllIconsKeys.General.GreenCheckmark
                SyncStatusSeverity.Info -> AllIconsKeys.General.Information
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    key = statusIcon,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = statusNotice.message,
                    style = baseTextStyle.copy(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.textNormal,
                    ),
                )
            }
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            actions()
        }
    }
}
