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
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class StudioInsightsTrendUiTest {

    private fun popupShowsTrendLine(isDark: Boolean) = runComposeUiTest {
        var checking by mutableStateOf(false)
        var summary: String? by mutableStateOf(null)
        setContent {
            CiacolaJewelTheme(isDark = isDark) {
                Box(Modifier.size(420.dp, 420.dp)) {
                    HectorInsightsPopup(
                        level = InsightsLevel.All,
                        modelConfigured = true,
                        isChecking = checking,
                        onSelectLevel = {},
                        onCheckDeck = {},
                        onCheckSlide = {},
                        onShowInIssues = {},
                        onConfigure = {},
                        onDismiss = {},
                        trendSummary = summary,
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-hector-trend").assertDoesNotExist()

        summary = "3 resolved · 1 new since last check"
        waitForIdle()
        onNodeWithTag("ciacola-hector-trend").assertIsDisplayed().assertTextEquals("3 resolved · 1 new since last check")
        capture(isDark)

        checking = true
        waitForIdle()
        onNodeWithTag("ciacola-hector-trend").assertDoesNotExist()
    }

    /** Saves the popup when the CIACOLA_HECTOR_SCREENSHOT_DIR environment variable is set, for manual review. */
    private fun androidx.compose.ui.test.ComposeUiTest.capture(isDark: Boolean) {
        val dir = System.getenv("CIACOLA_HECTOR_SCREENSHOT_DIR")?.takeIf { it.isNotBlank() } ?: return
        val image = onNodeWithTag("ciacola-hector-popup").captureToImage().toAwtImage()
        File(dir).mkdirs()
        ImageIO.write(image, "png", File(dir, "hector-trend-${if (isDark) "dark" else "light"}.png"))
    }

    @Test
    fun hectorPopupTrendLineDark() = popupShowsTrendLine(isDark = true)

    @Test
    fun hectorPopupTrendLineLight() = popupShowsTrendLine(isDark = false)
}
