package dev.sebastiano.ciacola.capture

import androidx.compose.ui.unit.IntSize
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sqrt
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Data
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface

private const val DEFAULT_TILES = 12
private const val MAX_TILES = 64
private const val DEFAULT_TILE_WIDTH = 320
/** Narrower tiles cut the slide and beat off the label. */
private const val MIN_TILE_WIDTH = 240
private const val MAX_TILE_WIDTH = 1_280
/** Also the default of a [StripTarget]. */
internal const val DEFAULT_SPAN_MS = 1_000
/** About 160 MB of pixels while the sheet is drawn. */
private const val MAX_SHEET_PIXELS = 40_000_000L

private const val GAP = 8
private const val MIN_LABEL_FONT_SIZE = 15
private const val SHEET_COLOR = 0xFF20242C.toInt()
private const val LABEL_COLOR = 0xFFF2F4F7.toInt()

/**
 * One contact sheet: a grid of labelled frames in one PNG.
 *
 * Set either [aroundMs] (deck time) or [slide]. With [aroundMs], the tiles cover [spanMs]
 * milliseconds (default 1000) with that moment in the middle. With [slide], they cover [part] of
 * [beat] (default 0). A range shorter than [tiles] milliseconds gives fewer tiles.
 */
@Serializable
data class SheetTarget(
    val aroundMs: Int? = null,
    val spanMs: Int? = null,
    val slide: String? = null,
    val beat: Int? = null,
    /** `null` is [SheetPart.Beat]. */
    val part: SheetPart? = null,
    val tiles: Int = DEFAULT_TILES,
    /** Width of one tile in pixels. The height follows the shape of the frame. */
    val tileWidth: Int = DEFAULT_TILE_WIDTH,
) {
    /** What is wrong with this target for frames of size [frame], or `null`. Without [frame] the size is not checked. */
    internal fun problem(frame: IntSize?): String? = when {
        (aroundMs != null) == (slide != null) -> "Give each contact sheet either a slide or a deck time, not both or neither"
        aroundMs != null && (beat != null || part != null) -> "A contact sheet around a deck time takes no slide, beat or part"
        slide != null && spanMs != null -> "The span of a contact sheet only works around a deck time"
        aroundMs != null && aroundMs < 0 -> "Deck time must be 0 or more, got $aroundMs"
        spanMs != null && spanMs <= 0 -> "The span of a contact sheet must be 1 ms or more, got $spanMs"
        beat != null && beat < 0 -> "Beats are numbered from 0, got $beat"
        tiles !in 2..MAX_TILES -> "A contact sheet takes 2 to $MAX_TILES tiles, got $tiles"
        tileWidth !in MIN_TILE_WIDTH..MAX_TILE_WIDTH ->
            "The tiles of a contact sheet must be $MIN_TILE_WIDTH to $MAX_TILE_WIDTH pixels wide, got $tileWidth"
        frame == null -> null
        frame.width <= 0 || frame.height <= 0 -> "Size must be positive, got ${frame.width}x${frame.height}"
        else -> SheetLayout(tiles, tileWidth, frame.width, frame.height).let { layout ->
            "The contact sheet would be too large (${layout.width}x${layout.height} pixels). Use fewer or narrower tiles"
                .takeIf { layout.width * layout.height > MAX_SHEET_PIXELS }
        }
    }
}

@Serializable
enum class SheetPart {
    /** From the first frame of the transition into the beat to the last frame before the next one. */
    @SerialName("beat") Beat,

    /** From the last frame at rest before the beat to its own first frame at rest. */
    @SerialName("transition") Transition,
}

/** The grid of a contact sheet PNG. */
@Serializable
data class SheetInfo(
    val width: Int,
    val height: Int,
    val columns: Int,
    val rows: Int,
    val tiles: List<SheetTile>,
)

@Serializable
data class SheetTile(
    /** `[x, y, w, h]` of the frame in the sheet, in pixels, without its label. */
    val rect: List<Int>,
    val moment: CaptureMoment,
)

/** Where each tile goes. A label strip sits under each frame, so it never covers the slide. */
internal class SheetLayout(val tileCount: Int, val tileWidth: Int, frameWidth: Int, frameHeight: Int) {
    val columns: Int = ceil(sqrt(tileCount.toDouble())).toInt()
    val rows: Int = (tileCount + columns - 1) / columns
    val labelFontSize: Int = maxOf(MIN_LABEL_FONT_SIZE, tileWidth / 32)
    val labelHeight: Int = labelFontSize * 7 / 4

    // Long, so that an extreme frame shape cannot overflow before the size check.
    private val longTileHeight: Long = (tileWidth.toLong() * frameHeight / frameWidth).coerceAtLeast(1L)
    val width: Long = GAP + columns * (tileWidth + GAP).toLong()
    val height: Long = GAP + rows * (longTileHeight + labelHeight + GAP)
    val tileHeight: Int get() = longTileHeight.toInt()

