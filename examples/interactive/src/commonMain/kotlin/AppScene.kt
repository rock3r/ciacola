import androidx.compose.animation.core.ExperimentalTransitionApi
import androidx.compose.animation.core.createChildTransition
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.StoryboardBuilder
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.overlay.EaselOverlay
import dev.bnorm.storyboard.easel.overlay.OverlayNavigation
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.bnorm.storyboard.layout.template.RevealEach
import dev.bnorm.storyboard.layout.template.Body
import dev.bnorm.storyboard.layout.template.Header
import dev.bnorm.storyboard.toDpSize
import dev.bnorm.storyboard.toValue
import dev.bnorm.storyboard.example.shared.ExampleDivider
import dev.bnorm.storyboard.example.shared.ExampleTheme
import dev.bnorm.storyboard.example.shared.exampleDarkColors
import dev.bnorm.storyboard.text.Text

@OptIn(ExperimentalTransitionApi::class)
fun StoryboardBuilder.AppScene() {
    scene(frameCount = 4) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Header { Text("Application") }
            ExampleDivider(color = ExampleTheme.colors.primary, thickness = 4.dp)
            Body {
                Column(
                    Modifier.padding(vertical = 16.dp, horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    val animatic = rememberAnimatic { createStoryboard() }

                    RevealEach(transition.createChildTransition { it.toValue() }) {
                        item { Text("• Storyboard is ultimately just a Compose application.") }
                        item { Text("• Anything achievable with Compose, is possible in Storyboard!") }
                        item { Text("• You could even embed a Storyboard, in a Storyboard!") }
                        item {
                            ExampleTheme(colors = exampleDarkColors()) {
                                EaselOverlay(overlay = { OverlayNavigation(animatic) }) {
                                    Easel(
                                        animatic,
                                        modifier = Modifier.requiredSize(animatic.storyboard.format.toDpSize() / 3)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
