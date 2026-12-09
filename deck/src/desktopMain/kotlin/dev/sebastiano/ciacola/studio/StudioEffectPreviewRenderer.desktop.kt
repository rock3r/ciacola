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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.SceneMode
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.LoupeModes
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.LoupeShapes
import dev.sebastiano.ciacola.document.AxisEffects
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StageSize
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.ZoomPayload
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.EffectPreviewRenderer
import dev.sebastiano.ciacola.timeline.EffectPreviewRequest
import dev.sebastiano.ciacola.timeline.EffectPreviewSubject
import dev.sebastiano.ciacola.timeline.PreviewPoint
import dev.sebastiano.ciacola.timeline.TRANSITION_PREVIEW_ZOOM_VIA
import dev.sebastiano.ciacola.timeline.TransitionPreviewRequest
import org.jetbrains.jewel.foundation.theme.JewelTheme

/**
 * Gives the effect browser of [timelineController] a renderer that draws each preview with the real
 * document renderer, on fixed sample content in Studio's own light or dark look.
 */
@Composable
internal fun BindEffectPreviewRenderer(timelineController: DocumentTimelineController) {
    val renderer = remember { StudioEffectPreviewRenderer() }
    SideEffect { timelineController.effectPreviewRenderer = renderer }
}

/**
 * Draws an effect preview: a one-slide sample deck with one sample element and the previewed build
 * on Build Step 1. The sample never depends on the open deck (its fonts, theme or text), so every
 * effect has the same legible subject: a light deck in Studio's light theme and a dark deck in the
 * dark theme. It seeks the step's transition with the same [Animatic] seeking the timeline scrubber
 * uses, so the preview is the effect as it plays on stage. It only asks for frames while
 * [Preview]'s `playing` is true.
 */
@Stable
internal class StudioEffectPreviewRenderer : EffectPreviewRenderer {
    /** Render settings; tests point [DocumentRenderConfig.fontsDir] at the bundled fonts. */
    var config: DocumentRenderConfig by mutableStateOf(EffectPreviewDocuments.config(fontsDir = null))

    @Composable
    override fun Preview(request: EffectPreviewRequest, playing: Boolean, modifier: Modifier) {
        val dark = JewelTheme.isDark
        val document = remember(request, dark) { EffectPreviewDocuments.build(request, dark) }
        val play = if (playing) PreviewPlay.Loop else PreviewPlay.Still(request.stillFraction)
        PreviewDeck(document, PreviewPoint(0, 0), PreviewPoint(0, 1), request.sweepMs, play, modifier)
    }

    @Composable
    override fun TransitionPreview(request: TransitionPreviewRequest, playing: Boolean, modifier: Modifier) {
        val dark = JewelTheme.isDark
        val document = remember(request, dark) { EffectPreviewDocuments.transition(request, dark) }
        val play = if (playing) PreviewPlay.Loop else PreviewPlay.Still(request.stillFraction)
        PreviewDeck(document, PreviewPoint(0, 0), PreviewPoint(1, 0), request.sweepMs, play, modifier)
    }

    @Composable
    private fun PreviewDeck(document: DeckDocument, from: PreviewPoint, to: PreviewPoint, sweepMs: Int, play: PreviewPlay, modifier: Modifier) {
        val session = remember(document) { RenderSession.forPresent(documentProvider = { document }) }
        val storyboard = rememberDocumentStoryboard(session = session, config = config)
        val animatic = rememberAnimatic(storyboard = { storyboard })
        Box(modifier.clipToBounds()) {
            IsolatedFromStudioStage { Easel(animatic, mode = SceneMode.Preview) }
        }
        LaunchedEffect(animatic, play, from, to) { playRange(animatic, from, to, sweepMs, play) }
    }
}

/** The sample decks the effect previews play. */
internal object EffectPreviewDocuments {
    const val SLIDE_ID: String = "effect-preview"
    const val NODE_ID: String = "effect-preview-subject"
    const val THEME: String = "effect-preview"
    private const val LOUPE_TARGET_ID: String = "effect-preview-target"
    private const val MARK_TARGET_ID: String = "effect-preview-marked"

    /**
     * The render settings of a preview: the sample theme (whose fonts are the platform default, so
     * they are always there) and motion always on, as the preview exists to show the motion.
     */
    fun config(fontsDir: String?): DocumentRenderConfig =
        DocumentRenderConfig(themeName = THEME, fontsDir = fontsDir, reducedMotion = false)

    /** One slide with two Build Steps; [request]'s build plays on the second. */
    fun build(request: EffectPreviewRequest, dark: Boolean): DeckDocument {
        val stage = StageSize()
        // An axis effect moves a font axis, so its sample needs a variable font on every platform:
        // the platform default font is variable on some systems and static on others.
        val axis = request.build.effectId() in AXIS_EFFECTS
        val nodes = when (val subject = request.subject) {
            // A highlighter draws under its word, so it comes first.
            EffectPreviewSubject.Mark -> listOf(
                NodeSpec(id = NODE_ID, mark = MarkPayload(anchor = MARK_TARGET_ID), builds = listOf(request.build)),
                textNode(MARK_TARGET_ID, SAMPLE_WORD, stage),
            )
            is EffectPreviewSubject.Text -> listOf(
                textNode(NODE_ID, subject.sample, stage, font = if (axis) AXIS_FONT.family else null).copy(builds = listOf(request.build)),
            )
            else -> listOf(subjectNode(request, stage))
        }
        return DeckDocument(
            id = "effect-preview",
            stage = stage,
            fonts = if (axis) listOf(AXIS_FONT) else emptyList(),
            themes = mapOf(THEME to DeckThemeSpec(preset = if (dark) "stageDark" else "keynoteLight")),
            defaultTheme = THEME,
            slides = listOf(SlideSpec(id = SLIDE_ID, beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes)),
        )
    }

