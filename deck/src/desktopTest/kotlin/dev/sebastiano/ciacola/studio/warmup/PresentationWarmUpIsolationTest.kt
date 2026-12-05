package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.LocalStageInteractiveRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInteractiveRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The warm-up draws the same slides as the live stage. Inside [PresentationWarmUpIsolation] its
 * copy must not take over, move or remove the live stage's entries in the stage registries, which
 * Studio uses for selection bounds and hit testing.
 */
@OptIn(ExperimentalTestApi::class)
class PresentationWarmUpIsolationTest {

    @Test
    fun warmingTheDisplayedSlideLeavesTheLiveRegistriesUnchanged() = runComposeUiTest {
        val inspection = StageInspectionRegistry()
        val interactive = StageInteractiveRegistry()
        val store = createLoadedTestDeckStore()
        var showWarmCopy by mutableStateOf(false)
        var warmAnimatic: Animatic? = null
        lateinit var scope: CoroutineScope

        setContent {
            scope = rememberCoroutineScope()
            val config = remember {
                DocumentRenderConfig(themeName = "dark", specimens = AllDocumentDecks.foundation.specimens)
            }
            val liveSession = remember { RenderSession.forPresent(store, freeClockMillis = { 0L }) }
            val live = rememberDocumentStoryboard(session = liveSession, config = config)
            CompositionLocalProvider(
                LocalStageInspectionRegistry provides inspection,
                LocalStageInteractiveRegistry provides interactive,
            ) {
                Column {
                    Stage { Easel(rememberAnimatic(storyboard = { live })) }
                    if (showWarmCopy) {
                        PresentationWarmUpIsolation {
                            val warmSession = remember { RenderSession.forPresent(store, freeClockMillis = { 0L }) }
                            val warm = rememberDocumentStoryboard(session = warmSession, config = config)
                            val animatic = rememberAnimatic(storyboard = { warm })
                            warmAnimatic = animatic
                            Stage { Easel(animatic) }
                        }
                    }
                }
            }
        }

        waitForIdle()
        val before = snapshot(inspection, interactive)
        assertTrue(before.nodes.isNotEmpty(), "the live stage registers the displayed slide's nodes")

        showWarmCopy = true
        waitForIdle()
        assertEquals(before, snapshot(inspection, interactive), "a warm copy of the same slide changes nothing")

        // Like the warm-up: draw the displayed slide part-way through its first transition, then move
        // on to the other slides of the deck.
        val warm = checkNotNull(warmAnimatic)
        val states = warm.stateDescriptors
        val firstOnSlide = states.indexOfFirst { it.sceneIndex == 0 && it.frameIndex == 0 }.coerceAtLeast(0)
        for (segment in listOf(firstOnSlide, firstOnSlide + 1, states.lastIndex / 2, states.lastIndex - 1)) {
            if (segment !in 0 until states.lastIndex) continue
            for (fraction in listOf(0f, 0.5f)) {
                runOnIdle { scope.launch { warm.seekToSegment(segment, fraction, rebuildScene = false) } }
                waitForIdle()
                assertEquals(
                    before,
                    snapshot(inspection, interactive),
                    "the warm copy at segment $segment, fraction $fraction changes nothing",
                )
            }
        }

        showWarmCopy = false
        waitForIdle()
        assertEquals(before, snapshot(inspection, interactive), "removing the warm copy removes nothing")
    }

    @Composable
    private fun Stage(content: @Composable () -> Unit) {
        Box(Modifier.size(480.dp, 270.dp)) { content() }
    }

    private data class RegistrySnapshot(val nodes: Map<String, Any?>, val interactive: Map<String, Any?>)

    private fun snapshot(inspection: StageInspectionRegistry, interactive: StageInteractiveRegistry): RegistrySnapshot {
        val ids = inspection.nodes.keys.toSortedSet()
        return RegistrySnapshot(
            nodes = ids.associateWith { id -> inspection.nodes[id] to inspection.liveStageBoundsOf(id) },
            interactive = ids.associateWith { id -> interactive.entryFor(id) },
        )
    }
}
