package dev.bnorm.storyboard.easel.export

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.TextUnit
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.EaselLog
import io.github.vinceglb.filekit.FileKit
import io.github.vinceglb.filekit.dialogs.openFileSaver
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.inputStream
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.yield
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDFont
import org.apache.pdfbox.pdmodel.font.PDType0Font
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode
import org.apache.pdfbox.util.Matrix
import org.jetbrains.skia.Color
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface

private const val MIN_VISIBLE_ALPHA = 0.01f

/** How far, in degrees, a turn can be from a quarter turn and still count as one. */
private const val QUARTER_TURN_TOLERANCE = 0.5f

/**
 * One line of text for the invisible text layer, in page pixels. With [quarterTurns] (clockwise),
 * [left] and [baseline] are where the baseline starts on the page, and [right] is [left] plus the
 * length of the line.
 */
internal data class PdfTextRun(
    val text: String,
    val left: Float,
    val right: Float,
    val top: Float,
    val bottom: Float,
    val baseline: Float,
    val fontSizePx: Float,
    val quarterTurns: Int = 0,
)

/**
 * Exports a storyboard as a PDF, one page per resting state. [chooseTarget] asks where to write the
 * file: it gets the suggested file name without an extension and returns `null` when the user
 * cancels. The default shows the native save dialog. [textFonts] are the font files for the invisible
 * text, in the order to try them.
 */
