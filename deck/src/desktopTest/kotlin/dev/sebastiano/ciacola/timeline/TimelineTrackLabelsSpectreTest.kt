package dev.sebastiano.ciacola.timeline

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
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
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.testing.runSpectreTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Rule

/**
 * Real-window check of the track labels at the default timeline width: each row shows the element
 * and then the build type, without the slide title, and neither part is cut off. Only an element
 * name too long for the column is shortened; its type still shows in full.
 */
class TimelineTrackLabelsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private val slideTitle = "SpanStyle(alpha) at 400 words"
    private val longName = "A sentence far too long to fit in the track column"

    private fun text(id: String, value: String, y: Double, builds: List<Build> = emptyList()) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 100.0, y = y, w = 1400.0, h = 100.0),
        text = TextPayload(RichTextValue.Plain(value)),
        builds = builds,
    )

    private val deck = DeckDocument(
        id = "track-labels-fixture",
        title = "Track labels fixture",
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = slideTitle,
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    text(
                        "title",
                        "SpanStyle(alpha)",
                        100.0,
                        listOf(
                            Build.Change(
                                beat = 1,
                                set = buildJsonObject { put("text", buildJsonObject { put("value", "SpanStyle(beta)") }) },
                            ),
                        ),
                    ),
                    text("count", "400 words", 300.0, listOf(Build.Enter(beat = 1, effect = "fade"))),
                    text("long", longName, 500.0, listOf(Build.Exit(beat = 1, effect = "fade"))),
                ),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 500),
            ),
            SlideSpec(
                id = "s2",
                title = slideTitle,
                nodes = listOf(text("title", "SpanStyle(gamma)", 100.0), text("count", "400 words", 300.0)),
            ),
        ),
    )

    // The clickable row merges its texts in the merged tree, so the checks read the row's own
    // (unmerged) children: the label and the type, each with its text layout.
    private fun AutomatorNode.semantics(): SemanticsNode =
        javaClass.getMethod("getSemanticsNode\$dev_sebastiano_spectre_core").invoke(this) as SemanticsNode

    private fun SemanticsNode.ownConfig(): SemanticsConfiguration =
        javaClass.getMethod("getUnmergedConfig\$org_jetbrains_compose_ui_ui").invoke(this) as SemanticsConfiguration

    @Suppress("UNCHECKED_CAST")
    private fun SemanticsNode.ownChildren(): List<SemanticsNode> = javaClass
        .getMethod(
            "unmergedChildren\$org_jetbrains_compose_ui_ui",
            List::class.java,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
        )
        .invoke(this, ArrayList<SemanticsNode>(), false, false) as List<SemanticsNode>

    private fun SemanticsNode.find(tag: String): SemanticsNode? =
        if (ownConfig().getOrNull(SemanticsProperties.TestTag) == tag) this else ownChildren().firstNotNullOfOrNull { it.find(tag) }

    private data class ShownText(val text: String, val overflows: Boolean)

    private fun SemanticsNode.shownText(): ShownText {
        val layouts = mutableListOf<TextLayoutResult>()
        ownConfig()[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        val layout = layouts.single()
        return ShownText(layout.layoutInput.text.text, layout.hasVisualOverflow)
    }

    @Test
    fun trackLabelsShowTheElementAndTheTypeInFullAtTheDefaultWidth(): Unit = runSpectreTest(timeout = 120.seconds) {
        val studio = qa.launchStudio(
            timelineDocked = true,
            timelineExpanded = true,
            worker = "track-labels",
            documentFactory = { deck to deckSpecimens {} },
        )
        with(studio) {
            openTimeline()
            onUi { controller.setTrackFilter(TimelineTrackFilterMode.AllSlides) }
            settle()
            capture("track-labels-01.png")

            val rows = controller.snapshot.snapshot.tracks
            assertTrue(rows.size >= 5, "Change, Enter, Exit and the Magic Move tracks: ${rows.map { it.trackId }}")
            val shown = onUi {
                rows.associate { row ->
                    val rowNode = checkNotNull(automator.findOneByTestTag("ciacola-doc-track-row-${row.trackId}")) {
                        "No row for ${row.trackId}"
                    }.semantics()
                    val name = checkNotNull(rowNode.find("ciacola-doc-track-label-${row.trackId}")).shownText()
                    val kind = checkNotNull(rowNode.find("ciacola-doc-track-kind-${row.trackId}")).shownText()
                    row.trackId to (name to kind)
                }
            }
            for (row in rows) {
                val (name, kind) = shown.getValue(row.trackId)
                assertEquals(row.kind, kind.text)
                assertFalse(kind.overflows, "The type of ${row.label} shows in full")
                assertFalse(slideTitle in name.text, "No slide title in ${name.text}")
                assertFalse(name.text.startsWith("→"), "No arrow in ${name.text}")
                // A name too long for the column may be shortened; every other name shows in full.
                if (!longName.startsWith(row.name.removeSuffix("…"))) {
                    assertFalse(name.overflows, "${name.text} shows in full")
                }
            }
            val kinds = rows.mapNotNull { it.kind }.toSet()
            assertTrue(setOf("Change", "Enter", "Exit", "Magic Move").all { it in kinds }, "Types: $kinds")
        }
    }
}
