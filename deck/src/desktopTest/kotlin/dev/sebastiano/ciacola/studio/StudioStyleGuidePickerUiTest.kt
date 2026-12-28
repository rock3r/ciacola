package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import dev.sebastiano.ciacola.inspector.insights.StudioStyleGuides
import dev.sebastiano.ciacola.inspector.insights.StyleGuideLibrary
import dev.sebastiano.ciacola.inspector.insights.StyleGuideNotice
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class, ExperimentalPathApi::class)
class StudioStyleGuidePickerUiTest {

    private val options = listOf(
        StyleGuideOption("seb", "Sebastiano's Presentation Style Guide", isPreset = true),
        StyleGuideOption("talks", "Conference talks style", isPreset = false),
    )

    private fun pickerShowsAndPicks(isDark: Boolean) = runComposeUiTest {
        var level by mutableStateOf(InsightsLevel.All)
        var model by mutableStateOf(StyleGuidePickerModel(options, selectedId = "seb"))
        val picked = mutableListOf<String>()
        var shown = 0
        val actions = StyleGuidePickerActions(
            onSelect = { id ->
                picked += id
                model = model.copy(selectedId = id)
            },
            onImport = {},
            onCreate = { model = model.copy(notice = StyleGuideNotice(StudioStyleGuides.CREATE_HANDOFF_NOTICE)) },
            onShown = { shown++ },
        )
        setContent {
            CiacolaJewelTheme(isDark = isDark) {
                Box(Modifier.size(420.dp, 520.dp)) {
                    HectorInsightsPopup(
                        level = level,
                        modelConfigured = true,
                        onSelectLevel = {},
                        onCheckDeck = {},
                        onCheckSlide = {},
                        onShowInIssues = {},
                        onConfigure = {},
                        onDismiss = {},
                        visualCritiqueAvailable = true,
                        styleGuidePicker = model,
                        styleGuideActions = actions,
                    )
                }
            }
        }
        waitForIdle()
        assertEquals(1, shown)
        onNodeWithTag("ciacola-hector-style-guide-selected", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextEquals("Sebastiano's Presentation Style Guide")
        onNodeWithTag("ciacola-hector-style-guide-notice", useUnmergedTree = true).assertDoesNotExist()

        onNodeWithTag("ciacola-hector-style-guide-dropdown").performClick()
        waitForIdle()
        onNodeWithTag("ciacola-hector-style-guide-option-talks", useUnmergedTree = true).assertIsDisplayed().performClick()
        waitForIdle()
        assertEquals(listOf("talks"), picked)
        onNodeWithTag("ciacola-hector-style-guide-selected", useUnmergedTree = true).assertTextEquals("Conference talks style")

        onNodeWithTag("ciacola-hector-style-guide-dropdown").performClick()
        waitForIdle()
        onNodeWithTag("ciacola-hector-style-guide-create", useUnmergedTree = true).assertIsDisplayed().performClick()
        waitForIdle()
        onNodeWithTag("ciacola-hector-style-guide-notice", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextEquals(StudioStyleGuides.CREATE_HANDOFF_NOTICE)
        capture(isDark)

        level = InsightsLevel.Structure
        waitForIdle()
        onNodeWithTag("ciacola-hector-style-guide").assertDoesNotExist()
    }

    /** Saves the popup when the CIACOLA_HECTOR_SCREENSHOT_DIR environment variable is set, for manual review. */
    private fun ComposeUiTest.capture(isDark: Boolean) {
        val dir = System.getenv("CIACOLA_HECTOR_SCREENSHOT_DIR")?.takeIf { it.isNotBlank() } ?: return
        val image = onNodeWithTag("ciacola-hector-popup").captureToImage().toAwtImage()
        File(dir).mkdirs()
        ImageIO.write(image, "png", File(dir, "hector-style-guide-${if (isDark) "dark" else "light"}.png"))
    }

    @Test
    fun hectorStyleGuidePickerDark() = pickerShowsAndPicks(isDark = true)

    @Test
    fun hectorStyleGuidePickerLight() = pickerShowsAndPicks(isDark = false)

    @Test
    fun `picker actions import the picked file and copy the create prompt`() {
        val root = Files.createTempDirectory("style-guide-actions")
        try {
            val state = StudioStyleGuides(StyleGuideLibrary(root.resolve("style-guides")))
            val file = root.resolve("talks.md").also { Files.writeString(it, "# Conference talks style") }
            var copied: String? = null
            val actions = styleGuidePickerActions(state, pickFile = { file }, copyText = { copied = it; true })
            actions.onImport()
            assertEquals("talks", state.selectedId)
            assertEquals("talks", StyleGuidePickerModel.from(state).selectedId)
            assertEquals("Conference talks style", StyleGuidePickerModel.from(state).selectedName)
            actions.onSelect("seb")
            assertEquals("seb", state.selectedId)
            actions.onCreate()
            assertEquals(StudioStyleGuides.createPrompt(), copied)
            assertEquals(StudioStyleGuides.CREATE_HANDOFF_NOTICE, state.notice?.message)

            val noClipboard = styleGuidePickerActions(state, pickFile = { null }, copyText = { false })
            val noticeBefore = state.notice
            noClipboard.onImport()
            assertEquals(noticeBefore, state.notice, "Cancelling the file picker changes nothing")
            noClipboard.onCreate()
            assertEquals(StyleGuideNotice(StudioStyleGuides.CREATE_HANDOFF_FAILED_NOTICE, isError = true), state.notice)
            assertTrue(StyleGuidePickerModel.from(state).options.first().isPreset)
        } finally {
            root.deleteRecursively()
        }
    }
}
