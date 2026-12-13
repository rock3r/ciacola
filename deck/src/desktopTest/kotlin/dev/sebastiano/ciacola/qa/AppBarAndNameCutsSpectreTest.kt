package dev.sebastiano.ciacola.qa

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.inspector.lint.LintAuditScope
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * The App Bar, the slide clips and the Animate tab in a real Studio window, at the default and the
 * minimum window size (#515, #516):
 * - Undo and Redo are on the bar together or in `⋯` together, at 1000dp and 820dp;
 * - every slide clip wide enough for a number shows some text at 640 × 420;
 * - hovering the "add transition" `+` never changes the text of the titles beside it;
 * - a deck with no issues shows no alert colour in the App Bar;
 * - in the Animate tab, a choice parameter, a number parameter and the Start segments share one
 *   left edge and one right edge.
 *
 * Crops go to `CIACOLA_515_516_EVIDENCE_DIR` when set, else to the QA evidence directory; each path
 * is printed as `APP_BAR_NAME_CUTS_EVIDENCE`.
 */
class AppBarAndNameCutsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun bounds(tag: String): Rectangle = checkNotNull(qa.automator.findOneByTestTag(tag)?.boundsOnScreen) { "no $tag" }

    private fun shown(tag: String): Boolean = qa.automator.findOneByTestTag(tag)?.boundsOnScreen?.let { it.width > 0 } == true

    private suspend fun QaStudio.resize(width: Int, height: Int) {
        runOnEdt { window.setSize(width, height) }
        delay(300)
        settle()
        settle()
    }

    /** The window image and the scale from screen points to its pixels. */
    private suspend fun QaStudio.windowImage(): Triple<BufferedImage, java.awt.Point, Double> {
        val image = screenshot(window)
        val (origin, width) = runOnEdt {
            val layer = checkNotNull(findSkiaLayer(window)) { "no Compose surface in the window" }
            layer.locationOnScreen to layer.width
        }
        return Triple(image, origin, image.width.toDouble() / width)
    }

    private fun BufferedImage.cropTo(region: Rectangle, origin: java.awt.Point, scale: Double, margin: Int = 0): BufferedImage {
        val x = ((region.x - margin - origin.x) * scale).toInt().coerceIn(0, width - 1)
        val y = ((region.y - margin - origin.y) * scale).toInt().coerceIn(0, height - 1)
        val w = ((region.width + margin * 2) * scale).toInt().coerceIn(1, width - x)
        val h = ((region.height + margin * 2) * scale).toInt().coerceIn(1, height - y)
        return getSubimage(x, y, w, h)
    }

    private fun save(name: String, image: BufferedImage, fallback: File) {
        val dir = System.getenv("CIACOLA_515_516_EVIDENCE_DIR")?.let(::File) ?: fallback
        dir.mkdirs()
        val file = File(dir, "$name.png")
        ImageIO.write(image, "png", file)
        println("APP_BAR_NAME_CUTS_EVIDENCE ${file.absolutePath}")
    }

    private suspend fun QaStudio.crop(name: String, region: Rectangle?, margin: Int = 8) {
        val (image, origin, scale) = windowImage()
        save(name, if (region == null) image else image.cropTo(region, origin, scale, margin), evidenceDir)
    }

    @Test
    fun undoAndRedoLeaveTheAppBarTogether(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(worker = "app-bar-name-cuts-bar", deckId = "foundation")
        with(studio) {
            for (width in listOf(1360, 1000, 820)) {
                resize(width, 900)
                crop("app-bar-${width}dp", bounds("ciacola-studio-app-bar"), margin = 2)
                val undo = shown("ciacola-app-bar-undo")
                val redo = shown("ciacola-app-bar-redo")
                println("APP_BAR_NAME_CUTS width=$width undo=$undo redo=$redo")
                assertEquals(undo, redo, "at $width dp Undo and Redo must be on the bar together or in ⋯ together")
            }
        }
    }

    @Test
    fun slideClipsKeepAReadableLabelAtTheMinimumWindowSize(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(worker = "app-bar-name-cuts-chips", deckId = "foundation")
        with(studio) {
            crop("slide-clips-default-collapsed", automator.findOneByTestTag("ciacola-timeline-header-band")?.boundsOnScreen)
            resize(640, 420)
            crop("min-size-window-collapsed", null)
            crop("slide-clips-min-collapsed", automator.findOneByTestTag("ciacola-timeline-header-band")?.boundsOnScreen)
            openTimeline()
            onUi { controller.viewport.zoomToFit() }
            settle()
            val band = bounds("ciacola-timeline-header-band")
            crop("slide-clips-min-timeline", band)

            // Each clip wide enough for a number must draw text: strong ink in its middle rows.
            val (image, origin, scale) = windowImage()
            val beatXs = controller.snapshot.beatHeaders.mapNotNull { info ->
                automator.findOneByTestTag("ciacola-header-beat-${info.slideId}-${info.beatIndex}")?.boundsOnScreen
                    ?.let { info.beatIndex to it.x + it.width / 2 }
            }
            val starts = beatXs.filter { it.first == 0 }.map { it.second }.filter { it in band.x..(band.x + band.width) }.sorted()
            // The transition buttons between clips are coloured, so a clip's region stops at the next one.
            val seamLefts = controller.snapshot.transitionHeaders.mapNotNull { info ->
                automator.findOneByTestTag("ciacola-header-transition-${info.fromSlideId}-${info.toSlideId}")?.boundsOnScreen?.x
            }
            var checked = 0
            for ((index, start) in starts.withIndex()) {
                val nextStart = starts.getOrNull(index + 1) ?: (band.x + band.width)
                val end = seamLefts.filter { it in (start + 1)..nextStart }.minOrNull() ?: nextStart
                if (end - start < 16) continue
                // Only the label rows: the beat ticks sit in the lower part of the band, below the text.
                val region = Rectangle(start + 4, band.y + 4, end - start - 8, (band.height * 55 / 100 - 4).coerceAtLeast(4))
                val chip = image.cropTo(region, origin, scale)
                assertTrue(hasInk(chip), "slide clip ${index + 1} at x=$start..$end shows no label at 640 × 420")
                checked++
            }
            println("APP_BAR_NAME_CUTS checked $checked slide clips at 640x420")
        }
    }

    @Test
    fun hoveringAddTransitionKeepsTheNeighbourTitles(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(worker = "app-bar-name-cuts-hover", documentFactory = { titlesFixture() to deckSpecimens { } })
        with(studio) {
            openTimeline()
            onUi { controller.viewport.zoomToFit() }
            settle()
            val band = bounds("ciacola-timeline-header-band")
            val seam = controller.snapshot.transitionHeaders.firstNotNullOfOrNull { info ->
                if (info.transitionSpec.type != TransitionType.None && info.segmentMs > 0) return@firstNotNullOfOrNull null
                // Away from the active slide, whose Add Beat button sits at its right end.
                if (controller.currentPresentedSceneIndex in listOf(info.fromSceneIndex, info.toSceneIndex)) return@firstNotNullOfOrNull null
                automator.findOneByTestTag("ciacola-header-transition-${info.fromSlideId}-${info.toSlideId}")?.boundsOnScreen
                    ?.takeIf { it.x - band.x > 90 && band.x + band.width - it.x > 90 }
            } ?: error("no empty transition seam with room for titles on both sides: ${controller.snapshot.transitionHeaders}")
            val seamX = seam.x + seam.width / 2
            val left = Rectangle(seamX - 90, band.y + 2, 74, band.height - 4)
            val right = Rectangle(seamX + 14, band.y + 2, 76, band.height - 4)

            automator.moveTo(automator.findOneByTestTag("ciacola-doc-timeline-ruler")!!)
            delay(600)
            settle()
            val (restImage, origin, scale) = windowImage()
            save("hover-before", restImage.cropTo(Rectangle(seamX - 100, band.y, 200, band.height), origin, scale, 4), evidenceDir)
            val leftRest = restImage.cropTo(left, origin, scale)
            val rightRest = restImage.cropTo(right, origin, scale)

            val keys = inputFor(window)
            keys.mouseMove(seamX, seam.y + seam.height / 2)
            delay(900)
            automator.waitForIdle()
            val (hoverImage, _, _) = windowImage()
            save("hover-during", hoverImage.cropTo(Rectangle(seamX - 100, band.y, 200, band.height), origin, scale, 4), evidenceDir)
            val leftHover = hoverImage.cropTo(left, origin, scale)
            // The title on the right moves with its clip's left edge (up to 10dp), but keeps its text.
            val rightHover = hoverImage.cropTo(Rectangle(right.x, right.y, right.width + 12, right.height), origin, scale)

            val leftDiff = bestShiftDiff(leftRest, leftHover, maxShift = 0)
            val rightDiff = bestShiftDiff(rightRest, rightHover, maxShift = (12 * scale).toInt())
            println("APP_BAR_NAME_CUTS hover diff left=$leftDiff right=$rightDiff")
            assertTrue(leftDiff < 6.0, "the title left of the + changes while it pops open (mean diff $leftDiff)")
            assertTrue(rightDiff < 6.0, "the title right of the + changes while it pops open (mean diff $rightDiff)")
        }
    }

    /** Four slides with long titles and no transitions: every seam has an "add transition" `+`. */
    private fun titlesFixture(): DeckDocument = DeckDocument(
        id = "app-bar-name-cuts-titles",
        title = "Titles Fixture",
        slides = listOf("Opening the long story", "Second card with a long name", "Ambient particles drifting slowly", "Closing remarks for everyone")
            .mapIndexed { index, title ->
                SlideSpec(
                    id = "t$index",
                    title = title,
                    transition = TransitionSpec(type = TransitionType.None),
                    background = Fill.Solid("#111827"),
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "t$index-text",
                            frame = FrameSpec(x = 160.0, y = 300.0, w = 900.0, h = 140.0),
                            text = TextPayload(value = RichTextValue.Plain(title), size = 64.0, color = "foreground"),
                            builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 2_000)),
                        ),
                    ),
                )
            },
    )

    private fun zoomFixture(): DeckDocument = DeckDocument(
        id = "app-bar-name-cuts-fixture",
        title = "Name Cuts Fixture",
        slides = listOf(
            SlideSpec(
                id = "s",
                title = "Zoom",
                background = Fill.Solid("#111827"),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "zoomed",
                        frame = FrameSpec(x = 160.0, y = 300.0, w = 900.0, h = 140.0),
                        text = TextPayload(value = RichTextValue.Plain("Zoom in"), size = 72.0, color = "foreground"),
                        builds = listOf(Build.Enter(beat = 1, effect = "zoom", durationMs = 500)),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun aCleanDeckShowsNeutralIssueIcons(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(worker = "app-bar-name-cuts-issues", documentFactory = { zoomFixture() to deckSpecimens { } })
        with(studio) {
            val lint = studioWorkspace.lintController
            onUi { lint.startFullDeckAudit(CoroutineScope(Dispatchers.Main), listOf("dark")) }
            automator.waitUntil(description = "the deck audit finishes", timeout = 20.seconds) {
                !lint.isAuditing && lint.auditScope == LintAuditScope.Deck
            }
            settle()
            val badge = bounds("ciacola-app-bar-issues")
            crop("issues-badge", badge, margin = 4)
            println("APP_BAR_NAME_CUTS issues errors=${lint.errorCount} warnings=${lint.warningCount} insights=${lint.insightCount}")
            assertEquals(0, lint.errorCount + lint.warningCount + lint.insightCount, "the fixture deck has no issues")
            val (image, origin, scale) = windowImage()
            assertTrue(!hasColour(image.cropTo(badge, origin, scale)), "a deck with no issues shows an alert colour in the App Bar")
        }
    }

    @Test
    fun animateRowsShareOneColumn(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(worker = "app-bar-name-cuts-animate", documentFactory = { zoomFixture() to deckSpecimens { } })
        with(studio) {
            onUi {
                studioWorkspace.inspectorWidthDp = 388f
                val track = controller.snapshot.trackRefsByTrackId.values
                    .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                    .single { it.nodeId == "zoomed" }
                controller.selectTrack(track.trackId)
                studioWorkspace.activeTab = StudioInspectorTab.Animate
            }
            settle()
            automator.waitForNode(tag = "ciacola-track-effect-args", timeout = 5.seconds)
            settle()
            val start = automator.findOneByTestTag("ciacola-track-start-segments")?.boundsOnScreen ?: bounds("ciacola-track-start-menu")
            val axis = bounds("ciacola-effect-arg-axis")
            val fade = bounds("ciacola-scrub-box-effect-arg-fadeWindow")
            val fadeLabel = bounds("ciacola-scrub-label-effect-arg-fadeWindow")
            val axisLabel = checkNotNull(
                automator.findByText("Axis", true).mapNotNull { it.boundsOnScreen }.firstOrNull { abs(it.y + it.height / 2 - (axis.y + axis.height / 2)) <= 6 },
            ) { "no Axis label beside its control" }
            println("APP_BAR_NAME_CUTS animate start=$start axis=$axis axisLabel=$axisLabel fade=$fade fadeLabel=$fadeLabel")
            crop("animate-tab", Rectangle(start.x - 120, start.y - 40, start.width + 140, (fade.y + fade.height) - start.y + 80))
            assertTrue(abs(axisLabel.x - fadeLabel.x) <= 1, "the Axis label (${axisLabel.x}) starts where Fade window's does (${fadeLabel.x})")
            assertTrue(abs(axis.x - fade.x) <= 1, "the Axis control (${axis.x}) starts where the number field does (${fade.x})")
            assertTrue(abs((axis.x + axis.width) - (fade.x + fade.width)) <= 1, "the Axis control ends where the number field ends")
            assertTrue(abs((start.x + start.width) - (fade.x + fade.width)) <= 1, "the Start segments (${start.x + start.width}) end where the other fields end (${fade.x + fade.width})")
        }
    }

    @Test
    fun presenterAtItsMinimumSize(): Unit = runSpectreTest(timeout = 180.seconds) {
        // Evidence only, for the unverified Presenter finding of #516.
        val studio = qa.launchStudio(worker = "app-bar-name-cuts-presenter", deckId = "foundation", presenterWindowSize = DpSize(760.dp, 500.dp))
        with(studio) {
            val presenter = openPresenterWindow()
            delay(800)
            settle()
            val image = screenshot(presenter)
            save("presenter-min-size", image, evidenceDir)
            closePresenterWindow()
        }
    }

    companion object {
        /** Whether [image] has pixels much brighter or darker than its typical colour. */
        fun hasInk(image: BufferedImage): Boolean {
            val lum = IntArray(image.width * image.height)
            for (y in 0 until image.height) for (x in 0 until image.width) {
                val rgb = image.getRGB(x, y)
                lum[y * image.width + x] = ((rgb shr 16 and 0xFF) * 299 + (rgb shr 8 and 0xFF) * 587 + (rgb and 0xFF) * 114) / 1000
            }
            val median = lum.sorted()[lum.size / 2]
            var ink = 0
            for (y in 0 until image.height) for (x in 0 until image.width) {
                if (abs(lum[y * image.width + x] - median) > 70) ink++
            }
            return ink >= 6
        }

        /** Whether [image] has strongly coloured pixels (a red or yellow icon). */
        fun hasColour(image: BufferedImage): Boolean {
            var coloured = 0
            for (y in 0 until image.height) for (x in 0 until image.width) {
                val rgb = image.getRGB(x, y)
                val r = rgb shr 16 and 0xFF
                val g = rgb shr 8 and 0xFF
                val b = rgb and 0xFF
                if (maxOf(r, g, b) - minOf(r, g, b) > 90) coloured++
            }
            return coloured > 4
        }

        /** The smallest mean per-channel difference between [a] and [b] moved right by 0..[maxShift] pixels. */
        fun bestShiftDiff(a: BufferedImage, b: BufferedImage, maxShift: Int): Double {
            var best = Double.MAX_VALUE
            for (shift in 0..maxShift) {
                val w = minOf(a.width, b.width - shift)
                val h = minOf(a.height, b.height)
                if (w <= 0) continue
                var sum = 0L
                for (y in 0 until h) for (x in 0 until w) {
                    val p = a.getRGB(x, y)
                    val q = b.getRGB(x + shift, y)
                    sum += abs((p shr 16 and 0xFF) - (q shr 16 and 0xFF)) + abs((p shr 8 and 0xFF) - (q shr 8 and 0xFF)) + abs((p and 0xFF) - (q and 0xFF))
                }
                best = minOf(best, sum.toDouble() / (w * h * 3))
            }
            return best
        }
    }
}
