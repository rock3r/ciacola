package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.SpecimenBuilder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

// ---------------------------------------------------------------------------------------------
// s40 · smooth.tokensEcho
// ---------------------------------------------------------------------------------------------

const val SMOOTH_TOKENS_ECHO_REF: String = "smooth.tokensEcho"

/*
 * "I have tokens. / I will not be defeated." on its own, centred, with "tokens" set directly above
 * "defeated". The `intro` track pops the words in one at a time. The `erupt` track plays the whole
 * defiance in one go: a weight wave with a glint runs through "tokens", it holds and starts to
 * shake, then bursts into a vertical colorama echo that shoves "defeated" off the bottom of the
 * stage; everything falls away, and the attempt counter grinds up from below, front and centre,
 * landing with a thonk and a puff of dust before it ka-clonks from the old value to the new one.
 *
 * Everything is in stage units (the node is the 1920 × 1080 stage) and is a pure function of the
 * two track progresses, so stills, scrubbing and export always agree.
 */

private const val STAGE_W = 1920f
private const val STAGE_H = 1080f
private const val TEXT_SIZE = 120f
private const val LINE_HEIGHT = 156f

private val LINE_ONE = listOf("I", "have", "tokens.")
private val LINE_TWO = listOf("I", "will", "not", "be", "defeated.")
private const val TOKENS_WORD = 2
private const val DEFEATED_WORD = 4

internal const val TOKENS_ECHO_INTRO_MS: Int = 1_300
internal const val TOKENS_ECHO_ERUPT_MS: Int = 5_400

private const val PI_F = PI.toFloat()

// Erupt choreography, in seconds from the start of the track.
private const val WAVE_END = 1.0f
private const val SHAKE_START = 1.0f
private const val BURST_AT = 1.4f
private const val PUSH_SECONDS = 0.75f
private const val PUSH_DISTANCE = 900f
private const val FALL_AT = 2.3f
private const val RISE_AT = 3.25f
private const val LAND_AT = 4.05f
private const val GRAVITY = 4200f

/** Counter pill height: the bottom-dock pill is 94 units tall, this one is front and centre. */
private const val COUNTER_H = 220f

private fun clamp01(v: Float) = v.coerceIn(0f, 1f)

private fun easeOutBack(t: Float, overshoot: Float = 2.2f): Float {
    val x = clamp01(t) - 1f
    return 1f + (overshoot + 1f) * x * x * x + overshoot * x * x
}

/** A stable pseudo-random number in `0..1` for [i] and [salt]. */
private fun hash01(i: Int, salt: Int): Float {
    var h = i * 374761393 + salt * 668265263
    h = (h xor (h ushr 13)) * 1274126177
    h = h xor (h ushr 16)
    return (h and 0xFFFFFF) / 16777215f
}

/** Measured words (in canvas px) for one canvas size, re-measured only when the size changes. */
private class TokensEchoLayout(
    val unit: Float,
    val words: List<TextLayoutResult>,
    val wordX: FloatArray,
    val wordTop: FloatArray,
    /** The letters of "tokens." with their x offsets inside the word. */
    val tokenLetters: List<TextLayoutResult>,
    val tokenLetterX: FloatArray,
    val tokensCore: Float,
)

