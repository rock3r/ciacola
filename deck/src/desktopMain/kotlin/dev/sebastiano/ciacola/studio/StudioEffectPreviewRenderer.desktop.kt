package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.SceneMode
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StageSize
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.EffectPreviewRenderer
import dev.sebastiano.ciacola.timeline.EffectPreviewRequest
import dev.sebastiano.ciacola.timeline.EffectPreviewSubject

/**
 * Gives the effect browser of [timelineController] a renderer that draws each preview with the real
 * document renderer, in the open deck's own theme and fonts.
 */
@Composable
internal fun BindEffectPreviewRenderer(
    timelineController: DocumentTimelineController,
    store: DeckDocumentStore,
    themeName: String?,
    fontsDir: String?,
) {
    val renderer = remember(store) { StudioEffectPreviewRenderer { store.document } }
    SideEffect {
        renderer.config = DocumentRenderConfig(themeName = themeName, fontsDir = fontsDir, reducedMotion = false)
        timelineController.effectPreviewRenderer = renderer
    }
}

/**
 * Draws an effect preview: a one-slide sample deck with the deck's themes and fonts, one sample
 * element, and the previewed build on Build Step 1. It seeks the step's transition with the same
 * [dev.bnorm.storyboard.easel.Animatic] seeking the timeline scrubber uses, so the preview is the
 * effect as it plays on stage. It only asks for frames while [Preview]'s `playing` is true.
 */
@Stable
internal class StudioEffectPreviewRenderer(private val deckDocument: () -> DeckDocument) : EffectPreviewRenderer {
    var config: DocumentRenderConfig by mutableStateOf(DocumentRenderConfig())

    @Composable
    override fun Preview(request: EffectPreviewRequest, playing: Boolean, modifier: Modifier) {
        val document = remember(request) { EffectPreviewDocuments.build(request, deckDocument()) }
        val session = remember(document) { RenderSession.forPresent(documentProvider = { document }) }
        val storyboard = rememberDocumentStoryboard(session = session, config = config)
        val animatic = rememberAnimatic(storyboard = { storyboard })
        Box(modifier.clipToBounds()) {
            Easel(animatic, mode = SceneMode.Preview)
        }
        LaunchedEffect(animatic, playing, request) {
            val from = animatic.stateDescriptors.firstOrNull {
                it.sceneIndex == 0 && it.frameIndex == 0 && !it.isBoundaryStart && !it.isBoundaryEnd
            }?.stateIndex ?: return@LaunchedEffect
            if (!playing) {
                animatic.seekToSegment(from, request.stillFraction, rebuildScene = false)
                return@LaunchedEffect
            }
            val cycleMs = LEAD_MS + request.sweepMs + HOLD_MS
            val start = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                val elapsedMs = ((now - start) / 1_000_000L) % cycleMs
                val fraction = ((elapsedMs - LEAD_MS).toFloat() / request.sweepMs).coerceIn(0f, 1f)
                animatic.seekToSegment(from, fraction, rebuildScene = false)
            }
        }
    }

    private companion object {
        const val LEAD_MS = 250L
        const val HOLD_MS = 700L
    }
}

/** The sample decks the effect previews play. */
internal object EffectPreviewDocuments {
    const val SLIDE_ID: String = "effect-preview"
    const val NODE_ID: String = "effect-preview-subject"

    /** One slide with two Build Steps; [request]'s build plays on the second. */
    fun build(request: EffectPreviewRequest, deck: DeckDocument): DeckDocument {
        val stage = StageSize()
        val node = when (val subject = request.subject) {
            is EffectPreviewSubject.Text -> NodeSpec(
                id = NODE_ID,
                frame = FrameSpec(x = 80.0, y = 320.0, w = stage.width - 160.0, h = 440.0),
                text = TextPayload(value = RichTextValue.Plain(subject.sample), size = TEXT_SIZE, align = "center"),
                builds = listOf(request.build),
            )
            EffectPreviewSubject.Shape, EffectPreviewSubject.None -> NodeSpec(
                id = NODE_ID,
                frame = FrameSpec(x = 560.0, y = 240.0, w = 800.0, h = 600.0),
                shape = ShapePayload(
                    geometry = ShapeGeometry.Rect,
                    stroke = StrokeSpec(color = "accent", width = 24.0),
                    cornerRadius = 64.0,
                ),
                builds = listOf(request.build),
            )
        }
        return DeckDocument(
            id = "effect-preview",
            stage = stage,
            themes = deck.themes,
            defaultTheme = deck.defaultTheme,
            fonts = deck.fonts,
            palettes = deck.palettes,
            slides = listOf(SlideSpec(id = SLIDE_ID, beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node))),
        )
    }

    private const val TEXT_SIZE = 340.0
}