    /** `[x, y, w, h]` of tile [index], without its label. */
    fun rect(index: Int): List<Int> = listOf(
        GAP + index % columns * (tileWidth + GAP),
        GAP + index / columns * (tileHeight + labelHeight + GAP),
        tileWidth,
        tileHeight,
    )
}

internal data class PlannedSheet(val fileName: String, val layout: SheetLayout, val frames: List<PlannedFrame>) {
    fun info(): SheetInfo = SheetInfo(
        width = layout.width.toInt(),
        height = layout.height.toInt(),
        columns = layout.columns,
        rows = layout.rows,
        tiles = frames.mapIndexed { i, frame -> SheetTile(layout.rect(i), frame.moment) },
    )
}

/** The deck times of a sheet's tiles, in order and without duplicates. */
internal object SheetTimes {
    fun around(momentMs: Int, spanMs: Int?, tiles: Int, totalMs: Int): List<Int> {
        require(momentMs <= totalMs) { "Deck time $momentMs ms is past the end of the deck ($totalMs ms)" }
        val span = (spanMs ?: DEFAULT_SPAN_MS).toLong()
        val from = momentMs - span / 2
        val times = spread(from.coerceAtLeast(0L).toInt(), (from + span).coerceAtMost(totalMs.toLong()).toInt(), tiles)
        if (momentMs in times) return times
        // The even steps can miss the moment itself, so the nearest tile shows it. The first and the last keep the range.
        val inner = 1 until times.lastIndex
        val nearest = (if (inner.isEmpty()) times.indices else inner).minBy { abs(times[it] - momentMs) }
        return times.mapIndexed { i, t -> if (i == nearest) momentMs else t }
    }

    /** Up to [count] evenly spaced times. The first is [fromMs] and the last is [toMs]. */
    fun spread(fromMs: Int, toMs: Int, count: Int): List<Int> {
        if (toMs <= fromMs) return listOf(fromMs)
        val length = toMs.toLong() - fromMs
        val steps = minOf(count.toLong() - 1, length)
        return List(steps.toInt() + 1) { i -> (fromMs + length * i / steps).toInt() }
    }
}

/** The label of a tile. It never holds slide text or notes. The ID comes last, so a long one is cut first. */
internal fun sheetLabel(moment: CaptureMoment): String {
    val beat = if (moment.phase == "transition") "into beat ${moment.beat}" else "beat ${moment.beat}"
    return "${moment.timeMs} ms · $beat · ${moment.slideId}"
}

/** Draws the tiles of one sheet. It keeps only the sheet's own pixels, never the frames. */
internal class ContactSheet(private val layout: SheetLayout) : AutoCloseable {
    private val surface = Surface.makeRasterN32Premul(layout.width.toInt(), layout.height.toInt())
        .apply { canvas.clear(SHEET_COLOR) }

    // The bundled font: a system font lookup without a name finds nothing on macOS.
    private val typeface = checkNotNull(ContactSheet::class.java.getResourceAsStream("/fonts/Inter-Regular.ttf")) { "The label font is missing" }
        .use { Data.makeFromBytes(it.readBytes()) }
        .use { FontMgr.default.makeFromData(it) }
    private val font = Font(typeface, layout.labelFontSize.toFloat())
    private val labelPaint = Paint().apply {
        color = LABEL_COLOR
        isAntiAlias = true
    }

    /** Scales a frame of RGBA bytes into tile [index] and writes [label] under it. */
    fun place(index: Int, rgba: ByteArray, frameWidth: Int, frameHeight: Int, label: String) {
        val (x, y, w, h) = layout.rect(index)
        val info = ImageInfo(frameWidth, frameHeight, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
        SkiaImage.makeRaster(info, rgba, frameWidth * 4).use { frame ->
            surface.canvas.drawImageRect(
                frame,
                Rect.makeWH(frameWidth.toFloat(), frameHeight.toFloat()),
                Rect.makeXYWH(x.toFloat(), y.toFloat(), w.toFloat(), h.toFloat()),
                // Mipmaps keep thin lines and small text visible in a much smaller tile.
                FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR),
                null,
                true,
            )
        }
        val baseline = y + h + layout.labelFontSize * 5 / 4
        surface.canvas.drawString(fit(label, w.toFloat()), x.toFloat(), baseline.toFloat(), font, labelPaint)
    }

    private fun fit(label: String, maxWidth: Float): String {
        if (font.measureTextWidth(label) <= maxWidth) return label
        var end = label.length
        while (end > 0 && font.measureTextWidth(label.take(end) + "…") > maxWidth) end--
        return label.take(end) + "…"
    }

    fun encodePng(): ByteArray = surface.makeImageSnapshot().use { image ->
        image.encodeToData(EncodedImageFormat.PNG)?.use { it.bytes } ?: error("Could not encode the contact sheet as PNG")
    }

    override fun close() {
        labelPaint.close()
        font.close()
        typeface?.close()
        surface.close()
    }
}
