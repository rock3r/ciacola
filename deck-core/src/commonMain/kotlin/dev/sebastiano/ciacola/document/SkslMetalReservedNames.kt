package dev.sebastiano.ciacola.document

/** Where an SkSL shader declares a name (see [SkslMetalReservedNames]). */
enum class SkslDeclarationKind(val label: String) {
    LocalVariable("local variable"),
    Parameter("parameter"),
    StructField("struct field"),
}

/** One declaration of a Metal reserved word in an SkSL shader. [line] is 1-based. */
data class SkslReservedName(val word: String, val line: Int, val kind: SkslDeclarationKind)

/**
 * Finds the names an SkSL shader declares that break the shader on macOS.
 *
 * On macOS, Skia translates SkSL to the Metal Shading Language (MSL). Skia renames functions,
 * global variables, uniforms and struct types on the way, but it writes local variables,
 * parameters and struct fields with the name the author gave them (read in Skia source:
 * `SkSLPipelineStageCodeGenerator.cpp` mangles only functions, globals and struct types). When
 * one of those names is a reserved word in Metal, the Metal compile fails. Skia then retries the
 * compile on every frame, which slows the slide down, and the shader may draw nothing.
 *
 * Only declarations count. A word inside a comment, a string-like literal, a preprocessor line or
 * a longer name (`threads`, `myThread`) is fine.
 */
object SkslMetalReservedNames {

    /**
     * Words that SkSL accepts as a name but Metal does not. Sources:
     * - The Metal Shading Language Specification (Apple), section 1.4 "Metal and C++" and the
     *   address space chapter: the address spaces `device`, `constant`, `thread`, `threadgroup`,
     *   `threadgroup_imageblock`, `ray_data` and `object_data`, and the `kernel` qualifier.
     * - The C++ keywords that MSL keeps (MSL is based on C++), less the ones SkSL already rejects.
     * - Macros and helpers that `<metal_stdlib>` defines (`NAN`, `FLT_MAX`, `M_PI_F`, `as_type`).
     *
     * Each word was measured by drawing a shader on an offscreen Metal surface (Skiko 0.157.0,
     * macOS, Apple GPU). A local variable, a parameter and a struct field with the word each made the
     * Metal compile fail, with two exceptions: `not` failed only as a struct field, and
     * `threadgroup_imageblock`, `ray_data` and `object_data` compiled on that host. Those three are
     * still reserved by the specification, so the check keeps them. `vertex` and `fragment` are left out because Skia's Metal code generator
     * already renames them (`fReservedWords` in `SkSLMetalCodeGenerator.cpp`).
     */
    val WORDS: Set<String> = setOf(
        // Metal address spaces and function qualifiers.
        "device", "constant", "thread", "threadgroup", "threadgroup_imageblock", "ray_data", "object_data", "kernel",
        // C++ keywords that SkSL accepts as names.
        "alignas", "alignof", "and", "and_eq", "auto", "bitand", "bitor", "catch", "char", "char16_t", "char32_t",
        "compl", "constexpr", "const_cast", "decltype", "delete", "dynamic_cast", "explicit", "export", "friend",
        "mutable", "new", "noexcept", "not", "not_eq", "nullptr", "operator", "or", "or_eq", "private", "protected",
        "register", "reinterpret_cast", "signed", "static_assert", "static_cast", "thread_local", "throw", "try",
        "typeid", "typename", "virtual", "wchar_t", "xor", "xor_eq",
        // Names that <metal_stdlib> defines.
        "as_type", "__METAL_VERSION__", "METAL_FUNC", "METAL_INTERNAL", "METAL_ASM",
        "NAN", "INFINITY", "MAXFLOAT", "MAXHALF", "HUGE_VALF", "HUGE_VALH", "FP_ILOGB0", "FP_ILOGBNAN",
        "FLT_MAX", "FLT_MIN", "FLT_EPSILON", "FLT_DIG", "FLT_MANT_DIG", "FLT_RADIX",
        "FLT_MAX_EXP", "FLT_MIN_EXP", "FLT_MAX_10_EXP", "FLT_MIN_10_EXP",
        "HALF_MAX", "HALF_MIN", "HALF_EPSILON", "HALF_DIG", "HALF_MANT_DIG", "HALF_RADIX",
        "HALF_MAX_EXP", "HALF_MIN_EXP", "HALF_MAX_10_EXP", "HALF_MIN_10_EXP",
        "CHAR_BIT", "CHAR_MAX", "CHAR_MIN", "SCHAR_MAX", "SCHAR_MIN", "UCHAR_MAX", "SHRT_MAX", "SHRT_MIN",
        "USHRT_MAX", "INT_MAX", "INT_MIN", "UINT_MAX", "LONG_MAX", "LONG_MIN", "ULONG_MAX",
        "M_E_F", "M_LOG2E_F", "M_LOG10E_F", "M_LN2_F", "M_LN10_F", "M_PI_F", "M_PI_2_F", "M_PI_4_F",
        "M_1_PI_F", "M_2_PI_F", "M_2_SQRTPI_F", "M_SQRT2_F", "M_SQRT1_2_F",
        "M_E_H", "M_LOG2E_H", "M_LOG10E_H", "M_LN2_H", "M_LN10_H", "M_PI_H", "M_PI_2_H", "M_PI_4_H",
        "M_1_PI_H", "M_2_PI_H", "M_2_SQRTPI_H", "M_SQRT2_H", "M_SQRT1_2_H",
    )

