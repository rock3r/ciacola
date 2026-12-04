import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.ComposeViewport
import dev.bnorm.storyboard.easel.WebEasel
import dev.bnorm.storyboard.example.shared.ExampleTheme
import dev.bnorm.storyboard.example.shared.exampleLightColors

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    ComposeViewport("composeApp") {
        ExampleTheme(colors = exampleLightColors(background = Color.Gray)) {
            WebEasel { createStoryboard() }
        }
    }
}
