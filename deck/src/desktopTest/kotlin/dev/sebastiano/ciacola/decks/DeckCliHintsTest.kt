package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.core.cli.CiacolaCommand
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths.HostOs
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The hints of the command line tools name only what the person can run: a package has no script and no Gradle. */
class DeckCliHintsTest {
    private val checkout = CiacolaCommand.of("/jbr/bin/java", "/", HostOs.Linux)
    private val mac = CiacolaCommand.of("/My Apps/Ciacola.app/Contents/MacOS/ciacola", "/", HostOs.MacOs)
    private val windows = CiacolaCommand.of("""C:\Ciacola\ciacola.exe""", "", HostOs.Windows)

    @Test
    fun `the help of a package names its program and nothing from the repository`() {
        val usage = DeckCli.usage(mac)
        assertTrue(usage.startsWith("Usage: '/My Apps/Ciacola.app/Contents/MacOS/ciacola' <command> [args]"), usage)
        for (word in listOf("scripts/", "Gradle", "-Pciacola", "lintDeck", "--rebuild", "--no-app", "PowerShell")) {
            assertFalse(word in usage, "$word in:\n$usage")
        }
        for (command in DeckCliCommands.all) assertTrue("  ${command.name}" in usage.lines(), command.name)
    }

    @Test
    fun `the help on Windows says how to see the output`() {
        val usage = DeckCli.usage(windows)
        assertTrue("PowerShell" in usage, usage)
        assertTrue("""& 'C:\Ciacola\ciacola.exe' lint --deck=<file.deck.json> | Out-Host""" in usage, usage)
    }

    @Test
    fun `the help of a checkout still names the script and the Gradle tasks`() {
        val usage = DeckCli.usage(checkout)
        assertTrue(usage.startsWith("Usage: scripts/ciacola-cli [--rebuild] [--no-app] <command>"), usage)
        assertTrue("  lint  (or lintDeck -Pciacola.*=...)" in usage.lines(), usage)
        assertTrue("  capture-request" in usage.lines(), usage)
    }

    @Test
    fun `a missing option names the Gradle property only in a checkout`() {
        assertEquals(" (or -Pciacola.deck=<id|path>)", gradleHint("ciacola.deck=<id|path>", checkout))
        assertEquals("", gradleHint("ciacola.deck=<id|path>", mac))
    }

    @Test
    fun `the format hint names the folder that was checked`() {
        val folder = File("/my talks")
        assertEquals(
            "'/My Apps/Ciacola.app/Contents/MacOS/ciacola' format --dir='${folder.absolutePath}'",
            DeckCanonicalizerCli.formatCommand(folder, mac),
        )
        assertEquals(
            "scripts/ciacola-cli format --dir='${folder.absolutePath}'",
            DeckCanonicalizerCli.formatCommand(folder, checkout),
        )
    }
}
