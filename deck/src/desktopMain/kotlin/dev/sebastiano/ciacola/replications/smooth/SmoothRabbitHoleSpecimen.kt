package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import dev.sebastiano.ciacola.document.SpecimenBuilder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

const val SMOOTH_RABBIT_HOLE_REF: String = "smooth.rabbitHole"

// Every coordinate below is in stage units (the 1920 x 1080 slide), in "world" space: the world
// is a tall column the camera slides down as `depth` goes from 0 to 1.
private const val STAGE_W: Float = 1920f
private const val STAGE_H: Float = 1080f

/** World y of the ground surface (where the old earth strip started). */
internal const val RABBIT_SURFACE_Y: Float = 880f

/** World y where the earth ends and the yellow chapter colour begins; the camera top at depth 1. */
internal const val RABBIT_BOTTOM_Y: Float = 3400f

/** Height of the scalloped bottom edge of the earth, drawn above [RABBIT_BOTTOM_Y]. */
private const val EDGE_AMPLITUDE: Float = 70f

private const val BURROW_WIDTH: Float = 270f
private const val BURROW_RIM: Float = 14f
private const val BURROW_ENTRY_X: Float = 1290f
private const val BURROW_SWING: Float = 330f

/** Scroll factors: < 1 is further from the camera, > 1 is closer. */
private const val FAR_FACTOR: Float = 0.72f
private const val NEAR_FACTOR: Float = 1.45f
private const val QUESTION_FACTOR: Float = 1.45f

private const val RABBIT_SP: Float = 200f
private const val RABBIT_REST_X: Float = 960f
private const val RABBIT_REST_Y: Float = 676f

/** Share of the descent the rabbit spends hopping from its rest spot into the hole. */
private const val HOP_END: Float = 0.18f

// Camera timing, as shares of the descent: it eases in while the rabbit lands, cruises through the
// ground, and eases out as the yellow arrives. Drive `depth` with a linear curve: the easing is here.
private const val CAMERA_START: Float = 0.12f
private const val CRUISE_START: Float = 0.30f
private const val CRUISE_END: Float = 0.78f

/** When the rabbit stops leading the camera and dives off the bottom of the frame. */
private const val RABBIT_DIVE_START: Float = 0.47f
private const val RABBIT_DIVE_SPAN: Float = 0.18f

/** Screen y the rabbit settles at while the camera follows it down. */
private const val RABBIT_RIDE_Y: Float = 600f

private const val HEADLINE: String = "DOWN THE\nRABBIT HOLE"
private const val QUESTION: String = "How does text even get to the screen?"

private val EARTH: Color = SmoothPalette.OliveInk
private val TUNNEL: Color = SmoothPalette.OliveSlate

/** Centre x of the burrow at world [y] (a gentle double-harmonic wiggle from the entry to centre stage). */
internal fun rabbitBurrowX(y: Float): Float {
    val t = ((y - RABBIT_SURFACE_Y) / (RABBIT_BOTTOM_Y - RABBIT_SURFACE_Y)).coerceIn(0f, 1f)
    val base = STAGE_W / 2f + (BURROW_ENTRY_X - STAGE_W / 2f) * cos(2f * PI.toFloat() * 1.25f * t)
    val wobble = 80f * sin(2f * PI.toFloat() * 3f * t) * sin(PI.toFloat() * t)
    return base + wobble
}

/** Slope dx/dy of the burrow at world [y]. */
private fun burrowSlope(y: Float): Float = (rabbitBurrowX(y + 4f) - rabbitBurrowX(y - 4f)) / 8f

/** Integral of a smoothstep ramp over `0..s` (the distance covered while easing in, per unit time). */
private fun easeInArea(s: Float): Float = s * s * s - s * s * s * s / 2f

/**
 * Camera top (world y) at [depth]: still until [CAMERA_START], then a smoothstep velocity ramp up to
 * a cruise, and a mirrored ramp down to rest at [RABBIT_BOTTOM_Y] (continuous speed throughout).
 */
