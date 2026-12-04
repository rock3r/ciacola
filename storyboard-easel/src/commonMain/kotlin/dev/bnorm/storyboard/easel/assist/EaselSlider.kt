package dev.bnorm.storyboard.easel.assist

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.LocalEaselColors
import dev.bnorm.storyboard.easel.internal.EaselIcon
import dev.bnorm.storyboard.easel.internal.EaselIconButton
import dev.bnorm.storyboard.easel.internal.EaselIcons
import dev.bnorm.storyboard.easel.internal.EaselRangeSlider
import dev.bnorm.storyboard.easel.internal.EaselSlider
import dev.bnorm.storyboard.easel.internal.EaselSliderColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
internal fun EaselSlider(animatic: Animatic, modifier: Modifier = Modifier) {
    val coroutineScope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }

    val storyDistance = animatic.storyDistance
    val storyProgress = animatic.storyProgress
    var sceneSlider by remember { mutableStateOf(false) }
    var range by remember { mutableStateOf(0f..1f) }

    Row(modifier, verticalAlignment = Alignment.Bottom) {
        EaselIconButton(
            onClick = {
                val start = (storyProgress - 2f).coerceAtLeast(0f)
                val end = (storyProgress + 2f).coerceAtMost(storyDistance)
                range = start..end
                sceneSlider = !sceneSlider
            },
            modifier = Modifier
                .padding(end = 16.dp)
                .pointerHoverIcon(PointerIcon.Hand)
                .background(LocalEaselColors.current.primary, shape = CircleShape)
        ) {
            EaselIcon(
                // TODO could be cool to make this an animated vector
                if (sceneSlider) EaselIcons.KeyboardArrowUp else EaselIcons.KeyboardArrowDown,
                tint = LocalEaselColors.current.onPrimary,
                contentDescription = "",
                modifier = Modifier.size(32.dp)
            )
        }

        Column {
            EaselRangeSlider(
                value = if (!sceneSlider) 0f..storyProgress else range,
                valueRange = 0f..storyDistance,
                onValueChange = { range = it.start..it.endInclusive },
                enabled = sceneSlider,
                colors = if (sceneSlider) {
                    EaselSliderColors(thumb = Color.Red, activeTrack = Color.Red, inactiveTrack = Color.DarkGray)
                } else {
                    EaselSliderColors(thumb = Color.Transparent, activeTrack = Color.Green, inactiveTrack = Color.DarkGray)
                },
                modifier = Modifier.fillMaxWidth(),
            )

            AnimatedVisibility(visible = sceneSlider) {
                EaselSlider(
                    value = storyProgress,
                    valueRange = range.start.roundToInt().toFloat()..range.endInclusive.roundToInt().toFloat(),
                    onValueChange = {
                        job?.cancel()
                        job = coroutineScope.launch {
                            animatic.seek(it / storyDistance)
                            job = null
                        }
                    },
                    colors = EaselSliderColors(
                        thumb = Color.Green,
                        activeTrack = Color.Green,
                        inactiveTrack = Color.DarkGray,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
