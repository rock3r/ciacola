package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.Rectangle
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Real-window check that clicking a transition block, a beat tick or a slide clip in the Timeline's
 * header band keeps the zoom, in both the `Slide` and the `All` scope. Every clicked block is narrower
 * than 96 px, the width under which the old click handler zoomed the Timeline in. The test reads the
 * ruler scale (the pixel distance between two ruler ticks one second apart) before and after each
 * click, and saves a crop of the Timeline before and after each beat and slide click.
 */
class TimelineTransitionClickZoomSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun text(id: String, value: String, y: Double, beat: Int? = null) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 100.0, y = y, w = 1400.0, h = 90.0),
        text = TextPayload(RichTextValue.Plain(value)),
        builds = listOfNotNull(beat?.let { Build.Enter(beat = it, effect = "fade", durationMs = 700) }),
    )

    private val deck = DeckDocument(
        id = "transition-click-zoom-fixture",
        title = "Transition click zoom fixture",
        slides = listOf(
            SlideSpec(
                id = "six",
                title = "Six steps",
                beats = List(6) { BeatSpec() },
                nodes = listOf(text("six:title", "Six build steps", 80.0)) +
                    (1..5).map { text("six:$it", "Step $it", 80.0 + it * 140.0, beat = it) },
                transition = TransitionSpec(type = TransitionType.Dissolve, durationMs = 400),
            ),
            SlideSpec(
                id = "two",
                title = "Two steps",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(text("two:title", "Two build steps", 80.0), text("two:1", "Step 1", 300.0, beat = 1)),
                transition = TransitionSpec(type = TransitionType.Dissolve, durationMs = 400),
            ),
            SlideSpec(
                id = "end",
                title = "End",
                beats = listOf(BeatSpec()),
                nodes = listOf(text("end:title", "The end", 80.0)),
            ),
        ),
    )

    /**
     * A long slide makes the short slide's clip narrow even at the lowest zoom (the whole deck fits),
     * and makes each beat tick of the long slide narrow at the `Slide` scope's Fit zoom.
     */
    private val headerDeck = DeckDocument(
        id = "header-click-zoom-fixture",
        title = "Header click zoom fixture",
        slides = listOf(
            SlideSpec(
                id = "long",
                title = "Long",
                beats = List(16) { BeatSpec() },
                nodes = listOf(text("long:title", "Fifteen build steps", 60.0)) +
                    (1..15).map { text("long:$it", "Step $it", 60.0 + it * 62.0, beat = it) },
                transition = TransitionSpec(type = TransitionType.Dissolve, durationMs = 400),
            ),
            SlideSpec(
                id = "short",
                title = "Short",
                beats = listOf(BeatSpec()),
                nodes = listOf(text("short:title", "No build steps", 80.0)),
                transition = TransitionSpec(type = TransitionType.Dissolve, durationMs = 400),
            ),
            SlideSpec(
                id = "end",
                title = "End",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(text("end:title", "The end", 80.0), text("end:1", "Step 1", 300.0, beat = 1)),
            ),
        ),
    )

    /** Pixels between two ruler ticks one second apart on the docked Timeline. */
    private fun QaStudio.rulerSecondPx(): Float =
        controller.viewport.xForTime(1_000f, TimelineSurface.Docked) - controller.viewport.xForTime(0f, TimelineSurface.Docked)

    private suspend fun QaStudio.fitScope() {
        onUi { controller.fitCurrentScope(TimelineSurface.Docked) }
        settle()
    }

    private suspend fun QaStudio.switchScope(mode: TimelineTrackFilterMode) {
        val tag = if (mode == TimelineTrackFilterMode.CurrentSlide) "ciacola-timeline-filter-current" else "ciacola-timeline-filter-all"
        automator.click(automator.waitForNode(tag = tag, timeout = 5.seconds))
        settle()
        assertEquals(mode, controller.trackFilterMode)
    }

    /** Saves a crop of the docked Timeline into the QA evidence directory. */
    private suspend fun QaStudio.saveTimelineCrop(name: String) {
        val area: Rectangle = checkNotNull(automator.findOneByTestTag("ciacola-timeline-studio")?.boundsOnScreen) { "Timeline bounds" }
        val image = screenshot()
        val origin = window.contentPane.locationOnScreen
        val scale = image.width.toDouble() / window.contentPane.width
        fun px(v: Int) = (v * scale).roundToInt()
        val left = px(area.x - origin.x).coerceIn(0, image.width - 1)
        val top = px(area.y - origin.y).coerceIn(0, image.height - 1)
        val right = px(area.x + area.width - origin.x).coerceIn(left + 1, image.width)
        val bottom = px(area.y + area.height - origin.y).coerceIn(top + 1, image.height)
        val file = File(evidenceDir, "$name.png").also { it.parentFile.mkdirs() }
        ImageIO.write(image.getSubimage(left, top, right - left, bottom - top), "png", file)
        println("HEADER_CLICK_ZOOM_EVIDENCE ${file.absolutePath}")
    }

    /**
     * Clicks a header block with a real pointer at [at] and checks that the ruler scale is the same
     * after the click and that `[startMs, endMs]` is fully on screen.
     */
    private suspend fun QaStudio.clickHeaderBlockKeepingZoom(
        what: String,
        evidenceName: String,
        startMs: Int,
        endMs: Int,
        at: suspend () -> Point,
    ) {
        val surface = TimelineSurface.Docked
        val widthPx = controller.viewport.viewportWidthPx(surface)
        val mode = controller.trackFilterMode
        val blockPx = (endMs - startMs) * controller.viewport.pxPerMs(surface)
        assertTrue(blockPx < 96f, "The fixture needs a narrow $what in $mode, got ${blockPx}px")
        waitForWindowVisualIdle()
        saveTimelineCrop("$evidenceName-before")
        val before = rulerSecondPx()
        // A real pointer click, as a user makes it.
        awtClick(at())
        settle()
        delay(900)
        waitForWindowVisualIdle()
        saveTimelineCrop("$evidenceName-after")
        assertEquals(before, rulerSecondPx(), 0.01f, "Clicking a $what changed the ruler scale in the $mode scope")
        for (ms in listOf(startMs, endMs)) {
            val x = controller.viewport.xForTime(ms.toFloat(), surface)
            assertTrue(x in 0f..widthPx, "$what edge at ${ms}ms off screen in $mode: x=$x of $widthPx")
        }
    }

    private suspend fun QaStudio.clickBeatTick(slideId: String, beatIndex: Int, evidenceName: String) {
        val beat = checkNotNull(controller.snapshot.beatHeader(slideId, beatIndex))
        clickHeaderBlockKeepingZoom("beat tick", evidenceName, beat.startMs, beat.startMs + beat.segmentMs) {
            automator.waitForNode(tag = "ciacola-header-beat-$slideId-$beatIndex", timeout = 5.seconds).centerOnScreen
        }
        assertEquals(DocumentTimelineSelection.BeatHeader(slideId, beatIndex), controller.selection)
    }

    private suspend fun QaStudio.clickSlideClip(slideId: String, evidenceName: String) {
        // The header clip runs from the slide's first beat to the start of its outgoing transition.
        val base = checkNotNull(controller.snapshot.beatHeader(slideId, 0))
        val clipStartMs = base.startMs
        val clipEndMs = controller.snapshot.transitionHeaders.firstOrNull { it.fromSlideId == slideId }?.startMs
            ?: controller.snapshot.snapshot.slides.first { it.sceneIndex == base.sceneIndex }.endMs
        val surface = TimelineSurface.Docked
        // Zoom out until the clip is about 70 px wide, then centre it.
        onUi {
            val pxPerDp = controller.viewport.pxPerMs(surface) / controller.viewport.dpPerMs
            controller.viewport.setZoomDpPerMs(70f / pxPerDp / (clipEndMs - clipStartMs), anchorX = 0f, surface = surface)
            val midX = controller.viewport.xForTime((clipStartMs + clipEndMs) / 2f, surface)
            controller.viewport.scrollHorizontallyBy(midX - controller.viewport.viewportWidthPx(surface) / 2f, surface)
        }
        settle()
        assertTrue(controller.currentPresentedSceneIndex != base.sceneIndex, "Click a slide that is not active yet")
        clickHeaderBlockKeepingZoom("slide clip", evidenceName, clipStartMs, clipEndMs) {
            // The middle of the clip, clear of the beat tick at its start and the transition at its end.
            rulerPoint(automator.waitForNode(tag = "ciacola-timeline-header-segments", timeout = 5.seconds), (clipStartMs + clipEndMs) / 2)
        }
        assertEquals(DocumentTimelineSelection.BeatHeader(slideId, 0), controller.selection)
        assertEquals(clipStartMs, controller.playheadMs)
        assertEquals(base.sceneIndex, controller.currentPresentedSceneIndex)
    }

    @Test
    fun clickingABeatTickOrASlideClipKeepsTheZoomInBothScopes(): Unit = runSpectreTest(timeout = 240.seconds) {
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            timelineDocked = true,
            timelineExpanded = true,
            worker = "header-click-zoom",
            documentFactory = { headerDeck to deckSpecimens {} },
        )
        with(studio) {
            openTimeline()
            switchScope(TimelineTrackFilterMode.CurrentSlide)
            restOnBeat(sceneIndex = 0, frameIndex = 0)

            record(name = "timeline-header-click-zoom", fps = 20) {
                delay(500)
                // Beat ticks, from the Fit zoom of each scope.
                fitScope()
                clickBeatTick("long", beatIndex = 7, evidenceName = "beat-tick-slide-scope")
                switchScope(TimelineTrackFilterMode.AllSlides)
                fitScope()
                clickBeatTick("long", beatIndex = 6, evidenceName = "beat-tick-all-scope")
                // Slide clips, zoomed out so the clip is narrow. The long slide is active before each
                // click, so the active slide's `+` button never covers the short clip.
                clickSlideClip("short", evidenceName = "slide-clip-all-scope")
                switchScope(TimelineTrackFilterMode.CurrentSlide)
                restOnBeat(sceneIndex = 0, frameIndex = 0)
                clickSlideClip("short", evidenceName = "slide-clip-slide-scope")
            }
        }
    }

    @Test
    fun clickingATransitionBlockKeepsTheZoomInBothScopes(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            timelineDocked = true,
            timelineExpanded = true,
            worker = "transition-click-zoom",
            documentFactory = { deck to deckSpecimens {} },
        )
        with(studio) {
            openTimeline()
            automator.click(automator.waitForNode(tag = "ciacola-timeline-filter-current", timeout = 5.seconds))
            settle()
            assertEquals(TimelineTrackFilterMode.CurrentSlide, controller.trackFilterMode)
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            fitScope()
            waitForWindowVisualIdle()

            val pillTag = "ciacola-header-transition-six-two"
            val widthPx = controller.viewport.viewportWidthPx(TimelineSurface.Docked)
            val samples = mutableListOf<Triple<TimelineTrackFilterMode, Float, Float>>()
            suspend fun clickTransition() {
                val before = rulerSecondPx()
                val pill = automator.waitForNode(tag = pillTag, timeout = 5.seconds)
                // A real pointer click, as a user makes it.
                awtClick(pill.centerOnScreen)
                settle()
                delay(900)
                samples.add(Triple(controller.trackFilterMode, before, rulerSecondPx()))
                assertEquals(DocumentTimelineSelection.TransitionHeader("six", "two"), controller.selection)
                val header = controller.snapshot.transitionHeaders.first { it.fromSlideId == "six" }
                for (ms in listOf(header.startMs, header.startMs + header.segmentMs)) {
                    val x = controller.viewport.xForTime(ms.toFloat(), TimelineSurface.Docked)
                    assertTrue(x in 0f..widthPx, "Transition edge at ${ms}ms off screen in ${controller.trackFilterMode}: x=$x of $widthPx")
                }
            }

            record(name = "timeline-transition-click-zoom", fps = 20) {
                delay(500)
                clickTransition()
                automator.click(automator.waitForNode(tag = "ciacola-timeline-filter-all", timeout = 5.seconds))
                settle()
                assertEquals(TimelineTrackFilterMode.AllSlides, controller.trackFilterMode)
                fitScope()
                delay(500)
                clickTransition()
            }

            assertEquals(listOf(TimelineTrackFilterMode.CurrentSlide, TimelineTrackFilterMode.AllSlides), samples.map { it.first })
            for ((mode, before, after) in samples) {
                assertEquals(before, after, 0.01f, "Clicking a transition changed the ruler scale in the $mode scope")
            }
        }
    }
}
