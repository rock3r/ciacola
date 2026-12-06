package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size

/**
 * The part of a node's layout box that the node draws in, when a renderer draws less than the box.
 *
 * A node is laid out at its frame. Most renderers fill that box, but a code card whose `fit` is not
 * `fillWidth` hugs its code: it draws from the top-left corner of the frame and is only as wide as
 * its longest line. The renderer writes that size here, in document units from the top-left corner
 * of the box, before the node's own layer transform. Studio chrome (selection outline, resize
 * handles, hit testing, marquee, smart guides) and review targets clip the box to it, so they hug
 * what the audience sees. `null` means the node fills its box.
 *
 * The size is snapshot state, so a reader recomposes or redraws when the content changes size.
 */
@Stable
class NodeContentExtent {
    var size: Size? by mutableStateOf(null)

    /** Writes [next] only when it changed, so an unchanged layout pass does not invalidate readers. */
    fun update(next: Size?) {
        if (size != next) size = next
    }

    companion object {
        /**
         * [layout] clipped to [content] from its top-left corner. The clip only shrinks the box: a
         * content size larger than the box (for example code that overflows a narrow frame and is
         * clipped) leaves that axis at the box.
         */
        fun clip(layout: Rect, content: Size?): Rect {
            if (content == null) return layout
            val w = content.width.coerceIn(0f, layout.width)
            val h = content.height.coerceIn(0f, layout.height)
            return Rect(layout.left, layout.top, layout.left + w, layout.top + h)
        }
    }
}
