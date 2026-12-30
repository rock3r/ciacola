package dev.bnorm.storyboard.easel.export

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.EaselColors
import dev.bnorm.storyboard.easel.LocalEaselColors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@OptIn(ExperimentalTestApi::class)
class ExportProgressPopupTest {

    @Test
    fun exportingPopupShowsProgressSemanticsAndCancelButtonInvokesOnCancel() = runComposeUiTest {
        var cancelClicks = 0
        setContent {
            CompositionLocalProvider(LocalEaselColors provides EaselColors.dark()) {
                Box(Modifier.size(640.dp, 360.dp)) {
                    ExportProgressPopup(
                        status = ExportStatus.Exporting(0.5f, "Rendering MP4 (120 / 240 frames)…"),
                        onCancel = { cancelClicks++ },
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithTag("export-progress-message")
            .assertIsDisplayed()
            .assertTextEquals("Rendering MP4 (120 / 240 frames)…")

        val progressInfo = onNodeWithTag("export-progress-bar")
            .fetchSemanticsNode()
            .config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(ProgressBarRangeInfo(0.5f, 0f..1f), progressInfo)

        onNodeWithTag("export-cancel-button").performClick()
        waitForIdle()
        assertEquals(1, cancelClicks)
    }

    @Test
    fun theSlidesKeepTheKeysAndShowNoPopupInFrontOfAnAudience() = runComposeUiTest {
        val coordinator = ExportCoordinator()
        var presenting by mutableStateOf(false)
        val receivedKeys = mutableListOf<Key>()

        setContent {
            CompositionLocalProvider(LocalEaselColors provides EaselColors.dark()) {
                val focusRequester = remember { FocusRequester() }
                LaunchedEffect(presenting) {
                    if (presenting) runCatching { focusRequester.requestFocus() }
                }
                Box(
                    Modifier
                        .size(640.dp, 360.dp)
                        .focusRequester(focusRequester)
                        .focusable()
                        .onKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown) {
                                receivedKeys.add(event.key)
                                true
                            } else {
                                false
                            }
                        },
                ) {
                    ExportStatusPopup(
                        coordinator = coordinator,
                        isShownToAudience = { presenting },
                    )
                }
            }
        }

        runOnIdle {
            coordinator.status = ExportStatus.Exporting(0.5f, "Rendering MP4")
        }
        waitForIdle()
        onNodeWithTag("export-progress-popup").assertIsDisplayed()

        runOnIdle { presenting = true }
        waitForIdle()
        onNodeWithTag("export-progress-popup").assertDoesNotExist()

        onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        assertEquals(listOf(Key.DirectionRight), receivedKeys)

        runOnIdle {
            coordinator.status = ExportStatus.Failed("No space left")
        }
        // Bounded clock advance: verifies the error stays suppressed while presenting without churning tens of thousands of frames.
        mainClock.advanceTimeBy(5_000)
        waitForIdle()
        onNodeWithTag("export-progress-popup").assertDoesNotExist()

        runOnIdle { presenting = false }
        waitForIdle()
        onNodeWithTag("export-progress-message")
            .assertIsDisplayed()
            .assertTextEquals("No space left")
    }

    @Test
    fun anErrorStaysUntilTheUserPressesEscape() = runComposeUiTest {
        val coordinator = ExportCoordinator()

        setContent {
            CompositionLocalProvider(LocalEaselColors provides EaselColors.dark()) {
                Box(Modifier.fillMaxSize()) {
                    ExportStatusPopup(
                        coordinator = coordinator,
                        isShownToAudience = { false },
                    )
                }
            }
        }

        runOnIdle {
            coordinator.status = ExportStatus.Failed("No space left")
        }
        waitForIdle()

        // Bounded clock advance exceeding typical toast auto-dismiss timeouts (ExportProgressPopup has no timer).
        mainClock.advanceTimeBy(10_000)
        waitForIdle()
        onNodeWithTag("export-progress-message")
            .assertIsDisplayed()
            .assertTextEquals("No space left")

        onNodeWithTag("export-progress-popup").performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        onNodeWithTag("export-progress-popup").assertDoesNotExist()
    }

    @Test
    fun aNewExportReplacesTheOldError() = runComposeUiTest {
        val coordinator = ExportCoordinator()
        val gate = CompletableDeferred<Unit>()
        lateinit var scope: CoroutineScope

        setContent {
            scope = rememberCoroutineScope()
            CompositionLocalProvider(LocalEaselColors provides EaselColors.dark()) {
                Box(Modifier.fillMaxSize()) {
                    ExportStatusPopup(
                        coordinator = coordinator,
                        isShownToAudience = { false },
                    )
                }
            }
        }

        runOnIdle {
            coordinator.status = ExportStatus.Failed("No space left")
        }
        waitForIdle()
        onNodeWithTag("export-progress-message")
            .assertIsDisplayed()
            .assertTextEquals("No space left")

        val job = runOnIdle {
            scope.launch {
                coordinator.runExclusive(kind = "PDF", failureMessage = { "Failed" }) { updateStatus ->
                    updateStatus(ExportStatus.Exporting(0.5f, "Generating PDF"))
                    gate.await()
                    updateStatus(null)
                }
            }
        }
        waitForIdle()
        onNodeWithTag("export-progress-message")
            .assertIsDisplayed()
            .assertTextEquals("Generating PDF")

        gate.complete(Unit)
        waitForIdle()
        assertTrue(job.isCompleted)
        onNodeWithTag("export-progress-popup").assertDoesNotExist()
    }

    @Test
    fun escapeKeyCancelsRunningExportPopup() = runComposeUiTest {
        var cancelClicks = 0
        setContent {
            CompositionLocalProvider(LocalEaselColors provides EaselColors.light()) {
                Box(Modifier.size(640.dp, 360.dp)) {
                    ExportProgressPopup(
                        status = ExportStatus.Exporting(0.25f, "Generating PDF (2 / 8)…"),
                        onCancel = { cancelClicks++ },
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithTag("export-progress-popup").performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertEquals(1, cancelClicks)
    }

    @Test
    fun failedPopupDismissesOnClick() = runComposeUiTest {
        var dismissClicks = 0
        var status by mutableStateOf<ExportStatus?>(ExportStatus.Failed(FFMPEG_MISSING_MESSAGE))
        setContent {
            CompositionLocalProvider(LocalEaselColors provides EaselColors.light()) {
                Box(Modifier.size(640.dp, 360.dp)) {
                    status?.let { current ->
                        ExportProgressPopup(
                            status = current,
                            onDismiss = {
                                dismissClicks++
                                status = null
                            },
                        )
                    }
                }
            }
        }
        waitForIdle()

        onNodeWithTag("export-progress-message")
            .assertIsDisplayed()
            .assertTextEquals(FFMPEG_MISSING_MESSAGE)

        onNodeWithTag("export-dismiss-button").performClick()
        waitForIdle()
        assertEquals(1, dismissClicks)
        onNodeWithTag("export-progress-popup").assertDoesNotExist()
    }
}
