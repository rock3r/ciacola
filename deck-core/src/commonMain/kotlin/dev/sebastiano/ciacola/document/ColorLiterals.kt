package dev.sebastiano.ciacola.document

import androidx.compose.ui.graphics.Color

/**
 * Colour literals as decks write them in themes, palettes and fills. The renderer and the Studio
 * swatches both parse literals here, so they always agree on what a literal means.
 */
object ColorLiterals {
    /**
     * [raw] with a short `#RGB` or `#ARGB` written as `#RRGGBB` or `#AARRGGBB`; any other text comes
     * back as it is. The colour arguments of effects are read only in the long form.
     */
    fun withLongHex(raw: String): String {
        val text = raw.trim()
        if (!text.startsWith('#') || text.length !in 4..5) return raw
        return "#" + text.drop(1).map { "$it$it" }.joinToString("")
    }

    /** Parses `#RGB`, `#ARGB`, `#RRGGBB`, `#AARRGGBB`, `rgb(...)`, or `rgba(...)` color literals. */
    fun parse(raw: String): Color? {
        val s = raw.trim()
        if (s.startsWith("#")) {
            val hex = s.substring(1)
            return when (hex.length) {
                3 -> {
                    val r = hex[0].digitToIntOrNull(16) ?: return null
                    val g = hex[1].digitToIntOrNull(16) ?: return null
                    val b = hex[2].digitToIntOrNull(16) ?: return null
                    Color(red = r * 17, green = g * 17, blue = b * 17, alpha = 255)
                }
                4 -> {
                    val a = hex[0].digitToIntOrNull(16) ?: return null
                    val r = hex[1].digitToIntOrNull(16) ?: return null
                    val g = hex[2].digitToIntOrNull(16) ?: return null
                    val b = hex[3].digitToIntOrNull(16) ?: return null
                    Color(red = r * 17, green = g * 17, blue = b * 17, alpha = a * 17)
                }
                6 -> {
                    val rgb = hex.toLongOrNull(16) ?: return null
                    Color((0xFF000000L or rgb).toInt())
                }
                8 -> {
                    val argb = hex.toLongOrNull(16) ?: return null
                    Color(argb.toInt())
                }
                else -> null
            }
        }
        if (s.startsWith("rgba(", ignoreCase = true) && s.endsWith(")")) {
            val parts = s.substring(5, s.length - 1).split(',').map { it.trim() }
            if (parts.size != 4) return null
            val r = parts[0].toFloatOrNull()?.coerceIn(0f, 255f) ?: return null
            val g = parts[1].toFloatOrNull()?.coerceIn(0f, 255f) ?: return null
            val b = parts[2].toFloatOrNull()?.coerceIn(0f, 255f) ?: return null
            val aRaw = parts[3].toFloatOrNull() ?: return null
            val a = if (aRaw > 1f) (aRaw / 255f).coerceIn(0f, 1f) else aRaw.coerceIn(0f, 1f)
            return Color(red = r / 255f, green = g / 255f, blue = b / 255f, alpha = a)
        }
        if (s.startsWith("rgb(", ignoreCase = true) && s.endsWith(")")) {
            val parts = s.substring(4, s.length - 1).split(',').map { it.trim() }
            if (parts.size != 3) return null
            val r = parts[0].toFloatOrNull()?.coerceIn(0f, 255f) ?: return null
            val g = parts[1].toFloatOrNull()?.coerceIn(0f, 255f) ?: return null
            val b = parts[2].toFloatOrNull()?.coerceIn(0f, 255f) ?: return null
            return Color(red = r / 255f, green = g / 255f, blue = b / 255f, alpha = 1f)
        }
        return null
    }
}