private fun measureTokensEcho(measurer: TextMeasurer, density: Density, widthPx: Float, ink: Color): TokensEchoLayout {
    val unit = widthPx / STAGE_W
    val toSp = 1f / (density.density * density.fontScale)
    val style = SmoothFonts.editorialStyle(
        sizeSp = TEXT_SIZE * unit * toSp,
        weight = FontWeight.SemiBold,
        italic = true,
        color = ink,
        lineHeightSp = LINE_HEIGHT * unit * toSp,
    )
    fun m(s: String) = measurer.measure(s, style)
    val space = (m("I I").size.width - 2 * m("I").size.width).toFloat()
    val one = LINE_ONE.map(::m)
    val two = LINE_TWO.map(::m)
    fun starts(ws: List<TextLayoutResult>): FloatArray {
        val xs = FloatArray(ws.size)
        var x = 0f
        for (i in ws.indices) {
            xs[i] = x
            x += ws[i].size.width + space
        }
        return xs
    }
    val oneX = starts(one)
    val twoX = starts(two)
    // "tokens" sits right above "defeated": their letters (without the full stops) share a centre.
    val tokensCenter = oneX[TOKENS_WORD] + m("tokens").size.width / 2f
    val defeatedCenter = twoX[DEFEATED_WORD] + m("defeated").size.width / 2f
    val shift = defeatedCenter - tokensCenter
    val oneEnd = oneX.last() + one.last().size.width
    val twoEnd = twoX.last() + two.last().size.width
    val left = min(shift, 0f)
    val right = max(shift + oneEnd, twoEnd)
    val origin = (widthPx - (right - left)) / 2f - left
    val top = (STAGE_H * unit - 2f * LINE_HEIGHT * unit) / 2f
    val words = one + two
    val wordX = FloatArray(words.size) { i -> origin + if (i < one.size) shift + oneX[i] else twoX[i - one.size] }
    val wordTop = FloatArray(words.size) { i -> top + if (i < one.size) 0f else LINE_HEIGHT * unit }
    val tokens = one[TOKENS_WORD]
    val text = LINE_ONE[TOKENS_WORD]
    val letters = text.map { m(it.toString()) }
    val letterX = FloatArray(text.length) { i -> tokens.getHorizontalPosition(i, usePrimaryDirection = true) }
    return TokensEchoLayout(unit, words, wordX, wordTop, letters, letterX, m("tokens").size.width.toFloat())
}

/** Per-word pose for the falling and the push. */
private class WordPose {
    var dx = 0f
    var dy = 0f
    var rotation = 0f
    var scale = 1f
    var alpha = 1f
}

private fun DrawScope.drawWord(layout: TextLayoutResult, x: Float, y: Float, pose: WordPose) {
    if (pose.alpha <= 0f || pose.scale <= 0f) return
    val w = layout.size.width.toFloat()
    val h = layout.size.height.toFloat()
    withTransform({
        translate(x + pose.dx, y + pose.dy)
        rotate(pose.rotation, Offset(w / 2f, h / 2f))
        scale(pose.scale, pose.scale, Offset(w / 2f, h * 0.62f))
    }) {
        drawText(layout, alpha = pose.alpha)
    }
}

/** Pop-in for the word [index] at intro [seconds]: scale and alpha. */
private fun introPose(index: Int, seconds: Float, pose: WordPose) {
    val t = clamp01((seconds - 0.12f * index) / 0.38f)
    pose.scale = 0.55f + 0.45f * easeOutBack(t)
    pose.alpha = clamp01(t * 2.5f)
}

/** Free fall for the piece [index] that lets go at [start] (seconds), tipping a little as it drops. */
private fun fallPose(index: Int, seconds: Float, start: Float, pose: WordPose) {
    val t = seconds - start
    if (t <= 0f) return
    val hop = -140f * (0.6f + 0.8f * hash01(index, 3))
    pose.dy += hop * t + 0.5f * GRAVITY * t * t
    pose.dx += (hash01(index, 5) - 0.5f) * 160f * t
    pose.rotation += (hash01(index, 7) - 0.5f) * 70f * t
}

/** The colorama echo front's distance below "tokens" (stage units) at erupt [seconds]. */
private fun echoFront(seconds: Float): Float {
    val u = (seconds - BURST_AT) / PUSH_SECONDS
    return if (u <= 0f) 0f else PUSH_DISTANCE * u * u
}

/** The counter's vertical offset from its resting centre (stage units, + is down) while it rises. */
private fun counterRise(seconds: Float): Float {
    val u = clamp01((seconds - RISE_AT) / (LAND_AT - RISE_AT))
    // A heavy grind that is still moving when it lands, so the stop reads as a thonk.
    val eased = 1f - (1f - u) * (1f - u)
    return (1f - eased) * (STAGE_H / 2f + COUNTER_H)
}

