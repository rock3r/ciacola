package dev.sebastiano.ciacola.core.paths

import androidx.compose.runtime.Immutable
import java.nio.file.Files
import java.nio.file.Path

/**
 * OS-native, app-scoped directories for Ciacola Studio, mirroring the IntelliJ IDEA layout so that
 * app-wide settings, caches, logs, and recovery data never live in a workspace-local `.storyboard/`.
 *
 * | OS | [configDir] | [cacheDir] | [logDir] | [dataDir] |
 * |---|---|---|---|---|
 * | macOS | `~/Library/Application Support/Ciacola` | `~/Library/Caches/Ciacola` | `~/Library/Logs/Ciacola` | `~/Library/Application Support/Ciacola` |
 * | Linux | `$XDG_CONFIG_HOME/ciacola` | `$XDG_CACHE_HOME/ciacola` | `$XDG_STATE_HOME/ciacola/logs` | `$XDG_DATA_HOME/ciacola` |
 * | Windows | `%APPDATA%\Ciacola` | `%LOCALAPPDATA%\Ciacola\cache` | `%LOCALAPPDATA%\Ciacola\logs` | `%LOCALAPPDATA%\Ciacola\data` |
 *
 * Resolution precedence for each directory, highest first:
 * 1. Its per-directory system property ([CONFIG_DIR_PROPERTY], [CACHE_DIR_PROPERTY],
 *    [LOG_DIR_PROPERTY], [DATA_DIR_PROPERTY]; [RECOVERY_DIR_PROPERTY] for [recoveryDir]).
 * 2. [HOME_DIR_PROPERTY], which roots every directory under one deterministic folder
 *    (`config`, `cache`, `logs`, `data`), so tests and custom launches never touch host user
 *    directories.
 * 3. The OS-native default above.
 *
 * Directories are resolved, not created; callers create them on first write.
 */
