package dev.sebastiano.ciacola.core.fonts

import org.jetbrains.skia.FontMgr

/**
 * Lists the font families installed on this computer, for the Studio font pickers. The picker
 * filters the list with [DeckFontFamilyChoices.installedFamilies].
 */
fun interface InstalledFontFamilies {
    /** The installed family names, in any order. May be slow the first time: call it off the UI thread. */
    fun families(): List<String>

    companion object {
        /** The families the system font manager knows, read once and then cached. */
        val System: InstalledFontFamilies = SystemInstalledFontFamilies

        /** No installed families, for tests and for surfaces that offer only the deck's fonts. */
        val None: InstalledFontFamilies = InstalledFontFamilies { emptyList() }
    }
}

private object SystemInstalledFontFamilies : InstalledFontFamilies {
    private val cached: List<String> by lazy {
        val manager = FontMgr.default
        (0 until manager.familiesCount).map { manager.getFamilyName(it) }.distinct()
    }

    override fun families(): List<String> = cached
}
