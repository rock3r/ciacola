import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JvmVendorSpec
import dev.sebastiano.ciacola.build.JdkRuntimeVersion
import dev.sebastiano.ciacola.build.ZipUnixTimes
import io.github.fourlastor.construo.Target
import io.github.fourlastor.construo.task.jvm.RoastTask
import io.github.fourlastor.construo.task.windows.ReplaceWinIconTask
import java.net.URI
import java.time.Instant
import java.security.MessageDigest
import org.gradle.api.tasks.bundling.AbstractArchiveTask

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.plugin.compose)
    alias(libs.plugins.kotlin.plugin.serialization)
    alias(libs.plugins.compose)
    alias(libs.plugins.construo)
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
        // The icons of the windows are those of the Linux package.
        getByName("desktopMain").resources.srcDir("packaging/linux/icons")
        getByName("desktopMain").dependencies {
            // Gives the app Dispatchers.Main. Compose Desktop does not bring it.
            runtimeOnly(libs.kotlinx.coroutines.swing)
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

/** Makes System.gc() start a concurrent G1 cycle instead of a full pause; see `compose.desktop` below. */
val explicitGcConcurrentJvmArg = "-XX:+ExplicitGCInvokesConcurrent"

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
    // The class path of the app itself: the one of the tests also holds what only the test libraries bring.
    val appClassPath = configurations.named("desktopRuntimeClasspath")
    inputs.files(appClassPath).withPropertyName("appClassPath").withNormalizer(ClasspathNormalizer::class)
    jvmArgumentProviders.add(
        CommandLineArgumentProvider { listOf("-Dciacola.test.appClassPath=${appClassPath.get().asPath}") },
    )
    // The tests read these files from the source tree, so a change to one of them alone must run the tests again.
    val root = rootProject.layout.projectDirectory
    inputs.files(root.file("docs/USER-GUIDE.md"))
        .withPropertyName("userGuide").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(root.dir("agent-plugin").asFileTree)
        .withPropertyName("agentPlugin").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(
        listOf("aot-coverage", "charts", "glass-loupe", "motion-presets", "particles", "zoom-into-diagram", "zoom-navigation")
            .map { root.file("docs/decks/$it.deck.json") },
        root.dir("docs/decks/glass-loupe.assets").asFileTree,
    ).withPropertyName("exampleDecks").withPathSensitivity(PathSensitivity.RELATIVE)
    // StudioModeChordTest searches the main Kotlin sources of every module, LegacyAuthoringRemovalTest those of the
    // deck modules, and QaStudioWiringTest compares the app root with the QA one.
    inputs.files(
        rootProject.subprojects.map { module ->
            module.layout.projectDirectory.dir("src").asFileTree.matching {
                include("**/*.kt")
                exclude("*Test/**")
            }
        },
        layout.projectDirectory.dir("src/desktopTest/kotlin/dev/sebastiano/ciacola/qa").asFileTree.matching {
            include("QaStudio*.kt")
        },
    ).withPropertyName("searchedSources").withPathSensitivity(PathSensitivity.RELATIVE)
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
        "ciacola.deckCheckBenchmark",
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
    // Some tests start the real app in a child process, which inherits this, and present in it.
    environment("CIACOLA_KEEP_DISPLAY_AWAKE", "false")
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
    // ColdStartSpectreTest is opt-in: it runs only when -Pciacola.coldStart.runs is set.
    listOf("ciacola.coldStart.runs", "ciacola.coldStart.budgetMs", "ciacola.coldStart.jfrDir", "ciacola.coldStart.aot").forEach { key ->
        providers.gradleProperty(key).orNull?.let { systemProperty(key, it) }
    }
    // With aot=compare, ColdStartSpectreTest records and uses a JDK AOT cache on this runtime.
    if (providers.gradleProperty("ciacola.coldStart.aot").orNull == "compare") {
        val launcher = javaLauncher
        doFirst {
            val metadata = launcher.get().metadata
            JdkRuntimeVersion.aotProblemForJavaHome(
                metadata.installationPath.asFile.toPath(),
                metadata.javaRuntimeVersion,
                ":deck:spectreTest with -Pciacola.coldStart.aot=compare",
                JdkRuntimeVersion.TOOLCHAIN_FIX,
            )?.let { throw GradleException(it) }
        }
    }
    // Real-window frame-rate benchmarks (TableDeliveryFrameRateSpectreTest) report their numbers and
    // fail on the 60 fps budget only with -Pciacola.enforceFrameBudgets=true, as in deck-effects.
    providers.gradleProperty("ciacola.enforceFrameBudgets").orNull?.let {
        systemProperty("ciacola.enforceFrameBudgets", it)
    }
    // Tests that start the app in a separate JVM (SlideCommandsShowTheirSlideSpectreTest) need the
    // test runtime class path. java.class.path in the test JVM can be only Gradle's worker classpath.
    // The provider reads the class path when the task runs, so it also works with the configuration cache.
    val childClasspath: FileCollection = classpath
    jvmArgumentProviders.add(
        CommandLineArgumentProvider { listOf("-Dciacola.spectre.childClasspath=${childClasspath.asPath}") },
    )
    outputs.upToDateWhen { false }
}

