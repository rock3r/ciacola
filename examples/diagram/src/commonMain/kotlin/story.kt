import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.SceneFormat
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.example.shared.ExampleSurface
import dev.bnorm.storyboard.example.shared.ExampleTheme
import dev.bnorm.storyboard.example.shared.exampleLightColors

fun createStoryboard(): Storyboard {
    return Storyboard.build(
        title = "Diagram Storyboard",
        format = SceneFormat.Default,
        decorator = theme,
    ) {
        ConnectedTree()
    }
}

private val theme = ContentDecorator { content ->
    val colors = exampleLightColors()
    ExampleTheme(colors) {
        ExampleSurface {
            content()
        }
    }
}
