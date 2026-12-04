package dev.bnorm.storyboard.layout.template

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import dev.bnorm.storyboard.text.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
fun Header(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(modifier.fillMaxWidth()) {
        ProvideTextStyle(LocalTemplateStyle.current.header) {
            content()
        }
    }
}

private object SharedHeaderKey

@Composable
context(animatedVisibilityScope: AnimatedVisibilityScope, sharedTransitionScope: SharedTransitionScope)
fun SharedHeader(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    with(sharedTransitionScope) {
        Header(
            modifier = modifier.sharedElement(
                sharedContentState = rememberSharedContentState(SharedHeaderKey),
                animatedVisibilityScope = animatedVisibilityScope,
            ),
            content = content
        )
    }
}