internal fun SpecimenBuilder.registerTokensEchoSpecimen() {
    val intro = track(name = "intro", beat = 0, durationMs = TOKENS_ECHO_INTRO_MS, curve = Curve.Preset("linear"))
    val erupt = track(name = "erupt", beat = 1, durationMs = TOKENS_ECHO_ERUPT_MS, curve = Curve.Preset("linear"))
    val fromText = string(name = "fromText", default = "#8", label = "Old Value")
    val text = string(name = "text", default = "#8b", label = "New Value")
    content {
        val tokens = canvasTokens()
        val measurer = rememberTextMeasurer(cacheSize = 24)
        val counterMeasurer = rememberTextMeasurer(cacheSize = 16)
        val density = LocalDensity.current
        val cache = remember { arrayOfNulls<TokensEchoLayout>(1) }
        val poses = remember { Array(LINE_ONE.size + LINE_TWO.size) { WordPose() } }
        val letterPose = remember { WordPose() }
        val introT = intro().coerceIn(0f, 1f)
        val eruptT = erupt().coerceIn(0f, 1f)
        val oldValue = fromText()
        val newValue = text()
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (size.width <= 1f || size.height <= 1f) return@Canvas
            val layout = cache[0]?.takeIf { it.unit == size.width / STAGE_W }
                ?: measureTokensEcho(measurer, density, size.width, tokens.ink).also { cache[0] = it }
            val u = layout.unit
            val introS = if (reducedMotion) 10f else introT * TOKENS_ECHO_INTRO_MS / 1000f
            val s = when {
                eruptT <= 0f -> 0f
                reducedMotion -> TOKENS_ECHO_ERUPT_MS / 1000f
                else -> eruptT * TOKENS_ECHO_ERUPT_MS / 1000f
            }
            if (introT <= 0f && eruptT <= 0f) return@Canvas

            val tokensIndex = TOKENS_WORD
            val defeatedIndex = LINE_ONE.size + DEFEATED_WORD
            val front = echoFront(s) * u
            // Pose every word: intro pop, the push on "defeated", then the fall.
            for (i in poses.indices) {
                val p = poses[i]
                p.dx = 0f; p.dy = 0f; p.rotation = 0f; p.scale = 1f; p.alpha = 1f
                introPose(i, introS, p)
                if (i == defeatedIndex) {
                    // Rides on the echo front once the front reaches it, and leaves for good.
                    val gap = layout.wordTop[i] - layout.wordTop[tokensIndex]
                    p.dy = max(0f, front + LINE_HEIGHT * u * 0.55f - gap)
                    p.rotation = (p.dy / (STAGE_H * u)) * 6f
                } else if (i != tokensIndex) {
                    fallPose(i, s, FALL_AT + 0.07f * ((i * 3) % poses.size), p)
                    p.dy *= u
                    p.dx *= u
                }
            }

            // The rest of the words, then "defeated", sit under the echo.
            for (i in poses.indices) {
                if (i == tokensIndex) continue
                if (poses[i].dy > size.height + 400f * u) continue
                drawWord(layout.words[i], layout.wordX[i], layout.wordTop[i], poses[i])
            }
            drawTokens(layout, s, introS, tokens.ink, poses[tokensIndex], letterPose)
            drawCounter(counterMeasurer, density, s, u, oldValue, newValue, SmoothPalette.DustyOlive)
        }
    }
}