internal fun rabbitCameraY(depth: Float): Float {
    val t = depth.coerceIn(0f, 1f)
    val rampIn = CRUISE_START - CAMERA_START
    val rampOut = 1f - CRUISE_END
    val total = rampIn / 2f + (CRUISE_END - CRUISE_START) + rampOut / 2f
    val distance = when {
        t <= CAMERA_START -> 0f
        t < CRUISE_START -> rampIn * easeInArea((t - CAMERA_START) / rampIn)
        t < CRUISE_END -> rampIn / 2f + (t - CRUISE_START)
        else -> {
            val s = (t - CRUISE_END) / rampOut
            rampIn / 2f + (CRUISE_END - CRUISE_START) + rampOut * (s - easeInArea(s))
        }
    }
    return RABBIT_BOTTOM_Y * distance / total
}

/** World y of the rabbit's centre as it sits in the mouth of the burrow. */
private const val RABBIT_ENTRY_Y: Float = RABBIT_SURFACE_Y + 70f

/** World position and tilt (degrees) of the rabbit at [depth], written into [out] as x, y, degrees. */
internal fun rabbitPose(depth: Float, out: FloatArray) {
    if (depth < HOP_END) {
        // One big hop: up and over to the hole, then a dive into it.
        val t = easeInOutCubic(depth / HOP_END)
        val x = RABBIT_REST_X + (rabbitBurrowX(RABBIT_ENTRY_Y) - RABBIT_REST_X) * t
        val arc = 4f * t * (1f - t)
        val y = RABBIT_REST_Y + (RABBIT_ENTRY_Y - RABBIT_REST_Y) * t - 230f * arc
        out[0] = x
        out[1] = y
        out[2] = 24f * sin(PI.toFloat() * t)
        return
    }
    // In the burrow: drift from the mouth to a fixed spot on screen while the camera follows, then
    // dive ahead of the camera and out of the frame.
    val cam = rabbitCameraY(depth)
    val lead = (RABBIT_ENTRY_Y - RABBIT_RIDE_Y) * (1f - smoothstep(HOP_END, 0.42f, depth))
    val dive = easeInCubic((depth - RABBIT_DIVE_START) / RABBIT_DIVE_SPAN) * 1600f
    val y = cam + RABBIT_RIDE_Y + lead + dive
    out[0] = rabbitBurrowX(y)
    out[1] = y
    val settle = smoothstep(HOP_END, HOP_END + 0.06f, depth)
    out[2] = (-atan(burrowSlope(y)) * 180f / PI.toFloat()).coerceIn(-32f, 32f) * settle
}

private fun easeInCubic(t: Float): Float {
    val c = t.coerceIn(0f, 1f)
    return c * c * c
}

/** One buried typographic curiosity. */
internal class RabbitFossil(
    val glyph: String,
    val layout: TextLayoutResult,
    val x: Float,
    val y: Float,
    val radius: Float,
    val degrees: Float,
)

/** The glyphs buried in the ground, with the font family that covers each one. */
private enum class FossilFont { Editorial, Mono, Sans }

private class FossilGlyph(val text: String, val font: FossilFont)

private val NEAR_GLYPHS: List<FossilGlyph> = listOf(
    FossilGlyph("\u203D", FossilFont.Mono), // interrobang
    FossilGlyph("\uFB01", FossilFont.Editorial), // fi ligature
    FossilGlyph("&", FossilFont.Editorial),
    FossilGlyph("\u00B6", FossilFont.Editorial), // pilcrow
    FossilGlyph("\uFB02", FossilFont.Editorial), // fl ligature
    FossilGlyph("\u00A7", FossilFont.Editorial), // section sign
    FossilGlyph("\u2042", FossilFont.Sans), // asterism
    FossilGlyph("\u2020", FossilFont.Editorial), // dagger
    FossilGlyph("\u00DF", FossilFont.Editorial), // sharp s
    FossilGlyph("\uFB03", FossilFont.Editorial), // ffi ligature
    FossilGlyph("@", FossilFont.Editorial),
    FossilGlyph("\u00C6", FossilFont.Editorial),
    FossilGlyph("\u2116", FossilFont.Editorial), // numero
    FossilGlyph("\u2021", FossilFont.Editorial), // double dagger
    FossilGlyph("\u0152", FossilFont.Editorial),
    FossilGlyph("\u2114", FossilFont.Sans), // lb bar symbol
    FossilGlyph("\u00AB \u00BB", FossilFont.Editorial),
    FossilGlyph("\u2026", FossilFont.Editorial),
    FossilGlyph("\u203D", FossilFont.Mono),
    FossilGlyph("&", FossilFont.Editorial),
    FossilGlyph("\uFB01", FossilFont.Editorial),
    FossilGlyph("\u00B6", FossilFont.Editorial),
)

