package dev.sebastiano.ciacola.ui

import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

/** The one place Studio writes plain text to the AWT system clipboard. */
object DesktopClipboard {

    /**
     * Puts [text] on the system clipboard. Returns `false` when there is no clipboard (for example
     * in a headless run) or the clipboard refuses the write.
     */
    fun copyText(text: String): Boolean = runCatching {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
    }.isSuccess
}
