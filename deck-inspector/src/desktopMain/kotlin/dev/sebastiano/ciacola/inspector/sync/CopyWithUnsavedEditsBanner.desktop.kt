package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import org.jetbrains.jewel.ui.component.DefaultInformationBanner

/** Text and test tag of [CopyWithUnsavedEditsBanner], shared with tests. */
object CopyWithUnsavedEditsLabels {
    const val TEST_TAG = "sync-unsaved-copy-banner"
    const val TEXT = "A recovery copy has edits that are not in the deck file."
}

/**
 * Says once that a recovery copy has edits that the deck file does not have
 * ([DocumentSyncController.copiesWithUnsavedEdits]), with a link to the recovery picker.
 * The caller hides it while an audience can see the window.
 */
@Composable
internal fun CopyWithUnsavedEditsBanner(controller: DocumentSyncController) {
    // Jewel 0.42 remembers banner actions from the first composition, so they read the controller through state.
    val latestController by rememberUpdatedState(controller)
    val newest = controller.copiesWithUnsavedEdits.firstOrNull() ?: return
    DefaultInformationBanner(
        modifier = Modifier.fillMaxWidth().testTag(CopyWithUnsavedEditsLabels.TEST_TAG),
        linkActions = {
            action(SyncBannerLabels.OPEN_RECOVERY) {
                if (!latestController.isBusy) latestController.startOpenRecoveryPicker()
            }
        },
        iconActions = dismissNoticeAction { latestController.dismissCopiesWithUnsavedEdits() },
    ) {
        BannerLine(CopyWithUnsavedEditsLabels.TEXT, "The copy is ${newest.fileName}. The deck stays as it is until you open the copy.")
    }
}