class StoryboardPdfExporter(
    private val coordinator: ExportCoordinator = ExportCoordinator(),
    private val chooseTarget: suspend (suggestedName: String) -> Path? = ::choosePdfExportTarget,
    private val textFonts: List<Path> = systemTextFonts(),
) {
    val status: ExportStatus? get() = coordinator.status

    /** `true` from the moment an export is requested (file dialog included) until it ends. */
    val isExporting: Boolean get() = coordinator.isExporting

    /** Clears a [ExportStatus.Failed] status; a running export's progress is left alone. */
    fun dismissFailure() = coordinator.dismissFailure()

    /** Cancels an active PDF export, if any. */
    fun cancel() = coordinator.cancel()

    /** Asks for a target file and exports [storyboard] to it. Ignored while an export is running. */
    suspend fun export(storyboard: Storyboard) {
        coordinator.runExclusive(kind = "PDF", failureMessage = ::failureMessage) { updateStatus ->
            val path = chooseTarget(exportFileName(storyboard.title))
            if (path != null) {
                exportAsPdfLocked(
                    storyboard = storyboard,
                    path = path,
                    updateStatus = updateStatus,
                )
            }
        }
    }

    internal suspend fun exportAsPdf(
        storyboard: Storyboard,
        path: Path,
    ) {
        coordinator.runExclusive(kind = "PDF", failureMessage = ::failureMessage) { updateStatus ->
            OffscreenSceneThread.run { exportAsPdfLocked(storyboard, path, updateStatus) }
        }
    }

    private fun failureMessage(e: Throwable): String =
        "PDF export failed: ${exportErrorDetail(e)}"

    @OptIn(ExperimentalComposeUiApi::class)
    private suspend fun exportAsPdfLocked(
        storyboard: Storyboard,
        path: Path,
        updateStatus: (ExportStatus?) -> Unit,
    ) {
        val doc = PDDocument()
        try {
            doc.documentInformation.title = storyboard.title
            val fonts = runInterruptible(Dispatchers.IO) { PdfTextFonts(doc, textFonts) }
            val frames = storyboard.indices
            val pageWidth = storyboard.format.size.width
            val pageHeight = storyboard.format.size.height
            coordinator.reportStarted(path, "${frames.size} pages of ${pageWidth}x$pageHeight")

            for ((page, frame) in frames.withIndex()) {
                updateStatus(
                    ExportStatus.Exporting(
                        progress = if (frames.isEmpty()) 1f else page.toFloat() / frames.size,
                        message = "Generating PDF (${page + 1} / ${frames.size})\u2026",
                    )
                )
                // Let the live window draw a frame (and the progress popup animate) between pages.
                yield()

                // Offscreen composition stays on the caller (UI) thread: composing an
                // ImageComposeScene on another thread while a live window composes on the AWT
                // event thread can deadlock on the global snapshot observer locks.
                var textRuns: List<PdfTextRun> = emptyList()
                val renderedImage = renderStoryboardFrame(storyboard, frame) { scene ->
                    textRuns = extractPdfTextRuns(scene, pageWidth.toFloat(), pageHeight.toFloat())
                }

                try {
                    runInterruptible(Dispatchers.IO) {
                        createPage(renderedImage, textRuns, fonts, page, doc)
                    }
                } finally {
                    renderedImage.close()
                }
            }

            updateStatus(ExportStatus.Exporting(1.0f, "Saving PDF\u2026"))
            runInterruptible(Dispatchers.IO) {
                val bytes = ByteArrayOutputStream()
                doc.save(bytes)
                writeExportFile(path, bytes.toByteArray())
            }
            updateStatus(null)
        } finally {
            try {
                doc.close()
            } catch (e: IOException) {
                EaselLog.warn("Could not close the PDF document: {}", e.toString())
            }
        }
    }

    private fun createPage(
        image: Image,
        textRuns: List<PdfTextRun>,
        fonts: PdfTextFonts,
        index: Int,
        doc: PDDocument,
    ) {
        val bytes = encodeOnBlack(image)
            ?: throw IOException("unable to encode page ${index + 1} as PNG")
        val name = "frame-${index.toString().padStart(3, '0')}"

        val pageWidth = image.width.toFloat()
        val pageHeight = image.height.toFloat()
        val page = PDPage(PDRectangle(pageWidth, pageHeight))
        doc.addPage(page)

        PDPageContentStream(doc, page).use { contentStream ->
            contentStream.drawImage(PDImageXObject.createFromByteArray(doc, bytes, name), 0f, 0f)
            writeInvisibleTextLayer(contentStream, textRuns, fonts, pageWidth, pageHeight)
        }
    }

    /**
     * [image] as PNG, drawn over black. Present and the video show black behind a slide with a
     * see-through background, but a PDF page is white.
     */
    private fun encodeOnBlack(image: Image): ByteArray? =
        Surface.makeRasterN32Premul(image.width, image.height).use { surface ->
            surface.canvas.clear(Color.BLACK)
            surface.canvas.drawImage(image, 0f, 0f)
            surface.makeImageSnapshot().use { it.encodeToData(EncodedImageFormat.PNG)?.bytes }
        }

    private fun writeInvisibleTextLayer(
        contentStream: PDPageContentStream,
        textRuns: List<PdfTextRun>,
        fonts: PdfTextFonts,
        pageWidth: Float,
        pageHeight: Float,
    ) {
        if (textRuns.isEmpty()) return
        contentStream.setRenderingMode(RenderingMode.NEITHER)
        for (run in textRuns) {
            val parts = fonts.split(run.text)
            if (parts.all { it.text.isBlank() }) continue

            val fontSizePt = run.fontSizePx.coerceIn(1f, pageHeight)
            val pdfX = run.left.coerceIn(0f, pageWidth)
            val pdfBaselineY = (pageHeight - run.baseline).coerceIn(0f, pageHeight)
            val measuredWidth = runCatching { parts.sumOf { it.font.getStringWidth(it.text).toDouble() }.toFloat() / 1000f * fontSizePt }
                .getOrDefault(0f)
            val targetWidth = (run.right - run.left).coerceAtLeast(0f)
            val hScale = if (measuredWidth > 0.5f && targetWidth > 0.5f) {
                (targetWidth / measuredWidth * 100f).coerceIn(50f, 200f)
            } else {
                100f
            }

            contentStream.beginText()
            contentStream.setHorizontalScaling(hScale)
            contentStream.setTextMatrix(
                if (run.quarterTurns == 0) {
                    Matrix.getTranslateInstance(pdfX, pdfBaselineY)
                } else {
                    // PDF angles are counterclockwise.
                    Matrix.getRotateInstance(Math.toRadians(-90.0 * run.quarterTurns), pdfX, pdfBaselineY)
                },
            )
            for (part in parts) {
                contentStream.setFont(part.font, fontSizePt)
                contentStream.showText(part.text)
            }
            contentStream.endText()
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
internal fun extractPdfTextRuns(
    scene: ImageComposeScene,
    pageWidth: Float,
    pageHeight: Float,
): List<PdfTextRun> {
    val rawRuns = mutableListOf<PdfTextRun>()
    val turnedRuns = mutableListOf<PdfTextRun>()
    val textLayouts = mutableListOf<TextLayoutResult>()

    for (owner in scene.semanticsOwners) {
        val nodes = owner.getAllSemanticsNodes(mergingEnabled = false)
        for (node in nodes) {
            if (!isVisibleTextCandidate(node, pageWidth, pageHeight)) continue
            val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult) ?: continue
            textLayouts.clear()
            action.action?.invoke(textLayouts)
            if (textLayouts.isEmpty()) continue

            val placement = TextPlacement.of(node.layoutInfo.coordinates) ?: continue
            val clipBounds = node.boundsInRoot
            for (layout in textLayouts) {
                val rawSource = layout.layoutInput.text.text
                if (rawSource.isEmpty()) continue
                val fontSizePx = resolveFontSizePx(layout)
                for (lineIdx in 0 until layout.lineCount) {
                    val start = layout.getLineStart(lineIdx).coerceIn(0, rawSource.length)
                    val end = layout.getLineEnd(lineIdx, visibleEnd = false).coerceIn(start, rawSource.length)
                    val lineText = rawSource.substring(start, end)
                        .replace("\r", "")
                        .replace("\n", "")
                    if (lineText.isEmpty()) continue

                    val run = placement.place(layout, lineIdx, lineText, fontSizePx)
                    val (drawnLeft, drawnTop, drawnRight, drawnBottom) = placement.drawnBounds(layout, lineIdx)
                    if (drawnRight <= 0f || drawnLeft >= pageWidth || drawnBottom <= 0f || drawnTop >= pageHeight) continue
                    if (drawnRight <= clipBounds.left || drawnLeft >= clipBounds.right ||
                        drawnBottom <= clipBounds.top || drawnTop >= clipBounds.bottom
                    ) {
                        continue
                    }
                    if (run.quarterTurns == 0) rawRuns += run else turnedRuns += run
                }
            }
        }
    }

    // Rows are found by a shared horizontal baseline, which a turned line does not have.
    return orderAndCoalesceRuns(rawRuns) + turnedRuns.filter { it.text.isNotBlank() }.distinct()
}

/**
 * Where a text layout is on the page: its top-left corner at [origin], and the page vectors [x] and
 * [y] of one layout pixel to the right and down. They hold the scale and rotation of every layer
 * the text is drawn through.
 */
private class TextPlacement(private val origin: Offset, private val x: Offset, private val y: Offset) {
    private val quarterTurns: Int = run {
        val turns = atan2(x.y, x.x) * 180f / Math.PI.toFloat() / 90f
        val nearest = turns.roundToInt()
        // Readers split a line at any other angle into single letters, so it stays level.
        if (abs(turns - nearest) * 90f <= QUARTER_TURN_TOLERANCE) nearest.mod(4) else 0
    }

    private fun toPage(px: Float, py: Float): Offset = origin + x * px + y * py

    fun place(layout: TextLayoutResult, line: Int, text: String, fontSizePx: Float): PdfTextRun {
        val scaleX = x.getDistance()
        val scaleY = y.getDistance()
        val lineLeft = layout.getLineLeft(line)
        val lineBaseline = layout.getLineBaseline(line)
        val start = toPage(lineLeft, lineBaseline)
        val top = start.y - (lineBaseline - layout.getLineTop(line)) * scaleY
        val bottom = start.y + (layout.getLineBottom(line) - lineBaseline) * scaleY
        return PdfTextRun(
            text = text,
            left = start.x,
            right = start.x + (layout.getLineRight(line) - lineLeft) * scaleX,
            top = top,
            bottom = bottom,
            baseline = start.y,
            fontSizePx = if (fontSizePx > 0f) fontSizePx * scaleY else ((bottom - top) * 0.78f).coerceAtLeast(1f),
            quarterTurns = quarterTurns,
        )
    }

    /** The page box around a line as it is drawn. */
    fun drawnBounds(layout: TextLayoutResult, line: Int): Rect {
        val left = layout.getLineLeft(line)
        val right = layout.getLineRight(line)
        val top = layout.getLineTop(line)
        val bottom = layout.getLineBottom(line)
        val corners = listOf(toPage(left, top), toPage(right, top), toPage(left, bottom), toPage(right, bottom))
        return Rect(corners.minOf { it.x }, corners.minOf { it.y }, corners.maxOf { it.x }, corners.maxOf { it.y })
    }

    companion object {
        /** Long enough that rounding in the layer matrices does not show in one layout pixel. */
        private const val PROBE = 1000f

        fun of(coordinates: LayoutCoordinates): TextPlacement? {
            if (!coordinates.isAttached) return null
            val origin = coordinates.localToRoot(Offset.Zero)
            return TextPlacement(
                origin = origin,
                x = (coordinates.localToRoot(Offset(PROBE, 0f)) - origin) / PROBE,
                y = (coordinates.localToRoot(Offset(0f, PROBE)) - origin) / PROBE,
            )
        }
    }
}

@Suppress("DEPRECATION")
private fun isVisibleTextCandidate(
    node: SemanticsNode,
    pageWidth: Float,
    pageHeight: Float,
): Boolean {
    if (node.config.contains(SemanticsProperties.HideFromAccessibility)) return false
    if (node.config.contains(SemanticsProperties.InvisibleToUser)) return false
    if (node.computeEffectiveAlpha() <= MIN_VISIBLE_ALPHA) return false
    val bounds = node.boundsInRoot
    if (bounds.width <= 0f || bounds.height <= 0f) return false
    if (bounds.right <= 0f || bounds.left >= pageWidth || bounds.bottom <= 0f || bounds.top >= pageHeight) {
        return false
    }
    return true
}

private fun resolveFontSizePx(layout: TextLayoutResult): Float {
    val size: TextUnit = layout.layoutInput.style.fontSize
    if (size == TextUnit.Unspecified || !size.isSp) return 0f
    return with(layout.layoutInput.density) { size.toPx() }
}

internal fun orderAndCoalesceRuns(rawRuns: List<PdfTextRun>): List<PdfTextRun> {
    if (rawRuns.isEmpty()) return emptyList()

    // Deduplicate identical overlapping runs before row grouping.
    val uniqueRaw = ArrayList<PdfTextRun>(rawRuns.size)
    for (candidate in rawRuns) {
        val duplicate = uniqueRaw.any { existing ->
            existing.text == candidate.text &&
                abs(existing.left - candidate.left) < 2f &&
                abs(existing.right - candidate.right) < 4f &&
                abs(existing.baseline - candidate.baseline) < 2f
        }
        if (!duplicate) uniqueRaw += candidate
    }

    // Group into visual rows sorted top-to-bottom, and within each row left-to-right.
    val sortedByBaseline = uniqueRaw.sortedWith(compareBy<PdfTextRun> { it.baseline }.thenBy { it.left })
    val rows = mutableListOf<MutableList<PdfTextRun>>()
    for (run in sortedByBaseline) {
        val currentRow = rows.lastOrNull()
        if (currentRow == null) {
            rows += mutableListOf(run)
        } else {
            val rowBaseline = currentRow.first().baseline
            val rowFontSize = currentRow.first().fontSizePx
            val tolerance = maxOf(2f, minOf(run.fontSizePx, rowFontSize) * 0.25f)
            if (abs(run.baseline - rowBaseline) <= tolerance) {
                currentRow += run
            } else {
                rows += mutableListOf(run)
            }
        }
    }

    val coalesced = mutableListOf<PdfTextRun>()
    for (row in rows) {
        row.sortBy { it.left }
        var acc: PdfTextRun? = null
        for (next in row) {
            val prev = acc
            if (prev == null) {
                acc = next
                continue
            }
            val maxFont = maxOf(prev.fontSizePx, next.fontSizePx)
            val similarSize = abs(prev.fontSizePx - next.fontSizePx) <= maxFont * 0.15f
            val gap = next.left - prev.right
            val sameLineGap = gap in -4f..(maxFont * 0.75f)
            if (similarSize && sameLineGap) {
                val joinedText = when {
                    prev.text.lastOrNull()?.isWhitespace() == true ||
                        next.text.firstOrNull()?.isWhitespace() == true -> prev.text + next.text
                    gap > maxFont * 0.18f -> prev.text + " " + next.text
                    else -> prev.text + next.text
                }
                acc = PdfTextRun(
                    text = joinedText,
                    left = minOf(prev.left, next.left),
                    right = maxOf(prev.right, next.right),
                    top = minOf(prev.top, next.top),
                    bottom = maxOf(prev.bottom, next.bottom),
                    baseline = prev.baseline,
                    fontSizePx = prev.fontSizePx,
                )
            } else {
                appendNormalizedRun(coalesced, prev)
                acc = next
            }
        }
        if (acc != null) {
            appendNormalizedRun(coalesced, acc)
        }
    }

    return coalesced
}

private fun appendNormalizedRun(out: MutableList<PdfTextRun>, run: PdfTextRun) {
    val trimmedEnd = run.text.trimEnd()
    if (trimmedEnd.isBlank()) return
    val normalized = if (trimmedEnd.length == run.text.length) run else run.copy(text = trimmedEnd)
    val duplicate = out.any { existing ->
        existing.text == normalized.text &&
            abs(existing.left - normalized.left) < 2f &&
            abs(existing.baseline - normalized.baseline) < 2f
    }
    if (!duplicate) {
        out += normalized
    }
}

/**
 * The fonts of the invisible text in [doc]. Most text uses the first of [files] that has the common signs. A
 * character that it does not have uses the next font that does, and is left out when there is none.
 */
private class PdfTextFonts(private val doc: PDDocument, files: List<Path>) {
    class Part(val font: PDFont, val text: String)

    private val unread = files.toMutableList()
    private val loaded = mutableListOf<PDFont>()
    private val main: PDFont = generateSequence { loadNext() }.firstOrNull(::supportsUnicodeSample)
        ?: loaded.firstOrNull(::supportsBasicAscii)
        ?: PDType1Font(Standard14Fonts.FontName.HELVETICA)
    private val fontOf = HashMap<Int, PDFont?>()

    /** [text] in parts of one font each, without control characters. */
    fun split(text: String): List<Part> {
        val parts = mutableListOf<Pair<PDFont, StringBuilder>>()
        for (cp in text.codePoints()) {
            val shown = if (cp == '\t'.code) ' '.code else cp
            if (shown < 0x20) continue
            val font = fontOf.getOrPut(shown) { find(String(Character.toChars(shown))) } ?: continue
            if (parts.lastOrNull()?.first !== font) parts += font to StringBuilder()
            parts.last().second.appendCodePoint(shown)
        }
        return parts.map { (font, part) -> Part(font, part.toString()) }
    }

    private fun find(character: String): PDFont? =
        (sequenceOf(main) + loaded.toList() + generateSequence { loadNext() }).firstOrNull { it.canEncode(character) }

    /** The font in the next file that can be read, or `null` after the last one. */
    private fun loadNext(): PDFont? {
        while (unread.isNotEmpty()) {
            val file = unread.removeAt(0)
            if (!Files.isRegularFile(file)) continue
            val font = runCatching { file.inputStream().use { PDType0Font.load(doc, it) } }.getOrNull() ?: continue
            return font.also { loaded += it }
        }
        return null
    }
}

/** The fonts with many letters that this machine can have. */
private fun systemTextFonts(): List<Path> {
    val javaHome = System.getProperty("java.home")
    return buildList {
        if (!javaHome.isNullOrBlank()) {
            val jbrFonts = Path.of(javaHome, "lib", "fonts")
            add(jbrFonts.resolve("JetBrainsMono-Regular.ttf"))
            add(jbrFonts.resolve("FiraCode-Regular.ttf"))
            add(jbrFonts.resolve("DroidSans.ttf"))
            add(jbrFonts.resolve("Roboto-Light.ttf"))
            add(jbrFonts.resolve("SourceCodePro-Regular.ttf"))
        }
        // macOS
        add(Path.of("/System/Library/Fonts/Supplemental/Arial Unicode.ttf"))
        add(Path.of("/Library/Fonts/Arial Unicode.ttf"))
        add(Path.of("/System/Library/Fonts/Geneva.ttf"))
        // Linux
        add(Path.of("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"))
        add(Path.of("/usr/share/fonts/TTF/DejaVuSans.ttf"))
        add(Path.of("/usr/share/fonts/noto/NotoSans-Regular.ttf"))
        add(Path.of("/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf"))
        // Windows
        val winDir = System.getenv("WINDIR") ?: "C:\\Windows"
        add(Path.of(winDir, "Fonts", "segoeui.ttf"))
        add(Path.of(winDir, "Fonts", "arial.ttf"))
    }
}

private fun PDFont.canEncode(text: String): Boolean = try {
    encode(text)
    true
} catch (_: Exception) {
    false
}

private fun supportsBasicAscii(font: PDFont): Boolean = font.canEncode("A")

private fun supportsUnicodeSample(font: PDFont): Boolean = font.canEncode("A\u2192\u2014\u2026")

private suspend fun choosePdfExportTarget(suggestedName: String): Path? =
    FileKit.openFileSaver(
        suggestedName = suggestedName,
        defaultExtension = "pdf",
        allowedExtensions = setOf("pdf"),
    )?.file?.toPath()