compose.desktop {
    application {
        mainClass = "dev.sebastiano.ciacola.MainKt"
        javaHome = jbr25.get().metadata.installationPath.asFile.absolutePath
        // Skiko calls System.gc() every 30 seconds while a window draws, to free native Skia memory
        // that garbage objects still hold. With G1 that is a full, stop-the-world collection: it
        // held one frame for 40-60 ms every 30 seconds while presenting. This option makes those
        // calls start a concurrent collection instead, which frees the same memory and pauses the
        // app only for a few milliseconds. The packaged app passes the same option (see roast below).
        jvmArgs += explicitGcConcurrentJvmArg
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
            "ciacola.debug.autoAdvanceBackward",
            "ciacola.debug.frameTimesCsv",
        ).forEach { key ->
            providers.systemProperty(key).orElse(providers.gradleProperty(key)).orNull?.let { jvmArgs += "-D$key=$it" }
        }
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "Ciacola"
            packageVersion = "1.0.0"
            macOS {
                bundleID = "dev.sebastiano.ciacola"
                iconFile.set(project.file("packaging/macos/Ciacola.icns"))
            }
            windows {
                iconFile.set(project.file("packaging/windows/Ciacola.ico"))
            }
            linux {
                iconFile.set(project.file("packaging/linux/Ciacola.png"))
            }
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
val requestedCheckOnlyProp = ciacolaArgProp("ciacola.checkOnly")
val requestedMotionBlurProp = ciacolaArgProp("ciacola.motionBlur")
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
val requestedQueryProp = ciacolaArgProp("ciacola.query")
val requestedRoleProp = ciacolaArgProp("ciacola.role")
val requestedCategoryProp = ciacolaArgProp("ciacola.category")
val requestedArchetypesProp = ciacolaArgProp("ciacola.archetypes")
val requestedVariableOnlyProp = ciacolaArgProp("ciacola.variableOnly")
val requestedMinAxesProp = ciacolaArgProp("ciacola.minAxes")
val requestedRegisterProp = ciacolaArgProp("ciacola.register")
val requestedLimitProp = ciacolaArgProp("ciacola.limit")
val requestedAllowSpecialistsProp = ciacolaArgProp("ciacola.allowSpecialists")
val requestedDisplayProp = ciacolaArgProp("ciacola.display")
val requestedBodyProp = ciacolaArgProp("ciacola.body")
val requestedCodeProp = ciacolaArgProp("ciacola.code")
val requestedExcludeProp = ciacolaArgProp("ciacola.exclude")
val requestedFamiliesProp = ciacolaArgProp("ciacola.families")
val requestedApplyThemeProp = ciacolaArgProp("ciacola.applyTheme")
val requestedOverwriteProp = ciacolaArgProp("ciacola.overwrite")
val requestedAllowMissingProp = ciacolaArgProp("ciacola.allowMissing")

fun JavaExec.switchArg(prop: Provider<String>, flag: String) {
    if (prop.orNull.equals("true", ignoreCase = true)) args(flag)
}

tasks.register<JavaExec>("magicMovePairs") {
    description =
        "Prints the elements that travel at each Magic Move boundary, with key, kind and source " +
            "(match or id). Ids only, never slide text. Use -Pciacola.deck=<id|path>."
    group = "help"
    javaLauncher.set(jbr25)
    mainClass.set("dev.sebastiano.ciacola.decks.DeckAgentCli")
    classpath = files(desktopMainCompilation.output.allOutputs, desktopMainCompilation.runtimeDependencyFiles)
    jvmArgs("-Dapple.awt.UIElement=true")
    systemProperty("apple.awt.UIElement", "true")
    args("--magic-move-pairs", "--dir=${decksDirOverrideProp.getOrElse(decksSourceDir.absolutePath)}")
    requestedDeckProp.orNull?.let { args("--deck=$it") }
}

tasks.register<JavaExec>("packDeck") {
    description =
        "Puts a deck with its images, fonts and side files into one .ciacola document (-Pciacola.deck=<id|path> " +
            "[-Pciacola.out=<file.ciacola>] [-Pciacola.overwrite=true] [-Pciacola.allowMissing=true])."
    group = "distribution"
    javaLauncher.set(jbr25)
    mainClass.set("dev.sebastiano.ciacola.decks.DeckAgentCli")
    classpath = files(desktopMainCompilation.output.allOutputs, desktopMainCompilation.runtimeDependencyFiles)
    jvmArgs("-Dapple.awt.UIElement=true")
    systemProperty("apple.awt.UIElement", "true")
    outputs.upToDateWhen { false }
    args("--pack", "--dir=${decksDirOverrideProp.getOrElse(decksSourceDir.absolutePath)}")
    requestedDeckProp.orNull?.let { args("--deck=$it") }
    requestedOutProp.orNull?.let { args("--out=$it") }
    switchArg(requestedOverwriteProp, "--overwrite")
    switchArg(requestedAllowMissingProp, "--allow-missing")
}

tasks.register<JavaExec>("unpackDeck") {
    description =
        "Writes the deck in a .ciacola document back as separate files (-Pciacola.deck=<file.ciacola> " +
            "[-Pciacola.out=<dir>] [-Pciacola.overwrite=true])."
    group = "distribution"
    javaLauncher.set(jbr25)
    mainClass.set("dev.sebastiano.ciacola.decks.DeckAgentCli")
    classpath = files(desktopMainCompilation.output.allOutputs, desktopMainCompilation.runtimeDependencyFiles)
    jvmArgs("-Dapple.awt.UIElement=true")
    systemProperty("apple.awt.UIElement", "true")
    outputs.upToDateWhen { false }
    args("--unpack")
    requestedDeckProp.orNull?.let { args("--deck=$it") }
    requestedOutProp.orNull?.let { args("--out=$it") }
    switchArg(requestedOverwriteProp, "--overwrite")
}

tasks.register<JavaExec>("fontSearch") {
    description =
        "Searches the offline Google Fonts catalog (-Pciacola.query=<words> [-Pciacola.role=display|body|code] " +
            "[-Pciacola.category=sans,serif,display,handwriting,mono] [-Pciacola.archetypes=sans,serif,slab,mono,script,decorative,symbol] " +
            "[-Pciacola.variableOnly=true] [-Pciacola.minAxes=<n>] [-Pciacola.register=familiar|balanced|distinct] " +
            "[-Pciacola.limit=<n>] [-Pciacola.allowSpecialists=true] [-Pciacola.json=true]). Reads no network."
    group = "help"
    javaLauncher.set(jbr25)
    mainClass.set("dev.sebastiano.ciacola.decks.DeckAgentCli")
    classpath = files(desktopMainCompilation.output.allOutputs, desktopMainCompilation.runtimeDependencyFiles)
    jvmArgs("-Dapple.awt.UIElement=true")
    systemProperty("apple.awt.UIElement", "true")
    args("--font-search")
    requestedQueryProp.orNull?.let { args("--query=$it") }
    requestedRoleProp.orNull?.let { args("--role=$it") }
    requestedCategoryProp.orNull?.let { args("--category=$it") }
    requestedArchetypesProp.orNull?.let { args("--archetypes=$it") }
    switchArg(requestedVariableOnlyProp, "--variable-only")
    requestedMinAxesProp.orNull?.let { args("--min-axes=$it") }
    requestedRegisterProp.orNull?.let { args("--register=$it") }
    requestedLimitProp.orNull?.let { args("--limit=$it") }
    switchArg(requestedAllowSpecialistsProp, "--allow-specialists")
    switchArg(requestedJsonProp, "--json")
}

tasks.register<JavaExec>("fontPair") {
    description =
        "Suggests Display, Body and Code font kits around one or two locked roles " +
            "(-Pciacola.display=|body=|code=<catalog family or .ttf/.otf path> " +
            "[-Pciacola.register=familiar|balanced|distinct] [-Pciacola.variableOnly=true] " +
            "[-Pciacola.exclude=<family,family>] [-Pciacola.limit=<n>] [-Pciacola.allowSpecialists=true] " +
            "[-Pciacola.json=true]). Reads no network."
    group = "help"
    javaLauncher.set(jbr25)
    mainClass.set("dev.sebastiano.ciacola.decks.DeckAgentCli")
    classpath = files(desktopMainCompilation.output.allOutputs, desktopMainCompilation.runtimeDependencyFiles)
    jvmArgs("-Dapple.awt.UIElement=true")
    systemProperty("apple.awt.UIElement", "true")
    args("--font-pair")
    requestedDisplayProp.orNull?.let { args("--display=$it") }
    requestedBodyProp.orNull?.let { args("--body=$it") }
    requestedCodeProp.orNull?.let { args("--code=$it") }
    requestedRegisterProp.orNull?.let { args("--register=$it") }
    switchArg(requestedVariableOnlyProp, "--variable-only")
    requestedExcludeProp.orNull?.let { args("--exclude=$it") }
    requestedLimitProp.orNull?.let { args("--limit=$it") }
    switchArg(requestedAllowSpecialistsProp, "--allow-specialists")
    switchArg(requestedJsonProp, "--json")
}

tasks.register<JavaExec>("fontEmbed") {
    description =
        "Downloads Google Fonts families (unmodified .ttf files and license) into <deckId>.assets/fonts/ and " +
            "declares them in the deck, written in canonical form (-Pciacola.deck=<id|path> " +
            "-Pciacola.display=|body=|code=<family> [-Pciacola.families=<family,family>] " +
            "[-Pciacola.applyTheme=true] [-Pciacola.theme=<name>] [-Pciacola.json=true])."
    group = "formatting"
    javaLauncher.set(jbr25)
    mainClass.set("dev.sebastiano.ciacola.decks.DeckAgentCli")
    classpath = files(desktopMainCompilation.output.allOutputs, desktopMainCompilation.runtimeDependencyFiles)
    jvmArgs("-Dapple.awt.UIElement=true")
    systemProperty("apple.awt.UIElement", "true")
    outputs.upToDateWhen { false }
    args("--font-embed", "--dir=${decksDirOverrideProp.getOrElse(decksSourceDir.absolutePath)}")
    requestedDeckProp.orNull?.let { args("--deck=$it") }
    requestedDisplayProp.orNull?.let { args("--display=$it") }
    requestedBodyProp.orNull?.let { args("--body=$it") }
    requestedCodeProp.orNull?.let { args("--code=$it") }
    requestedFamiliesProp.orNull?.let { args("--families=$it") }
    switchArg(requestedApplyThemeProp, "--apply-theme")
    requestedThemeProp.orNull?.let { args("--theme=$it") }
    switchArg(requestedJsonProp, "--json")
}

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
    description = "Lists Insights suppressions in <deckId>.insights-ignores.json (use -Pciacola.deck=<id|path>)."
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
    description = "Headlessly renders deterministic PNG slide stills and manifest.json (use -Pciacola.deck=<id|path>)."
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
    description = "Headlessly exports a deck (or slide subset) to CFR H.264 MP4 and .spans.tsv (use -Pciacola.deck=<id|path> [-Pciacola.direction=backward] [-Pciacola.checkOnly=true] [-Pciacola.motionBlur=<samples>])."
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
    if (requestedCheckOnlyProp.orNull.equals("true", ignoreCase = true)) {
        args("--check-only")
    }
    requestedMotionBlurProp.orNull?.let { args("--motion-blur=$it") }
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
val requestedPickProp = ciacolaArgProp("ciacola.pick")
val requestedLoopSeamsProp = ciacolaArgProp("ciacola.loopSeams")
val requestedAroundProp = ciacolaArgProp("ciacola.around")
val requestedSpanMsProp = ciacolaArgProp("ciacola.spanMs")
val requestedSheetProp = ciacolaArgProp("ciacola.sheet")
val requestedTilesProp = ciacolaArgProp("ciacola.tiles")
val requestedTileWidthProp = ciacolaArgProp("ciacola.tileWidth")
val requestedStripProp = ciacolaArgProp("ciacola.strip")
val requestedStepMsProp = ciacolaArgProp("ciacola.stepMs")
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
            "[-Pciacola.atMs=<ms,...>] and/or -Pciacola.timeMs=<ms,...>; [-Pciacola.loopMs=<ms,...>] " +
            "[-Pciacola.pick=<x,y>]). " +
            "For one contact sheet use -Pciacola.around=<ms> [-Pciacola.spanMs=<ms>], or -Pciacola.slide=<id|n> " +
            "[-Pciacola.beat=<n>] -Pciacola.sheet=beat|transition; [-Pciacola.tiles=<n>] [-Pciacola.tileWidth=<px>]. " +
            "For one motion strip add -Pciacola.strip=<x1,y1,x2,y2> [-Pciacola.stepMs=<ms>] to these, without the tiles. " +
            "To find loops that jump use -Pciacola.loopSeams=true [-Pciacola.slide=<id|n>]."
    group = "verification"
    captureArgs("--capture-frames")
    if (requestedCaptureRequestProp.orNull == null) {
        requestedAtMsProp.orNull?.let { args("--at-ms=$it") }
        requestedTimeMsProp.orNull?.let { args("--time-ms=$it") }
        requestedLoopMsProp.orNull?.let { args("--loop-ms=$it") }
        requestedPickProp.orNull?.let { args("--pick=$it") }
        switchArg(requestedLoopSeamsProp, "--loop-seams")
        requestedAroundProp.orNull?.let { args("--around=$it") }
        requestedSpanMsProp.orNull?.let { args("--span-ms=$it") }
        requestedSheetProp.orNull?.let { args("--sheet=$it") }
        requestedTilesProp.orNull?.let { args("--tiles=$it") }
        requestedTileWidthProp.orNull?.let { args("--tile-width=$it") }
        requestedStripProp.orNull?.let { args("--strip=$it") }
        requestedStepMsProp.orNull?.let { args("--step-ms=$it") }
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

tasks.register<JavaExec>("reviewClearApplied") {
    description =
        "Deletes every applied review comment, like the Review window's Clear applied button, " +
            "and prints how many it deleted (use -Pciacola.deck=<id>). Safe while the deck runs."
    group = "verification"
    javaLauncher.set(jbr25)
    mainClass.set("dev.sebastiano.ciacola.decks.DeckAgentCli")
    classpath = files(desktopMainCompilation.output.allOutputs, desktopMainCompilation.runtimeDependencyFiles)
    jvmArgs("-Dapple.awt.UIElement=true")
    systemProperty("apple.awt.UIElement", "true")
    outputs.upToDateWhen { false }
    args("--review-clear-applied")
    requestedDeckProp.orNull?.let { args("--deck=$it") }
    requestedStoryboardDirProp.orNull?.let { args("--storyboard-dir=$it") }
}

tasks.named("check") {
    dependsOn(verifyDecksCanonical)
}

afterEvaluate {
    tasks.withType<JavaExec>().configureEach {
        if (name !in setOf("formatDecks", "verifyDecksCanonical", "importLegacyOverrides", "trainRunAotCache")) {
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

// ---------------------------------------------------------------------------------------------
// The AOT coverage deck (docs/decks/aot-coverage.deck.json) trains the JDK AOT caches: the one the
// app packages ship with (below) and the one for `:deck:run` (aot-run-cache.gradle.kts). It plays
// every kind of node, build, transition and specimen, so a cache trained on it helps every deck.
// ---------------------------------------------------------------------------------------------

val aotCoverageDeckId by extra("aot-coverage")
val aotCoverageDeckDir by extra(layout.buildDirectory.dir("aot/coverage-deck"))
val stageAotCoverageDeck = tasks.register<Sync>("stageAotCoverageDeck") {
    description = "Copies the AOT coverage deck and its assets to a folder of their own for the training runs."
    group = "distribution"
    from(rootProject.layout.projectDirectory.dir("docs/decks")) {
        include("$aotCoverageDeckId.deck.json", "$aotCoverageDeckId.assets/**")
    }
    into(aotCoverageDeckDir)
}

apply(from = "aot-run-cache.gradle.kts")

val cliJbr25 by extra(jbr25)
val cliDecksSourceDir by extra(decksSourceDir)
val cliClassesDirs by extra(desktopMainCompilation.output.classesDirs)
val cliRuntimeFiles by extra(desktopMainCompilation.runtimeDependencyFiles)
apply(from = "cli-stage.gradle.kts")
kotlin.sourceSets.getByName("desktopMain").resources.srcDir(tasks.named("generateBuildStamp"))

// ---------------------------------------------------------------------------------------------
// App packaging with Construo and Roast. See docs/RELEASING.md.
//
// `:deck:packageCiacola<Target>` builds build/construo/dist/Ciacola-<platform>.zip with a jlinked
// JetBrains Runtime, the Roast launcher, and a JDK AOT cache trained by a real run of the app,
// then launches the unpacked app to check that the cache is used. The targets are macosArm64,
// macosX64, windowsX64, linuxX64 and linuxArm64. Each target builds only on a machine with the same
// OS and CPU architecture: the Compose uber jar holds the natives of the machine that builds it,
// and an AOT cache is valid only for the OS, architecture and runtime build that trained it.
//
// With -Pciacola.macos.signingIdentity=<identity>, the macOS targets also sign the Mach-O libraries
// inside the app jar before training, so the release workflow can sign everything else without
// changing the jar.
// ---------------------------------------------------------------------------------------------

val ciacolaVersion: String = providers.gradleProperty("ciacola.version").getOrElse("1.0.0")
// macOS bundle versions must be plain numbers, so a pre-release suffix such as "-rc.1" is dropped.
val ciacolaBundleVersion: String = ciacolaVersion.substringBefore("-").substringBefore("+")
val packagingDir = layout.projectDirectory.dir("packaging")
val macosPackagingDir = packagingDir.dir("macos")
val windowsPackagingDir = packagingDir.dir("windows")
val linuxPackagingDir = packagingDir.dir("linux")

// Pinned JetBrains Runtime SDK (the SDK has the jmods that jlink needs). An AOT cache is only
// valid for the runtime build that trained it, so bump the version, build and checksums together.
// The SHA-256 values are of the archives that JetBrains publishes; each archive was also checked
// against the SHA-512 in its published `.checksum` file.
val jbrSdkVersion = "25.0.5.1"
val jbrSdkBuild = "b635.117"

enum class PackagingOs { MACOS, WINDOWS, LINUX }

data class PackagingTarget(
    val name: String,
    val os: PackagingOs,
    val architecture: Target.Architecture,
    val jbrPlatform: String,
    val jbrSha256: String,
    val zipSuffix: String,
) {
    val capitalized: String = name.replaceFirstChar(Char::uppercase)
}

val packagingTargets = listOf(
    PackagingTarget(
        "macosArm64", PackagingOs.MACOS, Target.Architecture.AARCH64, "osx-aarch64",
        "043dee208104ad9c33b80ba3cdf984f190cff5084ae9376aa367f7b177096ec5", "macos-arm64",
    ),
    PackagingTarget(
        "macosX64", PackagingOs.MACOS, Target.Architecture.X86_64, "osx-x64",
        "7f167dde50cb163091dae44cf67fb882eab21b2ef686df40b595ca80db1a52ab", "macos-x64",
    ),
    PackagingTarget(
        "windowsX64", PackagingOs.WINDOWS, Target.Architecture.X86_64, "windows-x64",
        "b504b2f35901a759988aadc4ea3ece5f2ed01bc56c23a4ae50ba18ba42474073", "windows-x64",
    ),
    PackagingTarget(
        "linuxX64", PackagingOs.LINUX, Target.Architecture.X86_64, "linux-x64",
        "adce2db77f2068beec2554e3d6b5ed686030fbc1c1292a84cb75e68b9a63763b", "linux-x64",
    ),
    PackagingTarget(
        "linuxArm64", PackagingOs.LINUX, Target.Architecture.AARCH64, "linux-aarch64",
        "c6a5e585b1d6f07cddb44017c234cc9072b022f299b84e2ecd764dce7fc4f909", "linux-arm64",
    ),
)

val hostOsName: String = System.getProperty("os.name").orEmpty().lowercase()
val hostArchName: String = System.getProperty("os.arch").orEmpty().lowercase()

fun PackagingTarget.matchesHost(): Boolean {
    val osMatches = when (os) {
        PackagingOs.MACOS -> hostOsName.startsWith("mac")
        PackagingOs.WINDOWS -> hostOsName.startsWith("windows")
        PackagingOs.LINUX -> hostOsName.startsWith("linux")
    }
    val architectureMatches = when (architecture) {
        Target.Architecture.AARCH64 -> hostArchName == "aarch64" || hostArchName == "arm64"
        Target.Architecture.X86_64 -> hostArchName == "amd64" || hostArchName == "x86_64"
    }
    return osMatches && architectureMatches
}

fun PackagingTarget.archive(): Provider<RegularFile> =
    layout.buildDirectory.file("construo/dist/Ciacola-$zipSuffix.zip")

fun PackagingTarget.aotFile(): Provider<RegularFile> = layout.buildDirectory.file("aot/$name/ciacola.aot")

// Linux desktop integration files, keyed by their path in the zip. Construo has no Linux icon or
// desktop entry option, so the zip carries them and install-desktop-entry.sh installs them.
val linuxIconSizes = listOf(16, 32, 48, 64, 128, 256, 512)
val linuxPackageFiles: Map<String, RegularFile> =
    linuxIconSizes.associate { size ->
        val path = "icons/hicolor/${size}x$size/apps/ciacola.png"
        path to linuxPackagingDir.file(path)
    } + mapOf(
        "ciacola.desktop" to linuxPackagingDir.file("ciacola.desktop"),
        "ciacola-mime.xml" to linuxPackagingDir.file("ciacola-mime.xml"),
        "install-desktop-entry.sh" to linuxPackagingDir.file("install-desktop-entry.sh"),
    )

val macosSigningIdentity = providers.gradleProperty("ciacola.macos.signingIdentity")
// The Compose plugin registers its uber jar task late, so look it up only when the value is read.
val uberJarFile = provider { tasks.getByName<AbstractArchiveTask>("packageUberJarForCurrentOS").archiveFile.get() }

construo {
    name.set("ciacola")
    humanName.set("Ciacola")
    mainClass.set("dev.sebastiano.ciacola.MainKt")
    jarTask.set("packageUberJarForCurrentOS")
    outputDir.set(layout.buildDirectory.dir("construo/dist"))

    jlink {
        // jdeps fails on the uber jar, so list the modules by hand instead of guessing them. The
        // list starts from the output of `:deck:suggestRuntimeModules`.
        guessModulesFromJar.set(false)
        modules.addAll(
            "java.desktop",
            "java.instrument",
            "java.logging",
            "java.management",
            "java.naming",
            "java.net.http",
            "java.prefs",
            "java.sql",
            "jdk.accessibility",
            "jdk.security.auth",
            "jdk.unsupported",
            "jdk.zipfs",
        )
    }

    roast {
        // AWT needs the Cocoa main thread for itself, so the JVM must not run on it (macOS only).
        runOnFirstThread.set(false)
        // JDK 25 cannot use an AOT cache with ZGC, so keep the default G1 collector.
        useZgc.set(false)
        useMainAsContextClassLoader.set(true)
        // Roast creates the JVM from the launcher's folder, so this relative path points next to
        // the launcher: Contents/MacOS/ciacola.aot on macOS, and the zip root on Windows and
        // Linux. If the cache is missing or stale, the JVM prints a warning and starts without
        // it: startup is slower, but the app still runs.
        vmArgs.addAll(
            "-XX:AOTCache=ciacola.aot",
            explicitGcConcurrentJvmArg,
            "--enable-native-access=ALL-UNNAMED",
            "-Dapple.awt.application.name=Ciacola",
            // As `:deck:run` does. Without it, the menu bar has the old look of Java on Windows and Linux.
            "-Dcompose.application.configure.swing.globals=true",
            // As IntelliJ IDEA does. Otherwise, Java can give the whole screen to the slides on Windows, and no
            // dialog can show over them. Compose has its own renderer and does not use this one.
            "-Dsun.java2d.d3d=false",
        )
    }

    targets {
        packagingTargets.forEach { spec ->
            fun Target.configureCommon() {
                architecture.set(spec.architecture)
                jdkUrl.set(
                    "https://cache-redirector.jetbrains.com/intellij-jbr/" +
                        "jbrsdk-$jbrSdkVersion-${spec.jbrPlatform}-$jbrSdkBuild.tar.gz",
                )
                jdkSha256.set(spec.jbrSha256)
                // jlink must come from the target runtime: the JDK that runs Gradle is older.
                packagingToolJdk.set(Target.PackagingToolJdk.TARGET_JDK)
                archiveFile.set(spec.archive())
                // Paths are relative to the launcher's folder.
                packageFiles.put("ciacola.aot", spec.aotFile())
            }
            when (spec.os) {
                PackagingOs.MACOS -> create<Target.MacOs>(spec.name) {
                    configureCommon()
                    identifier.set("dev.sebastiano.ciacola")
                    versionNumber.set(ciacolaBundleVersion)
                    buildNumber.set(ciacolaBundleVersion)
                    categoryName.set("public.app-category.productivity")
                    // Ciacola.icns stays as CFBundleIconFile for macOS before 26. macOS 26 and later
                    // use CFBundleIconName and the Assets.car compiled from Ciacola.icon below.
                    macIcon.set(macosPackagingDir.file("Ciacola.icns"))
                    additionalInfoFile.set(macosPackagingDir.file("Info-additions.xml"))
                }
                PackagingOs.WINDOWS -> create<Target.Windows>(spec.name) {
                    configureCommon()
                    // No Construo icon: its icon writer decodes only the largest .ico image and
                    // scales it down, which drops the hand-made 16 to 32 px frames. rcedit writes
                    // the whole Ciacola.ico instead (see applyWindowsIcon below).
                }
                PackagingOs.LINUX -> create<Target.Linux>(spec.name) {
                    configureCommon()
                    linuxPackageFiles.forEach { (path, file) -> packageFiles.put(path, file) }
                }
            }
        }
    }
}

/**
 * Stops the build when the JDK that Construo unpacked into [jdkDir] is too old for a JDK AOT cache
 * (see JdkRuntimeVersion). Without a release file, the pinned version is checked instead.
 */
fun requireAotSafePackagingJdk(jdkDir: File, user: String) {
    val javaHome = JdkRuntimeVersion.findJavaHome(jdkDir.toPath()) ?: jdkDir.toPath()
    val fix = "To fix it, pin JetBrains Runtime ${JdkRuntimeVersion.AOT_MINIMUM} or newer in jbrSdkVersion, " +
        "jbrSdkBuild and the SHA-256 sums in deck/build.gradle.kts."
    JdkRuntimeVersion.aotProblemForJavaHome(javaHome, "$jbrSdkVersion-$jbrSdkBuild", user, fix)
        ?.let { throw GradleException(it) }
}

fun powerShellOrScript(spec: PackagingTarget, script: RegularFile): List<String> =
    if (spec.os == PackagingOs.WINDOWS) {
        listOf("pwsh", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", script.asFile.absolutePath)
    } else {
        listOf(script.asFile.absolutePath)
    }

// The JDK AOT cache records the size and modification time of each jar on the class path, and
// the JVM rejects the cache when either differs. These keep the shipped jars' times exact.
object JarTimes {
    /**
     * The modification time every packaged jar gets: 2024-01-01T00:00:00Z. It is fixed, so the same
     * jar bytes always have the same time, and a cache that Gradle reuses (trainAotCache up to date)
     * still matches. It is an even second, so a zip's DOS time can hold it exactly.
     */
    const val PINNED_MILLIS = 1_704_067_200_000L

    /** Sets every jar in [dir] to [PINNED_MILLIS]. */
    fun pin(dir: File, label: String) {
        val jars = dir.listFiles { file -> file.isFile && file.name.endsWith(".jar") }.orEmpty()
        check(jars.isNotEmpty()) { "No jar in $dir" }
        jars.forEach { jar ->
            check(jar.setLastModified(PINNED_MILLIS)) { "Cannot set the modification time of $jar" }
            println("$label jar ${jar.name}: ${jar.length()} bytes, modified ${Instant.ofEpochMilli(jar.lastModified())}")
        }
    }

    /** Checks that each jar in [bundleDir] has the bytes of the trained jar in [trainedDir], then pins its time. */
    fun pinBundle(trainedDir: File, bundleDir: File) {
        val jars = trainedDir.listFiles { file -> file.isFile && file.name.endsWith(".jar") }.orEmpty()
        check(jars.isNotEmpty()) { "No jar in $trainedDir" }
        jars.forEach { source ->
            val target = bundleDir.resolve(source.name)
            check(target.isFile) { "The app bundle has no ${source.name} in $bundleDir" }
            check(source.readBytes().contentEquals(target.readBytes())) {
                "${target.name} in the app bundle differs from the jar that the AOT cache was trained on"
            }
        }
        pin(bundleDir, "App bundle")
    }

    /**
     * The system properties that let the Windows app repair its jar's time (see
     * ShippedJarTimeRepair in the app): the fixed time, and the size and SHA-256 of [jar].
     */
    fun expectedJarProperties(jar: File): List<String> = listOf(
        "-Dciacola.jar.expectedTimeMillis=$PINNED_MILLIS",
        "-Dciacola.jar.expectedSize=${jar.length()}",
        "-Dciacola.jar.expectedSha256=${sha256(jar)}",
    )

    /** Checks that the Roast config in [roastDir] passes the properties of the jar next to it. */
    fun checkExpectedJarProperties(roastDir: File) {
        val jar = roastDir.listFiles { file -> file.isFile && file.name.endsWith(".jar") }.orEmpty().singleOrNull()
            ?: error("Expected exactly one jar in $roastDir")
        val config = roastDir.resolve("app/ciacola.json").readText()
        expectedJarProperties(jar).forEach { property ->
            check(config.contains("\"$property\"")) {
                "The Roast config does not pass $property for ${jar.name}, the jar the AOT cache was trained on"
            }
        }
        println("Package jar ${jar.name}: the Roast config passes its expected size, SHA-256 and time")
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

// rcedit writes a complete .ico into the Windows launcher. Pinned by SHA-256, taken from the
// official v2.0.0 release asset.
val rceditVersion = "v2.0.0"
val rceditSha256 = "3e7801db1a5edbec91b49a24a094aad776cb4515488ea5a4ca2289c400eade2a"
val rceditExe = layout.buildDirectory.file("construo/tools/rcedit-$rceditVersion-x64.exe")
val downloadRcedit = tasks.register("downloadRcedit") {
    description = "Downloads the pinned rcedit release that writes the Windows launcher icon."
    group = "distribution"
    val target = rceditExe
    val url = "https://github.com/electron/rcedit/releases/download/$rceditVersion/rcedit-x64.exe"
    val expected = rceditSha256
    outputs.file(target)
    doLast {
        val file = target.get().asFile
        file.parentFile.mkdirs()
        val bytes = URI(url).toURL().openStream().use { it.readBytes() }
        val actual = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        if (actual != expected) {
            throw GradleException("rcedit download has SHA-256 $actual, expected $expected")
        }
        file.writeBytes(bytes)
    }
}

// Both macOS targets share one Assets.car: it holds images only, so it does not depend on the CPU.
val macosAssetCatalogDir = layout.buildDirectory.dir("construo/macos-icon")
val compileMacosAppIcon = tasks.register<Exec>("compileMacosAppIcon") {
    description = "Compiles the Icon Composer app icon (Ciacola.icon) into Assets.car with actool."
    group = "distribution"
    val script = macosPackagingDir.file("compile-app-icon.sh")
    val iconBundle = macosPackagingDir.dir("Ciacola.icon")
    inputs.file(script)
    inputs.dir(iconBundle)
    outputs.file(macosAssetCatalogDir.map { it.file("Assets.car") })
    commandLine(
        script.asFile.absolutePath,
        iconBundle.asFile.absolutePath,
        macosAssetCatalogDir.get().asFile.absolutePath,
    )
}

packagingTargets.forEach { spec ->
    val cap = spec.capitalized
    val roastDir = layout.buildDirectory.dir("construo/${spec.name}/roast")
    val jdkDir = layout.buildDirectory.dir("construo/jdk/${spec.name}")
    val unpackedDir = layout.buildDirectory.dir("construo/verify/${spec.name}")

    // Fail early, and with a clear reason, instead of packaging the natives of the wrong platform.
    val checkHost = tasks.register("checkPackagingHost$cap") {
        description = "Checks that this machine can build the ${spec.name} package."
        group = "distribution"
        val matches = spec.matchesHost()
        val host = "$hostOsName/$hostArchName"
        doLast {
            if (!matches) {
                throw GradleException(
                    "The ${spec.name} package must be built on a ${spec.os.name.lowercase()} " +
                        "${spec.architecture.name.lowercase()} machine, not on $host. The uber jar " +
                        "and the AOT cache are specific to the machine that builds them.",
                )
            }
        }
    }
    tasks.matching { it.name == "downloadJdk$cap" || it.name == "roast$cap" }.configureEach {
        dependsOn(checkHost)
    }

    if (spec.os == PackagingOs.WINDOWS) {
        // Expand-Archive and Explorer read the zip's DOS time as local time, so outside UTC they shift
        // the jar's time by hours and the JVM ignores the AOT cache. The app then sets the time back
        // for the next start, but only for the exact jar that was trained. Roast copies its input jar
        // unchanged, so the size and SHA-256 of that jar are the trained jar's. The package task checks
        // this again below.
        tasks.named<RoastTask>("roast$cap") {
            vmArgs.addAll(jarFile.map { JarTimes.expectedJarProperties(it.asFile) })
        }
    }

    if (spec.os == PackagingOs.MACOS) {
        // Construo copies only the .icns into Contents/Resources, so add the compiled asset
        // catalog to the bundle it has just built.
        tasks.named("buildMacAppBundle$cap") {
            dependsOn(compileMacosAppIcon)
            val assetCatalog = macosAssetCatalogDir.map { it.file("Assets.car") }
            val resourcesDir = layout.buildDirectory.dir("construo/${spec.name}/Ciacola.app/Contents/Resources")
            inputs.file(assetCatalog)
            doLast {
                val target = resourcesDir.get().file("Assets.car").asFile
                target.parentFile.mkdirs()
                assetCatalog.get().asFile.copyTo(target, overwrite = true)
            }
        }
    }

    if (spec.os == PackagingOs.WINDOWS) {
        // Writes every frame of Ciacola.ico into the launcher, after Construo has copied it.
        tasks.named<ReplaceWinIconTask>("replaceIcon$cap") {
            dependsOn(downloadRcedit, checkHost)
            val rcedit = rceditExe
            val ico = windowsPackagingDir.file("Ciacola.ico")
            inputs.file(rcedit)
            inputs.file(ico)
            doLast {
                val launcher = outputFile.get().asFile
                val process = ProcessBuilder(
                    rcedit.get().asFile.absolutePath,
                    launcher.absolutePath,
                    "--set-icon",
                    ico.asFile.absolutePath,
                ).inheritIO().start()
                val exit = process.waitFor()
                if (exit != 0) throw GradleException("rcedit failed with exit code $exit on $launcher")
            }
        }
    }

    if (spec.os == PackagingOs.MACOS && macosSigningIdentity.isPresent) {
        val signedUberJarFile = uberJarFile.flatMap { jar ->
            layout.buildDirectory.file("construo/signed-jar/${spec.name}/${jar.asFile.name}")
        }
        val signJarNatives = tasks.register<Exec>("signJarNatives$cap") {
            description = "Signs the Mach-O libraries inside the app jar with the Developer ID identity."
            group = "distribution"
            dependsOn("packageUberJarForCurrentOS")
            inputs.file(uberJarFile)
            outputs.file(signedUberJarFile)
            doFirst {
                commandLine(
                    macosPackagingDir.file("sign-jar-natives.sh").asFile.absolutePath,
                    uberJarFile.get().asFile.absolutePath,
                    signedUberJarFile.get().asFile.absolutePath,
                    macosSigningIdentity.get(),
                    macosPackagingDir.file("jvm-entitlements.plist").asFile.absolutePath,
                )
            }
        }
        tasks.named<RoastTask>("roast$cap") {
            dependsOn(signJarNatives)
            jarFile.set(signedUberJarFile)
        }
    }

    val trainAotCache = tasks.register<Exec>("trainAotCache$cap") {
        description = "Runs the packaged app through the AOT coverage deck to train the JDK AOT cache it ships with."
        group = "distribution"
        dependsOn("roast$cap", stageAotCoverageDeck)
        val script = when (spec.os) {
            PackagingOs.WINDOWS -> windowsPackagingDir.file("train-aot-cache.ps1")
            else -> packagingDir.file("train-aot-cache.sh")
        }
        inputs.dir(roastDir)
        inputs.file(script)
        inputs.dir(aotCoverageDeckDir)
        outputs.file(spec.aotFile())
        // Always the coverage deck: the packaged app opens any deck, so its cache must not favour one.
        environment("CIACOLA_AOT_DECK", aotCoverageDeckId)
        val arguments = listOf(
            roastDir.get().asFile.absolutePath,
            jdkDir.get().asFile.absolutePath,
            spec.aotFile().get().asFile.absolutePath,
            aotCoverageDeckDir.get().asFile.absolutePath,
        )
        commandLine(powerShellOrScript(spec, script) + arguments)
        // The cache is trained, and later used, on the pinned runtime that Construo downloads. Check
        // it anyway, so a change to the pin can never ship a runtime that uses stale caches.
        val jdkDirFile = jdkDir.get().asFile
        doFirst { requireAotSafePackagingJdk(jdkDirFile, "trainAotCache$cap") }
        // The AOT cache records the modification time of each jar, and the JVM rejects the cache
        // when a jar's time differs. Gradle compares only file contents, so this task can be up to
        // date after the Roast step wrote the same jar again with a new time. So the training run
        // and the package always use one fixed time (see JarTimes), never the time on disk.
        val roastDirFile = roastDir.get().asFile
        inputs.property("pinnedJarTime", JarTimes.PINNED_MILLIS)
        doFirst { JarTimes.pin(roastDirFile, "AOT training") }
    }

    tasks.matching { it.name == "package$cap" }.configureEach {
        dependsOn(trainAotCache)
        // Pin the jar times again right before zipping: the Roast step or buildMacAppBundle (which
        // copies the jar with a new time) may have run since training, even when training did not.
        val roastDirFile = roastDir.get().asFile
        inputs.property("pinnedJarTime", JarTimes.PINNED_MILLIS)
        if (spec.os == PackagingOs.MACOS) {
            val bundleMacOsDir = layout.buildDirectory.dir("construo/${spec.name}/Ciacola.app/Contents/MacOS").get().asFile
            doFirst { JarTimes.pinBundle(roastDirFile, bundleMacOsDir) }
        } else {
            doFirst { JarTimes.pin(roastDirFile, "Package") }
        }
        if (spec.os == PackagingOs.WINDOWS) {
            doFirst { JarTimes.checkExpectedJarProperties(roastDirFile) }
        }
        // Construo's zip keeps the jar's time as a DOS time (local time, no time zone) and as a UTC
        // time in the 0x5455 field. macOS ditto and Archive Utility read only the DOS time, so in
        // another time zone than this build's the jar's time moves by hours and the JVM rejects the
        // AOT cache. ditto reads the UTC time from its own 0x5855 field, so add that field.
        val archiveFile = spec.archive().get().asFile
        doLast { ZipUnixTimes.addUxFields(archiveFile.toPath()) }
    }

    val verifyPackage = tasks.register<Exec>("verify${cap}Package") {
        description = "Unpacks the ${spec.name} zip and launches the app with the AOT cache required."
        group = "verification"
        dependsOn("package$cap")
        inputs.file(spec.archive())
        outputs.upToDateWhen { false }
        val archivePath = spec.archive().get().asFile.absolutePath
        val unpackedPath = unpackedDir.get().asFile
        // The packaged runtime is a jlink image of this JDK, so its version is the JDK's version.
        val jdkDirFile = jdkDir.get().asFile
        doFirst { requireAotSafePackagingJdk(jdkDirFile, "verify${cap}Package") }
        when (spec.os) {
            PackagingOs.MACOS -> {
                val verifyScript = macosPackagingDir.file("verify-app-launch.sh").asFile.absolutePath
                doFirst {
                    unpackedPath.deleteRecursively()
                    // ditto restores the archive the way Finder does, including modification times.
                    // Unpack it in UTC, like the build, and in New York: the jar's time must not depend
                    // on the time zone, or the JVM rejects the AOT cache.
                    for ((timeZone, folder) in listOf("UTC" to "utc", "America/New_York" to "new-york")) {
                        val target = unpackedPath.resolve(folder)
                        target.mkdirs()
                        val unpack = ProcessBuilder("ditto", "-x", "-k", archivePath, target.absolutePath).inheritIO()
                        unpack.environment()["TZ"] = timeZone
                        val exitCode = unpack.start().waitFor()
                        check(exitCode == 0) { "ditto failed with exit code $exitCode" }
                    }
                    val launch = ProcessBuilder(verifyScript, unpackedPath.resolve("new-york/Ciacola.app").absolutePath)
                        .inheritIO()
                        .start()
                        .waitFor()
                    check(launch == 0) { "The app unpacked in the America/New_York time zone did not launch (exit code $launch)" }
                }
                commandLine(verifyScript, unpackedPath.resolve("utc/Ciacola.app").absolutePath)
            }
            PackagingOs.WINDOWS -> commandLine(
                powerShellOrScript(spec, windowsPackagingDir.file("verify-launch.ps1")) +
                    listOf(archivePath, unpackedPath.absolutePath),
            )
            PackagingOs.LINUX -> commandLine(
                linuxPackagingDir.file("verify-launch.sh").asFile.absolutePath,
                archivePath,
                unpackedPath.absolutePath,
            )
        }
    }

    tasks.register("packageCiacola$cap") {
        description = "Builds the ${spec.name} app zip with a trained AOT cache and checks that it launches."
        group = "distribution"
        dependsOn(verifyPackage)
    }
}
