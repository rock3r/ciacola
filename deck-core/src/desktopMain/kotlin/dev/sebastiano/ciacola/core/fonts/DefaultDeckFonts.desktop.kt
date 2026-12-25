package dev.sebastiano.ciacola.core.fonts

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.LoadedFont

internal actual fun bundledFontFamily(declarations: List<DeckFontDeclaration>): FontFamily {
    val loader = ClasspathFontResourceLoader()
    return FontFamily(
        declarations.map { face ->
            val src = checkNotNull(face.src) { "A bundled font needs a file" }
            LoadedFont(
                identity = "default:$src",
                getData = { checkNotNull(loader.load(src)) { "Missing bundled font $src" } },
                weight = FontWeight(face.weight ?: 400),
                style = if (face.italic) FontStyle.Italic else FontStyle.Normal,
            )
        },
    )
}
