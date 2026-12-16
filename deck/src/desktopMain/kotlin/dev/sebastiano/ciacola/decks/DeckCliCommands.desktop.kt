package dev.sebastiano.ciacola.decks

/** Which command line object runs a [DeckCliCommand]. */
internal enum class DeckCliTool { Canonicalizer, Agent }

/** How one `-Pciacola.<name>=<value>` property turns into a CLI argument. */
internal sealed interface DeckCliProperty {
    /** `-Pciacola.<name>=v` becomes `--<flag>=v`. */
    data class Value(val flag: String) : DeckCliProperty

    /** `-Pciacola.<name>=true` becomes `--<flag>`; any other value adds nothing. */
    data class Switch(val flag: String) : DeckCliProperty
}

/**
 * One headless deck command. [name] is the short name (`lint`), [gradleTask] the matching
 * `:deck:` task (`lintDeck`). [modeArgs] are the arguments that select the mode, [addsDir] says
 * whether the Gradle task also passes `--dir=<decks folder>`, and [properties] lists the
 * `-Pciacola.*` properties that task reads, with the argument each one becomes.
 *
 * This table mirrors the `:deck:` JavaExec tasks in deck/build.gradle.kts. Keep the two in step.
 */
internal data class DeckCliCommand(
    val name: String,
    val gradleTask: String,
    val tool: DeckCliTool,
    val modeArgs: List<String>,
    val addsDir: Boolean,
    val properties: Map<String, DeckCliProperty>,
)

internal object DeckCliCommands {
    private fun value(flag: String) = DeckCliProperty.Value(flag)
    private fun switch(flag: String) = DeckCliProperty.Switch(flag)

    private val deck = "deck" to value("deck")
    private val json = "json" to switch("json")
    private val storyboardDir = "storyboardDir" to value("storyboard-dir")

    private val captureCommon = mapOf(
        deck,
        "slide" to value("slide"),
        "beat" to value("beat"),
        "out" to value("out"),
        "size" to value("size"),
        "theme" to value("theme"),
    )

    private fun agent(
        name: String,
        gradleTask: String,
        addsDir: Boolean,
        vararg properties: Pair<String, DeckCliProperty>,
    ) = DeckCliCommand(name, gradleTask, DeckCliTool.Agent, listOf("--$name"), addsDir, properties.toMap())

