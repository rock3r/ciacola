import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JvmVendorSpec

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.plugin.compose)
    alias(libs.plugins.kotlin.plugin.serialization)
    alias(libs.plugins.compose)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(project(":deck-core"))
            implementation(project(":deck-effects"))
            implementation(project(":deck-presenter"))
            implementation(project(":deck-review"))
            implementation(project(":deck-timeline"))
            implementation(project(":deck-inspector"))
            implementation(project(":storyboard"))
            implementation(project(":storyboard-easel"))
            implementation(project(":storyboard-layout"))
            implementation(project(":storyboard-text"))
            implementation(project(":storyboard-warp"))
            implementation(libs.compose.hotReload.runtimeApi)
            implementation(libs.kotlinx.serialization.json)
        }
        getByName("desktopTest").dependencies {
            @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
            implementation(compose.uiTest)
            implementation(libs.spectre.core)
            implementation(libs.spectre.testing)
            implementation(libs.spectre.recording)
            runtimeOnly(libs.spectre.recording.macos)
        }
    }
}

val jbr25 = javaToolchains.launcherFor {
    languageVersion = JavaLanguageVersion.of(25)
    vendor = JvmVendorSpec.JETBRAINS
}

val requestedDeckProp = providers.systemProperty("ciacola.deck")
    .orElse(providers.gradleProperty("ciacola.deck"))

tasks.named<Test>("desktopTest") {
    maxHeapSize = "3g"
    // A coroutine exception nothing caught fails the *next* test as `UncaughtExceptionsBeforeTest`,
    // and Gradle's log drops the original. LeakedCoroutineExceptionReporter prints it as it happens
    // with this marker; echo just those lines so the build log names it (#288).
    addTestOutputListener { descriptor, event ->
        if (event.message.startsWith("[leaked coroutine exception]")) {
            logger.lifecycle("${descriptor.className}.${descriptor.name} ${event.message.trimEnd()}")
        }
    }
    exclude("**/*SpectreTest.class")
    listOf("CIACOLA_RENDER_WS3_PNGS", "CIACOLA_VIDEO_EXPORT_JOB", "CIACOLA_VIDEO_EXPORT_OUT_DIR", "CIACOLA_VIDEO_EXPORT_SPANS_DIR").forEach { key ->
        providers.environmentVariable(key).orNull?.let { environment(key, it) }
    }
    listOf(
        "ciacola.renderWs3Pngs",
        "ciacola.spotRenderDir",
        "ciacola.deck",
        "ciacola.foundationPreview.dir",
        "ciacola.videoExportJob",
        "ciacola.videoExportOutDir",
        "ciacola.videoExportSpansDir",
        "ciacola.updateShortcutDocs",
    ).forEach { key ->
        providers.systemProperty(key).orNull?.let { systemProperty(key, it) }
    }
    if (providers.systemProperty("ciacola.videoExportJob").isPresent ||
        providers.environmentVariable("CIACOLA_VIDEO_EXPORT_JOB").isPresent
    ) {
        jvmArgs("-Dapple.awt.UIElement=true")
        systemProperty("apple.awt.UIElement", "true")
    }
}

val sckRecording = providers.gradleProperty("ciacola.sckRecording")
    .map { it.equals("true", ignoreCase = true) }
    .getOrElse(false)
val desktopTestTask = tasks.named<Test>("desktopTest")
tasks.register<Test>("spectreTest") {
    description = "Runs real-window Spectre 0.10.0 E2E tests on JetBrains Runtime 25."
    group = "verification"
    maxHeapSize = "3g"
    javaLauncher.set(jbr25)
    testClassesDirs = desktopTestTask.get().testClassesDirs
    classpath = desktopTestTask.get().classpath
    include("**/*SpectreTest.class")
    systemProperty("java.awt.headless", "false")
    if (!sckRecording) {
        jvmArgs("-Dapple.awt.UIElement=true")
        systemProperty("apple.awt.UIElement", "true")
    } else {
        systemProperty("apple.awt.UIElement", "false")
    }
    listOf(
        "CIACOLA_QA_WORKER",
        "CIACOLA_QA_ROOT",
        "CIACOLA_SPECTRE_CAPTURE_DIR",
        "CIACOLA_DOGFOOD_OUT_DIR",
        "FFMPEG_BIN",
    ).forEach { key ->
        providers.environmentVariable(key).orNull?.let { environment(key, it) }
    }
    listOf("ciacola.qa.worker", "ciacola.qa.root", "ciacola.dogfoodOutDir", "ciacola.dogfoodCuesDir").forEach { key ->
        providers.systemProperty(key).orNull?.let { systemProperty(key, it) }
    }
    requestedDeckProp.orNull?.let { systemProperty("ciacola.deck", it) }
    outputs.upToDateWhen { false }
}

