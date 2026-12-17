// Build logic that deck/build.gradle.kts uses for packaging. Plain Java, so it needs no plugins.

dependencyResolutionManagement {
    repositories {
        // Same order as the main build: Google's mirror of Maven Central first, then Maven Central.
        maven(url = uri("https://maven-central.storage-download.googleapis.com/maven2/"))
        mavenCentral()
    }
}

rootProject.name = "buildSrc"
