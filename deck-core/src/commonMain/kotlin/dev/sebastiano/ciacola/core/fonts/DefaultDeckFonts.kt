package dev.sebastiano.ciacola.core.fonts

import androidx.compose.ui.text.font.FontFamily

/**
 * The fonts of deck text that names none: [SANS_NAME], and [MONO_NAME] for code. Both come with
 * Ciacola, so such text looks the same on every computer. A deck does not have to declare them.
 */
object DefaultDeckFonts {
    const val SANS_NAME: String = "Inter"
    const val MONO_NAME: String = "JetBrains Mono"

    val sans: FontFamily by lazy { bundledFontFamily(BundledFontCatalog.Inter) }
    val mono: FontFamily by lazy { bundledFontFamily(BundledFontCatalog.JetBrainsMono) }
}

/** The family with the bundled faces of [declarations]. Each file loads when text first needs it. */
internal expect fun bundledFontFamily(declarations: List<DeckFontDeclaration>): FontFamily
