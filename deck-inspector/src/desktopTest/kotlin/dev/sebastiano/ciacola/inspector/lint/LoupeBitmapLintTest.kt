package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.LoupeGlass
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LoupeBitmapLintTest {
    private val sizes = mapOf("small.png" to (400 to 300), "big.png" to (3200 to 2400))
    private val probe = DocumentLoupeLint.SizeProbe { sizes[it] }

    private fun slide(loupe: LoupePayload, builds: List<Build> = emptyList()) = SlideSpec(
        id = "s",
        beats = listOf(BeatSpec(), BeatSpec()),
        nodes = listOf(
            NodeSpec(
                id = "lens",
                loupe = loupe.copy(
                    children = listOf(
                        NodeSpec(id = "shot", frame = FrameSpec(w = 800.0, h = 600.0), image = ImagePayload(src = loupe.target)),
                    ),
                ),
                builds = builds,
            ),
        ),
    )

    private fun lint(slide: SlideSpec): List<DocumentLintIssue> {
        val out = linkedMapOf<String, DocumentLintIssue>()
        DocumentLoupeLint.collect(slide, 0, out, probe)
        return out.values.toList()
    }

    @Test
    fun `a low-resolution image under a high maxZoom is flagged with the zoom it softens at`() {
        // 400x300 shown at 800x600 is already 2x; a 4x lens shows it at 8x.
        val issues = lint(slide(LoupePayload(target = "small.png", mode = "glass", zoom = 2.0, maxZoom = 4.0)))
        val issue = issues.single()
        assertEquals("LOUPE_BITMAP_UPSCALED", issue.code)
        assertEquals("shot", issue.nodeId)
        assertTrue("0.5×" in issue.detail && "4×" in issue.detail, issue.detail)
    }

    @Test
    fun `an image with enough source pixels is not flagged`() {
        // 3200x2400 shown at 800x600 holds up to 4x.
        assertEquals(emptyList(), lint(slide(LoupePayload(target = "big.png", mode = "glass", zoom = 2.0, maxZoom = 4.0))))
        assertEquals(1, lint(slide(LoupePayload(target = "big.png", mode = "glass", maxZoom = 5.0))).size)
    }

    @Test
    fun `callout loupes are never checked`() {
        assertEquals(emptyList(), lint(slide(LoupePayload(target = "small.png", zoom = 6.0))))
    }

    @Test
    fun `without maxZoom the highest change-build zoom counts`() {
        val zoomTo5 = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("loupe") { put("zoom", 5.0) } })
        val withBuild = slide(LoupePayload(target = "big.png", mode = "glass", zoom = 2.0), listOf(zoomTo5))
        assertEquals(5.0, DocumentLoupeLint.highestZoom(withBuild.nodes.single()))
        assertEquals(1, lint(withBuild).size)
    }

    private fun maxZoomTo(beat: Int, value: Double) =
        Build.Change(beat = beat, set = buildJsonObject { putJsonObject("loupe") { put("maxZoom", value) } })

    @Test
    fun `a build that raises maxZoom past the image's pixels is flagged`() {
        // big.png holds up to 4x here.
        val lens = LoupePayload(target = "big.png", mode = "glass", maxZoom = 3.0)
        val issue = lint(slide(lens, listOf(maxZoomTo(1, 5.0)))).single()
        assertTrue("up to 5×" in issue.detail, issue.detail)
        assertEquals(emptyList(), lint(slide(lens, listOf(maxZoomTo(1, 3.5)))))
    }

    @Test
    fun `a zoom that the lens has only while it is hidden is not flagged`() {
        val lens = LoupePayload(target = "big.png", mode = "glass", maxZoom = 5.0)
        assertEquals(emptyList(), lint(slide(lens, listOf(maxZoomTo(1, 3.0), Build.Enter(beat = 1, effect = LoupeGlass.EMERGE)))))
    }

    @Test
    fun `a zoom that the lens has for only part of a beat is flagged`() {
        val raisedThenGone = listOf(maxZoomTo(1, 5.0), Build.Exit(beat = 1, effect = LoupeGlass.MELT))
        assertEquals(1, lint(slide(LoupePayload(target = "big.png", mode = "glass", maxZoom = 3.0), raisedThenGone)).size)

        val shownThenLowered = listOf(Build.Enter(beat = 1, effect = LoupeGlass.EMERGE), maxZoomTo(1, 3.0))
        assertEquals(1, lint(slide(LoupePayload(target = "big.png", mode = "glass", maxZoom = 5.0), shownThenLowered)).size)
    }

    @Test
    fun `a low-resolution image that a build swaps in is flagged`() {
        val swap = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("image") { put("src", "small.png") } })
        val shot = NodeSpec(
            id = "shot",
            frame = FrameSpec(w = 800.0, h = 600.0),
            image = ImagePayload(src = "big.png"),
            builds = listOf(swap),
        )
        val lens = NodeSpec(id = "lens", loupe = LoupePayload(target = "big.png", mode = "glass", maxZoom = 4.0, children = listOf(shot)))
        val issues = lint(SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(lens)))
        assertEquals(listOf(true), issues.map { "'small.png'" in it.detail }, "$issues")
    }

    /** big.png under a glass lens, first at 800x600 and from the second step on at 1600x1200. */
    private fun growingShot(lens: LoupePayload, vararg lensBuilds: Build): SlideSpec {
        // What Studio writes when the author resizes the image on the second step.
        val grow = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("frame") { put("w", 1600.0); put("h", 1200.0) } })
        val shot = NodeSpec(
            id = "shot",
            frame = FrameSpec(w = 800.0, h = 600.0),
            image = ImagePayload(src = "big.png"),
            builds = listOf(grow),
        )
        val node = NodeSpec(id = "lens", loupe = lens.copy(children = listOf(shot)), builds = lensBuilds.toList())
        return SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node))
    }

    @Test
    fun `an image that a build enlarges past its pixels is flagged`() {
        // big.png holds up to 4x at 800x600, and up to 2x at 1600x1200.
        val issue = lint(growingShot(LoupePayload(target = "shot", mode = "glass", maxZoom = 3.0))).single()
        assertEquals("shot", issue.nodeId)
        assertTrue("above 2×" in issue.detail && "up to 3×" in issue.detail, issue.detail)
        assertEquals(emptyList(), lint(growingShot(LoupePayload(target = "shot", mode = "glass", maxZoom = 2.0))))
    }

    @Test
    fun `an enlarged image is checked against the zoom on its own steps`() {
        val lens = LoupePayload(target = "shot", mode = "glass", maxZoom = 3.0)
        // The lens is gone before the image grows.
        val gone = growingShot(lens, Build.Exit(beat = 1, effect = LoupeGlass.MELT))
        val growsLater = gone.copy(
            beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
            nodes = gone.nodes.map { node ->
                val loupe = node.loupe!!
                node.copy(
                    loupe = loupe.copy(
                        children = loupe.children.map { shot ->
                            shot.copy(builds = shot.builds.map { (it as Build.Change).copy(beat = 2) })
                        },
                    ),
                )
            },
        )
        assertEquals(emptyList(), lint(growsLater))
        // While both play on one step, the lens still shows the image as it grows.
        assertEquals(1, lint(gone).size)
    }

    @Test
    fun `an image stretched past its pixels after the lens is gone is not flagged`() {
        val gone = growingShot(LoupePayload(target = "shot", mode = "glass", maxZoom = 3.0), Build.Exit(beat = 1, effect = LoupeGlass.MELT))
        val stretched = Build.Change(beat = 2, set = buildJsonObject { putJsonObject("frame") { put("w", 4800.0); put("h", 3600.0) } })
        val slide = gone.copy(
            beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
            nodes = gone.nodes.map { node ->
                val loupe = node.loupe!!
                node.copy(loupe = loupe.copy(children = loupe.children.map { it.copy(builds = listOf(stretched)) }))
            },
        )
        assertEquals(emptyList(), lint(slide))
    }

    @Test
    fun `an image that is not on the slide together with the lens is not flagged`() {
        val overview = NodeSpec(
            id = "overview",
            frame = FrameSpec(w = 800.0, h = 600.0),
            image = ImagePayload(src = "small.png"),
            builds = listOf(Build.Exit(beat = 1, effect = "dissolve")),
        )
        val detail = NodeSpec(
            id = "detail",
            frame = FrameSpec(w = 800.0, h = 600.0),
            image = ImagePayload(src = "big.png"),
            builds = listOf(Build.Enter(beat = 1, effect = "dissolve")),
        )
        fun slideWithLensOn(beat: Int) = SlideSpec(
            id = "s",
            beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
            nodes = listOf(
                NodeSpec(
                    id = "lens",
                    loupe = LoupePayload(target = "detail", mode = "glass", zoom = 3.0, children = listOf(overview, detail)),
                    builds = listOf(Build.Enter(beat = beat, effect = LoupeGlass.EMERGE)),
                ),
            ),
        )
        // The low-resolution overview left on the step before the lens comes.
        assertEquals(emptyList(), lint(slideWithLensOn(2)))
        // On the step where both play, the lens still shows it.
        assertEquals(listOf<String?>("overview"), lint(slideWithLensOn(1)).map { it.nodeId })
    }

    @Test
    fun `an image with only a width is not enlarged to it`() {
        // The stage shows the 400x300 image at its own size in the middle of the 800 wide frame.
        val node = NodeSpec(id = "n", frame = FrameSpec(w = 800.0), image = ImagePayload(src = "x"))
        assertEquals(1.0, DocumentLoupeLint.displayScale(node, null, 400, 300))
        assertEquals(0.25, DocumentLoupeLint.displayScale(node, null, 3200, 2400))
    }

    @Test
    fun `display scale follows the image fit`() {
        val node = NodeSpec(id = "n", frame = FrameSpec(w = 400.0, h = 400.0), image = ImagePayload(src = "x"))
        assertEquals(0.5, DocumentLoupeLint.displayScale(node, null, 800, 400))
        assertEquals(1.0, DocumentLoupeLint.displayScale(node, "cover", 800, 400))
        assertEquals(1.0, DocumentLoupeLint.displayScale(NodeSpec(id = "bare", image = ImagePayload(src = "x")), null, 800, 400))
    }

    private fun loupeChange(beat: Int, patch: JsonObjectBuilder.() -> Unit) =
        Build.Change(beat = beat, set = buildJsonObject { putJsonObject("loupe", patch) })

    private fun highestZoom(loupe: LoupePayload, vararg builds: Build): Double =
        DocumentLoupeLint.highestZoom(slide(loupe, builds.toList()).nodes.single())

    // big.png holds up to 4x here.
    private val glass = LoupePayload(target = "big.png", mode = "glass", zoom = 2.0)
    private val nearest = glass.copy(bitmapSampling = "nearest")

    @Test
    fun `a lens that shows the pixels on purpose is not flagged`() {
        assertEquals(emptyList(), lint(slide(LoupePayload(target = "small.png", mode = "glass", maxZoom = 4.0, bitmapSampling = "nearest"))))
        assertEquals(emptyList(), lint(slide(nearest, listOf(loupeChange(1) { put("zoom", 6.0) }))))
        assertEquals(1, lint(slide(glass.copy(bitmapSampling = "smooth"), listOf(loupeChange(1) { put("zoom", 6.0) }))).size)
    }

    @Test
    fun `a lens that becomes smooth is flagged for the zoom it then has`() {
        val smoothAndCloser = loupeChange(1) { put("bitmapSampling", "smooth"); put("zoom", 6.0) }
        assertTrue("up to 6×" in lint(slide(nearest, listOf(smoothAndCloser))).single().detail)
        // Only the pixel view is close, and the lens moves out before it is smooth.
        val smoothAndFarther = loupeChange(1) { put("bitmapSampling", "smooth"); put("zoom", 2.0) }
        assertEquals(emptyList(), lint(slide(nearest.copy(zoom = 6.0), listOf(smoothAndFarther))))
        assertEquals(2.0, highestZoom(nearest, loupeChange(1) { put("zoom", 6.0) }, smoothAndFarther))
    }

    @Test
    fun `a lens keeps the sampling of the step before while a step plays`() {
        val toNearest = loupeChange(1) { put("bitmapSampling", "nearest") }
        assertEquals(6.0, highestZoom(glass, toNearest, loupeChange(1) { put("zoom", 6.0) }), "The lens is smooth while it zooms in")
        assertEquals(2.0, highestZoom(glass, toNearest, loupeChange(2) { put("zoom", 6.0) }))
    }

    @Test
    fun `a zoom above the default maxZoom is reported as the zoom that draws`() {
        val lens = glass.copy(zoom = 12.0)
        assertEquals(8.0, highestZoom(lens))
        assertTrue("up to 8×" in lint(slide(lens)).single().detail)
        assertEquals(12.0, highestZoom(lens.copy(maxZoom = 12.0)))
    }

    @Test
    fun `a change that does not decode does not stop the check`() {
        assertEquals(5.0, highestZoom(glass.copy(zoom = 5.0), loupeChange(1) { put("zoom", "wide") }))
    }

    @Test
    fun `the changes of the first step count together`() {
        // The zoom of 6 never draws: the changes of beat 0 do not play one after the other.
        assertEquals(2.0, highestZoom(glass, loupeChange(0) { put("zoom", 6.0) }, loupeChange(0) { put("zoom", 2.0) }))
        assertEquals(2.0, highestZoom(glass.copy(zoom = 6.0), loupeChange(0) { put("zoom", 2.0) }))
        assertEquals(6.0, highestZoom(glass, loupeChange(0) { put("zoom", 6.0) }))
        // On a later beat each change plays.
        assertEquals(6.0, highestZoom(glass, loupeChange(1) { put("zoom", 6.0) }, loupeChange(1) { put("zoom", 2.0) }))
    }
}
