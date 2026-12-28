package dev.sebastiano.ciacola.decks

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Keeps the skill in `agent-plugin/` in step with the command line tool that it describes. */
@OptIn(ExperimentalPathApi::class)
class AgentPluginSkillTest {
    private val plugin: File =
        generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }
            .resolve("agent-plugin")
    private val skillFile = plugin.resolve("skills/ciacola-basics/SKILL.md")
    private val skill = skillFile.readText()

    private val inlineCode = Regex("`([^`\n]+)`")
    private val optionInText = Regex("""^--([a-z][a-z-]*)(?:=(.+))?$""")
    private val commandName = Regex("^[a-z]+(?:-[a-z]+)+$")

    /** The arguments of a line that runs the program, without the program and the pipe, or null for another line. */
    private fun commandIn(line: String): List<String>? {
        val rest = line.trim().removeSuffix("| Out-Host").trim().let {
            when {
                it.startsWith("ciacola ") -> it.removePrefix("ciacola ")
                it.startsWith("& '") -> it.substringAfter("ciacola.exe' ", "").ifEmpty { return null }
                else -> return null
            }
        }
        return Regex("""(?:[^\s"]|"[^"]*")+""").findAll(rest).map { it.value.replace("\"", "") }.toList()
    }

    /** What the command line tool says about [args] without running them, or null when it takes them. */
    private fun problemWith(args: List<String>): String? {
        if (args == listOf("help")) return null
        // The tool checks the arguments of each step before the first one runs only in a chain.
        return runCatching { DeckCli.resolveChain(args + DeckCli.THEN + args) }.exceptionOrNull()?.message
    }

    private fun optionsOf(command: DeckCliCommand): Set<String> =
        (command.properties.values.map { it.flag } + command.otherFlags + if (command.addsDir) listOf("dir") else emptyList()).toSet()

    /** Everything in [text] that the command line tool does not have. */
    private fun problemsIn(text: String): List<String> = buildList {
        for (section in text.split(Regex("(?m)^## "))) {
            val fences = section.split(Regex("(?m)^ *```.*$"))
            val code = fences.filterIndexed { index, _ -> index % 2 == 1 }.flatMap { it.lines() }
            val spans = fences.filterIndexed { index, _ -> index % 2 == 0 }
                .flatMap { prose -> inlineCode.findAll(prose).map { it.groupValues[1] } }
            val commands = (code + spans).mapNotNull(::commandIn)
            for (args in commands) problemWith(args)?.let { add("${args.joinToString(" ")}: $it") }

            for (name in spans.filter { commandName.matches(it) }) {
                if (DeckCliCommands.all.none { it.name == name }) add("No command $name")
            }
            // An option in the text belongs to a command that the same section shows.
            for (match in spans.mapNotNull { optionInText.matchEntire(it) }) {
                val option = match.groupValues[1]
                val takers = commands.filter { args ->
                    DeckCliCommands.all.firstOrNull { it.name == args.first() }?.let { option in optionsOf(it) } == true
                }
                if (takers.isEmpty()) add("No command in this section takes --$option")
                if (match.groupValues[2].isEmpty() || takers.isEmpty()) continue
                val problems = takers.map { args -> problemWith(args.filterNot { it.startsWith("--$option=") } + match.value) }
                if (problems.none { it == null }) add("${match.value}: ${problems.first()}")
            }
        }
    }

    @Test
    fun `every command and option in the skill exists`() {
        assertEquals(emptyList(), problemsIn(skill))
        val shown = skill.lines().mapNotNull(::commandIn).map { it.first() }.toSet()
        assertEquals(
            setOf("unpack", "lint", "capture-frames", "review-wait", "review-export", "review-resolve", "pack"),
            shown,
        )
    }

    @Test
    fun `the check finds wrong commands, options and values`() {
        fun broken(old: String, new: String): List<String> {
            assertTrue(old in skill, "The skill no longer has: $old")
            return problemsIn(skill.replaceFirst(old, new))
        }
        assertTrue(broken("ciacola lint --deck", "ciacola check --deck").any { "Unknown command 'check'" in it })
        assertTrue(broken("--timeout=30m", "--time-out=30m").any { "--time-out" in it })
        assertTrue(broken("--sheet=beat", "--sheet=beats").isNotEmpty())
        assertTrue(broken("`--fail-on=warning`", "`--fail-on=warn`").any { "Invalid --fail-on value" in it })
        assertTrue(broken("`--tiles=24`", "`--tile=24`").any { "takes --tile" in it })
        assertTrue(broken("`capture-frames`", "`capture-stills`").any { "No command capture-stills" in it })
        assertTrue(broken("ciacola.exe' lint", "ciacola.exe' lnt").any { "Unknown command 'lnt'" in it })
    }

    @Test
    fun `the example deck loads and has no lint errors`() {
        val example = skill.substringAfter("```json\n").substringBefore("```")
        val root = Files.createTempDirectory("agent-plugin-skill")
        val out = ByteArrayOutputStream()
        val originalOut = System.out
        val originalErr = System.err
        try {
            val deck = Files.writeString(root.resolve("my-talk.deck.json"), example)
            val both = PrintStream(out, true, StandardCharsets.UTF_8)
            System.setOut(both)
            System.setErr(both)
            val code = DeckCli.run(arrayOf("lint", "--deck=$deck", "-Dciacola.home.dir=${root.resolve("home")}"))
            assertEquals(0, code, out.toString(StandardCharsets.UTF_8))
        } finally {
            System.setOut(originalOut)
            System.setErr(originalErr)
            root.deleteRecursively()
        }
    }

    @Test
    fun `the exit codes in the skill are the ones of the tool`() {
        assertTrue("Exit code ${DeckReviewCli.EXIT_OK} means that you have comments" in skill)
        assertTrue("Exit code ${DeckReviewCli.EXIT_TIMEOUT} means that no comment came in time" in skill)
    }

    @Test
    fun `the skill needs no repository`() {
        for (word in listOf("gradle", "scripts/", ":deck:", "-pciacola", "docs/", "src/", ".agents/")) {
            assertFalse(word in skill.lowercase(), "The skill names $word")
        }
    }

    @Test
    fun `the plugin files name the plugin and the skill`() {
        fun json(name: String): JsonObject = Json.parseToJsonElement(plugin.resolve(".claude-plugin/$name").readText()).jsonObject
        val manifest = json("plugin.json")
        assertEquals("ciacola", manifest.getValue("name").jsonPrimitive.content)
        assertEquals("Apache-2.0", manifest.getValue("license").jsonPrimitive.content)
        for (field in listOf("version", "description")) {
            assertTrue(manifest.getValue(field).jsonPrimitive.content.isNotBlank(), field)
        }
        val listed = json("marketplace.json").getValue("plugins").jsonArray.single().jsonObject
        assertEquals("ciacola", listed.getValue("name").jsonPrimitive.content)

        // A skill needs its folder's name, and a description of at most 1,024 characters.
        val header = skill.removePrefix("---\n").substringBefore("\n---\n").lines()
        assertTrue("name: ${skillFile.parentFile.name}" in header, "$header")
        val description = header.single { it.startsWith("description: ") }.removePrefix("description: ")
        assertTrue(description.length in 1..1024, "${description.length} characters")
        assertFalse(": " in description, "A plain YAML value cannot have a colon and a space")
    }
}
