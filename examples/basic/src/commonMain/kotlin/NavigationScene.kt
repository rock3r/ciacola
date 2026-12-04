import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.StoryboardBuilder
import dev.bnorm.storyboard.easel.assist.SceneCaption
import dev.bnorm.storyboard.layout.template.Body
import dev.bnorm.storyboard.layout.template.Header
import dev.bnorm.storyboard.toValue
import dev.bnorm.storyboard.example.shared.ExampleDivider
import dev.bnorm.storyboard.example.shared.ExampleTheme
import dev.bnorm.storyboard.text.Text

fun StoryboardBuilder.NavigationScene() = scene(
    frameCount = 5,
) {
    val currentState = transition.currentState.toValue()

    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Header { Text("Navigation") }
        ExampleDivider(color = ExampleTheme.colors.primary)
        Body {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Advance scene with right and left arrow keys.")
                if (currentState >= 1) Text("    • Scenes can also be advanced with the mouse.")
                if (currentState >= 3) Text("    • Press 'Esc' to see the overview! (arrows to navigate and 'Enter' to open scene)")
                if (currentState >= 4) Text("    • Press 'F2' to see next scene preview and captions. (Desktop only!)")
            }

            if (currentState >= 2) {
                Text("Down here!", style = ExampleTheme.typography.h6, modifier = Modifier.align(Alignment.BottomEnd))
            }
        }
    }

    SceneCaption {
        Text("Hello! I'm a caption!")
    }
}
