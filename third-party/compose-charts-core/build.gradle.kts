import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Vendored compose-charts `charts-core` (see ../compose-charts/README.md): plain Kotlin/JVM, no
// dependencies. Upstream's build without its JMH benchmarks and ABI dump; the sources are copied as
// they are and are not formatted or linted here.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    explicitApi()
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

tasks.withType<JavaCompile>().configureEach {
    sourceCompatibility = "17"
    targetCompatibility = "17"
}