private val CLOSE_GLYPHS: List<FossilGlyph> = listOf(
    FossilGlyph("&", FossilFont.Editorial),
    FossilGlyph("\u203D", FossilFont.Mono),
    FossilGlyph("\u00A7", FossilFont.Editorial),
    FossilGlyph("\uFB02", FossilFont.Editorial),
    FossilGlyph("\u2042", FossilFont.Sans),
    FossilGlyph("\u00B6", FossilFont.Editorial),
)

private val DUST_GLYPHS: String = "&\u00B6\u00A7\u2020\u2021\u00DF\u00C6\u0152\u2116@\u00AB\u00BB\u2026"

private fun fossilStyle(font: FossilFont, sizeSp: Float, color: Color): TextStyle = when (font) {
    FossilFont.Editorial -> SmoothFonts.editorialStyle(sizeSp, FontWeight.Medium, italic = false, color = color)
    FossilFont.Mono -> SmoothFonts.monoStyle(sizeSp, FontWeight.Bold, color = color)
    FossilFont.Sans -> SmoothFonts.googleSansStyle(sizeSp, FontWeight.Medium, color = color)
}

/** Text is measured at density 1 so one sp is one stage unit, matching the deck's text nodes. */
private val UNIT_DENSITY: Density = Density(1f, 1f)

private fun TextMeasurer.measureUnits(text: String, style: TextStyle, width: Int? = null): TextLayoutResult =
    measure(
        text = AnnotatedString(text),
        style = style,
        constraints = if (width != null) Constraints.fixedWidth(width) else Constraints(),
        density = UNIT_DENSITY,
    )

/** Clearance from a fossil centred at ([x], [y]) with [radius] to the burrow wall (negative = inside). */
internal fun burrowClearance(x: Float, y: Float, radius: Float): Float {
    var best = Float.MAX_VALUE
    var sy = y - radius - BURROW_WIDTH
    while (sy <= y + radius + BURROW_WIDTH) {
        val d = hypot(x - rabbitBurrowX(sy), y - sy)
        if (d < best) best = d
        sy += 6f
    }
    return best - BURROW_WIDTH / 2f - BURROW_RIM - radius
}

/** Glyph palette: muted olive, pale ink, and yellow for the rare highlight (no red: nothing is broken). */
private fun fossilColor(index: Int): Color = when (index % 5) {
    0 -> SmoothPalette.BananaCream
    1, 3 -> SmoothPalette.DustyOlive
    else -> SmoothPalette.GhostWhite.copy(alpha = 0.62f)
}

/**
 * Places the near-layer fossils (scroll factor 1, locked to the burrow) with a fixed seed: rejection
 * sampling keeps them clear of the burrow, of each other, and of the close-layer side margins.
 */
internal fun placeRabbitFossils(measurer: TextMeasurer, seed: Int = 1865): List<RabbitFossil> {
    val random = Random(seed)
    val placed = ArrayList<RabbitFossil>()
    val top = RABBIT_SURFACE_Y + 150f
    val bottom = RABBIT_BOTTOM_Y - EDGE_AMPLITUDE - 130f
    for ((index, glyph) in NEAR_GLYPHS.withIndex()) {
        val sizeSp = 84f + random.nextFloat() * 96f
        val color = fossilColor(index)
        val layout = measurer.measureUnits(glyph.text, fossilStyle(glyph.font, sizeSp, color))
        val radius = hypot(layout.size.width.toFloat(), layout.size.height.toFloat() * 0.8f) / 2f
        // Spread the glyphs down the column: each one gets its own band of the ground.
        val bandH = (bottom - top) / NEAR_GLYPHS.size
        var tries = 0
        while (tries < 400) {
            tries++
            val spread = if (tries < 200) 1f else 3f
            val cy = (top + bandH * (index + 0.5f) + (random.nextFloat() - 0.5f) * bandH * spread)
                .coerceIn(top + radius, bottom - radius)
            val cx = 300f + radius + random.nextFloat() * (STAGE_W - 600f - 2f * radius)
            if (burrowClearance(cx, cy, radius) < 36f) continue
            if (placed.any { hypot(it.x - cx, it.y - cy) < it.radius + radius + 40f }) continue
            placed += RabbitFossil(glyph.text, layout, cx, cy, radius, (random.nextFloat() - 0.5f) * 70f)
            break
        }
    }
    return placed
}

