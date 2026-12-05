package dev.bnorm.storyboard.easel.internal

// Ciacola addition: small foundation-only replacements for the Material components that the
// Easel chrome used (Surface, Card, IconButton, Icon, TextButton, LinearProgressIndicator,
// Slider, RangeSlider and the Material icons). Clickable parts show a hover highlight instead of
// a ripple.

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.bnorm.storyboard.easel.LocalEaselColors
import dev.bnorm.storyboard.easel.toMainKeyboardKey
import dev.bnorm.storyboard.text.DefaultTextStyle
import dev.bnorm.storyboard.text.LocalContentColor
import dev.bnorm.storyboard.text.ProvideTextStyle
import kotlin.math.abs

/** The Material `h5` default style, used for the assistant section titles. */
internal val EaselHeadlineStyle: TextStyle = DefaultTextStyle.copy(
    fontWeight = FontWeight.Normal,
    fontSize = 24.sp,
    lineHeight = 24.sp,
    letterSpacing = 0.sp,
)

/** The Material `caption` default style, used for tooltips. */
internal val EaselCaptionStyle: TextStyle = DefaultTextStyle.copy(
    fontWeight = FontWeight.Normal,
    fontSize = 12.sp,
    lineHeight = 16.sp,
    letterSpacing = 0.4.sp,
)

/** A background container that sets [LocalContentColor] for its [content]. */
@Composable
internal fun EaselSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RectangleShape,
    color: Color = LocalEaselColors.current.surface,
    contentColor: Color = LocalEaselColors.current.onSurface,
    border: BorderStroke? = null,
    elevation: Dp = 0.dp,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalContentColor provides contentColor) {
        Box(
            modifier = modifier
                .then(
                    if (elevation > 0.dp) {
                        Modifier.graphicsLayer {
                            shadowElevation = elevation.toPx()
                            this.shape = shape
                            clip = false
                        }
                    } else {
                        Modifier
                    },
                )
                .then(if (border != null) Modifier.border(border, shape) else Modifier)
                .background(color, shape)
                .clip(shape)
                // Like a surface, block pointer events from reaching what is underneath.
                .pointerInput(Unit) {},
            propagateMinConstraints = true,
        ) {
            content()
        }
    }
}

/** A 48 dp round button for an icon, with a hover highlight. */
@Composable
internal fun EaselIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val hoverColor = LocalContentColor.current.copy(alpha = if (hovered && enabled) 0.08f else 0f)
    Box(
        modifier = modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(hoverColor)
            .hoverable(interactionSource, enabled)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/** Draws [imageVector] tinted with [tint], 24 dp by default. */
@Composable
internal fun EaselIcon(
    imageVector: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    EaselIcon(rememberVectorPainter(imageVector), contentDescription, modifier, tint)
}

/** Draws [painter] tinted with [tint], 24 dp by default. */
@Composable
internal fun EaselIcon(
    painter: Painter,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    Image(
        painter = painter,
        contentDescription = contentDescription,
        modifier = Modifier.size(24.dp).then(modifier),
        colorFilter = if (tint == Color.Unspecified) null else ColorFilter.tint(tint),
    )
}

/** A text button with a hover highlight. */
@Composable
internal fun EaselTextButton(
    onClick: () -> Unit,
    contentColor: Color,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val shape = RoundedCornerShape(4.dp)
    CompositionLocalProvider(LocalContentColor provides contentColor) {
        ProvideTextStyle(
            DefaultTextStyle.copy(fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 16.sp, letterSpacing = 1.25.sp),
        ) {
            Row(
                modifier = modifier
                    .defaultMinSize(minWidth = 64.dp, minHeight = 36.dp)
                    .clip(shape)
                    .background(contentColor.copy(alpha = if (hovered) 0.08f else 0f), shape)
                    .hoverable(interactionSource)
                    .clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        role = Role.Button,
                        onClick = onClick,
                    )
                    .padding(PaddingValues(horizontal = 8.dp, vertical = 8.dp)),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
    }
}

/** A determinate, 4 dp tall progress bar. */
@Composable
internal fun EaselLinearProgress(
    progress: Float,
    color: Color,
    backgroundColor: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier.height(4.dp)) {
        val y = size.height / 2
        drawLine(backgroundColor, Offset(0f, y), Offset(size.width, y), size.height, StrokeCap.Butt)
        val end = size.width * progress.coerceIn(0f, 1f)
        if (end > 0f) drawLine(color, Offset(0f, y), Offset(end, y), size.height, StrokeCap.Butt)
    }
}

/** Colours of [EaselSlider] and [EaselRangeSlider]. */
internal class EaselSliderColors(
    val thumb: Color,
    val activeTrack: Color,
    val inactiveTrack: Color,
)

/** A single-value slider. Tap or drag to change the value. */
@Composable
internal fun EaselSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    colors: EaselSliderColors,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    SliderTrack(
        start = valueRange.start,
        end = value,
        valueRange = valueRange,
        colors = colors,
        showStartThumb = false,
        enabled = enabled,
        onChange = { _, newValue -> onValueChange(newValue) },
        pickEnd = { true },
        modifier = modifier,
    )
}