/** "tokens.": the weight wave and glint, the shake, the colorama echo, and its fall. */
private fun DrawScope.drawTokens(
    layout: TokensEchoLayout,
    s: Float,
    introS: Float,
    ink: Color,
    pose: WordPose,
    letterPose: WordPose,
) {
    val u = layout.unit
    val word = layout.words[TOKENS_WORD]
    val x0 = layout.wordX[TOKENS_WORD]
    val y0 = layout.wordTop[TOKENS_WORD]
    val fontPx = TEXT_SIZE * u

    // Shake: starts during the hold and builds until the burst; a small kick at the burst itself.
    val shakeAmp = 7f * u * clamp01((s - SHAKE_START) / (BURST_AT - SHAKE_START)) * (if (s < BURST_AT + 0.05f) 1f else 0f)
    var dx = shakeAmp * sin(2f * PI_F * 23f * s) + shakeAmp * 0.5f * sin(2f * PI_F * 37f * s + 1.3f)
    var dy = shakeAmp * 0.6f * sin(2f * PI_F * 29f * s + 0.7f)
    val burstT = s - BURST_AT
    val kick = if (burstT > 0f) 0.14f * exp(-9f * burstT) * cos(2f * PI_F * 3f * burstT) else 0f
    // The fall takes the word and its whole echo with it.
    fallPose(TOKENS_WORD, s, FALL_AT + 0.1f, letterPose.also { it.dx = 0f; it.dy = 0f; it.rotation = 0f })
    dx += letterPose.dx * u
    dy += letterPose.dy * u
    val fallRotation = letterPose.rotation
    if (dy > size.height + 400f * u + echoFront(s) * u) return

    val w = word.size.width.toFloat()
    val h = word.size.height.toFloat()
    val pivot = Offset(w / 2f, h * 0.62f)
    withTransform({
        translate(x0 + dx, y0 + dy)
        rotate(fallRotation, pivot)
        scale(pose.scale * (1f + kick), pose.scale * (1f + kick), pivot)
    }) {
        // The colorama echo: solid copies streaming down from the word, hue cycling as they go.
        val front = echoFront(s) * u
        if (front > 0f) {
            val step = 5f * u
            val count = floor(front / step).toInt()
            // Skip copies that land wholly outside the canvas: map each copy's centre through the
            // same translate, rotate and scale as above, and keep it if its bounding circle meets
            // the canvas. Copies are opaque text, so leaving out invisible ones changes no pixel.
            val sc = pose.scale * (1f + kick)
            val rad = fallRotation * PI_F / 180f
            val cosR = cos(rad)
            val sinR = sin(rad)
            val reach = sc * sqrt(w * w + h * h) / 2f
            val ox = x0 + dx + pivot.x
            val oy = y0 + dy + pivot.y
            val canvasW = this@drawTokens.size.width
            val canvasH = this@drawTokens.size.height
            for (k in count downTo 1) {
                val lx = sc * (w / 2f - pivot.x)
                val ly = sc * (k * step + h / 2f - pivot.y)
                val cx = ox + cosR * lx - sinR * ly
                val cy = oy + sinR * lx + cosR * ly
                if (cx < -reach || cx > canvasW + reach || cy < -reach || cy > canvasH + reach) continue
                val hue = ((k * 4.5f - s * 420f) % 360f + 360f) % 360f
                drawText(word, color = Color.hsv(hue, 0.72f, 0.96f), topLeft = Offset(0f, k * step))
            }
        }
        if (pose.alpha <= 0f) return@withTransform
        val waveS = s
        if (waveS <= 0f || waveS >= WAVE_END + 0.05f) {
            drawText(word, alpha = pose.alpha)
            return@withTransform
        }
        // Weight wave: each letter swells bolder in turn (fill plus a growing outline), lifting a
        // touch, while a glint sweeps across the word.
        val glintX = (-0.3f + 1.6f * clamp01(waveS / WAVE_END)) * layout.tokensCore
        val glintW = 0.09f * layout.tokensCore
        val glint = lerp(ink, SmoothPalette.BananaCream, 0.8f)
        for ((i, letter) in layout.tokenLetters.withIndex()) {
            val lt = (waveS - 0.09f * i) / 0.5f
            val swell = if (lt <= 0f || lt >= 1f) 0f else sin(PI_F * lt).let { it * it }
            val lx = layout.tokenLetterX[i]
            val lw = letter.size.width.toFloat()
            val brush = Brush.linearGradient(
                0f to ink,
                0.5f to glint,
                1f to ink,
                start = Offset(glintX - glintW - lx, 0f),
                end = Offset(glintX + glintW - lx + 0.35f * h, h),
            )
            withTransform({
                translate(lx, -0.08f * fontPx * swell)
                scale(1f + 0.06f * swell, 1f + 0.06f * swell, Offset(lw / 2f, h * 0.62f))
            }) {
                drawText(letter, brush = brush)
                if (swell > 0.01f) {
                    drawText(letter, brush = brush, drawStyle = Stroke(width = 0.075f * fontPx * swell, join = StrokeJoin.Round))
                }
            }
        }
    }
}

