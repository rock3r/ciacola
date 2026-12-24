package dev.sebastiano.ciacola.inspector.design

import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontLicense
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalog
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckFontReference
import dev.sebastiano.ciacola.document.DeckFontReferences
import dev.sebastiano.ciacola.document.DeckFontRemoval
import java.awt.Desktop
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path

/** The license of a deck font family: its name and the page that holds its text. */
data class DeckFontLicense(val name: String, val url: String) {
    companion object {
        val Ofl = DeckFontLicense("SIL Open Font License 1.1", "https://openfontlicense.org/")
        val Apache = DeckFontLicense("Apache License 2.0", "https://www.apache.org/licenses/LICENSE-2.0")
        val Ufl = DeckFontLicense("Ubuntu Font Licence 1.0", "https://ubuntu.com/legal/font-licence")

        fun of(license: GoogleFontLicense): DeckFontLicense = when (license) {
            GoogleFontLicense.Ofl -> Ofl
            GoogleFontLicense.Apache -> Apache
            GoogleFontLicense.Ufl -> Ufl
        }

        /**
         * The license of a family whose faces load from [files], or `null` when Ciacola cannot tell.
         *
         * The license file next to the faces comes first: the Google Fonts embedder copies `OFL.txt`,
         * `UFL.txt` or `LICENSE.txt` there. `LICENSE.txt` names more than one license, so its text
         * decides. Without a license file, the family's entry in the offline Google Fonts [catalog]
         * decides, which also covers the families built into Ciacola.
         */
        fun find(family: String, files: List<Path>, catalog: () -> GoogleFontsCatalog?): DeckFontLicense? {
            for (dir in files.mapNotNull { it.parent }.distinct()) {
                for (name in LICENSE_FILES) {
                    val file = dir.resolve(name)
                    if (Files.isRegularFile(file)) fromLicenseFile(file)?.let { return it }
                }
            }
            return catalog()?.family(family)?.license?.let(::of)
        }

        /** The license that the text of [file] states, or, for an unknown text, the one its name implies. */
        internal fun fromLicenseFile(file: Path): DeckFontLicense? {
            val head = runCatching {
                Files.newInputStream(file).use { String(it.readNBytes(4096), Charsets.UTF_8) }
            }.getOrNull().orEmpty().uppercase()
            return when {
                "SIL OPEN FONT LICENSE" in head -> Ofl
                "APACHE LICENSE" in head -> Apache
                "UBUNTU FONT LICENCE" in head -> Ufl
                file.fileName.toString() == "OFL.txt" -> Ofl
                file.fileName.toString() == "UFL.txt" -> Ufl
                else -> null
            }
        }

        internal val LICENSE_FILES = listOf("OFL.txt", "UFL.txt", "LICENSE.txt", "LICENSE")
    }
}

/** Opens [url] in the default browser. Does nothing on a platform that cannot open a browser. */
internal fun openExternalUrl(url: String) {
    if (!Desktop.isDesktopSupported()) return
    val desktop = Desktop.getDesktop()
    if (desktop.isSupported(Desktop.Action.BROWSE)) runCatching { desktop.browse(URI(url)) }
}

/**
 * Why the deck cannot drop [family] yet, in a short sentence for the Deck fonts details popover, or
 * `null` when nothing uses it. It lists the uses that [DeckFontReferences] finds, in the same order
 * the author meets them: theme roles, text, glyph particles, Build Steps, Font cycles, then the
 * fonts that fall back to it.
 */
internal fun deckFontUseSummary(document: DeckDocument, family: String, inUse: Boolean): String? {
    if (!inUse) return null
    val refs = DeckFontReferences.of(document).filter { DeckFontRemoval.drawsWith(document, it, family) }
    fun count(kind: DeckFontReference.Kind) = refs.filter { it.kind == kind }.map { it.address }.distinct().size
    val roles = refs.filter { it.kind == DeckFontReference.Kind.ThemeRole }
        .map { humanizeTokenKey(it.address.substringAfterLast('/')) }
        .distinct()
    val texts = refs.filter { it.kind == DeckFontReference.Kind.Text || it.kind == DeckFontReference.Kind.TextRun }
        .map { it.address }
        .distinct()
        .size
    val parts = buildList {
        when {
            roles.size == 1 -> add("the ${roles.single()} role")
            roles.size == 2 -> add("the ${roles[0]} and ${roles[1]} roles")
            roles.size > 2 -> add("${roles.size} type roles")
        }
        if (texts > 0) add(plural(texts, "text element", "text elements"))
        count(DeckFontReference.Kind.ParticleGlyph).takeIf { it > 0 }?.let { add(plural(it, "particle element", "particle elements")) }
        count(DeckFontReference.Kind.BuildPatch).takeIf { it > 0 }?.let { add(plural(it, "Build Step", "Build Steps")) }
        count(DeckFontReference.Kind.FontCycle).takeIf { it > 0 }?.let { add(plural(it, "Font cycle", "Font cycles")) }
        val fallbackOf = refs.filter { it.kind == DeckFontReference.Kind.SystemFallback }
            .map { it.address.substringAfterLast('/') }
            .distinct()
        if (fallbackOf.isNotEmpty()) add("the fallback of ${fallbackOf.joinToString(", ")}")
        if (refs.any { it.kind == DeckFontReference.Kind.EmojiFallback }) add("the emoji fallback")
    }
    val uses = when (parts.size) {
        0 -> return "Another font in this deck falls back to it, so it cannot be removed."
        1 -> parts.single()
        else -> parts.dropLast(1).joinToString(", ") + " and " + parts.last()
    }
    return "Used by $uses. Pick another font there to remove this one."
}

private fun plural(count: Int, one: String, many: String): String = if (count == 1) "1 $one" else "$count $many"
