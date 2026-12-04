import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import dev.bnorm.storyboard.StoryboardBuilder
import dev.bnorm.storyboard.example.shared.ExampleTheme
import dev.bnorm.storyboard.text.Text

fun StoryboardBuilder.NextScene() {
    scene {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            Text("What will you build?", fontSize = ExampleTheme.typography.h2.fontSize)
        }
    }
}
