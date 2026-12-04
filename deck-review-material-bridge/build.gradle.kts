// Temporary bridge for deck-review: deck-core no longer depends on Material, but the review
// window still wraps the stage in a MaterialTheme. This module keeps that code compiling until
// the review window moves to DeckHostTheme. Delete the module at the same time.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.plugin.compose)
    alias(libs.plugins.compose)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":deck-core"))
            api(compose.material)
        }
    }
}