    /** A rename to suggest for [word]. It keeps the word, so the meaning stays clear. */
    fun suggestedRename(word: String): String = "${word}Value"

    /** Every declaration in [sksl] whose name is in [WORDS], in source order. */
    fun findDeclared(sksl: String): List<SkslReservedName> {
        val tokens = tokenize(sksl)
        if (tokens.none { it.isIdentifier && it.text in WORDS }) return emptyList()
        return DeclarationScan(tokens).run()
    }

    private val STATEMENT_KEYWORDS = setOf("return", "else", "do", "case", "struct", "if", "while", "for", "switch")
    private val DECLARATOR_FOLLOWERS = setOf("=", ";", ",", ")", "[")

    private class Token(val text: String, val line: Int, val isIdentifier: Boolean)

    /** A declaration list such as `float a, b;` stays open at this nesting until its `;`. */
    private data class Nesting(val braces: Int, val parens: Int, val brackets: Int)

    private class DeclarationScan(private val tokens: List<Token>) {
        private val braces = ArrayList<Boolean>() // true for a struct body
        private var parens = 0
        private var brackets = 0
        private var structPending = false
        private var openList: Nesting? = null
        private val found = ArrayList<SkslReservedName>()

        private fun nesting() = Nesting(braces.size, parens, brackets)

        fun run(): List<SkslReservedName> {
            for ((i, token) in tokens.withIndex()) {
                if (token.isIdentifier) {
                    if (token.text == "struct") structPending = true
                    checkDeclaration(i, token)
                    continue
                }
                when (token.text) {
                    "{" -> { braces += structPending; structPending = false }
                    "}" -> { braces.removeLastOrNull(); closeListIfBelow() }
                    "(" -> parens++
                    ")" -> { parens = (parens - 1).coerceAtLeast(0); closeListIfBelow() }
                    "[" -> brackets++
                    "]" -> brackets = (brackets - 1).coerceAtLeast(0)
                    ";" -> if (openList == nesting()) openList = null
                }
            }
            return found
        }

        private fun closeListIfBelow() {
            val list = openList ?: return
            if (braces.size < list.braces || parens < list.parens) openList = null
        }

        private fun checkDeclaration(i: Int, token: Token) {
            val prev = tokens.getOrNull(i - 1)
            val next = tokens.getOrNull(i + 1)?.text ?: return
            val afterType = prev != null &&
                ((prev.isIdentifier && prev.text !in STATEMENT_KEYWORDS) || prev.text == "]")
            val continuesList = prev?.text == "," && openList == nesting()
            if (!afterType && !continuesList) return
            if (next == "(") return // A function: Skia renames it.
            if (next !in DECLARATOR_FOLLOWERS) return
            val kind = when {
                braces.isEmpty() && parens > 0 -> SkslDeclarationKind.Parameter
                braces.isEmpty() -> null // A global or a uniform: Skia renames it.
                braces.last() -> SkslDeclarationKind.StructField
                else -> SkslDeclarationKind.LocalVariable
            }
            if (kind != SkslDeclarationKind.Parameter) openList = nesting()
            if (kind != null && token.text in WORDS) found += SkslReservedName(token.text, token.line, kind)
        }
    }

    /** Splits [source] into identifiers and single-character symbols, dropping comments and literals. */
    private fun tokenize(source: String): List<Token> {
        val out = ArrayList<Token>()
        var i = 0
        var line = 1
        val n = source.length
        while (i < n) {
            val c = source[i]
            when {
                c == '\n' -> { line++; i++ }
                c.isWhitespace() -> i++
                c == '/' && source.startsWith("//", i) -> i = source.indexOf('\n', i).let { if (it < 0) n else it }
                c == '/' && source.startsWith("/*", i) -> {
                    val end = source.indexOf("*/", i + 2).let { if (it < 0) n else it + 2 }
                    line += source.substring(i, end).count { it == '\n' }
                    i = end
                }
                c == '#' -> i = source.indexOf('\n', i).let { if (it < 0) n else it }
                c == '"' || c == '\'' -> {
                    var j = i + 1
                    while (j < n && source[j] != c && source[j] != '\n') j += if (source[j] == '\\') 2 else 1
                    i = (j + 1).coerceAtMost(n)
                }
                c == '_' || c.isLetter() -> {
                    val start = i
                    while (i < n && (source[i] == '_' || source[i].isLetterOrDigit())) i++
                    out += Token(source.substring(start, i), line, isIdentifier = true)
                }
                c.isDigit() || (c == '.' && i + 1 < n && source[i + 1].isDigit()) -> {
                    while (i < n && (source[i] == '_' || source[i] == '.' || source[i].isLetterOrDigit())) i++
                    out += Token("0", line, isIdentifier = false)
                }
                else -> { out += Token(c.toString(), line, isIdentifier = false); i++ }
            }
        }
        return out
    }
}
