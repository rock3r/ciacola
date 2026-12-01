package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import java.awt.GraphicsEnvironment
import javax.swing.JComponent
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.JewelFlags
import org.jetbrains.jewel.foundation.LocalComponent
import org.jetbrains.jewel.ui.component.LocalPopupRenderer
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.PopupRenderer
import org.jetbrains.jewel.ui.component.Text

@OptIn(ExperimentalTestApi::class, ExperimentalJewelApi::class)
class JewelNativePopupsTest {

    @Test
    fun headlessComposeUiTestKeepsDefaultPopupRendererAndRunsPopupMenuCleanly() = runComposeUiTest {
        val previousFlag = JewelFlags.useCustomPopupRenderer
        try {
            JewelFlags.useCustomPopupRenderer = false
            var observedRenderer: PopupRenderer? = null
            var open by mutableStateOf(false)
            var clicked by mutableStateOf(false)

            setContent {
                CiacolaJewelTheme(isDark = true) {
                    observedRenderer = LocalPopupRenderer.current
                    Box(Modifier.size(300.dp, 200.dp)) {
                        if (open) {
                            PopupMenu(
                                onDismissRequest = {
                                    open = false
                                    true
                                },
                                horizontalAlignment = Alignment.Start,
                                popupProperties = PopupProperties(focusable = true),
                            ) {
                                selectableItem(
                                    selected = false,
                                    onClick = {
                                        open = false
                                        clicked = true
                                    },
                                ) {
                                    Text("Action", modifier = Modifier.testTag("menu-action-item"))
                                }
                            }
                        }
                    }
                }
            }
            waitForIdle()
            assertNotNull(observedRenderer)
            assertFalse(JewelFlags.useCustomPopupRenderer)

            open = true
            waitForIdle()
            onNodeWithTag("menu-action-item", useUnmergedTree = true).performClick()
            waitForIdle()
            assertTrue(clicked)
        } finally {
            JewelFlags.useCustomPopupRenderer = previousFlag
        }
    }

    @Test
    fun customPopupRendererFlagFallsBackCleanlyInHeadlessComposeUiTest() = runComposeUiTest {
        val previousFlag = JewelFlags.useCustomPopupRenderer
        try {
            JewelFlags.useCustomPopupRenderer = true
            var open by mutableStateOf(true)
            var clicked by mutableStateOf(false)

            setContent {
                CiacolaJewelTheme(isDark = false) {
                    Box(Modifier.size(300.dp, 200.dp)) {
                        if (open) {
                            PopupMenu(
                                onDismissRequest = {
                                    open = false
                                    true
                                },
                                horizontalAlignment = Alignment.Start,
                                popupProperties = PopupProperties(focusable = true),
                            ) {
                                selectableItem(
                                    selected = false,
                                    onClick = {
                                        open = false
                                        clicked = true
                                    },
                                ) {
                                    Text("Fallback Action", modifier = Modifier.testTag("fallback-item"))
                                }
                            }
                        }
                    }
                }
            }
            waitForIdle()
            onNodeWithTag("fallback-item", useUnmergedTree = true).performClick()
            waitForIdle()
            assertTrue(clicked)
        } finally {
            JewelFlags.useCustomPopupRenderer = previousFlag
        }
    }

    @Test
    fun ciacolaJewelWindowProvidesLocalComponentAndCustomPopupRendererWithoutTouchingTheGlobalFlag() = runComposeUiTest {
        if (GraphicsEnvironment.isHeadless()) return@runComposeUiTest
        val previousFlag = JewelFlags.useCustomPopupRenderer
        try {
            // main() sets the flag once at startup; composing a window must never flip it.
            JewelFlags.useCustomPopupRenderer = false
            var observedComponent: JComponent? = null
            var observedWindow: java.awt.Window? = null
            var defaultRenderer: PopupRenderer? = null
            var windowRenderer: PopupRenderer? = null
            var observedFlag = true

            setContent {
                CiacolaJewelTheme(isDark = true) {
                    defaultRenderer = LocalPopupRenderer.current
                    CiacolaJewelWindow(
                        onCloseRequest = {},
                        visible = false,
                        title = "Popup Wiring Test",
                    ) {
                        observedWindow = window
                        observedComponent = LocalComponent.current
                        windowRenderer = LocalPopupRenderer.current
                        observedFlag = JewelFlags.useCustomPopupRenderer
                    }
                }
            }
            waitForIdle()

            val component = assertNotNull(observedComponent, "CiacolaJewelWindow must provide LocalComponent")
            assertSame(observedWindow, SwingUtilities.getWindowAncestor(component))
            assertNotNull(windowRenderer)
            assertTrue(
                windowRenderer !== defaultRenderer,
                "CiacolaJewelWindow must override LocalPopupRenderer from DefaultPopupRenderer ($defaultRenderer) to JDialogRenderer ($windowRenderer)",
            )
            assertFalse(observedFlag, "CiacolaJewelWindow must not set the global JewelFlags.useCustomPopupRenderer")
        } finally {
            JewelFlags.useCustomPopupRenderer = previousFlag
        }
    }
}
