package dev.bnorm.storyboard.easel.export

import dev.bnorm.storyboard.easel.EaselColors
import dev.bnorm.storyboard.easel.LocalEaselColors
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@OptIn(ExperimentalTestApi::class)
class ExportProgressPopupTest {

    @Test
    fun exportingPopupShowsProgressSemanticsAndCancelButtonInvokesOnCancel() = runComposeUiTest {
        var cancelClicks = 0
        setContent {
            CompositionLocalProvider(LocalEaselColors provides EaselColors.dark()) {
                ExportProgressPopup(
                    status = ExportStatus.Exporting(0.5f, "Rendering MP4 (120 / 240 frames)\u2026"),
                    onCancel = { cancelClicks++ },
                )
            }
        }

        onNodeWithTag("export-progress-message")
            .assertIsDisplayed()
            .assertTextEquals("Rendering MP4 (120 / 240 frames)\u2026")

        onNodeWithTag("export-progress-bar")
            .assertIsDisplayed()
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ProgressBarRangeInfo,
                    ProgressBarRangeInfo(0.5f, 0f..1f),
                )
            )

        onNodeWithTag("export-cancel-button")
            .assertIsDisplayed()
            .performClick()

        assertEquals(1, cancelClicks)
    }

    @Test
    fun theSlidesKeepTheKeysAndShowNoPopupInFrontOfAnAudience() = runComposeUiTest {
        val coordinator = ExportCoordinator()
        var presenting by mutableStateOf(false)
        val keys = mutableListOf<Key>()
        val stageFocus = FocusRequester()
        setContent {
            CompositionLocalProvider(LocalEaselColors provides EaselColors.dark()) {
                Box(
                    Modifier.size(200.dp).focusRequester(stageFocus)
                        .onKeyEvent { if (it.type == KeyEventType.KeyDown) keys += it.key; true }
                        .focusable(),
                )
                ExportStatusPopup(coordinator, isShownToAudience = { presenting })
            }
        }
        runOnIdle { stageFocus.requestFocus() }
        runOnIdle { coordinator.status = ExportStatus.Exporting(0.5f, "Rendering MP4") }
        onNodeWithTag("export-progress-popup").assertIsDisplayed()

        presenting = true
        waitForIdle()
        onNodeWithTag("export-progress-popup").assertDoesNotExist()
        onNode(isRoot()).performKeyInput { pressKey(Key.DirectionRight) }
        assertEquals(listOf(Key.DirectionRight), keys)

        runOnIdle { coordinator.status = ExportStatus.Failed("No space left") }
        mainClock.advanceTimeBy(20_000)
        onNodeWithTag("export-progress-popup").assertDoesNotExist()
        presenting = false
        waitForIdle()
        onNodeWithTag("export-progress-message").assertTextEquals("No space left")
    }

    @Test
    fun anErrorStaysUntilTheUserPressesEscape() = runComposeUiTest {
        val coordinator = ExportCoordinator()
        setContent {
            CompositionLocalProvider(LocalEaselColors provides EaselColors.dark()) {
                ExportStatusPopup(coordinator, isShownToAudience = { false })
            }
        }
        runOnIdle { coordinator.status = ExportStatus.Failed("No space left") }
        waitForIdle()
        mainClock.advanceTimeBy(600_000)
        onNodeWithTag("export-progress-message").assertTextEquals("No space left")

        onNodeWithTag("export-progress-popup").performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        onNodeWithTag("export-progress-popup").assertDoesNotExist()
    }

    @Test
    fun aNewExportReplacesTheOldError() = runComposeUiTest {
        val coordinator = ExportCoordinator()
        setContent {
            CompositionLocalProvider(LocalEaselColors provides EaselColors.dark()) {
                ExportStatusPopup(coordinator, isShownToAudience = { false })
            }
        }
        runOnIdle { coordinator.status = ExportStatus.Failed("No space left") }
        onNodeWithTag("export-progress-message").assertTextEquals("No space left")

        val finish = CompletableDeferred<Unit>()
        val export = CoroutineScope(Dispatchers.Unconfined).launch {
            coordinator.runExclusive(kind = "PDF", failureMessage = { "Failed" }) { updateStatus ->
                updateStatus(ExportStatus.Exporting(0.5f, "Generating PDF"))
                finish.await()
                updateStatus(null)
            }
        }
        waitForIdle()
        onNodeWithTag("export-progress-message").assertTextEquals("Generating PDF")
        finish.complete(Unit)
        waitForIdle()
        assertTrue(export.isCompleted)
        onNodeWithTag("export-progress-popup").assertDoesNotExist()
    }

    @Test
    fun escapeKeyCancelsRunningExportPopup() = runComposeUiTest {
        var cancelClicks = 0
        setContent {
            CompositionLocalProvider(LocalEaselColors provides EaselColors.light()) {
                ExportProgressPopup(
                    status = ExportStatus.Exporting(0.25f, "Generating PDF (2 / 8)\u2026"),
                    onCancel = { cancelClicks++ },
                )
            }
        }

        onNodeWithTag("export-progress-popup").assertIsDisplayed()
        onNodeWithTag("export-progress-popup").performKeyInput {
            pressKey(Key.Escape)
        }
        waitForIdle()

        assertEquals(1, cancelClicks)
    }

    @Test
    fun failedPopupDismissesOnClick() = runComposeUiTest {
        var dismissClicks = 0
        var activeStatus by mutableStateOf<ExportStatus?>(
            ExportStatus.Failed(FFMPEG_MISSING_MESSAGE)
        )
        setContent {
            CompositionLocalProvider(LocalEaselColors provides EaselColors.light()) {
                activeStatus?.let { status ->
                    ExportProgressPopup(
                        status = status,
                        onDismiss = {
                            dismissClicks++
                            activeStatus = null
                        },
                    )
                }
            }
        }

        onNodeWithTag("export-progress-message")
            .assertIsDisplayed()
            .assertTextEquals(FFMPEG_MISSING_MESSAGE)

        onNodeWithTag("export-dismiss-button")
            .assertIsDisplayed()
            .performClick()

        assertEquals(1, dismissClicks)
    }
}
