@file:Suppress("UnstableApiUsage")

// Modified from Storyboard upstream to include the talk-specific :deck module.

pluginManagement {
    repositories {
        // Google's mirror of Maven Central first: Maven Central rate-limits heavy downloaders
        // (HTTP 429). Maven Central stays next as the fallback for anything not mirrored yet.
        maven(url = uri("https://maven-central.storage-download.googleapis.com/maven2/"))
        mavenCentral()
        google()
        gradlePluginPortal()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositories {
        // Google's mirror of Maven Central first: Maven Central rate-limits heavy downloaders
        // (HTTP 429). Maven Central stays next as the fallback for anything not mirrored yet.
        maven(url = uri("https://maven-central.storage-download.googleapis.com/maven2/"))
        mavenCentral()
        google()
        maven(url = uri("https://www.jetbrains.com/intellij-repository/releases"))
        // Skiko builds newer than the one Compose pins (see the Skiko override in the root build).
        maven(url = uri("https://packages.jetbrains.team/maven/p/cmp/dev")) {
            content { includeGroup("org.jetbrains.skiko") }
        }
    }
}

rootProject.name = "ciacola"

include(":syntax-highlight")
include(":storyboard")
include(":storyboard-easel")
include(":storyboard-layout")
include(":storyboard-text")
include(":storyboard-warp")
include(":third-party:compose-charts-core")
include(":third-party:compose-charts")
include(":deck-core")
include(":deck-effects")
include(":deck-presenter")
include(":deck-review")
include(":deck-timeline")
include(":deck-inspector")
include(":deck")

// Maintainer tools. They build with the project, but their generators only run on request.
include(":tools:google-fonts-catalog")

include(":examples:basic")
include(":examples:diagram")
include(":examples:interactive")
include(":examples:shared")
include(":examples:teleprompter")
