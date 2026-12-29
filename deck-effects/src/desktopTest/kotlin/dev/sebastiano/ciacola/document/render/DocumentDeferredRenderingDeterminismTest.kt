package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.Affine2D
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DecomposedTransform
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImageFillSpec
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.LoupeModes
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.LoupeShapes
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.effects.GlassLoupeGeometry
import dev.sebastiano.ciacola.effects.GlassLoupeShape
import dev.sebastiano.ciacola.effects.LocalGlassLoupeGeometryObserver
import dev.sebastiano.ciacola.effects.MagnifierLoupeStage
import dev.sebastiano.ciacola.theme.DeckThemes
import dev.sebastiano.ciacola.theme.LocalDeckTheme
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Deterministic rendering regressions for deferred layout, draw, and cross-slide effect paths:
 * - Row/Column/Stack child visibility determinism after `jumpTo` / seek (no stale `SideEffect` cache read).
 * - Mid-segment `Build.Change` animations on deferred layout/draw properties (container `padding`/`gap`,
 *   loupe `shape`/`aspectRatio`/`cornerRadius`/`maxZoom`/`zoom`, Text `maxWidthPx`, Code `surface`/`frame`).
 * - Resting vs. mid-segment parity for no-op `Build.Change` animations.
 * - Intrinsic sizing of auto-sized `Image` nodes during `Build.Change`.
 * - Active-payload `Fill.Image` resolution on Shape & Text surfaces, and zero settled-surface flash on
 *   travelling Stack/Flow containers gaining a surface.
 * - Cross-slide unmatched-effect cache invalidation when lookahead geometry revisions advance.
 */
class DocumentDeferredRenderingDeterminismTest {

