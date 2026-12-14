package dev.bnorm.storyboard.easel

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.text.Text
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The composable that calls [rememberAnimatic] holds an app's whole window tree in Ciacola. Stepping
 * through the deck must recompose the stage, not that caller (#228). The animatic's transition reads
 * its current and target state while composing, so it lives in a recompose scope of its own.
 */
@OptIn(ExperimentalTestApi::class)
class AnimaticCallerRecompositionTest {

    private val deck = Storyboard.build(title = "CallerRecomposition") {
        repeat(2) { scene ->
            scene(frames = listOf(0, 1, 2)) { Text("scene $scene") }
        }
    }

    @Test
    fun steppingAndJumpingDoNotRecomposeTheCaller() = runComposeUiTest {
        var callerCompositions = 0
        lateinit var animatic: Animatic
        lateinit var scope: CoroutineScope
        setContent {
            callerCompositions++
            scope = rememberCoroutineScope()
            animatic = rememberAnimatic(storyboard = { deck })
            Box(Modifier.size(320.dp, 180.dp)) { Easel(animatic) }
        }
        waitForIdle()
        val before = callerCompositions

        repeat(4) {
            runOnIdle { scope.launch { animatic.advance(AdvanceDirection.Forward) } }
            waitForIdle()
        }
        assertEquals(Storyboard.Index(1, 1), animatic.currentIndex, "four steps forward from the start")
        runOnIdle { scope.launch { animatic.jumpTo(Storyboard.Index(0, 1)) } }
        waitForIdle()
        assertEquals(Storyboard.Index(0, 1), animatic.currentIndex)

        assertEquals(before, callerCompositions, "navigation must not recompose the caller of rememberAnimatic")
    }
}
