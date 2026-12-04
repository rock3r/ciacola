package dev.sebastiano.ciacola.core.logging

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.DefaultWindowExceptionHandlerFactory
import androidx.compose.ui.window.WindowExceptionHandler
import androidx.compose.ui.window.WindowExceptionHandlerFactory
import java.awt.Window

/**
 * A [WindowExceptionHandlerFactory] that writes the full stack trace of a window crash to the app
 * log first, then hands the exception to [delegate], which by default shows Compose's error dialog
 * and closes the window as before.
 *
 * The log names the window by its class only: window titles can contain deck names.
 */
@OptIn(ExperimentalComposeUiApi::class)
class LoggingWindowExceptionHandlerFactory(
    private val delegate: WindowExceptionHandlerFactory = DefaultWindowExceptionHandlerFactory,
) : WindowExceptionHandlerFactory {
    override fun exceptionHandler(window: Window): WindowExceptionHandler {
        val delegateHandler = delegate.exceptionHandler(window)
        val windowKind = window.javaClass.simpleName.ifEmpty { window.javaClass.name }
        return WindowExceptionHandler { throwable ->
            CiacolaLogging.logUncaught("Uncaught exception in a Compose window ($windowKind)", throwable)
            delegateHandler.onException(throwable)
        }
    }
}
