package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import dev.sebastiano.ciacola.inspector.insights.VisualCritiqueRunState
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class StudioVisualCritiqueUiTest {

    private fun popupRendersVisualCritiqueStates(isDark: Boolean) = runComposeUiTest {
        var state: VisualCritiqueRunState by mutableStateOf(VisualCritiqueRunState.Idle)
        var starts = 0
        var cancels = 0
        setContent {
            CiacolaJewelTheme(isDark = isDark) {
                Box(Modifier.size(420.dp, 420.dp)) {
                    HectorInsightsPopup(
                        level = InsightsLevel.All,
                        modelConfigured = true,
                        onSelectLevel = {},
                        onCheckDeck = {},
                        onCheckSlide = {},
                        onShowInIssues = {},
                        onConfigure = {},
                        onDismiss = {},
                        visualCritiqueState = state,
                        visualCritiqueAvailable = true,
                        onStartVisualCritique = { starts++ },
                        onCancelVisualCritique = { cancels++ },
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-hector-visual-critique").assertIsEnabled().performClick()
        assertEquals(1, starts)
        onNodeWithTag("ciacola-hector-visual-critique-status").assertDoesNotExist()
        capture("idle", isDark)

        state = VisualCritiqueRunState.Critiquing(done = 7, total = 20)
        waitForIdle()
        onNodeWithTag("ciacola-hector-visual-critique").assertIsNotEnabled()
        onNodeWithTag("ciacola-hector-visual-critique-status").assertIsDisplayed()
        capture("running", isDark)
        onNodeWithTag("ciacola-hector-visual-critique-cancel").performClick()
        assertEquals(1, cancels)

        state = VisualCritiqueRunState.Failed("Configured SystemOne model failed visual calibration.")
        waitForIdle()
        onNodeWithTag("ciacola-hector-visual-critique").assertIsEnabled()
        onNodeWithTag("ciacola-hector-visual-critique-cancel").assertDoesNotExist()
        capture("failed", isDark)
    }

    /** Saves the popup when the CIACOLA_HECTOR_SCREENSHOT_DIR environment variable is set, for manual review. */
    private fun androidx.compose.ui.test.ComposeUiTest.capture(name: String, isDark: Boolean) {
        val dir = System.getenv("CIACOLA_HECTOR_SCREENSHOT_DIR")?.takeIf { it.isNotBlank() } ?: return
        val image = onNodeWithTag("ciacola-hector-popup").captureToImage().toAwtImage()
        File(dir).mkdirs()
        ImageIO.write(image, "png", File(dir, "hector-visual-critique-$name-${if (isDark) "dark" else "light"}.png"))
    }

    @Test
    fun hectorPopupVisualCritiqueRowDark() = popupRendersVisualCritiqueStates(isDark = true)

    @Test
    fun hectorPopupVisualCritiqueRowLight() = popupRendersVisualCritiqueStates(isDark = false)
}
