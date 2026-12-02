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
            implementation(compose.material)
        }
        getByName("desktopTest").dependencies {
            @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
            implementation(compose.uiTest)
            implementation(libs.pdfbox)
        }
    }
}

tasks.named<Test>("desktopTest") {
    systemProperty(
        "ciacola.fonts.dir",
        rootProject.file("deck/src/desktopMain/resources/fonts").absolutePath,
    )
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
