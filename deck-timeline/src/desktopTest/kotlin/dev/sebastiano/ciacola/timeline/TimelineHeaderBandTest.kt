package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.ui.LocalStudioMotion
import dev.sebastiano.ciacola.ui.StudioMotion
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class TimelineHeaderBandTest {

    private fun twoSlideDeck(transition: TransitionSpec): DeckDocument = DeckDocument(
        id = "header-band-test",
        title = "Header Band Test",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(
                id = "s001",
                title = "Outgoing Slide",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "s1:title",
                        frame = FrameSpec(100.0, 100.0, 600.0, 80.0),
                        text = TextPayload(RichTextValue.Plain("Outgoing"), style = "title"),
                        builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 250)),
                    ),
                ),
                transition = transition,
            ),
            SlideSpec(
                id = "s002",
                title = "Compose: BasicText with a long title",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "s2:title",
                        frame = FrameSpec(100.0, 100.0, 600.0, 80.0),
                        text = TextPayload(RichTextValue.Plain("Incoming"), style = "title"),
                    ),
                ),
            ),
        ),
    )

    // The 1.5dp playhead lands on fractional x positions, so at 1x density no pixel may be fully
    // covered (a stroke centred on an integer x covers each neighbouring pixel by 75%). Match coral
    // ink blended with the band background rather than only the pure 0xFFFF6B57 stroke colour.
    private fun isPlayheadCoralRed(c: Color): Boolean =
        c.alpha > 0.8f && c.red > 0.70f && (c.red - c.green) > 0.30f && (c.red - c.blue) > 0.30f

    private fun colorsClose(a: Color, b: Color, tolerance: Float = 0.04f): Boolean =
        abs(a.red - b.red) <= tolerance &&
            abs(a.green - b.green) <= tolerance &&
            abs(a.blue - b.blue) <= tolerance

    @Test
    fun activeTransitionPillDoesNotOverlapAddBeatButtonOrIncomingSlideTitle() = runDesktopComposeUiTest(width = 1_000, height = 120) {
        for (isDark in listOf(true, false)) {
            val controller = DocumentTimelineController(
                store = DeckDocumentStore(
                    twoSlideDeck(TransitionSpec(type = TransitionType.MagicMove, durationMs = 600)),
                    initialLoad = DeckLoadState.Loaded,
                ),
                specimens = TimelineFixtures.specimens(),
            )
            controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 0)
            controller.viewport.updateSurfaceMetrics(TimelineSurface.Docked, 1_000f, 1f)
            controller.viewport.setZoomDpPerMs(0.20f, anchorX = 0f, surface = TimelineSurface.Docked)

            setContent {
                CompositionLocalProvider(LocalStudioMotion provides StudioMotion.Reduced) {
                    CiacolaJewelTheme(isDark = isDark) {
                        Box(Modifier.size(1_000.dp, 64.dp)) {
                            TimelineHeaderBand(
                                controller = controller,
                                surface = TimelineSurface.Docked,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
            waitForIdle()

            val transitionBounds = onNodeWithTag("ciacola-header-transition-s001-s002", useUnmergedTree = true)
                .fetchSemanticsNode().boundsInRoot
            val addBeatBounds = onNodeWithTag("ciacola-doc-timeline-insert-beat", useUnmergedTree = true)
                .fetchSemanticsNode().boundsInRoot
            assertTrue(
                addBeatBounds.right <= transitionBounds.left - 1f,
                "isDark=$isDark: '+' add-beat button ($addBeatBounds) must sit strictly left of active transition pill ($transitionBounds)",
            )

            // Verify pixels inside the right interior of the transition pill carry no incoming slide title ink,
            // and the incoming slide title starts strictly to the right of the transition pill.
            val pixels: PixelMap = onNodeWithTag("ciacola-timeline-header-band", useUnmergedTree = true)
                .captureToImage().toPixelMap()
            val bandBounds = onNodeWithTag("ciacola-timeline-header-band", useUnmergedTree = true)
                .fetchSemanticsNode().boundsInRoot
            val pillInnerRightX = (transitionBounds.right - bandBounds.left - 4f).roundToInt()
                .coerceIn(0, pixels.width - 1)
            // Sample rows inside the slide/transition row only: when the deck is wider than the viewport,
            // the viewport scrubber takes the bottom of the band and the pills shrink to the remaining height.
            val segmentsHeight = transitionBounds.height.roundToInt().coerceAtMost(pixels.height)
            val pillSampleFill = pixels[(transitionBounds.center.x - bandBounds.left).roundToInt(), 3]
            val bandBg = pixels[2, segmentsHeight - 1]
            // Row 0 above the pill (which starts 1.5dp down) shows the bare band background.
            val panelBg = pixels[(transitionBounds.center.x - bandBounds.left).roundToInt(), 0]
            // Right edge interior inside the pill (away from centered "Magic Move" text) should match pill fill,
            // never incoming title ink.
            for (y in 5..(segmentsHeight - 6)) {
                val c = pixels[pillInnerRightX, y]
                assertTrue(
                    colorsClose(c, pillSampleFill, tolerance = 0.14f),
                    "isDark=$isDark: unexpected pixel $c at right interior x=$pillInnerRightX, y=$y (expected near pill fill $pillSampleFill, bandBg=$bandBg)",
                )
            }
            // Confirm incoming slide title renders cleanly to the right of the pill (x >= transitionBounds.right + 8).
            val titleStartX = (transitionBounds.right - bandBounds.left + 8f).roundToInt().coerceAtLeast(0)
            val titleEndX = (titleStartX + 40).coerceAtMost(pixels.width - 1)
            var foundTitleInkAfterPill = false
            val incomingClipFill = pixels[(transitionBounds.right - bandBounds.left + 4f).roundToInt(), 3]
            for (x in titleStartX..titleEndX) {
                for (y in 4..(segmentsHeight - 5)) {
                    if (!colorsClose(pixels[x, y], incomingClipFill, tolerance = 0.10f)) {
                        foundTitleInkAfterPill = true
                        break
                    }
                }
                if (foundTitleInkAfterPill) break
            }
            assertTrue(foundTitleInkAfterPill, "isDark=$isDark: expected incoming slide title ink strictly right of transition pill")

            // Also select s002 beat 0 at wide zoom: its 3dp x 10dp accent tick sits at transitionBounds.right
            // and must NOT paint over the pill's right border or into the 2dp gap.
            controller.selectBeatHeader("s002", 0)
            waitForIdle()
            val selectedBeatPixels = onNodeWithTag("ciacola-timeline-header-band", useUnmergedTree = true)
                .captureToImage().toPixelMap()
            val pillBorderRightX = (transitionBounds.right - bandBounds.left).roundToInt()
                .coerceIn(0, selectedBeatPixels.width - 1)
            val expectedAccent = if (isDark) Color(0xFFA77BFF) else Color(0xFF7A4CE0)
            val rightBorderPx = selectedBeatPixels[pillBorderRightX, segmentsHeight - 4]
            assertTrue(
                colorsClose(rightBorderPx, expectedAccent, tolerance = 0.25f) ||
                    colorsClose(rightBorderPx, pillSampleFill, tolerance = 0.14f) ||
                    colorsClose(rightBorderPx, panelBg, tolerance = 0.08f),
                "isDark=$isDark wide: beat-0 accent tick painted over pill right border at x=$pillBorderRightX " +
                    "($rightBorderPx; pill fill $pillSampleFill, panel $panelBg)",
            )

            // True minHitWidth-clamped narrow zoom on a multi-slide deck (200ms * ~0.02 dp/ms < 12dp,
            // clamped to 12dp): `+` must not overlap, and beat-0 tick must not paint inside the 12dp pill interior.
            val manySlides = List(30) { idx ->
                SlideSpec(
                    id = "n$idx",
                    title = "Slide $idx",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "n$idx:title",
                            frame = FrameSpec(100.0, 100.0, 600.0, 80.0),
                            text = TextPayload(RichTextValue.Plain("Slide $idx"), style = "title"),
                            builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 250)),
                        ),
                    ),
                    transition = if (idx < 29) {
                        TransitionSpec(type = TransitionType.MagicMove, durationMs = 200)
                    } else {
                        TransitionSpec(type = TransitionType.None)
                    },
                )
            }
            val narrowController = DocumentTimelineController(
                store = DeckDocumentStore(
                    DeckDocument(
                        id = "header-band-narrow-test",
                        title = "Narrow Zoom Test",
                        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
                        defaultTheme = "dark",
                        slides = manySlides,
                    ),
                    initialLoad = DeckLoadState.Loaded,
                ),
                specimens = TimelineFixtures.specimens(),
            )
            narrowController.updatePresentedLocation("n0", sceneIndex = 0, beatIndex = 0)
            narrowController.viewport.updateSurfaceMetrics(TimelineSurface.Docked, 1_000f, 1f)
            narrowController.viewport.zoomToFit(TimelineSurface.Docked)
            setContent {
                CompositionLocalProvider(LocalStudioMotion provides StudioMotion.Reduced) {
                    CiacolaJewelTheme(isDark = isDark) {
                        Box(Modifier.size(1_000.dp, 64.dp)) {
                            TimelineHeaderBand(
                                controller = narrowController,
                                surface = TimelineSurface.Docked,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
            waitForIdle()
            val narrowBandBounds = onNodeWithTag("ciacola-timeline-header-band", useUnmergedTree = true)
                .fetchSemanticsNode().boundsInRoot
            val narrowTr = onNodeWithTag("ciacola-header-transition-n0-n1", useUnmergedTree = true)
                .fetchSemanticsNode().boundsInRoot
            assertTrue(
                narrowTr.width in 11.5f..12.5f,
                "isDark=$isDark narrow zoom: expected 12dp clamped pill width, got ${narrowTr.width}",
            )
            val narrowAddNodes = onAllNodesWithTagCompat("ciacola-doc-timeline-insert-beat")
            if (narrowAddNodes.isNotEmpty()) {
                val narrowAdd = narrowAddNodes.single().boundsInRoot
                assertTrue(
                    narrowAdd.right <= narrowTr.left - 1f,
                    "isDark=$isDark narrow zoom: '+' button ($narrowAdd) overlapped pill ($narrowTr)",
                )
            }
            val narrowPixels = onNodeWithTag("ciacola-timeline-header-band", useUnmergedTree = true)
                .captureToImage().toPixelMap()
            val narrowPillLeft = (narrowTr.left - narrowBandBounds.left + 2f).roundToInt().coerceAtLeast(0)
            val narrowPillRight = (narrowTr.right - narrowBandBounds.left - 2f).roundToInt().coerceAtMost(narrowPixels.width - 1)
            for (x in narrowPillLeft..narrowPillRight) {
                val px = narrowPixels[x, narrowTr.height.roundToInt().coerceAtMost(narrowPixels.height) - 4]
                // Interior of the 12dp pill may only contain purple pill fill/hatch or dark/light bowtie ink,
                // never blue beat-tick ink (blue channel >> red channel).
                assertFalse(
                    px.blue - px.red > 0.20f && px.green > 0.35f,
                    "isDark=$isDark narrow zoom: beat-tick blue pixel $px bled into 12dp pill at x=$x",
                )
            }
        }
    }

    @Test
    fun poppedAddTransitionSquircleRendersAbovePlayheadAndBeatTickAtSeam() = runDesktopComposeUiTest(width = 800, height = 120) {
        for (isDark in listOf(true, false)) {
            val controller = DocumentTimelineController(
                store = DeckDocumentStore(
                    twoSlideDeck(TransitionSpec(type = TransitionType.None)),
                    initialLoad = DeckLoadState.Loaded,
                ),
                specimens = TimelineFixtures.specimens(),
            )
            val seamMs = controller.snapshot.transitionHeaders.single().startMs
            // Place the playhead directly on the 0ms seam (shared with s002 beat 0).
            controller.seekToMs(seamMs, allowCrossSlide = true)
            controller.viewport.updateSurfaceMetrics(TimelineSurface.Docked, 800f, 1f)
            controller.viewport.setZoomDpPerMs(0.20f, anchorX = 0f, surface = TimelineSurface.Docked)

            setContent {
                CompositionLocalProvider(LocalStudioMotion provides StudioMotion.Reduced) {
                    CiacolaJewelTheme(isDark = isDark) {
                        Box(Modifier.size(800.dp, 64.dp)) {
                            TimelineHeaderBand(
                                controller = controller,
                                surface = TimelineSurface.Docked,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
            waitForIdle()

            val bandNode = onNodeWithTag("ciacola-timeline-header-band", useUnmergedTree = true)
            val bandBounds = bandNode.fetchSemanticsNode().boundsInRoot
            val trNode = onNodeWithTag("ciacola-header-transition-s001-s002", useUnmergedTree = true)
            val trBounds = trNode.fetchSemanticsNode().boundsInRoot
            val seamX = (trBounds.center.x - bandBounds.left).roundToInt()
            // Rows below the slide/transition row belong to the viewport scrubber when the deck overflows.
            val segmentsHeight = trBounds.height.roundToInt()

            // At rest, the coral-red playhead is visible at the seam (within the 1.5dp stroke's antialiased span).
            val restPixels = bandNode.captureToImage().toPixelMap()
            val restCandidates = (seamX - 1..seamX + 1).map { restPixels[it, 4] }
            assertTrue(
                restCandidates.any(::isPlayheadCoralRed),
                "isDark=$isDark: expected coral-red playhead at rest around seamX=$seamX, got $restCandidates",
            )

            // Hover the empty seam so the translucent `+` squircle pops open over the playhead and beat-0 tick.
            trNode.performMouseInput {
                moveTo(center)
            }
            waitForIdle()

            val hoveredPixels = bandNode.captureToImage().toPixelMap()
            val expectedAccent = if (isDark) Color(0xFFA77BFF) else Color(0xFF7A4CE0)
            // Inside the squircle body (around seamX, away from top/bottom 2px margin), neither coral-red
            // playhead nor beat-0 tick color may bleed through.
            for (y in 4..(segmentsHeight - 4)) {
                for (dx in -4..4) {
                    val px = hoveredPixels[seamX + dx, y]
                    assertFalse(
                        isPlayheadCoralRed(px),
                        "isDark=$isDark hovered: coral-red playhead pixel $px bled into '+' squircle at x=${seamX + dx}, y=$y",
                    )
                }
            }
            // The center of the hovered squircle displays the purple '+' cross.
            // The 12 dp stock Add icon draws 0.75 dp bars, snapped to whole pixels: its cross covers
            // one of the pixels around the seam's centre (#201).
            val centerPx = crossNear(hoveredPixels, seamX, segmentsHeight / 2) { colorsClose(it, expectedAccent, tolerance = 0.2f) }
            assertTrue(
                colorsClose(centerPx, expectedAccent, tolerance = 0.2f),
                "isDark=$isDark hovered: expected '+' glyph accent $expectedAccent at center ($seamX, ${segmentsHeight / 2}), got $centerPx",
            )

            // Also verify selected state (solid purple squircle with white '+' cross) renders above playhead & beat tick.
            controller.selectTransitionHeader("s001", "s002")
            controller.seekToMs(seamMs, allowCrossSlide = true)
            waitForIdle()
            val selectedPixels = bandNode.captureToImage().toPixelMap()
            for (y in 4..(segmentsHeight - 4)) {
                for (dx in -4..4) {
                    val px = selectedPixels[seamX + dx, y]
                    assertFalse(
                        isPlayheadCoralRed(px),
                        "isDark=$isDark selected: coral-red playhead pixel $px bled into '+' squircle at x=${seamX + dx}, y=$y",
                    )
                }
            }
            val selectedCenter = crossNear(selectedPixels, seamX, segmentsHeight / 2) { colorsClose(it, Color.White, tolerance = 0.2f) }
            assertTrue(
                colorsClose(selectedCenter, Color.White, tolerance = 0.2f),
                "isDark=$isDark selected: expected white '+' glyph at center, got $selectedCenter",
            )
            // Beat-0 tick box at bottom must also not draw over the bottom of the squircle.
            val bottomInteriorPx = selectedPixels[seamX, segmentsHeight - 3]
            assertTrue(
                colorsClose(bottomInteriorPx, expectedAccent, tolerance = 0.16f),
                "isDark=$isDark selected: expected squircle fill/border at bottom interior y=${segmentsHeight - 3}, got $bottomInteriorPx",
            )
        }
    }

    /** The pixel within 1 px of ([x], [y]) that [matches], else the pixel at ([x], [y]). */
    private fun crossNear(pixels: androidx.compose.ui.graphics.PixelMap, x: Int, y: Int, matches: (Color) -> Boolean): Color =
        (-1..1).flatMap { dy -> (-1..1).map { dx -> pixels[x + dx, y + dy] } }.firstOrNull(matches) ?: pixels[x, y]

    private fun androidx.compose.ui.test.ComposeUiTest.onAllNodesWithTagCompat(tag: String) =
        onAllNodes(androidx.compose.ui.test.hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes()
}
