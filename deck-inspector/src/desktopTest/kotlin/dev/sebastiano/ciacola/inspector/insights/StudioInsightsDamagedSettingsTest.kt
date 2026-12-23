package dev.sebastiano.ciacola.inspector.insights

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Insights settings that Studio could not read are kept, and the settings page says where. */
class StudioInsightsDamagedSettingsTest {

    @Test
    fun theWarningNamesTheCopyAfterTheDamagedFileIsReplaced() {
        val root = Files.createTempDirectory("ciacola-insights-damaged-")
        try {
            val paths = CiacolaAppPaths(
                configDir = Files.createDirectories(root.resolve("config")),
                cacheDir = root.resolve("cache"),
                logDir = root.resolve("logs"),
                dataDir = root.resolve("data"),
            )
            val damaged = """{"samples": """
            Files.writeString(paths.configDir.resolve(INSIGHTS_CONFIG_FILE_NAME), damaged)
            val deck = DeckDocument(id = "damaged", title = "Damaged", slides = listOf(SlideSpec(id = "s1", title = "S1")))
            val lint = DocumentDeckLintController(DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded))
            val controller = StudioInsightsController(lintController = lint, appPaths = paths)
            try {
                assertNotNull(controller.configLoadWarning)

                controller.selectLevel(InsightsLevel.Structure)

                assertEquals(damaged, Files.readString(paths.configDir.resolve("insights.corrupt.json")))
                assertTrue("insights.corrupt.json" in controller.configLoadWarning.orEmpty())
            } finally {
                controller.close()
                lint.close()
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
