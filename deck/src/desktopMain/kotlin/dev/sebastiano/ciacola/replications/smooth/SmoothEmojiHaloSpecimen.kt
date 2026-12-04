package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.SpecimenBuilder
import kotlin.math.hypot

const val SMOOTH_EMOJI_HALO_REF: String = "smooth.emojiHalo"

/**
 * One 🤩 of the halo, in 1920×1080 stage units: it rests centred on ([x], [y]) at [size] units tall,
 * [alpha] opaque and tilted [angle] degrees, and drifts in from beyond the stage edge along the ray
 * from the halo's centre through its resting spot.
 */
internal data class HaloEmoji(
    val x: Float,
    val y: Float,
    val size: Float,
    val alpha: Float,
    val angle: Float,
)

/**
 * The s23 halo around the "Done! Easy!" block (stage 690..1230 × 480..600): clear of the block and
 * of the faded sentence above it (y ≈ 320..410), listed in the order they arrive.
 */
internal val SMOOTH_EMOJI_HALO: List<HaloEmoji> = listOf(
    HaloEmoji(x = 545f, y = 545f, size = 140f, alpha = 0.40f, angle = -8f),
    HaloEmoji(x = 1385f, y = 530f, size = 170f, alpha = 0.34f, angle = 7f),
    HaloEmoji(x = 845f, y = 715f, size = 110f, alpha = 0.45f, angle = 5f),
    HaloEmoji(x = 1125f, y = 735f, size = 150f, alpha = 0.30f, angle = -6f),
    HaloEmoji(x = 400f, y = 760f, size = 210f, alpha = 0.24f, angle = 10f),
    HaloEmoji(x = 1560f, y = 745f, size = 190f, alpha = 0.27f, angle = -9f),
    HaloEmoji(x = 300f, y = 180f, size = 180f, alpha = 0.30f, angle = -12f),
    HaloEmoji(x = 960f, y = 185f, size = 125f, alpha = 0.40f, angle = 4f),
    HaloEmoji(x = 1615f, y = 175f, size = 215f, alpha = 0.22f, angle = 9f),
    HaloEmoji(x = 690f, y = 925f, size = 150f, alpha = 0.33f, angle = 6f),
    HaloEmoji(x = 1230f, y = 930f, size = 120f, alpha = 0.38f, angle = -5f),
)

private const val STAGE_W = 1920f
private const val STAGE_H = 1080f
private val HALO_CENTRE = Offset(960f, 540f)

/** Share of the `arrive` track each emoji spends travelling; the rest staggers their starts. */
private const val HALO_TRAVEL_SHARE = 0.62f

/** Extra tilt each emoji starts with, settling to its resting angle as it arrives. */
private const val HALO_ENTRY_SPIN = 24f

/** How far along its own journey (0..1) emoji [index] of [count] is at [track] (0..1) of the `arrive` track. */
internal fun haloProgress(track: Float, index: Int, count: Int): Float {
    val stagger = if (count > 1) (1f - HALO_TRAVEL_SHARE) / (count - 1) else 0f
    return ((track.coerceIn(0f, 1f) - index * stagger) / HALO_TRAVEL_SHARE).coerceIn(0f, 1f)
}

/**
 * Where [emoji] starts, in stage units: on the ray from the halo's centre through its resting spot,
 * far enough out that the whole glyph is beyond the stage edge.
 */
internal fun haloStart(emoji: HaloEmoji): Offset {
    var dx = emoji.x - HALO_CENTRE.x
    var dy = emoji.y - HALO_CENTRE.y
    val len = hypot(dx, dy).coerceAtLeast(1f)
    dx /= len
    dy /= len
    val margin = emoji.size
    // Distance along the ray to leave the stage (plus a glyph of margin) on either axis.
    val tx = when {
        dx > 0f -> (STAGE_W + margin - emoji.x) / dx
        dx < 0f -> (-margin - emoji.x) / dx
        else -> Float.MAX_VALUE
    }
    val ty = when {
        dy > 0f -> (STAGE_H + margin - emoji.y) / dy
        dy < 0f -> (-margin - emoji.y) / dy
        else -> Float.MAX_VALUE
    }
    val t = minOf(tx, ty)
    return Offset(emoji.x + dx * t, emoji.y + dy * t)
}

/**
 * A halo of semi-transparent 🤩 that drift in from beyond the stage edges and settle around a
 * block, one after another along the `arrive` track. Drawn as one specimen so the decorations stay
 * out of the text contrast checks meant for readable copy.
 */
internal fun SpecimenBuilder.registerEmojiHaloSpecimen() {
    val arrive = track(name = "arrive", beat = 0, durationMs = 1_800)

    content {
        val tokens = canvasTokens()
        val track = if (reducedMotion || purpose == RenderPurpose.Still) 1f else arrive().coerceIn(0f, 1f)
        val measurer = rememberTextMeasurer(cacheSize = 16)
        val ink = tokens.ink
        val styles = remember(ink) { HashMap<Float, TextStyle>() }
        Canvas(Modifier.fillMaxSize().then(stageInteractiveModifier())) {
            if (size.width <= 1f || size.height <= 1f) return@Canvas
            val scale = size.width / STAGE_W
            val count = SMOOTH_EMOJI_HALO.size
            for ((index, emoji) in SMOOTH_EMOJI_HALO.withIndex()) {
                val p = haloProgress(track, index, count)
                if (p <= 0f) continue
                val eased = easeOutCubic(p)
                val start = haloStart(emoji)
                val cx = (start.x + (emoji.x - start.x) * eased) * scale
                val cy = (start.y + (emoji.y - start.y) * eased) * scale
                // Fades in over the first half of the journey, so nothing appears at full strength.
                val fade = (p / 0.5f).coerceIn(0f, 1f)
                val alpha = emoji.alpha * fade * fade * (3f - 2f * fade)
                val spin = if (emoji.angle >= 0f) HALO_ENTRY_SPIN else -HALO_ENTRY_SPIN
                val angle = emoji.angle + spin * (1f - eased)
                // The text style is in sp: convert the glyph's stage size through the canvas density.
                val sizeSp = emoji.size * scale / (density * fontScale)
                val layout = measurer.measure(
                    text = "\uD83E\uDD29",
                    style = styles.getOrPut(sizeSp) { SmoothFonts.emojiStyle(sizeSp = sizeSp, color = ink) },
                )
                val w = layout.size.width.toFloat()
                val h = layout.size.height.toFloat()
                rotate(degrees = angle, pivot = Offset(cx, cy)) {
                    translate(left = cx - w / 2f, top = cy - h / 2f) {
                        drawText(layout, alpha = alpha)
                    }
                }
            }
        }
    }
}
