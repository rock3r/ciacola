package dev.sebastiano.ciacola.jewelfirst

import java.io.File
import java.nio.file.FileSystems
import java.nio.file.Path
import java.nio.file.PathMatcher

/** One use of a banned API: [path] is repository-relative, [line] is 1-based. */
data class Violation(val path: String, val line: Int, val api: BannedApi)

/** One `path:API` line of the baseline file. [line] is the 1-based line in the baseline file. */
data class BaselineEntry(val path: String, val fqName: String, val line: Int)

/** Everything the check found. The check passes only when every list is empty. */
data class JewelFirstReport(
    val violations: List<Violation>,
    val badMarkers: List<String>,
    val unusedMarkers: List<String>,
    val staleBaseline: List<BaselineEntry>,
    val badBaseline: List<String>,
) {
    val passed: Boolean
        get() = violations.isEmpty() && badMarkers.isEmpty() && unusedMarkers.isEmpty() &&
            staleBaseline.isEmpty() && badBaseline.isEmpty()
}

/**
 * Finds raw Compose APIs in Studio chrome that have a Jewel equivalent.
 *
 * The checker reads imports (plain, aliased and wildcard) and fully qualified uses in code. It does
 * not read comments. A use is allowed when a `// jewel-exception: <reason>` marker sits on the same
 * line or on the line above, or when the baseline lists the file and the API.
 */
