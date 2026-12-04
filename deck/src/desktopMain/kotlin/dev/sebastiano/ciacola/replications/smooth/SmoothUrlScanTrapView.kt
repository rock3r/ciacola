package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp

// Arrivals drawn for the quadratic beat: a scaled-down stand-in for the ~2,001 chunks behind the counter.
private const val URL_ARRIVALS = 24
private const val TEXT_COLUMN = 0.56f
private const val STACK_GAP = 64f

// Beat 1 (`linearScan`) phases: the staircase folds into one row, then a single pass sweeps the URL once.
private const val FOLD_END = 0.38f
private const val SINGLE_START = 0.42f
private const val SINGLE_END = 0.96f

private class UrlScanStage(val layout: TextLayoutResult, val prefixEnds: IntArray, val cumulative: FloatArray)

/**
 * `s43` URL trap. Beat 0 (`quadScan`): the URL streams in chunk by chunk and every arrival re-scans the whole
 * prefix from the first character: a yellow scan restarts on the left each time, gets longer, and each pass drops a
 * slate bar beside the URL, so the passes stack into a triangle (N arrivals × up to N characters ≈ N²/2 scans; with
 * N ≈ 2,001 that is the 2,003,001 on the counter). Scan speed is constant, so later passes take visibly longer.
 * Beat 1 (`linearScan`): with long ASCII runs deferred, the triangle folds into a single row and one pass covers
 * the URL once (O(N)). The URL is measured once per width.
 */
@Composable
internal fun UrlScanTrapView(quadP: Float, linearP: Float, tokens: SmoothCanvasTokens) {
    val measurer = rememberTextMeasurer(cacheSize = 4)
    val density = LocalDensity.current
    BoxWithConstraints(modifier = Modifier.fillMaxSize().padding(24.dp)) {
        // URL on the left, the stack of scan passes on the right.
        val maxW = with(density) { (maxWidth.roundToPx() * TEXT_COLUMN).toInt().coerceAtLeast(120) }
        val maxH = with(density) { maxHeight.roundToPx().coerceAtLeast(60) }
        val stage = remember(tokens.ink, maxW, maxH) {
            fun styleAt(sp: Float) = SmoothFonts.monoStyle(sizeSp = sp, weight = FontWeight.Medium, color = tokens.ink, lineHeightSp = sp * 1.55f)
            // Shrink the type until the wrapped URL fits the node's height (at most a few measurements, once per size).
            var sp = 24f
            var layout = measurer.measure(AnnotatedString(URL_TRAP_SAMPLE), styleAt(sp), constraints = Constraints(maxWidth = maxW))
            var tries = 0
            while (layout.size.height > maxH * 0.92f && sp > 10f && tries < 6) {
                sp *= 0.88f
                layout = measurer.measure(AnnotatedString(URL_TRAP_SAMPLE), styleAt(sp), constraints = Constraints(maxWidth = maxW))
                tries++
            }
            val n = URL_TRAP_SAMPLE.length
            val ends = IntArray(URL_ARRIVALS) { k -> ((k + 1) * n.toFloat() / URL_ARRIVALS).toInt().coerceIn(1, n) }
            // Constant scan speed: pass k costs as much time as it has characters to scan.
            val cumulative = FloatArray(URL_ARRIVALS + 1)
            for (k in 0 until URL_ARRIVALS) cumulative[k + 1] = cumulative[k] + ends[k]
            UrlScanStage(layout, ends, cumulative)
        }
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawUrlScan(stage, quadP, linearP, tokens)
        }
    }
}

