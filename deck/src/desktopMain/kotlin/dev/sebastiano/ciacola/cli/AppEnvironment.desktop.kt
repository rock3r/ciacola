package dev.sebastiano.ciacola.cli

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/**
 * A SHA-256 checksum of the process-wide configuration that the commands the app runs for the
 * command line (lint, magic-move-pairs, insights-ignore-list) can read. The app runs a command
 * only when the command line has the same checksum. So a routed command never reads or writes
 * other folders or settings than it would in its own JVM. Only the checksum leaves the process,
 * never the values.
 *
 * The checksum covers:
 * - The resolved [CiacolaAppPaths] (config, cache, log, data, recovery and legacy recovery
 *   folders). This is the effective result of the `ciacola.*.dir` properties, `user.home` and the
 *   `XDG_*`, `APPDATA` and `LOCALAPPDATA` variables, whichever way they were set.
 * - Every `ciacola.*` system property except [launchOnlyProperty] ones.
 * - Every `CIACOLA_*` (except `CIACOLA_CLI_*`), `SYSTEMONE_*` and `XDG_*` environment variable,
 *   and `HOME`, `APPDATA` and `LOCALAPPDATA`.
 * - `user.home`, the default locale (all categories) and the default charset.
 *
 * The working directory is not part of it: the command line makes every path argument absolute
 * before it sends a step (see [AppCommandRouting]), and the three commands write nothing relative
 * to it.
 */
object AppEnvironment {
    private val envPrefixes = listOf("CIACOLA_", "SYSTEMONE_", "XDG_")
    private val envNames = setOf("HOME", "APPDATA", "LOCALAPPDATA")

    val current: String by lazy {
        val properties = System.getProperties().stringPropertyNames().associateWith { System.getProperty(it) }
        fingerprint(
            env = System.getenv(),
            properties = properties,
            locales = listOf(
                Locale.getDefault(),
                Locale.getDefault(Locale.Category.FORMAT),
                Locale.getDefault(Locale.Category.DISPLAY),
            ),
            charset = Charset.defaultCharset(),
        )
    }

    /**
     * True for `ciacola.*` properties that only start or route the app or the command line, so
     * they may differ between the two:
     * - `ciacola.cli.*`: the command line's own settings (stage id, default decks folder, registry
     *   folder, the app's command server switch).
     * - `ciacola.deck`: the deck the app opens at start. In the routed commands only the deck
     *   agent tool reads it, as the default of `--deck`, and a routed step must give `--deck`
     *   itself. The other readers are the captures (never routed) and Studio's deck switcher.
     *
     * `ciacola.decks.dir` is not launch-only: the document renderer reads it at run time as a
     * fallback folder for fonts and assets, whatever `--dir` says. `:deck:run` and the staged
     * command line both set it to the repository decks folder, so the usual case still matches.
     */
    fun launchOnlyProperty(name: String): Boolean = name.startsWith("ciacola.cli.") || name == "ciacola.deck"

    fun fingerprint(
        env: Map<String, String>,
        properties: Map<String, String>,
        locales: List<Locale> = listOf(Locale.ROOT),
        charset: Charset = StandardCharsets.UTF_8,
    ): String {
        val lines = mutableListOf<String>()
        env.filterKeys { name ->
            (name in envNames || envPrefixes.any(name::startsWith)) && !name.startsWith("CIACOLA_CLI_")
        }.toSortedMap().forEach { (name, value) -> lines += "env $name=$value" }
        properties.filterKeys { it.startsWith("ciacola.") && !launchOnlyProperty(it) }
            .toSortedMap()
            .forEach { (name, value) -> lines += "property $name=$value" }
        lines += "property user.home=${properties["user.home"].orEmpty()}"
        val paths = CiacolaAppPaths.resolve(property = properties::get, env = env::get)
        lines += "paths ${paths.configDir} ${paths.cacheDir} ${paths.logDir} ${paths.dataDir} ${paths.recoveryDir}"
        lines += "legacy ${paths.legacyRecoveryDirs.joinToString(" ")}"
        lines += "locale ${locales.joinToString(" ") { it.toLanguageTag() }}"
        lines += "charset ${charset.name()}"
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(lines.joinToString("\n").toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
