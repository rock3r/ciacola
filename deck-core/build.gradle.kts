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
