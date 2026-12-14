package dev.sebastiano.ciacola.jewelfirst

/**
 * A raw Compose API that Studio chrome must not use, because Jewel has an equivalent.
 *
 * @property fqName The fully qualified name. For a [Kind.Package] ban it is a package prefix.
 * @property replacement The Jewel API to use instead, shown in the failure message.
 */
data class BannedApi(
    val fqName: String,
    val replacement: String,
    val kind: Kind = Kind.Symbol,
) {
    /**
     * [Symbol] and [Package] match imports and qualified uses. [Literal] matches a source pattern in
     * code (never in strings or comments), such as a hex colour literal.
     */
    enum class Kind { Symbol, Package, Literal }

    val simpleName: String get() = fqName.substringAfterLast('.')
    val packageName: String get() = fqName.substringBeforeLast('.')

    /** True when [importedFqName] (an import path, without `.*`) names this API or sits inside it. */
    fun matchesImport(importedFqName: String): Boolean = when (kind) {
        Kind.Symbol -> importedFqName == fqName
        Kind.Package -> importedFqName == fqName || importedFqName.startsWith("$fqName.")
        Kind.Literal -> false
    }
}

/**
 * The rules of the Jewel-first check: which APIs are banned and which files count as Studio chrome.
 *
 * Paths are relative to the repository root and use `/`. Globs follow `java.nio.file.PathMatcher`:
 * `*` stays inside one folder, `**` crosses folders.
 */
object JewelFirstRules {
    const val MARKER = "jewel-exception"
    const val MIN_REASON_LENGTH = 20
    const val BASELINE_PATH = "config/jewel-first-baseline.txt"
    const val RULES_PATH = "deck-core/src/desktopTest/kotlin/dev/sebastiano/ciacola/jewelfirst/JewelFirstRules.kt"

    private const val JEWEL = "org.jetbrains.jewel.ui.component"

    /**
     * A hex colour literal such as `Color(0xFF2B2D30)`. Studio chrome reads its colours from
     * `JewelTheme`, or from a named role in one of the [colorPaletteFiles].
     */
    val hexColorLiteral = BannedApi(
        "Color(0x…)",
        "a JewelTheme token (globalColors, colorPalette, a component style), or a named role in " +
            "dev.sebastiano.ciacola.ui.StudioColors (deck-core) or the timeline data palette",
        BannedApi.Kind.Literal,
    )

    /**
     * The only Studio chrome files that may write a [hexColorLiteral]: Studio's named semantic
     * colours, the Jewel theme setup, and the timeline's data palette.
     */
    val colorPaletteFiles: List<String> = listOf(
        "deck-core/src/desktopMain/kotlin/dev/sebastiano/ciacola/ui/StudioColors.desktop.kt",
        "deck-core/src/desktopMain/kotlin/dev/sebastiano/ciacola/ui/CiacolaJewelTheme.desktop.kt",
        "deck-timeline/src/desktopMain/kotlin/dev/sebastiano/ciacola/timeline/TimelinePalette.desktop.kt",
    )

    val bannedApis: List<BannedApi> = listOf(
        BannedApi(
            "androidx.compose.ui.window.Popup",
            "$JEWEL.PopupContainer, $JEWEL.PopupMenu or $JEWEL.Tooltip " +
                "($JEWEL.Popup for custom content; it follows the native popup renderer)",
        ),
        BannedApi(
            "androidx.compose.foundation.text.BasicTextField",
            "$JEWEL.TextField or $JEWEL.TextArea",
        ),
        BannedApi("androidx.compose.foundation.text.BasicText", "$JEWEL.Text"),
        BannedApi(
            "androidx.compose.foundation.VerticalScrollbar",
            "$JEWEL.VerticallyScrollableContainer or $JEWEL.VerticalScrollbar",
        ),
        BannedApi(
            "androidx.compose.foundation.HorizontalScrollbar",
            "$JEWEL.HorizontallyScrollableContainer or $JEWEL.HorizontalScrollbar",
        ),
        BannedApi(
            "androidx.compose.foundation.rememberScrollbarAdapter",
            "$JEWEL.VerticallyScrollableContainer or $JEWEL.VerticalScrollbar (they take the scroll state directly)",
        ),
        BannedApi("androidx.compose.foundation.TooltipArea", "$JEWEL.Tooltip"),
        BannedApi(
            "androidx.compose.foundation.ContextMenuArea",
            "dev.sebastiano.ciacola.ui.CiacolaContextMenuArea (Jewel PopupMenu, opens on release)",
        ),
        BannedApi(
            "androidx.compose.ui.window.Window",
            "dev.sebastiano.ciacola.ui.CiacolaJewelWindow (wraps org.jetbrains.jewel.intui.standalone.window.Window)",
        ),
        BannedApi(
            "androidx.compose.ui.window.singleWindowApplication",
            "org.jetbrains.jewel.intui.standalone.window.singleWindowApplication",
        ),
        BannedApi(
            "androidx.compose.material",
            "the Jewel components in $JEWEL, with AllIconsKeys / IconKey for icons",
            BannedApi.Kind.Package,
        ),
        BannedApi(
            "androidx.compose.material3",
            "the Jewel components in $JEWEL, with AllIconsKeys / IconKey for icons",
            BannedApi.Kind.Package,
        ),
        hexColorLiteral,
    )

    /** Studio chrome: the main source sets of the Studio UI modules. */
    val includeGlobs: List<String> = listOf(
        "deck/src/*Main/**",
        "deck-core/src/*Main/kotlin/dev/sebastiano/ciacola/ui/**",
        "deck-inspector/src/*Main/**",
        "deck-timeline/src/*Main/**",
        "deck-review/src/*Main/**",
        "deck-presenter/src/*Main/**",
    )

    /** Slide and stage content inside the included modules. It may use Compose freely. */
    val excludeGlobs: List<String> = listOf(
        // Slide specimens that replicate other apps' UI on the stage.
        "deck/src/*Main/kotlin/dev/sebastiano/ciacola/replications/**",
        // Slide specimen catalogues for each talk.
        "deck/src/*Main/kotlin/dev/sebastiano/ciacola/decks/*Specimens.desktop.kt",
    )

    /** Top-level folders the check walks. Every include glob must start with one of them. */
    val scanRoots: List<String> = includeGlobs.map { it.substringBefore('/') }.distinct()
}
