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
            api(project(":deck-effects"))
            api(project(":storyboard"))
            api(project(":storyboard-easel"))
        }
        getByName("desktopTest").dependencies {
            @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
            implementation(compose.uiTest)
        }
    }
}

// The tests read these files from the source tree, so a change to one of them alone must run the tests again.
tasks.named<Test>("desktopTest") {
    val root = rootProject.layout.projectDirectory
    inputs.files(root.file("docs/SEB-STYLE-GUIDE.md"))
        .withPropertyName("styleGuideDocument").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(
        listOf("Inter-Regular.ttf", "JetBrainsMono-Regular.ttf", "Fredoka-VariableFont_wdth_wght.ttf", "NanumPenScript-Regular.ttf")
            .map { root.file("deck/src/desktopMain/resources/fonts/$it") },
    ).withPropertyName("bundledFonts").withPathSensitivity(PathSensitivity.RELATIVE)
}
