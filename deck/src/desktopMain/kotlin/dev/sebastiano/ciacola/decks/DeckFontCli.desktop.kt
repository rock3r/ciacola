package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.core.fonts.FontSubStyle
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontCategory
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontFamily
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalog
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalogResource
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsQuery
import dev.sebastiano.ciacola.core.fonts.catalog.toPairingCandidate
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontDeckEdit
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontEmbedResult
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontEmbedder
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsDeckLocation
import dev.sebastiano.ciacola.core.fonts.pairing.FontAnchor
import dev.sebastiano.ciacola.core.fonts.pairing.FontPairing
import dev.sebastiano.ciacola.core.fonts.pairing.FontPairingEngine
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import dev.sebastiano.ciacola.core.fonts.pairing.PairingCandidate
import dev.sebastiano.ciacola.core.fonts.pairing.PairingKit
import dev.sebastiano.ciacola.core.fonts.pairing.PairingOptions
import dev.sebastiano.ciacola.core.fonts.pairing.PairingRegister
import dev.sebastiano.ciacola.core.fonts.pairing.UnknownFontException
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.DeckLoadState
import java.io.File
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * `--font-search`, `--font-pair` and `--font-embed`: the offline Google Fonts catalog, the font
 * pairing engine and the deck font embedder, as headless commands (`:deck:fontSearch`,
 * `:deck:fontPair` and `:deck:fontEmbed`).
 *
 * Search and pair read no network and write no files. Embed downloads the unmodified `.ttf` files
 * and the license of each family (or reuses the app cache), copies them into the deck's assets
 * folder, and writes the deck back in canonical form.
 *
 * Every mode prints a short human-readable report, or with `--json` one JSON object whose
 * `schema` and `version` fields name its shape. Bad arguments, an unknown family and a font file
 * that cannot be read print `Error: ...` on stderr and exit 1.
 */
internal object DeckFontCli {

    const val SEARCH_FLAG: String = "--font-search"
    const val PAIR_FLAG: String = "--font-pair"
    const val EMBED_FLAG: String = "--font-embed"

    /** The version of the JSON shapes. Raise it when a field changes meaning or goes away. */
    const val JSON_VERSION: Int = 1

    const val DEFAULT_SEARCH_LIMIT: Int = 20
    const val DEFAULT_PAIR_LIMIT: Int = 5

    private val modeFlags = listOf(SEARCH_FLAG, PAIR_FLAG, EMBED_FLAG)

    fun handles(args: Array<String>): Boolean = args.any { it in modeFlags }

    /** The catalog every mode reads. Tests may replace it. */
    internal var catalogProvider: () -> GoogleFontsCatalog = { GoogleFontsCatalogResource.catalog }