/** A slider with two thumbs. Tap or drag to move the closest thumb. */
@Composable
internal fun EaselRangeSlider(
    value: ClosedFloatingPointRange<Float>,
    onValueChange: (ClosedFloatingPointRange<Float>) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    colors: EaselSliderColors,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val current by rememberUpdatedState(value)
    SliderTrack(
        start = value.start,
        end = value.endInclusive,
        valueRange = valueRange,
        colors = colors,
        showStartThumb = true,
        enabled = enabled,
        onChange = { isEnd, newValue ->
            val range = current
            onValueChange(
                if (isEnd) range.start..newValue.coerceAtLeast(range.start)
                else newValue.coerceAtMost(range.endInclusive)..range.endInclusive
            )
        },
        pickEnd = { touched -> abs(touched - current.endInclusive) <= abs(touched - current.start) },
        modifier = modifier,
    )
}

@Composable
private fun SliderTrack(
    start: Float,
    end: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    colors: EaselSliderColors,
    showStartThumb: Boolean,
    enabled: Boolean,
    onChange: (isEnd: Boolean, value: Float) -> Unit,
    pickEnd: (Float) -> Boolean,
    modifier: Modifier = Modifier,
) {
    val thumbRadius = 10.dp
    val latestOnChange by rememberUpdatedState(onChange)
    val latestPickEnd by rememberUpdatedState(pickEnd)
    val latestRange by rememberUpdatedState(valueRange)
    val latestStart by rememberUpdatedState(start)
    val latestEnd by rememberUpdatedState(end)
    Box(
        modifier
            .fillMaxWidth()
            .height(48.dp)
            .semantics {
                contentDescription = "Slider"
                progressBarRangeInfo = ProgressBarRangeInfo(end, valueRange)
                if (!enabled) disabled()
                setProgress { target ->
                    if (!enabled) return@setProgress false
                    latestOnChange(true, target.coerceIn(latestRange.start, latestRange.endInclusive))
                    true
                }
            }
            .focusable(enabled)
            .onKeyEvent { event ->
                if (!enabled || event.type != KeyEventType.KeyDown) return@onKeyEvent false
                val range = latestRange
                val span = range.endInclusive - range.start
                val step = if (event.isShiftPressed) span / 10f else span / 100f
                val delta = when (event.key.toMainKeyboardKey()) {
                    Key.DirectionRight, Key.DirectionUp -> step
                    Key.DirectionLeft, Key.DirectionDown -> -step
                    else -> return@onKeyEvent false
                }
                // Alt moves the start thumb of a range slider; otherwise the end thumb moves.
                val isEnd = !(showStartThumb && event.isAltPressed)
                val current = if (isEnd) latestEnd else latestStart
                latestOnChange(isEnd, (current + delta).coerceIn(range.start, range.endInclusive))
                true
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                val inset = thumbRadius.toPx()
                fun valueAt(x: Float): Float {
                    val range = latestRange
                    val width = (size.width - 2 * inset).coerceAtLeast(1f)
                    val fraction = ((x - inset) / width).coerceIn(0f, 1f)
                    return range.start + fraction * (range.endInclusive - range.start)
                }
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val first = valueAt(down.position.x)
                    // When both thumbs sit on the same value, the press cannot say which one the
                    // author means. Wait for the drag direction: left moves the start thumb, right
                    // the end thumb. A press without a drag still picks by distance.
                    val coincident = showStartThumb && latestStart == latestEnd
                    var isEnd: Boolean? = if (coincident) null else latestPickEnd(first)
                    if (isEnd != null) latestOnChange(isEnd, first)
                    val dragged = drag(down.id) { change ->
                        change.consume()
                        val pick = isEnd ?: (change.position.x >= down.position.x).also { isEnd = it }
                        latestOnChange(pick, valueAt(change.position.x))
                    }
                    if (dragged && isEnd == null) latestOnChange(latestPickEnd(first), first)
                }
            },
    ) {
        Canvas(Modifier.matchParentSize()) {
            val inset = thumbRadius.toPx()
            val width = size.width - 2 * inset
            val y = size.height / 2
            val span = (valueRange.endInclusive - valueRange.start).takeIf { it != 0f } ?: 1f
            fun xOf(v: Float) = inset + width * ((v - valueRange.start) / span).coerceIn(0f, 1f)
            val track = 4.dp.toPx()
            drawLine(colors.inactiveTrack, Offset(inset, y), Offset(inset + width, y), track, StrokeCap.Round)
            drawLine(colors.activeTrack, Offset(xOf(start), y), Offset(xOf(end), y), track, StrokeCap.Round)
            if (showStartThumb) drawCircle(SolidColor(colors.thumb), inset, Offset(xOf(start), y))
            drawCircle(SolidColor(colors.thumb), inset, Offset(xOf(end), y))
        }
    }
}

