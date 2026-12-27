package dev.sebastiano.ciacola.decks

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DeckCliTest {

    private val decksDir = "/repo/deck/src/desktopMain/resources/decks"

    private fun <T> withDecksDir(block: () -> T): T {
        val previous = System.getProperty("ciacola.cli.defaultDecksDir")
        System.setProperty("ciacola.cli.defaultDecksDir", decksDir)
        try {
            return block()
        } finally {
            if (previous == null) System.clearProperty("ciacola.cli.defaultDecksDir")
            else System.setProperty("ciacola.cli.defaultDecksDir", previous)
        }
    }

    private fun resolve(vararg step: String) = withDecksDir { DeckCli.resolve(step.toList()) }

    @Test
    fun `short lint name adds the mode flag and the decks folder`() {
        val invocation = resolve("lint", "--deck=foundation", "--json")
        assertEquals(DeckCliTool.Agent, invocation.tool)
        assertEquals(listOf("--lint", "--dir=$decksDir", "--deck=foundation", "--json"), invocation.args)
    }

    @Test
    fun `system properties are taken out of the tool's arguments`() {
        val invocation = resolve("lint", "-Dciacola.home.dir=/tmp/home", "--deck=foundation")
        assertEquals(listOf("--lint", "--dir=$decksDir", "--deck=foundation"), invocation.args)
        assertEquals(mapOf("ciacola.home.dir" to "/tmp/home"), invocation.systemProperties)
    }

    @Test
    fun `an explicit dir replaces the default one`() {
        val invocation = resolve("lint", "--deck=foundation", "--dir=/elsewhere")
        assertEquals(listOf("--lint", "--deck=foundation", "--dir=/elsewhere"), invocation.args)
    }

    @Test
    fun `a decks folder system property replaces the default dir of a native command`() {
        val invocation = resolve("insights-ignore-add", "--deck=x", "-Dciacola.decks.dir=/other", "--rule=r")
        assertEquals(listOf("--insights-ignore-add", "--dir=/other", "--deck=x", "--rule=r"), invocation.args)
        assertEquals("/other", invocation.systemProperties["ciacola.decks.dir"])
        // format and verify keep the repository folder, like their Gradle tasks.
        assertEquals(listOf("--format", "--dir=$decksDir"), resolve("format", "-Dciacola.decks.dir=/other").args)
    }

    @Test
    fun `a path that starts in the home folder is expanded in every option that takes one`() {
        val home = System.getProperty("user.home")
        assertEquals(
            listOf("--render-slides", "--deck=$home/talk.deck.json", "--dir=$home", "--out=$home/stills"),
            resolve("render-slides", "--deck=~/talk.deck.json", "--dir=~", "--out=~/stills").args,
        )
        assertEquals("--style-guide=$home/seb.md", resolve("lint", "--deck=x", "--style-guide=~/seb.md").args.last())
        assertEquals("--import=$home/seb.md", resolve("style-guides", "--import=~/seb.md").args.last())
        assertEquals("--storyboard-dir=$home/s", resolve("review-export", "--deck=x", "--storyboard-dir=~/s").args.last())
        assertEquals("--body=$home/a.ttf", resolve("font-pair", "--body=~/a.ttf").args.last())
        assertEquals(listOf("--capture-request=$home/r.json"), resolve("capture-request", "--capture-request=~/r.json").args)
        assertEquals(
            listOf("--verify-rewrite", "--before=@$home/a.txt", "--after=~/ is the home folder"),
            resolve("verify-rewrite", "--before=@~/a.txt", "--after=~/ is the home folder").args,
        )

        val gradleStyle = resolve("renderSlides", "-Pciacola.deck=x", "-Pciacola.decks.dir=~/decks", "-Pciacola.out=~/stills")
        assertEquals(listOf("--render-slides", "--dir=$home/decks", "--deck=x", "--out=$home/stills"), gradleStyle.args)
        assertEquals("$home/decks", gradleStyle.systemProperties["ciacola.decks.dir"])

        // An option may also stand apart from its value, which the shell then expands itself.
        assertEquals(listOf("--font-pair", "--display", "Inter"), resolve("font-pair", "--display", "Inter").args)
        // Another user's home folder, and a ~ that is not a folder of its own, stay as they are.
        assertEquals("--out=~someone/x", resolve("render-slides", "--deck=x", "--out=~someone/x").args.last())
        assertEquals("--out=a/~/x", resolve("render-slides", "--deck=x", "--out=a/~/x").args.last())
    }

    @Test
    fun `a value flag given twice is an error, and an explicit dir replaces the default one`() {
        assertFailsWith<IllegalArgumentException> { resolve("lint", "--deck=a", "--deck=b") }
        assertFailsWith<IllegalArgumentException> { resolve("lintDeck", "-Pciacola.deck=a", "--deck=b") }
        assertEquals(listOf("--format", "--dir=/other"), resolve("formatDecks", "--dir=/other").args)
        assertEquals(listOf("--lint", "--deck=x", "--dir=/other"), resolve("lintDeck", "-Pciacola.deck=x", "--dir=/other").args)
        assertEquals("--dir", DeckCli.repeatedFlag(listOf("--dir=a", "--json", "--json", "--dir=b")))
        assertNull(DeckCli.repeatedFlag(listOf("--dir=a", "--json", "--json")))
    }

    @Test
    fun `gradle task name with properties gives the task's arguments and system properties`() {
        val invocation = resolve(
            "lintDeck",
            "-Pciacola.deck=foundation",
            "-Pciacola.json=true",
            "-Pciacola.playbackCheck=false",
            "-Pciacola.failOn=warning",
        )
        assertEquals(
            listOf("--lint", "--dir=$decksDir", "--deck=foundation", "--fail-on=warning", "--json"),
            invocation.args,
        )
        assertEquals(mapOf("ciacola.deck" to "foundation"), invocation.systemProperties)
        assertTrue(invocation.warnings.isEmpty())
    }

    @Test
    fun `gradle task name accepts the deck prefix and a decks folder override`() {
        val invocation = resolve(":deck:lintDeck", "-Pciacola.deck=x", "-Pciacola.decks.dir=/other")
        assertEquals(listOf("--lint", "--dir=/other", "--deck=x"), invocation.args)
        assertEquals("/other", invocation.systemProperties["ciacola.decks.dir"])
    }

    @Test
    fun `gradle task name accepts the deck prefix without the first colon`() {
        val invocation = resolve("deck:lintDeck", "-Pciacola.deck=foundation")
        assertEquals(listOf("--lint", "--dir=$decksDir", "--deck=foundation"), invocation.args)
        assertEquals(resolve(":deck:lintDeck", "-Pciacola.deck=foundation"), invocation)
    }

    @Test
    fun `format and verify always use the repository decks folder`() {
        assertEquals(listOf("--format", "--dir=$decksDir"), resolve("formatDecks").args)
        assertEquals(listOf("--verify", "--dir=$decksDir"), resolve("verify-canonical").args)
        assertEquals(DeckCliTool.Canonicalizer, resolve("format").tool)
    }

    @Test
    fun `capture request takes a file name, a flag or the gradle property`() {
        assertEquals(listOf("--capture-request=req.json"), resolve("capture-request", "req.json").args)
        assertEquals(listOf("--capture-request=req.json"), resolve("capture-request", "--capture-request=req.json").args)
        assertEquals(
            listOf("--capture-request=req.json"),
            resolve("captureFrames", "-Pciacola.request=req.json", "-Pciacola.slide=2").args,
        )
        assertFailsWith<IllegalArgumentException> { resolve("capture-request") }
    }

    @Test
    fun `capture frames maps its own properties after the shared ones`() {
        val invocation = resolve("captureFrames", "-Pciacola.deck=d", "-Pciacola.atMs=0,120", "-Pciacola.slide=beats")
        assertEquals(
            listOf("--capture-frames", "--dir=$decksDir", "--deck=d", "--slide=beats", "--at-ms=0,120"),
            invocation.args,
        )
        val pick = resolve("captureFrames", "-Pciacola.deck=d", "-Pciacola.pick=960,540", "-Pciacola.loopMs=5")
        assertEquals(listOf("--capture-frames", "--dir=$decksDir", "--deck=d", "--loop-ms=5", "--pick=960,540"), pick.args)
        assertEquals(
            listOf("--capture-frames", "--dir=$decksDir", "--deck=d", "--loop-seams"),
            resolve("captureFrames", "-Pciacola.deck=d", "-Pciacola.loopSeams=true").args,
        )
        val sheet = resolve("captureFrames", "-Pciacola.deck=d", "-Pciacola.around=900", "-Pciacola.spanMs=200", "-Pciacola.tiles=6")
        assertEquals(
            listOf("--capture-frames", "--dir=$decksDir", "--deck=d", "--around=900", "--span-ms=200", "--tiles=6"),
            sheet.args,
        )
        val strip = resolve("captureFrames", "-Pciacola.deck=d", "-Pciacola.around=900", "-Pciacola.strip=0,5,9,5", "-Pciacola.stepMs=8")
        assertEquals(
            listOf("--capture-frames", "--dir=$decksDir", "--deck=d", "--around=900", "--strip=0,5,9,5", "--step-ms=8"),
            strip.args,
        )
    }

    @Test
    fun `review resolve takes the comment id as a word or a property`() {
        assertEquals(
            listOf("--review-resolve=c1", "--deck=d", "--resolution=done"),
            resolve("review-resolve", "c1", "--deck=d", "--resolution=done").args,
        )
        assertEquals(
            listOf("--review-resolve=c1", "--deck=d", "--resolution=done"),
            resolve("reviewResolve", "-Pciacola.comment=c1", "-Pciacola.deck=d", "-Pciacola.resolution=done").args,
        )
        // Without an id the tool itself reports the missing comment, as with Gradle.
        assertEquals(listOf("--review-resolve=", "--deck=d"), resolve("reviewResolve", "-Pciacola.deck=d").args)
    }

    @Test
    fun `export video direction becomes the backward flag`() {
        val backward = resolve("exportVideo", "-Pciacola.deck=d", "-Pciacola.direction=backward")
        assertEquals(listOf("--export-video", "--dir=$decksDir", "--deck=d", "--backward"), backward.args)
        assertFailsWith<IllegalArgumentException> { resolve("exportVideo", "-Pciacola.direction=sideways") }
    }

    @Test
    fun `export video can check for flashes without a video`() {
        val check = resolve("exportVideo", "-Pciacola.deck=d", "-Pciacola.checkOnly=true")
        assertEquals(listOf("--export-video", "--dir=$decksDir", "--deck=d", "--check-only"), check.args)
    }

    @Test
    fun `export video takes the samples of the motion blur`() {
        val blur = resolve("exportVideo", "-Pciacola.deck=d", "-Pciacola.motionBlur=12")
        assertEquals(listOf("--export-video", "--dir=$decksDir", "--deck=d", "--motion-blur=12"), blur.args)
    }

    @Test
    fun `an unknown property is ignored with a warning`() {
        val invocation = resolve("formatDecks", "-Pciacola.deck=x")
        assertEquals(1, invocation.warnings.size)
        assertEquals(emptyMap(), invocation.systemProperties)
    }

    @Test
    fun `steps split on then and an empty step is an error`() {
        assertEquals(
            listOf(listOf("format"), listOf("lint", "--deck=d")),
            DeckCli.splitSteps(listOf("format", "--then", "lint", "--deck=d")),
        )
        assertFailsWith<IllegalArgumentException> { DeckCli.splitSteps(listOf("format", "--then")) }
    }

    @Test
    fun `unknown command is an error and the app only treats commands as commands`() {
        assertFailsWith<IllegalArgumentException> { resolve("nonsense") }
        assertTrue(DeckCli.isCommand(arrayOf("lint", "--deck=d")))
        assertTrue(DeckCli.isCommand(arrayOf("agent", "--lint")))
        for (help in listOf("help", "--help", "-h")) {
            assertTrue(DeckCli.isCommand(arrayOf(help)), "$help prints the usage instead of opening a window")
        }
        assertTrue(!DeckCli.isCommand(arrayOf("-psn_0_12345")))
        assertTrue(!DeckCli.isCommand(emptyArray()))
    }

    /**
     * The command table must read the same properties as the `:deck:` tasks in deck/build.gradle.kts.
     * This reads the build script as text, so a property added to a task without adding it to the
     * table fails here instead of being ignored by scripts/ciacola-cli.
     */
    @Test
    fun `command table matches the gradle tasks`() {
        val script = listOf(File("build.gradle.kts"), File("deck/build.gradle.kts")).first { it.isFile }.readText()
        val propertyNames = Regex("""val (requested\w+Prop) = (?:ciacolaArgProp\("([^"]+)"\)|providers\.systemProperty\("([^"]+)"\))""")
            .findAll(script)
            .associate { it.groupValues[1] to it.groupValues[2].ifEmpty { it.groupValues[3] } }
        fun propsIn(text: String) = Regex("""requested\w+Prop""").findAll(text)
            .mapNotNull { propertyNames[it.value] }
            .toSet()
        val captureShared = propsIn(script.substringAfter("fun JavaExec.captureArgs").substringBefore("\n}\n"))
        val tasks = Regex("""tasks\.register<JavaExec>\("(\w+)"\) \{""").findAll(script).map { match ->
            val body = script.substring(match.range.last).substringBefore("\n}\n")
            Triple(match.groupValues[1], body, propsIn(body))
        }.filter { (_, body) -> "DeckAgentCli" in body || "DeckCanonicalizerCli" in body || "captureArgs" in body }
            .filter { (name) -> name != "importLegacyOverrides" }
            .toList()
        assertTrue(tasks.size >= 17, "Found only ${tasks.map { it.first }}")
        for ((name, body, props) in tasks) {
            val command = assertNotNull(DeckCliCommands.find(name), "No command for :deck:$name")
            val expected = if ("captureArgs" in body) props + captureShared else props
            val known = command.properties.keys.map { "ciacola.$it" }.toSet() + DeckCli.extraKnownProperties(command)
            assertEquals(expected.sorted(), known.sorted(), "Properties of :deck:$name")
        }
    }
}
