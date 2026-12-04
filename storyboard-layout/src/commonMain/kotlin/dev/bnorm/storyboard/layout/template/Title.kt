package dev.bnorm.storyboard.layout.template

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import dev.bnorm.storyboard.text.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
fun Title(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(modifier) {
        ProvideTextStyle(LocalTemplateStyle.current.title) {
            content()
        }
    }
}

private object SharedTitleKey

@Composable
context(animatedVisibilityScope: AnimatedVisibilityScope, sharedTransitionScope: SharedTransitionScope)
fun SharedTitle(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    with(sharedTransitionScope) {
        Title(
            modifier = modifier.sharedElement(
                sharedContentState = rememberSharedContentState(SharedTitleKey),
                animatedVisibilityScope = animatedVisibilityScope,
            ),
            content = content
        )
    }
}
