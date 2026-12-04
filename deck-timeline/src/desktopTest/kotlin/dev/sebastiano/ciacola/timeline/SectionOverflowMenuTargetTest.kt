package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test

/** The Timing section's "More actions" menu belongs to one track: switching track closes it (#230). */
@OptIn(ExperimentalTestApi::class)
class SectionOverflowMenuTargetTest {
    @Test
    fun switchingTheTargetClosesAnOpenMenu() = runComposeUiTest {
        var trackId by mutableStateOf("track-a")
        setContent {
            CiacolaJewelTheme(isDark = false) {
                Box(Modifier.size(300.dp, 200.dp)) {
                    SectionOverflowMenu(
                        tag = "track",
                        targetKey = trackId,
                        items = listOf(Triple("Delete animation", "menu-delete", {})),
                    )
                }
            }
        }
        onNodeWithTag("ciacola-animate-overflow-track").performClick()
        waitForIdle()
        onNodeWithTag("menu-delete", useUnmergedTree = true).assertExists()

        trackId = "track-b"
        waitForIdle()

        onNodeWithTag("menu-delete", useUnmergedTree = true).assertDoesNotExist()
    }
}