    /** Builds the embedder for `--font-embed`. Tests replace it with one that never touches the network. */
    internal var embedderFactory: (GoogleFontsCatalog) -> GoogleFontEmbedder = { GoogleFontEmbedder.forCatalog(it) }

    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
    }

    enum class Mode { Search, Pair, Embed }

    /** The parsed arguments of one font command. */
    data class Options(
        val mode: Mode,
        val query: String? = null,
        val role: FontRole? = null,
        val categories: Set<GoogleFontCategory> = emptySet(),
        val archetypes: Set<FontSubStyle> = emptySet(),
        val variableOnly: Boolean = false,
        val minAxes: Int = 0,
        val register: PairingRegister? = null,
        val limit: Int? = null,
        val allowSpecialists: Boolean = false,
        val anchors: Map<FontRole, String> = emptyMap(),
        val exclude: List<String> = emptyList(),
        val families: List<String> = emptyList(),
        val applyTheme: Boolean = false,
        val theme: String? = null,
        val deckArg: String? = null,
        val dirArg: String? = null,
        val jsonOutput: Boolean = false,
    )

    private val flagsByMode: Map<Mode, Set<String>> = mapOf(
        Mode.Search to setOf(
            "--query", "--role", "--category", "--archetypes", "--variable-only", "--min-axes",
            "--register", "--limit", "--allow-specialists", "--json",
        ),
        Mode.Pair to setOf(
            "--display", "--body", "--code", "--register", "--variable-only", "--exclude", "--limit",
            "--allow-specialists", "--json",
        ),
        Mode.Embed to setOf(
            "--deck", "--dir", "--display", "--body", "--code", "--families", "--apply-theme", "--theme", "--json",
        ),
    )

    fun run(args: Array<String>, out: PrintStream = System.out, err: PrintStream = System.err): Int {
        val options = try {
            parse(args)
        } catch (error: IllegalArgumentException) {
            err.println("Error: ${error.message}")
            return 1
        }
        return try {
            when (options.mode) {
                Mode.Search -> runSearch(options, out)
                Mode.Pair -> runPair(options, out)
                Mode.Embed -> runEmbed(options, out, err)
            }
        } catch (error: IllegalArgumentException) {
            err.println("Error: ${error.message}")
            1
        } catch (error: IllegalStateException) {
            err.println("Error: ${error.message}")
            1
        } catch (error: java.io.IOException) {
            // GoogleFontsException is an IOException too: a download, cache or disk failure.
            err.println("Error: ${error.message}")
            1
        }
    }

    /** The error [run] would report for [args] before it does any work, or null. */
    fun argumentError(args: Array<String>): String? =
        runCatching { parse(args) }.exceptionOrNull()?.let { it.message ?: it::class.simpleName }

    /**
     * Parses [args]. Throws [IllegalArgumentException] with a message for the author when a flag
     * is unknown, belongs to another mode, or has a bad value.
     */
    fun parse(args: Array<String>): Options {
        val modes = args.filter { it in modeFlags }.distinct()
        require(modes.size == 1) {
            if (modes.isEmpty()) "Specify one of ${modeFlags.joinToString()}." else "Conflicting mode flags: ${modes.joinToString()}"
        }
        val mode = when (modes.single()) {
            SEARCH_FLAG -> Mode.Search
            PAIR_FLAG -> Mode.Pair
            else -> Mode.Embed
        }
        val allowed = flagsByMode.getValue(mode)
        var options = Options(mode = mode)
        val anchors = LinkedHashMap<FontRole, String>()
        for (arg in args) {
            if (arg in modeFlags) continue
            val name = arg.substringBefore('=')
            val value = if ('=' in arg) arg.substringAfter('=').trim() else null
            require(name in allowed) {
                if (flagsByMode.values.any { name in it }) {
                    "$name does not work with ${modes.single()}."
                } else {
                    "Unknown flag: $arg"
                }
            }
            fun value(): String = value?.takeIf { it.isNotEmpty() } ?: throw IllegalArgumentException("$name needs a value: $name=<value>")
            options = when (name) {
                "--query" -> options.copy(query = value())
                "--role" -> options.copy(role = parseRole(value()))
                "--category" -> options.copy(categories = parseList(value()).map(::parseCategory).toSet())
                "--archetypes" -> options.copy(archetypes = parseList(value()).map(::parseArchetype).toSet())
                "--variable-only" -> options.copy(variableOnly = parseSwitch(name, value))
                "--min-axes" -> options.copy(minAxes = parseCount(name, value(), min = 0))
                "--register" -> options.copy(register = parseRegister(value()))
                "--limit" -> options.copy(limit = parseCount(name, value(), min = 1))
                "--allow-specialists" -> options.copy(allowSpecialists = parseSwitch(name, value))
                "--display", "--body", "--code" -> {
                    val role = parseRole(name.removePrefix("--"))
                    anchors[role] = value()
                    options
                }
                "--exclude" -> options.copy(exclude = options.exclude + parseList(value()))
                "--families" -> options.copy(families = options.families + parseList(value()))
                "--apply-theme" -> options.copy(applyTheme = parseSwitch(name, value))
                "--theme" -> options.copy(theme = value())
                "--deck" -> options.copy(deckArg = value())
                "--dir" -> options.copy(dirArg = value())
                "--json" -> options.copy(jsonOutput = parseSwitch(name, value))
                else -> throw IllegalArgumentException("Unknown flag: $arg")
            }
        }
        options = options.copy(anchors = anchors)
        when (mode) {
            Mode.Search -> Unit
            Mode.Pair -> {
                require(anchors.isNotEmpty()) {
                    "Lock one or two roles with --display, --body or --code (a catalog family or a .ttf/.otf path)."
                }
                require(anchors.size <= 2) { "Lock at most two of --display, --body and --code: the engine suggests the others." }
            }
            Mode.Embed -> {
                val deck = options.deckArg
                    ?: System.getProperty("ciacola.deck")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: throw IllegalArgumentException("Missing --deck=<id|path> (or -Pciacola.deck=<id|path>)")
                options = options.copy(deckArg = deck)
                require(anchors.isNotEmpty() || options.families.isNotEmpty()) {
                    "Name the families to embed with --display, --body, --code or --families."
                }
                require(!options.applyTheme || anchors.isNotEmpty()) {
                    "--apply-theme needs --display, --body or --code to know which theme roles to set."
                }
                (anchors.values + options.families).firstOrNull(::looksLikePath)?.let { path ->
                    throw IllegalArgumentException(
                        "'$path' looks like a file path. --font-embed embeds Google Fonts catalog families only; " +
                            "copy a local font into <deckId>.assets/fonts/ and declare it in the deck's fonts instead.",
                    )
                }
            }
        }
        return options
    }

    // ---------------------------------------------------------------------------------------------
    // Search
    // ---------------------------------------------------------------------------------------------

    private fun runSearch(options: Options, out: PrintStream): Int {
        val catalog = catalogProvider()
        val matches = search(catalog, options)
        val limit = options.limit ?: DEFAULT_SEARCH_LIMIT
        val shown = matches.take(limit)
        if (options.jsonOutput) {
            val report = FontSearchJson(
                version = JSON_VERSION,
                catalogRevision = catalog.source?.revision,
                query = FontSearchQueryJson(
                    text = options.query,
                    role = options.role?.let(::roleName),
                    categories = options.categories.map { it.code }.sorted(),
                    archetypes = options.archetypes.map(::archetypeName).sorted(),
                    variableOnly = options.variableOnly,
                    minAxes = options.minAxes,
                    register = options.register?.let(::registerName),
                    allowSpecialists = options.allowSpecialists,
                    limit = limit,
                ),
                total = matches.size,
                families = shown.map { familyJson(it, options.allowSpecialists) },
            )
            out.println(json.encodeToString(FontSearchJson.serializer(), report))
            return 0
        }
        if (matches.isEmpty()) {
            out.println("No catalog family matches.")
            return 0
        }
        out.println("${matches.size} catalog ${plural(matches.size, "family", "families")} match; showing ${shown.size}.")
        val width = shown.maxOf { it.family.length }.coerceAtMost(32)
        for (family in shown) {
            out.println("  ${family.family.padEnd(width)}  ${describeFamily(family, options.allowSpecialists)}")
        }
        return 0
    }

    /**
     * The catalog families that match [options], in the order the register asks for.
     *
     * The catalog puts exact name matches first, then popular families. A register then moves
     * overused families back: Familiar keeps the popularity order, Balanced moves families with an
     * overuse of 0.5 or more after the rest, and Distinct moves every family with any overuse
     * (the 300 most used families and well-known defaults) after the rest. An exact name match
     * always stays first.
     */
    internal fun search(catalog: GoogleFontsCatalog, options: Options): List<GoogleFontFamily> {
        val matches = catalog.search(
            GoogleFontsQuery(
                text = options.query,
                categories = options.categories,
                subStyles = options.archetypes,
                role = options.role,
                allowSpecialists = options.allowSpecialists,
                variableOnly = options.variableOnly,
                minAxisCount = options.minAxes,
            ),
        )
        val register = options.register ?: return matches
        val phrase = options.query?.trim()?.lowercase()?.split(Regex("\\s+"))?.joinToString(" ")
        val threshold = when (register) {
            PairingRegister.Familiar -> return matches
            PairingRegister.Balanced -> BALANCED_OVERUSE_LIMIT
            PairingRegister.Distinct -> 0f
        }
        return matches.sortedBy { family ->
            when {
                family.key == phrase -> 0
                family.toPairingCandidate().overuse > threshold -> 2
                else -> 1
            }
        }
    }

    private const val BALANCED_OVERUSE_LIMIT = 0.49f

    private fun familyJson(family: GoogleFontFamily, allowSpecialists: Boolean): FontFamilyJson {
        val candidate = family.toPairingCandidate()
        return FontFamilyJson(
            family = family.family,
            slug = family.slug,
            repoDir = family.repoDir,
            license = family.license.code,
            categories = family.categories.map { it.code },
            archetype = family.subStyle?.let(::archetypeName),
            pairingCategory = candidate.category.name.replaceFirstChar { it.lowercase() },
            popularityRank = family.popularityRank,
            overuse = round3(candidate.overuse),
            variable = family.isVariable,
            italic = family.hasItalic,
            weights = family.weights,
            weightRange = candidate.weightRange?.let { listOf(it.first, it.last) },
            axes = family.axes.map { FontAxisJson(it.tag, round3(it.minValue), round3(it.defaultValue), round3(it.maxValue)) },
            roles = rolesFor(candidate, allowSpecialists).map(::roleName),
        )
    }

    private fun describeFamily(family: GoogleFontFamily, allowSpecialists: Boolean): String {
        val candidate = family.toPairingCandidate()
        val parts = mutableListOf<String>()
        parts += family.categories.joinToString("/") { it.code }.ifEmpty { "uncategorized" }
        family.subStyle?.let { parts += archetypeName(it) }
        parts += if (family.isVariable) "variable (${family.axisTags.joinToString(", ")})" else "${family.weights.size} static"
        if (family.hasItalic) parts += "italic"
        parts += family.popularityRank?.let { "rank $it" } ?: "unranked"
        val roles = rolesFor(candidate, allowSpecialists)
        parts += if (roles.isEmpty()) "no role" else "roles: " + roles.joinToString(", ") { roleName(it) }
        parts += family.license.code
        return parts.joinToString(" · ")
    }

    private val gates = FontPairingEngine(emptyList())

    private fun rolesFor(candidate: PairingCandidate, allowSpecialists: Boolean): List<FontRole> =
        FontRole.entries.filter { gates.legibilityFailures(it, candidate, allowSpecialists).isEmpty() }

    // ---------------------------------------------------------------------------------------------
    // Pair
    // ---------------------------------------------------------------------------------------------

    private fun runPair(options: Options, out: PrintStream): Int {
        val catalog = catalogProvider()
        val pairing = FontPairing(catalog)
        val locks = options.anchors.mapValues { (role, value) -> anchorFor(role, value) }
        val register = options.register ?: PairingRegister.Balanced
        val pairingOptions = PairingOptions(register = register, allowSpecialists = options.allowSpecialists)
        val request = try {
            pairing.request(locks, pairingOptions)
        } catch (error: UnknownFontException) {
            throw IllegalArgumentException(error.message)
        }
        val excluded = exclusionKeys(catalog, options)
        val limit = options.limit ?: DEFAULT_PAIR_LIMIT
        val kits = pairing.engine.suggest(
            request,
            limit = limit,
            exclude = request.openRoles.associateWith { excluded },
        )
        if (options.jsonOutput) {
            val report = FontPairJson(
                version = JSON_VERSION,
                catalogRevision = catalog.source?.revision,
                register = registerName(register),
                variableOnly = options.variableOnly,
                allowSpecialists = options.allowSpecialists,
                locks = options.anchors.map { (role, value) -> FontLockJson(roleName(role), value) },
                exclude = options.exclude.map { resolveFamily(catalog, it, "--exclude").family },
                kits = kits.mapIndexed { index, kit -> kitJson(index + 1, kit, pairing) },
            )
            out.println(json.encodeToString(FontPairJson.serializer(), report))
            return 0
        }
        if (kits.isEmpty()) {
            out.println("No kit: no family passes the gates of ${request.openRoles.joinToString(" and ") { roleName(it) }} with these filters.")
            return 0
        }
        out.println("${kits.size} ${plural(kits.size, "kit", "kits")}, register ${registerName(register)}:")
        for ((index, kit) in kits.withIndex()) {
            out.println()
            out.println("Kit ${index + 1}  (score ${"%.3f".format(kit.score)})")
            for (role in FontRole.entries) {
                val choice = kit[role]
                val tag = if (choice.locked) "locked" else "suggested"
                val variable = if (choice.candidate.isVariable) ", variable" else ""
                out.println("  ${roleName(role).padEnd(7)}  ${choice.candidate.family}  ($tag$variable)")
                for (line in choice.rationale) out.println("             - $line")
                for (warning in choice.legibilityWarnings) out.println("             ! $warning")
            }
        }
        return 0
    }

    private fun anchorFor(role: FontRole, value: String): FontAnchor {
        if (!looksLikePath(value)) return FontAnchor.GoogleFont(value)
        val file = File(value)
        require(file.isFile) { "The ${roleName(role)} font file ${file.absoluteFile.normalize()} does not exist." }
        return FontAnchor.LocalFile(file)
    }

    /** The family keys that no open role may suggest: the `--exclude` list, and every static family with `--variable-only`. */
    internal fun exclusionKeys(catalog: GoogleFontsCatalog, options: Options): Set<String> {
        val named = options.exclude.map { resolveFamily(catalog, it, "--exclude").key }
        val static = if (options.variableOnly) catalog.families.filterNot { it.isVariable }.map { it.key } else emptyList()
        return (named + static).toSet()
    }

    private fun kitJson(rank: Int, kit: PairingKit, pairing: FontPairing): FontKitJson = FontKitJson(
        rank = rank,
        score = round3(kit.score),
        choices = FontRole.entries.map { role ->
            val choice = kit[role]
            val family = pairing.catalogFamilyOf(choice.candidate)
            FontChoiceJson(
                role = roleName(role),
                family = choice.candidate.family,
                locked = choice.locked,
                source = choice.candidate.source.name.lowercase(),
                slug = family?.slug,
                license = family?.license?.code,
                archetype = choice.candidate.metrics.subStyle?.let(::archetypeName),
                variable = choice.candidate.isVariable,
                score = round3(choice.score),
                rationale = choice.rationale,
                warnings = choice.legibilityWarnings,
            )
        },
    )

    // ---------------------------------------------------------------------------------------------
    // Embed
    // ---------------------------------------------------------------------------------------------

    private fun runEmbed(options: Options, out: PrintStream, err: PrintStream): Int {
        val catalog = catalogProvider()
        val roleFamilies = options.anchors.mapValues { (role, name) -> resolveFamily(catalog, name, "--${roleName(role)}") }
        val extra = options.families.map { resolveFamily(catalog, it, "--families") }
        val families = (roleFamilies.values + extra).distinctBy { it.key }

        val resolved = DeckAgentCli.resolveAndDecodeDeck(options.deckArg!!, options.dirArg)
        val source = resolved.source as? DeckSource.File
            ?: throw IllegalArgumentException(
                "Deck '${resolved.entry.id}' is packaged read-only. Pass the path of its .deck.json file, or --dir=<folder>.",
            )
        val document = (resolved.decodeResult as? DeckDecodeResult.Success)?.document
            ?: throw IllegalArgumentException("The deck does not load; run :deck:lintDeck for details.")

        val theme = if (options.applyTheme) {
            options.theme?.let { DeckAgentCli.resolveValidatedTheme(document, it) }
                ?: document.defaultTheme?.takeIf { it in document.themes }
                ?: document.themes.keys.singleOrNull()
                ?: throw IllegalArgumentException("The deck has no default theme. Name one with --theme=<name>.")
        } else {
            null
        }

        val deckFile = source.file
        val deckId = source.assetsDir?.fileName?.toString()?.removeSuffix(".assets")
            ?: deckFile.fileName.toString().removeSuffix(".deck.json").removeSuffix(".json")
        val location = GoogleFontsDeckLocation(deckFile.parent, deckId)
        val roles = if (options.applyTheme) roleFamilies.mapValues { it.value.family } else emptyMap()

        val prepared = embedderFactory(catalog).prepare(location, families) { progress ->
            // The cache reports METADATA.pb with a total of 0, before it knows how many files follow.
            if (!options.jsonOutput && progress.file != null && progress.total > 0) {
                err.println("Downloading ${progress.family}: ${progress.file} (${progress.done + 1}/${progress.total})")
            }
        }
        val store = DeckDocumentStore(
            initialDocument = document,
            initialLoad = DeckLoadState.Loaded,
            specimens = resolved.entry.specimens,
            assetExists = { src ->
                DeckAgentCli.assetExistsOnDiskOrClasspath(document.id, src, deckFile.parent, location.assetsDir)
            },
        )
        val label = GoogleFontEmbedder.defaultLabel(families)
        val result = prepared.commit(store, roles, theme, label)
        if (result.committed) {
            // The fonts download between the read and this write. If anything changed the deck file
            // meanwhile, writing this snapshot would lose that change, so refuse instead.
            if (resolved.fingerprint == null || fingerprintOf(deckFile) != resolved.fingerprint) {
                prepared.discard()
                throw IllegalStateException(
                    "$deckFile changed on disk while the fonts were prepared. The deck was not written and " +
                        "the new font folders were removed. Run the command again.",
                )
            }
            try {
                writeAtomically(deckFile, CanonicalJson.print(store.committedDocument))
            } catch (error: java.io.IOException) {
                prepared.discard()
                throw IllegalStateException("Could not write $deckFile: ${error.message}", error)
            }
        }
        printEmbedReport(options, deckFile, location, result, roles, theme, out)
        return 0
    }

    private fun printEmbedReport(
        options: Options,
        deckFile: Path,
        location: GoogleFontsDeckLocation,
        result: GoogleFontEmbedResult,
        roles: Map<FontRole, String>,
        theme: String?,
        out: PrintStream,
    ) {
        val assets = location.assetsDir
        val fonts = result.fonts.map { font ->
            FontEmbeddedJson(
                family = font.family.family,
                slug = font.family.slug,
                license = font.family.license.code,
                folder = assets.relativize(font.dir).toString().replace(File.separatorChar, '/'),
                files = font.declarations.mapNotNull { it.src },
                downloaded = font.fromNetwork,
            )
        }
        if (options.jsonOutput) {
            val report = FontEmbedJson(
                version = JSON_VERSION,
                deck = deckFile.toAbsolutePath().normalize().toString(),
                assetsDir = assets.toAbsolutePath().normalize().toString(),
                changed = result.committed,
                theme = theme,
                roles = roles.map { (role, family) ->
                    FontThemeRoleJson(roleName(role), family, GoogleFontDeckEdit.ROLE_STYLES.getValue(role))
                },
                fonts = fonts,
            )
            out.println(json.encodeToString(FontEmbedJson.serializer(), report))
            return
        }
        val verb = if (result.committed) "Embedded" else "Already embedded, deck unchanged:"
        out.println("$verb ${fonts.size} ${plural(fonts.size, "family", "families")} in ${deckFile.toAbsolutePath().normalize()}")
        val width = fonts.maxOfOrNull { it.family.length } ?: 0
        for (font in fonts) {
            val origin = if (font.downloaded) "downloaded" else "from cache"
            out.println("  ${font.family.padEnd(width)}  ${font.folder}/  ${font.files.size} ${plural(font.files.size, "file", "files")}, ${font.license}, $origin")
        }
        if (theme != null) {
            for ((role, family) in roles) {
                val styles = GoogleFontDeckEdit.ROLE_STYLES.getValue(role).joinToString(", ")
                out.println("  Theme '$theme': ${roleName(role)} -> $family ($styles)")
            }
        }
        out.println("Keep the license file next to the fonts when you share the deck.")
    }

    /** SHA-256 of the file bytes, the same fingerprint [DeckFileSync] uses; null when it cannot be read. */
    private fun fingerprintOf(file: Path): String? = try {
        DeckFileSync.sha256Hex(Files.readAllBytes(file))
    } catch (_: java.io.IOException) {
        null
    }

    private fun writeAtomically(target: Path, text: String) {
        val temp = Files.createTempFile(target.parent, ".${target.fileName}.", ".tmp")
        try {
            Files.writeString(temp, text, StandardCharsets.UTF_8)
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Values
    // ---------------------------------------------------------------------------------------------

    private fun resolveFamily(catalog: GoogleFontsCatalog, name: String, flag: String): GoogleFontFamily =
        catalog.family(name) ?: catalog.familyBySlug(name) ?: throw IllegalArgumentException(
            "$flag: \"$name\" is not in the Google Fonts catalog." +
                suggestionsFor(catalog, name).let { if (it.isEmpty()) "" else " Did you mean ${it.joinToString(", ")}?" },
        )

    private fun suggestionsFor(catalog: GoogleFontsCatalog, name: String): List<String> {
        val first = name.trim().split(Regex("\\s+")).firstOrNull()?.takeIf { it.length >= 3 } ?: return emptyList()
        return catalog.search(GoogleFontsQuery(text = first, limit = 3)).map { it.family }
    }

    /** `true` when [value] names a font file rather than a catalog family. */
    internal fun looksLikePath(value: String): Boolean {
        val lower = value.lowercase()
        return lower.endsWith(".ttf") || lower.endsWith(".otf") || '/' in value || '\\' in value
    }

    private fun parseList(raw: String): List<String> = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    private fun parseSwitch(name: String, value: String?): Boolean = when (value?.lowercase()) {
        null, "", "true" -> true
        "false" -> false
        else -> throw IllegalArgumentException("$name takes no value, or true or false; got '$value'.")
    }

    private fun parseCount(name: String, raw: String, min: Int): Int {
        val n = raw.toIntOrNull() ?: throw IllegalArgumentException("$name must be a whole number; got '$raw'.")
        require(n >= min) { "$name must be at least $min; got $n." }
        return n
    }

    internal fun parseRole(raw: String): FontRole =
        FontRole.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
            ?: throw IllegalArgumentException("Unknown role '$raw'. Use display, body or code.")

    internal fun parseRegister(raw: String): PairingRegister =
        PairingRegister.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
            ?: throw IllegalArgumentException("Unknown register '$raw'. Use familiar, balanced or distinct.")

    internal fun parseCategory(raw: String): GoogleFontCategory {
        val value = raw.trim().lowercase()
        return GoogleFontCategory.entries.firstOrNull { it.code == value || it.name.lowercase() == value || it.metadataName.lowercase() == value }
            ?: throw IllegalArgumentException(
                "Unknown category '$raw'. Use ${GoogleFontCategory.entries.joinToString(", ") { it.code }}.",
            )
    }

    internal fun parseArchetype(raw: String): FontSubStyle =
        FontSubStyle.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
            ?: throw IllegalArgumentException(
                "Unknown archetype '$raw'. Use ${FontSubStyle.entries.joinToString(", ") { archetypeName(it) }}.",
            )

    private fun roleName(role: FontRole): String = role.name.lowercase()

    private fun registerName(register: PairingRegister): String = register.name.lowercase()

    private fun archetypeName(style: FontSubStyle): String = style.name.lowercase()

    private fun plural(count: Int, one: String, many: String): String = if (count == 1) one else many

    private fun round3(value: Float): Double = (value * 1000.0).roundToInt() / 1000.0

    // ---------------------------------------------------------------------------------------------
    // JSON shapes
    // ---------------------------------------------------------------------------------------------

    @Serializable
    data class FontSearchJson(
        val schema: String = "ciacola.fontSearch",
        val version: Int,
        val catalogRevision: String?,
        val query: FontSearchQueryJson,
        val total: Int,
        val families: List<FontFamilyJson>,
    )

    @Serializable
    data class FontSearchQueryJson(
        val text: String?,
        val role: String?,
        val categories: List<String>,
        val archetypes: List<String>,
        val variableOnly: Boolean,
        val minAxes: Int,
        val register: String?,
        val allowSpecialists: Boolean,
        val limit: Int,
    )

    @Serializable
    data class FontFamilyJson(
        val family: String,
        val slug: String,
        val repoDir: String,
        val license: String,
        val categories: List<String>,
        val archetype: String?,
        val pairingCategory: String,
        val popularityRank: Int?,
        val overuse: Double,
        val variable: Boolean,
        val italic: Boolean,
        val weights: List<Int>,
        val weightRange: List<Int>?,
        val axes: List<FontAxisJson>,
        val roles: List<String>,
    )

    @Serializable
    data class FontAxisJson(val tag: String, val min: Double, val default: Double, val max: Double)

    @Serializable
    data class FontPairJson(
        val schema: String = "ciacola.fontPair",
        val version: Int,
        val catalogRevision: String?,
        val register: String,
        val variableOnly: Boolean,
        val allowSpecialists: Boolean,
        val locks: List<FontLockJson>,
        val exclude: List<String>,
        val kits: List<FontKitJson>,
    )

    @Serializable
    data class FontLockJson(val role: String, val value: String)

    @Serializable
    data class FontKitJson(val rank: Int, val score: Double, val choices: List<FontChoiceJson>)

    @Serializable
    data class FontChoiceJson(
        val role: String,
        val family: String,
        val locked: Boolean,
        val source: String,
        val slug: String?,
        val license: String?,
        val archetype: String?,
        val variable: Boolean,
        val score: Double,
        val rationale: List<String>,
        val warnings: List<String>,
    )

    @Serializable
    data class FontEmbedJson(
        val schema: String = "ciacola.fontEmbed",
        val version: Int,
        val deck: String,
        val assetsDir: String,
        val changed: Boolean,
        val theme: String?,
        val roles: List<FontThemeRoleJson>,
        val fonts: List<FontEmbeddedJson>,
    )

    @Serializable
    data class FontThemeRoleJson(val role: String, val family: String, val styles: List<String>)

    @Serializable
    data class FontEmbeddedJson(
        val family: String,
        val slug: String,
        val license: String,
        val folder: String,
        val files: List<String>,
        val downloaded: Boolean,
    )
}