compose.desktop {
    application {
        mainClass = "dev.sebastiano.ciacola.MainKt"
        javaHome = jbr25.get().metadata.installationPath.asFile.absolutePath
        // Name the macOS application menu and Dock item "Ciacola", for `:deck:run` and the packaged app.
        if (System.getProperty("os.name").orEmpty().startsWith("Mac", ignoreCase = true)) {
            jvmArgs += listOf("-Xdock:name=Ciacola", "-Dapple.awt.application.name=Ciacola")
        }
        // Debug-only frame-time logging (see DebugFrameTimes): forwarded to `:deck:run` only when
        // set on the Gradle command line, for example -Pciacola.debug.autoAdvanceMs=1500.
        listOf(
            "ciacola.debug.frameTimes",
            "ciacola.debug.autoAdvanceMs",
            "ciacola.debug.exitAfterAutoAdvance",
            "ciacola.debug.frameBudgetMs",
        ).forEach { key ->
            providers.systemProperty(key).orElse(providers.gradleProperty(key)).orNull?.let { jvmArgs += "-D$key=$it" }
        }
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "Ciacola"
            packageVersion = "1.0.0"
        }
    }
}

val decksSourceDir = project.file("src/desktopMain/resources/decks")
val decksDirOverrideProp = providers.systemProperty("ciacola.decks.dir")
    .orElse(providers.gradleProperty("ciacola.decks.dir"))

val desktopMainCompilation = kotlin.targets.getByName("desktop").compilations.getByName("main")

tasks.withType<Copy>().configureEach {
    exclude("**/.*.sync/**")
}

val formatDecks = tasks.register<JavaExec>("formatDecks") {
    description = "Formats all tracked <deckId>.deck.json files in canonical DeckDocument key order."
    group = "formatting"
    javaLauncher.set(jbr25)
    mainClass.set("dev.sebastiano.ciacola.decks.DeckCanonicalizerCli")
    classpath = files(desktopMainCompilation.output.allOutputs, desktopMainCompilation.runtimeDependencyFiles)
    args("--format", "--dir=${decksSourceDir.absolutePath}")
}

val verifyDecksCanonical = tasks.register<JavaExec>("verifyDecksCanonical") {
    description = "Verifies all tracked <deckId>.deck.json files decode cleanly and match CanonicalJson.print byte-for-byte."
    group = "verification"
    javaLauncher.set(jbr25)
    mainClass.set("dev.sebastiano.ciacola.decks.DeckCanonicalizerCli")
    classpath = files(desktopMainCompilation.output.allOutputs, desktopMainCompilation.runtimeDependencyFiles)
    args("--verify", "--dir=${decksSourceDir.absolutePath}")
    inputs.files(fileTree(decksSourceDir) { exclude("**/.*.sync/**") })
}

val importLegacyOverrides = tasks.register<JavaExec>("importLegacyOverrides") {
    description = "Imports legacy .storyboard/ element, timeline, and design-system overrides into <deckId>.deck.json and archives originals."
    group = "migration"
    javaLauncher.set(jbr25)
    mainClass.set("dev.sebastiano.ciacola.decks.DeckCanonicalizerCli")
    classpath = files(desktopMainCompilation.output.allOutputs, desktopMainCompilation.runtimeDependencyFiles)
    args(
        "--import-legacy-overrides",
        "--dir=${decksSourceDir.absolutePath}",
        "--storyboard-dir=${rootProject.file(".storyboard").absolutePath}",
    )
    requestedDeckProp.orNull?.let { args("--deck=$it") }
}

fun ciacolaArgProp(name: String): Provider<String> =
    providers.systemProperty(name).orElse(providers.gradleProperty(name))

