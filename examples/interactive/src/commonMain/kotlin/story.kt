import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.example.shared.ExampleSurface

fun createStoryboard(): Storyboard {
    return Storyboard.build(
        title = "Interactive Storyboard",
        decorator = theme,
    ) {
        ButtonScene()
        TextFieldScene()
        HttpClientScene()
        AppScene()
        NextScene()
    }
}

private val theme = ContentDecorator { content ->
    ExampleSurface {
        content()
    }
}
