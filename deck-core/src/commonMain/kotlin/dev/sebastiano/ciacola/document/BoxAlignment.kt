package dev.sebastiano.ciacola.document

import androidx.compose.ui.Alignment

/** The place in a box that an `align` value names. Unknown values and `null` mean the top start corner. */
fun parseBoxAlignment(value: String?): Alignment = when (value?.lowercase()) {
    "topstart", "topleft" -> Alignment.TopStart
    "topcenter", "top" -> Alignment.TopCenter
    "topend", "topright" -> Alignment.TopEnd
    "centerstart", "centerleft", "left", "start" -> Alignment.CenterStart
    "center" -> Alignment.Center
    "centerend", "centerright", "right", "end" -> Alignment.CenterEnd
    "bottomstart", "bottomleft" -> Alignment.BottomStart
    "bottomcenter", "bottom" -> Alignment.BottomCenter
    "bottomend", "bottomright" -> Alignment.BottomEnd
    else -> Alignment.TopStart
}