/** The attempt counter grinding up from below, its thonk, the dust, and the ka-clonk. */
private fun DrawScope.drawCounter(
    measurer: TextMeasurer,
    density: Density,
    s: Float,
    u: Float,
    oldValue: String,
    newValue: String,
    dust: Color,
) {
    if (s < RISE_AT) return
    val h = COUNTER_H * u
    val landT = s - LAND_AT
    // Rumble while it grinds up; a short hard bounce when it lands.
    val grinding = if (landT < 0f) 1f else 0f
    val rumbleX = grinding * 2.2f * u * sin(2f * PI_F * 41f * s)
    val rumbleY = grinding * 1.6f * u * sin(2f * PI_F * 53f * s + 0.4f)
    val bump = if (landT > 0f) 6f * u * exp(-18f * landT) * sin(2f * PI_F * 7f * landT) else 0f
    val cy = size.height / 2f + counterRise(s) * u + rumbleY + bump
    // Ka-clonk shortly after the landing, on the dock counter's own timing.
    val rollS = if (landT < 0.18f) 0f else 0.40f + (landT - 0.18f)
    val base = attemptCounterPose(rollS.coerceAtMost(1.9f))
    val thonk = if (landT > 0f) 0.09f * exp(-14f * landT) * cos(2f * PI_F * 5f * landT) else 0f
    val pose = AttemptCounterPose(1f, 1f, if (rollS <= 0f) 0f else base.base, if (rollS <= 0f) 0f else base.ring, base.squash + thonk)
    withTransform({ translate(rumbleX, cy - h / 2f) }) {
        drawAttemptCounter(measurer, density, pose, oldValue, newValue, SmoothPalette.OliveSlate, SmoothPalette.GhostWhite, size.width, h, centered = true)
    }
    if (landT > 0f) drawDust(landT, cy + h / 2f, u, h, dust)
}

/**
 * Dust shaken loose by the landing: puffs blown out sideways from under the pill, and grit that
 * trickles off its underside. Deterministic particles, a pure function of the time since landing.
 */
private fun DrawScope.drawDust(t: Float, bottom: Float, u: Float, pillH: Float, color: Color) {
    if (t > 1.6f) return
    val cx = size.width / 2f
    val halfW = pillH * 1.25f
    // Side puffs: soft clouds rolling out along the floor line from under both ends of the pill.
    for (i in 0 until 72) {
        val side = if (i % 2 == 0) -1f else 1f
        val life = 0.9f + 0.7f * hash01(i, 11)
        val a = t / life
        if (a >= 1f) continue
        val vx = side * (160f + 420f * hash01(i, 13)) * u
        val vy = -(10f + 150f * hash01(i, 17) * hash01(i, 41)) * u
        val drag = 3.6f
        val k = (1f - exp(-drag * t)) / drag
        val x = cx + side * halfW * (0.35f + 0.6f * hash01(i, 19)) + vx * k
        val y = bottom - 10f * u + vy * k
        val r = (6f + 12f * hash01(i, 23)) * u * (1f + 2.2f * a)
        drawCircle(color.copy(alpha = 0.16f * (1f - a) * (1f - a)), radius = r, center = Offset(x, y))
    }
    // Grit trickling from the underside.
    for (i in 0 until 30) {
        val delay = 0.35f * hash01(i, 29)
        val tt = t - delay
        if (tt <= 0f) continue
        val life = 1.1f
        val a = tt / life
        if (a >= 1f) continue
        val x = cx + (hash01(i, 31) * 2f - 1f) * halfW * 1.15f
        val y = bottom + 0.5f * 1100f * u * tt * tt
        val r = (1.4f + 2.2f * hash01(i, 37)) * u
        drawCircle(color.copy(alpha = 0.6f * (1f - a)), radius = r, center = Offset(x, y))
    }
}
