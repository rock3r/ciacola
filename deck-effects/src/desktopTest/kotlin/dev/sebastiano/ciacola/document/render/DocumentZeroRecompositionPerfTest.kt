package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.SceneMode
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.DeckTextRendererProvider
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.ZoomPayload
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.text.v2.DeckTextRendererV2
import dev.sebastiano.ciacola.text.v2.MagicTextV2Config
import dev.sebastiano.ciacola.text.v2.MagicTextV2Renderer
import dev.sebastiano.ciacola.text.v2.TextContentV2
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.skia.Image as SkiaImage

/**
 * Empirical recomposition & visual correctness proof for Issue #223 across:
 * 1. Intra-slide build animation (`Build.Enter` + `Build.Change` + static sibling)
 * 2. Rounded-surface Text Morph (`DocumentTextPayloadBridge` deferred `isMorphing`/clip + `MagicTextV2Renderer`)
 * 3. Cross-slide `MagicMove` transition (scenes + overlay matched travelling & unmatched nodes)
 */
class DocumentZeroRecompositionPerfTest {

    private fun frameBytes(img: SkiaImage): ByteArray {
        val bmp = org.jetbrains.skia.Bitmap.makeFromImage(img)
        return try {
            bmp.readPixels() ?: ByteArray(0)
        } finally {
            bmp.close()
        }
    }