val requestedSlidesProp = ciacolaArgProp("ciacola.slides")
val requestedBeatsProp = ciacolaArgProp("ciacola.beats")
val requestedOutProp = ciacolaArgProp("ciacola.out")
val requestedFpsProp = ciacolaArgProp("ciacola.fps")
val requestedSizeProp = ciacolaArgProp("ciacola.size")
val requestedDirectionProp = ciacolaArgProp("ciacola.direction")
val requestedThemeProp = ciacolaArgProp("ciacola.theme")
val requestedFailOnProp = ciacolaArgProp("ciacola.failOn")
val requestedJsonProp = ciacolaArgProp("ciacola.json")
val requestedInsightsProp = ciacolaArgProp("ciacola.insights")
val requestedPlaybackCheckProp = ciacolaArgProp("ciacola.playbackCheck")
val requestedVisualCritiqueProp = ciacolaArgProp("ciacola.visualCritique")
val requestedStyleGuideProp = ciacolaArgProp("ciacola.styleGuide")
val requestedImportProp = ciacolaArgProp("ciacola.import")
val requestedSelectProp = ciacolaArgProp("ciacola.select")
val requestedFrameBudgetMsProp = ciacolaArgProp("ciacola.frameBudgetMs")
val requestedPlaybackBackendProp = ciacolaArgProp("ciacola.playbackBackend")
val requestedBeforeProp = ciacolaArgProp("ciacola.before")
val requestedAfterProp = ciacolaArgProp("ciacola.after")
val requestedSlideProp = ciacolaArgProp("ciacola.slide")
val requestedNodeProp = ciacolaArgProp("ciacola.node")
val requestedRuleProp = ciacolaArgProp("ciacola.rule")
val requestedScopeProp = ciacolaArgProp("ciacola.scope")
val requestedNoteProp = ciacolaArgProp("ciacola.note")
val requestedDeleteWhenEmptyProp = ciacolaArgProp("ciacola.deleteWhenEmpty")

tasks.register<JavaExec>("lintDeck") {
    description =
        "Lints a .deck.json deck using DocumentDeckLintEngine " +
            "(use -Pciacola.deck=<id|path> [-Pciacola.insights=off|structure|all] " +
            "[-Pciacola.playbackCheck=true] [-Pciacola.frameBudgetMs=<ms>] [-Pciacola.playbackBackend=raster|gpu] " +
            "[-Pciacola.visualCritique=true] [-Pciacola.styleGuide=<id|file.md>])."
    group = "verification"
    javaLauncher.set(jbr25)
    mainClass.set("dev.sebastiano.ciacola.decks.DeckAgentCli")
    classpath = files(desktopMainCompilation.output.allOutputs, desktopMainCompilation.runtimeDependencyFiles)
    jvmArgs("-Dapple.awt.UIElement=true")
    systemProperty("apple.awt.UIElement", "true")
    args("--lint", "--dir=${decksDirOverrideProp.getOrElse(decksSourceDir.absolutePath)}")
    requestedDeckProp.orNull?.let { args("--deck=$it") }
    requestedSlidesProp.orNull?.let { args("--slides=$it") }
    requestedThemeProp.orNull?.let { args("--theme=$it") }
    requestedFailOnProp.orNull?.let { args("--fail-on=$it") }
    requestedInsightsProp.orNull?.let { args("--insights=$it") }
    if (requestedPlaybackCheckProp.orNull.equals("true", ignoreCase = true)) {
        args("--playback-check")
    }
    if (requestedVisualCritiqueProp.orNull.equals("true", ignoreCase = true)) {
        args("--visual-critique")
    }
    requestedStyleGuideProp.orNull?.let { args("--style-guide=$it") }
    requestedFrameBudgetMsProp.orNull?.let { args("--frame-budget-ms=$it") }
    requestedPlaybackBackendProp.orNull?.let { args("--playback-backend=$it") }
    requestedFpsProp.orNull?.let { args("--fps=$it") }
    requestedSizeProp.orNull?.let { args("--size=$it") }
    if (requestedJsonProp.orNull.equals("true", ignoreCase = true)) {
        args("--json")
    }
}

tasks.register<JavaExec>("styleGuides") {
    description =
        "Lists the speaker style guides the visual critique can check against, imports a Markdown guide " +
            "(-Pciacola.import=<file.md>, which also picks it) or picks one (-Pciacola.select=<id>)."
    group = "verification"
    javaLauncher.set(jbr25)
    mainClass.set("dev.sebastiano.ciacola.decks.DeckAgentCli")
    classpath = files(desktopMainCompilation.output.allOutputs, desktopMainCompilation.runtimeDependencyFiles)
    jvmArgs("-Dapple.awt.UIElement=true")
    systemProperty("apple.awt.UIElement", "true")
    outputs.upToDateWhen { false }
    args("--style-guides")
    requestedImportProp.orNull?.let { args("--import=$it") }
    requestedSelectProp.orNull?.let { args("--select=$it") }
    if (requestedJsonProp.orNull.equals("true", ignoreCase = true)) {
        args("--json")
    }
}

