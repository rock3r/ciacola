package dev.sebastiano.ciacola.ui

import androidx.compose.ui.input.pointer.PointerIcon
import java.awt.Cursor
import java.util.concurrent.ConcurrentHashMap

/**
 * Cached pointer icons for the AWT predefined cursors. Each icon is made once, so a composable can
 * read one on every composition without allocating a new [PointerIcon] and [Cursor].
 */
object StudioPointerIcons {

    private val predefinedIcons = ConcurrentHashMap<Int, PointerIcon>()

    /** Left-right resize, for column splitters and horizontal scrub handles. */
    val HorizontalResize: PointerIcon
        get() = predefined(Cursor.E_RESIZE_CURSOR)

    /** Up-down resize, for row splitters. */
    val VerticalResize: PointerIcon
        get() = predefined(Cursor.N_RESIZE_CURSOR)

    /** Four-way move, for dragging a surface. */
    val Move: PointerIcon
        get() = predefined(Cursor.MOVE_CURSOR)

    /** The cached icon for the AWT predefined cursor [cursorType] (one of the `Cursor.*_CURSOR` values). */
    fun predefined(cursorType: Int): PointerIcon =
        predefinedIcons.getOrPut(cursorType) { PointerIcon(Cursor.getPredefinedCursor(cursorType)) }
}