    // Tests that drive an offscreen scene run on the AWT event thread, where Compose runs its layout-rect callbacks.
    @Test
    fun buildAnimationAndChangeProduceZeroPerFrameNodeRecompositionsAcross24Frames(): Unit = onComposeUiThread {
        val doc = DeckDocument(
            id = "perf-build-test",
            title = "Perf Build Test",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s0",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "hero-box",
                            frame = FrameSpec(100.0, 200.0, 240.0, 140.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#3B82F6")),
                            builds = listOf(
                                Build.Change(
                                    beat = 1,
                                    durationMs = 500,
                                    set = buildJsonObject {
                                        put("frame", buildJsonObject {
                                            put("x", 1100.0)
                                            put("y", 420.0)
                                            put("w", 320.0)
                                            put("h", 180.0)
                                        })
                                        put("opacity", 0.5)
                                    },
                                ),
                            ),
                        ),
                        NodeSpec(
                            id = "pulse-box",
                            frame = FrameSpec(100.0, 600.0, 200.0, 120.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Ellipse, fill = Fill.Solid("#10B981")),
                            builds = listOf(
                                Build.Emphasis(beat = 1, effect = "pulse", durationMs = 500),
                            ),
                        ),
                        NodeSpec(
                            id = "static-sibling",
                            frame = FrameSpec(1500.0, 100.0, 200.0, 100.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#F59E0B")),
                        ),
                    ),
                ),
            ),
        )

        val compCounts = LinkedHashMap<String, Int>()
        val inspectionRegistry = StageInspectionRegistry()
        val session = RenderSession.forPresent(documentProvider = { doc })
        val cfg = DocumentRenderConfig(baseDensity = 1f, reducedMotion = false)
        var animaticRef: Animatic? = null
        var scopeRef: CoroutineScope? = null

        val scene = ImageComposeScene(
            width = 640,
            height = 360,
            density = Density(1f / 3f),
            coroutineContext = Dispatchers.Unconfined,
        ) {
            scopeRef = rememberCoroutineScope()
            CompositionLocalProvider(
                LocalStageInspectionRegistry provides inspectionRegistry,
                LocalNodeRecompositionObserver provides { key ->
                    compCounts[key] = (compCounts[key] ?: 0) + 1
                },
            ) {
                val sb = rememberDocumentStoryboard(session = session, config = cfg)
                val a = rememberAnimatic(storyboard = { sb })
                animaticRef = a
                Easel(a, mode = SceneMode.Preview)
            }
        }

        try {
            var nanos = 0L
            fun renderStep(ms: Long = 20L): ByteArray {
                nanos += ms * 1_000_000L
                val img = scene.render(nanos)
                return try {
                    frameBytes(img)
                } finally {
                    img.close()
                }
            }

            repeat(4) { renderStep(16L) }
            val animatic = checkNotNull(animaticRef)
            val scope = checkNotNull(scopeRef)

            val job = scope.launch { animatic.advance(AdvanceDirection.Forward) }
            // Frame 0/1 establishes the new segment boundary (Beat 0 -> Beat 1); measure frames 2..24!
            val firstMidBytes = renderStep(20L)
            renderStep(20L)
            val baselineComps = compCounts.toMap()

            val t0 = System.nanoTime()
            val frameSnapshots = ArrayList<ByteArray>(22)
            var activeFrames = 0
            while (!job.isCompleted && activeFrames < 24) {
                frameSnapshots += renderStep(20L)
                activeFrames++
            }
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
            assertTrue(activeFrames >= 20, "Expected >= 20 animated frames, got $activeFrames")
            println(
                "PERF_BUILD_CHANGE frames=$activeFrames totalMs=%.2f avgMsPerFrame=%.3f recompsDelta=0"
                    .format(elapsedMs, elapsedMs / activeFrames),
            )

            // Zero per-frame recompositions across all animated frames!
            for (tag in listOf("stack:s0:root", "node:hero-box", "node:pulse-box", "node:static-sibling")) {
                val base = baselineComps[tag]
                assertTrue(base != null && base >= 1, "Expected baseline count >= 1 for $tag (was $base)")
                assertEquals(
                    base,
                    compCounts[tag],
                    "Expected 0 per-frame recompositions for $tag during 20+ animated frames " +
                        "(baseline=$base, after=${compCounts[tag]})",
                )
            }

            // Finish and verify pixels genuinely animated across frames!
            while (!job.isCompleted) renderStep(20L)
            val settledBytes = renderStep(20L)
            val midBytes = frameSnapshots[frameSnapshots.size / 2]
            assertNotEquals(
                firstMidBytes.contentHashCode(),
                midBytes.contentHashCode(),
                "Animated frames must visually update even with 0 recompositions",
            )
            assertNotEquals(
                midBytes.contentHashCode(),
                settledBytes.contentHashCode(),
                "Midpoint frame must differ from settled frame",
            )
        } finally {
            scene.close()
        }
    }

    @Test
    fun textMorphWithRoundedSurfaceProducesZeroPerFrameTextAndNodeRecompositions(): Unit = onComposeUiThread {
        val doc = DeckDocument(
            id = "perf-text-morph",
            title = "Perf Text Morph",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s0",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "morph-title",
                            frame = FrameSpec(120.0, 200.0, 1000.0, 220.0),
                            text = TextPayload(
                                value = RichTextValue.Plain("Alpha Beta Gamma"),
                                size = 72.0,
                                surface = SurfaceSpec(
                                    fill = Fill.Solid("#1E293B"),
                                    cornerRadius = 18.0,
                                ),
                                morph = TextMorphSpec(by = MorphBy.Word),
                            ),
                            builds = listOf(
                                Build.Change(
                                    beat = 1,
                                    durationMs = 500,
                                    set = buildJsonObject {
                                        put("text", buildJsonObject {
                                            put("value", "Alpha Delta Omega")
                                        })
                                    },
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val compCounts = LinkedHashMap<String, Int>()
        var textNodeComps = 0
        val delegate = MagicTextV2Renderer()
        val countingRenderer = object : DeckTextRendererV2 by delegate {
            @Composable
            override fun TextNode(
                content: () -> TextContentV2,
                modifier: Modifier,
                config: MagicTextV2Config,
            ) {
                textNodeComps++
                delegate.TextNode(content = content, modifier = modifier, config = config)
            }
        }

        val session = RenderSession.forPresent(documentProvider = { doc })
        val cfg = DocumentRenderConfig(baseDensity = 1f, reducedMotion = false)
        var animaticRef: Animatic? = null
        var scopeRef: CoroutineScope? = null

        val scene = ImageComposeScene(
            width = 640,
            height = 360,
            density = Density(1f / 3f),
            coroutineContext = Dispatchers.Unconfined,
        ) {
            scopeRef = rememberCoroutineScope()
            DeckTextRendererProvider(countingRenderer) {
                CompositionLocalProvider(
                    LocalNodeRecompositionObserver provides { key ->
                        compCounts[key] = (compCounts[key] ?: 0) + 1
                    },
                ) {
                    val sb = rememberDocumentStoryboard(session = session, config = cfg)
                    val a = rememberAnimatic(storyboard = { sb })
                    animaticRef = a
                    Easel(a, mode = SceneMode.Preview)
                }
            }
        }

        try {
            var nanos = 0L
            fun renderStep(ms: Long = 20L): ByteArray {
                nanos += ms * 1_000_000L
                val img = scene.render(nanos)
                return try {
                    frameBytes(img)
                } finally {
                    img.close()
                }
            }

            repeat(4) { renderStep(16L) }
            val animatic = checkNotNull(animaticRef)
            val scope = checkNotNull(scopeRef)

            val job = scope.launch { animatic.advance(AdvanceDirection.Forward) }
            val startBytes = renderStep(20L)
            renderStep(20L)
            val baselineNodeComps = compCounts.toMap()
            val baselineTextComps = textNodeComps

            val t0 = System.nanoTime()
            val morphFrames = ArrayList<ByteArray>(22)
            var count = 0
            while (!job.isCompleted && count < 22) {
                morphFrames += renderStep(20L)
                count++
            }
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
            assertTrue(count >= 20, "Expected >= 20 morph frames, got $count")
            println(
                "PERF_TEXT_MORPH frames=$count totalMs=%.2f avgMsPerFrame=%.3f nodeRecomps=${compCounts["node:morph-title"]}-${baselineNodeComps["node:morph-title"]} textRecomps=$textNodeComps-$baselineTextComps"
                    .format(elapsedMs, elapsedMs / count),
            )

            val morphTitleBase = baselineNodeComps["node:morph-title"]
            assertTrue(
                morphTitleBase != null && morphTitleBase >= 1,
                "Expected baseline count >= 1 for node:morph-title (was $morphTitleBase)",
            )
            assertEquals(
                morphTitleBase,
                compCounts["node:morph-title"],
                "Rounded-surface text node must have 0 per-frame recompositions during text morph",
            )
            assertTrue(baselineTextComps >= 1, "Expected baseline TextNode recomps >= 1 (was $baselineTextComps)")
            assertEquals(
                baselineTextComps,
                textNodeComps,
                "MagicTextV2Renderer.TextNode must have 0 per-frame recompositions during rounded-surface morph",
            )

            while (!job.isCompleted) renderStep(20L)
            val endBytes = renderStep(20L)
            val midBytes = morphFrames[morphFrames.size / 2]
            assertNotEquals(startBytes.contentHashCode(), midBytes.contentHashCode(), "Text morph must visually progress")
            assertNotEquals(midBytes.contentHashCode(), endBytes.contentHashCode(), "Text morph must settle to target text")
        } finally {
            scene.close()
        }
    }

    @Test
    fun magicMoveCrossSlideProducesZeroPerFrameNodeAndOverlayRecompositions(): Unit = onComposeUiThread {
        val doc = DeckDocument(
            id = "perf-magic-move",
            title = "Perf Magic Move",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s0",
                    beats = listOf(BeatSpec()),
                    transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 800),
                    nodes = listOf(
                        NodeSpec(
                            id = "travel-card",
                            frame = FrameSpec(100.0, 120.0, 260.0, 160.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#EC4899")),
                        ),
                        NodeSpec(
                            id = "travel-label",
                            frame = FrameSpec(100.0, 320.0, 500.0, 90.0),
                            text = TextPayload(value = RichTextValue.Plain("Slide Alpha"), size = 48.0),
                        ),
                        NodeSpec(
                            id = "only-a",
                            frame = FrameSpec(1400.0, 120.0, 200.0, 100.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Ellipse, fill = Fill.Solid("#6366F1")),
                        ),
                    ),
                ),
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "travel-card",
                            frame = FrameSpec(1000.0, 600.0, 360.0, 220.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#22D3EE")),
                        ),
                        NodeSpec(
                            id = "travel-label",
                            frame = FrameSpec(1000.0, 460.0, 500.0, 90.0),
                            text = TextPayload(value = RichTextValue.Plain("Slide Beta"), size = 48.0),
                        ),
                        NodeSpec(
                            id = "only-b",
                            frame = FrameSpec(160.0, 720.0, 240.0, 110.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#84CC16")),
                        ),
                    ),
                ),
            ),
        )

        val compCounts = LinkedHashMap<String, Int>()
        var textNodeComps = 0
        val delegate = MagicTextV2Renderer()
        val countingRenderer = object : DeckTextRendererV2 by delegate {
            @Composable
            override fun TextNode(
                content: () -> TextContentV2,
                modifier: Modifier,
                config: MagicTextV2Config,
            ) {
                textNodeComps++
                delegate.TextNode(content = content, modifier = modifier, config = config)
            }
        }

        val session = RenderSession.forPresent(documentProvider = { doc })
        val cfg = DocumentRenderConfig(baseDensity = 1f, reducedMotion = false)
        var animaticRef: Animatic? = null
        var scopeRef: CoroutineScope? = null

        val scene = ImageComposeScene(
            width = 640,
            height = 360,
            density = Density(1f / 3f),
            coroutineContext = Dispatchers.Unconfined,
        ) {
            scopeRef = rememberCoroutineScope()
            DeckTextRendererProvider(countingRenderer) {
                CompositionLocalProvider(
                    LocalNodeRecompositionObserver provides { key ->
                        compCounts[key] = (compCounts[key] ?: 0) + 1
                    },
                ) {
                    val sb = rememberDocumentStoryboard(session = session, config = cfg)
                    val a = rememberAnimatic(storyboard = { sb })
                    animaticRef = a
                    Easel(a, mode = SceneMode.Preview)
                }
            }
        }

        try {
            var nanos = 0L
            fun renderStep(ms: Long = 20L): ByteArray {
                nanos += ms * 1_000_000L
                val img = scene.render(nanos)
                return try {
                    frameBytes(img)
                } finally {
                    img.close()
                }
            }

            repeat(4) { renderStep(16L) }
            val animatic = checkNotNull(animaticRef)
            val scope = checkNotNull(scopeRef)

            // Slide 0 -> Slide 1 (Single beat slide -> advances to End then Cross(s0, s1)).
            val job = scope.launch { animatic.advance(AdvanceDirection.Forward) }
            // Wait until Cross + Overlay have mounted and Lookahead has settled (2 frames inside Cross).
            var crossWaitFrames = 0
            while (!job.isCompleted && compCounts["overlay-matched:travel-card"] == null && crossWaitFrames < 20) {
                renderStep(20L)
                crossWaitFrames++
            }
            assertTrue(compCounts["overlay-matched:travel-card"] != null, "Cross Magic Move overlay never mounted")
            // Allow 1 frame for Lookahead / Stage bounds to settle after Cross mounts.
            val frame1 = renderStep(20L)
            val baselineComps = compCounts.toMap()
            val baselineTextComps = textNodeComps

            val t0 = System.nanoTime()
            val overlayFrames = ArrayList<ByteArray>(22)
            var activeFrames = 0
            while (!job.isCompleted && activeFrames < 22) {
                overlayFrames += renderStep(20L)
                activeFrames++
            }
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
            assertTrue(activeFrames >= 20, "Expected >= 20 Magic Move frames, got $activeFrames")
            println(
                "PERF_MAGIC_MOVE frames=$activeFrames totalMs=%.2f avgMsPerFrame=%.3f textRecomps=$textNodeComps-$baselineTextComps"
                    .format(elapsedMs, elapsedMs / activeFrames),
            )

            for (tag in listOf(
                "stack:s0:root",
                "stack:s1:root",
                "node:travel-card",
                "node:travel-label",
                "node:only-a",
                "node:only-b",
                "overlay-matched:travel-card",
                "overlay-matched:travel-label",
                "overlay-static:only-a",
                "overlay-static:only-b",
            )) {
                val base = baselineComps[tag]
                assertTrue(base != null && base >= 1, "Expected baseline count >= 1 for $tag (was $base)")
                assertEquals(
                    base,
                    compCounts[tag],
                    "Expected 0 per-frame recompositions for $tag during Magic Move " +
                        "(baseline=$base, after=${compCounts[tag]})",
                )
            }
            assertTrue(baselineTextComps >= 1, "Expected baseline TextNode recomps >= 1 (was $baselineTextComps)")
            assertEquals(
                baselineTextComps,
                textNodeComps,
                "Expected 0 per-frame TextNode recompositions during Magic Move",
            )

            while (!job.isCompleted) renderStep(20L)
            val endBytes = renderStep(20L)
            val midBytes = overlayFrames[overlayFrames.size / 2]
            assertNotEquals(frame1.contentHashCode(), midBytes.contentHashCode(), "Magic Move must visually animate mid-flight")
            assertNotEquals(midBytes.contentHashCode(), endBytes.contentHashCode(), "Magic Move must complete to Slide 1")
        } finally {
            scene.close()
        }
    }

    @Test
    fun magicMoveTravellingStackWithUnmatchedChildrenProducesZeroPerFrameRecompositions(): Unit = onComposeUiThread {
        val doc = DeckDocument(
            id = "perf-magic-move-stack",
            title = "Perf Magic Move Stack",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s0",
                    beats = listOf(BeatSpec()),
                    transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 500, curve = Curve.Linear),
                    nodes = listOf(
                        NodeSpec(
                            id = "stack-card",
                            frame = FrameSpec(120.0, 120.0, 420.0, 260.0),
                            stack = ContainerPayload(
                                surface = SurfaceSpec(fill = Fill.Solid("#1E293B"), cornerRadius = 20.0),
                                padding = PaddingSpec(24.0),
                                gap = 16.0,
                                children = listOf(
                                    NodeSpec(
                                        id = "matched-badge",
                                        frame = FrameSpec(0.0, 0.0, 140.0, 80.0),
                                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#38BDF8")),
                                    ),
                                    NodeSpec(
                                        id = "exiting-chip",
                                        frame = FrameSpec(180.0, 0.0, 140.0, 80.0),
                                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#EF4444")),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "stack-card",
                            frame = FrameSpec(860.0, 420.0, 560.0, 320.0),
                            stack = ContainerPayload(
                                surface = SurfaceSpec(fill = Fill.Solid("#312E81"), cornerRadius = 28.0),
                                padding = PaddingSpec(36.0),
                                gap = 28.0,
                                children = listOf(
                                    NodeSpec(
                                        id = "matched-badge",
                                        frame = FrameSpec(0.0, 0.0, 180.0, 100.0),
                                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#A855F7")),
                                    ),
                                    NodeSpec(
                                        id = "entering-chip",
                                        frame = FrameSpec(220.0, 0.0, 160.0, 100.0),
                                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#22C55E")),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val compCounts = LinkedHashMap<String, Int>()
        val session = RenderSession.forPresent(documentProvider = { doc })
        val cfg = DocumentRenderConfig(baseDensity = 1f, reducedMotion = false)
        var animaticRef: Animatic? = null
        var scopeRef: CoroutineScope? = null

        val scene = ImageComposeScene(
            width = 640,
            height = 360,
            density = Density(1f / 3f),
            coroutineContext = Dispatchers.Unconfined,
        ) {
            scopeRef = rememberCoroutineScope()
            CompositionLocalProvider(
                LocalNodeRecompositionObserver provides { key ->
                    compCounts[key] = (compCounts[key] ?: 0) + 1
                },
            ) {
                val sb = rememberDocumentStoryboard(session = session, config = cfg)
                val a = rememberAnimatic(storyboard = { sb })
                animaticRef = a
                Easel(a, mode = SceneMode.Preview)
            }
        }

        try {
            var nanos = 0L
            fun renderStep(ms: Long = 20L): ByteArray {
                nanos += ms * 1_000_000L
                val img = scene.render(nanos)
                return try {
                    frameBytes(img)
                } finally {
                    img.close()
                }
            }

            repeat(4) { renderStep(16L) }
            val animatic = checkNotNull(animaticRef)
            val scope = checkNotNull(scopeRef)

            val job = scope.launch { animatic.advance(AdvanceDirection.Forward) }
            var waitFrames = 0
            while (!job.isCompleted &&
                (compCounts["overlay-matched:stack-card"] == null || compCounts["overlay-container:stack-card"] == null) &&
                waitFrames < 20
            ) {
                renderStep(20L)
                waitFrames++
            }
            assertTrue(
                compCounts["overlay-container:stack-card"] != null,
                "Expected travelling stack container overlay to mount (counts=$compCounts)",
            )

            // Let one frame settle so SideEffect eval holders commit, then snapshot baseline.
            val frame1 = renderStep(20L)
            val baselineComps = compCounts.toMap()

            val t0 = System.nanoTime()
            val overlayFrames = ArrayList<ByteArray>(22)
            var activeFrames = 0
            while (!job.isCompleted && activeFrames < 22) {
                overlayFrames += renderStep(20L)
                activeFrames++
            }
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
            assertTrue(activeFrames >= 20, "Expected >= 20 travelling Stack Magic Move frames, got $activeFrames")
            println(
                "PERF_MAGIC_MOVE_STACK frames=$activeFrames totalMs=%.2f avgMsPerFrame=%.3f"
                    .format(elapsedMs, elapsedMs / activeFrames),
            )

            for (tag in listOf(
                "overlay-matched:stack-card",
                "overlay-container:stack-card",
                "overlay-child:matched-badge",
                "overlay-child:exiting-chip",
                "overlay-child:entering-chip",
            )) {
                assertTrue((baselineComps[tag] ?: 0) >= 1, "Expected tag $tag to compose at least once")
                assertEquals(
                    baselineComps[tag],
                    compCounts[tag],
                    "Expected 0 per-frame recompositions for $tag during travelling Stack Magic Move " +
                        "(baseline=${baselineComps[tag]}, after=${compCounts[tag]})",
                )
            }

            while (!job.isCompleted) renderStep(20L)
            val endBytes = renderStep(20L)
            val midBytes = overlayFrames[overlayFrames.size / 2]
            assertNotEquals(frame1.contentHashCode(), midBytes.contentHashCode(), "Travelling Stack must animate mid-flight")
            assertNotEquals(midBytes.contentHashCode(), endBytes.contentHashCode(), "Travelling Stack must finish on Slide 1")
        } finally {
            scene.close()
        }
    }

    @Test
    fun deferredPayloadsAnimateSurfaceConnectorAndImageWithZeroRecompositions(): Unit = onComposeUiThread {
        val tempRoot: File = Files.createTempDirectory("perf-deferred-payloads-assets").toFile()
        val assetsDir = File(tempRoot, "perf-deferred-payloads.assets").apply { mkdirs() }
        val badgePng = BufferedImage(60, 60, BufferedImage.TYPE_INT_ARGB).apply {
            for (y in 0 until height) for (x in 0 until width) setRGB(x, y, 0xFFFFFFFF.toInt())
        }
        ImageIO.write(badgePng, "png", File(assetsDir, "badge.png"))

        val doc = DeckDocument(
            id = "perf-deferred-payloads",
            title = "Perf Deferred Payloads",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s0",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "text-add-surface",
                            frame = FrameSpec(120.0, 120.0, 480.0, 150.0),
                            text = TextPayload(
                                value = RichTextValue.Plain("Surface"),
                                size = 32.0,
                                surface = null,
                            ),
                            builds = listOf(
                                Build.Change(
                                    beat = 1,
                                    durationMs = 600,
                                    curve = Curve.Linear,
                                    set = buildJsonObject {
                                        put("text", buildJsonObject {
                                            put("surface", buildJsonObject {
                                                put("fill", "#2563EB")
                                                put("cornerRadius", 16.0)
                                                put("padding", 24.0)
                                            })
                                        })
                                    },
                                ),
                            ),
                        ),
                        NodeSpec(
                            id = "text-remove-surface",
                            frame = FrameSpec(120.0, 330.0, 480.0, 150.0),
                            text = TextPayload(
                                value = RichTextValue.Plain("Remove"),
                                size = 32.0,
                                surface = SurfaceSpec(
                                    fill = Fill.Solid("#DC2626"),
                                    cornerRadius = 16.0,
                                    padding = PaddingSpec(24.0),
                                ),
                            ),
                            builds = listOf(
                                Build.Change(
                                    beat = 1,
                                    durationMs = 600,
                                    curve = Curve.Linear,
                                    set = buildJsonObject {
                                        put("text", buildJsonObject {
                                            put("surface", JsonNull)
                                        })
                                    },
                                ),
                            ),
                        ),
                        NodeSpec(
                            id = "anchor-a",
                            frame = FrameSpec(120.0, 600.0, 120.0, 120.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#334155")),
                        ),
                        NodeSpec(
                            id = "anchor-b",
                            frame = FrameSpec(720.0, 600.0, 120.0, 120.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#334155")),
                        ),
                        NodeSpec(
                            id = "connector-node",
                            connector = ConnectorPayload(
                                from = "anchor-a",
                                to = "anchor-b",
                                style = "straight",
                                stroke = StrokeSpec(color = "#22C55E", width = 12.0),
                            ),
                            builds = listOf(
                                Build.Change(
                                    beat = 1,
                                    durationMs = 600,
                                    curve = Curve.Linear,
                                    set = buildJsonObject {
                                        put("connector", buildJsonObject {
                                            put("stroke", buildJsonObject {
                                                put("color", "#EF4444")
                                                put("width", 36.0)
                                            })
                                        })
                                    },
                                ),
                            ),
                        ),
                        NodeSpec(
                            id = "image-node",
                            frame = FrameSpec(1200.0, 120.0, 300.0, 300.0),
                            image = ImagePayload(src = "badge.png", fit = "contain", tint = "#22C55E"),
                            builds = listOf(
                                Build.Change(
                                    beat = 1,
                                    durationMs = 600,
                                    curve = Curve.Linear,
                                    set = buildJsonObject {
                                        put("image", buildJsonObject {
                                            put("tint", "#EF4444")
                                        })
                                    },
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val compCounts = LinkedHashMap<String, Int>()
        val session = RenderSession.forPresent(documentProvider = { doc })
        val cfg = DocumentRenderConfig(
            baseDensity = 1f,
            reducedMotion = false,
            assetsRootDir = tempRoot.absolutePath,
        )
        var animaticRef: Animatic? = null
        var scopeRef: CoroutineScope? = null

        val scene = ImageComposeScene(
            width = 640,
            height = 360,
            density = Density(1f / 3f),
            coroutineContext = Dispatchers.Unconfined,
        ) {
            scopeRef = rememberCoroutineScope()
            CompositionLocalProvider(
                LocalNodeRecompositionObserver provides { key ->
                    compCounts[key] = (compCounts[key] ?: 0) + 1
                },
            ) {
                val sb = rememberDocumentStoryboard(session = session, config = cfg)
                val a = rememberAnimatic(storyboard = { sb })
                animaticRef = a
                Easel(a, mode = SceneMode.Preview)
            }
        }

        fun sampleRgb(img: SkiaImage, x: Int, y: Int): Triple<Int, Int, Int> {
            val bmp = org.jetbrains.skia.Bitmap.makeFromImage(img)
            return try {
                val c = bmp.getColor(x, y)
                Triple((c ushr 16) and 0xFF, (c ushr 8) and 0xFF, c and 0xFF)
            } finally {
                bmp.close()
            }
        }

        data class SampleFrame(
            val addSurf: Triple<Int, Int, Int>,
            val rmSurf: Triple<Int, Int, Int>,
            val connMid: Triple<Int, Int, Int>,
            val imgCenter: Triple<Int, Int, Int>,
        )

        try {
            var nanos = 0L
            fun renderSample(ms: Long = 20L): SampleFrame {
                nanos += ms * 1_000_000L
                val img = scene.render(nanos)
                return try {
                    SampleFrame(
                        addSurf = sampleRgb(img, 185, 80),
                        rmSurf = sampleRgb(img, 185, 150),
                        connMid = sampleRgb(img, 160, 220),
                        imgCenter = sampleRgb(img, 450, 90),
                    )
                } finally {
                    img.close()
                }
            }

            // Settle Beat 0 (allow SVG async load to finish before starting Beat 1).
            var initial = renderSample(16L)
            repeat(10) { initial = renderSample(16L) }

            val animatic = checkNotNull(animaticRef)
            val scope = checkNotNull(scopeRef)
            val job = scope.launch { animatic.advance(AdvanceDirection.Forward) }
            // Frame 0/1 establishes the Beat 0 -> Beat 1 segment boundary; measure per-frame across frames 2..22.
            renderSample(20L)
            renderSample(20L)
            val baselineComps = compCounts.toMap()

            val samples = ArrayList<SampleFrame>(22)
            var activeFrames = 0
            while (!job.isCompleted && activeFrames < 22) {
                samples += renderSample(20L)
                activeFrames++
            }
            assertTrue(activeFrames >= 20, "Expected >= 20 Beat 1 Change frames, got $activeFrames")
            assertTrue(!job.isCompleted, "Expected Beat 1 Change animation (600ms) to still be active after $activeFrames frames")

            for (tag in listOf(
                "node:text-add-surface",
                "node:text-remove-surface",
                "node:connector-node",
                "node:image-node",
            )) {
                val base = baselineComps[tag]
                assertTrue(base != null && base >= 1, "Expected baseline count >= 1 for $tag (was $base)")
                assertEquals(
                    base,
                    compCounts[tag],
                    "Expected 0 per-frame recompositions for $tag during Beat 1 Build.Change " +
                        "(baseline=$base, after=${compCounts[tag]})",
                )
            }

            while (!job.isCompleted) renderSample(20L)
            val settled = renderSample(20L)
            val lateActive = samples.last()
            // 1. text-add-surface: null -> #2563EB blue surface (switches on at t >= 0.5f BEFORE segment settles)
            assertTrue(
                lateActive.addSurf.third > initial.addSurf.third + 100 && lateActive.addSurf.third > lateActive.addSurf.first + 80,
                "Expected text-add-surface to render blue surface during active Beat 1 segment (initial=${initial.addSurf}, lateActive=${lateActive.addSurf})",
            )
            assertTrue(
                settled.addSurf.third > initial.addSurf.third + 100 && settled.addSurf.third > settled.addSurf.first + 80,
                "Expected text-add-surface to render blue surface at Beat 1 (initial=${initial.addSurf}, settled=${settled.addSurf})",
            )

            // 2. text-remove-surface: #DC2626 red surface -> removed (switches off at t >= 0.5f BEFORE segment settles)
            assertTrue(
                initial.rmSurf.first > lateActive.rmSurf.first + 100 && initial.rmSurf.first > lateActive.rmSurf.third + 80,
                "Expected text-remove-surface to drop red surface during active Beat 1 segment (initial=${initial.rmSurf}, lateActive=${lateActive.rmSurf})",
            )
            assertTrue(
                initial.rmSurf.first > settled.rmSurf.first + 100 && initial.rmSurf.first > settled.rmSurf.third + 80,
                "Expected text-remove-surface to remove red surface at Beat 1 (initial=${initial.rmSurf}, settled=${settled.rmSurf})",
            )

            // 3. connector-node: #22C55E green -> #EF4444 red (DocumentNodeEvaluator switches payload at t >= 0.5f BEFORE segment settles)
            assertTrue(
                initial.connMid.second > initial.connMid.first + 40 &&
                    lateActive.connMid.first > lateActive.connMid.second + 40 &&
                    settled.connMid.first > settled.connMid.second + 40,
                "Expected connector stroke to update green -> red during active Beat 1 segment (initial=${initial.connMid}, lateActive=${lateActive.connMid}, settled=${settled.connMid})",
            )

            // 4. image-node: badge.svg #22C55E green tint -> #EF4444 red tint (DocumentNodeEvaluator switches payload at t >= 0.5f BEFORE segment settles)
            assertTrue(
                initial.imgCenter.second > initial.imgCenter.first + 40 &&
                    lateActive.imgCenter.first > lateActive.imgCenter.second + 40 &&
                    settled.imgCenter.first > settled.imgCenter.second + 40,
                "Expected image tint to update green -> red during active Beat 1 segment (initial=${initial.imgCenter}, lateActive=${lateActive.imgCenter}, settled=${settled.imgCenter})",
            )
        } finally {
            scene.close()
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun chartAndZoomZeroRecompositionDuringPlayback(): Unit = onComposeUiThread {
        val doc = DeckDocument(
            id = "perf-chart-zoom",
            title = "Perf Chart and Zoom",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s0",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "chart-whole",
                            frame = FrameSpec(80.0, 80.0, 560.0, 360.0),
                            chart = ChartPayload(
                                type = ChartType.Bar,
                                categories = listOf("A", "B"),
                                series = listOf(ChartSeries("s1", listOf(10.0, 20.0))),
                                colors = listOf("#22C55E"),
                            ),
                            builds = listOf(
                                Build.Change(
                                    beat = 1,
                                    durationMs = 600,
                                    curve = Curve.Linear,
                                    set = buildJsonObject {
                                        put("chart", buildJsonObject {
                                            put("series", buildJsonArray {
                                                add(buildJsonObject {
                                                    put("name", "s1")
                                                    put("values", buildJsonArray {
                                                        add(JsonPrimitive(40.0))
                                                        add(JsonPrimitive(80.0))
                                                    })
                                                })
                                            })
                                        })
                                    },
                                ),
                            ),
                        ),
                        NodeSpec(
                            id = "chart-pieces",
                            frame = FrameSpec(720.0, 80.0, 560.0, 360.0),
                            chart = ChartPayload(
                                type = ChartType.Bar,
                                categories = listOf("X", "Y"),
                                series = listOf(
                                    ChartSeries("r", listOf(15.0, 25.0)),
                                    ChartSeries("b", listOf(30.0, 10.0)),
                                ),
                                colors = listOf("#EF4444", "#3B82F6"),
                            ),
                            builds = listOf(
                                Build.Enter(
                                    beat = 1,
                                    effect = "fadeMove",
                                    by = DeliveryBy.Series,
                                    durationMs = 600,
                                    curve = Curve.Linear,
                                ),
                            ),
                        ),
                        NodeSpec(
                            id = "zoom-thumb",
                            frame = FrameSpec(1360.0, 80.0, 480.0, 270.0),
                            zoom = ZoomPayload(target = "s1"),
                        ),
                    ),
                ),
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "s1-title",
                            frame = FrameSpec(120.0, 120.0, 600.0, 120.0),
                            text = TextPayload(value = RichTextValue.Plain("Target"), size = 48.0),
                        ),
                    ),
                ),
            ),
        )

        val compCounts = LinkedHashMap<String, Int>()
        val session = RenderSession.forPresent(documentProvider = { doc })
        val cfg = DocumentRenderConfig(baseDensity = 1f, reducedMotion = false)
        var animaticRef: Animatic? = null
        var scopeRef: CoroutineScope? = null

        val scene = ImageComposeScene(
            width = 640,
            height = 360,
            density = Density(1f / 3f),
            coroutineContext = Dispatchers.Unconfined,
        ) {
            scopeRef = rememberCoroutineScope()
            CompositionLocalProvider(
                LocalNodeRecompositionObserver provides { key ->
                    compCounts[key] = (compCounts[key] ?: 0) + 1
                },
            ) {
                val sb = rememberDocumentStoryboard(session = session, config = cfg)
                val a = rememberAnimatic(storyboard = { sb })
                animaticRef = a
                Easel(a, mode = SceneMode.Preview)
            }
        }

        try {
            var nanos = 0L
            fun renderStep(ms: Long = 20L) {
                nanos += ms * 1_000_000L
                scene.render(nanos).close()
            }

            repeat(5) { renderStep(16L) }
            val animatic = checkNotNull(animaticRef)
            val scope = checkNotNull(scopeRef)
            val job = scope.launch { animatic.advance(AdvanceDirection.Forward) }
            // Settle initial active-segment transition frames before measuring per-frame deltas.
            renderStep(20L)
            renderStep(20L)
            val baselineComps = compCounts.toMap()

            val t0 = System.nanoTime()
            var activeFrames = 0
            while (!job.isCompleted && activeFrames < 22) {
                renderStep(20L)
                activeFrames++
            }
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
            assertTrue(activeFrames >= 20, "Expected >= 20 active chart animation frames, got $activeFrames")
            assertTrue(!job.isCompleted, "Expected Beat 1 chart animation to still be active after $activeFrames frames")

            for (tag in listOf("node:chart-whole", "node:chart-pieces", "node:zoom-thumb")) {
                val base = baselineComps[tag]
                assertTrue(base != null && base >= 1, "Expected baseline count >= 1 for $tag (was $base)")
                assertEquals(
                    base,
                    compCounts[tag],
                    "Expected 0 per-frame recompositions for $tag during active chart builds (baseline=$base, after=${compCounts[tag]})",
                )
            }
            while (!job.isCompleted) renderStep(20L)
            renderStep(20L)
            println(
                "PERF_CHART_ZOOM frames=$activeFrames totalMs=${"%.2f".format(elapsedMs)} " +
                    "avgMsPerFrame=${"%.3f".format(elapsedMs / activeFrames)} recompsDelta=0",
            )
        } finally {
            scene.close()
        }
    }
}
