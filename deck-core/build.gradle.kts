plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.plugin.compose)
    alias(libs.plugins.kotlin.plugin.serialization)
    alias(libs.plugins.compose)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":storyboard"))
            api(project(":storyboard-easel"))
            api(project(":storyboard-text"))
            api(compose.components.resources)
            api(libs.kotlinx.serialization.json)
        }
        getByName("desktopMain").dependencies {
            api(compose.desktop.currentOs) {
                // The Compose Desktop bundle pulls in Material; Ciacola does not use it.
                exclude(group = "org.jetbrains.compose.material")
            }
            api(libs.jewel.int.ui.standalone)
            api(libs.intellij.icons)
            implementation(libs.ktor.client)
            implementation(libs.ktor.client.contentNegotiation)
            implementation(libs.ktor.client.engine.okhttp)
            implementation(libs.ktor.serialization.json)
            api(libs.slf4j.api)
            implementation(libs.logback.classic)
        }
        getByName("desktopTest").dependencies {
            @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
            implementation(compose.uiTest)
            // The vendored Jewel shortcut tests use the JUnit4 compose rule.
            implementation(compose.desktop.uiTestJUnit4)
            // The Jewel-first check reads Studio sources with the real Kotlin lexer.
            implementation(libs.kotlin.compiler.embeddable)
        }
    }
}

compose.resources {
    publicResClass = true
    packageOfResClass = "ciacola.deck.generated.resources"
    customDirectory(
        sourceSetName = "commonMain",
        directoryProvider = provider {
            rootProject.layout.projectDirectory.dir("examples/shared/src/commonMain/composeResources")
        },
    )
}

// The Jewel-first check: Studio UI must use Jewel, not raw Compose APIs that Jewel replaces. The rules
// live in src/desktopTest/.../jewelfirst/JewelFirstRules.kt and the baseline in config/. The test reads
// sources from other modules, so they are declared as inputs to keep up-to-date checks honest.
val deckCoreDesktopTest = tasks.named<Test>("desktopTest")
deckCoreDesktopTest.configure {
    exclude("**/jewelfirst/**")
    // The tests read these files from the source tree, so a change to one of them alone must run the tests again.
    val root = rootProject.layout.projectDirectory
    inputs.files(root.file("docs/DECK-SCHEMA.md"))
        .withPropertyName("deckSchemaDocument").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(
        listOf("docs/decks", "deck/src/desktopMain/resources/decks").map { decks ->
            root.dir(decks).asFileTree.matching { include("*.deck.json") }
        },
    ).withPropertyName("shippedDecks").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(root.dir("deck/src/desktopMain/resources/fonts"))
        .withPropertyName("bundledFonts").withPathSensitivity(PathSensitivity.RELATIVE)
}
val jewelFirstCheck = tasks.register<Test>("jewelFirstCheck") {
    description = "Fails when Studio UI code uses a raw Compose API that has a Jewel equivalent."
    group = "verification"
    testClassesDirs = deckCoreDesktopTest.get().testClassesDirs
    classpath = deckCoreDesktopTest.get().classpath
    include("**/jewelfirst/**")
    val root = rootProject.layout.projectDirectory
    inputs.files(
        listOf("deck", "deck-core", "deck-inspector", "deck-timeline", "deck-review", "deck-presenter").map { module ->
            root.dir("$module/src").asFileTree.matching { include("*Main/**/*.kt") }
        },
    ).withPropertyName("studioSources").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(root.file("config/jewel-first-baseline.txt"))
        .withPropertyName("jewelFirstBaseline").withPathSensitivity(PathSensitivity.RELATIVE)
}
tasks.named("check") { dependsOn(jewelFirstCheck) }
