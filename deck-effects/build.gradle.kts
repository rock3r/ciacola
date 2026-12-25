plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.plugin.compose)
    alias(libs.plugins.kotlin.plugin.serialization)
    alias(libs.plugins.compose)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":deck-core"))
            api(project(":storyboard"))
            api(project(":storyboard-easel"))
            api(project(":storyboard-layout"))
            api(project(":storyboard-text"))
            api(project(":storyboard-warp"))
            implementation(project(":third-party:compose-charts"))
        }
        getByName("desktopTest").dependencies {
            @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
            implementation(compose.uiTest)
            implementation(libs.pdfbox)
        }
    }
}

tasks.named<Test>("desktopTest") {
    val bundledFonts = rootProject.file("deck/src/desktopMain/resources/fonts")
    inputs.dir(bundledFonts).withPropertyName("bundledFonts").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("ciacola.fonts.dir", bundledFonts.absolutePath)
    // Frame-budget benchmarks fail on their p95 budgets only on CI or with
    // -Pciacola.enforceFrameBudgets=true; elsewhere they report overruns without failing.
    providers.gradleProperty("ciacola.enforceFrameBudgets").orNull?.let {
        systemProperty("ciacola.enforceFrameBudgets", it)
    }
    // Per-OS rendering overrides (see RenderingGoldens): read from, and recorded into, the source
    // tree, so a recording run updates the checked-in files.
    val renderingGoldens = file("src/desktopTest/resources/golden/rendering")
    inputs.dir(renderingGoldens).withPropertyName("renderingGoldens").optional()
    systemProperty("ciacola.renderingGoldensDir", renderingGoldens.absolutePath)
    providers.gradleProperty("ciacola.recordRenderingGoldens").orNull?.let {
        systemProperty("ciacola.recordRenderingGoldens", it)
    }
}

// Shader warm-up benchmark for issue #430 (see docs/SHADER-WARMUP-MEASUREMENTS.md). It is not a test
// and `check` does not run it: it starts several fresh JVMs and its numbers depend on the machine
// and on what the OS has cached. Run it with `./gradlew :deck-effects:shaderWarmUpBenchmark`, and
// optionally -PshaderWarmUp.runs=<n>, -PshaderWarmUp.csv=<path> and -PshaderWarmUp.java=<path to a
// java launcher for the measured processes>.
val desktopTestCompilation = kotlin.targets.getByName("desktop").compilations.getByName("test")
tasks.register<JavaExec>("shaderWarmUpBenchmark") {
    description = "Measures the first-use cost of each Skia runtime effect against a warm use, in fresh processes."
    group = "benchmark"
    mainClass.set("dev.sebastiano.ciacola.effects.ShaderWarmUpBenchmarkKt")
    classpath = files(desktopTestCompilation.output.allOutputs, desktopTestCompilation.runtimeDependencyFiles)
    val runs = providers.gradleProperty("shaderWarmUp.runs")
    val csv = providers.gradleProperty("shaderWarmUp.csv")
    val childJava = providers.gradleProperty("shaderWarmUp.java")
    argumentProviders.add(
        CommandLineArgumentProvider {
            listOfNotNull(
                runs.orNull?.let { "--runs=$it" },
                csv.orNull?.let { "--csv=$it" },
                childJava.orNull?.let { "--java=$it" },
            )
        },
    )
    outputs.upToDateWhen { false }
}
