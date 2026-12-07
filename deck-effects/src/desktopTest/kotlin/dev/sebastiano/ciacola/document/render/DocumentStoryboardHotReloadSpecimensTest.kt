package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import dev.bnorm.storyboard.text.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.HotReloadCompositionRecovery
import dev.sebastiano.ciacola.document.SpecimenCodeReloads
import dev.sebastiano.ciacola.document.SpecimenFailure
import dev.sebastiano.ciacola.document.SpecimenFailures
import dev.sebastiano.ciacola.document.deckSpecimens
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@OptIn(ExperimentalTestApi::class)
class DocumentStoryboardHotReloadSpecimensTest {

    @BeforeTest
    fun resetReloadState() = SpecimenCodeReloads.resetForTesting()

    @AfterTest
    fun restoreReloadState() {
        SpecimenCodeReloads.resetForTesting()
        HotReloadCompositionRecovery.setHotReloadModeForTesting(false)
    }

    /**
     * Reproduces the reported reload: the new code adds a handle captured by `content {}`, which
     * changes the JVM signature of the synthetic lambda method, so calling the old lambda throws
     * `NoSuchMethodError`. Here the old content throws that error once the "classes" are redefined,
     * and a state it reads stands in for the hot-reload group invalidation. The config keeps the old
     * registry, as the live config holder does until its `SideEffect` runs.
     */
    @Test
    fun reloadWithChangedHandleCountRendersFreshContentAndNeverCallsTheOldLambda() = runComposeUiTest {
        val store = DeckDocumentStore(initialDocument = specimenDeck("demo.reloading"), initialLoad = DeckLoadState.Loaded)
        var classesRedefined = false
        var staleCallsAfterReload = 0
        var dirtyScopeTick by mutableStateOf(0)
        val oldRegistry = deckSpecimens {
            specimen("demo.reloading") {
                val first = float("first", 1f, 0f..2f)
                content {
                    check(dirtyScopeTick >= 0) // The old lambda's group, which hot reload invalidates.
                    if (classesRedefined) {
                        staleCallsAfterReload++
                        throw NoSuchMethodError("lambda\$0(ParamHandle, SpecimenScope, Composer, int)")
                    }
                    Text("Old content ${first()}")
                }
            }
        }
        val animatic = mountSpecimenSlide(store, oldRegistry)
        onNodeWithText("Old content 1.0").assertIsDisplayed()
        assertEquals(Storyboard.Index(1, 0), animatic.currentIndex)

        runOnIdle {
            // What the after-reload hook does on the UI thread, before any recomposition.
            classesRedefined = true
            SpecimenCodeReloads.beginReload()
            val newRegistry = deckSpecimens {
                specimen("demo.reloading") {
                    val first = float("first", 1f, 0f..2f)
                    val second = float("second", 0.5f, 0f..1f)
                    content { Text("New content ${first()} + ${second()}") }
                }
            }
            SpecimenCodeReloads.installFreshLookup { id -> newRegistry.find(id) }
            SpecimenCodeReloads.publish()
            dirtyScopeTick++
        }
        waitForIdle()

        onNodeWithText("New content 1.0 + 0.5").assertIsDisplayed()
        onNodeWithText("Old content 1.0").assertDoesNotExist()
        assertEquals(0, staleCallsAfterReload)
        assertEquals(Storyboard.Index(1, 0), animatic.currentIndex)
    }

    @Test
    fun staleDeclarationWithoutARebuiltOneShowsAReloadingCardInsteadOfCallingIt() = runComposeUiTest {
        val store = DeckDocumentStore(initialDocument = specimenDeck("demo.gone"), initialLoad = DeckLoadState.Loaded)
        var calls = 0
        val registry = deckSpecimens {
            specimen("demo.gone") {
                content {
                    calls++
                    Text("Gone content")
                }
            }
        }
        mountSpecimenSlide(store, registry)
        val callsBeforeReload = calls
        runOnIdle {
            SpecimenCodeReloads.beginReload()
            SpecimenCodeReloads.publish()
        }
        waitForIdle()
        onNodeWithText("Reloading specimen").assertIsDisplayed()
        onNodeWithText("Gone content").assertDoesNotExist()
        assertEquals(callsBeforeReload, calls)
    }

