import androidx.compose.ui.graphics.Color
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.SceneFormat
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.example.shared.ExampleSurface
import dev.bnorm.storyboard.example.shared.ExampleTheme
import dev.bnorm.storyboard.example.shared.exampleDarkColors

fun createStoryboard(): Storyboard {
    return Storyboard.build(
        title = "Basic Storyboard",
        format = SceneFormat.Default,
        decorator = theme,
    ) {
        NavigationScene()
        StateScene()
        AnimationScene()
        CodeScene()
        WarpScene()
    }
}

private val theme = ContentDecorator { content ->
    val colors = exampleDarkColors(
        background = Color.Black,
        surface = Color(0xFF1E1F22),
        onBackground = Color(0xFFBCBEC4),
        primary = Color(0xFF7F51FF),
        primaryVariant = Color(0xFF7E53FE),
        secondary = Color(0xFFFDB60D),
    )

    ExampleTheme(colors) {
        ExampleSurface {
            content()
        }
    }
}
