import androidx.compose.ui.window.application
import dev.bnorm.storyboard.easel.DesktopEasel
import dev.bnorm.storyboard.example.shared.ExampleTheme
import dev.bnorm.storyboard.example.shared.exampleDarkColors

fun main() {
    application {
        ExampleTheme(colors = exampleDarkColors()) {
            DesktopEasel { createStoryboard() }
        }
    }
}