/** Close-layer glyphs: big, cropped at the stage edges, where the burrow never reaches. */
private fun placeCloseFossils(measurer: TextMeasurer, seed: Int = 1876): List<RabbitFossil> {
    val random = Random(seed)
    val result = ArrayList<RabbitFossil>()
    // Close glyphs scroll faster, so their world y is spread over the wider range they sweep past.
    val firstY = RABBIT_SURFACE_Y * NEAR_FACTOR + 420f
    val step = (RABBIT_BOTTOM_Y * NEAR_FACTOR - 900f - firstY) / (CLOSE_GLYPHS.size - 1)
    for ((index, glyph) in CLOSE_GLYPHS.withIndex()) {
        val sizeSp = 230f + random.nextFloat() * 90f
        val color = if (index % 3 == 0) SmoothPalette.DustyOlive else SmoothPalette.GhostWhite.copy(alpha = 0.34f)
        val layout = measurer.measureUnits(glyph.text, fossilStyle(glyph.font, sizeSp, color))
        val left = index % 2 == 0
        val cx = if (left) 60f + random.nextFloat() * 70f else STAGE_W - 60f - random.nextFloat() * 70f
        val cy = firstY + step * index + (random.nextFloat() - 0.5f) * step * 0.4f
        val degrees = (if (left) -1f else 1f) * (10f + random.nextFloat() * 22f)
        result += RabbitFossil(glyph.text, layout, cx, cy, 0f, degrees)
    }
    return result
}

/** Far-layer dust: small, faint glyphs that drift by slower than the burrow. */
private fun placeDust(measurer: TextMeasurer, seed: Int = 1891): List<RabbitFossil> {
    val random = Random(seed)
    val result = ArrayList<RabbitFossil>()
    val color = SmoothPalette.DustyOlive.copy(alpha = 0.26f)
    val layouts = HashMap<Char, TextLayoutResult>()
    val top = RABBIT_SURFACE_Y * FAR_FACTOR + 60f
    val bottom = RABBIT_BOTTOM_Y * FAR_FACTOR + STAGE_H
    val columns = 9
    val rows = 16
    for (row in 0 until rows) {
        for (col in 0 until columns) {
            if (random.nextFloat() < 0.35f) continue
            val ch = DUST_GLYPHS[random.nextInt(DUST_GLYPHS.length)]
            val layout = layouts.getOrPut(ch) {
                measurer.measureUnits(ch.toString(), fossilStyle(FossilFont.Editorial, 44f, color))
            }
            val cx = (col + 0.2f + random.nextFloat() * 0.6f) * STAGE_W / columns
            val cy = top + (row + random.nextFloat()) * (bottom - top) / rows
            result += RabbitFossil(ch.toString(), layout, cx, cy, 0f, (random.nextFloat() - 0.5f) * 90f)
        }
    }
    return result
}

/** Strata: horizontal tint bands with wavy tops, in far-layer world space. */
private fun buildStrata(): List<Pair<Path, Color>> {
    val tints = floatArrayOf(0.26f, 0.08f, 0.34f, 0.14f, 0.28f, 0.06f, 0.22f, 0.1f)
    val top = RABBIT_SURFACE_Y * FAR_FACTOR + 120f
    val bandH = 330f
    return tints.mapIndexed { i, tint ->
        val y0 = top + i * bandH * 1.1f
        val path = Path().apply {
            moveTo(0f, y0)
            var x = 0f
            while (x <= STAGE_W) {
                lineTo(x, y0 + 26f * sin(x / 210f + i * 1.7f) + 12f * sin(x / 77f + i))
                x += 24f
            }
            lineTo(STAGE_W, y0 + bandH)
            x = STAGE_W
            while (x >= 0f) {
                lineTo(x, y0 + bandH + 20f * sin(x / 190f + i * 2.3f))
                x -= 24f
            }
            close()
        }
        path to lerp(EARTH, SmoothPalette.OliveSlate, tint)
    }
}

