package dev.sebastiano.ciacola.core.paths

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths.HostOs
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CiacolaAppPathsTest {
    private val home = Path.of("/home/tester")

    private fun resolve(
        hostOs: HostOs,
        properties: Map<String, String> = emptyMap(),
        env: Map<String, String> = emptyMap(),
    ): CiacolaAppPaths = CiacolaAppPaths.resolve(
        property = properties::get,
        env = env::get,
        hostOs = hostOs,
        userHome = home,
    )

    @Test
    fun `macOS uses Library application support, caches, and logs`() {
        val paths = resolve(HostOs.MacOs)

        val appSupport = Path.of("/home/tester/Library/Application Support/Ciacola")
        assertEquals(appSupport, paths.configDir)
        assertEquals(Path.of("/home/tester/Library/Caches/Ciacola"), paths.cacheDir)
        assertEquals(Path.of("/home/tester/Library/Logs/Ciacola"), paths.logDir)
        assertEquals(appSupport, paths.dataDir)
        assertEquals(appSupport.resolve("recovery"), paths.recoveryDir)
        assertEquals(
            listOf(Path.of("/home/tester/Library/Application Support/ciacola/recovery")),
            paths.legacyRecoveryDirs,
        )
    }

    @Test
    fun `macOS ignores XDG and Windows environment variables`() {
        val paths = resolve(
            HostOs.MacOs,
            env = mapOf("XDG_CONFIG_HOME" to "/xdg/config", "APPDATA" to "/win/roaming"),
        )

        assertEquals(Path.of("/home/tester/Library/Application Support/Ciacola"), paths.configDir)
    }

    @Test
    fun `Linux without XDG variables uses the XDG default fallbacks`() {
        val paths = resolve(HostOs.Linux)

        assertEquals(Path.of("/home/tester/.config/ciacola"), paths.configDir)
        assertEquals(Path.of("/home/tester/.cache/ciacola"), paths.cacheDir)
        assertEquals(Path.of("/home/tester/.local/state/ciacola/logs"), paths.logDir)
        assertEquals(Path.of("/home/tester/.local/share/ciacola"), paths.dataDir)
        assertEquals(Path.of("/home/tester/.local/share/ciacola/recovery"), paths.recoveryDir)
        assertEquals(emptyList(), paths.legacyRecoveryDirs)
    }

    @Test
    fun `Linux honours XDG base directory variables`() {
        val paths = resolve(
            HostOs.Linux,
            env = mapOf(
                "XDG_CONFIG_HOME" to "/xdg/config",
                "XDG_CACHE_HOME" to "/xdg/cache",
                "XDG_STATE_HOME" to "/xdg/state",
                "XDG_DATA_HOME" to "/xdg/data/",
            ),
        )

        assertEquals(Path.of("/xdg/config/ciacola"), paths.configDir)
        assertEquals(Path.of("/xdg/cache/ciacola"), paths.cacheDir)
        assertEquals(Path.of("/xdg/state/ciacola/logs"), paths.logDir)
        assertEquals(Path.of("/xdg/data/ciacola"), paths.dataDir)
        assertEquals(Path.of("/xdg/data/ciacola/recovery"), paths.recoveryDir)
    }

    @Test
    fun `Linux ignores blank and relative XDG variables as the spec requires`() {
        val paths = resolve(
            HostOs.Linux,
            env = mapOf(
                "XDG_CONFIG_HOME" to "   ",
                "XDG_CACHE_HOME" to "relative/cache",
                "XDG_STATE_HOME" to "",
                "XDG_DATA_HOME" to "./data",
            ),
        )

        assertEquals(Path.of("/home/tester/.config/ciacola"), paths.configDir)
        assertEquals(Path.of("/home/tester/.cache/ciacola"), paths.cacheDir)
        assertEquals(Path.of("/home/tester/.local/state/ciacola/logs"), paths.logDir)
        assertEquals(Path.of("/home/tester/.local/share/ciacola"), paths.dataDir)
    }

    @Test
    fun `Windows uses APPDATA for config and LOCALAPPDATA for cache, logs, and data`() {
        val paths = resolve(
            HostOs.Windows,
            env = mapOf("APPDATA" to "/win/Roaming", "LOCALAPPDATA" to "/win/Local"),
        )

        assertEquals(Path.of("/win/Roaming/Ciacola"), paths.configDir)
        assertEquals(Path.of("/win/Local/Ciacola/cache"), paths.cacheDir)
        assertEquals(Path.of("/win/Local/Ciacola/logs"), paths.logDir)
        assertEquals(Path.of("/win/Local/Ciacola/data"), paths.dataDir)
        assertEquals(Path.of("/win/Local/Ciacola/data/recovery"), paths.recoveryDir)
        assertEquals(listOf(Path.of("/win/Local/ciacola/recovery")), paths.legacyRecoveryDirs)
    }

    @Test
    fun `Windows without APPDATA variables falls back under the user profile`() {
        val paths = resolve(HostOs.Windows, env = mapOf("APPDATA" to " "))

        assertEquals(Path.of("/home/tester/AppData/Roaming/Ciacola"), paths.configDir)
        assertEquals(Path.of("/home/tester/AppData/Local/Ciacola/cache"), paths.cacheDir)
        assertEquals(Path.of("/home/tester/AppData/Local/Ciacola/logs"), paths.logDir)
        assertEquals(Path.of("/home/tester/AppData/Local/Ciacola/data"), paths.dataDir)
    }

    @Test
    fun `home override roots every directory under one folder on every OS`() {
        for (os in HostOs.entries) {
            val paths = resolve(
                os,
                properties = mapOf(CiacolaAppPaths.HOME_DIR_PROPERTY to "/tmp/ciacola-home"),
                env = mapOf("XDG_CONFIG_HOME" to "/xdg/config", "APPDATA" to "/win/Roaming"),
            )

            assertEquals(Path.of("/tmp/ciacola-home/config"), paths.configDir, "config on $os")
            assertEquals(Path.of("/tmp/ciacola-home/cache"), paths.cacheDir, "cache on $os")
            assertEquals(Path.of("/tmp/ciacola-home/logs"), paths.logDir, "logs on $os")
            assertEquals(Path.of("/tmp/ciacola-home/data"), paths.dataDir, "data on $os")
            assertEquals(Path.of("/tmp/ciacola-home/data/recovery"), paths.recoveryDir, "recovery on $os")
            assertEquals(emptyList(), paths.legacyRecoveryDirs, "legacy on $os")
        }
    }

    @Test
    fun `per-directory overrides take precedence over the home override`() {
        val paths = resolve(
            HostOs.Linux,
            properties = mapOf(
                CiacolaAppPaths.HOME_DIR_PROPERTY to "/tmp/home",
                CiacolaAppPaths.CONFIG_DIR_PROPERTY to "/custom/config",
                CiacolaAppPaths.CACHE_DIR_PROPERTY to "/custom/cache",
                CiacolaAppPaths.LOG_DIR_PROPERTY to "/custom/logs",
                CiacolaAppPaths.DATA_DIR_PROPERTY to "/custom/data",
            ),
        )

        assertEquals(Path.of("/custom/config"), paths.configDir)
        assertEquals(Path.of("/custom/cache"), paths.cacheDir)
        assertEquals(Path.of("/custom/logs"), paths.logDir)
        assertEquals(Path.of("/custom/data"), paths.dataDir)
        assertEquals(Path.of("/custom/data/recovery"), paths.recoveryDir)
    }

    @Test
    fun `a single per-directory override leaves the other directories on their defaults`() {
        val paths = resolve(
            HostOs.MacOs,
            properties = mapOf(CiacolaAppPaths.CACHE_DIR_PROPERTY to "/custom/cache"),
        )

        assertEquals(Path.of("/custom/cache"), paths.cacheDir)
        assertEquals(Path.of("/home/tester/Library/Application Support/Ciacola"), paths.configDir)
        assertEquals(Path.of("/home/tester/Library/Logs/Ciacola"), paths.logDir)
        assertEquals(1, paths.legacyRecoveryDirs.size)
    }

    @Test
    fun `recovery override beats data and home overrides`() {
        val paths = resolve(
            HostOs.Windows,
            properties = mapOf(
                CiacolaAppPaths.HOME_DIR_PROPERTY to "/tmp/home",
                CiacolaAppPaths.DATA_DIR_PROPERTY to "/custom/data",
                CiacolaAppPaths.RECOVERY_DIR_PROPERTY to "/custom/recovery",
            ),
        )

        assertEquals(Path.of("/custom/data"), paths.dataDir)
        assertEquals(Path.of("/custom/recovery"), paths.recoveryDir)
        assertEquals(emptyList(), paths.legacyRecoveryDirs)
    }

    @Test
    fun `blank overrides are ignored and overrides are normalized`() {
        val paths = resolve(
            HostOs.Linux,
            properties = mapOf(
                CiacolaAppPaths.HOME_DIR_PROPERTY to "  ",
                CiacolaAppPaths.CONFIG_DIR_PROPERTY to " /custom/./nested/../config ",
            ),
        )

        assertEquals(Path.of("/custom/config"), paths.configDir)
        assertEquals(Path.of("/home/tester/.cache/ciacola"), paths.cacheDir)
    }

    @Test
    fun `relative overrides resolve against the working directory`() {
        val paths = resolve(
            HostOs.Linux,
            properties = mapOf(CiacolaAppPaths.HOME_DIR_PROPERTY to "build/ciacola-home"),
        )

        assertTrue(paths.configDir.isAbsolute)
        assertEquals(Path.of("build/ciacola-home/config").toAbsolutePath().normalize(), paths.configDir)
    }

    @Test
    fun `host OS is detected from os name`() {
        assertEquals(HostOs.MacOs, HostOs.fromOsName("Mac OS X"))
        assertEquals(HostOs.MacOs, HostOs.fromOsName("Darwin"))
        assertEquals(HostOs.Windows, HostOs.fromOsName("Windows 11"))
        assertEquals(HostOs.Linux, HostOs.fromOsName("Linux"))
        assertEquals(HostOs.Linux, HostOs.fromOsName("FreeBSD"))
        assertEquals(HostOs.Linux, HostOs.fromOsName(null))
    }

    @Test
    fun `resolve reads os name and user home from properties by default`() {
        val properties = mapOf("os.name" to "Mac OS X", "user.home" to "/Users/someone")
        val paths = CiacolaAppPaths.resolve(property = properties::get, env = { null })

        assertEquals(Path.of("/Users/someone/Library/Caches/Ciacola"), paths.cacheDir)
    }

    @Test
    fun `effective recovery dir prefers the current location when it exists`() {
        val root = Files.createTempDirectory("ciacola-paths")
        val current = root.resolve("Ciacola/recovery").createDirectories()
        val legacy = root.resolve("legacy/recovery").createDirectories()
        val paths = CiacolaAppPaths(
            configDir = root,
            cacheDir = root,
            logDir = root,
            dataDir = root.resolve("Ciacola"),
            legacyRecoveryDirs = listOf(legacy),
        )

        assertEquals(current, paths.effectiveRecoveryDir())
    }

    @Test
    fun `effective recovery dir falls back to an existing legacy location`() {
        val root = Files.createTempDirectory("ciacola-paths")
        val legacy = root.resolve("legacy/recovery").createDirectories()
        val paths = CiacolaAppPaths(
            configDir = root,
            cacheDir = root,
            logDir = root,
            dataDir = root.resolve("Ciacola"),
            legacyRecoveryDirs = listOf(root.resolve("missing/recovery"), legacy),
        )

        assertEquals(legacy, paths.effectiveRecoveryDir())
    }

    @Test
    fun `effective recovery dir uses the current location when nothing exists yet`() {
        val root = Files.createTempDirectory("ciacola-paths")
        val paths = CiacolaAppPaths(
            configDir = root,
            cacheDir = root,
            logDir = root,
            dataDir = root.resolve("Ciacola"),
            legacyRecoveryDirs = listOf(root.resolve("legacy/recovery")),
        )

        assertEquals(root.resolve("Ciacola/recovery"), paths.effectiveRecoveryDir())
    }
}