class JewelFirstChecker(
    private val bannedApis: List<BannedApi> = JewelFirstRules.bannedApis,
    includeGlobs: List<String> = JewelFirstRules.includeGlobs,
    excludeGlobs: List<String> = JewelFirstRules.excludeGlobs,
    private val minReasonLength: Int = JewelFirstRules.MIN_REASON_LENGTH,
) {
    private val includes: List<PathMatcher> = includeGlobs.map(::globMatcher)
    private val excludes: List<PathMatcher> = excludeGlobs.map(::globMatcher)

    /** True when [relativePath] is Studio chrome that the check covers. */
    fun isInScope(relativePath: String): Boolean {
        if (!relativePath.endsWith(".kt")) return false
        val path = Path.of(relativePath)
        return includes.any { it.matches(path) } && excludes.none { it.matches(path) }
    }

    /**
     * Checks in-scope [files] (repository-relative path to source text) against the [baseline].
     * Files out of scope are ignored.
     */
    fun check(files: Map<String, String>, baseline: String): JewelFirstReport {
        val violations = mutableListOf<Violation>()
        val badMarkers = mutableListOf<String>()
        val unusedMarkers = mutableListOf<String>()
        for ((path, text) in files.toSortedMap()) {
            if (!isInScope(path)) continue
            val scan = scanFile(text)
            val markersUsed = mutableSetOf<Int>()
            for ((line, api) in scan.uses) {
                val marker = scan.markers[line] ?: scan.markers[line - 1]
                if (marker == null) {
                    violations += Violation(path, line, api)
                    continue
                }
                markersUsed += marker.line
                if (marker.reason.length < minReasonLength) {
                    violations += Violation(path, line, api)
                }
            }
            for (marker in scan.markers.values.sortedBy { it.line }) {
                if (marker.reason.length < minReasonLength) {
                    badMarkers += "$path:${marker.line}: the $MARKER reason is empty or too short " +
                        "(${marker.reason.length} characters, at least $minReasonLength needed)"
                } else if (marker.line !in markersUsed) {
                    unusedMarkers += "$path:${marker.line}: $MARKER marker with no banned API on this line or the next"
                }
            }
        }

        val (entries, badBaseline) = parseBaseline(baseline)
        val baselined = entries.map { it.path to it.fqName }.toSet()
        val stale = entries.filter { entry ->
            violations.none { it.path == entry.path && it.api.fqName == entry.fqName }
        }
        val remaining = violations.filter { (it.path to it.api.fqName) !in baselined }
        return JewelFirstReport(remaining, badMarkers, unusedMarkers, stale, badBaseline)
    }

    /** Reads every in-scope file under [repoRoot] and checks it against [baselineFile]. */
    fun checkRepository(repoRoot: File, baselineFile: File): JewelFirstReport {
        val files = JewelFirstRules.scanRoots.asSequence()
            .map { File(repoRoot, it) }
            .filter { it.isDirectory }
            .flatMap { root -> root.walkTopDown().onEnter { it.name != "build" && !it.name.startsWith(".") } }
            .filter { it.isFile && it.extension == "kt" }
            .map { it.relativeTo(repoRoot).invariantSeparatorsPath to it }
            .filter { (path, _) -> isInScope(path) }
            .associate { (path, file) -> path to file.readText() }
        val baseline = if (baselineFile.exists()) baselineFile.readText() else ""
        return check(files, baseline)
    }

    private class Marker(val line: Int, val reason: String)

    private class FileScan(val uses: List<Pair<Int, BannedApi>>, val markers: Map<Int, Marker>)

    private fun scanFile(text: String): FileScan {
        val lines = text.lines()
        val stripped = strip(lines)
        val code = stripped.code
        val uses = mutableListOf<Pair<Int, BannedApi>>()
        val markers = mutableMapOf<Int, Marker>()

        // Simple names imported explicitly from somewhere else win over a wildcard import.
        val explicitImports = mutableMapOf<String, String>()
        val wildcardImports = mutableListOf<Pair<Int, String>>()
        code.forEachIndexed { index, line ->
            val match = ImportRegex.matchEntire(line) ?: return@forEachIndexed
            val fqName = match.groupValues[1]
            val wildcard = match.groupValues[2].isNotEmpty()
            if (wildcard) {
                wildcardImports += index + 1 to fqName
            } else {
                explicitImports[match.groupValues[3].ifEmpty { fqName.substringAfterLast('.') }] = fqName
                bannedApis.firstOrNull { it.matchesImport(fqName) }?.let { uses += index + 1 to it }
            }
        }
        val body = code.filterNot { ImportRegex.matches(it) }.joinToString("\n")
        for ((line, packageName) in wildcardImports) {
            for (api in bannedApis) {
                val hit = when (api.kind) {
                    BannedApi.Kind.Package -> api.matchesImport(packageName)
                    BannedApi.Kind.Symbol -> api.packageName == packageName &&
                        explicitImports[api.simpleName] == null &&
                        Regex("""(?<![\w.])${Regex.escape(api.simpleName)}\b""").containsMatchIn(body)
                }
                if (hit) uses += line to api
            }
        }

        code.forEachIndexed { index, line ->
            if (ImportRegex.matches(line) || line.trimStart().startsWith("package ")) return@forEachIndexed
            for (api in bannedApis) {
                if (qualifiedUseRegex(api).containsMatchIn(line)) uses += index + 1 to api
            }
        }

        // Only real comment text counts: a string that spells the marker is not one.
        stripped.comments.forEachIndexed { index, line ->
            val at = line.indexOf(MARKER)
            if (at < 0) return@forEachIndexed
            val reason = line.substring(at + MARKER.length)
                .removePrefix(":")
                .substringBefore("*/")
                .trim()
            markers[index + 1] = Marker(index + 1, reason)
        }
        return FileScan(uses.distinct(), markers)
    }

    private fun qualifiedUseRegex(api: BannedApi): Regex = when (api.kind) {
        BannedApi.Kind.Symbol -> Regex("""(?<![\w.])${Regex.escape(api.fqName)}(?![\w])""")
        BannedApi.Kind.Package -> Regex("""(?<![\w.])${Regex.escape(api.fqName)}\.""")
    }

    private fun parseBaseline(text: String): Pair<List<BaselineEntry>, List<String>> {
        val entries = mutableListOf<BaselineEntry>()
        val problems = mutableListOf<String>()
        text.lines().forEachIndexed { index, raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
            val path = line.substringBeforeLast(':', "")
            val fqName = line.substringAfterLast(':')
            when {
                path.isEmpty() || fqName.isEmpty() ->
                    problems += "${JewelFirstRules.BASELINE_PATH}:${index + 1}: expected `path:API`, found `$line`"
                bannedApis.none { it.fqName == fqName } ->
                    problems += "${JewelFirstRules.BASELINE_PATH}:${index + 1}: `$fqName` is not a banned API"
                entries.any { it.path == path && it.fqName == fqName } ->
                    problems += "${JewelFirstRules.BASELINE_PATH}:${index + 1}: duplicate entry `$line`"
                else -> entries += BaselineEntry(path, fqName, index + 1)
            }
        }
        return entries to problems
    }

    companion object {
        const val MARKER = JewelFirstRules.MARKER

        private val ImportRegex = Regex("""\s*import\s+([\w.]+?)(\.\*)?(?:\s+as\s+(\w+))?\s*;?\s*""")

        private fun globMatcher(glob: String): PathMatcher = FileSystems.getDefault().getPathMatcher("glob:$glob")

        /**
         * Splits source into code and comment text, keeping line and column positions.
         *
         * In [Stripped.code], comments and string contents are spaces. In [Stripped.comments], only
         * comment text is kept and everything else is spaces.
         *
         * It follows the Kotlin lexing rules that matter here: block comments nest and may span
         * lines, raw strings (`"""`) may span lines, ordinary strings end at the line end, escapes
         * (`\"`) and char literals (`'"'`, `'\''`) open no string, and the code inside a `${...}`
         * template is code again, with its own strings and braces.
         */
        internal fun strip(lines: List<String>): Stripped {
            // The innermost lexing context is last. The bottom frame is the file's own code.
            val stack = ArrayDeque<Frame>().apply { addLast(Frame.Code()) }
            var commentDepth = 0
            val code = mutableListOf<String>()
            val comments = mutableListOf<String>()
            for (line in lines) {
                val out = StringBuilder(line.length)
                val comment = StringBuilder(line.length)
                fun keep(text: String) { out.append(text); comment.append(" ".repeat(text.length)) }
                fun blank(n: Int) { out.append(" ".repeat(n)); comment.append(" ".repeat(n)) }
                fun commentText(text: String) { out.append(" ".repeat(text.length)); comment.append(text) }
                var i = 0
                while (i < line.length) {
                    val c = line[i]
                    val next = line.getOrNull(i + 1)
                    val frame = stack.last()
                    when {
                        commentDepth > 0 -> when {
                            c == '/' && next == '*' -> { commentDepth++; commentText("/*"); i += 2 }
                            c == '*' && next == '/' -> { commentDepth--; commentText("*/"); i += 2 }
                            else -> { commentText(c.toString()); i++ }
                        }
                        frame is Frame.Str || frame is Frame.Raw -> when {
                            c == '$' && next == '{' -> { keep("\${"); stack.addLast(Frame.Code()); i += 2 }
                            frame is Frame.Raw && line.startsWith(TripleQuote, i) -> {
                                stack.removeLast(); keep(TripleQuote); i += 3
                            }
                            frame is Frame.Str && c == '\\' && next != null -> { blank(2); i += 2 }
                            frame is Frame.Str && c == '"' -> { stack.removeLast(); keep("\""); i++ }
                            else -> { blank(1); i++ }
                        }
                        frame is Frame.Code -> when {
                            c == '/' && next == '/' -> { commentText(line.substring(i)); i = line.length }
                            c == '/' && next == '*' -> { commentDepth = 1; commentText("/*"); i += 2 }
                            line.startsWith(TripleQuote, i) -> { stack.addLast(Frame.Raw); keep(TripleQuote); i += 3 }
                            c == '"' -> { stack.addLast(Frame.Str); keep("\""); i++ }
                            c == '\'' -> {
                                // A char literal such as '"' or '\'': blank it so its quote opens no string.
                                val end = line.indexOf('\'', startIndex = i + if (next == '\\') 3 else 2)
                                if (end < 0) { keep("'"); i++ } else { blank(end - i + 1); i = end + 1 }
                            }
                            c == '{' -> { frame.braces++; keep("{"); i++ }
                            c == '}' && frame.braces == 0 && stack.size > 1 -> {
                                // The end of a ${...} template: back to the string around it.
                                stack.removeLast(); keep("}"); i++
                            }
                            c == '}' -> { if (frame.braces > 0) frame.braces--; keep("}"); i++ }
                            else -> { keep(c.toString()); i++ }
                        }
                    }
                }
                // An ordinary string cannot span lines; drop any left open by malformed source.
                val openString = stack.indexOfFirst { it is Frame.Str }
                if (openString >= 0) while (stack.size > openString) stack.removeLast()
                code += out.toString()
                comments += comment.toString()
            }
            return Stripped(code, comments)
        }

        private const val TripleQuote = "\"\"\""

        private sealed interface Frame {
            class Code(var braces: Int = 0) : Frame
            data object Str : Frame
            data object Raw : Frame
        }

        internal class Stripped(val code: List<String>, val comments: List<String>)

        /** The failure message: every problem, with the fix for each kind. */
        fun format(report: JewelFirstReport): String = buildString {
            appendLine("Jewel-first check failed. Studio UI must use Jewel, not raw Compose APIs that Jewel replaces.")
            if (report.violations.isNotEmpty()) {
                appendLine()
                appendLine("Banned raw Compose APIs (${report.violations.size}):")
                for (v in report.violations) {
                    appendLine("  ${v.path}:${v.line}: ${v.api.fqName}")
                    appendLine("      Use instead: ${v.api.replacement}")
                }
                appendLine()
                appendLine("  Switch to the Jewel replacement. If the raw API is really needed, explain why in a")
                appendLine("  comment on the same line or on the line above, for example:")
                appendLine("      // $MARKER: draws in the Studio window to warm the presenting GPU context")
                appendLine("  The reason must have at least ${JewelFirstRules.MIN_REASON_LENGTH} characters.")
            }
            if (report.badMarkers.isNotEmpty()) {
                appendLine()
                appendLine("Exception markers without a real reason (${report.badMarkers.size}):")
                report.badMarkers.forEach { appendLine("  $it") }
            }
            if (report.unusedMarkers.isNotEmpty()) {
                appendLine()
                appendLine("Exception markers that no longer cover anything; delete them (${report.unusedMarkers.size}):")
                report.unusedMarkers.forEach { appendLine("  $it") }
            }
            if (report.staleBaseline.isNotEmpty()) {
                appendLine()
                appendLine("Stale baseline entries; the violation is gone, so delete the line (${report.staleBaseline.size}):")
                report.staleBaseline.forEach {
                    appendLine("  ${JewelFirstRules.BASELINE_PATH}:${it.line}: ${it.path}:${it.fqName}")
                }
            }
            if (report.badBaseline.isNotEmpty()) {
                appendLine()
                appendLine("Malformed baseline lines (${report.badBaseline.size}):")
                report.badBaseline.forEach { appendLine("  $it") }
            }
            appendLine()
            appendLine("Rules and scope: ${JewelFirstRules.RULES_PATH}")
            append("Baseline (it may only shrink): ${JewelFirstRules.BASELINE_PATH}")
        }
    }
}
