package dev.sebastiano.ciacola.build;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdkRuntimeVersionTest {
    @Test
    void plainVersionsCompareByTheirNumbers() {
        assertFalse(JdkRuntimeVersion.parse("25.0.3").isAotSafe());
        assertFalse(JdkRuntimeVersion.parse("25.0.4").isAotSafe());
        assertTrue(JdkRuntimeVersion.parse("25.0.4.1").isAotSafe());
        assertTrue(JdkRuntimeVersion.parse("25.0.5.1-b635.117").isAotSafe());
        assertTrue(JdkRuntimeVersion.parse("26").isAotSafe());
        assertFalse(JdkRuntimeVersion.parse("21.0.10").isAotSafe());

        assertTrue(JdkRuntimeVersion.parse("25.0.4").compareTo(JdkRuntimeVersion.parse("25.0.4.1")) < 0);
        assertTrue(JdkRuntimeVersion.parse("26").compareTo(JdkRuntimeVersion.parse("25.0.5.1")) > 0);
        assertEquals(JdkRuntimeVersion.parse("25.0.4"), JdkRuntimeVersion.parse("25.0.4.0"));
        assertEquals(JdkRuntimeVersion.parse("25.0.4").hashCode(), JdkRuntimeVersion.parse("25.0.4.0").hashCode());
    }

    @Test
    void readsTheJetBrainsRuntimeBuildNumbers() {
        JdkRuntimeVersion packaged = JdkRuntimeVersion.parse("25.0.5.1-b635.117");
        assertArrayEquals(new int[] {25, 0, 5, 1}, packaged.numbers());
        assertEquals(-1, packaged.build());
        assertArrayEquals(new int[] {635, 117}, packaged.jbrBuild());

        // JAVA_RUNTIME_VERSION in the release file of the JetBrains Runtime 25.0.3 that Gradle provisions.
        JdkRuntimeVersion old = JdkRuntimeVersion.parse("25.0.3+9-b329.124");
        assertArrayEquals(new int[] {25, 0, 3}, old.numbers());
        assertEquals(9, old.build());
        assertArrayEquals(new int[] {329, 124}, old.jbrBuild());
        assertFalse(old.isAotSafe());

        // IMPLEMENTOR_VERSION and the SDK archive name.
        assertArrayEquals(new int[] {25, 0, 3}, JdkRuntimeVersion.parse("JBRSDK-25.0.3+9-329.124-jcef").numbers());
        JdkRuntimeVersion archive = JdkRuntimeVersion.parse("jbrsdk-25.0.5.1-osx-aarch64-b635.117");
        assertArrayEquals(new int[] {25, 0, 5, 1}, archive.numbers());
        assertArrayEquals(new int[] {635, 117}, archive.jbrBuild());
    }

    @Test
    void buildNumbersOrderTheSameVersion() {
        assertTrue(JdkRuntimeVersion.parse("25.0.4.1+1-b583.48").compareTo(JdkRuntimeVersion.parse("25.0.4.1+1-b583.50")) < 0);
        assertTrue(JdkRuntimeVersion.parse("25.0.4.1").compareTo(JdkRuntimeVersion.parse("25.0.4.1+1")) < 0);
        assertTrue(JdkRuntimeVersion.parse("25.0.4.1+1-b583.48").isAotSafe());
    }

    @Test
    void readsJetBrainsRuntimeJavaVersionOutput() {
        String output = """
                openjdk version "25.0.4.1" 2026-08-18
                OpenJDK Runtime Environment JBR-25.0.4.1+1-583.48-nomod (build 25.0.4.1+1-b583.48)
                OpenJDK 64-Bit Server VM JBR-25.0.4.1+1-583.48-nomod (build 25.0.4.1+1-b583.48, mixed mode, sharing)
                """;
        JdkRuntimeVersion version = JdkRuntimeVersion.parse(output);
        assertEquals("25.0.4.1+1-b583.48", version.toString());
        assertArrayEquals(new int[] {25, 0, 4, 1}, version.numbers());
        assertEquals(1, version.build());
        assertArrayEquals(new int[] {583, 48}, version.jbrBuild());
        assertTrue(version.isAotSafe());
    }

    @Test
    void readsOpenJdkJavaVersionOutput() {
        String output = """
                Picked up JAVA_TOOL_OPTIONS: -Dfile.encoding=UTF-8
                openjdk version "25.0.3" 2026-04-21 LTS
                OpenJDK Runtime Environment Temurin-25.0.3+9 (build 25.0.3+9-LTS)
                OpenJDK 64-Bit Server VM Temurin-25.0.3+9 (build 25.0.3+9-LTS, mixed mode, sharing)
                """;
        JdkRuntimeVersion version = JdkRuntimeVersion.parse(output);
        assertArrayEquals(new int[] {25, 0, 3}, version.numbers());
        assertEquals(9, version.build());
        assertArrayEquals(new int[0], version.jbrBuild());
        assertFalse(version.isAotSafe());

        JdkRuntimeVersion feature = JdkRuntimeVersion.parse("openjdk version \"26\" 2027-03-16");
        assertArrayEquals(new int[] {26}, feature.numbers());
        assertTrue(feature.isAotSafe());
    }

    @Test
    void rejectsTextWithoutAVersion() {
        assertThrows(IllegalArgumentException.class, () -> JdkRuntimeVersion.parse("JetBrains s.r.o."));
    }

    @Test
    void readsTheReleaseFile(@TempDir Path home) throws IOException {
        assertNull(JdkRuntimeVersion.fromJavaHome(home));
        Files.writeString(home.resolve("release"), """
                IMPLEMENTOR="JetBrains s.r.o."
                JAVA_VERSION="25.0.3"
                JAVA_RUNTIME_VERSION="25.0.3+9-b329.124"
                """);
        JdkRuntimeVersion version = JdkRuntimeVersion.fromJavaHome(home);
        assertNotNull(version);
        assertEquals("25.0.3+9-b329.124", version.toString());

        Files.writeString(home.resolve("release"), "JAVA_VERSION=\"25.0.5.1\"\n");
        assertEquals(JdkRuntimeVersion.parse("25.0.5.1"), JdkRuntimeVersion.fromJavaHome(home));
    }

    @Test
    void theErrorSaysWhatWasFoundWhatIsNeededAndHowToFixIt() {
        assertNull(JdkRuntimeVersion.aotProblem(
                JdkRuntimeVersion.parse("25.0.4.1"), ":deck:run", "/jbr", JdkRuntimeVersion.TOOLCHAIN_FIX));

        String message = JdkRuntimeVersion.aotProblem(
                JdkRuntimeVersion.parse("25.0.3+9-b329.124"), ":deck:run", "/jdks/jbr-25.0.3",
                JdkRuntimeVersion.TOOLCHAIN_FIX + " Or turn it off.");
        assertNotNull(message);
        assertTrue(message.contains(":deck:run"), message);
        assertTrue(message.contains("25.0.3+9-b329.124"), message);
        assertTrue(message.contains("/jdks/jbr-25.0.3"), message);
        assertTrue(message.contains("25.0.4.1 or newer"), message);
        assertTrue(message.contains("org.gradle.java.installations.paths"), message);
        assertTrue(message.endsWith("Or turn it off."), message);
    }

    @Test
    void checksAJavaHomeAndFindsItInAnUnpackedArchive(@TempDir Path dir) throws IOException {
        Path home = dir.resolve("jbrsdk-25.0.3-osx-aarch64-b329.124/Contents/Home");
        Files.createDirectories(home.resolve("bin"));
        assertNull(JdkRuntimeVersion.findJavaHome(dir));
        assertNull(JdkRuntimeVersion.findJavaHome(dir.resolve("missing")));

        // No release file yet: the version Gradle probed is used, and without one the check fails.
        assertNull(JdkRuntimeVersion.aotProblemForJavaHome(home, "25.0.5.1+1-b635.117", ":deck:run", null));
        assertThrows(IllegalArgumentException.class,
                () -> JdkRuntimeVersion.aotProblemForJavaHome(home, null, ":deck:run", null));

        Files.writeString(home.resolve("release"), "JAVA_RUNTIME_VERSION=\"25.0.3+9-b329.124\"\n");
        assertEquals(home, JdkRuntimeVersion.findJavaHome(dir));
        // The release file wins over the probed version.
        String message = JdkRuntimeVersion.aotProblemForJavaHome(home, "25.0.5.1", ":deck:run", null);
        assertNotNull(message);
        assertTrue(message.contains("25.0.3+9-b329.124"), message);
    }
}