tasks.register<JavaExec>("verifyRewrite") {
    description =
        "Verifies meaning_preserved on before/after slide copy pairs via /v1/systemone " +
            "(use -Pciacola.before=<text|@file> -Pciacola.after=<text|@file>; exit 0=pass, 1=fail, 2=abstain)."
    group = "verification"
    javaLauncher.set(jbr25)
    mainClass.set("dev.sebastiano.ciacola.decks.DeckAgentCli")
    classpath = files(desktopMainCompilation.output.allOutputs, desktopMainCompilation.runtimeDependencyFiles)
    jvmArgs("-Dapple.awt.UIElement=true")
    systemProperty("apple.awt.UIElement", "true")
    outputs.upToDateWhen { false }
    args("--verify-rewrite")
    requestedBeforeProp.orNull?.let { args("--before=$it") }
    requestedAfterProp.orNull?.let { args("--after=$it") }
    requestedSlideProp.orNull?.let { args("--slide=$it") }
    if (requestedJsonProp.orNull.equals("true", ignoreCase = true)) {
        args("--json")
    }
}

tasks.register<JavaExec>("insightsIgnoreList") {
    description = "Lists Insights suppressions in <deckId>.insights-ignores.json (use -Pciacola.deck=<id|path> [-Pciacola.direction=backward])."
    group = "verification"
    javaLauncher.set(jbr25)
    mainClass.set("dev.sebastiano.ciacola.decks.DeckAgentCli")
    classpath = files(desktopMainCompilation.output.allOutputs, desktopMainCompilation.runtimeDependencyFiles)
    jvmArgs("-Dapple.awt.UIElement=true")
    systemProperty("apple.awt.UIElement", "true")
    outputs.upToDateWhen { false }
    args("--insights-ignore-list", "--dir=${decksDirOverrideProp.getOrElse(decksSourceDir.absolutePath)}")
    requestedDeckProp.orNull?.let { args("--deck=$it") }
    if (requestedJsonProp.orNull.equals("true", ignoreCase = true)) {
        args("--json")
    }
}

tasks.register<JavaExec>("insightsIgnoreAdd") {
    description =
        "Adds or updates a suppression entry in <deckId>.insights-ignores.json " +
            "(use -Pciacola.deck=<id|path> -Pciacola.rule=<RULE> [-Pciacola.scope=element|slide|deck] " +
            "[-Pciacola.slide=<id>] [-Pciacola.node=<id>] [-Pciacola.note=<text>])."
    group = "verification"
    javaLauncher.set(jbr25)
    mainClass.set("dev.sebastiano.ciacola.decks.DeckAgentCli")
    classpath = files(desktopMainCompilation.output.allOutputs, desktopMainCompilation.runtimeDependencyFiles)
    jvmArgs("-Dapple.awt.UIElement=true")
    systemProperty("apple.awt.UIElement", "true")
    outputs.upToDateWhen { false }
    args("--insights-ignore-add", "--dir=${decksDirOverrideProp.getOrElse(decksSourceDir.absolutePath)}")
    requestedDeckProp.orNull?.let { args("--deck=$it") }
    requestedRuleProp.orNull?.let { args("--rule=$it") }
    requestedScopeProp.orNull?.let { args("--scope=$it") }
    requestedSlideProp.orNull?.let { args("--slide=$it") }
    requestedNodeProp.orNull?.let { args("--node=$it") }
    requestedNoteProp.orNull?.let { args("--note=$it") }
    if (requestedJsonProp.orNull.equals("true", ignoreCase = true)) {
        args("--json")
    }
}