    val all: List<DeckCliCommand> = listOf(
        DeckCliCommand("format", "formatDecks", DeckCliTool.Canonicalizer, listOf("--format"), true, emptyMap()),
        DeckCliCommand(
            "verify-canonical", "verifyDecksCanonical", DeckCliTool.Canonicalizer, listOf("--verify"), true, emptyMap(),
        ),
        agent("magic-move-pairs", "magicMovePairs", addsDir = true, deck),
        DeckCliCommand(
            "lint", "lintDeck", DeckCliTool.Agent, listOf("--lint"), true,
            mapOf(
                deck,
                "slides" to value("slides"),
                "theme" to value("theme"),
                "failOn" to value("fail-on"),
                "insights" to value("insights"),
                "playbackCheck" to switch("playback-check"),
                "visualCritique" to switch("visual-critique"),
                "styleGuide" to value("style-guide"),
                "frameBudgetMs" to value("frame-budget-ms"),
                "playbackBackend" to value("playback-backend"),
                "fps" to value("fps"),
                "size" to value("size"),
                json,
            ),
        ),
        agent(
            "font-search", "fontSearch", addsDir = false,
            "query" to value("query"), "role" to value("role"), "category" to value("category"),
            "archetypes" to value("archetypes"), "variableOnly" to switch("variable-only"),
            "minAxes" to value("min-axes"), "register" to value("register"), "limit" to value("limit"),
            "allowSpecialists" to switch("allow-specialists"), json,
        ),
        agent(
            "font-pair", "fontPair", addsDir = false,
            "display" to value("display"), "body" to value("body"), "code" to value("code"),
            "register" to value("register"), "variableOnly" to switch("variable-only"),
            "exclude" to value("exclude"), "limit" to value("limit"),
            "allowSpecialists" to switch("allow-specialists"), json,
        ),
        agent(
            "font-embed", "fontEmbed", addsDir = true,
            deck, "display" to value("display"), "body" to value("body"), "code" to value("code"),
            "families" to value("families"), "applyTheme" to switch("apply-theme"),
            "theme" to value("theme"), json,
        ),
        agent("style-guides", "styleGuides", addsDir = false, "import" to value("import"), "select" to value("select"), json),
        agent(
            "verify-rewrite", "verifyRewrite", addsDir = false,
            "before" to value("before"), "after" to value("after"), "slide" to value("slide"), json,
        ),
        agent("insights-ignore-list", "insightsIgnoreList", addsDir = true, deck, json),
        agent(
            "insights-ignore-add", "insightsIgnoreAdd", addsDir = true,
            deck, "rule" to value("rule"), "scope" to value("scope"), "slide" to value("slide"),
            "node" to value("node"), "note" to value("note"), json,
        ),
        agent(
            "insights-ignore-restore", "insightsIgnoreRestore", addsDir = true,
            deck, "rule" to value("rule"), "scope" to value("scope"), "slide" to value("slide"),
            "node" to value("node"), "deleteWhenEmpty" to switch("delete-when-empty"), json,
        ),
        agent(
            "render-slides", "renderSlides", addsDir = true,
            deck, "slides" to value("slides"), "beats" to value("beats"), "out" to value("out"),
            "size" to value("size"), "theme" to value("theme"),
        ),
        agent(
            "export-video", "exportVideo", addsDir = true,
            deck, "slides" to value("slides"), "out" to value("out"), "fps" to value("fps"),
            "size" to value("size"), "theme" to value("theme"),
            // "direction" is handled on its own: forward adds nothing, backward adds --backward.
        ),
        DeckCliCommand(
            "capture-frames", "captureFrames", DeckCliTool.Agent, listOf("--capture-frames"), true,
            captureCommon + mapOf(
                "atMs" to value("at-ms"),
                "timeMs" to value("time-ms"),
                "loopMs" to value("loop-ms"),
            ),
        ),
        DeckCliCommand(
            "capture-video", "captureVideo", DeckCliTool.Agent, listOf("--capture-video"), true,
            captureCommon + mapOf(
                "from" to value("from"),
                "to" to value("to"),
                "fromMs" to value("from-ms"),
                "toMs" to value("to-ms"),
                "loopDurationMs" to value("loop-duration-ms"),
                "fps" to value("fps"),
            ),
        ),
        // A request file carries everything, so it takes no other property and no --dir.
        DeckCliCommand("capture-request", "", DeckCliTool.Agent, emptyList(), false, emptyMap()),
        agent("review-wait", "reviewWait", addsDir = false, deck, "timeout" to value("timeout"), storyboardDir),
        agent(
            "review-export", "reviewExport", addsDir = false,
            "includeTaken" to switch("include-taken"), deck, storyboardDir, json,
        ),
        // "comment" is handled on its own: it becomes --review-resolve=<id>.
        DeckCliCommand(
            "review-resolve", "reviewResolve", DeckCliTool.Agent, emptyList(), false,
            mapOf(
                deck,
                "resolution" to value("resolution"),
                "reviewStatus" to value("review-status"),
                storyboardDir,
            ),
        ),
        agent("review-clear-applied", "reviewClearApplied", addsDir = false, deck, storyboardDir),
    )

    /**
     * Properties that every `:deck:` agent task forwards as JVM system properties (see the
     * `afterEvaluate` block in deck/build.gradle.kts), besides `ciacola.deck`.
     */
    val forwardedSystemProperties: List<String> = listOf(
        "ciacola.decks.dir",
        "ciacola.home.dir",
        "ciacola.config.dir",
        "ciacola.cache.dir",
        "ciacola.log.dir",
        "ciacola.log.level",
        "ciacola.data.dir",
    )

    fun find(name: String): DeckCliCommand? {
        val bare = name.removePrefix(":deck:").removePrefix("deck:")
        return all.firstOrNull { it.name == bare || (it.gradleTask.isNotEmpty() && it.gradleTask == bare) }
    }
}