    private fun red(id: String, builds: List<Build> = emptyList()) = NodeSpec(
        id = id,
        frame = FrameSpec(w = 200.0, h = 200.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FF0000")),
        builds = builds,
    )

    private fun docOf(
        nodes: List<NodeSpec>,
        beats: Int = 3,
    ) = DeckDocument(
        id = "deferred-det",
        title = "Deferred Rendering Determinism",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(SlideSpec(id = "s0", beats = List(beats) { BeatSpec() }, nodes = nodes)),
    )

    private fun isRed(p: IntArray): Boolean = p[0] > 200 && p[1] < 80 && p[2] < 80
    private fun isGreen(p: IntArray): Boolean = p[1] > 160 && p[0] < 80 && p[2] < 120
    private fun isBlue(p: IntArray): Boolean = p[2] > 180 && p[0] < 80 && p[1] < 140

    private fun RenderedFrame.countMatching(pred: (IntArray) -> Boolean): Int {
        var n = 0
        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                if (pred(pixelRgba(x, y))) n++
                x += 4
            }
            y += 4
        }
        return n
    }

    private fun RenderedFrame.redMinMaxX(): Pair<Int, Int> {
        var mn = Int.MAX_VALUE
        var mx = -1
        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                if (isRed(pixelRgba(x, y))) {
                    if (x < mn) mn = x
                    if (x > mx) mx = x
                }
                x += 2
            }
            y += 8
        }
        return mn to mx
    }

    private fun RenderedFrame.redMinMaxY(): Pair<Int, Int> {
        var mn = Int.MAX_VALUE
        var mx = -1
        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                if (isRed(pixelRgba(x, y))) {
                    if (y < mn) mn = y
                    if (y > mx) mx = y
                }
                x += 8
            }
            y += 2
        }
        return mn to mx
    }

    private fun writeSolidPng(file: File, width: Int, height: Int, argb: Int) {
        val img = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB).apply {
            val g = createGraphics()
            g.color = java.awt.Color(argb, true)
            g.fillRect(0, 0, width, height)
            g.dispose()
        }
        ImageIO.write(img, "png", file)
    }

    private fun assertContainerJumpDeterminism(
        label: String,
        effect: String = "dissolve",
        container: (List<NodeSpec>) -> NodeSpec,
    ) {
        val kid = red("kid", listOf(Build.Enter(beat = 1, effect = effect, durationMs = 300)))
        val doc = docOf(listOf(container(listOf(kid))))
        val coldBeat0 = DocumentStageHarness(doc, initialIndex = Storyboard.Index(0, 0)).use { it.settle(6).countMatching(::isRed) }
        val coldBeat1 = DocumentStageHarness(doc, initialIndex = Storyboard.Index(0, 1)).use { it.settle(6).countMatching(::isRed) }
        assertTrue(coldBeat1 > 0 && coldBeat0 == 0, "Cold reference invalid for $label: beat0=$coldBeat0 beat1=$coldBeat1")

        DocumentStageHarness(doc).use { h ->
            val b0 = h.settle(6).countMatching(::isRed)
            val jumpTo1 = h.jumpAndSettle(Storyboard.Index(0, 1), 8).countMatching(::isRed)
            val jumpBackTo0 = h.jumpAndSettle(Storyboard.Index(0, 0), 8).countMatching(::isRed)
            val jumpAgainTo1 = h.jumpAndSettle(Storyboard.Index(0, 1), 8).countMatching(::isRed)
            assertEquals(coldBeat0, b0, "$label initial beat 0 mismatch")
            assertEquals(coldBeat1, jumpTo1, "$label child visibility after jumpTo(beat 1) must match cold render at beat 1")
            assertEquals(coldBeat0, jumpBackTo0, "$label child visibility after jumpBack(beat 0) must match cold render at beat 0")
            assertEquals(coldBeat1, jumpAgainTo1, "$label child visibility after second jumpTo(beat 1) must match cold render at beat 1")
        }
    }

    @Test
    fun rowChildEnterVisibilityAfterJump() {
        assertContainerJumpDeterminism("row") { kids ->
            NodeSpec(id = "c", frame = FrameSpec(100.0, 100.0, 800.0, 300.0), row = ContainerPayload(children = kids))
        }
    }

    @Test
    fun rowChildAppearEnterVisibilityAfterJump() {
        assertContainerJumpDeterminism("row-appear", "appear") { kids ->
            NodeSpec(id = "c", frame = FrameSpec(100.0, 100.0, 800.0, 300.0), row = ContainerPayload(children = kids))
        }
    }

    @Test
    fun columnChildEnterVisibilityAfterJump() {
        assertContainerJumpDeterminism("column") { kids ->
            NodeSpec(id = "c", frame = FrameSpec(100.0, 100.0, 800.0, 600.0), column = ContainerPayload(children = kids))
        }
    }

    @Test
    fun stackChildEnterVisibilityAfterJump() {
        assertContainerJumpDeterminism("stack") { kids ->
            NodeSpec(id = "c", frame = FrameSpec(100.0, 100.0, 800.0, 300.0), stack = ContainerPayload(children = kids))
        }
    }

    @Test
    fun rowAndColumnChildExitVisibilityAfterJumpBack() {
        for (isRow in listOf(true, false)) {
            val kid = red("kid", listOf(Build.Exit(beat = 1, effect = "appear")))
            val containerNode = if (isRow) {
                NodeSpec(id = "c", frame = FrameSpec(100.0, 100.0, 800.0, 300.0), row = ContainerPayload(children = listOf(kid)))
            } else {
                NodeSpec(id = "c", frame = FrameSpec(100.0, 100.0, 800.0, 300.0), column = ContainerPayload(children = listOf(kid)))
            }
            val doc = docOf(listOf(containerNode))
            val cold0 = DocumentStageHarness(doc, initialIndex = Storyboard.Index(0, 0)).use { it.settle(6).countMatching(::isRed) }
            val cold1 = DocumentStageHarness(doc, initialIndex = Storyboard.Index(0, 1)).use { it.settle(6).countMatching(::isRed) }
            assertTrue(cold0 > 0 && cold1 == 0)
            DocumentStageHarness(doc, initialIndex = Storyboard.Index(0, 1)).use { h ->
                assertEquals(cold1, h.settle(6).countMatching(::isRed))
                assertEquals(cold0, h.jumpAndSettle(Storyboard.Index(0, 0), 8).countMatching(::isRed))
                assertEquals(cold1, h.jumpAndSettle(Storyboard.Index(0, 1), 8).countMatching(::isRed))
            }
        }
    }

    private fun runContainerMidSegment(
        kind: String,
        patchKey: String,
        patch: JsonObject,
        base: ContainerPayload,
    ): Triple<Pair<Int, Int>, Pair<Int, Int>, Pair<Int, Int>> {
        val kids = listOf(red("a"), red("b"))
        val payload = base.copy(children = kids)
        val change = Build.Change(beat = 1, durationMs = 1000, curve = Curve.Linear, set = buildJsonObject { put(patchKey, patch) })
        val node = when (kind) {
            "row" -> NodeSpec(id = "c", frame = FrameSpec(100.0, 100.0, 1600.0, 600.0), row = payload, builds = listOf(change))
            "column" -> NodeSpec(id = "c", frame = FrameSpec(100.0, 100.0, 1600.0, 900.0), column = payload, builds = listOf(change))
            else -> NodeSpec(id = "c", frame = FrameSpec(100.0, 100.0, 1600.0, 600.0), stack = payload, builds = listOf(change))
        }
        val doc = docOf(listOf(node))
        return DocumentStageHarness(doc).use { h ->
            val start = if (kind == "column") h.settle(6).redMinMaxY() else h.settle(6).redMinMaxX()
            val midFrame = h.seekSegment(h.valueStateIndex(0, 0), 0.5f)
            val mid = if (kind == "column") midFrame.redMinMaxY() else midFrame.redMinMaxX()
            val endFrame = h.jumpAndSettle(Storyboard.Index(0, 1), 8)
            val end = if (kind == "column") endFrame.redMinMaxY() else endFrame.redMinMaxX()
            Triple(start, mid, end)
        }
    }

    @Test
    fun rowGapChangeAnimatesMidSegment() {
        val (start, mid, end) = runContainerMidSegment("row", "row", buildJsonObject { put("gap", 600.0) }, ContainerPayload(gap = 0.0))
        assertNotEquals(start, end)
        assertTrue(mid != start && mid != end, "Expected row gap to animate mid-segment: start=$start mid=$mid end=$end")
    }

    @Test
    fun columnGapChangeAnimatesMidSegment() {
        val (start, mid, end) = runContainerMidSegment("column", "column", buildJsonObject { put("gap", 400.0) }, ContainerPayload(gap = 0.0))
        assertNotEquals(start, end)
        assertTrue(mid != start && mid != end, "Expected column gap to animate mid-segment: start=$start mid=$mid end=$end")
    }

    @Test
    fun rowPaddingChangeAnimatesMidSegment() {
        val (start, mid, end) = runContainerMidSegment("row", "row", buildJsonObject { put("padding", 400.0) }, ContainerPayload(padding = PaddingSpec(0.0)))
        assertNotEquals(start, end)
        assertTrue(mid != start && mid != end, "Expected row padding to animate mid-segment: start=$start mid=$mid end=$end")
    }

    @Test
    fun stackPaddingChangeAnimatesMidSegment() {
        val (start, mid, end) = runContainerMidSegment("stack", "stack", buildJsonObject { put("padding", 400.0) }, ContainerPayload(padding = PaddingSpec(0.0)))
        assertNotEquals(start, end)
        assertTrue(mid != start && mid != end, "Expected stack padding to animate mid-segment: start=$start mid=$mid end=$end")
    }

    @Test
    fun loupeShapeAspectRatioCornerRadiusAndMaxZoomAnimateMidSegment() {
        var latestGeom: GlassLoupeGeometry? = null
        val decorator = ContentDecorator { content ->
            CompositionLocalProvider(LocalGlassLoupeGeometryObserver provides { latestGeom = it }) {
                content()
            }
        }
        val doc = docOf(
            listOf(
                NodeSpec(
                    id = "loupe",
                    frame = FrameSpec(0.0, 0.0, 1920.0, 1080.0),
                    loupe = LoupePayload(
                        mode = LoupeModes.GLASS,
                        target = "target",
                        shape = LoupeShapes.CIRCLE,
                        size = 320.0,
                        aspectRatio = 1.0,
                        cornerRadius = 10.0,
                        zoom = 6.0,
                        maxZoom = 2.0,
                        children = listOf(
                            NodeSpec(
                                id = "target",
                                frame = FrameSpec(600.0, 400.0, 200.0, 200.0),
                                shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#38BDF8")),
                            ),
                        ),
                    ),
                    builds = listOf(
                        Build.Change(
                            beat = 1,
                            durationMs = 1000,
                            curve = Curve.Linear,
                            set = buildJsonObject {
                                put("loupe", buildJsonObject {
                                    put("shape", LoupeShapes.ROUNDED_RECT)
                                    put("aspectRatio", 3.0)
                                    put("cornerRadius", 50.0)
                                    put("maxZoom", 6.0)
                                })
                            },
                        ),
                    ),
                ),
            ),
            beats = 2,
        )
        val cfg = DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFontsDirPath(), stageDecorator = decorator)
        DocumentStageHarness(doc, initialConfig = cfg).use { h ->
            h.settle(6)
            val startGeom = assertNotNull(latestGeom, "Expected GlassLoupeGeometry at beat 0")
            assertEquals(GlassLoupeShape.Circle, startGeom.shape)
            assertEquals(2.0f, startGeom.zoom, 0.05f)

            // At t = 0.7f, aspectRatio = 2.4, cornerRadius = 38, maxZoom = 4.8, shape = RoundedRect
            h.seekSegment(h.valueStateIndex(0, 0), 0.7f)
            h.renderCurrent()
            val lateGeom = assertNotNull(latestGeom)
            assertEquals(GlassLoupeShape.RoundedRect, lateGeom.shape)
            assertTrue(lateGeom.zoom > 3.5f && lateGeom.zoom < 5.8f, "Expected maxZoom clamping to animate smoothly: ${lateGeom.zoom}")
            assertTrue(lateGeom.cornerRadiusPx > startGeom.cornerRadiusPx + 10f, "Expected cornerRadius to animate: ${lateGeom.cornerRadiusPx}")
            assertTrue(lateGeom.lensRect.height < startGeom.lensRect.height - 40f, "Expected aspectRatio height change: ${lateGeom.lensRect}")

            h.jumpAndSettle(Storyboard.Index(0, 1), 8)
            val endGeom = assertNotNull(latestGeom)
            assertEquals(6.0f, endGeom.zoom, 0.05f)
            assertTrue(endGeom.lensRect.height < lateGeom.lensRect.height - 10f)
        }
    }

    @Test
    fun textMaxWidthPxChangeAnimatesMidSegment() {
        val doc = docOf(
            listOf(
                NodeSpec(
                    id = "wrap-text",
                    frame = FrameSpec(100.0, 100.0, 1200.0, 400.0),
                    text = TextPayload(
                        value = RichTextValue.Plain("One Two Three Four Five Six Seven Eight"),
                        size = 48.0,
                        color = "#EF4444",
                    ),
                    builds = listOf(
                        Build.Change(
                            beat = 1,
                            durationMs = 1000,
                            curve = Curve.Linear,
                            set = buildJsonObject {
                                put("frame", buildJsonObject { put("w", 240.0) })
                            },
                        ),
                    ),
                ),
            ),
            beats = 2,
        )
        fun RenderedFrame.redInLowerWrapBand(): Int {
            var n = 0
            // y below the single-line baseline (~100 + 60 = 160); 2+ wrapped lines reach y in 180..360.
            for (y in 180 until 360 step 4) {
                for (x in 100 until 400 step 4) {
                    if (isRed(pixelRgba(x, y))) n++
                }
            }
            return n
        }
        DocumentStageHarness(doc).use { h ->
            val startWrapped = h.settle(6).redInLowerWrapBand()
            assertEquals(0, startWrapped, "Wide frame w=1200 must fit on fewer lines above wrap band")

            val lateMid = h.seekSegment(h.valueStateIndex(0, 0), 0.75f).redInLowerWrapBand()
            val endWrapped = h.jumpAndSettle(Storyboard.Index(0, 1), 8).redInLowerWrapBand()
            assertTrue(endWrapped > 0, "Narrow frame w=240 must wrap text into lower band")
            assertTrue(lateMid > 0, "Expected deferred Text maxWidthPx to wrap mid-segment without recomposition (lateMid=$lateMid)")
        }
    }

    @Test
    fun codeSurfaceAndFrameChangeAnimatesMidSegment() {
        val doc = docOf(
            listOf(
                NodeSpec(
                    id = "code-card",
                    frame = FrameSpec(100.0, 100.0, 400.0, 220.0),
                    code = CodePayload(
                        value = "val x = 1\nval y = 2",
                        fit = "fillWidth",
                        surface = SurfaceSpec(
                            fill = Fill.Solid("#1E293B"),
                            cornerRadius = 12.0,
                            padding = PaddingSpec(24.0),
                        ),
                    ),
                    builds = listOf(
                        Build.Change(
                            beat = 1,
                            durationMs = 1000,
                            curve = Curve.Linear,
                            set = buildJsonObject {
                                put("frame", buildJsonObject { put("w", 900.0) })
                                put("code", buildJsonObject {
                                    put("surface", buildJsonObject { put("fill", "#EF4444") })
                                })
                            },
                        ),
                    ),
                ),
            ),
            beats = 2,
        )
        fun RenderedFrame.sampleSurfaceRgb(x: Int, y: Int): IntArray = pixelRgba(x, y)
        DocumentStageHarness(doc).use { h ->
            val startFrame = h.settle(6)
            val startCorner = startFrame.sampleSurfaceRgb(350, 140)
            val startExpandedRight = startFrame.sampleSurfaceRgb(800, 140)
            assertTrue(startCorner[2] > startCorner[0], "Start card surface should be slate-blue: ${startCorner.toList()}")
            assertTrue(startExpandedRight[0] < 30 && startExpandedRight[2] < 40, "Expanded x=800 should be dark bg initially")

            val midFrame = h.seekSegment(h.valueStateIndex(0, 0), 0.5f)
            val midColor = midFrame.sampleSurfaceRgb(650, 140)
            assertTrue(
                midColor[0] > 90 && midColor[2] < 160,
                "Expected Code frame.w and surface fill to interpolate mid-segment at x=650: ${midColor.toList()}",
            )

            val endFrame = h.jumpAndSettle(Storyboard.Index(0, 1), 8)
            val endRight = endFrame.sampleSurfaceRgb(800, 140)
            assertTrue(endRight[0] > 200 && endRight[1] < 90, "End card should fill red out to x=800: ${endRight.toList()}")
        }
    }

    @Test
    fun autoSizedImageInRowKeepsIntrinsicSizeDuringChangeBuild() {
        val root = Files.createTempDirectory("deferred-img-autosize").toFile()
        try {
            val assets = File(root, "deferred-det.assets").apply { mkdirs() }
            writeSolidPng(File(assets, "red.png"), 300, 200, 0xFFFF0000.toInt())
            val doc = docOf(
                listOf(
                    NodeSpec(
                        id = "row",
                        frame = FrameSpec(100.0, 100.0, 1200.0, 600.0),
                        row = ContainerPayload(
                            children = listOf(
                                NodeSpec(
                                    id = "pic",
                                    image = ImagePayload(src = "red.png"),
                                    builds = listOf(
                                        Build.Change(
                                            beat = 1,
                                            durationMs = 1000,
                                            set = buildJsonObject { put("opacity", 0.8) },
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
                beats = 2,
            )
            val cfg = DocumentRenderConfig(baseDensity = 1f, assetsRootDir = root.absolutePath, fontsDir = bundledFontsDirPath())
            DocumentStageHarness(doc, initialConfig = cfg).use { h ->
                val start = h.settle(6).countMatching(::isRed)
                val mid = h.seekSegment(h.valueStateIndex(0, 0), 0.5f).countMatching(::isRed)
                val end = h.jumpAndSettle(Storyboard.Index(0, 1), 8).countMatching(::isRed)
                assertTrue(start > 0, "Auto-sized image must render at beat 0 rest")
                assertTrue(end > 0, "Auto-sized image must render at beat 1 rest")
                assertTrue(mid > start / 2, "Auto-sized image must not collapse mid-segment during Build.Change (start=$start mid=$mid)")
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun shapeAndTextSurfaceFillImageChangeUsesActivePayloadBitmap() {
        val root = Files.createTempDirectory("deferred-fill-img").toFile()
        try {
            val assets = File(root, "deferred-det.assets").apply { mkdirs() }
            writeSolidPng(File(assets, "green.png"), 120, 120, 0xFF22C55E.toInt())
            writeSolidPng(File(assets, "red.png"), 120, 120, 0xFFEF4444.toInt())

            val doc = docOf(
                listOf(
                    NodeSpec(
                        id = "shape-img",
                        frame = FrameSpec(100.0, 100.0, 300.0, 200.0),
                        shape = ShapePayload(
                            geometry = ShapeGeometry.Rect,
                            fill = Fill.Image(ImageFillSpec(src = "green.png")),
                        ),
                        builds = listOf(
                            Build.Change(
                                beat = 1,
                                durationMs = 1000,
                                curve = Curve.Linear,
                                set = buildJsonObject {
                                    put("shape", buildJsonObject {
                                        put("fill", buildJsonObject {
                                            put("image", buildJsonObject { put("src", "red.png") })
                                        })
                                    })
                                },
                            ),
                        ),
                    ),
                    NodeSpec(
                        id = "text-surface-img",
                        frame = FrameSpec(500.0, 100.0, 420.0, 200.0),
                        text = TextPayload(
                            value = RichTextValue.Plain("Hi"),
                            size = 24.0,
                            surface = SurfaceSpec(
                                fill = Fill.Solid("#2563EB"),
                                cornerRadius = 12.0,
                                padding = PaddingSpec(24.0),
                            ),
                        ),
                        builds = listOf(
                            Build.Change(
                                beat = 1,
                                durationMs = 1000,
                                curve = Curve.Linear,
                                set = buildJsonObject {
                                    put("text", buildJsonObject {
                                        put("surface", buildJsonObject {
                                            put("fill", buildJsonObject {
                                                put("image", buildJsonObject { put("src", "red.png") })
                                            })
                                        })
                                    })
                                },
                            ),
                        ),
                    ),
                ),
                beats = 2,
            )
            val cfg = DocumentRenderConfig(baseDensity = 1f, assetsRootDir = root.absolutePath, fontsDir = bundledFontsDirPath())
            DocumentStageHarness(doc, initialConfig = cfg).use { h ->
                val startFrame = h.settle(6)
                assertTrue(isGreen(startFrame.pixelRgba(250, 200)), "Shape Fill.Image should start green: ${startFrame.pixelRgba(250, 200).toList()}")
                assertTrue(isBlue(startFrame.pixelRgba(850, 240)), "Text surface should start blue: ${startFrame.pixelRgba(850, 240).toList()}")

                val lateFrame = h.seekSegment(h.valueStateIndex(0, 0), 0.75f)
                assertTrue(isRed(lateFrame.pixelRgba(250, 200)), "Shape Fill.Image must switch to red.png mid-segment: ${lateFrame.pixelRgba(250, 200).toList()}")
                assertTrue(isRed(lateFrame.pixelRgba(850, 240)), "Text surface Fill.Image must render red.png mid-segment: ${lateFrame.pixelRgba(850, 240).toList()}")
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun travellingStackAndFlowGainingSurfaceDoNotFlashSettledSurfaceAtStart() {
        val doc = DeckDocument(
            id = "deferred-travel-surf",
            title = "Travelling Surface Flash Check",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s0",
                    beats = listOf(BeatSpec()),
                    transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear),
                    nodes = listOf(
                        NodeSpec(
                            id = "travel-stack",
                            frame = FrameSpec(100.0, 100.0, 400.0, 300.0),
                            stack = ContainerPayload(
                                surface = null,
                                padding = PaddingSpec(24.0),
                                children = listOf(
                                    NodeSpec(
                                        id = "s-child",
                                        frame = FrameSpec(0.0, 0.0, 80.0, 80.0),
                                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#38BDF8")),
                                    ),
                                ),
                            ),
                        ),
                        NodeSpec(
                            id = "travel-row",
                            frame = FrameSpec(600.0, 100.0, 400.0, 300.0),
                            row = ContainerPayload(
                                surface = null,
                                padding = PaddingSpec(24.0),
                                children = listOf(
                                    NodeSpec(
                                        id = "r-child",
                                        frame = FrameSpec(w = 80.0, h = 80.0),
                                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#38BDF8")),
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
                            id = "travel-stack",
                            frame = FrameSpec(100.0, 450.0, 400.0, 300.0),
                            stack = ContainerPayload(
                                surface = SurfaceSpec(fill = Fill.Solid("#EF4444"), cornerRadius = 12.0),
                                padding = PaddingSpec(24.0),
                                children = listOf(
                                    NodeSpec(
                                        id = "s-child",
                                        frame = FrameSpec(0.0, 0.0, 80.0, 80.0),
                                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#38BDF8")),
                                    ),
                                ),
                            ),
                        ),
                        NodeSpec(
                            id = "travel-row",
                            frame = FrameSpec(600.0, 450.0, 400.0, 300.0),
                            row = ContainerPayload(
                                surface = SurfaceSpec(fill = Fill.Solid("#22C55E"), cornerRadius = 12.0),
                                padding = PaddingSpec(24.0),
                                children = listOf(
                                    NodeSpec(
                                        id = "r-child",
                                        frame = FrameSpec(w = 80.0, h = 80.0),
                                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#38BDF8")),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        DocumentStageHarness(doc).use { h ->
            h.settle(4)
            // Capture at ~12% into 1000ms MagicMove (t < 0.5f): neither container should flash settled surfaces!
            val (early, _) = h.advanceAndCaptureAt(
                direction = AdvanceDirection.Forward,
                targetCanonicalFraction = 0.12f,
                stepMs = 20L,
            )
            assertEquals(0, early.countMatching(::isRed), "Travelling Stack must not flash settled red surface at early t < 0.5f")
            assertEquals(0, early.countMatching(::isGreen), "Travelling Row must not flash settled green surface at early t < 0.5f")

            val settled = h.jumpAndSettle(Storyboard.Index(1, 0), 8)
            assertTrue(settled.countMatching(::isRed) > 100, "Settled Slide 1 Stack must display red surface")
            assertTrue(settled.countMatching(::isGreen) > 100, "Settled Slide 1 Row must display green surface")
        }
    }

    @Test
    fun noOpChangeRendersIdenticallyMidSegmentAndAtRest() {
        val root = Files.createTempDirectory("deferred-noop-parity").toFile()
        try {
            val assets = File(root, "deferred-det.assets").apply { mkdirs() }
            writeSolidPng(File(assets, "badge.png"), 48, 48, 0xFF22C55E.toInt())

            val noOpChange = Build.Change(
                beat = 1,
                durationMs = 1000,
                curve = Curve.Linear,
                set = buildJsonObject { put("opacity", 1.0) },
            )

            val cases: List<Pair<String, List<NodeSpec>>> = listOf(
                "code-custom-surface-null-padding" to listOf(
                    NodeSpec(
                        id = "code-node",
                        frame = FrameSpec(100.0, 100.0, 520.0, 300.0),
                        code = CodePayload(
                            value = "val answer = 42",
                            surface = SurfaceSpec(
                                fill = Fill.Solid("#1E293B"),
                                cornerRadius = 12.0,
                                padding = null,
                            ),
                        ),
                        builds = listOf(noOpChange),
                    ),
                ),
                "auto-row-space-between-gap" to listOf(
                    NodeSpec(
                        id = "row-node",
                        frame = FrameSpec(100.0, 100.0, null, 200.0),
                        row = ContainerPayload(
                            justify = "spaceBetween",
                            gap = 120.0,
                            surface = SurfaceSpec(fill = Fill.Solid("#1E293B"), cornerRadius = 8.0),
                            children = listOf(
                                NodeSpec(
                                    id = "b1",
                                    frame = FrameSpec(w = 80.0, h = 80.0),
                                    shape = ShapePayload(ShapeGeometry.Rect, fill = Fill.Solid("#EF4444")),
                                ),
                                NodeSpec(
                                    id = "b2",
                                    frame = FrameSpec(w = 80.0, h = 80.0),
                                    shape = ShapePayload(ShapeGeometry.Rect, fill = Fill.Solid("#3B82F6")),
                                ),
                            ),
                        ),
                        builds = listOf(noOpChange),
                    ),
                ),
                "stack-and-text-fill-image-fit-none" to listOf(
                    NodeSpec(
                        id = "stack-img",
                        frame = FrameSpec(100.0, 100.0, 300.0, 200.0),
                        stack = ContainerPayload(
                            surface = SurfaceSpec(
                                fill = Fill.Image(ImageFillSpec(src = "badge.png", fit = "none")),
                                cornerRadius = 12.0,
                            ),
                        ),
                        builds = listOf(noOpChange),
                    ),
                    NodeSpec(
                        id = "text-img",
                        frame = FrameSpec(500.0, 100.0, 300.0, 200.0),
                        text = TextPayload(
                            value = RichTextValue.Plain("Hi"),
                            size = 32.0,
                            color = "#F8FAFC",
                            surface = SurfaceSpec(
                                fill = Fill.Image(ImageFillSpec(src = "badge.png", fit = "none")),
                                cornerRadius = 12.0,
                            ),
                        ),
                        builds = listOf(noOpChange),
                    ),
                ),
            )

            val cfg = DocumentRenderConfig(
                baseDensity = 1f,
                assetsRootDir = root.absolutePath,
                fontsDir = bundledFontsDirPath(),
            )
            for ((label, nodes) in cases) {
                val doc = docOf(nodes, beats = 2)
                DocumentStageHarness(doc, initialConfig = cfg).use { h ->
                    val rest = h.settle(6)
                    val mid = h.seekSegment(h.valueStateIndex(0, 0), 0.5f)
                    val diff = diffFrames(rest, mid, tolerance = 0)
                    assertEquals(
                        0,
                        diff.differingPixels,
                        "No-op Build.Change case '$label' must render pixel-identically mid-segment and at rest " +
                            "(differingPixels=${diff.differingPixels}, maxDelta=${diff.maxChannelDelta})",
                    )
                }
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun calloutLoupeZoomChangeAnimatesMidSegment() {
        val doc = docOf(
            listOf(
                NodeSpec(
                    id = "callout-loupe",
                    frame = FrameSpec(0.0, 0.0, 1920.0, 1080.0),
                    loupe = LoupePayload(
                        mode = LoupeModes.CALLOUT,
                        target = "target",
                        align = "centerEnd",
                        diameter = 320.0,
                        zoom = 1.5,
                        children = listOf(
                            NodeSpec(
                                id = "backdrop",
                                frame = FrameSpec(200.0, 340.0, 400.0, 400.0),
                                shape = ShapePayload(ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")),
                            ),
                            NodeSpec(
                                id = "target",
                                frame = FrameSpec(380.0, 520.0, 40.0, 40.0),
                                shape = ShapePayload(ShapeGeometry.Rect, fill = Fill.Solid("#EF4444")),
                            ),
                        ),
                    ),
                    builds = listOf(
                        Build.Change(
                            beat = 1,
                            durationMs = 1000,
                            curve = Curve.Linear,
                            set = buildJsonObject {
                                put("loupe", buildJsonObject { put("zoom", 4.5) })
                            },
                        ),
                    ),
                ),
            ),
            beats = 2,
        )
        fun RenderedFrame.redInCalloutLens(): Int {
            var n = 0
            var y = 0
            while (y < height) {
                var x = width * 3 / 4
                while (x < width) {
                    if (isRed(pixelRgba(x, y))) n++
                    x += 2
                }
                y += 2
            }
            return n
        }

        DocumentStageHarness(doc).use { h ->
            val startCount = h.settle(6).redInCalloutLens()
            val midCount = h.seekSegment(h.valueStateIndex(0, 0), 0.5f).redInCalloutLens()
            val endCount = h.jumpAndSettle(Storyboard.Index(0, 1), 8).redInCalloutLens()
            assertTrue(startCount > 0, "Expected magnified red target inside callout lens at beat 0 (start=$startCount)")
            assertTrue(
                midCount > startCount + 20 && midCount < endCount - 20,
                "Expected callout loupe zoom to animate smoothly mid-segment: start=$startCount mid=$midCount end=$endCount",
            )
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun travellingStackAndFlowContainersDoNotFallBackToSettledSurfaceWhenLiveSurfaceIsNull() {
        val redSurface = SurfaceSpec(fill = Fill.Solid("#EF4444"), cornerRadius = 12.0)
        val stackFrom = NodeSpec(
            id = "c-stack",
            frame = FrameSpec(0.0, 0.0, 320.0, 180.0),
            stack = ContainerPayload(surface = null),
        )
        val stackTo = stackFrom.copy(stack = ContainerPayload(surface = redSurface))
        val flowFrom = NodeSpec(
            id = "c-flow",
            frame = FrameSpec(0.0, 0.0, 320.0, 180.0),
            row = ContainerPayload(surface = null),
        )
        val flowTo = flowFrom.copy(row = ContainerPayload(surface = redSurface))

        val slideA = SlideSpec(id = "s0", beats = listOf(BeatSpec()), nodes = listOf(stackFrom, flowFrom))
        val slideB = SlideSpec(id = "s1", beats = listOf(BeatSpec()), nodes = listOf(stackTo, flowTo))
        val doc = DeckDocument(
            id = "travelling-null-surface-check",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(slideA, slideB),
        )
        val theme = DeckThemes.stageDark()
        val ctx = DocumentNodeRenderContext(
            document = doc,
            slide = slideA,
            sceneIndex = 0,
            beatIndex = 0,
            structuralClock = DeckClock(DocSegment.Cross("s0", "s1"), t = 100f, effMs = 1000f),
            clockProvider = { DeckClock(DocSegment.Cross("s0", "s1"), t = 100f, effMs = 1000f) },
            segmentPlan = SegmentPlanner.planTransition(doc, "s0", "s1"),
            frameTransition = null,
            session = RenderSession.forStill(doc),
            config = DocumentRenderConfig(baseDensity = 1f),
            theme = theme,
            slidePalette = null,
            effectiveSolidBg = null,
            colorResolver = DocumentColorResolver(null, theme),
            fontResolverHandle = null,
            reducedMotion = false,
            stageSize = Size(320f, 180f),
            isAnimatedMount = true,
        )
        val transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear)

        fun renderAndCountRed(content: @androidx.compose.runtime.Composable () -> Unit): Int {
            var count = -1
            var error: Throwable? = null
            SwingUtilities.invokeAndWait {
                val scene = ImageComposeScene(width = 320, height = 180, density = Density(1f)) {
                    Box(Modifier.fillMaxSize()) {
                        content()
                    }
                }
                try {
                    val img = scene.render(nanoTime = 16_000_000L)
                    val frame = readSkiaImageFrame(img)
                    count = frame.countMatching(::isRed)
                } catch (t: Throwable) {
                    error = t
                } finally {
                    scene.close()
                }
            }
            error?.let { throw it }
            return count
        }

        val stackRed = renderAndCountRed {
            TravellingStackContainer(
                fromNode = stackFrom,
                toNode = stackTo,
                settledNode = stackTo,
                fromSlide = slideA,
                resolvedNodeProvider = { stackFrom },
                moveProgressProvider = { 0.1f },
                exitAlphaProvider = { 1f },
                enterAlphaProvider = { 0f },
                transitionSpec = transition,
                toSlideTransition = null,
                moveTrack = null,
                ctx = ctx,
                modifier = Modifier.fillMaxSize(),
            )
        }
        assertEquals(0, stackRed, "TravellingStackContainer must not fall back to settledNode surface when live surface is null")

        val flowRed = renderAndCountRed {
            TravellingFlowContainer(
                fromNode = flowFrom,
                toNode = flowTo,
                settledNode = flowTo,
                isRow = true,
                fromSlide = slideA,
                resolvedNodeProvider = { flowFrom },
                moveProgressProvider = { 0.1f },
                exitAlphaProvider = { 1f },
                enterAlphaProvider = { 0f },
                transitionSpec = transition,
                toSlideTransition = null,
                moveTrack = null,
                ctx = ctx,
                modifier = Modifier.fillMaxSize(),
            )
        }
        assertEquals(0, flowRed, "TravellingFlowContainer must not fall back to settledNode surface when live surface is null")
    }

    @Test
    fun unmatchedEffectsCacheInvalidatesWhenLookaheadVersionChanges() {
        val transition = TransitionSpec(
            type = TransitionType.MagicMove,
            durationMs = 1000,
            unmatchedExit = "moveIn",
            direction = "left",
            fadeUnmatched = true,
        )
        val fromSlide = SlideSpec(
            id = "a",
            beats = listOf(BeatSpec()),
            transition = transition,
            nodes = listOf(
                NodeSpec(id = "shared", frame = FrameSpec(100.0, 100.0, 100.0, 100.0), shape = ShapePayload(ShapeGeometry.Rect)),
                NodeSpec(id = "old", frame = FrameSpec(100.0, 100.0, w = null, h = null), shape = ShapePayload(ShapeGeometry.Rect)),
            ),
        )
        val toSlide = SlideSpec(
            id = "b",
            beats = listOf(BeatSpec()),
            nodes = listOf(
                NodeSpec(id = "shared", frame = FrameSpec(500.0, 100.0, 100.0, 100.0), shape = ShapePayload(ShapeGeometry.Rect)),
            ),
        )
        val doc = DeckDocument(id = "unmatched-cache", slides = listOf(fromSlide, toSlide))
        val plan = SegmentPlanner.planTransition(doc, "a", "b")
        val theme = DeckThemes.stageDark()
        val lookahead = CrossSlideLookaheadGeometryStore()
        val cache = UnmatchedEffectsEvalCache(
            transitionSpec = transition,
            plan = plan,
            reducedMotion = false,
            fromSlide = fromSlide,
            toSlide = toSlide,
            colorResolver = DocumentColorResolver(null, theme),
            stageSize = Size(300f, 200f),
            density = 1f,
            lookaheadStore = lookahead,
        )

        val beforePut = cache.evaluate(500f)
        val cachedHit = cache.evaluate(500f)
        assertTrue(beforePut === cachedHit, "Identical (tMs, lookaheadVersion) must return cached MagicMoveUnmatchedEffects instance")

        lookahead.put(
            MeasuredEndpointGeometry(
                slideId = "a",
                nodeId = "old",
                localX = 100.0,
                localY = 100.0,
                widthPx = 600,
                heightPx = 200,
                stageAffine = Affine2D(),
                decomposed = DecomposedTransform(0.0, 0.0, 0.0, 1.0, 1.0),
            ),
        )

        val afterPut = cache.evaluate(500f)
        assertNotEquals(
            beforePut.exits.getValue("old").translationX,
            afterPut.exits.getValue("old").translationX,
            "UnmatchedEffectsEvalCache must invalidate and recompute when lookaheadStore.version advances at the same tMs",
        )
    }

    @Test
    fun specimenReadingParamInCompositionSkipsRecompositionDuringNonSpecimenChange() {
        var specimenComposeCount = 0
        val registry = deckSpecimens {
            specimen("probe") {
                val scale = float("scale", 1f, 0f..10f)
                content {
                    specimenComposeCount++
                    scale()
                    Box(Modifier.fillMaxSize())
                }
            }
        }
        val doc = docOf(
            listOf(
                NodeSpec(
                    id = "spec-node",
                    frame = FrameSpec(100.0, 100.0, 300.0, 200.0),
                    specimen = SpecimenPayload(
                        ref = "probe",
                        params = mapOf("scale" to JsonPrimitive(2.0)),
                    ),
                    builds = listOf(
                        Build.Change(
                            beat = 1,
                            durationMs = 1000,
                            curve = Curve.Linear,
                            set = buildJsonObject { put("opacity", 0.2) },
                        ),
                    ),
                ),
            ),
            beats = 2,
        )
        val cfg = DocumentRenderConfig(
            baseDensity = 1f,
            fontsDir = bundledFontsDirPath(),
            specimens = registry,
        )
        DocumentStageHarness(doc, initialConfig = cfg).use { h ->
            h.settle(6)
            val seg = h.valueStateIndex(0, 0)
            h.seekSegment(seg, 0.1f, rebuildScene = false)
            val afterEntryCount = specimenComposeCount
            assertTrue(afterEntryCount >= 1, "Specimen content must compose at least once initially")

            for (step in 2..9) {
                h.seekSegment(seg, step / 10f, rebuildScene = false)
            }
            assertEquals(
                afterEntryCount,
                specimenComposeCount,
                "Specimen reading param() in composition must not recompose across frames when only node opacity animates",
            )
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun magnifierLoupeStageDeferredProvidersMeasureAndRenderUnderUnboundedConstraints() {
        var measuredSize: Pair<Int, Int>? = null
        var error: Throwable? = null
        SwingUtilities.invokeAndWait {
            val scene = ImageComposeScene(width = 400, height = 300, density = Density(1f)) {
                CompositionLocalProvider(LocalDeckTheme provides DeckThemes.stageDark()) {
                    Layout(
                        content = {
                            MagnifierLoupeStage(
                                targetKey = "target",
                                progress = { 1f },
                                zoomProvider = { 2f },
                                loupeDiameterProvider = { 120.dp },
                                loupeAlignmentProvider = { Alignment.CenterEnd },
                                lensBackgroundColorProvider = { Color(0xFF101820) },
                            ) {
                                Box(
                                    Modifier
                                        .size(180.dp, 120.dp)
                                        .decorate("target")
                                        .background(Color.Red),
                                )
                            }
                        },
                    ) { measurables, _ ->
                        // Pass completely unbounded constraints (maxWidth = Infinity, maxHeight = Infinity).
                        val p = measurables.single().measure(Constraints())
                        measuredSize = p.width to p.height
                        layout(400, 300) {
                            p.place(0, 0)
                        }
                    }
                }
            }
            try {
                val img = scene.render(nanoTime = 16_000_000L)
                img.close()
            } catch (t: Throwable) {
                error = t
            } finally {
                scene.close()
            }
        }
        error?.let { throw it }
        val (w, h) = assertNotNull(measuredSize, "MagnifierLoupeStage must measure cleanly under unbounded constraints")
        assertTrue(w > 0 && h > 0, "Expected positive measured dimensions under unbounded constraints, got ${w}x$h")
    }

    @Test
    fun chartChangeColorsAndLabelSizeSwitchAtMidpoint() {
        val doc = docOf(
            listOf(
                NodeSpec(
                    id = "chart-style-change",
                    frame = FrameSpec(160.0, 120.0, 960.0, 540.0),
                    chart = ChartPayload(
                        type = ChartType.Bar,
                        categories = listOf("Alpha", "Beta"),
                        series = listOf(ChartSeries("Series1", listOf(40.0, 80.0))),
                        colors = listOf("#FF0000"),
                        labelSize = 14.0,
                    ),
                    builds = listOf(
                        Build.Change(
                            beat = 1,
                            durationMs = 1000,
                            curve = Curve.Linear,
                            set = buildJsonObject {
                                put("chart", buildJsonObject {
                                    put("colors", buildJsonArray { add(JsonPrimitive("#0000FF")) })
                                    put("labelSize", 48.0)
                                })
                            },
                        ),
                    ),
                ),
            ),
            beats = 2,
        )
        DocumentStageHarness(doc).use { h ->
            h.settle(6)
            val seg = h.valueStateIndex(0, 0)
            val early = h.seekSegment(seg, 0.25f)
            val late = h.seekSegment(seg, 0.75f)
            val settled = h.jumpAndSettle(Storyboard.Index(0, 1))

            val earlyRed = early.countMatching(::isRed)
            val earlyBlue = early.countMatching(::isBlue)
            assertTrue(
                earlyRed > 0 && earlyBlue == 0,
                "Expected starting #FF0000 palette at t=0.25 (earlyRed=$earlyRed, earlyBlue=$earlyBlue)",
            )

            val lateRed = late.countMatching(::isRed)
            val lateBlue = late.countMatching(::isBlue)
            assertTrue(
                lateBlue > 0 && lateRed == 0,
                "Expected ending #0000FF palette at t=0.75 (lateRed=$lateRed, lateBlue=$lateBlue)",
            )

            val settledBlue = settled.countMatching(::isBlue)
            assertEquals(settledBlue, lateBlue, "Expected t=0.75 bar pixels to match Beat 1 settled palette")

            // Axis labels render in 0.55-alpha foreground ink; labelSize 48.0 emits significantly
            // more neutral label ink pixels across the chart bounds than labelSize 14.0.
            fun axisLabelInkCount(frame: RenderedFrame): Int {
                var n = 0
                for (y in 120 until 660) {
                    for (x in 160 until 1120) {
                        val p = frame.pixelRgba(x, y)
                        if (p[0] > 55 && p[1] > 55 && p[2] > 55) n++
                    }
                }
                return n
            }
            val earlyLabelInk = axisLabelInkCount(early)
            val lateLabelInk = axisLabelInkCount(late)
            val settledLabelInk = axisLabelInkCount(settled)
            assertTrue(
                earlyLabelInk > 0 && lateLabelInk > earlyLabelInk * 2,
                "Expected larger axis labels after labelSize 14->48 switch at t=0.75 (early=$earlyLabelInk, late=$lateLabelInk)",
            )
            assertEquals(settledLabelInk, lateLabelInk, "Expected t=0.75 label pixels to match Beat 1 settled labelSize")
        }
    }

    @Test
    fun flowChildWeightChangeBuildUpdatesRowAndColumnLayoutAtMidpoint() {
        fun buildWeightedFlowDoc(isRow: Boolean): DeckDocument {
            val weightChange = Build.Change(
                beat = 1,
                durationMs = 1000,
                curve = Curve.Linear,
                set = buildJsonObject {
                    put("weight", JsonPrimitive(3.0))
                },
            )
            val redChild = NodeSpec(
                id = "weighted-red",
                weight = 1.0,
                frame = if (isRow) FrameSpec(h = 200.0) else FrameSpec(w = 400.0),
                shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FF0000")),
                builds = listOf(weightChange),
            )
            val blueChild = NodeSpec(
                id = "weighted-blue",
                weight = 1.0,
                frame = if (isRow) FrameSpec(h = 200.0) else FrameSpec(w = 400.0),
                shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#0000FF")),
            )
            val containerPayload = ContainerPayload(children = listOf(redChild, blueChild))
            val containerNode = NodeSpec(
                id = if (isRow) "flow-row" else "flow-col",
                frame = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 200.0),
                row = if (isRow) containerPayload else null,
                column = if (!isRow) containerPayload else null,
            )
            return docOf(listOf(containerNode), beats = 2)
        }

        for (isRow in listOf(true, false)) {
            val label = if (isRow) "Row" else "Column"
            DocumentStageHarness(buildWeightedFlowDoc(isRow)).use { h ->
                h.settle(6)
                val seg = h.valueStateIndex(0, 0)
                val early = h.seekSegment(seg, 0.25f)
                val late = h.seekSegment(seg, 0.75f)
                val settled = h.jumpAndSettle(Storyboard.Index(0, 1))

                val earlyRed = early.countMatching(::isRed)
                val earlyBlue = early.countMatching(::isBlue)
                assertTrue(
                    earlyRed > 0 && kotlin.math.abs(earlyRed - earlyBlue) <= earlyRed * 0.05,
                    "$label at t=0.25 should keep 1:1 weights (earlyRed=$earlyRed, earlyBlue=$earlyBlue)",
                )

                val lateRed = late.countMatching(::isRed)
                val lateBlue = late.countMatching(::isBlue)
                assertTrue(
                    lateBlue > 0 && lateRed >= lateBlue * 2.5,
                    "$label at t=0.75 should switch to 3:1 weights (lateRed=$lateRed, lateBlue=$lateBlue)",
                )
                assertEquals(
                    settled.countMatching(::isRed),
                    lateRed,
                    "$label t=0.75 red pixel count should match Beat 1 settled layout",
                )
                assertEquals(
                    settled.countMatching(::isBlue),
                    lateBlue,
                    "$label t=0.75 blue pixel count should match Beat 1 settled layout",
                )
            }
        }
    }
}
