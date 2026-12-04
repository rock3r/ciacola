package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import dev.sebastiano.ciacola.inspector.insights.VisualCritiqueRunState
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Structure, keyboard and tooltip checks for the Hector Insights popup built from stock Jewel controls. */
@OptIn(ExperimentalTestApi::class)
class StudioInsightsPopupUiTest {

    @Test
    fun visualCritiqueDisabledReasonNamesWhatToFixFirst() {
        assertNull(visualCritiqueDisabledReason(InsightsLevel.All, modelConfigured = true, available = true, running = false))
        assertEquals(
            "A visual critique is already running",
            visualCritiqueDisabledReason(InsightsLevel.All, modelConfigured = true, available = true, running = true),
        )
        assertEquals(
            "Set Insights to All to run a visual critique",
            visualCritiqueDisabledReason(InsightsLevel.Structure, modelConfigured = false, available = false, running = false),
        )
        assertEquals(
            "Configure a model to run a visual critique",
            visualCritiqueDisabledReason(InsightsLevel.All, modelConfigured = false, available = false, running = false),
        )
    }

    @Test
    fun checkSplitButtonKeepsJewelNaturalSize() = runComposeUiTest {
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 420.dp)) {
                    HectorInsightsPopup(
                        level = InsightsLevel.Structure,
                        modelConfigured = true,
                        onSelectLevel = {},
                        onCheckDeck = {},
                        onCheckSlide = {},
                        onShowInIssues = {},
                        onConfigure = {},
                        onDismiss = {},
                    )
                }
            }
        }
        waitForIdle()
        val popup = onNodeWithTag("ciacola-hector-popup").getBoundsInRoot()
        val button = onNodeWithTag("ciacola-hector-check-deck").getBoundsInRoot()
        val buttonWidth = button.right - button.left
        val popupWidth = popup.right - popup.left
        // Natural width: hugs "Check Deck" + chevron instead of filling the popup.
        assertTrue(buttonWidth < popupWidth * 0.75f, "Split button stretched: $buttonWidth of $popupWidth")
        // Natural height: Jewel's button min height (28 dp in Int UI), not a tall web-style box.
        assertTrue(button.bottom - button.top <= 30.dp, "Split button too tall: ${button.bottom - button.top}")
    }

    @Test
    fun keyboardWalksLevelSplitButtonAndLinkActions() = runComposeUiTest {
        var level by mutableStateOf(InsightsLevel.Structure)
        var checkSlides = 0
        var showIssues = 0
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 420.dp)) {
                    HectorInsightsPopup(
                        level = level,
                        modelConfigured = true,
                        onSelectLevel = { level = it },
                        onCheckDeck = {},
                        onCheckSlide = { checkSlides++ },
                        onShowInIssues = { showIssues++ },
                        onConfigure = {},
                        onDismiss = {},
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-hector-popup").assertIsFocused()

        // Tab 1: the Jewel SegmentedControl is one focus stop; → moves the selection.
        onNodeWithTag("ciacola-hector-popup").performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        onNode(isFocused()).performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        assertEquals(InsightsLevel.All, level)

        // Tab 2: the split button; ↓ opens its menu with Check This Slide.
        onNode(isFocused()).performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        onNodeWithTag("ciacola-hector-check-deck").assertIsFocused()
        onNodeWithTag("ciacola-hector-check-deck").performKeyInput { pressKey(Key.DirectionDown) }
        waitForIdle()
        onNodeWithTag("ciacola-hector-check-slide", useUnmergedTree = true).assertIsDisplayed().performClick()
        waitForIdle()
        assertEquals(1, checkSlides)

        // At All with a model, but a critique is not available here, so `Visual critique…` is
        // disabled and skipped: Tab from the split button lands on `Show in Issues`; Enter runs it.
        onNodeWithTag("ciacola-hector-visual-critique").assertIsNotEnabled()
        onNodeWithTag("ciacola-hector-check-deck").requestFocus()
        waitForIdle()
        onNodeWithTag("ciacola-hector-check-deck").performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        onNodeWithTag("ciacola-hector-show-issues").assertIsFocused()
        onNodeWithTag("ciacola-hector-show-issues").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(1, showIssues)
    }

    @Test
    fun disabledVisualCritiqueExplainsWhyInTooltip() = runComposeUiTest {
        setContent {
            CiacolaJewelTheme(isDark = false) {
                Box(Modifier.size(420.dp, 420.dp)) {
                    HectorInsightsPopup(
                        level = InsightsLevel.Structure,
                        modelConfigured = true,
                        onSelectLevel = {},
                        onCheckDeck = {},
                        onCheckSlide = {},
                        onShowInIssues = {},
                        onConfigure = {},
                        onDismiss = {},
                        visualCritiqueAvailable = false,
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-hector-visual-critique").assertIsNotEnabled()
        onNodeWithTag("ciacola-hector-show-issues").assertIsEnabled()
        onNodeWithTag("ciacola-hector-configure").assertIsEnabled()
        onNodeWithTag("ciacola-hector-visual-critique").performMouseInput { moveTo(center) }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodes(hasText("Set Insights to All to run a visual critique"), useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun capturePopupStatesForReview() = runComposeUiTest {
        val dir = System.getenv("CIACOLA_HECTOR_SCREENSHOT_DIR")?.takeIf { it.isNotBlank() } ?: return@runComposeUiTest
        var isDark by mutableStateOf(true)
        var level by mutableStateOf(InsightsLevel.Structure)
        var modelConfigured by mutableStateOf(true)
        setContent {
            CiacolaJewelTheme(isDark = isDark) {
                Box(Modifier.size(420.dp, 420.dp)) {
                    HectorInsightsPopup(
                        level = level,
                        modelConfigured = modelConfigured,
                        onSelectLevel = {},
                        onCheckDeck = {},
                        onCheckSlide = {},
                        onShowInIssues = {},
                        onConfigure = {},
                        onDismiss = {},
                        visualCritiqueAvailable = level == InsightsLevel.All && modelConfigured,
                    )
                }
            }
        }
        for (dark in listOf(true, false)) {
            for ((name, lvl, configured) in listOf(
                Triple("structure", InsightsLevel.Structure, true),
                Triple("all-no-model", InsightsLevel.All, false),
            )) {
                isDark = dark
                level = lvl
                modelConfigured = configured
                waitForIdle()
                val image = onNodeWithTag("ciacola-hector-popup").captureToImage().toAwtImage()
                File(dir).mkdirs()
                ImageIO.write(image, "png", File(dir, "hector-popup-$name-${if (dark) "dark" else "light"}.png"))
            }
        }
    }
}