tasks.register<JavaExec>("insightsIgnoreRestore") {
    description =
        "Removes a suppression entry from <deckId>.insights-ignores.json " +
            "(use -Pciacola.deck=<id|path> -Pciacola.rule=<RULE> [-Pciacola.scope=element|slide|deck] " +
            "[-Pciacola.slide=<id>] [-Pciacola.node=<id>] [-Pciacola.deleteWhenEmpty=true])."
    group = "verification"
    javaLauncher.set(jbr25)
    mainClass.set("dev.sebastiano.ciacola.decks.DeckAgentCli")
    classpath = files(desktopMainCompilation.output.allOutputs, desktopMainCompilation.runtimeDependencyFiles)
    jvmArgs("-Dapple.awt.UIElement=true")
    systemProperty("apple.awt.UIElement", "true")
    outputs.upToDateWhen { false }
    args("--insights-ignore-restore", "--dir=${decksDirOverrideProp.getOrElse(decksSourceDir.absolutePath)}")
    requestedDeckProp.orNull?.let { args("--deck=$it") }
    requestedRuleProp.orNull?.let { args("--rule=$it") }
    requestedScopeProp.orNull?.let { args("--scope=$it") }
    requestedSlideProp.orNull?.let { args("--slide=$it") }
    requestedNodeProp.orNull?.let { args("--node=$it") }
    if (requestedDeleteWhenEmptyProp.orNull.equals("true", ignoreCase = true)) {
        args("--delete-when-empty")
    }
    if (requestedJsonProp.orNull.equals("true", ignoreCase = true)) {
        args("--json")
    }
}

tasks.register<JavaExec>("renderSlides") {
    description = "Headlessly renders deterministic PNG slide stills and manifest.json (use -Pciacola.deck=<id|path> [-Pciacola.direction=backward])."
    group = "verification"
    javaLauncher.set(jbr25)
    mainClass.set("dev.sebastiano.ciacola.decks.DeckAgentCli")
    classpath = files(desktopMainCompilation.output.allOutputs, desktopMainCompilation.runtimeDependencyFiles)
    jvmArgs("-Dapple.awt.UIElement=true")
    systemProperty("apple.awt.UIElement", "true")
    args("--render-slides", "--dir=${decksDirOverrideProp.getOrElse(decksSourceDir.absolutePath)}")
    requestedDeckProp.orNull?.let { args("--deck=$it") }
    requestedSlidesProp.orNull?.let { args("--slides=$it") }
    requestedBeatsProp.orNull?.let { args("--beats=$it") }
    requestedOutProp.orNull?.let { args("--out=$it") }
    requestedSizeProp.orNull?.let { args("--size=$it") }
    requestedThemeProp.orNull?.let { args("--theme=$it") }
}

tasks.register<JavaExec>("exportVideo") {
    description = "Headlessly exports a deck (or slide subset) to CFR H.264 MP4 and .spans.tsv (use -Pciacola.deck=<id|path> [-Pciacola.direction=backward])."
    group = "distribution"
    javaLauncher.set(jbr25)
    mainClass.set("dev.sebastiano.ciacola.decks.DeckAgentCli")
    classpath = files(desktopMainCompilation.output.allOutputs, desktopMainCompilation.runtimeDependencyFiles)
    jvmArgs("-Dapple.awt.UIElement=true")
    systemProperty("apple.awt.UIElement", "true")
    args("--export-video", "--dir=${decksDirOverrideProp.getOrElse(decksSourceDir.absolutePath)}")
    requestedDeckProp.orNull?.let { args("--deck=$it") }
    requestedSlidesProp.orNull?.let { args("--slides=$it") }
    requestedOutProp.orNull?.let { args("--out=$it") }
    requestedFpsProp.orNull?.let { args("--fps=$it") }
    requestedSizeProp.orNull?.let { args("--size=$it") }
    requestedThemeProp.orNull?.let { args("--theme=$it") }
    requestedDirectionProp.orNull?.let { direction ->
        when (direction.trim().lowercase()) {
            "forward", "" -> Unit
            "backward" -> args("--backward")
            else -> throw GradleException("Invalid -Pciacola.direction=$direction (use forward or backward)")
        }
    }
}

val requestedBeatProp = ciacolaArgProp("ciacola.beat")
val requestedAtMsProp = ciacolaArgProp("ciacola.atMs")
val requestedTimeMsProp = ciacolaArgProp("ciacola.timeMs")
val requestedLoopMsProp = ciacolaArgProp("ciacola.loopMs")
val requestedFromProp = ciacolaArgProp("ciacola.from")
val requestedToProp = ciacolaArgProp("ciacola.to")
val requestedFromMsProp = ciacolaArgProp("ciacola.fromMs")
val requestedToMsProp = ciacolaArgProp("ciacola.toMs")
val requestedLoopDurationMsProp = ciacolaArgProp("ciacola.loopDurationMs")
val requestedCaptureRequestProp = ciacolaArgProp("ciacola.request")