    /** A specimen that throws in a hot-reload run gets an error card; the rest keeps updating. */
    @Test
    fun throwingSpecimenInHotReloadRunShowsErrorCardAndTheStageKeepsUpdating() = runComposeUiTest {
        SpecimenCodeReloads.isHotReloadSession = true
        HotReloadCompositionRecovery.setHotReloadModeForTesting(true)
        val reported = mutableListOf<SpecimenFailure>()
        SpecimenFailures.onFailureReported = { reported += it }
        val store = DeckDocumentStore(initialDocument = specimenDeck("demo.broken"), initialLoad = DeckLoadState.Loaded)
        var broken by mutableStateOf(false)
        var outsideText by mutableStateOf("Outside text 1")
        val registry = deckSpecimens {
            specimen("demo.broken") {
                content {
                    check(!broken) { "Deliberate specimen failure" }
                    Text("Healthy specimen")
                }
            }
        }
        mountSpecimenSlide(store, registry) { Text(outsideText) }
        onNodeWithText("Healthy specimen").assertIsDisplayed()

        runOnIdle { broken = true }
        waitForIdle()
        // Only the content lambda reads `broken`, so it recomposes on its own and the renderer's
        // wrapper never sees the error. The recomposer holds it instead.
        assertTrue(HotReloadCompositionRecovery.currentErrors().isNotEmpty())
        assertTrue(reported.isEmpty())

        // What the Studio watchdog does on the UI thread once the failed frame has unwound.
        val recovered = runOnIdle { HotReloadCompositionRecovery.recoverSpecimenFailures() }
        waitForIdle()
        assertEquals("demo.broken", recovered.single().specimenId)
        assertEquals("IllegalStateException", recovered.single().exceptionType)
        assertTrue(HotReloadCompositionRecovery.currentErrors().isEmpty())
        onNodeWithText("Specimen failed: IllegalStateException").assertIsDisplayed()
        onNodeWithText("demo.broken").assertIsDisplayed()
        onNodeWithText("Healthy specimen").assertDoesNotExist()

        runOnIdle { outsideText = "Outside text 2" }
        waitForIdle()
        onNodeWithText("Outside text 2").assertIsDisplayed()
    }

    /** Codex review on #472: only the specimen that threw gets the card, not its sibling. */
    @Test
    fun onlyTheThrowingSpecimenOfTwoFromOneBuilderGetsTheErrorCard() = runComposeUiTest {
        SpecimenCodeReloads.isHotReloadSession = true
        HotReloadCompositionRecovery.setHotReloadModeForTesting(true)
        val store = DeckDocumentStore(
            initialDocument = specimenDeck("demo.healthy", "demo.flaky"),
            initialLoad = DeckLoadState.Loaded,
        )
        var broken by mutableStateOf(false)
        var firstText by mutableStateOf("First specimen 1")
        val registry = buildTwoSpecimens(secondBroken = { broken }, firstText = { firstText })
        mountSpecimenSlide(store, registry)
        onNodeWithText("First specimen 1").assertIsDisplayed()
        onNodeWithText("Second specimen").assertIsDisplayed()

        runOnIdle { broken = true }
        waitForIdle()
        val recovered = runOnIdle { HotReloadCompositionRecovery.recoverSpecimenFailures() }
        waitForIdle()

        assertEquals(listOf("demo.flaky"), recovered.map { it.specimenId })
        onNodeWithText("Specimen failed: IllegalStateException").assertIsDisplayed()
        onNodeWithText("demo.flaky").assertIsDisplayed()
        onNodeWithText("Second specimen").assertDoesNotExist()
        onNodeWithText("demo.healthy").assertDoesNotExist()
        runOnIdle { firstText = "First specimen 2" }
        waitForIdle()
        onNodeWithText("First specimen 2").assertIsDisplayed()
    }

    @Test
    fun specimenThatThrowsWhenItFirstAppearsIsReportedByTheRenderer() = runComposeUiTest {
        SpecimenCodeReloads.isHotReloadSession = true
        HotReloadCompositionRecovery.setHotReloadModeForTesting(true)
        val reported = mutableListOf<SpecimenFailure>()
        SpecimenFailures.onFailureReported = { reported += it }
        val store = DeckDocumentStore(initialDocument = specimenDeck("demo.eager"), initialLoad = DeckLoadState.Loaded)
        val registry = deckSpecimens {
            specimen("demo.eager") {
                content { throw IllegalArgumentException("Deliberate first-frame failure") }
            }
        }
        mountSpecimenSlide(store, registry)
        assertEquals("demo.eager", reported.single().specimenId)
        assertEquals("IllegalArgumentException", reported.single().exceptionType)

        runOnIdle { HotReloadCompositionRecovery.recover(beforeRetry = { SpecimenFailures.markFailed(reported.single()) }) }
        waitForIdle()
        assertTrue(HotReloadCompositionRecovery.currentErrors().isEmpty())
        onNodeWithText("Specimen failed: IllegalArgumentException").assertIsDisplayed()
    }

    @Test
    fun recordedFailureIsIgnoredOutsideHotReloadRuns() = runComposeUiTest {
        val store = DeckDocumentStore(initialDocument = specimenDeck("demo.normal"), initialLoad = DeckLoadState.Loaded)
        val registry = deckSpecimens {
            specimen("demo.normal") { content { Text("Normal specimen") } }
        }
        SpecimenFailures.markFailed(SpecimenFailure("demo.normal", 0, IllegalStateException("not shown")))
        mountSpecimenSlide(store, registry)
        onNodeWithText("Normal specimen").assertIsDisplayed()
        onNodeWithText("Specimen failed: IllegalStateException").assertDoesNotExist()
    }

