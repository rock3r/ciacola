package dev.sebastiano.ciacola.inspector.element

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ExperimentalComposeRuntimeApi
import androidx.compose.runtime.RecomposeScope
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.tooling.CompositionObserver
import androidx.compose.runtime.tooling.ObservableComposition
import androidx.compose.runtime.tooling.setObserver
import java.util.concurrent.atomic.AtomicInteger

/** Counts every recompose scope that runs in the composition where [Attach] is called. */
@OptIn(ExperimentalComposeRuntimeApi::class)
internal class ScopeCounter : CompositionObserver {
    val scopes = AtomicInteger()

    @Composable
    fun Attach() {
        val composition = currentComposer.composition
        DisposableEffect(composition) {
            val handle = composition.setObserver(this@ScopeCounter)
            onDispose { handle?.dispose() }
        }
    }

    override fun onScopeEnter(scope: RecomposeScope) {
        scopes.incrementAndGet()
    }

    override fun onBeginComposition(composition: ObservableComposition) = Unit
    override fun onEndComposition(composition: ObservableComposition) = Unit
    override fun onReadInScope(scope: RecomposeScope, value: Any) = Unit
    override fun onScopeExit(scope: RecomposeScope) = Unit
    override fun onScopeInvalidated(scope: RecomposeScope, value: Any?) = Unit
    override fun onScopeDisposed(scope: RecomposeScope) = Unit
}