fun JavaExec.captureArgs(modeFlag: String) {
    javaLauncher.set(jbr25)
    mainClass.set("dev.sebastiano.ciacola.decks.DeckAgentCli")
    classpath = files(desktopMainCompilation.output.allOutputs, desktopMainCompilation.runtimeDependencyFiles)
    jvmArgs("-Dapple.awt.UIElement=true")
    systemProperty("apple.awt.UIElement", "true")
    outputs.upToDateWhen { false }
    val requestFile = requestedCaptureRequestProp.orNull
    if (requestFile != null) {
        // A JSON request file carries everything; the other properties do not apply.
        args("--capture-request=$requestFile")
        return
    }
    args(modeFlag, "--dir=${decksDirOverrideProp.getOrElse(decksSourceDir.absolutePath)}")
    requestedDeckProp.orNull?.let { args("--deck=$it") }
    requestedSlideProp.orNull?.let { args("--slide=$it") }
    requestedBeatProp.orNull?.let { args("--beat=$it") }
    requestedOutProp.orNull?.let { args("--out=$it") }
    requestedSizeProp.orNull?.let { args("--size=$it") }
    requestedThemeProp.orNull?.let { args("--theme=$it") }
}

tasks.register<JavaExec>("captureFrames") {
    description =
        "Headlessly renders PNG frames at any moment and prints a JSON summary " +
            "(use -Pciacola.deck=<id|path> with -Pciacola.slide=<id|n> [-Pciacola.beat=<n>] " +
            "[-Pciacola.atMs=<ms,...>] and/or -Pciacola.timeMs=<ms,...>; [-Pciacola.loopMs=<ms,...>])."
    group = "verification"
    captureArgs("--capture-frames")
    if (requestedCaptureRequestProp.orNull == null) {
        requestedAtMsProp.orNull?.let { args("--at-ms=$it") }
        requestedTimeMsProp.orNull?.let { args("--time-ms=$it") }
        requestedLoopMsProp.orNull?.let { args("--loop-ms=$it") }
    }
}

tasks.register<JavaExec>("captureVideo") {
    description =
        "Headlessly renders an MP4 of a range and prints a JSON summary (use -Pciacola.deck=<id|path> with " +
            "-Pciacola.from=<slide[:beat]> -Pciacola.to=<slide[:beat]>, or -Pciacola.fromMs/-Pciacola.toMs, " +
            "or -Pciacola.slide=<id|n> [-Pciacola.beat=<n>] -Pciacola.loopDurationMs=<ms>; [-Pciacola.fps=<n>])."
    group = "distribution"
    captureArgs("--capture-video")
    if (requestedCaptureRequestProp.orNull == null) {
        requestedFromProp.orNull?.let { args("--from=$it") }
        requestedToProp.orNull?.let { args("--to=$it") }
        requestedFromMsProp.orNull?.let { args("--from-ms=$it") }
        requestedToMsProp.orNull?.let { args("--to-ms=$it") }
        requestedLoopDurationMsProp.orNull?.let { args("--loop-duration-ms=$it") }
        requestedFpsProp.orNull?.let { args("--fps=$it") }
    }
}

val requestedTimeoutProp = ciacolaArgProp("ciacola.timeout")
val requestedStoryboardDirProp = ciacolaArgProp("ciacola.storyboardDir")
val requestedIncludeTakenProp = ciacolaArgProp("ciacola.includeTaken")

