plugins {
    java
}

// This code runs inside the Gradle daemon, so compile it for the oldest JDK that runs Gradle here.
tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
}

dependencies {
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

// Gradle builds buildSrc before every build, but it no longer runs buildSrc's tests on its own.
// Run them whenever the code changes, so a broken zip helper stops the build.
tasks.jar {
    dependsOn(tasks.test)
}
