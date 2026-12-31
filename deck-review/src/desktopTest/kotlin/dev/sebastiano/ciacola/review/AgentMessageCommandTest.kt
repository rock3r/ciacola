package dev.sebastiano.ciacola.review

import kotlin.test.Test
import kotlin.test.assertEquals

/** The agent's program gets the review message as one argument, with its quotes and line breaks. */
class AgentMessageCommandTest {
    private val messages = listOf(
        "Slide 2 \"Opening words\"\nHeader: \"Hello there\"\nPlease fix it",
        "\"All of it\" is \"in quotes\"",
        "\"quoted\"",
        "The folder \"C:\\my decks\\\" and a \\\"mark",
        "Ends with a backslash \\",
        "No quotes, but C:\\decks\\talk.deck.json",
        "plain",
    )

    @Test
    fun onWindowsTheProgramGetsTheMessageAsOneArgument() {
        for (message in messages) {
            val command = agentMessageCommand("agentapi", "conversation-1", message, osName = "Windows 11")
            val expected = listOf("agentapi", "send-message", "--title=Ciacola Slide Review", "conversation-1", message)
            assertEquals(expected, windowsArguments(windowsCommandLine(command)), message)
        }
    }

    @Test
    fun otherSystemsGetTheMessageUnchanged() {
        for (osName in listOf("Mac OS X", "Linux")) {
            for (message in messages) {
                assertEquals(message, agentMessageCommand("agentapi", "conversation-1", message, osName).last(), osName)
            }
        }
    }

    /**
     * The line that Java starts a Windows program with: it puts quotes around an argument with spaces that has
     * none around it, doubles the backslashes at its end, and does nothing about the quotes inside.
     */
    private fun windowsCommandLine(command: List<String>): String = command.joinToString(" ") { argument ->
        val isQuoted = argument.length >= 2 && argument.startsWith('"') && argument.endsWith('"')
        if (!isQuoted && argument.any { it.isWhitespace() }) {
            "\"" + argument + "\\".repeat(argument.takeLastWhile { it == '\\' }.length) + "\""
        } else {
            argument
        }
    }

    /**
     * How a Windows program splits that line, by the rules of the Microsoft C runtime: backslashes count only
     * before a quote, where two make one, and one that is left over makes the quote part of the text.
     */
    private fun windowsArguments(line: String): List<String> {
        val arguments = mutableListOf<String>()
        var current: StringBuilder? = null
        var inQuotes = false
        var index = 0
        while (index < line.length) {
            val char = line[index]
            if (char.isWhitespace() && !inQuotes) {
                current?.let { arguments += it.toString() }
                current = null
                index++
                continue
            }
            val text = current ?: StringBuilder().also { current = it }
            val backslashes = line.drop(index).takeWhile { it == '\\' }.length
            val next = line.getOrNull(index + backslashes)
            when {
                next == '"' -> {
                    text.append("\\".repeat(backslashes / 2))
                    if (backslashes % 2 == 1) text.append('"') else inQuotes = !inQuotes
                    index += backslashes + 1
                }
                backslashes > 0 -> {
                    text.append("\\".repeat(backslashes))
                    index += backslashes
                }
                else -> {
                    text.append(char)
                    index++
                }
            }
        }
        current?.let { arguments += it.toString() }
        return arguments
    }
}