private fun buildBurrow(): Path = Path().apply {
    var y = RABBIT_SURFACE_Y - 30f
    moveTo(rabbitBurrowX(y), y)
    while (y < RABBIT_BOTTOM_Y + 200f) {
        y += 8f
        lineTo(rabbitBurrowX(y), y)
    }
}

/** Earth body with a scalloped bottom edge that dips no lower than [RABBIT_BOTTOM_Y]. */
private fun buildEarth(): Path = Path().apply {
    moveTo(0f, RABBIT_SURFACE_Y)
    lineTo(STAGE_W, RABBIT_SURFACE_Y)
    var x = STAGE_W
    while (x >= 0f) {
        val wave = 0.5f + 0.5f * cos(x / STAGE_W * 2f * PI.toFloat() * 4.5f)
        lineTo(x, RABBIT_BOTTOM_Y - EDGE_AMPLITUDE * wave)
        x -= 16f
    }
    close()
}

private class RabbitHoleScene(measurer: TextMeasurer) {
    val headline: TextLayoutResult = measurer.measureUnits(
        HEADLINE,
        SmoothFonts.displayStyle(
            sizeSp = 155f,
            weight = FontWeight.Black,
            color = SmoothPalette.BananaCream,
            lineHeightSp = 172f,
            textAlign = TextAlign.Center,
        ),
        width = 1664,
    )
    val question: TextLayoutResult = measurer.measureUnits(
        QUESTION,
        SmoothFonts.bodyStyle(sizeSp = 85f, weight = FontWeight.Bold, color = SmoothPalette.OliveInk, lineHeightSp = 104f),
        width = 1522,
    )
    val rabbit: TextLayoutResult = measurer.measureUnits(
        "\uD83D\uDC30",
        SmoothFonts.emojiStyle(RABBIT_SP, color = SmoothPalette.GhostWhite),
    )
    val earth: Path = buildEarth()
    val burrow: Path = buildBurrow()
    val strata: List<Pair<Path, Color>> = buildStrata()
    val fossils: List<RabbitFossil> = placeRabbitFossils(measurer)
    val close: List<RabbitFossil> = placeCloseFossils(measurer)
    val dust: List<RabbitFossil> = placeDust(measurer)
    val rimStroke = Stroke(width = BURROW_WIDTH + 2f * BURROW_RIM, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val tunnelStroke = Stroke(width = BURROW_WIDTH, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val pose = FloatArray(3)
}

/**
 * `s12` · "Down the rabbit hole": one `depth` param (0..1, animated by a `change` build) slides the
 * camera down a tall world. The headline sits in the sky, the rabbit hops into a burrow that winds
 * through strata full of buried typographic curiosities (ligatures, interrobangs, pilcrows, daggers),
 * then the earth gives way to the yellow of `s13` with its question rising in faster than the
 * ground, as if closer to the camera. At depth 1 the frame matches `s13` exactly.
 */
internal fun SpecimenBuilder.registerRabbitHoleSpecimen() {
    val depthParam = float(name = "depth", default = 0f, range = 0f..1f, label = "Descent Depth")

    content {
        val raw = depthParam().coerceIn(0f, 1f)
        val depth = if (reducedMotion) (if (raw < 0.5f) 0f else 1f) else raw
        val measurer = rememberTextMeasurer(cacheSize = 8)
        val scene = remember(measurer) { RabbitHoleScene(measurer) }

        ProvideSurfaceBackground(TUNNEL) {
            Canvas(modifier = Modifier.fillMaxSize().clipToBounds()) {
                if (size.width <= 1f || size.height <= 1f) return@Canvas
                val unit = size.width / STAGE_W
                scale(unit, unit, pivot = Offset.Zero) {
                    drawRabbitHole(scene, depth)
                }
            }
        }
    }
}

private fun DrawScope.drawRabbitHole(scene: RabbitHoleScene, depth: Float) {
    val cam = rabbitCameraY(depth)
    drawRect(TUNNEL, topLeft = Offset.Zero, size = Size(STAGE_W, STAGE_H))

    val earthTop = RABBIT_SURFACE_Y - cam
    val earthBottom = RABBIT_BOTTOM_Y - cam
    translate(top = -cam) {
        if (cam < STAGE_H) drawText(scene.headline, topLeft = Offset(128f, 150f))
        // The yellow of s13 waits below the earth's scalloped edge; it fills the frame at depth 1.
        if (earthBottom - EDGE_AMPLITUDE < STAGE_H) {
            drawRect(
                SmoothPalette.BananaCream,
                topLeft = Offset(0f, RABBIT_BOTTOM_Y - EDGE_AMPLITUDE),
                size = Size(STAGE_W, STAGE_H + EDGE_AMPLITUDE),
            )
        }
        drawPath(scene.earth, EARTH)
    }

    // Far layer: strata and dust drift by slower, clipped to the ground.
    val groundVisible = earthBottom > 0f && earthTop < STAGE_H
    if (groundVisible) {
        translate(top = -cam) {
            clipPath(scene.earth) {
                translate(top = cam - cam * FAR_FACTOR) {
                    for ((path, color) in scene.strata) drawPath(path, color)
                    drawFossils(scene.dust, cam * FAR_FACTOR)
                }
            }
        }
    }

    translate(top = -cam) {
        drawRect(SmoothPalette.DustyOlive, topLeft = Offset(0f, RABBIT_SURFACE_Y - 4f), size = Size(STAGE_W, 10f))
        // The burrow, cut through the surface and ending at the earth's edge (the tunnel is air: sky colour).
        clipPath(scene.earth) {
            drawPath(scene.burrow, SmoothPalette.DustyOlive, style = scene.rimStroke)
            drawPath(scene.burrow, TUNNEL, style = scene.tunnelStroke)
        }
        drawFossils(scene.fossils, cam)

        rabbitPose(depth, scene.pose)
        val rabbit = scene.rabbit
        val rx = scene.pose[0]
        val ry = scene.pose[1]
        if (ry - cam < STAGE_H + rabbit.size.height) {
            rotate(scene.pose[2], pivot = Offset(rx, ry)) {
                drawText(rabbit, topLeft = Offset(rx - rabbit.size.width / 2f, ry - rabbit.size.height / 2f))
            }
        }
    }

    // Close layer: big glyphs at the stage edges, faster than the ground.
    if (groundVisible) {
        translate(top = -cam) {
            clipPath(scene.earth) {
                translate(top = cam - cam * NEAR_FACTOR) { drawFossils(scene.close, cam * NEAR_FACTOR) }
            }
        }
    }

    // The s13 question, closer to the camera than the ground: it rises faster and lands last.
    val questionY = QUESTION_TOP + (RABBIT_BOTTOM_Y - cam) * QUESTION_FACTOR
    if (questionY < STAGE_H) drawText(scene.question, topLeft = Offset(202f, questionY))
}

/** Top of the question layout at rest, matching the `s13:question` text node. */
private const val QUESTION_TOP: Float = 485f

private fun DrawScope.drawFossils(fossils: List<RabbitFossil>, viewTop: Float) {
    for (i in fossils.indices) {
        val f = fossils[i]
        val w = f.layout.size.width
        val h = f.layout.size.height
        val reach = maxOf(w, h).toFloat()
        if (f.y + reach < viewTop || f.y - reach > viewTop + STAGE_H) continue
        rotate(f.degrees, pivot = Offset(f.x, f.y)) {
            drawText(f.layout, topLeft = Offset(f.x - w / 2f, f.y - h / 2f))
        }
    }
}

/** Whether every fossil keeps clear of the burrow wall and stays legibly upright. */
internal fun rabbitFossilsClearOfBurrow(fossils: List<RabbitFossil>): Boolean =
    fossils.all { burrowClearance(it.x, it.y, it.radius) >= 0f && abs(it.degrees) <= 35f }
