package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

/** The sticky selection header the Design and Animate panes share (#149). */
@OptIn(ExperimentalTestApi::class)
class InspectorHeaderTest {

    @Test
    fun contentDeepInThePaneFillsTheHostsHeaderAndClearsItWhenItLeaves() = runComposeUiTest {
        var showElement by mutableStateOf(true)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(320.dp, 400.dp)) {
                    InspectorHeaderHost(tag = "pane-header") {
                        Column {
                            if (showElement) {
                                InspectorHeaderContent(title = "Prose", subtitle = "Text morph", tag = "element-header")
                            } else {
                                InspectorHeaderContent(title = "Slide 1", subtitle = null, tag = "slide-header")
                            }
                        }
                    }
                }
            }
        }
        onNodeWithTag("element-header-title", useUnmergedTree = true).assertTextEquals("Prose")
        onNodeWithTag("element-header-subtitle", useUnmergedTree = true).assertTextEquals("Text morph")
        val headerTop = onNodeWithTag("pane-header", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
        assertEquals(0f, headerTop, "the header sits at the top of the pane, outside its scrolling content")

        showElement = false
        waitForIdle()
        onNodeWithTag("slide-header-title", useUnmergedTree = true).assertTextEquals("Slide 1")
        onNodeWithTag("element-header-title", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("slide-header-subtitle", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun withoutAHostTheHeaderDrawsWhereItIs() = runComposeUiTest {
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Column(Modifier.width(320.dp)) {
                    InspectorHeaderContent(title = "Prose", subtitle = "Text", tag = "inline")
                }
            }
        }
        onNodeWithTag("inline-title", useUnmergedTree = true).assertTextEquals("Prose")
    }
}
