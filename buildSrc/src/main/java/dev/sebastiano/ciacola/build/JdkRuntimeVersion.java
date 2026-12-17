package dev.sebastiano.ciacola.build;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The version of a JDK or JetBrains Runtime (JBR), read from text such as {@code 25.0.4.1},
 * {@code 25.0.3+9-b329.124}, {@code 25.0.5.1-b635.117} or the output of {@code java -version}.
 *
 * <p>The build uses it to stop tasks that use a JDK AOT cache on a runtime older than
 * {@link #AOT_MINIMUM}. JetBrains Runtime 25.0.3 and older do not check whether the class path jars
 * changed since the cache was recorded (JDK-8377932), so they can silently run the old classes.
 *
 * <p>Two versions compare by their numbers ({@code 25.0.4} equals {@code 25.0.4.0}), then by the
 * {@code +} build number, then by the JBR build number ({@code b635.117}). A version without a
 * build number sorts before the same version with one.
 */
public final class JdkRuntimeVersion implements Comparable<JdkRuntimeVersion> {
    private static final Pattern QUOTED_VERSION = Pattern.compile("version \"([^\"]+)\"");
    private static final Pattern VERSION =
            Pattern.compile("(?<!\\d)(\\d+(?:\\.\\d+)*)(?:\\+(\\d+))?(?:-[A-Za-z0-9.-]*?\\bb(\\d+(?:\\.\\d+)*))?");
    private static final Pattern RUNTIME_BUILD = Pattern.compile("\\(build ([^),]+)");

    // Declared after the patterns, which parse() needs while this class initializes.
    /** The first JetBrains Runtime 25 that checks the class path jars before it uses an AOT cache. */
    public static final JdkRuntimeVersion AOT_MINIMUM = parse("25.0.4.1");

    private final String text;
    private final int[] numbers;
    private final int build;
    private final int[] jbrBuild;

    private JdkRuntimeVersion(String text, int[] numbers, int build, int[] jbrBuild) {
        this.text = text;
        this.numbers = numbers;
        this.build = build;
        this.jbrBuild = jbrBuild;
    }

    /**
     * Reads the version from {@code text}. When the text has {@code version "..."}, as the first line of
     * {@code java -version} does, the quoted part is read. Otherwise the first number in the text is.
     *
     * @throws IllegalArgumentException when the text has no version number
     */
    public static JdkRuntimeVersion parse(String text) {
        Objects.requireNonNull(text, "text");
        String source = text;
        Matcher quoted = QUOTED_VERSION.matcher(text);
        if (quoted.find()) {
            // The quoted version has no build number. Add it from the "(build ...)" part, if any.
            Matcher runtime = RUNTIME_BUILD.matcher(text);
            source = runtime.find() && runtime.group(1).startsWith(quoted.group(1))
                    ? runtime.group(1)
                    : quoted.group(1);
        }
        Matcher matcher = VERSION.matcher(source);
        if (!matcher.find()) {
            throw new IllegalArgumentException("No Java version number in \"" + text.strip() + "\"");
        }
        int[] numbers = parseNumbers(matcher.group(1));
        int build = matcher.group(2) == null ? -1 : Integer.parseInt(matcher.group(2));
        int[] jbrBuild = matcher.group(3) == null ? new int[0] : parseNumbers(matcher.group(3));
        return new JdkRuntimeVersion(source.strip(), numbers, build, jbrBuild);
    }

    /**
     * Reads the version of the JDK in {@code javaHome} from its {@code release} file: the
     * {@code JAVA_RUNTIME_VERSION} line, which has the build numbers, or else {@code JAVA_VERSION}.
     * Returns null when there is no release file or it has neither line.
     */
    public static JdkRuntimeVersion fromJavaHome(Path javaHome) throws IOException {
        Path release = javaHome.resolve("release");
        if (!Files.isRegularFile(release)) return null;
        List<String> lines = Files.readAllLines(release, StandardCharsets.UTF_8);
        for (String key : List.of("JAVA_RUNTIME_VERSION", "JAVA_VERSION")) {
            for (String line : lines) {
                if (line.startsWith(key + "=")) {
                    String value = line.substring(key.length() + 1).strip();
                    if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                        value = value.substring(1, value.length() - 1);
                    }
                    return parse(value);
                }
            }
        }
        return null;
    }

    /** Whether a JDK AOT cache is safe to use on this runtime: whether it is at least {@link #AOT_MINIMUM}. */
    public boolean isAotSafe() {
        return compareTo(AOT_MINIMUM) >= 0;
    }

    /**
     * How to fix an old runtime that a Gradle toolchain picked: toolchains cannot ask for a patch
     * version, so Gradle picks any JetBrains Runtime 25 it finds.
     */
    public static final String TOOLCHAIN_FIX = "To fix it, install JetBrains Runtime 25.0.4.1 or newer and make Gradle "
            + "use it: set org.gradle.java.installations.paths=<its Java home> in ~/.gradle/gradle.properties, "
            + "or delete the older JetBrains Runtime 25 from ~/.gradle/jdks so that Gradle downloads a current one.";

    /**
     * The error for a task that uses a JDK AOT cache on {@code version}, or null when that version is
     * new enough. {@code user} names what needs the cache, {@code javaHome} where the runtime is, and
     * {@code fix} says how to fix it.
     */
    public static String aotProblem(JdkRuntimeVersion version, String user, String javaHome, String fix) {
        if (version.isAotSafe()) return null;
        return user + " uses a JDK AOT cache, which needs JetBrains Runtime " + AOT_MINIMUM + " or newer. It found "
                + version + " at " + javaHome + ".\n"
                + "Older runtimes do not check whether the jars changed since the cache was recorded "
                + "(JDK-8377932), so they can silently run old classes.\n"
                + fix;
    }

    /**
     * The error for {@code user}, which runs a JDK AOT cache on the JDK in {@code javaHome}, or null
     * when that JDK is new enough. The version comes from the release file, or else from
     * {@code fallbackVersion} (for example the version Gradle probed), when that is not null.
     * {@code fix} says how to fix it, as in {@link #aotProblem}.
     *
     * @throws IOException when the release file cannot be read
     * @throws IllegalArgumentException when neither source has a version
     */
    public static String aotProblemForJavaHome(Path javaHome, String fallbackVersion, String user, String fix)
            throws IOException {
        JdkRuntimeVersion version = fromJavaHome(javaHome);
        if (version == null) {
            if (fallbackVersion == null) {
                throw new IllegalArgumentException("No release file with a Java version in " + javaHome);
            }
            version = parse(fallbackVersion);
        }
        return aotProblem(version, user, javaHome.toString(), fix);
    }

    /**
     * Finds the Java home inside an unpacked JDK archive: the first folder, at most 4 levels down,
     * with a {@code release} file and a {@code bin} folder. Returns null when there is none.
     */
    public static Path findJavaHome(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return null;
        try (Stream<Path> files = Files.walk(dir, 4)) {
            return files
                    .filter(path -> path.getFileName() != null && path.getFileName().toString().equals("release"))
                    .filter(Files::isRegularFile)
                    .map(Path::getParent)
                    .filter(home -> Files.isDirectory(home.resolve("bin")))
                    .sorted()
                    .findFirst()
                    .orElse(null);
        }
    }

    /** The version numbers, for example [25, 0, 4, 1]. */
    public int[] numbers() {
        return numbers.clone();
    }

    /** The {@code +} build number, or -1 when there is none. */
    public int build() {
        return build;
    }

    /** The JetBrains Runtime build number after {@code b}, for example [635, 117], or empty. */
    public int[] jbrBuild() {
        return jbrBuild.clone();
    }

    @Override
    public int compareTo(JdkRuntimeVersion other) {
        int result = compareNumbers(numbers, other.numbers);
        if (result != 0) return result;
        result = Integer.compare(build, other.build);
        if (result != 0) return result;
        return compareNumbers(jbrBuild, other.jbrBuild);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof JdkRuntimeVersion version && compareTo(version) == 0;
    }

    @Override
    public int hashCode() {
        return Objects.hash(Arrays.hashCode(withoutTrailingZeros(numbers)), build, Arrays.hashCode(withoutTrailingZeros(jbrBuild)));
    }

    @Override
    public String toString() {
        return text;
    }

    private static int[] parseNumbers(String dotted) {
        return Arrays.stream(dotted.split("\\.")).mapToInt(Integer::parseInt).toArray();
    }

    private static int[] withoutTrailingZeros(int[] parts) {
        int end = parts.length;
        while (end > 0 && parts[end - 1] == 0) end--;
        return Arrays.copyOf(parts, end);
    }

    /** Compares two dotted numbers, where missing trailing parts count as 0. */
    private static int compareNumbers(int[] a, int[] b) {
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int result = Integer.compare(i < a.length ? a[i] : 0, i < b.length ? b[i] : 0);
            if (result != 0) return result;
        }
        return 0;
    }
}
