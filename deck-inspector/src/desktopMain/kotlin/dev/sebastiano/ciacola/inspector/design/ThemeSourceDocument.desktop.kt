package dev.sebastiano.ciacola.inspector.design

import dev.sebastiano.ciacola.document.CiacolaDocumentFormat
import dev.sebastiano.ciacola.document.CiacolaDocumentReader
import java.io.Closeable
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * The deck and the font files of a `.ciacola` document, for *Copy themes from another deck*. The font files are in a
 * temporary folder until [close]. Images stay in the document, because no theme needs them. *Paste Slide* asks for
 * them too.
 */
internal class ThemeSourceDocument private constructor(
    val deckText: String,
    /** Holds the fonts as the assets folder of the unpacked deck would. */
    val assetsDir: Path,
    private val folder: Path,
) : Closeable {
    override fun close() {
        folder.toFile().deleteRecursively()
    }

    companion object {
        private val FONT_EXTENSIONS = setOf("ttf", "otf", "ttc", "otc")

        /** Throws an [IOException] when [document] cannot be read. [withImages] unpacks every file of its assets folder. */
        fun open(document: Path, withImages: Boolean = false): ThemeSourceDocument = CiacolaDocumentReader.open(document).use { reader ->
            val deckText = reader.readDeck().decodeToString()
            val folder = Files.createTempDirectory("ciacola-themes-")
            var isOpen = false
            try {
                val assets = Files.createDirectory(folder.resolve("deck.assets"))
                for (entryName in reader.entryNames) {
                    val file = assets.resolve(pathOf(entryName, withImages) ?: continue).normalize()
                    if (!file.startsWith(assets)) throw IOException("A file is outside the document.")
                    Files.createDirectories(file.parent)
                    reader.openEntry(entryName).use { Files.copy(it, file) }
                }
                isOpen = true
                ThemeSourceDocument(deckText, assets, folder)
            } catch (e: InvalidPathException) {
                throw IOException("A font has a name that is not valid on this system.", e)
            } finally {
                if (!isOpen) folder.toFile().deleteRecursively()
            }
        }

        /**
         * Where the entry [name] is in the assets folder, or `null` when it is neither a font nor its license. With
         * [withImages], only an entry that is not from the assets folder has none.
         */
        private fun pathOf(name: String, withImages: Boolean): String? {
            if (name.startsWith(CiacolaDocumentFormat.FONTS_PREFIX)) return name
            if (!name.startsWith(CiacolaDocumentFormat.ASSETS_PREFIX)) return null
            val fileName = name.substringAfterLast('/')
            val isFont = fileName.substringAfterLast('.', "").lowercase() in FONT_EXTENSIONS
            return name.removePrefix(CiacolaDocumentFormat.ASSETS_PREFIX)
                .takeIf { withImages || isFont || fileName in DeckFontLicense.LICENSE_FILES }
        }
    }
}
