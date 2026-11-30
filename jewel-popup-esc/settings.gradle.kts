pluginManagement {
    repositories {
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
        mavenCentral()
        google()
        maven(url = uri("https://www.jetbrains.com/intellij-repository/releases"))
    }
}

rootProject.name = "jewel-esc-repro"
