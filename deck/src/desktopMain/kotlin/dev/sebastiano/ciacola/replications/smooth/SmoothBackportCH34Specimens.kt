package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.graphics.Color
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.SpecimenBuilder

const val SMOOTH_FIFTEEN_SCRIPT_FLOW_REF: String = "smooth.fifteenScriptFlow"

/** Share of the stream each word takes to fade in. */
private const val FLOW_WORD_FADE: Float = 0.22f

/** Separator between two scripts in the flowing wall: two em spaces (line breaks swallow it). */
internal const val FIFTEEN_SCRIPT_FLOW_SEPARATOR: String = "\u2003\u2003"

/** Keeps a Hangul word on one line (Korean otherwise breaks between syllables). */
private fun String.unbreakableHangul(): String =
    if (any { it in '\uAC00'..'\uD7A3' }) toList().joinToString("\u2060") else this

/**
 * Alpha of word [tokIdx] of script [itemIdx] at stream [progress] (`0..1`). Every script streams at
 * the same time, each starting a little after its neighbour, its words in order; every word is fully
 * in before the end of the stream.
 */
internal fun computeScriptFlowWordAlpha(itemIdx: Int, tokIdx: Int, tokCount: Int, progress: Float): Float {
    val scriptStart = (itemIdx % 5) * 0.05f + (itemIdx / 5) * 0.02f
    val tokFrac = tokIdx.toFloat() / tokCount.coerceAtLeast(1)
    val start = scriptStart + tokFrac * 0.5f
    return easeOutCubic(((progress.coerceIn(0f, 1f) - start) / FLOW_WORD_FADE).coerceIn(0f, 1f))
}

/** The fifteen scripts of [FIFTEEN_SCRIPTS] as one flowing paragraph, in order. */
internal fun buildFifteenScriptFlow(ink: Color, emoji: SpanStyle, progress: Float): AnnotatedString =
    buildAnnotatedString {
        FIFTEEN_SCRIPTS.forEachIndexed { itemIdx, row ->
            if (itemIdx > 0) append(FIFTEEN_SCRIPT_FLOW_SEPARATOR)
            row.tokens.forEachIndexed { tokIdx, word ->
                if (tokIdx > 0 && row.joinWithSpace) append(" ")
                val alpha = computeScriptFlowWordAlpha(itemIdx, tokIdx, row.tokens.size, progress)
                val base = if (row.isEmoji) emoji else SpanStyle()
                withStyle(base.merge(SpanStyle(color = ink.copy(alpha = alpha)))) { append(word.unbreakableHangul()) }
            }
        }
    }

/**
 * `s51` · All fifteen scripts as one flowing text wall that streams in once (a one-shot `flow`
 * track, no loop). Every script streams at the same time; the wall then holds.
 */
internal fun SpecimenBuilder.registerFifteenScriptFlowSpecimen() {
    val sizeSp = float(name = "sizeSp", default = 28f, range = 18f..48f, step = 1f, label = "Font Size (sp)")
    val flow = track(name = "flow", beat = 0, durationMs = 3_600)

    content {
        val tokens = canvasTokens()
        val size = sizeSp()
        val progress = if (reducedMotion || purpose == RenderPurpose.Still) 1f else flow().coerceIn(0f, 1f)
        val style = remember(tokens.ink, size) {
            SmoothFonts.googleSansStyle(size, FontWeight.Medium, color = tokens.ink, lineHeightSp = size * 1.6f, textAlign = TextAlign.Center)
        }
        val emoji = remember(tokens.ink, size) {
            SpanStyle(fontFamily = SmoothFonts.emojiStyle(size, color = tokens.ink).fontFamily)
        }
        val text = buildFifteenScriptFlow(tokens.ink, emoji, progress)

        ProvideSurfaceBackground(effectiveBackground ?: tokens.background) {
            Box(modifier = Modifier.fillMaxSize().then(stageInteractiveModifier()), contentAlignment = Alignment.Center) {
                BasicText(text = text, style = style, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
