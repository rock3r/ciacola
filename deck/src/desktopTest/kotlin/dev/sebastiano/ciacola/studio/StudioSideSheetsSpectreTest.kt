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
import java.awt.Rectangle
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * The Deck Theme and Insights settings sheets in the full Studio window, in both themes (#217).
 *
 * Each sheet is a docked side panel: it starts right under the App Bar and runs to the bottom of
 * the workspace, with no inset and no drop shadow. A sheet with a top inset let the inspector's
 * focus ring show above it (#193).
 *
 * With `CIACOLA_SPECTRE_CAPTURE_DIR` set, each case saves a window-only capture there.
 */
class StudioSideSheetsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun deckThemeSheetInDarkTheme(): Unit = runSpectreTest(timeout = 120.seconds) {
        sheet(DeckThemePreset.StageDark, Sheet.DeckTheme)
    }

    @Test
    fun deckThemeSheetInLightTheme(): Unit = runSpectreTest(timeout = 120.seconds) {
        sheet(DeckThemePreset.KeynoteLight, Sheet.DeckTheme)
    }

    @Test
    fun insightsSettingsSheetInDarkTheme(): Unit = runSpectreTest(timeout = 120.seconds) {
        sheet(DeckThemePreset.StageDark, Sheet.Insights)
    }

    @Test
    fun insightsSettingsSheetInLightTheme(): Unit = runSpectreTest(timeout = 120.seconds) {
        sheet(DeckThemePreset.KeynoteLight, Sheet.Insights)
    }

    private enum class Sheet(val tag: String, val fileName: String) {
        DeckTheme("ciacola-theme-sheet", "deck-theme-sheet"),
        Insights("ciacola-insights-settings-sheet", "insights-settings-sheet"),
    }

    private suspend fun sheet(preset: DeckThemePreset, sheet: Sheet) {
        val theme = if (preset == DeckThemePreset.KeynoteLight) "light" else "dark"
        val paths = Files.createTempDirectory("ciacola-side-sheets-").let { root ->
            CiacolaAppPaths(
                configDir = root.resolve("config"),
                cacheDir = root.resolve("cache"),
                logDir = root.resolve("logs"),
                dataDir = root.resolve("data"),
            )
        }
        with(qa.launchStudio(preset = preset, worker = "side-sheets-$theme", insightsSheet = { InsightsSheet(it, paths) })) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            onUi {
                when (sheet) {
                    Sheet.DeckTheme -> studioWorkspace.themeSheetOpen = true
                    Sheet.Insights -> studioWorkspace.openInsightsSettings()
                }
            }
            settle()
            val sheetBounds = bounds(sheet.tag)
            val appBar = bounds("ciacola-studio-app-bar")
            val shell = bounds("ciacola-studio-shell")
            println("SIDE_SHEET $theme ${sheet.name} sheet=$sheetBounds appBar=$appBar shell=$shell")
            capture("${sheet.fileName}-$theme.png")

            val appBarBottom = appBar.y + appBar.height
            assertTrue(
                sheetBounds.y <= appBarBottom + 1,
                "${sheet.name} starts right under the App Bar (top ${sheetBounds.y}, App Bar bottom $appBarBottom)",
            )
            val shellBottom = shell.y + shell.height
            assertTrue(
                sheetBounds.y + sheetBounds.height >= shellBottom - 1,
                "${sheet.name} runs to the bottom of the workspace (bottom ${sheetBounds.y + sheetBounds.height}, " +
                    "workspace bottom $shellBottom)",
            )
        }
    }

    private suspend fun QaStudio.bounds(tag: String): Rectangle =
        checkNotNull(automator.waitForNode(tag = tag, timeout = 10.seconds).boundsOnScreen) { "$tag has no bounds" }

    @Composable
    private fun InsightsSheet(workspace: StudioWorkspaceController, paths: CiacolaAppPaths) {
        val scope = rememberCoroutineScope()
        val controller = remember(workspace) {
            StudioInsightsController(lintController = workspace.lintController, appPaths = paths)
        }
        StudioInsightsSettingsSheet(controller, scope, onClose = { workspace.closeInsightsSettings() })
    }
}
