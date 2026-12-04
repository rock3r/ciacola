import androidx.compose.animation.core.ExperimentalTransitionApi
import androidx.compose.animation.core.createChildTransition
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.StoryboardBuilder
import dev.bnorm.storyboard.layout.template.RevealEach
import dev.bnorm.storyboard.layout.template.Body
import dev.bnorm.storyboard.layout.template.Header
import dev.bnorm.storyboard.toValue
import dev.bnorm.storyboard.example.shared.ExampleDivider
import dev.bnorm.storyboard.example.shared.ExampleTextField
import dev.bnorm.storyboard.example.shared.ExampleTheme
import dev.bnorm.storyboard.text.Text

@OptIn(ExperimentalTransitionApi::class)
fun StoryboardBuilder.TextFieldScene() {
    scene(frameCount = 3) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Header { Text("Text Fields") }
            ExampleDivider(color = ExampleTheme.colors.primary, thickness = 4.dp)
            Body {
                Column(
                    Modifier.padding(vertical = 16.dp, horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    val text = rememberTextFieldState("World")

                    RevealEach(transition.createChildTransition { it.toValue() }) {
                        item { Text("• Text fields can also be used directly in scenes.") }
                        item { ExampleTextField(text, label = { Text("Name") }) }
                        item { Text("• Hello, ${text.text}!") }
                    }
                }
            }
        }
    }
}