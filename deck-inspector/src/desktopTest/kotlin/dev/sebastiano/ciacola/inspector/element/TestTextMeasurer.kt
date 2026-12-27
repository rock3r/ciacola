package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.bnorm.storyboard.easel.export.OffscreenSceneThread

/** A [TextMeasurer] for tests without a window. Compose has a text engine only after its first scene. */
internal fun testTextMeasurer(): TextMeasurer = TextMeasurer(fontFamilies, Density(1f), LayoutDirection.Ltr)

private val fontFamilies by lazy {
    OffscreenSceneThread.invokeAndWait {
        val scene = ImageComposeScene(width = 1, height = 1, density = Density(1f)) {}
        try {
            scene.render(0L)
        } finally {
            scene.close()
        }
    }
    createFontFamilyResolver()
}
