package dev.sebastiano.ciacola.decks

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import kotlin.test.Test
import kotlin.test.assertEquals

/** The help names every command and option of the tool, so nobody has to read the source to find them. */
class DeckCliHelpTest {
    private fun help(vararg args: String): String {
        val printed = ByteArrayOutputStream()
        val before = System.out
        System.setOut(PrintStream(printed, true))
        try {
            assertEquals(0, DeckAgentCli.runCli(arrayOf(*args)))
        } finally {
            System.setOut(before)
        }
        return printed.toString()
    }

    private fun String.names(flag: String) = Regex(Regex.escape("--$flag") + "(?![a-z-])").containsMatchIn(this)

    private val agentCommands = DeckCliCommands.all.filter { it.tool == DeckCliTool.Agent }

    @Test
    fun `the general help names every command`() {
        val general = help("--help")
        assertEquals(emptyList(), agentCommands.map { it.name }.filterNot { general.names(it) })
    }

    @Test
    fun `the help names every option of every command`() {
        val general = help("--help")
        val capture = help("--capture-frames", "--help")
        val missing = agentCommands.flatMap { command ->
            // The capture commands have a help text of their own.
            val text = if (command.name.startsWith("capture-")) capture else general
            (command.properties.values.map { it.flag } + command.otherFlags).filterNot { text.names(it) }.map { "${command.name} --$it" }
        }
        assertEquals(emptyList(), missing)
    }
}