tasks.register<JavaExec>("reviewWait") {
    description =
        "Blocks until the author queues a review comment, prints it, and records it taken " +
            "(use -Pciacola.deck=<id> -Pciacola.timeout=30m). Gradle reports every failure as " +
            "exit 1, so a timeout is told apart by its message, not its code; call DeckAgentCli " +
            "directly for the numeric codes."
    group = "verification"
    javaLauncher.set(jbr25)
    mainClass.set("dev.sebastiano.ciacola.decks.DeckAgentCli")
    classpath = files(desktopMainCompilation.output.allOutputs, desktopMainCompilation.runtimeDependencyFiles)
    jvmArgs("-Dapple.awt.UIElement=true")
    systemProperty("apple.awt.UIElement", "true")
    // Waiting for a person is not a cacheable, up-to-date-able thing.
    outputs.upToDateWhen { false }
    args("--review-wait")
    requestedDeckProp.orNull?.let { args("--deck=$it") }
    requestedTimeoutProp.orNull?.let { args("--timeout=$it") }
    requestedStoryboardDirProp.orNull?.let { args("--storyboard-dir=$it") }
    // A timeout is an ordinary outcome, not a crash: report it as one sentence the caller can act
    // on rather than letting Gradle print a process-exited-3 stack trace over it. The build still
    // fails, so `until ./gradlew :deck:reviewWait; do :; done` keeps working.
    isIgnoreExitValue = true
    doLast {
        val exit = executionResult.get().exitValue
        if (exit == 3) {
            throw GradleException("No review comment was queued before the timeout. Run this task again to keep waiting.")
        }
        if (exit != 0) {
            throw GradleException("reviewWait failed with exit code $exit.")
        }
    }
}

tasks.register<JavaExec>("reviewExport") {
    description =
        "Prints the review comments the author has queued, without blocking " +
            "(use -Pciacola.deck=<id> -Pciacola.json=true -Pciacola.includeTaken=true)."
    group = "verification"
    javaLauncher.set(jbr25)
    mainClass.set("dev.sebastiano.ciacola.decks.DeckAgentCli")
    classpath = files(desktopMainCompilation.output.allOutputs, desktopMainCompilation.runtimeDependencyFiles)
    jvmArgs("-Dapple.awt.UIElement=true")
    systemProperty("apple.awt.UIElement", "true")
    outputs.upToDateWhen { false }
    args("--review-export")
    if (requestedIncludeTakenProp.orNull?.toBoolean() == true) args("--include-taken")
    requestedDeckProp.orNull?.let { args("--deck=$it") }
    requestedStoryboardDirProp.orNull?.let { args("--storyboard-dir=$it") }
    if (requestedJsonProp.orNull.equals("true", ignoreCase = true)) {
        args("--json")
    }
}

val requestedCommentProp = ciacolaArgProp("ciacola.comment")
val requestedResolutionProp = ciacolaArgProp("ciacola.resolution")
val requestedReviewStatusProp = ciacolaArgProp("ciacola.reviewStatus")

tasks.register<JavaExec>("reviewResolve") {
    description =
        "Writes a verdict back onto a review comment, which the running deck picks up within " +
            "250ms (use -Pciacola.comment=<id> -Pciacola.resolution=<text>)."
    group = "verification"
    javaLauncher.set(jbr25)
    mainClass.set("dev.sebastiano.ciacola.decks.DeckAgentCli")
    classpath = files(desktopMainCompilation.output.allOutputs, desktopMainCompilation.runtimeDependencyFiles)
    jvmArgs("-Dapple.awt.UIElement=true")
    systemProperty("apple.awt.UIElement", "true")
    outputs.upToDateWhen { false }
    // Without a comment id there is no mode flag at all, and the CLI's complaint would be about
    // modes rather than about the property the caller actually forgot.
    args("--review-resolve=" + (requestedCommentProp.orNull ?: ""))
    requestedDeckProp.orNull?.let { args("--deck=$it") }
    requestedResolutionProp.orNull?.let { args("--resolution=$it") }
    requestedReviewStatusProp.orNull?.let { args("--review-status=$it") }
    requestedStoryboardDirProp.orNull?.let { args("--storyboard-dir=$it") }
}

tasks.named("check") {
    dependsOn(verifyDecksCanonical)
}

afterEvaluate {
    tasks.withType<JavaExec>().configureEach {
        if (name != "formatDecks" && name != "verifyDecksCanonical" && name != "importLegacyOverrides") {
            workingDir = rootProject.projectDir
            requestedDeckProp.orNull?.let { systemProperty("ciacola.deck", it) }
            systemProperty("ciacola.decks.dir", decksDirOverrideProp.getOrElse(decksSourceDir.absolutePath))
            listOf(
                "ciacola.home.dir",
                "ciacola.config.dir",
                "ciacola.cache.dir",
                "ciacola.log.dir",
                "ciacola.log.level",
                "ciacola.data.dir",
            ).forEach { key ->
                ciacolaArgProp(key).orNull?.let { systemProperty(key, it) }
            }
        }
    }
}
