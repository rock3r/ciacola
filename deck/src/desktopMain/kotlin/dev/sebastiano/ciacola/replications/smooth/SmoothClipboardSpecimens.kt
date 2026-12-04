package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.SpecimenBuilder
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

// ---------------------------------------------------------------------------------------------
// s61–s62 · smooth.ghostCopySelection
// ---------------------------------------------------------------------------------------------

/**
 * A mid-fade paragraph: four words visible, the rest fully laid out at 0% alpha. A simulated drag
 * runs from the first word to past the end of the last line; the real hit test selects every
 * invisible character. `clamp` fades the selection back to `[0, revealedBoundary)`.
 */
internal fun SpecimenBuilder.registerGhostCopySelectionSpecimen() {
    val drag = track(name = "drag", beat = 0, durationMs = 1_800)
    val dragDone = float(name = "dragDone", default = 0f, range = 0f..1f, step = 1f, label = "Drag Complete")
    val clamp = float(name = "clamp", default = 0f, range = 0f..1f, step = 0.05f, label = "Clamp Selection")

    content {
        val tokens = canvasTokens()
        val pose = dragPointerPose(max(drag().dragProgress(reducedMotion), dragDone().coerceIn(0f, 1f)))
        val dragP = easeInOutCubic(pose.travel)
        val clampP = clamp().coerceIn(0f, 1f)
        val measurer = rememberTextMeasurer(cacheSize = 4)
        val style = remember(tokens.ink) { ghostCopyStyle(tokens.ink) }
        val boundary = remember { ghostCopyRevealedBoundary() }
        val annotated = remember(tokens.ink) {
            buildAnnotatedString {
                append(GHOST_COPY_TEXT.substring(0, boundary))
                withStyle(SpanStyle(color = tokens.ink.copy(alpha = 0f))) { append(GHOST_COPY_TEXT.substring(boundary)) }
            }
        }

        ProvideSurfaceBackground(effectiveBackground ?: tokens.background) {
            Canvas(modifier = Modifier.fillMaxSize().then(stageInteractiveModifier())) {
                if (size.width <= 1f || size.height <= 1f) return@Canvas
                val layout = measurer.measure(annotated, style)
                val origin = Offset(28.dp.toPx(), (size.height - layout.size.height) / 2f)
                val startLocal = Offset(-8.dp.toPx(), (layout.getLineTop(0) + layout.getLineBottom(0)) / 2f)
                val lastLine = layout.lineCount - 1
                val endLocal = Offset(
                    layout.getLineRight(lastLine) + 40.dp.toPx(),
                    (layout.getLineTop(lastLine) + layout.getLineBottom(lastLine)) / 2f,
                )
                val pointer = lerpOffset(startLocal, endLocal, dragP)
                if (dragP > 0f) {
                    val hit = Offset(pointer.x.coerceAtLeast(0.5f), pointer.y)
                    val selEnd = layout.getOffsetForPosition(hit)
                    val head = min(selEnd, boundary)
                    val effectiveEnd = if (selEnd > boundary) {
                        lerpFloat(selEnd.toFloat(), head.toFloat(), clampP)
                    } else {
                        selEnd.toFloat()
                    }
                    val wholeEnd = floor(effectiveEnd).toInt().coerceIn(0, selEnd)
                    var selPath = if (wholeEnd > 0) layout.getPathForRange(0, wholeEnd) else null
                    val frac = effectiveEnd - wholeEnd
                    if (wholeEnd < selEnd && frac > 0.001f) {
                        val box = layout.getBoundingBox(wholeEnd)
                        val partialW = box.width * frac
                        if (partialW > 0.25f) {
                            val line = layout.getLineForOffset(wholeEnd)
                            val tailPath = Path().apply {
                                addRect(
                                    Rect(
                                        left = box.left,
                                        top = layout.getLineTop(line),
                                        right = box.left + partialW,
                                        bottom = layout.getLineBottom(line),
                                    ),
                                )
                            }
                            selPath = if (selPath != null) Path.combine(PathOperation.Union, selPath, tailPath) else tailPath
                        }
                    }
                    if (selPath != null) {
                        selPath.translate(origin)
                        drawPath(selPath, SelectionFill)
                    }
                }
                drawText(layout, topLeft = origin)
                drawSmoothPointer(
                    tip = origin + pointer,
                    unit = 1.dp.toPx(),
                    appear = pose.alpha,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// s63–s64 · smooth.linkHoverWipe
// ---------------------------------------------------------------------------------------------

/**
 * Two lines with an inline link. A simulated drag selects both lines, then the pointer glides onto
 * the link. Hovering swaps the link's span style exactly as `TextLinkScope` does; whether that wipes
 * the selection is decided by [linkHoverWipesSelection] on the real before/after
 * [AnnotatedString]s. `registrarFix` crossfades to the style-stable comparison.
 */
internal fun SpecimenBuilder.registerLinkHoverWipeSpecimen() {
    val drag = track(name = "drag", beat = 0, durationMs = 1_600)
    val dragDone = float(name = "dragDone", default = 0f, range = 0f..1f, step = 1f, label = "Drag Complete")
    val hover = float(name = "hover", default = 0f, range = 0f..1f, step = 0.05f, label = "Pointer To Link")
    val menu = float(name = "menu", default = 0f, range = 0f..1f, step = 0.05f, label = "Context Menu")
    val registrarFix = float(name = "registrarFix", default = 0f, range = 0f..1f, step = 0.05f, label = "Style-Stable Registrar")
    val hoverTest = float(name = "hoverTest", default = 0f, range = 0f..1f, step = 0.05f, label = "Frantic Hover Test")

    content {
        val tokens = canvasTokens()
        val surfaceBg = effectiveBackground ?: tokens.background
        val dragPose = dragPointerPose(max(drag().dragProgress(reducedMotion), dragDone().coerceIn(0f, 1f)))
        val dragP = easeInOutCubic(dragPose.travel)
        val hoverP = hover().coerceIn(0f, 1f)
        val menuP = if (reducedMotion && menu() > 0f) 1f else menu().coerceIn(0f, 1f)
        val fixP = registrarFix().coerceIn(0f, 1f)
        val hoverTestP = hoverTest().coerceIn(0f, 1f)
        val measurer = rememberTextMeasurer(cacheSize = 4)
        val style = remember(tokens.ink) { linkHoverStyle(tokens.ink) }
        val plain = remember(tokens.ink) { buildLinkHoverAnnotated(tokens.ink, hovered = false) }
        val hoveredText = remember(tokens.ink, fixP) {
            buildLinkHoverAnnotated(tokens.ink, hovered = true, highlightBackground = fixP < 0.5f)
        }
        val range = remember { linkHoverRange() }
        val menuLabelStyle = remember(tokens.ink) { SmoothFonts.bodyStyle(13f, FontWeight.Medium, color = tokens.ink, lineHeightSp = 16f) }
        val menuLabelHoverStyle = remember { SmoothFonts.bodyStyle(13f, FontWeight.SemiBold, color = SmoothPalette.OliveInk, lineHeightSp = 16f) }
        val menuLabelDisabledStyle = remember(tokens.muted) { SmoothFonts.bodyStyle(13f, FontWeight.Normal, color = tokens.muted.copy(alpha = 0.65f), lineHeightSp = 16f) }
        val menuShortcutStyle = remember(tokens.muted) { SmoothFonts.monoStyle(11f, FontWeight.Medium, color = tokens.muted.copy(alpha = 0.75f), lineHeightSp = 14f) }
        val menuShortcutHoverStyle = remember { SmoothFonts.monoStyle(11f, FontWeight.SemiBold, color = SmoothPalette.OliveInk.copy(alpha = 0.85f), lineHeightSp = 14f) }

        ProvideSurfaceBackground(surfaceBg) {
            Canvas(modifier = Modifier.fillMaxSize().then(stageInteractiveModifier())) {
                if (size.width <= 1f || size.height <= 1f) return@Canvas
                val layout = measurer.measure(plain, style)
                val origin = Offset(28.dp.toPx(), (size.height - layout.size.height) / 2f)
                val lastLine = layout.lineCount - 1
                val dragStart = Offset(-8.dp.toPx(), (layout.getLineTop(0) + layout.getLineBottom(0)) / 2f)
                val dragEnd = Offset(
                    layout.getLineRight(lastLine) + 36.dp.toPx(),
                    (layout.getLineTop(lastLine) + layout.getLineBottom(lastLine)) / 2f,
                )
                var linkRect = layout.getBoundingBox(range.first)
                for (i in range) linkRect = linkRect.union(layout.getBoundingBox(i))
                val linkTarget = Offset(linkRect.left + linkRect.width * 0.72f, linkRect.top + linkRect.height * 0.8f)

                val menuWidth = 146.dp.toPx()
                val menuPadH = 6.dp.toPx()
                val menuPadV = 6.dp.toPx()
                val rowH = 26.dp.toPx()
                val dividerGap = 8.dp.toPx()
                val menuHeight = menuPadV * 2f + rowH * 3f + dividerGap
                val menuOriginLocal = linkTarget + Offset(4.dp.toPx(), 2.dp.toPx())
                val copyRectLocal = Rect(
                    left = menuOriginLocal.x + menuPadH,
                    top = menuOriginLocal.y + menuPadV + rowH,
                    right = menuOriginLocal.x + menuWidth - menuPadH,
                    bottom = menuOriginLocal.y + menuPadV + rowH * 2f,
                )
                val copyTarget = Offset(copyRectLocal.left + copyRectLocal.width * 0.45f, copyRectLocal.top + copyRectLocal.height * 0.55f)

                val menuPopup = if (menuP <= 0f) 0f else easeOutCubic((menuP / 0.16f).coerceIn(0f, 1f))
                val menuDismiss = if (menuP < 0.78f) 1f else 1f - easeInOutCubic(((menuP - 0.78f) / 0.22f).coerceIn(0f, 1f))
                val menuAlpha = if (menuP <= 0f || menuP >= 0.999f) 0f else (menuPopup * menuDismiss)
                val moveToCopy = if (menuP <= 0.16f) 0f else easeInOutCubic(((menuP - 0.16f) / 0.36f).coerceIn(0f, 1f))
                val clickDip = if (menuP in 0.56f..0.74f) 1f - abs((menuP - 0.65f) / 0.09f).coerceIn(0f, 1f) else 0f

                val hoverTestFadeIn = if (hoverTestP <= 0f) 0f else easeOutCubic((hoverTestP / 0.08f).coerceIn(0f, 1f))
                val hoverTestFadeOut = if (hoverTestP < 0.90f) 1f else 1f - easeInOutCubic(((hoverTestP - 0.90f) / 0.10f).coerceIn(0f, 1f))
                val hoverTestPointerPos = if (hoverTestP > 0f && hoverTestP < 0.999f) {
                    val offLeft = Offset(linkRect.left - 34.dp.toPx(), linkRect.top + linkRect.height * 0.60f)
                    val onRight = Offset(linkRect.right + 18.dp.toPx(), linkRect.top + linkRect.height * 0.60f)
                    val shakeLeft = Offset(linkRect.left - 24.dp.toPx(), linkRect.top + linkRect.height * 0.60f)
                    when {
                        reducedMotion -> linkTarget
                        hoverTestP < 0.08f -> lerpOffset(offLeft + Offset(-10.dp.toPx(), 10.dp.toPx()), offLeft, hoverTestFadeIn)
                        hoverTestP < 0.21f -> lerpOffset(offLeft, onRight, easeInOutCubic((hoverTestP - 0.08f) / 0.13f))
                        hoverTestP < 0.33f -> lerpOffset(onRight, offLeft, easeInOutCubic((hoverTestP - 0.21f) / 0.12f))
                        hoverTestP < 0.45f -> lerpOffset(offLeft, onRight, easeInOutCubic((hoverTestP - 0.33f) / 0.12f))
                        hoverTestP < 0.90f -> {
                            // 5 rapid round-trips across the link with slight vertical sway.
                            val s = ((hoverTestP - 0.45f) / 0.45f).coerceIn(0f, 1f)
                            val angle = s * (5f * 2f * kotlin.math.PI.toFloat())
                            val u = (1f - kotlin.math.cos(angle)) * 0.5f
                            val yWiggle = 6.dp.toPx() * kotlin.math.sin(angle * 0.7f)
                            lerpOffset(onRight, shakeLeft, u) + Offset(0f, yWiggle)
                        }
                        else -> lerpOffset(onRight, onRight + Offset(14.dp.toPx(), 14.dp.toPx()), 1f - hoverTestFadeOut)
                    }
                } else {
                    dragEnd
                }

                val hoverIn = when {
                    hoverP <= 0f -> 0f
                    reducedMotion -> 1f
                    else -> easeOutCubic((hoverP / 0.18f).coerceIn(0f, 1f))
                }
                val pointer = when {
                    hoverTestP > 0f -> hoverTestPointerPos
                    menuP > 0f -> lerpOffset(linkTarget, copyTarget, moveToCopy)
                    hoverP > 0f -> lerpOffset(dragEnd, linkTarget, easeInOutCubic(hoverP))
                    else -> lerpOffset(dragStart, dragEnd, dragP)
                }
                val pointerAlpha = when {
                    hoverTestP >= 0.999f -> 0f
                    hoverTestP > 0f -> hoverTestFadeIn * hoverTestFadeOut
                    menuP >= 0.999f -> 0f
                    menuP > 0f -> hoverIn * menuDismiss
                    hoverP > 0f -> hoverIn
                    else -> dragPose.alpha
                }
                // A click presses the pointer down a little; appearing and leaving is drawSmoothPointer's.
                val pointerPress = if (hoverTestP <= 0f && menuP > 0f) 1f - 0.16f * clickDip else 1f
                // Hover begins once the pointer actually reaches the link's real glyph boxes.
                val enterP = run {
                    var lo = 0f
                    var hi = 1f
                    repeat(18) {
                        val mid = (lo + hi) / 2f
                        if (linkRect.contains(lerpOffset(dragEnd, linkTarget, easeInOutCubic(mid)))) hi = mid else lo = mid
                    }
                    hi
                }
                val hoverAmount = when {
                    hoverTestP > 0f && hoverTestP < 0.999f ->
                        if (linkRect.contains(hoverTestPointerPos)) hoverTestFadeIn * hoverTestFadeOut else 0f
                    hoverP > 0f -> smoothstep(enterP, (enterP + 0.06f).coerceAtMost(1f), hoverP)
                    else -> 0f
                }
                val hovered = hoverAmount > 0f
                val wipes = hovered && linkHoverWipesSelection(plain, hoveredText, styleStable = false)
                val stableWipes = hovered && linkHoverWipesSelection(plain, hoveredText, styleStable = true)
                val wipeAmount = if (wipes) hoverAmount else 0f
                val stableWipeAmount = if (stableWipes) hoverAmount else 0f
                val fullSelAlpha = lerpFloat(1f - wipeAmount, 1f - stableWipeAmount, fixP)
                val wordSelAlpha = lerpFloat(wipeAmount, stableWipeAmount, fixP)
                val activeLinkHover = hoverAmount * (1f - moveToCopy)

                if (dragP > 0f) {
                    val hit = Offset(pointer.x.coerceAtLeast(0.5f), pointer.y)
                    val selEnd = if (hoverP > 0f || hoverTestP > 0f) layout.layoutInput.text.length else layout.getOffsetForPosition(hit)
                    if (selEnd > 0 && fullSelAlpha > 0.001f) {
                        val p = layout.getPathForRange(0, selEnd)
                        p.translate(origin)
                        drawPath(p, SelectionFill.copy(alpha = SelectionFill.alpha * fullSelAlpha))
                    }
                }
                if (wordSelAlpha > 0.001f) {
                    val p = layout.getPathForRange(range.first, range.last + 1)
                    p.translate(origin)
                    drawPath(p, SelectionFill.copy(alpha = SelectionFill.alpha * wordSelAlpha))
                }
                if (activeLinkHover > 0.001f) {
                    val hoveredLayout = measurer.measure(hoveredText, style)
                    drawText(layout, topLeft = origin, alpha = 1f - activeLinkHover)
                    drawText(hoveredLayout, topLeft = origin, alpha = activeLinkHover)
                } else {
                    drawText(layout, topLeft = origin)
                }

                if (menuAlpha > 0.002f) {
                    val menuTopLeft = origin + menuOriginLocal
                    val menuScale = lerpFloat(0.92f, 1f, menuPopup) * lerpFloat(0.96f, 1f, menuDismiss)
                    val copyHovered = moveToCopy > 0.01f && copyRectLocal.contains(pointer)
                    val menuBg = lerp(surfaceBg, Color.White, if (surfaceBg == SmoothPalette.OliveInk) 0.14f else 0.92f)
                    val menuCorner = 8.dp.toPx()
                    val rowCorner = 5.dp.toPx()

                    withTransform({ scale(menuScale, menuScale, pivot = menuTopLeft) }) {
                        // Subtle drop shadow + menu panel
                        drawRoundRect(
                            color = SmoothPalette.OliveInk.copy(alpha = 0.09f * menuAlpha),
                            topLeft = menuTopLeft + Offset(0f, 4.dp.toPx()),
                            size = Size(menuWidth, menuHeight),
                            cornerRadius = CornerRadius(menuCorner, menuCorner),
                        )
                        drawRoundRect(
                            color = menuBg.copy(alpha = 0.98f * menuAlpha),
                            topLeft = menuTopLeft,
                            size = Size(menuWidth, menuHeight),
                            cornerRadius = CornerRadius(menuCorner, menuCorner),
                        )
                        drawRoundRect(
                            color = tokens.hairline.copy(alpha = 0.9f * menuAlpha),
                            topLeft = menuTopLeft,
                            size = Size(menuWidth, menuHeight),
                            cornerRadius = CornerRadius(menuCorner, menuCorner),
                            style = Stroke(width = 1.dp.toPx()),
                        )

                        fun drawMenuRow(y: Float, label: String, shortcut: String, enabled: Boolean, highlighted: Boolean) {
                            val rx = menuTopLeft.x + menuPadH
                            val rw = menuWidth - menuPadH * 2f
                            if (highlighted) {
                                val rowCenter = Offset(rx + rw / 2f, y + rowH / 2f)
                                val pillScale = 1f - 0.03f * clickDip
                                withTransform({ scale(pillScale, pillScale, pivot = rowCenter) }) {
                                    drawRoundRect(
                                        color = SmoothPalette.Turquoise.copy(alpha = menuAlpha),
                                        topLeft = Offset(rx, y),
                                        size = Size(rw, rowH),
                                        cornerRadius = CornerRadius(rowCorner, rowCorner),
                                    )
                                }
                            }
                            val lStyle = when {
                                highlighted -> menuLabelHoverStyle
                                !enabled -> menuLabelDisabledStyle
                                else -> menuLabelStyle
                            }
                            val sStyle = if (highlighted) menuShortcutHoverStyle else menuShortcutStyle
                            val lLayout = measurer.measure(AnnotatedString(label), lStyle)
                            val sLayout = measurer.measure(AnnotatedString(shortcut), sStyle)
                            val textHPad = 8.dp.toPx()
                            drawText(
                                lLayout,
                                topLeft = Offset(rx + textHPad, y + (rowH - lLayout.size.height) / 2f),
                                alpha = menuAlpha,
                            )
                            drawText(
                                sLayout,
                                topLeft = Offset(rx + rw - textHPad - sLayout.size.width, y + (rowH - sLayout.size.height) / 2f),
                                alpha = menuAlpha,
                            )
                        }

                        var rowY = menuTopLeft.y + menuPadV
                        drawMenuRow(rowY, "Cut", "⌘X", enabled = false, highlighted = false)
                        rowY += rowH
                        drawMenuRow(rowY, "Copy", "⌘C", enabled = true, highlighted = copyHovered)
                        rowY += rowH
                        val sepY = rowY + dividerGap / 2f
                        drawLine(
                            color = tokens.hairline.copy(alpha = 0.7f * menuAlpha),
                            start = Offset(menuTopLeft.x + menuPadH + 4.dp.toPx(), sepY),
                            end = Offset(menuTopLeft.x + menuWidth - menuPadH - 4.dp.toPx(), sepY),
                            strokeWidth = 1.dp.toPx(),
                        )
                        rowY += dividerGap
                        drawMenuRow(rowY, "Select All", "⌘A", enabled = true, highlighted = false)
                    }
                }

                drawSmoothPointer(
                    tip = origin + pointer,
                    unit = 1.dp.toPx() * pointerPress,
                    appear = pointerAlpha,
                )
            }
        }
    }
}

private fun Rect.union(other: Rect): Rect = Rect(
    left = min(left, other.left),
    top = min(top, other.top),
    right = max(right, other.right),
    bottom = max(bottom, other.bottom),
)