    /** Mounts [store] on an Easel and moves to the specimen slide. */
    private fun androidx.compose.ui.test.ComposeUiTest.mountSpecimenSlide(
        store: DeckDocumentStore,
        specimens: DeckSpecimenRegistry,
        extra: @androidx.compose.runtime.Composable () -> Unit = {},
    ): Animatic {
        lateinit var animatic: Animatic
        lateinit var scope: CoroutineScope
        setContent {
            val session = remember { RenderSession.forPresent(store, freeClockMillis = { 0L }) }
            val storyboard = rememberDocumentStoryboard(
                session = session,
                config = DocumentRenderConfig(themeName = "dark", specimens = specimens),
            )
            scope = rememberCoroutineScope()
            Box(Modifier.size(960.dp, 540.dp)) {
                animatic = rememberAnimatic(storyboard = { storyboard })
                Easel(animatic)
                extra()
            }
        }
        waitForIdle()
        runOnIdle { scope.launch { animatic.jumpTo(Storyboard.Index(1, 0)) } }
        waitForIdle()
        return animatic
    }

    private fun specimenDeck(vararg refs: String) = DeckDocument(
        id = "hotreload-${refs.first()}",
        defaultTheme = "dark",
        themes = mapOf(
            "dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("canvas" to "#111827", "ink" to "#F8FAFC")),
        ),
        slides = listOf(
            SlideSpec(id = "s1", title = "Slide 1", background = Fill.Solid("#111827")),
            SlideSpec(
                id = "s2",
                title = "Slide 2",
                background = Fill.Solid("#111827"),
                nodes = refs.mapIndexed { index, ref ->
                    NodeSpec(
                        id = "sp${index + 1}",
                        frame = FrameSpec(x = 120.0 + index * 700.0, y = 120.0, w = 600.0, h = 300.0),
                        specimen = SpecimenPayload(ref = ref),
                    )
                },
            ),
        ),
    )

    /** Two specimens declared by one builder function, like the ones of a real deck. */
    private fun buildTwoSpecimens(secondBroken: () -> Boolean, firstText: () -> String) = deckSpecimens {
        specimen("demo.healthy") {
            content { Text(firstText()) }
        }
        specimen("demo.flaky") {
            content {
                check(!secondBroken()) { "Deliberate failure of the second specimen" }
                Text("Second specimen")
            }
        }
    }

    @Test
    fun updatingConfigSpecimensInPlaceReplacesMissingPlaceholderWithoutResettingAnimatic() = runComposeUiTest {
        val doc = DeckDocument(
            id = "storyboard-hotreload",
            defaultTheme = "dark",
            themes = mapOf(
                "dark" to DeckThemeSpec(
                    preset = "stageDark",
                    colors = mapOf("canvas" to "#111827", "ink" to "#F8FAFC"),
                ),
            ),
            slides = listOf(
                SlideSpec(id = "s1", title = "Slide 1", background = Fill.Solid("#111827")),
                SlideSpec(
                    id = "s2",
                    title = "Slide 2",
                    background = Fill.Solid("#111827"),
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "sp1",
                            frame = FrameSpec(x = 120.0, y = 120.0, w = 600.0, h = 300.0),
                            specimen = SpecimenPayload(ref = "demo.hotWidget"),
                        ),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(initialDocument = doc, initialLoad = DeckLoadState.Loaded)
        var specimensState by mutableStateOf(DeckSpecimenRegistry.Empty)
        lateinit var builtStoryboard: Storyboard
        lateinit var animatic: Animatic
        lateinit var scope: CoroutineScope

        setContent {
            val session = remember { RenderSession.forPresent(store, freeClockMillis = { 0L }) }
            val storyboard = rememberDocumentStoryboard(
                session = session,
                config = DocumentRenderConfig(
                    themeName = "dark",
                    specimens = specimensState,
                ),
            )
            builtStoryboard = storyboard
            scope = rememberCoroutineScope()
            Box(Modifier.size(960.dp, 540.dp)) {
                animatic = rememberAnimatic(storyboard = { storyboard })
                Easel(animatic)
            }
        }

        waitForIdle()
        val initialStoryboard = builtStoryboard

        // Navigate to Slide 2, Beat 1 before hot reload.
        runOnIdle { scope.launch { animatic.jumpTo(Storyboard.Index(1, 1)) } }
        waitForIdle()
        assertEquals(Storyboard.Index(1, 1), animatic.currentIndex)
        onNodeWithText("Missing specimen: demo.hotWidget").assertIsDisplayed()

        // Hot-reload specimen registry in place -> stage renders live specimen without rebuilding Storyboard or resetting Animatic.
        runOnIdle {
            specimensState = deckSpecimens {
                specimen("demo.hotWidget", label = "Hot Widget") {
                    content {
                        Box(Modifier.fillMaxSize()) {
                            Text("Live Hot Widget Rendered")
                        }
                    }
                }
            }
        }
        waitForIdle()

        assertSame(initialStoryboard, builtStoryboard)
        assertEquals(Storyboard.Index(1, 1), animatic.currentIndex)
        onNodeWithText("Missing specimen: demo.hotWidget").assertDoesNotExist()
        onNodeWithText("Live Hot Widget Rendered").assertIsDisplayed()
    }
}
