package dev.sebastiano.ciacola.decks

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.ZoomPayload
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreEntry
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreScope
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.DocumentLintSource
import dev.sebastiano.ciacola.inspector.lint.LintSeverity
import dev.sebastiano.ciacola.inspector.lint.PlaybackFrameBudgetThresholds
import dev.sebastiano.ciacola.inspector.lint.PlaybackInsightRules
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.ciacola.studio.StudioPlaybackPerformanceTracker
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.awt.EventQueue
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@OptIn(ExperimentalPathApi::class, ExperimentalTestApi::class)
class DeckPlaybackPerformanceIntegrationTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun captureStdout(block: () -> Int): Pair<Int, String> {
        val prev = System.out
        val baos = ByteArrayOutputStream()
        val ps = PrintStream(baos, true, StandardCharsets.UTF_8)
        System.setOut(ps)
        return try {
            val code = block()
            ps.flush()
            code to baos.toString(StandardCharsets.UTF_8)
        } finally {
            System.setOut(prev)
        }
    }

    private fun sampleDeckJson(id: String): String = """
        {
          "format": 1,
          "id": "$id",
          "title": "Playback Perf CLI Deck",
          "defaultTheme": "dark",
          "themes": {
            "dark": {
              "preset": "stageDark",
              "colors": {
                "background": "#111827",
                "foreground": "#F8FAFC",
                "accent": "#FF6B5E"
              }
            }
          },
          "slides": [
            {
              "id": "s1",
              "title": "Static Idle",
              "transition": { "type": "none" },
              "beats": [{}],
              "nodes": [
                {
                  "id": "s1:title",
                  "frame": { "x": 128, "y": 240, "w": 800, "h": 90 },
                  "text": { "value": "Static Idle Slide", "style": "title" }
                }
              ]
            },
            {
              "id": "s2",
              "title": "Animated Transition",
              "beats": [{}, {}],
              "nodes": [
                {
                  "id": "s2:heading",
                  "frame": { "x": 128, "y": 240, "w": 900, "h": 100 },
                  "text": { "value": "Motion hotspot", "style": "title" },
                  "builds": [
                    { "kind": "enter", "beat": 1, "effect": "fadeMove", "direction": "up", "durationMs": 450 }
                  ]
                }
              ]
            }
          ]
        }
    """.trimIndent()

    @Test
    fun cliPlaybackCheckEmitsJsonFindingAndHonorsFrameBudgetAndIgnoreSidecar() {
        val tmpDir = Files.createTempDirectory("playback-cli-test")
        try {
            val deckFile = tmpDir.resolve("perf-cli.deck.json")
            deckFile.writeText(sampleDeckJson("perf-cli"), StandardCharsets.UTF_8)

            // Tight frame budget (0.01 ms) deterministically flags the active transition on s2
            // while still leaving static 0 Hz slide s1 unflagged.
            val (codeFail, outFail) = captureStdout {
                DeckAgentCli.runCli(
                    arrayOf(
                        "--lint",
                        "--deck=${deckFile.toAbsolutePath()}",
                        "--playback-check",
                        "--frame-budget-ms=0.0001",
                        "--insights=structure",
                        "--json",
                        "--fail-on=insight",
                    ),
                )
            }
            assertEquals(1, codeFail, "Expected non-zero exit with --fail-on=insight when playback drops: $outFail")
            val parsedFail = json.parseToJsonElement(outFail).jsonObject
            val issues = parsedFail["issues"]!!.jsonArray.map { it.jsonObject }
            val playbackIssues = issues.filter { it["code"]?.jsonPrimitive?.content == PlaybackInsightRules.FRAME_BUDGET_DROP }
            assertTrue(playbackIssues.isNotEmpty(), "Expected FRAME_BUDGET_DROP issue in JSON output: $outFail")
            assertTrue(playbackIssues.all { it["slideId"]?.jsonPrimitive?.content != "s1" }, "Static slide s1 must never be flagged")
            assertEquals("insight", playbackIssues.first()["severity"]?.jsonPrimitive?.content)
            assertEquals(DocumentLintSource.PlaybackPerformance.name, playbackIssues.first()["source"]?.jsonPrimitive?.content)

            // Relaxed frame budget threshold (e.g. for slower software-rendered CI runners) passes cleanly.
            val (codeRelaxed, outRelaxed) = captureStdout {
                DeckAgentCli.runCli(
                    arrayOf(
                        "--lint",
                        "--deck=${deckFile.toAbsolutePath()}",
                        "--playback-check",
                        "--frame-budget-ms=5000.0",
                        "--insights=structure",
                        "--json",
                    ),
                )
            }
            assertEquals(0, codeRelaxed, "Relaxed frame budget must pass: $outRelaxed")
            val relaxedPlayback = json.parseToJsonElement(outRelaxed).jsonObject["issues"]!!.jsonArray
                .filter { it.jsonObject["code"]?.jsonPrimitive?.content == PlaybackInsightRules.FRAME_BUDGET_DROP }
            assertTrue(relaxedPlayback.isEmpty())

            // Adding a slide-level ignore in <deckId>.insights-ignores.json suppresses the CLI finding.
            val ignoreStore = InsightsIgnoreStore(InsightsIgnoreStore.sidecarPathForDeckFile(deckFile))
            val entry = InsightsIgnoreEntry(
                rule = PlaybackInsightRules.FRAME_BUDGET_DROP,
                scope = InsightsIgnoreScope.Slide,
                slideId = "s2",
                note = "Accepted heavy transition",
            )
            ignoreStore.update { current -> current.copy(ignores = current.ignores + entry) }
            val (_, outIgnored) = captureStdout {
                DeckAgentCli.runCli(
                    arrayOf(
                        "--lint",
                        "--deck=${deckFile.toAbsolutePath()}",
                        "--playback-check",
                        "--frame-budget-ms=0.0001",
                        "--insights=structure",
                        "--json",
                    ),
                )
            }
            val ignoredPlayback = json.parseToJsonElement(outIgnored).jsonObject["issues"]!!.jsonArray
                .filter { it.jsonObject["code"]?.jsonPrimitive?.content == PlaybackInsightRules.FRAME_BUDGET_DROP }
            assertTrue(ignoredPlayback.isEmpty(), "Ignore sidecar must suppress FRAME_BUDGET_DROP: $outIgnored")
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun cliPlaybackCheckMeasuresTheDefaultThemeEvenWhenItIsNotTheFirst() {
        val tmpDir = Files.createTempDirectory("playback-cli-theme-test")
        try {
            val deckFile = tmpDir.resolve("perf-theme.deck.json")
            val darkFirst = sampleDeckJson("perf-theme")
                .replace("\"defaultTheme\": \"dark\"", "\"defaultTheme\": \"light\"")
                .replace("\"themes\": {", "\"themes\": {\n    \"unused\": { \"preset\": \"stageDark\" },\n    \"light\": { \"preset\": \"keynoteLight\" },")
            deckFile.writeText(darkFirst, StandardCharsets.UTF_8)
            fun measuredThemes(vararg extra: String): Set<String?> {
                val (_, out) = captureStdout {
                    DeckAgentCli.runCli(
                        arrayOf("--lint", "--deck=${deckFile.toAbsolutePath()}", "--playback-check", "--frame-budget-ms=0.0001", "--json", *extra),
                    )
                }
                return json.parseToJsonElement(out).jsonObject["issues"]!!.jsonArray.map { it.jsonObject }
                    .filter { it["code"]?.jsonPrimitive?.content == PlaybackInsightRules.FRAME_BUDGET_DROP }
                    .mapTo(HashSet()) { it["themeName"]?.jsonPrimitive?.content }
            }
            assertEquals(setOf<String?>("light"), measuredThemes())
            assertEquals(setOf<String?>("dark"), measuredThemes("--theme=dark"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun cliPlaybackCheckReportsBackendAndMeasuresOnGpuWhenAvailable() {
        // Probe the host GPU first, so the test knows which backend the CLI should report.
        val gpuLabel = runCatching { OffscreenGpuContext.forHost().use { it.apiLabel } }.getOrNull()
        val tmpDir = Files.createTempDirectory("playback-cli-gpu-test")
        try {
            val deckFile = tmpDir.resolve("perf-gpu.deck.json")
            deckFile.writeText(sampleDeckJson("perf-gpu"), StandardCharsets.UTF_8)
            fun lint(vararg extra: String) = captureStdout {
                DeckAgentCli.runCli(
                    arrayOf(
                        "--lint",
                        "--deck=${deckFile.toAbsolutePath()}",
                        "--playback-check",
                        "--frame-budget-ms=0.0001",
                        "--insights=structure",
                        "--json",
                        *extra,
                    ),
                )
            }

            val (_, outRaster) = lint()
            assertEquals("raster", json.parseToJsonElement(outRaster).jsonObject["playbackBackend"]?.jsonPrimitive?.content)

            val (_, outGpu) = lint("--playback-backend=gpu")
            val report = json.parseToJsonElement(outGpu).jsonObject
            val backend = report["playbackBackend"]?.jsonPrimitive?.content
            if (gpuLabel == null) {
                assertEquals("raster", backend, "No GPU context: the check must fall back to raster: $outGpu")
                assertTrue(report["playbackBackendFallback"]?.jsonPrimitive?.content.orEmpty().isNotBlank())
                return
            }
            assertEquals("gpu ($gpuLabel)", backend, outGpu)
            val playbackIssues = report["issues"]!!.jsonArray
                .filter { it.jsonObject["code"]?.jsonPrimitive?.content == PlaybackInsightRules.FRAME_BUDGET_DROP }
            assertTrue(playbackIssues.isNotEmpty(), "GPU frames must be measured against the budget: $outGpu")
            assertTrue(playbackIssues.all { it.jsonObject["slideId"]?.jsonPrimitive?.content != "s1" })
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun gpuPlaybackRendererFallsBackToRasterWhenNoContext() {
        val composedOnEventThread = mutableListOf<Boolean>()
        val selection = createPlaybackFrameRenderer(
            requested = PlaybackBackend.Gpu,
            widthPx = 64,
            heightPx = 64,
            density = androidx.compose.ui.unit.Density(1f),
            gpuContextFactory = { error("no GPU here") },
        ) {
            SideEffect { composedOnEventThread += EventQueue.isDispatchThread() }
        }
        selection.renderer.use { renderer ->
            renderer.hasInvalidations()
            renderer.renderFrame(0L)
            assertEquals("raster", renderer.label)
        }
        // The raster scene races Compose's event-thread layout callbacks unless it runs there too.
        assertTrue(composedOnEventThread.isNotEmpty() && composedOnEventThread.all { it }, "$composedOnEventThread")
        assertTrue(selection.fallbackReason.orEmpty().contains("no GPU here"), selection.fallbackReason.toString())
        assertEquals(PlaybackBackend.Gpu, PlaybackBackend.parse(" GPU "))
    }

    @Test
    fun studioPresentModeRecordsSilentlyAndPublishesOnlyOnExit() = runComposeUiTest {
        val doc = DeckDocument(
            id = "present-perf-doc",
            title = "Present Perf Test",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("background" to "#111827", "foreground" to "#F8FAFC"))),
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    title = "Looping Specimen",
                    background = Fill.Solid("#111827"),
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "s1:shader",
                            frame = FrameSpec(x = 128.0, y = 200.0, w = 800.0, h = 400.0),
                            specimen = SpecimenPayload(ref = "test.loop"),
                        ),
                    ),
                ),
            ),
        )
        val specimens = dev.sebastiano.ciacola.document.deckSpecimens {
            specimen("test.loop") {
                loop(name = "time", label = "Loop", periodMs = 1_000L)
                content { }
            }
        }
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val lintController = DocumentDeckLintController(store, specimens = specimens)
        val elementController = DocumentElementInspectorController(store)
        val themeController = DocumentThemeInspectorController(store)
        val timelineController = DocumentTimelineController(store, specimens = specimens)
        var workspaceRef: StudioWorkspaceController? = null
        var fakeClockNs = 0L
        val tracker = StudioPlaybackPerformanceTracker(
            thresholds = PlaybackFrameBudgetThresholds(targetFrameBudgetMs = 16.67),
            nanoTimeProvider = { fakeClockNs },
        )

        setContent {
            CiacolaJewelTheme(isDark = true) {
                val workspace = remember {
                    StudioWorkspaceController(
                        store = store,
                        timelineController = timelineController,
                        elementController = elementController,
                        themeController = themeController,
                        lintController = lintController,
                    ).apply {
                        switchMode(StudioMode.Present)
                    }
                }
                workspaceRef = workspace
                tracker.currentDocument = doc
                tracker.currentSpecimens = specimens
                tracker.currentThemeName = "dark"
                tracker.currentInsightsEnabled = true

                val isPresenting = workspace.isAudiencePresenting
                LaunchedEffect(isPresenting) {
                    tracker.syncSessionState(
                        deckId = doc.id,
                        sessionActive = isPresenting,
                        insightsEnabled = true,
                        onPublishIssues = { newIssues ->
                            if (!workspace.isAudiencePresenting) {
                                lintController.mergePlaybackPerformanceInsights(newIssues)
                            }
                        },
                    )
                }

                val freeClock by remember { mutableLongStateOf(0L) }
                val session = remember {
                    RenderSession.forPresent(
                        store = store,
                        freeClockMillis = { freeClock },
                        masterPlayheadMillis = { null },
                        subCompositionScrubMillis = { null },
                        loopActivationOriginMillis = { _, _ -> null },
                    )
                }
                val config = DocumentRenderConfig(
                    themeName = "dark",
                    specimens = specimens,
                )
                val storyboard = rememberDocumentStoryboard(session = session, config = config)
                val animatic = rememberAnimatic(storyboard = { storyboard })
                Easel(animatic)
            }
        }

        waitForIdle()
        val workspace = workspaceRef!!
        assertTrue(workspace.isAudiencePresenting)

        // Simulate active looping frames dropping below 60 fps during Present mode (~30 ms each)
        repeat(14) { idx ->
            fakeClockNs += 30_000_000L
            tracker.onStageFrameDrawn(
                sessionActive = true,
                slideId = "s1",
                beatIndex = 0,
                drawWorkNanos = 25_000_000L,
                isMotionActive = true,
                isWindowFocused = true,
                isWindowMinimized = false,
                isScrubSettling = false,
                timestampNanos = fakeClockNs,
            )
            // Must remain strictly silent (zero lint issues published) while presenting!
            assertFalse(
                lintController.issues.any { it.code == PlaybackInsightRules.FRAME_BUDGET_DROP },
                "Findings must NOT be published while presenting (frame $idx)",
            )
        }

        // Exit Present mode -> issues publish cleanly to LintController
        runOnIdle {
            workspace.switchMode(StudioMode.Edit)
        }
        waitForIdle()

        val published = lintController.issues.filter { it.code == PlaybackInsightRules.FRAME_BUDGET_DROP }
        assertEquals(1, published.size, "Expected FRAME_BUDGET_DROP published on Present mode exit: ${lintController.issues}")
        assertEquals(LintSeverity.Insight, published.single().severity)
        assertEquals("s1", published.single().slideId)
        assertEquals("s1:shader", published.single().nodeId)
    }

    @Test
    fun playbackCheckHiddenWarmupAbsorbsColdStartWithoutSamplingWarmupFrames() {
        var mountCount = 0
        var coldStallsExecuted = 0
        val specimens = dev.sebastiano.ciacola.document.deckSpecimens {
            specimen("test.coldStart") {
                val play = track(name = "play", beat = 1, durationMs = 300)
                content {
                    remember { mountCount++ }
                    val progress = play()
                    if (progress > 0f && coldStallsExecuted < 3) {
                        coldStallsExecuted++
                        Thread.sleep(60)
                    }
                }
            }
        }
        val doc = DeckDocument(
            id = "warmup-cold-start",
            title = "Warmup Cold Start",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("background" to "#111827", "foreground" to "#F8FAFC"))),
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    title = "Static",
                    background = Fill.Solid("#111827"),
                    beats = listOf(BeatSpec()),
                    nodes = emptyList(),
                ),
                SlideSpec(
                    id = "s2",
                    title = "Cold Start Specimen",
                    background = Fill.Solid("#111827"),
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "s2:cold",
                            frame = FrameSpec(x = 128.0, y = 200.0, w = 400.0, h = 200.0),
                            specimen = SpecimenPayload(ref = "test.coldStart"),
                        ),
                    ),
                ),
            ),
        )
        val entry = dev.sebastiano.ciacola.DeckEntry(
            id = doc.id,
            title = doc.title,
            specimens = specimens,
        )
        val result = DeckPlaybackPerformanceCli.profileDeckPlayback(
            entry = entry,
            source = DeckSource.Resource(entry.resourcePath, entry.assetsResourceDir),
            document = doc,
            themeName = "dark",
            slideIndices0Based = null,
            decksDir = null,
            ignoreStore = null,
            targetFps = 60,
            frameBudgetMs = 35.0,
            widthPx = 320,
            heightPx = 180,
            backend = PlaybackBackend.Raster,
        )
        assertTrue(mountCount >= 2, "Hidden warmup sweep must mount a separate pass before measured sweep (mounts=$mountCount)")
        assertEquals(3, coldStallsExecuted, "Cold-start work must execute during hidden warmup sweep")
        val drops = result.issues.filter { it.code == PlaybackInsightRules.FRAME_BUDGET_DROP }
        assertTrue(drops.isEmpty(), "Cold-start warmup stalls must not leak into measured FRAME_BUDGET_DROP issues: $drops")
    }

    @Test
    fun playbackCheckMeasuresAReturnSlideWithTheElementsOfAHubOutsideTheRange() {
        var loopCompositions = 0
        var detailCompositions = 0
        val specimens = dev.sebastiano.ciacola.document.deckSpecimens {
            specimen("test.loop") {
                loop(name = "time", label = "Loop", periodMs = 1_000L)
                content { loopCompositions++ }
            }
            specimen("test.detail") {
                content { detailCompositions++ }
            }
        }
        val frame = FrameSpec(x = 128.0, y = 200.0, w = 480.0, h = 270.0)
        val doc = DeckDocument(
            id = "return-slide",
            title = "Return Slide",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("background" to "#111827", "foreground" to "#F8FAFC"))),
            slides = listOf(
                SlideSpec(
                    id = "hub",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(id = "hub:loop", frame = frame, specimen = SpecimenPayload(ref = "test.loop")),
                        NodeSpec(id = "hub:thumb", frame = frame.copy(x = 800.0), zoom = ZoomPayload(target = "detail")),
                    ),
                ),
                SlideSpec(
                    id = "detail",
                    nodes = listOf(NodeSpec(id = "detail:art", frame = frame, specimen = SpecimenPayload(ref = "test.detail"))),
                ),
                SlideSpec(id = "back", reprise = "hub", beats = listOf(BeatSpec(), BeatSpec())),
            ),
        )
        val entry = dev.sebastiano.ciacola.DeckEntry(id = doc.id, title = doc.title, specimens = specimens)
        val result = DeckPlaybackPerformanceCli.profileDeckPlayback(
            entry = entry,
            source = DeckSource.Resource(entry.resourcePath, entry.assetsResourceDir),
            document = doc,
            themeName = "dark",
            slideIndices0Based = listOf(2),
            decksDir = null,
            ignoreStore = null,
            targetFps = 60,
            // 100 ns: no frame is this fast, so every slide that is measured gives a finding. This slide is
            // almost empty, so a fast machine can draw it in about 0.01 ms.
            frameBudgetMs = 0.0001,
            widthPx = 320,
            heightPx = 180,
            backend = PlaybackBackend.Raster,
        )
        assertTrue(loopCompositions > 0, "The return slide must draw the hub's looping element")
        assertTrue(detailCompositions > 0, "The thumbnail must draw its target, which is outside the range")
        val drops = result.issues.filter { it.code == PlaybackInsightRules.FRAME_BUDGET_DROP }
        assertEquals(listOf("back" to 0), drops.map { it.slideId to it.beatIndex })
    }

    @Test
    fun playbackCheckMeasuresTheArrivalOnASelectedSlideFromTheSlideBeforeIt() {
        val doc = DeckDocument(
            id = "arrival",
            title = "Arrival",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(id = "one"),
                SlideSpec(id = "two", beats = listOf(BeatSpec(), BeatSpec())),
                SlideSpec(id = "hidden", skipped = true),
                SlideSpec(id = "three"),
            ),
        )
        val entry = dev.sebastiano.ciacola.DeckEntry(id = doc.id, title = doc.title)
        fun measured(vararg slides: Int): List<Pair<String?, Int?>> = DeckPlaybackPerformanceCli.profileDeckPlayback(
            entry = entry,
            source = DeckSource.Resource(entry.resourcePath, entry.assetsResourceDir),
            document = doc,
            themeName = "dark",
            slideIndices0Based = slides.toList(),
            decksDir = null,
            ignoreStore = null,
            frameBudgetMs = 0.0001, // No frame is this fast, so every slide that is measured gives a finding.
            widthPx = 320,
            heightPx = 180,
        ).issues.map { it.slideId to it.beatIndex }
        assertEquals(listOf<Pair<String?, Int?>>("three" to 0), measured(3))
        assertEquals(listOf<Pair<String?, Int?>>("three" to 0), measured(0, 3), "the deck never goes from one to three")
    }

    @Test
    fun aSlideThatPlaybackDoesNotReachHasItsNumberInTheDeck() {
        val long = Build.Enter(beat = 1, effect = "dissolve", durationMs = 60_000)
        val frame = FrameSpec(x = 128.0, y = 200.0, w = 480.0, h = 270.0)
        val doc = DeckDocument(
            id = "long-build",
            title = "Long Build",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(id = "hidden", skipped = true),
                SlideSpec(id = "one"),
                SlideSpec(id = "two"),
                SlideSpec(
                    id = "three",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(NodeSpec(id = "text", frame = frame, text = TextPayload(value = RichTextValue.Plain("Slow")), builds = listOf(long))),
                ),
            ),
        )
        val entry = dev.sebastiano.ciacola.DeckEntry(id = doc.id, title = doc.title)
        val failure = assertFailsWith<IllegalStateException> {
            DeckPlaybackPerformanceCli.profileDeckPlayback(
                entry = entry,
                source = DeckSource.Resource(entry.resourcePath, entry.assetsResourceDir),
                document = doc,
                themeName = "dark",
                slideIndices0Based = listOf(2, 3), // What --slides=2-3 selects.
                decksDir = null,
                ignoreStore = null,
                targetFps = 240,
                widthPx = 320,
                heightPx = 180,
            )
        }
        assertTrue("did not reach slide 3 beat 1" in failure.message.orEmpty(), failure.message)
    }
}