@Immutable
data class CiacolaAppPaths(
    val configDir: Path,
    val cacheDir: Path,
    val logDir: Path,
    val dataDir: Path,
    val recoveryDir: Path = dataDir.resolve(RECOVERY_DIR_NAME),
    /**
     * Recovery directories used by earlier Ciacola releases at the OS default location, which
     * existing recovery copies may still live in. Empty whenever an override is in effect.
     */
    val legacyRecoveryDirs: List<Path> = emptyList(),
) {
    /** Host operating-system families with distinct app-directory conventions. */
    enum class HostOs {
        MacOs,
        Windows,
        Linux,
        ;

        companion object {
            /** Maps a JVM `os.name` value to a [HostOs]; unknown Unix-likes use XDG ([Linux]). */
            fun fromOsName(osName: String?): HostOs {
                val os = osName.orEmpty().lowercase()
                return when {
                    "mac" in os || "darwin" in os -> MacOs
                    "win" in os -> Windows
                    else -> Linux
                }
            }
        }
    }

    companion object {
        const val HOME_DIR_PROPERTY: String = "ciacola.home.dir"
        const val CONFIG_DIR_PROPERTY: String = "ciacola.config.dir"
        const val CACHE_DIR_PROPERTY: String = "ciacola.cache.dir"
        const val LOG_DIR_PROPERTY: String = "ciacola.log.dir"
        const val DATA_DIR_PROPERTY: String = "ciacola.data.dir"
        const val RECOVERY_DIR_PROPERTY: String = "ciacola.recovery.dir"

        const val RECOVERY_DIR_NAME: String = "recovery"

        private const val PRODUCT_DIR_NAME: String = "Ciacola"
        private const val XDG_DIR_NAME: String = "ciacola"
        private const val LEGACY_DIR_NAME: String = "ciacola"

        /** Resolves the paths for the running JVM from system properties and the environment. */
        fun current(): CiacolaAppPaths = resolve(
            property = System::getProperty,
            env = System::getenv,
        )

        /**
         * Resolves the paths from injectable [property] and [env] lookups, so every OS layout and
         * override combination can be tested deterministically on any host.
         */
        fun resolve(
            property: (String) -> String?,
            env: (String) -> String?,
            hostOs: HostOs = HostOs.fromOsName(property("os.name")),
            userHome: Path = Path.of(property("user.home")?.nonBlank() ?: "."),
        ): CiacolaAppPaths {
            fun overrideOf(name: String): Path? = property(name)?.nonBlank()?.let(::normalized)

            val home = normalized(userHome)
            val homeOverride = overrideOf(HOME_DIR_PROPERTY)
            val defaults = homeOverride?.let(::homeRootedDefaults) ?: osDefaults(hostOs, home, env)

            val configOverride = overrideOf(CONFIG_DIR_PROPERTY)
            val cacheOverride = overrideOf(CACHE_DIR_PROPERTY)
            val logOverride = overrideOf(LOG_DIR_PROPERTY)
            val dataOverride = overrideOf(DATA_DIR_PROPERTY)
            val recoveryOverride = overrideOf(RECOVERY_DIR_PROPERTY)

            val dataDir = dataOverride ?: defaults.dataDir
            val recoveryUsesOsDefault = homeOverride == null && dataOverride == null && recoveryOverride == null
            return CiacolaAppPaths(
                configDir = configOverride ?: defaults.configDir,
                cacheDir = cacheOverride ?: defaults.cacheDir,
                logDir = logOverride ?: defaults.logDir,
                dataDir = dataDir,
                recoveryDir = recoveryOverride ?: dataDir.resolve(RECOVERY_DIR_NAME),
                legacyRecoveryDirs = if (recoveryUsesOsDefault) legacyRecoveryDirs(hostOs, home, env) else emptyList(),
            )
        }

        private fun homeRootedDefaults(root: Path): CiacolaAppPaths = CiacolaAppPaths(
            configDir = root.resolve("config"),
            cacheDir = root.resolve("cache"),
            logDir = root.resolve("logs"),
            dataDir = root.resolve("data"),
        )

        private fun osDefaults(hostOs: HostOs, home: Path, env: (String) -> String?): CiacolaAppPaths =
            when (hostOs) {
                HostOs.MacOs -> {
                    val library = home.resolve("Library")
                    val appSupport = library.resolve("Application Support").resolve(PRODUCT_DIR_NAME)
                    CiacolaAppPaths(
                        configDir = appSupport,
                        cacheDir = library.resolve("Caches").resolve(PRODUCT_DIR_NAME),
                        logDir = library.resolve("Logs").resolve(PRODUCT_DIR_NAME),
                        dataDir = appSupport,
                    )
                }
                HostOs.Windows -> {
                    val roaming = windowsRoamingAppData(home, env).resolve(PRODUCT_DIR_NAME)
                    val local = windowsLocalAppData(home, env).resolve(PRODUCT_DIR_NAME)
                    CiacolaAppPaths(
                        configDir = roaming,
                        cacheDir = local.resolve("cache"),
                        logDir = local.resolve("logs"),
                        dataDir = local.resolve("data"),
                    )
                }
                HostOs.Linux -> CiacolaAppPaths(
                    configDir = xdgBase(env, "XDG_CONFIG_HOME", home.resolve(".config")).resolve(XDG_DIR_NAME),
                    cacheDir = xdgBase(env, "XDG_CACHE_HOME", home.resolve(".cache")).resolve(XDG_DIR_NAME),
                    logDir = xdgBase(env, "XDG_STATE_HOME", home.resolve(".local").resolve("state"))
                        .resolve(XDG_DIR_NAME)
                        .resolve("logs"),
                    dataDir = xdgBase(env, "XDG_DATA_HOME", home.resolve(".local").resolve("share"))
                        .resolve(XDG_DIR_NAME),
                )
            }

        /**
         * Recovery roots written by earlier releases (lowercase `ciacola` folder; on Windows directly
         * under `%LOCALAPPDATA%`). The Linux location is unchanged, so it has no legacy entry.
         */
        private fun legacyRecoveryDirs(hostOs: HostOs, home: Path, env: (String) -> String?): List<Path> =
            when (hostOs) {
                HostOs.MacOs -> listOf(
                    home.resolve("Library").resolve("Application Support").resolve(LEGACY_DIR_NAME)
                        .resolve(RECOVERY_DIR_NAME),
                )
                HostOs.Windows -> listOf(
                    windowsLocalAppData(home, env).resolve(LEGACY_DIR_NAME).resolve(RECOVERY_DIR_NAME),
                )
                HostOs.Linux -> emptyList()
            }

        private fun windowsRoamingAppData(home: Path, env: (String) -> String?): Path =
            env("APPDATA")?.nonBlank()?.let(::normalized) ?: home.resolve("AppData").resolve("Roaming")

        private fun windowsLocalAppData(home: Path, env: (String) -> String?): Path =
            env("LOCALAPPDATA")?.nonBlank()?.let(::normalized) ?: home.resolve("AppData").resolve("Local")

        /** XDG base directory: per the spec, unset, blank, or relative values fall back to [fallback]. */
        private fun xdgBase(env: (String) -> String?, name: String, fallback: Path): Path {
            val raw = env(name)?.nonBlank() ?: return fallback
            val path = runCatching { Path.of(raw) }.getOrNull() ?: return fallback
            return if (path.isAbsolute) path.normalize() else fallback
        }

        private fun normalized(raw: String): Path = normalized(Path.of(raw))

        private fun normalized(path: Path): Path = path.toAbsolutePath().normalize()

        private fun String.nonBlank(): String? = trim().takeIf { it.isNotEmpty() }
    }
}

/**
 * Picks the recovery root to use: [CiacolaAppPaths.recoveryDir], unless it does not exist yet while
 * a [CiacolaAppPaths.legacyRecoveryDirs] entry does, so recovery copies written by earlier releases
 * stay discoverable.
 */
fun CiacolaAppPaths.effectiveRecoveryDir(isDirectory: (Path) -> Boolean = Files::isDirectory): Path {
    if (isDirectory(recoveryDir)) return recoveryDir
    return legacyRecoveryDirs.firstOrNull { it != recoveryDir && isDirectory(it) } ?: recoveryDir
}
