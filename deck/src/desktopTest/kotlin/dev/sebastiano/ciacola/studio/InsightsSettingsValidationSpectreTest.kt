package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.inspector.insights.StudioInsightsController
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.event.KeyEvent
import java.nio.file.Files
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import org.jetbrains.skiko.hostOs
import org.junit.Rule

/**
 * In the real Studio window, the Insights settings fields flag a value Studio cannot use while the
 * author types: a red outline and a message under the field, in both themes (#221). The values
 * typed are placeholders.
 *
 * With `CIACOLA_SPECTRE_CAPTURE_DIR` set, each theme saves a window-only capture there.
 */
@OptIn(ExperimentalPathApi::class)
class InsightsSettingsValidationSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun invalidFieldsShowInlineErrorsInDarkTheme(): Unit = runSpectreTest(timeout = 120.seconds) {
        invalidFields(DeckThemePreset.StageDark, "dark")
    }

    @Test
    fun invalidFieldsShowInlineErrorsInLightTheme(): Unit = runSpectreTest(timeout = 120.seconds) {
        invalidFields(DeckThemePreset.KeynoteLight, "light")
    }

    private suspend fun invalidFields(preset: DeckThemePreset, theme: String) {
        val root = Files.createTempDirectory("ciacola-insights-validation-")
        try {
            val paths = CiacolaAppPaths(
                configDir = root.resolve("config"),
                cacheDir = root.resolve("cache"),
                logDir = root.resolve("logs"),
                dataDir = root.resolve("data"),
            )
            var settings: StudioInsightsController? = null
            val studio = qa.launchStudio(
                preset = preset,
                worker = "insights-validation-$theme",
                insightsSheet = { workspace -> InsightsSheet(workspace, paths) { settings = it } },
            )
            with(studio) {
                restOnBeat(sceneIndex = 0, frameIndex = 0)
                onUi { studioWorkspace.openInsightsSettings() }
                settle()
                automator.click(automator.waitForNode(tag = "ciacola-insights-advanced-toggle", timeout = 10.seconds))
                settle()
                val savedSamples = checkNotNull(settings).config.samples

                replaceText("ciacola-insights-endpoint-field", "localhost-placeholder:1234")
                replaceText("ciacola-insights-apikey-field", "op://")
                replaceText("ciacola-insights-samples-field", "40")

                for (tag in listOf("ciacola-insights-endpoint-error", "ciacola-insights-apikey-error", "ciacola-insights-samples-error")) {
                    automator.waitForNode(tag = tag, timeout = 5.seconds)
                }
                assertEquals(savedSamples, checkNotNull(settings).config.samples, "an out-of-range value is not saved")
                captureDir?.let { saveScreenshot("insights-settings-validation-$theme.png", dir = it) }
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private suspend fun QaStudio.replaceText(tag: String, value: String) {
        automator.click(automator.waitForNode(tag = tag, timeout = 5.seconds))
        settle()
        withHeldKey(if (hostOs.isMacOS) KeyEvent.VK_META else KeyEvent.VK_CONTROL) {
            input.keyPress(KeyEvent.VK_A)
            input.keyRelease(KeyEvent.VK_A)
        }
        settle()
        automator.typeText(value)
        settle()
    }

    @Composable
    private fun InsightsSheet(
        workspace: StudioWorkspaceController,
        paths: CiacolaAppPaths,
        onController: (StudioInsightsController) -> Unit,
    ) {
        val scope = rememberCoroutineScope()
        val controller = remember(workspace) {
            StudioInsightsController(lintController = workspace.lintController, appPaths = paths).also(onController)
        }
        StudioInsightsSettingsDialog(controller, scope, onClose = { workspace.closeInsightsSettings() })
    }
}
