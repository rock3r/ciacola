import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.application
import dev.bnorm.storyboard.easel.DesktopEasel
import dev.bnorm.storyboard.example.shared.ExampleTheme
import dev.bnorm.storyboard.example.shared.exampleLightColors

fun main() {
    application {
        ExampleTheme(colors = exampleLightColors(background = Color.Gray)) {
            DesktopEasel { createStoryboard() }
        }
    }
}
