package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import dev.sebastiano.spectre.testing.runSpectreTest
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * Real-window check for #229 and #235: in a Studio window with the Issues dock open and a large deck,
 * edits and selection changes that the Issues list and the Layers tree do not show must not recompose
 * the Issues root, and must not make the Layers tree resolve its nodes again.
 *
 * Each phase drives one change per frame for [FRAMES] frames. It counts the probed scopes
 * ([StudioCompositionProbe]) and the intervals between frames, and writes the intervals to a CSV
 * file in the QA evidence directory, printed as `ISSUES_LAYERS_CSV`.
 */
class IssuesAndLayersRecompositionSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private class Phase(val label: String, val counts: Map<String, Int>, val frameMs: List<Double>) {
        private fun pct(p: Int): Double = frameMs.sorted().let { it[(it.size * p / 100).coerceAtMost(it.lastIndex)] }

        override fun toString(): String =
            "$label: $counts; frames ${frameMs.size} p50 %.1f p95 %.1f max %.1f ms".format(pct(50), pct(95), frameMs.max())
    }

    private fun fixture(): DeckDocument = DeckDocument(
        id = "issues-layers-recomposition",
        title = "Issues and Layers",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = (0 until SLIDES).map { s ->
            SlideSpec(
                id = "s$s",
                title = "Slide $s",
                beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
                nodes = (0 until NODES).map { n ->
                    NodeSpec(
                        id = "s$s-n$n",
                        frame = FrameSpec(x = 120.0, y = 40.0 + n * 80.0, w = 1400.0, h = 70.0),
                        // Every third line is dark on dark, so the Issues list has rows to show.
                        text = TextPayload(RichTextValue.Plain("Slide $s, line $n"), color = if (n % 3 == 0) "#121212" else null),
                        builds = listOf(Build.Enter(beat = 1 + n % 2, effect = "fade", durationMs = 400)),
                    )
                },
            )
        },
    )

    @Test
    fun unrelatedEditsAndSelectionLeaveTheIssuesRootAndLayersNamesAlone(): Unit = runSpectreTest(timeout = 240.seconds) {
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            windowSize = DpSize(1440.dp, 920.dp),
            timelineDocked = true,
            timelineExpanded = true,
            documentFactory = { fixture() to DeckSpecimenRegistry.Empty },
            worker = "issues-layers-recomposition",
        )
        val counts = ConcurrentHashMap<String, AtomicInteger>()
        try {
            with(studio) {
                openTimeline()
                onUi {
                    studioWorkspace.issuesDockOpen = true
                    elementController.selectLocation("s0", 0)
                    elementController.selectNode("s0-n1")
                }
                settle()
                waitForWindowVisualIdle()
                StudioCompositionProbe.listener = { counts.computeIfAbsent(it) { AtomicInteger() }.incrementAndGet() }
                // Proves both probed scopes are on screen before measuring.
                onUi { elementController.selectNode("s0-n2") }
                settle()
                onUi { store.edit("Opacity of s0-n4") { d -> d.withNode("s0-n4", 0.8) } }
                settle()
                waitForWindowVisualIdle()
                assertTrue((counts[StudioCompositionProbe.LayersTreeRoot]?.get() ?: 0) > 0, "the Layers tree is on screen: $counts")
                assertTrue(onUi { lintController.issues.isNotEmpty() }, "the Issues list has rows")

                suspend fun phase(label: String, step: (Int) -> Unit): Phase {
                    settle()
                    val start = counts.mapValues { it.value.get() }
                    val intervals = onUi {
                        val out = ArrayList<Double>(FRAMES)
                        var last = withFrameNanos { it }
                        repeat(FRAMES) { i ->
                            step(i)
                            val now = withFrameNanos { it }
                            out += (now - last) / 1_000_000.0
                            last = now
                        }
                        out
                    }
                    settle()
                    val scopes = listOf(
                        StudioCompositionProbe.IssuesPanelRoot,
                        StudioCompositionProbe.LayersTreeRoot,
                        StudioCompositionProbe.LayersNodeResolved,
                    )
                    return Phase(label, scopes.associateWith { (counts[it]?.get() ?: 0) - (start[it] ?: 0) }, intervals)
                }

                val otherSlide = phase("edit an element on another slide") { i ->
                    store.edit("Opacity of s5-n1") { d -> d.withNode("s5-n1", 1.0 - (i % 10) * 0.05) }
                }
                val sameSlide = phase("edit another element on this slide") { i ->
                    store.edit("Opacity of s0-n1") { d -> d.withNode("s0-n1", 1.0 - (i % 10) * 0.05) }
                }
                val selection = phase("change the selection") { i -> elementController.selectNode("s0-n${i % NODES}") }

                val phases = listOf(otherSlide, sameSlide, selection)
                phases.forEach { println("ISSUES_LAYERS $it") }
                val csv = File(evidenceDir, "issues-layers-frame-intervals.csv")
                csv.parentFile.mkdirs()
                csv.writeText(
                    buildString {
                        appendLine("phase,frame,intervalMs")
                        phases.forEach { p -> p.frameMs.forEachIndexed { i, ms -> appendLine("\"${p.label}\",$i,$ms") } }
                    },
                )
                println("ISSUES_LAYERS_CSV ${csv.absolutePath}")

                val issuesRoot = StudioCompositionProbe.IssuesPanelRoot
                val resolved = StudioCompositionProbe.LayersNodeResolved
                assertTrue((otherSlide.counts[issuesRoot] ?: 0) <= 2, "another slide's edit does not recompose the Issues root: $otherSlide")
                assertTrue((selection.counts[issuesRoot] ?: 0) <= 2, "a selection change does not recompose the Issues root: $selection")
                assertEquals(0, otherSlide.counts[resolved], "another slide's edit resolves no Layers node: $otherSlide")
                assertEquals(0, selection.counts[resolved], "a selection change resolves no Layers node: $selection")
                assertTrue(
                    (sameSlide.counts[resolved] ?: 0) <= FRAMES * NODES,
                    "an edit on this slide resolves each Layers node at most once: $sameSlide",
                )
            }
        } finally {
            StudioCompositionProbe.listener = null
        }
    }

    private fun DeckDocument.withNode(id: String, opacity: Double): DeckDocument = copy(
        slides = slides.map { s -> s.copy(nodes = s.nodes.map { n -> if (n.id == id) n.copy(opacity = opacity) else n }) },
    )

    private companion object {
        const val SLIDES = 24
        const val NODES = 12
        const val FRAMES = 60
    }
}