private fun DrawScope.drawUrlScan(stage: UrlScanStage, quadP: Float, linearP: Float, tokens: SmoothCanvasTokens) {
    val layout = stage.layout
    val n = URL_TRAP_SAMPLE.length
    val textH = layout.size.height.toFloat()
    val textTop = ((size.height - textH) / 2f).coerceAtLeast(0f)
    val barsLeft = layout.size.width + STACK_GAP
    val barsTop = 0f
    val rowH = (size.height / URL_ARRIVALS).coerceAtLeast(3f)
    val barH = (rowH * 0.66f).coerceAtLeast(2f)
    val barsW = (size.width - barsLeft).coerceAtLeast(40f)

    // Which pass is running and how far its scan head has got.
    val total = stage.cumulative[URL_ARRIVALS]
    val units = quadP.coerceIn(0f, 1f) * total
    var pass = 0
    while (pass < URL_ARRIVALS - 1 && units >= stage.cumulative[pass + 1]) pass++
    val passLen = stage.prefixEnds[pass]
    val local = if (quadP >= 1f) 1f else ((units - stage.cumulative[pass]) / passLen).coerceIn(0f, 1f)
    val started = quadP > 0f
    val arrived = if (started) passLen else 0
    val head = (passLen * local).toInt()

    val fold = easeInOutCubic(introPhase(linearP, 0f, FOLD_END))
    val single = introPhase(linearP, SINGLE_START, SINGLE_END)
    val linearOn = linearP > 0f

    // The scanned prefix of the current pass, behind the glyphs (yellow = highlight); in beat 1 the single pass.
    val quadHighlight = if (started && quadP < 1f) 1f else 0f
    translate(0f, textTop) {
        if (quadHighlight > 0f && !linearOn) drawPrefixFill(layout, head, SmoothPalette.BananaCream.copy(alpha = 0.8f))
        if (linearOn && single > 0f && single < 1f) {
            drawPrefixFill(layout, (n * single).toInt(), SmoothPalette.BananaCream.copy(alpha = 0.8f))
        }

        // Arrived text in ink, the rest of the URL as a faint ghost still to stream in.
        val shownChars = if (linearOn) n else arrived
        drawText(layout, alpha = 0.16f)
        clipPrefix(layout, shownChars) { drawText(layout) }
    }

    // One slate bar per pass, as long as the prefix it scanned: the stack is the N²/2 triangle.
    val slate = SmoothPalette.OliveSlate
    val donePasses = if (!started) 0 else if (quadP >= 1f) URL_ARRIVALS else pass
    for (k in 0 until URL_ARRIVALS) {
        val len = when {
            k < donePasses -> stage.prefixEnds[k]
            k == pass && started && quadP < 1f -> head
            else -> 0
        }
        if (len <= 0) continue
        val w = barsW * len / n
        // Beat 1 folds every bar up into the first row; only the full-length bar stays, then hands over.
        val y = barsTop + rowH * k * (1f - fold)
        val keep = if (k == URL_ARRIVALS - 1) 1f - smoothstep(SINGLE_START - 0.04f, SINGLE_START + 0.04f, linearP) else 1f - fold
        if (keep <= 0.002f) continue
        drawRoundRect(slate.copy(alpha = 0.55f * keep), Offset(barsLeft, y), Size(w, barH), CornerRadius(barH / 2f, barH / 2f))
    }
    // The one linear pass: a yellow bar drawing left to right in step with the sweep over the URL.
    if (linearOn && single > 0f) {
        val w = barsW * single
        drawRoundRect(
            SmoothPalette.BananaCream,
            Offset(barsLeft, barsTop),
            Size(w.coerceAtLeast(barH), barH),
            CornerRadius(barH / 2f, barH / 2f),
        )
        drawRoundRect(
            tokens.hairline,
            Offset(barsLeft, barsTop),
            Size(w.coerceAtLeast(barH), barH),
            CornerRadius(barH / 2f, barH / 2f),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5f),
        )
    }
}

/** Fills the reading-order prefix [0, chars) line by line. */
private fun DrawScope.drawPrefixFill(layout: TextLayoutResult, chars: Int, color: Color) {
    if (chars <= 0) return
    val lastLine = layout.getLineForOffset((chars - 1).coerceAtLeast(0))
    for (line in 0..lastLine) {
        val left = layout.getLineLeft(line)
        val right = if (line < lastLine) layout.getLineRight(line) else layout.getBoundingBox(chars - 1).right
        val top = layout.getLineTop(line) + 3f
        val bottom = layout.getLineBottom(line) - 3f
        drawRoundRect(color, Offset(left - 2f, top), Size(right - left + 4f, bottom - top), CornerRadius(6f, 6f))
    }
}

/** Runs [block] clipped to the reading-order prefix [0, chars). */
private fun DrawScope.clipPrefix(layout: TextLayoutResult, chars: Int, block: DrawScope.() -> Unit) {
    if (chars <= 0) return
    val lastLine = layout.getLineForOffset((chars - 1).coerceAtLeast(0))
    for (line in 0..lastLine) {
        val right = if (line < lastLine) size.width else layout.getBoundingBox(chars - 1).right + 1f
        clipRect(0f, layout.getLineTop(line), right, layout.getLineBottom(line)) { block() }
    }
}
