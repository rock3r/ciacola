package dev.bnorm.storyboard.easel.export

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.SceneMode

/**
 * The slide of [animatic] in the middle of a picture or video, as a presentation shows it. When the picture
 * has another shape than the slide, the rest of it is black.
 */
@Composable
fun CenteredEasel(animatic: Animatic) {
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        // No black behind the slide: one with a transparent background keeps it in a PNG.
        Easel(animatic, SceneMode.Preview, Modifier.drawBehind { drawRect(Color.Transparent, blendMode = BlendMode.Clear) })
    }
}
