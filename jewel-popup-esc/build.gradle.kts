plugins {
    kotlin("jvm") version "2.4.10"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.10"
    id("org.jetbrains.compose") version "1.13.0-rc01"
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.jewel:jewel-int-ui-standalone:0.42.0-263.7307.200")
}

kotlin {
    jvmToolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
        vendor.set(JvmVendorSpec.JETBRAINS)
    }
}

compose.desktop.application {
    mainClass = "MainKt"
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

// Run on JetBrains Runtime 25, like the app the bug was found in.
compose.desktop.application.javaHome = javaToolchains.launcherFor {
    languageVersion.set(JavaLanguageVersion.of(25))
    vendor.set(JvmVendorSpec.JETBRAINS)
}.get().metadata.installationPath.asFile.absolutePath
