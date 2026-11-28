package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class AppDataRecoveryRootTest {
    private val appPaths = CiacolaAppPaths(
        configDir = Path.of("/app/config"),
        cacheDir = Path.of("/app/cache"),
        logDir = Path.of("/app/logs"),
        dataDir = Path.of("/app/data"),
        legacyRecoveryDirs = listOf(Path.of("/legacy/ciacola/recovery")),
    )

    @Test
    fun `recovery dir system property keeps its name`() {
        assertEquals("ciacola.recovery.dir", RECOVERY_DIR_SYSTEM_PROPERTY)
    }

    @Test
    fun `explicit recovery override wins over app paths`() {
        val root = resolveAppDataRecoveryRoot(
            overrideProperty = " /custom/./recovery ",
            appPaths = appPaths,
            isDirectory = { true },
        )

        assertEquals(Path.of("/custom/recovery"), root)
    }

    @Test
    fun `without override the root delegates to the app data recovery dir`() {
        val root = resolveAppDataRecoveryRoot(
            overrideProperty = "  ",
            appPaths = appPaths,
            isDirectory = { false },
        )

        assertEquals(Path.of("/app/data/recovery"), root)
    }

    @Test
    fun `existing legacy recovery root is kept until the new location exists`() {
        val legacy = Path.of("/legacy/ciacola/recovery")

        assertEquals(
            legacy,
            resolveAppDataRecoveryRoot(overrideProperty = null, appPaths = appPaths, isDirectory = { it == legacy }),
        )
        assertEquals(
            Path.of("/app/data/recovery"),
            resolveAppDataRecoveryRoot(overrideProperty = null, appPaths = appPaths, isDirectory = { true }),
        )
    }

    @Test
    fun `home override yields a deterministic recovery root`() {
        val properties = mapOf(
            CiacolaAppPaths.HOME_DIR_PROPERTY to "/tmp/ciacola-home",
            "os.name" to "Windows 11",
        )
        val root = resolveAppDataRecoveryRoot(
            overrideProperty = null,
            appPaths = CiacolaAppPaths.resolve(property = properties::get, env = { null }),
            isDirectory = { false },
        )

        assertEquals(Path.of("/tmp/ciacola-home/data/recovery"), root)
    }
}
