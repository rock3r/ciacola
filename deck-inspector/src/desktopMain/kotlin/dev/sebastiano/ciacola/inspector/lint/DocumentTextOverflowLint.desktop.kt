package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.render.DocumentCodeSizeMeasurer
import dev.sebastiano.ciacola.document.render.DocumentTextFitter
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import dev.sebastiano.ciacola.document.render.createDocumentFontResolver
import dev.sebastiano.ciacola.document.render.documentCodeSizeMeasurer
import dev.sebastiano.ciacola.document.render.documentTextFitter
import dev.sebastiano.ciacola.document.render.documentTextHeightMeasurer
import dev.sebastiano.ciacola.inspector.element.haveBodyMadeFrom
import dev.sebastiano.ciacola.inspector.element.textFrameOverflow
import java.nio.file.Path
import kotlin.math.ceil
import kotlin.math.roundToInt

/** The text and code measurers and the text fitter of one theme, fonts and font folder (see [DocumentTextOverflowLint.sharedTextFitTools]). */
internal class TextFitTools(
    val measurer: DocumentTextHeightMeasurer,
    val fitter: DocumentTextFitter,
    val codeMeasurer: DocumentCodeSizeMeasurer,
)

/**
 * `TEXT_EXCEEDS_FRAME` (#284): a text area with a fixed height whose text lays out taller than the
 * frame, so the last lines spill out of it. It is the text sibling of `CODE_NATURAL_SIZE_EXCEEDS_BOX`.
 *
 * One checker serves one slide in one theme. It measures text the way the stage lays it out (theme
 * role, the deck's fonts, the payload's own values) and reports each node once, at the first build
 * where its text overflows. Measured heights are shared across slides and checks. The issue names
 * the node, never its text.
 */
internal class DocumentTextOverflowLint(
    private val document: DeckDocument,
    private val slide: SlideSpec,
    private val slideIndex: Int,
    private val themeName: String,
    private val fontsDir: Path?,
) {
    private val reported = HashSet<String>()

    // Looked up on first use, so a slide without fixed-height text pays nothing.
    private val tools: TextFitTools by lazy { sharedTextFitTools(document, themeName, fontsDir) }
    private val measurer: DocumentTextHeightMeasurer get() = tools.measurer

    /** The issue for [entry] at [beat], or `null` when its text fits or the node was already reported. */
    fun check(entry: LaidOutNode, beat: Int): DocumentLintIssue? {
        val node = entry.node
        val text = node.text ?: return null
        val frame = node.frame ?: return null
        if (node.id in reported || !hasFixedHeight(text, frame)) return null
        val overflow = textFrameOverflow(text, frame, measurer)
        if (overflow <= 0.0) return null
        reported += node.id
        val height = frame.h ?: return null
        val needed = ceil((height + overflow) * 2.0) / 2.0
        val issue = DocumentLintIssue(
            id = "text-overflow:${slide.id}:${node.id}:$themeName",
            code = CODE,
            severity = LintSeverity.Warning,
            source = DocumentLintSource.Layout,
            slideIndex = slideIndex,
            slideId = slide.id,
            beatIndex = beat,
            nodeId = node.id,
            themeName = themeName,
            title = "Text does not fit its frame",
            detail = "",
            stageBounds = entry.bounds,
        )
        // A physics body takes its size from the element's own frame, so a fix cannot drop the height there.
        val keepsHeight = lintFixBeat(issue, slide) == 0 && slide.nodes.haveBodyMadeFrom(listOf(node.id))
        val remedies = if (keepsHeight) "Make the frame taller" else "Make the frame taller, switch it to a text box,"
        val fixes = TextOverflowFixes.offeredFixes(node, measurer, tools.fitter)
        return issue.copy(
            detail = "The text needs ${needed.roundToInt()} units of height, but the frame is ${height.roundToInt()} " +
                "units tall. $remedies or turn on Shrink text to fit.",
            fixes = if (keepsHeight) fixes - TextOverflowFixes.FIT_FRAME else fixes,
        )
    }

    /** The width and height that all the code of [node] needs, with the padding of its card. The stage cuts off what its frame has no room for. */
    fun codeSize(node: NodeSpec): Pair<Double, Double> {
        val code = node.code ?: return 0.0 to 0.0
        val size = tools.codeMeasurer.sizeAt(code, node.frame?.w ?: document.stage.width.toDouble())
        return size.width.toDouble() to size.height.toDouble()
    }

    private fun hasFixedHeight(text: TextPayload, frame: FrameSpec): Boolean =
        !text.isTextBox && !text.shrinksToFit && frame.w != null && frame.h != null && text.value.plainText.isNotBlank()

    companion object {
        const val CODE: String = "TEXT_EXCEEDS_FRAME"

        /** [fonts] is the shared resolver, a new one when a font file on disk comes back or changes. */
        private data class MeasurerKey(val themes: Any, val themeName: String, val fonts: DeckFontResolver?)

        private const val MAX_MEASURERS = 8
        private const val MAX_HEIGHTS = 4_096
        private val measurers = LinkedHashMap<MeasurerKey, TextFitTools>()

        /**
         * One measurer and one fitter per theme, fonts and font folder, shared by every slide, every
         * check and the quick fixes, so a full-deck check builds the font resolver once. The measurer
         * keeps the heights it measured. Each is locked while it measures, because a text measurer is
         * not safe to share between threads.
         */
        @OptIn(InternalComposeUiApi::class)
        internal fun sharedTextFitTools(document: DeckDocument, themeName: String, fontsDir: Path?): TextFitTools {
            val fonts = createDocumentFontResolver(document, fontsDir?.toString())
            val key = MeasurerKey(document.themes, themeName, fonts)
            synchronized(measurers) {
                measurers[key]?.let { return it }
                // A headless check (the agent CLI) may run before any window starts Compose's text engine.
                registerSkikoComposeImplementation()
                val themed = document.copy(defaultTheme = themeName)
                val raw = documentTextHeightMeasurer(themed, fonts)
                val heights = HashMap<Pair<TextPayload, Double>, Double>()
                val shared = DocumentTextHeightMeasurer { payload, width ->
                    synchronized(heights) {
                        if (heights.size >= MAX_HEIGHTS) heights.clear()
                        heights.getOrPut(payload to width) { raw.heightAt(payload, width) }
                    }
                }
                val rawFitter = documentTextFitter(themed, fonts, themeName)
                val fitter = DocumentTextFitter { payload, width, height ->
                    synchronized(rawFitter) { rawFitter.fit(payload, width, height) }
                }
                val rawCode = documentCodeSizeMeasurer(themed, fonts, themeName)
                val codeSizes = HashMap<Pair<CodePayload, Double>, Size>()
                val codeMeasurer = DocumentCodeSizeMeasurer { payload, width ->
                    synchronized(codeSizes) {
                        if (codeSizes.size >= MAX_HEIGHTS) codeSizes.clear()
                        codeSizes.getOrPut(payload to width) { rawCode.sizeAt(payload, width) }
                    }
                }
                if (measurers.size >= MAX_MEASURERS) measurers.remove(measurers.keys.first())
                return TextFitTools(shared, fitter, codeMeasurer).also { measurers[key] = it }
            }
        }
    }
}
