package dev.sebastiano.ciacola.ui

import java.awt.Toolkit
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException

/**
 * The clipboard that Studio reads media from, and marks when elements are copied. No call throws: a missing
 * clipboard (a headless run) is empty, and so is one that another app holds at that moment.
 */
interface StudioClipboard {
    /** The kinds of data on the clipboard. Does not read the data, so it is fast enough for the UI thread. */
    fun flavors(): List<DataFlavor>

    /** What is on the clipboard, or `null`. This can read all the data at once: call it off the UI thread. */
    fun contents(): Transferable?

    /** Puts [transferable] on the clipboard, or returns `false`. */
    fun write(transferable: Transferable): Boolean

    /** No clipboard. A workspace starts with it, so only the app itself uses the system's. */
    object None : StudioClipboard {
        override fun flavors(): List<DataFlavor> = emptyList()

        override fun contents(): Transferable? = null

        override fun write(transferable: Transferable): Boolean = false
    }

    /** The clipboard of the operating system. */
    object System : StudioClipboard {
        private val clipboard: Clipboard get() = Toolkit.getDefaultToolkit().systemClipboard

        override fun flavors(): List<DataFlavor> = runCatching { clipboard.availableDataFlavors.toList() }.getOrDefault(emptyList())

        override fun contents(): Transferable? = runCatching { clipboard.getContents(null) }.getOrNull()

        override fun write(transferable: Transferable): Boolean = runCatching { clipboard.setContents(transferable, null) }.isSuccess
    }
}

/**
 * Says that elements were copied in Studio, and holds only the [id] of that copy. The elements themselves stay
 * in Studio. Other apps do not know its kind of data, so they paste nothing.
 */
class CopiedElementsMarker(val id: String) : Transferable {
    override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(flavor)

    override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean = flavor == Companion.flavor

    override fun getTransferData(flavor: DataFlavor?): Any {
        if (!isDataFlavorSupported(flavor)) throw UnsupportedFlavorException(flavor)
        return id
    }

    companion object {
        /** A text, not an object of Studio's own: the clipboard stores a copy of it for other apps. */
        val flavor: DataFlavor = DataFlavor("application/x-ciacola-elements; class=java.lang.String", "Ciacola elements")
    }
}
