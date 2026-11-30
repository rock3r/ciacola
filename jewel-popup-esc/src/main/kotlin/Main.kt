// Jewel-only repro: with Jewel's native popup renderer, Esc never reaches a key handler set as a
// modifier on a focusable PopupContainer's content. The same handler passed as
// PopupContainer(onPreviewKeyEvent = ...) works.
//
// Every Esc the app receives, and the window that got it, is logged in the window and on stdout.
// Manual: ./gradlew run, open popup A, click inside it, press Esc: A stays open. Do the same with B:
// B closes. Automatic: ./gradlew run --args=--auto sends Esc to each popup's window and prints the
// result, then exits.

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.application
import java.awt.AWTEvent
import java.awt.Toolkit
import java.awt.Window as AwtWindow
import java.awt.event.AWTEventListener
import javax.swing.SwingUtilities
import java.awt.event.KeyEvent as AwtKeyEvent
import kotlin.system.exitProcess
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.JewelFlags
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme
import org.jetbrains.jewel.intui.standalone.theme.darkThemeDefinition
import org.jetbrains.jewel.intui.standalone.theme.default
import org.jetbrains.jewel.intui.standalone.window.Window
import org.jetbrains.jewel.ui.ComponentStyling
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.LocalPopupRenderer
import org.jetbrains.jewel.ui.component.PopupContainer
import org.jetbrains.jewel.ui.component.Text

private fun KeyEvent.isEscDown() = key == Key.Escape && type == KeyEventType.KeyDown

@OptIn(ExperimentalJewelApi::class)
fun main(args: Array<String>) {
    val auto = "--auto" in args
    JewelFlags.useCustomPopupRenderer = true
    application {
        IntUiTheme(JewelTheme.darkThemeDefinition(), ComponentStyling.default()) {
            Window(onCloseRequest = ::exitApplication, title = "Jewel Esc repro (Jewel 0.42)") {
                var aOpen by remember { mutableStateOf(false) }
                var bOpen by remember { mutableStateOf(false) }
                val log = remember { mutableStateListOf<String>() }
                fun note(line: String) {
                    log += line
                    println(line)
                }

                // Logs every Esc the app receives, before any popup handles it, so a recording shows
                // that the key reached the app and which window had the keyboard.
                DisposableEffect(Unit) {
                    val listener = AWTEventListener { e ->
                        if (e is AwtKeyEvent && e.id == AwtKeyEvent.KEY_PRESSED && e.keyCode == AwtKeyEvent.VK_ESCAPE) {
                            val target = e.component as? AwtWindow ?: SwingUtilities.getWindowAncestor(e.component)
                            val where = if (target === window) "main window" else "popup window"
                            note("Esc pressed (received by the $where)")
                        }
                    }
                    Toolkit.getDefaultToolkit().addAWTEventListener(listener, AWTEvent.KEY_EVENT_MASK)
                    onDispose { Toolkit.getDefaultToolkit().removeAWTEventListener(listener) }
                }

                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Popup renderer: ${LocalPopupRenderer.current::class.qualifiedName}")
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box {
                            DefaultButton(onClick = { aOpen = true }) { Text("A: Esc handler on content") }
                            if (aOpen) {
                                PopupContainer(
                                    onDismissRequest = { aOpen = false; note("A dismissed by onDismissRequest") },
                                    horizontalAlignment = Alignment.Start,
                                    popupProperties = PopupProperties(focusable = true, dismissOnBackPress = false),
                                    modifier = Modifier.width(260.dp).onPreviewKeyEvent { ev ->
                                        if (ev.isEscDown()) {
                                            aOpen = false
                                            note("A closed by Esc")
                                            true
                                        } else {
                                            false
                                        }
                                    },
                                ) { PopupBody("A: handler is Modifier.onPreviewKeyEvent on the content") }
                            }
                        }
                        Box {
                            DefaultButton(onClick = { bOpen = true }) { Text("B: Esc handler on PopupContainer") }
                            if (bOpen) {
                                PopupContainer(
                                    onDismissRequest = { bOpen = false; note("B dismissed by onDismissRequest") },
                                    horizontalAlignment = Alignment.Start,
                                    popupProperties = PopupProperties(focusable = true, dismissOnBackPress = false),
                                    modifier = Modifier.width(260.dp),
                                    onPreviewKeyEvent = { ev ->
                                        if (ev.isEscDown()) {
                                            bOpen = false
                                            note("B closed by Esc")
                                            true
                                        } else {
                                            false
                                        }
                                    },
                                ) { PopupBody("B: handler is PopupContainer(onPreviewKeyEvent = ...)") }
                            }
                        }
                    }
                    log.forEach { Text(it, color = Color(0xFF1E1E1E), fontSize = 15.sp) }
                }

                if (auto) {
                    LaunchedEffect(Unit) {
                        for (name in listOf("A", "B")) {
                            if (name == "A") aOpen = true else bOpen = true
                            delay(1_500)
                            val popup = window.ownedWindows.firstOrNull(AwtWindow::isShowing)
                            if (popup == null) {
                                note("$name: no popup window found")
                                continue
                            }
                            note("$name: popup window is ${popup::class.qualifiedName}; sending Esc")
                            val target = popup.mostRecentFocusOwner ?: popup
                            // Posted rather than dispatched directly, so it goes through the focus manager like a real key.
                            Toolkit.getDefaultToolkit().systemEventQueue.postEvent(
                                AwtKeyEvent(target, AwtKeyEvent.KEY_PRESSED, System.currentTimeMillis(), 0, AwtKeyEvent.VK_ESCAPE, AwtKeyEvent.CHAR_UNDEFINED),
                            )
                            delay(1_000)
                            val stillOpen = if (name == "A") aOpen else bOpen
                            note("$name: ${if (stillOpen) "STILL OPEN after Esc" else "closed after Esc"}")
                            aOpen = false
                            bOpen = false
                            delay(500)
                        }
                        delay(1_500)
                        exitProcess(0)
                    }
                }
            }
        }
    }
}

@Composable
private fun PopupBody(label: String) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Column(Modifier.padding(12.dp).focusRequester(focus).focusable()) {
        Text(label)
        Text("Press Esc")
    }
}
