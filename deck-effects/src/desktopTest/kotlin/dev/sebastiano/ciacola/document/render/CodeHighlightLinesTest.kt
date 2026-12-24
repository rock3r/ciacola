package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** `highlightLines` that name no line of the code. Each frame is compared with one of a deck that needs no rule. */
class CodeHighlightLinesTest {

    private val fiveLines = "val a = 1\nval b = 2\nval c = 3\nval d = 4\nval e = 5"

    /** One code block. [next] is its code and highlighted lines in the second step; null keeps what the first has. */
    private fun deck(lines: List<Int>, next: Pair<String?, List<Int>?>? = null, code: String = fiveLines) = DeckDocument(
        id = "highlight",
        stage = compactStage(400, 240),
        slides = listOf(
            SlideSpec(
                id = "s1",
                background = Fill.Solid("#0F172A"),
                beats = List(if (next == null) 1 else 2) { BeatSpec() },
                nodes = listOf(
                    NodeSpec(
                        id = "code",
                        frame = FrameSpec(x = 0.0, y = 0.0, w = 400.0, h = 240.0),
                        code = CodePayload(value = code, language = "kotlin", highlightLines = lines),
                        builds = listOfNotNull(next).map { (code, nextLines) ->
                            Build.Change(
                                beat = 1,
                                durationMs = 200,
                                set = buildJsonObject {
                                    putJsonObject("code") {
                                        code?.let { put("value", it) }
                                        nextLines?.let { put("highlightLines", JsonArray(it.map(::JsonPrimitive))) }
                                    }
                                },
                            )
                        },
                    ),
                ),
            ),
        ),
    )

    private fun <T> onStage(deck: DeckDocument, block: DocumentStageHarness.() -> T): T =
        DocumentStageHarness(deck, initialConfig = DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFontsDirPath())).use(block)

    private fun DeckDocument.atRest(beat: Int = 0) = onStage(this) { jumpAndSettle(Storyboard.Index(0, beat)) }

    @Test
    fun highlightedLinesThatDoNotExistDoNotCount() {
        val plain = deck(emptyList()).atRest()
        val second = deck(listOf(1)).atRest()
        assertTrue(diffFrames(plain, second).maxChannelDelta > 20, "a highlighted line dims the others")

        assertFramesEqual(plain, deck(listOf(20)).atRest(), "only a line that does not exist")
        assertFramesEqual(plain, deck(listOf(5, -1)).atRest(), "just outside the code")
        assertFramesEqual(second, deck(listOf(1, 20)).atRest(), "one line that exists")
        assertFramesEqual(second, deck(listOf(1), code = fiveLines.replace('\n', '\r')).atRest(), "lines that end with a carriage return")
    }

    @Test
    fun eachStepCountsItsOwnLines() {
        // The second step has two lines and still highlights line 3 of the first.
        val twoLines = "val a = 1\nval b = 2"
        val kept = deck(listOf(3), next = twoLines to null)
        val cleared = deck(listOf(3), next = twoLines to emptyList())

        assertFramesEqual(deck(listOf(3)).atRest(), kept.atRest(beat = 0), "the first step keeps its line")
        assertFramesEqual(cleared.atRest(beat = 1), kept.atRest(beat = 1), "the second step shows plain code")
        assertFramesEqual(
            onStage(cleared) { seekSegment(valueStateIndex(0, 0), 0.5f) },
            onStage(kept) { seekSegment(valueStateIndex(0, 0), 0.5f) },
            "half way between the steps",
        )
    }

    /** Magic Move and slide thumbnails draw the code at one step, without a transition. */
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun codeDrawnWithoutATransitionFollowsTheSameRule() = runComposeUiTest {
        val changed = deck(listOf(1), next = null to listOf(20))
        val plain = deck(emptyList())
        val theme = resolveDeckTheme(plain)
        var shown by mutableStateOf(plain to 0)
        setContent {
            val (deck, beat) = shown
            val slide = deck.slides.single()
            Box(Modifier.size(400.dp, 240.dp).testTag("code")) {
                WarpCodeAdapter(
                    rawNode = slide.nodes.single(),
                    resolvedNode = JsonMergePatch.resolveNodeAtBeat(slide.nodes.single(), beat),
                    slide = slide,
                    frameTransition = null,
                    segmentPlan = SegmentPlan.Empty,
                    theme = theme,
                    colorResolver = DocumentColorResolver(null, theme),
                    reducedMotion = false,
                )
            }
        }
        fun pixels() = onNodeWithTag("code").captureToImage().toPixelMap().buffer
        val expected = pixels()
        shown = changed to 1
        waitForIdle()
        assertContentEquals(expected, pixels())
    }
}
