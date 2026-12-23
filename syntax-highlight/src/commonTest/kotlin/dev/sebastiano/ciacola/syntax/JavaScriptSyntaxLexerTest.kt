package dev.sebastiano.ciacola.syntax

import dev.sebastiano.ciacola.syntax.lexer.JavaScriptSyntaxLexer
import dev.sebastiano.ciacola.syntax.oracle.JavaScriptOracleFixtures
import dev.sebastiano.ciacola.syntax.oracle.assertMatchesOracleFixture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class JavaScriptSyntaxLexerTest {

    @Test
    fun matchesOracleFixtures() {
        for (fixture in JavaScriptOracleFixtures.all) {
            assertMatchesOracleFixture(fixture)
        }
    }

    @Test
    fun disambiguatesRegexLiteralsVsDivisionAcrossContexts() {
        val code = """
            const re1 = /foo\/[a-z]+/gi;
            const re2 = /=bar/;
            const ratio = a / b / c;
            const divParen = (a + b) / 2;
            function check(x) {
              if (x > 0) /abc/.test("abc");
              while (x < 0) /def/.test("def");
              return /ghi/;
            }
            let n = 10;
            n /= 2;
            const arr = [/x[\/]y/, a / b];
        """.trimIndent()

        val tokens = assertLosslessInvariants(JavaScriptSyntaxLexer, code, "js-regex-div")

        fun firstKind(text: String, after: Int = 0): SyntaxTokenKind =
            tokens.first { it.startIndex >= after && it.slice(code) == text }.kind

        assertEquals(SyntaxTokenKind.String, firstKind("/foo\\/[a-z]+/gi"))
        assertEquals(SyntaxTokenKind.String, firstKind("/=bar/"))
        assertEquals(SyntaxTokenKind.Operator, firstKind("/", after = code.indexOf("ratio")))
        assertEquals(SyntaxTokenKind.Operator, firstKind("/", after = code.indexOf("divParen")))
        assertEquals(SyntaxTokenKind.String, firstKind("/abc/"))
        assertEquals(SyntaxTokenKind.String, firstKind("/def/"))
        assertEquals(SyntaxTokenKind.String, firstKind("/ghi/"))
        assertEquals(SyntaxTokenKind.Operator, firstKind("/="))
        assertEquals(SyntaxTokenKind.String, firstKind("/x[\\/]y/"))
        assertEquals(SyntaxTokenKind.Operator, firstKind("/", after = code.indexOf("a / b")))
    }

    @Test
    fun handlesNestedTemplatesNumbersKeywordsDecoratorsAndJsx() {
        val code = """
            #!/usr/bin/env node
            /** JSDoc */
            const msg = `hello ${'$'}{user.name + ` (${'$'}{items.length})`}`;
            const nums = [0, 42, 3.14, .5, 1e-5, 0xFF, 0b1010, 0o755, 1_000_000, 42n];
            const consts = [true, false, null, undefined, NaN, Infinity];
            @Component
            export class Counter extends Base {
              #secret = 0;
              static async run(fn) {
                const v = (await fn?.()) ?? { key: 1, ...nums };
                return (
                  <Button disabled onClick={() => this.#secret++}>
                    Don't click {v.key}
                    <Fragment />
                    <></>
                  </Button>
                );
              }
            }
        """.trimIndent()

        val tokens = assertLosslessInvariants(JavaScriptSyntaxLexer, code, "js-features")

        fun firstKind(text: String, after: Int = 0): SyntaxTokenKind =
            tokens.first { it.startIndex >= after && it.slice(code) == text }.kind

        assertEquals(SyntaxTokenKind.Comment, firstKind("#!/usr/bin/env node"))
        assertEquals(SyntaxTokenKind.Comment, firstKind("/** JSDoc */"))
        assertEquals(SyntaxTokenKind.Property, firstKind("name"))
        assertEquals(SyntaxTokenKind.Property, firstKind("length"))
        for (num in listOf("0", "42", "3.14", ".5", "1e-5", "0xFF", "0b1010", "0o755", "1_000_000", "42n")) {
            assertEquals(SyntaxTokenKind.Number, firstKind(num, after = code.indexOf("nums")), "Number $num")
        }
        for (c in listOf("true", "false", "null", "undefined", "NaN", "Infinity")) {
            assertEquals(SyntaxTokenKind.Constant, firstKind(c, after = code.indexOf("consts")), "Constant $c")
        }
        assertEquals(SyntaxTokenKind.Annotation, firstKind("@"))
        assertEquals(SyntaxTokenKind.Annotation, firstKind("Component"))
        assertEquals(SyntaxTokenKind.Type, firstKind("Counter"))
        assertEquals(SyntaxTokenKind.Property, firstKind("#secret"))
        assertEquals(SyntaxTokenKind.Punctuation, firstKind("?."))
        assertEquals(SyntaxTokenKind.Operator, firstKind("??"))
        assertEquals(SyntaxTokenKind.Property, firstKind("key"))
        assertEquals(SyntaxTokenKind.Operator, firstKind("..."))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("=>"))
        assertEquals(SyntaxTokenKind.Tag, firstKind("Button"))
        assertEquals(SyntaxTokenKind.Attribute, firstKind("disabled"))
        assertEquals(SyntaxTokenKind.Attribute, firstKind("onClick"))
        assertEquals(SyntaxTokenKind.Plain, firstKind("Don't"))
        assertEquals(SyntaxTokenKind.Tag, firstKind("Fragment"))

        // Shebang only at offset 0
        val nonZeroShebang = "  #!/usr/bin/env node"
        val nonZeroTokens = assertLosslessInvariants(JavaScriptSyntaxLexer, nonZeroShebang, "js-shebang-offset")
        assertTrue(nonZeroTokens.none { it.kind == SyntaxTokenKind.Comment })
    }

    @Test
    fun prefixTruncationAndFuzzAreLossless() {
        val sample = """
            const r = /a\/b/g;
            const s = `hi ${'$'}{`nested ${'$'}{1 + 2}`}`;
            const ui = <Card id="1">{items.map((x) => <Row key={x} />)}</Card>;
        """.trimIndent()
        assertPrefixTruncationSafety(JavaScriptSyntaxLexer, sample)
        assertMalformedAndFuzzSafety(JavaScriptSyntaxLexer, seed = 0x4A534A53L, iterations = 70)
    }

    @Test
    fun linearPerformanceOnPathologicalInputs() {
        val unclosedComment = "/* " + "*".repeat(25_000)
        val nestedTemplates = "`a" + "\${`b".repeat(400) + "x" + "}`".repeat(400) + "`"
        val alternatingSlashes = "const x = " + (1..3_000).joinToString(" / ") { "a$it" } + ";"
        val longString = "\"${"x\\\"".repeat(7_000)}\""
        val largeJsx = "const ui = <div>" + "<span data-k=\"v\">text</span>".repeat(800) + "</div>;"

        assertLinearPerformance(
            lexer = JavaScriptSyntaxLexer,
            pathologicalInputs = listOf(
                "unclosed-comment" to unclosedComment,
                "nested-templates" to nestedTemplates,
                "alternating-slashes" to alternatingSlashes,
                "long-string" to longString,
                "large-jsx" to largeJsx,
            ),
        )

        val largeJsxTokens = JavaScriptSyntaxLexer.lex(largeJsx)
        assertEquals(SyntaxTokenKind.Tag, largeJsxTokens.first { it.slice(largeJsx) == "div" }.kind)
        assertEquals(SyntaxTokenKind.Tag, largeJsxTokens.first { it.slice(largeJsx) == "span" }.kind)
    }

    @Test
    fun handlesAdvancedRegexOperatorsTaggedTemplatesUsingAndComplexJsx() {
        val code = """
            function* gen() { yield /abc/gimsuyv; yield* [1, 2]; }
            const d1 = foo() / 2;
            const d2 = arr[0] / 2;
            const d3 = i++ / 2;
            ++i; /re/.test("re");
            const r4 = a + /re/[0];
            const r5 = void /re/;
            const r6 = typeof /re/;
            const r7 = await /re/;
            const r8 = /[a/b]/g;
            const q = sql`SELECT * FROM ${'$'}{t} WHERE id = ${'$'}{`nested_${'$'}{id}`}`;
            class Box { #x = 0xFF_FFn; has(o) { return #x in o; } }
            const ns = [0b1010n, 0o755n, 1_000.5e-3];
            let a = null; a ??= 1; a &&= 2; a ||= 3;
            const u = import.meta.url;
            using h = open();
            await using ah = openAsync();
            const el = <><svg:path d="M0 0" /><Form.Input {...props} disabled /></>;
        """.trimIndent()

        val tokens = assertLosslessInvariants(JavaScriptSyntaxLexer, code, "js-edge-cases")
        assertTrue(tokens.none { it.kind == SyntaxTokenKind.Invalid })

        fun firstKind(text: String, after: Int = 0): SyntaxTokenKind =
            tokens.first { it.startIndex >= after && it.slice(code) == text }.kind

        assertEquals(SyntaxTokenKind.String, firstKind("/abc/gimsuyv"))
        assertEquals(SyntaxTokenKind.Operator, firstKind("/", after = code.indexOf("d1")))
        assertEquals(SyntaxTokenKind.Operator, firstKind("/", after = code.indexOf("d2")))
        assertEquals(SyntaxTokenKind.Operator, firstKind("/", after = code.indexOf("d3")))
        assertEquals(SyntaxTokenKind.String, firstKind("/re/", after = code.indexOf("++i")))
        assertEquals(SyntaxTokenKind.String, firstKind("/re/", after = code.indexOf("r4")))
        assertEquals(SyntaxTokenKind.String, firstKind("/re/", after = code.indexOf("r5")))
        assertEquals(SyntaxTokenKind.String, firstKind("/re/", after = code.indexOf("r6")))
        assertEquals(SyntaxTokenKind.String, firstKind("/re/", after = code.indexOf("r7")))
        assertEquals(SyntaxTokenKind.String, firstKind("/[a/b]/g"))
        assertEquals(SyntaxTokenKind.Number, firstKind("0xFF_FFn"))
        assertEquals(SyntaxTokenKind.Number, firstKind("0b1010n"))
        assertEquals(SyntaxTokenKind.Number, firstKind("0o755n"))
        assertEquals(SyntaxTokenKind.Number, firstKind("1_000.5e-3"))
        assertEquals(SyntaxTokenKind.Property, firstKind("#x"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("in", after = code.indexOf("has(")))
        assertEquals(SyntaxTokenKind.Operator, firstKind("??="))
        assertEquals(SyntaxTokenKind.Operator, firstKind("&&="))
        assertEquals(SyntaxTokenKind.Operator, firstKind("||="))
        assertEquals(SyntaxTokenKind.Property, firstKind("meta"))
        assertEquals(SyntaxTokenKind.Property, firstKind("url", after = code.indexOf("import.meta")))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("using"))
        assertEquals(SyntaxTokenKind.Tag, firstKind("svg"))
        assertEquals(SyntaxTokenKind.Tag, firstKind("path"))
        assertEquals(SyntaxTokenKind.Tag, firstKind("Form"))
        assertEquals(SyntaxTokenKind.Tag, firstKind("Input"))
        assertEquals(SyntaxTokenKind.Attribute, firstKind("disabled"))
    }

    @Test
    fun handlesBmpAndSupplementaryUnicodeIdentifiers() {
        val code = "\uFEFFconst café = 1; const Δt = 0.5; const 𠮷 = 2; const 𝐀 = 3; const e\u0301 = 4; const 人々 = 5; const \uFF58\uFF11\uFF3F\uFF59 = 6;"
        val tokens = assertLosslessInvariants(JavaScriptSyntaxLexer, code, "js-unicode-ident")
        assertTrue(tokens.none { it.kind == SyntaxTokenKind.Invalid })
        assertEquals(SyntaxTokenKind.Whitespace, tokens.first().kind)
        assertEquals(SyntaxTokenKind.Keyword, tokens.first { it.slice(code) == "const" }.kind)
        for (ident in listOf("café", "Δt", "𠮷", "𝐀", "e\u0301", "人々", "\uFF58\uFF11\uFF3F\uFF59")) {
            assertEquals(SyntaxTokenKind.Plain, tokens.first { it.slice(code) == ident }.kind, "Unicode ident $ident")
        }
    }

    @Test
    fun handlesBareJsxWithLongBodies() {
        val longBodyCode = "const view = (\n  <div>\n    " + "<span>hello world</span>\n    ".repeat(60) + "  </div>\n);"
        val tLong = assertLosslessInvariants(JavaScriptSyntaxLexer, longBodyCode, "js-bare-jsx-long-body")
        assertEquals(SyntaxTokenKind.Tag, tLong.first { it.slice(longBodyCode) == "div" }.kind)
        assertEquals(SyntaxTokenKind.Tag, tLong.first { it.slice(longBodyCode) == "span" }.kind)
    }

    @Test
    fun handlesMultiLineJsxRootElement() {
        val multiLineRoot = "export function Page({ children }) {\n  return (\n    <Layout>\n      <main>{children}</main>\n    </Layout>\n  );\n}"
        val tMulti = assertLosslessInvariants(JavaScriptSyntaxLexer, multiLineRoot, "js-multiline-root")
        assertEquals(SyntaxTokenKind.Tag, tMulti.first { it.slice(multiLineRoot) == "Layout" }.kind)
        assertEquals(SyntaxTokenKind.Tag, tMulti.first { it.slice(multiLineRoot) == "main" }.kind)
    }

    @Test
    fun handlesUnclosedBareJsxSnippetWithoutLosingTextMode() {
        val unclosedSnippet = "const view = <Card>\n  <span>Don't break</span>\n"
        val tUnclosed = assertLosslessInvariants(JavaScriptSyntaxLexer, unclosedSnippet, "js-unclosed-bare-jsx")
        assertEquals(SyntaxTokenKind.Tag, tUnclosed.first { it.slice(unclosedSnippet) == "Card" }.kind)
        assertEquals(SyntaxTokenKind.Tag, tUnclosed.first { it.slice(unclosedSnippet) == "span" }.kind)
        assertEquals(SyntaxTokenKind.Plain, tUnclosed.first { it.slice(unclosedSnippet) == "Don't" }.kind)
    }

    @Test
    fun handlesParenAndColonInsideJsxChildText() {
        val parenColonText = "const ui = <label>(optional): name</label>;"
        val tParen = assertLosslessInvariants(JavaScriptSyntaxLexer, parenColonText, "js-jsx-paren-colon-text")
        assertEquals(SyntaxTokenKind.Tag, tParen.first { it.slice(parenColonText) == "label" }.kind)
        assertEquals(SyntaxTokenKind.Plain, tParen.first { it.slice(parenColonText) == "(optional):" }.kind)
    }

    @Test
    fun treatsSlashAfterObjectLiteralAndNestedTernaryObjectsAsDivision() {
        val objDiv = "const n = { valueOf: () => 12 } / 2 / 3;"
        val objTokens = assertLosslessInvariants(JavaScriptSyntaxLexer, objDiv, "js-obj-literal-div")
        assertTrue(objTokens.none { it.kind == SyntaxTokenKind.String })
        assertEquals(2, objTokens.count { it.slice(objDiv) == "/" && it.kind == SyntaxTokenKind.Operator })
        assertEquals(SyntaxTokenKind.Number, objTokens.first { it.slice(objDiv) == "2" }.kind)
        assertEquals(SyntaxTokenKind.Number, objTokens.first { it.slice(objDiv) == "3" }.kind)

        val nestedAndTernary = """
            function calc(ok) {
                const nested = { a: { valueOf: () => 12 } / 2 / 3 };
                const picked = ok ? { a: 1 } : { valueOf: () => 12 } / 2 / 3;
                return { valueOf: () => 12 } / 2 / 3;
            }
        """.trimIndent()
        val exprTokens = assertLosslessInvariants(JavaScriptSyntaxLexer, nestedAndTernary, "js-nested-ternary-obj-div")
        assertTrue(exprTokens.none { it.kind == SyntaxTokenKind.String })
        assertEquals(6, exprTokens.count { it.slice(nestedAndTernary) == "/" && it.kind == SyntaxTokenKind.Operator })
    }

    @Test
    fun treatsSlashAfterStatementBlockBracesAsRegexLiteral() {
        val blockRegex = """
            if (ok) { run() }
            /foo/g.test(s);
            function f() { return 1 }
            /bar/i.test(s);
            switch (x) { case 1: { break } /baz/m.test(s); }
            outer: { break outer }
            /lbl/.test(s);
            try { x() } catch { y() } finally { z() }
            /tryre/.test(s);
            do { i++ } while (i < 3)
            /dore/.test(s);
            const { a } = obj; /destr/g.test(s);
        """.trimIndent()
        val blockTokens = assertLosslessInvariants(JavaScriptSyntaxLexer, blockRegex, "js-block-brace-regex")
        for (re in listOf("/foo/g", "/bar/i", "/baz/m", "/lbl/", "/tryre/", "/dore/", "/destr/g")) {
            assertEquals(SyntaxTokenKind.String, blockTokens.first { it.slice(blockRegex) == re }.kind, re)
        }
    }

    @Test
    fun treatsSlashAfterObjectLiteralsInTemplatesJsxExportDefaultAndMethodShorthandAsDivision() {
        val tplObjDiv = "const s = `\${ { valueOf: () => 12 } / 2 / 3 }`;"
        val tplTokens = assertLosslessInvariants(JavaScriptSyntaxLexer, tplObjDiv, "js-tpl-obj-div")
        assertEquals(2, tplTokens.count { it.slice(tplObjDiv) == "/" && it.kind == SyntaxTokenKind.Operator })

        val jsxObjDiv = "const el = <Comp prop={{ valueOf: () => 1 } / 2 / 3}>{ { valueOf: () => 2 } / 2 / 3 }</Comp>;"
        val jsxTokens = assertLosslessInvariants(JavaScriptSyntaxLexer, jsxObjDiv, "js-jsx-obj-div")
        assertEquals(4, jsxTokens.count { it.slice(jsxObjDiv) == "/" && it.kind == SyntaxTokenKind.Operator })

        val exportDefaultDiv = "export default { valueOf: () => 12 } / 2 / 3;"
        val exportTokens = assertLosslessInvariants(JavaScriptSyntaxLexer, exportDefaultDiv, "js-export-default-div")
        assertTrue(exportTokens.none { it.kind == SyntaxTokenKind.String })

        val shorthandDiv = "const m = { valueOf() { return 12 } } / 2 / 3;"
        val shorthandTokens = assertLosslessInvariants(JavaScriptSyntaxLexer, shorthandDiv, "js-method-shorthand-div")
        assertTrue(shorthandTokens.none { it.kind == SyntaxTokenKind.String })

        val voidDiv = "const z = void 0 / 2;"
        val voidTokens = assertLosslessInvariants(JavaScriptSyntaxLexer, voidDiv, "js-void-div")
        assertEquals(SyntaxTokenKind.Operator, voidTokens.first { it.slice(voidDiv) == "/" }.kind)
    }

    @Test
    fun coloursOfInForAwaitLoopsAsKeyword() {
        val code = "for await (const chunk of stream) { use(chunk); }"
        val tokens = assertValidSnippetHasNoInvalidTokens(JavaScriptSyntaxLexer, code, "js-for-await")
        assertEquals(SyntaxTokenKind.Keyword, tokens.first { it.slice(code) == "of" }.kind)
    }
}
