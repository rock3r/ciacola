import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Vendored compose-charts `charts-compose` (see README.md): the Compose renderer, Compose
// Multiplatform with the desktop `jvm` target only (upstream also builds Android). `src/` is an
// unmodified copy; `ciacola/kotlin` holds Ciacola's own addition, compiled into the same module so
// it can reach the internal scene compiler and painter.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.plugin.compose)
    alias(libs.plugins.compose)
}

kotlin {
    explicitApi()
    jvm {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    sourceSets {
        commonMain.dependencies {
            api(project(":third-party:compose-charts-core"))
            api(compose.ui)
            api(compose.foundation)
            implementation(compose.animation)
        }
        jvmMain {
            kotlin.srcDir("ciacola/kotlin")
        }
    }
}

tasks.withType<JavaCompile>().configureEach {
    sourceCompatibility = "17"
    targetCompatibility = "17"
}