    private fun subjectNode(request: EffectPreviewRequest, stage: StageSize): NodeSpec {
        val node = when (request.subject) {
            EffectPreviewSubject.Loupe -> NodeSpec(
                id = NODE_ID,
                frame = FrameSpec(x = 0.0, y = 0.0, w = stage.width.toDouble(), h = stage.height.toDouble()),
                loupe = LoupePayload(
                    mode = LoupeModes.GLASS,
                    target = LOUPE_TARGET_ID,
                    shape = LoupeShapes.CIRCLE,
                    size = 620.0,
                    zoom = 2.2,
                    children = listOf(textNode(LOUPE_TARGET_ID, SAMPLE_WORD, stage)),
                ),
                builds = listOf(request.build),
            )
            else -> NodeSpec(
                id = NODE_ID,
                frame = FrameSpec(x = 510.0, y = 240.0, w = 900.0, h = 600.0),
                shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("accent"), cornerRadius = 96.0),
                builds = listOf(request.build),
            )
        }
        return node
    }

    /**
     * Two sample slides, "A" and "B", with [request]'s transition between them. A shared disc moves
     * and grows from one slide to the other, so Magic Move has something to match.
     */
    fun transition(request: TransitionPreviewRequest, dark: Boolean): DeckDocument {
        val stage = StageSize()
        fun disc(x: Double, y: Double, d: Double) = NodeSpec(
            id = DISC_ID,
            frame = FrameSpec(x = x, y = y, w = d, h = d),
            shape = ShapePayload(geometry = ShapeGeometry.Ellipse, fill = Fill.Solid("accent")),
        )
        val letterSize = 560.0
        fun letter(id: String, text: String, x: Double) = NodeSpec(
            id = id,
            frame = FrameSpec(x = x, y = (stage.height - letterSize * 1.2) / 2, w = 900.0, h = letterSize * 1.2),
            text = TextPayload(value = RichTextValue.Plain(text), size = letterSize, weight = 800, align = "center"),
        )
        val bId = "$SLIDE_ID-b"
        // A zoom flies through a thumbnail of the next slide. Without one (and a `via` naming it)
        // the stage falls back to a dissolve, so the Zoom sample carries its own. A request with a
        // `via` gets it whatever its type, so other types can be compared on the same slides.
        val zoom = request.transition.type == TransitionType.Zoom || request.transition.via != null
        val thumbnail = NodeSpec(
            id = TRANSITION_PREVIEW_ZOOM_VIA,
            frame = FrameSpec(x = 120.0, y = 360.0, w = 640.0, h = 360.0),
            zoom = ZoomPayload(target = bId, border = StrokeSpec(color = "accent", width = 6.0)),
        )
        val a = SlideSpec(
            id = "$SLIDE_ID-a",
            nodes = listOf(letter("$NODE_ID-a", "A", 860.0), if (zoom) thumbnail else disc(200.0, 340.0, 400.0)),
            transition = if (zoom && request.transition.via == null) request.transition.copy(via = TRANSITION_PREVIEW_ZOOM_VIA) else request.transition,
        )
        val b = SlideSpec(
            id = bId,
            background = Fill.Solid(SLIDE_B_BACKGROUND),
            nodes = listOf(letter("$NODE_ID-b", "B", 160.0), disc(1100.0, 190.0, 700.0)),
        )
        return DeckDocument(
            id = "transition-preview",
            stage = stage,
            themes = mapOf(THEME to DeckThemeSpec(preset = if (dark) "stageDark" else "keynoteLight")),
            defaultTheme = THEME,
            slides = listOf(a, b),
        )
    }

    private fun Build.effectId(): String? = when (this) {
        is Build.Enter -> effect
        is Build.Exit -> effect
        is Build.Emphasis -> effect
        else -> null
    }

    private val AXIS_EFFECTS = AxisEffects.IDS

    /** A bundled font with a weight axis, for the samples of [AXIS_EFFECTS]. */
    private val AXIS_FONT = DeckFontDeclaration(family = "Roboto", src = "fonts/Roboto-VariableFont_wdth_wght.ttf", variable = true)

    private fun textNode(id: String, sample: String, stage: StageSize, font: String? = null): NodeSpec {
        val lines = sample.lines().size
        val size = if (lines > 1) MULTI_LINE_TEXT_SIZE else if (sample.length > 8) WORDS_TEXT_SIZE else TEXT_SIZE
        val height = size * 1.3 * lines
        return NodeSpec(
            id = id,
            frame = FrameSpec(x = 60.0, y = (stage.height - height) / 2, w = stage.width - 120.0, h = height),
            text = TextPayload(value = RichTextValue.Plain(sample), font = font, size = size, weight = 700, align = "center"),
        )
    }

    private const val SAMPLE_WORD = "Ciacola"
    private const val DISC_ID = "transition-preview-disc"
    private const val SLIDE_B_BACKGROUND = "surface"
    private const val TEXT_SIZE = 360.0
    private const val WORDS_TEXT_SIZE = 230.0
    private const val MULTI_LINE_TEXT_SIZE = 300.0
}