/**
 * Vector icons used by the Easel chrome, drawn on a 24 x 24 viewport. The path data comes from
 * Material Design Icons (Copyright Google LLC, Apache License 2.0).
 */
internal object EaselIcons {
    val ArrowBack: ImageVector by lazy {
        icon(
            "ArrowBack",
            "M19,11H7.83l4.88,-4.88c0.39,-0.39 0.39,-1.03 0,-1.42 -0.39,-0.39 -1.02,-0.39 -1.41,0l-6.59,6.59" +
                "c-0.39,0.39 -0.39,1.02 0,1.41l6.59,6.59c0.39,0.39 1.02,0.39 1.41,0 0.39,-0.39 0.39,-1.02 0,-1.41" +
                "L7.83,13H19c0.55,0 1,-0.45 1,-1s-0.45,-1 -1,-1z",
            autoMirror = true,
        )
    }
    val ArrowForward: ImageVector by lazy {
        icon(
            "ArrowForward",
            "M5,13h11.17l-4.88,4.88c-0.39,0.39 -0.39,1.03 0,1.42 0.39,0.39 1.02,0.39 1.41,0l6.59,-6.59" +
                "c0.39,-0.39 0.39,-1.02 0,-1.41l-6.58,-6.6c-0.39,-0.39 -1.02,-0.39 -1.41,0 -0.39,0.39 -0.39,1.02 0,1.41" +
                "L16.17,11H5c-0.55,0 -1,0.45 -1,1s0.45,1 1,1z",
            autoMirror = true,
        )
    }
    val Refresh: ImageVector by lazy {
        icon(
            "Refresh",
            "M17.65,6.35C16.2,4.9 14.21,4 12,4c-4.42,0 -7.99,3.58 -7.99,8s3.57,8 7.99,8c3.73,0 6.84,-2.55 7.73,-6" +
                "h-2.08c-0.82,2.33 -3.04,4 -5.65,4 -3.31,0 -6,-2.69 -6,-6s2.69,-6 6,-6c1.66,0 3.14,0.69 4.22,1.78" +
                "L13,11h7V4l-2.35,2.35z",
        )
    }
    val KeyboardArrowUp: ImageVector by lazy {
        icon("KeyboardArrowUp", "M7.41,15.41L12,10.83l4.59,4.58L18,14l-6,-6 -6,6z")
    }
    val KeyboardArrowDown: ImageVector by lazy {
        icon("KeyboardArrowDown", "M7.41,8.59L12,13.17l4.59,-4.58L18,10l-6,6 -6,-6 1.41,-1.41z")
    }

    private fun icon(name: String, pathData: String, autoMirror: Boolean = false): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
            autoMirror = autoMirror,
        ).addPath(pathData = addPathNodes(pathData), fill = SolidColor(Color.Black)).build()
}
