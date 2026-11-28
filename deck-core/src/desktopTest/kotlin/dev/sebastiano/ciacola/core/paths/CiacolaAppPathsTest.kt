package dev.sebastiano.ciacola.core.paths

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths.HostOs
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CiacolaAppPathsTest {
    private val home = abs("/home/tester")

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

        val appSupport = abs("/home/tester/Library/Application Support/Ciacola")
        assertEquals(appSupport, paths.configDir)
        assertEquals(abs("/home/tester/Library/Caches/Ciacola"), paths.cacheDir)
        assertEquals(abs("/home/tester/Library/Logs/Ciacola"), paths.logDir)
        assertEquals(appSupport, paths.dataDir)
        assertEquals(appSupport.resolve("recovery"), paths.recoveryDir)
        assertEquals(
            listOf(abs("/home/tester/Library/Application Support/ciacola/recovery")),
            paths.legacyRecoveryDirs,
        )
    }

    @Test
    fun `macOS ignores XDG and Windows environment variables`() {
        val paths = resolve(
            HostOs.MacOs,
            env = mapOf("XDG_CONFIG_HOME" to abs("/xdg/config").toString(), "APPDATA" to abs("/win/roaming").toString()),
        )

        assertEquals(abs("/home/tester/Library/Application Support/Ciacola"), paths.configDir)
    }

    @Test
    fun `Linux without XDG variables uses the XDG default fallbacks`() {
        val paths = resolve(HostOs.Linux)

        assertEquals(abs("/home/tester/.config/ciacola"), paths.configDir)
        assertEquals(abs("/home/tester/.cache/ciacola"), paths.cacheDir)
        assertEquals(abs("/home/tester/.local/state/ciacola/logs"), paths.logDir)
        assertEquals(abs("/home/tester/.local/share/ciacola"), paths.dataDir)
        assertEquals(abs("/home/tester/.local/share/ciacola/recovery"), paths.recoveryDir)
        assertEquals(emptyList(), paths.legacyRecoveryDirs)
    }

    @Test
    fun `Linux honours XDG base directory variables`() {
        val paths = resolve(
            HostOs.Linux,
            env = mapOf(
                "XDG_CONFIG_HOME" to abs("/xdg/config").toString(),
                "XDG_CACHE_HOME" to abs("/xdg/cache").toString(),
                "XDG_STATE_HOME" to abs("/xdg/state").toString(),
                "XDG_DATA_HOME" to abs("/xdg/data/").toString(),
            ),
        )

        assertEquals(abs("/xdg/config/ciacola"), paths.configDir)
        assertEquals(abs("/xdg/cache/ciacola"), paths.cacheDir)
        assertEquals(abs("/xdg/state/ciacola/logs"), paths.logDir)
        assertEquals(abs("/xdg/data/ciacola"), paths.dataDir)
        assertEquals(abs("/xdg/data/ciacola/recovery"), paths.recoveryDir)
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

        assertEquals(abs("/home/tester/.config/ciacola"), paths.configDir)
        assertEquals(abs("/home/tester/.cache/ciacola"), paths.cacheDir)
        assertEquals(abs("/home/tester/.local/state/ciacola/logs"), paths.logDir)
        assertEquals(abs("/home/tester/.local/share/ciacola"), paths.dataDir)
    }

    @Test
    fun `Windows uses APPDATA for config and LOCALAPPDATA for cache, logs, and data`() {
        val paths = resolve(
            HostOs.Windows,
            env = mapOf("APPDATA" to abs("/win/Roaming").toString(), "LOCALAPPDATA" to abs("/win/Local").toString()),
        )

        assertEquals(abs("/win/Roaming/Ciacola"), paths.configDir)
        assertEquals(abs("/win/Local/Ciacola/cache"), paths.cacheDir)
        assertEquals(abs("/win/Local/Ciacola/logs"), paths.logDir)
        assertEquals(abs("/win/Local/Ciacola/data"), paths.dataDir)
        assertEquals(abs("/win/Local/Ciacola/data/recovery"), paths.recoveryDir)
        assertEquals(listOf(abs("/win/Local/ciacola/recovery")), paths.legacyRecoveryDirs)
    }

    @Test
    fun `Windows without APPDATA variables falls back under the user profile`() {
        val paths = resolve(HostOs.Windows, env = mapOf("APPDATA" to " "))

        assertEquals(abs("/home/tester/AppData/Roaming/Ciacola"), paths.configDir)
        assertEquals(abs("/home/tester/AppData/Local/Ciacola/cache"), paths.cacheDir)
        assertEquals(abs("/home/tester/AppData/Local/Ciacola/logs"), paths.logDir)
        assertEquals(abs("/home/tester/AppData/Local/Ciacola/data"), paths.dataDir)
    }

    @Test
    fun `home override roots every directory under one folder on every OS`() {
        for (os in HostOs.entries) {
            val paths = resolve(
                os,
                properties = mapOf(CiacolaAppPaths.HOME_DIR_PROPERTY to abs("/tmp/ciacola-home").toString()),
                env = mapOf("XDG_CONFIG_HOME" to abs("/xdg/config").toString(), "APPDATA" to abs("/win/Roaming").toString()),
            )

            assertEquals(abs("/tmp/ciacola-home/config"), paths.configDir, "config on $os")
            assertEquals(abs("/tmp/ciacola-home/cache"), paths.cacheDir, "cache on $os")
            assertEquals(abs("/tmp/ciacola-home/logs"), paths.logDir, "logs on $os")
            assertEquals(abs("/tmp/ciacola-home/data"), paths.dataDir, "data on $os")
            assertEquals(abs("/tmp/ciacola-home/data/recovery"), paths.recoveryDir, "recovery on $os")
            assertEquals(emptyList(), paths.legacyRecoveryDirs, "legacy on $os")
        }
    }

    @Test
    fun `per-directory overrides take precedence over the home override`() {
        val paths = resolve(
            HostOs.Linux,
            properties = mapOf(
                CiacolaAppPaths.HOME_DIR_PROPERTY to abs("/tmp/home").toString(),
                CiacolaAppPaths.CONFIG_DIR_PROPERTY to abs("/custom/config").toString(),
                CiacolaAppPaths.CACHE_DIR_PROPERTY to abs("/custom/cache").toString(),
                CiacolaAppPaths.LOG_DIR_PROPERTY to abs("/custom/logs").toString(),
                CiacolaAppPaths.DATA_DIR_PROPERTY to abs("/custom/data").toString(),
            ),
        )

        assertEquals(abs("/custom/config"), paths.configDir)
        assertEquals(abs("/custom/cache"), paths.cacheDir)
        assertEquals(abs("/custom/logs"), paths.logDir)
        assertEquals(abs("/custom/data"), paths.dataDir)
        assertEquals(abs("/custom/data/recovery"), paths.recoveryDir)
    }

    @Test
    fun `a single per-directory override leaves the other directories on their defaults`() {
        val paths = resolve(
            HostOs.MacOs,
            properties = mapOf(CiacolaAppPaths.CACHE_DIR_PROPERTY to abs("/custom/cache").toString()),
        )

        assertEquals(abs("/custom/cache"), paths.cacheDir)
        assertEquals(abs("/home/tester/Library/Application Support/Ciacola"), paths.configDir)
        assertEquals(abs("/home/tester/Library/Logs/Ciacola"), paths.logDir)
        assertEquals(1, paths.legacyRecoveryDirs.size)
    }

    @Test
    fun `recovery override beats data and home overrides`() {
        val paths = resolve(
            HostOs.Windows,
            properties = mapOf(
                CiacolaAppPaths.HOME_DIR_PROPERTY to abs("/tmp/home").toString(),
                CiacolaAppPaths.DATA_DIR_PROPERTY to abs("/custom/data").toString(),
                CiacolaAppPaths.RECOVERY_DIR_PROPERTY to abs("/custom/recovery").toString(),
            ),
        )

        assertEquals(abs("/custom/data"), paths.dataDir)
        assertEquals(abs("/custom/recovery"), paths.recoveryDir)
        assertEquals(emptyList(), paths.legacyRecoveryDirs)
    }

    @Test
    fun `blank overrides are ignored and overrides are normalized`() {
        val paths = resolve(
            HostOs.Linux,
            properties = mapOf(
                CiacolaAppPaths.HOME_DIR_PROPERTY to "  ",
                CiacolaAppPaths.CONFIG_DIR_PROPERTY to " ${HOST_ROOT.resolve("custom/./nested/../config")} ",
            ),
        )

        assertEquals(abs("/custom/config"), paths.configDir)
        assertEquals(abs("/home/tester/.cache/ciacola"), paths.cacheDir)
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
        val properties = mapOf("os.name" to "Mac OS X", "user.home" to abs("/Users/someone").toString())
        val paths = CiacolaAppPaths.resolve(property = properties::get, env = { null })

        assertEquals(abs("/Users/someone/Library/Caches/Ciacola"), paths.cacheDir)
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

/** Host-absolute fixture path, so expectations hold on Windows drive-letter filesystems too. */
private fun abs(path: String): Path = HOST_ROOT.resolve(path.removePrefix("/")).normalize()

private val HOST_ROOT: Path = Path.of("").toAbsolutePath().root
