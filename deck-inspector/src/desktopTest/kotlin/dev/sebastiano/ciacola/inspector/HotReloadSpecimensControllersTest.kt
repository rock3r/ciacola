package dev.sebastiano.ciacola.inspector

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorUi
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.LintAuditScope
import dev.sebastiano.ciacola.inspector.lint.LintSeverityFilter
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

@OptIn(ExperimentalTestApi::class)
class HotReloadSpecimensControllersTest {

    private fun testDocument(): DeckDocument = DeckDocument(
        id = "inspector-hotreload",
        title = "Inspector Hot Reload",
        defaultTheme = "dark",
        themes = mapOf(
            "dark" to DeckThemeSpec(
                preset = "stageDark",
                colors = mapOf("canvas" to "#111827", "ink" to "#F8FAFC"),
            ),
        ),
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "Slide 1",
                background = Fill.Solid("#111827"),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "sp1",
                        frame = FrameSpec(x = 120.0, y = 120.0, w = 400.0, h = 240.0),
                        specimen = SpecimenPayload(ref = "demo.splitGauge"),
                    ),
                ),
            ),
        ),
    )

    private fun refreshedRegistry(): DeckSpecimenRegistry = deckSpecimens {
        specimen("demo.splitGauge", label = "Split Gauge") {
            float(name = "intensity", default = 0.5f, range = 0f..1f, label = "Intensity")
            content { Box(Modifier.fillMaxSize()) }
        }
    }

    @Test
    fun elementInspectorControllerUpdatesSpecimensInPlaceWithoutLosingSelection() = runComposeUiTest {
        val store = DeckDocumentStore(initialDocument = testDocument(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(
            store = store,
            specimens = DeckSpecimenRegistry.Empty,
            initialSlideId = "s1",
            initialBeat = 1,
        )
        controller.selectNode("sp1")
        assertNull(controller.selectedSpecimenDeclaration())

        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 640.dp)) {
                    DocumentElementInspectorUi(controller = controller)
                }
            }
        }
        waitForIdle()
        onNodeWithText("Intensity").assertDoesNotExist()

        val updated = refreshedRegistry()
        runOnIdle {
            controller.updateSpecimens(updated)
        }
        waitForIdle()

        assertSame(updated, controller.specimens)
        assertEquals("s1", controller.activeSlideId)
        assertEquals(1, controller.activeBeat)
        assertEquals("sp1", controller.selectedNodeId)
        assertEquals(setOf("sp1"), controller.selectedNodeIds)
        val decl = assertNotNull(controller.selectedSpecimenDeclaration())
        assertEquals("Split Gauge", decl.label)
        onNodeWithTag("ciacola-doc-inspector-sticky-header-title", useUnmergedTree = true).assertTextEquals("Split Gauge")
        onAllNodesWithText("Split Gauge").assertCountEquals(2)
        onNodeWithText("Intensity").assertIsDisplayed()
    }

    @Test
    fun lintControllerRebuildsEnginePreservesConfigAndClearsMissingSpecimenOnReaudit() = runBlocking {
        val store = DeckDocumentStore(initialDocument = testDocument(), initialLoad = DeckLoadState.Loaded)
        val deckDir = Path.of("/tmp/ciacola-test-deck")
        val assetsDir = Path.of("/tmp/ciacola-test-assets")
        val controller = DocumentDeckLintController(
            store = store,
            specimens = DeckSpecimenRegistry.Empty,
            deckDir = deckDir,
            assetsDir = assetsDir,
        )
        try {
            controller.severityFilter = LintSeverityFilter.ErrorsOnly
            controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark"))
            assertEquals(LintAuditScope.Slide, controller.auditScope)
            assertTrue(
                controller.issues.any { it.code == "UNKNOWN_SPECIMEN_REF" && "demo.splitGauge" in it.detail },
                "Expected UNKNOWN_SPECIMEN_REF before refresh; got ${controller.issues}",
            )

            val oldEngine = controller.engine
            val updated = refreshedRegistry()
            val reauditJob = controller.updateSpecimens(
                newSpecimens = updated,
                reauditScope = this,
                currentSlideIndex = 0,
                themeNames = listOf("dark"),
            )
            reauditJob?.join()

            assertNotSame(oldEngine, controller.engine)
            assertSame(updated, controller.engine.specimens)
            assertEquals(deckDir, controller.deckDir)
            assertEquals(assetsDir, controller.assetsDir)
            assertEquals(LintSeverityFilter.ErrorsOnly, controller.severityFilter)
            assertTrue(
                controller.issues.none { it.code == "UNKNOWN_SPECIMEN_REF" },
                "Expected UNKNOWN_SPECIMEN_REF cleared after updateSpecimens reaudit; got ${controller.issues}",
            )
        } finally {
            controller.close()
        }
    }

    @Test
    fun lintControllerUpdateSpecimensCancelsInFlightFullDeckAuditSafelyAndReaudits() = runBlocking {
        val multiSlideDoc = testDocument().copy(
            slides = listOf(
                testDocument().slides.first(),
                SlideSpec(
                    id = "s2",
                    title = "Slide 2",
                    background = Fill.Solid("#111827"),
                    nodes = listOf(
                        NodeSpec(
                            id = "sp2",
                            frame = FrameSpec(x = 120.0, y = 120.0, w = 400.0, h = 240.0),
                            specimen = SpecimenPayload(ref = "demo.splitGauge"),
                        ),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(initialDocument = multiSlideDoc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(
            store = store,
            specimens = DeckSpecimenRegistry.Empty,
        )
        try {
            val initialJob = controller.startFullDeckAudit(
                scope = this,
                themeNames = listOf("dark"),
                sliceBudgetMs = 0.0,
            )
            yield()
            assertTrue(controller.isAuditing || initialJob.isActive)

            val updated = refreshedRegistry()
            val reauditJob = controller.updateSpecimens(
                newSpecimens = updated,
                reauditScope = this,
                themeNames = listOf("dark"),
            )
            assertNotNull(reauditJob)
            initialJob.join()
            reauditJob.join()

            assertNull(controller.lastError)
            assertSame(updated, controller.engine.specimens)
            assertEquals(LintAuditScope.Deck, controller.auditScope)
            assertTrue(
                controller.issues.none { it.code == "UNKNOWN_SPECIMEN_REF" },
                "Expected UNKNOWN_SPECIMEN_REF cleared after in-flight audit restart; got ${controller.issues}",
            )
        } finally {
            controller.close()
        }
    }

    @Test
    fun lintControllerUpdateSpecimensWhilePausedResumesWithRefreshedSpecimens() = runBlocking {
        val store = DeckDocumentStore(initialDocument = testDocument(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(
            store = store,
            specimens = DeckSpecimenRegistry.Empty,
        )
        try {
            controller.startFullDeckAudit(scope = this, themeNames = listOf("dark")).join()
            assertEquals(LintAuditScope.Deck, controller.auditScope)
            assertTrue(controller.issues.any { it.code == "UNKNOWN_SPECIMEN_REF" })

            controller.pauseForPresenting()
            assertTrue(controller.isPaused)

            val updated = refreshedRegistry()
            val pausedUpdateJob = controller.updateSpecimens(
                newSpecimens = updated,
                reauditScope = this,
                themeNames = listOf("dark"),
            )
            assertNull(pausedUpdateJob)
            assertTrue(controller.hasPausedAudit)

            val resumedJob = controller.resumeAfterPresenting(this)
            assertNotNull(resumedJob)
            resumedJob.join()

            assertFalse(controller.isPaused)
            assertSame(updated, controller.engine.specimens)
            assertTrue(
                controller.issues.none { it.code == "UNKNOWN_SPECIMEN_REF" },
                "Expected resumed audit to use refreshed specimens; got ${controller.issues}",
            )
        } finally {
            controller.close()
        }
    }
}
