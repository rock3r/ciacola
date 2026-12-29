package dev.sebastiano.ciacola.syntax

import dev.sebastiano.ciacola.syntax.lexer.SwiftSyntaxLexer
import dev.sebastiano.ciacola.syntax.oracle.SwiftOracleFixtures
import dev.sebastiano.ciacola.syntax.oracle.assertMatchesOracleFixture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SwiftSyntaxLexerTest {

    @Test
    fun classifiesKeywordsAttributesDirectivesNumbersOperatorsAndComments() {
        val code = """
            import Foundation
            /// Doc line comment
            /** Doc block /* nested */ comment */
            /* outer /* inner */ end */

            #if os(macOS) && !targetEnvironment(simulator)
            #elseif os(iOS)
            #else
            #endif
            #warning("check")
            #error("unused")
            #sourceLocation(file: "A.swift", line: 1)
            #Preview { EmptyView() }
            #expect(1 == 1)

            indirect enum Tree { case leaf }
            @MainActor
            @Observable
            @available(*, deprecated)
            @propertyWrapper
            @freestanding(expression)
            @attached(member)
            package open class Wrapper<T: Sendable> {
                fileprivate nonisolated(unsafe) var raw = 0 {
                    willSet {}
                    didSet {}
                }
                private weak var delegate: AnyObject?
                internal lazy var items: [String] = []
                static let hexFloat = 0x1.fp2 + 0xAp-3
                static let hex = 0xFF_00
                static let bin = 0b1010_0101
                static let oct = 0o755
                static let dec = 1_000_000
                static let sci = 1.5e-3

                convenience required init(value: consuming String, extra: borrowing Int) rethrows {
                    self.init()
                    let x = #selector(NSObject.description)
                    let kpExpr = #keyPath(NSObject.description)
                    let fileId = #fileID
                    let lineNum = #line
                    if #unavailable(iOS 16) {}
                    let kp = \Wrapper<T>.items
                    let kpShort = \.items
                    let typeMeta = Wrapper<T>.self
                    let metaType = Wrapper<T>.Type
                    let `class` = "kw"
                    let `default` = true
                    let `init` = false
                    let nilVal: Int? = nil
                    let range1 = 0...10
                    let range2 = 0..<10
                    let coalesced = nilVal ?? 0
                    let fn: (Int) -> Int = { ${'$'}0 + 1 }
                    let projected = ${'$'}value
                    if #available(iOS 17, *) {
                        guard let v = nilVal else { return }
                        defer { print(v) }
                    }
                    switch coalesced {
                    case 0: fallthrough
                    default: break
                    }
                    _ = fn(1)
                }

                deinit {}
                subscript(index: Int) -> String {
                    get { items[index] }
                    set { items[index] = newValue }
                }
            }

            precedencegroup PipePrecedence {
                associativity: left
                higherThan: AssignmentPrecedence
            }
            infix operator |> : PipePrecedence
            func |><A, B>(value: A, transform: (A) -> B) -> B { transform(value) }
        """.trimIndent()

        val tokens = assertValidSnippetHasNoInvalidTokens(SwiftSyntaxLexer, code, "swift-features")
        fun firstKind(text: String, predicate: (SyntaxToken) -> Boolean = { true }): SyntaxTokenKind =
            tokens.first { it.slice(code) == text && predicate(it) }.kind

        assertEquals(SyntaxTokenKind.Comment, firstKind("/// Doc line comment"))
        assertEquals(SyntaxTokenKind.Comment, firstKind("/** Doc block /* nested */ comment */"))
        assertEquals(SyntaxTokenKind.Comment, firstKind("/* outer /* inner */ end */"))

        assertEquals(SyntaxTokenKind.Preprocessor, firstKind("#if"))
        assertEquals(SyntaxTokenKind.Preprocessor, firstKind("#elseif"))
        assertEquals(SyntaxTokenKind.Preprocessor, firstKind("#else"))
        assertEquals(SyntaxTokenKind.Preprocessor, firstKind("#endif"))
        assertEquals(SyntaxTokenKind.Preprocessor, firstKind("#warning"))
        assertEquals(SyntaxTokenKind.Preprocessor, firstKind("#error"))
        assertEquals(SyntaxTokenKind.Preprocessor, firstKind("#sourceLocation"))
        assertEquals(SyntaxTokenKind.Preprocessor, firstKind("#Preview"))
        assertEquals(SyntaxTokenKind.Preprocessor, firstKind("#expect"))
        assertEquals(SyntaxTokenKind.Preprocessor, firstKind("#selector"))
        assertEquals(SyntaxTokenKind.Preprocessor, firstKind("#keyPath"))
        assertEquals(SyntaxTokenKind.Preprocessor, firstKind("#fileID"))
        assertEquals(SyntaxTokenKind.Preprocessor, firstKind("#line"))
        assertEquals(SyntaxTokenKind.Preprocessor, firstKind("#available"))
        assertEquals(SyntaxTokenKind.Preprocessor, firstKind("#unavailable"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("indirect"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("willSet"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("didSet"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("rethrows"))

        assertEquals(SyntaxTokenKind.Annotation, firstKind("@MainActor"))
        assertEquals(SyntaxTokenKind.Annotation, firstKind("@Observable"))
        assertEquals(SyntaxTokenKind.Annotation, firstKind("@available"))
        assertEquals(SyntaxTokenKind.Annotation, firstKind("@propertyWrapper"))
        assertEquals(SyntaxTokenKind.Annotation, firstKind("@freestanding"))
        assertEquals(SyntaxTokenKind.Annotation, firstKind("@attached"))

        assertEquals(SyntaxTokenKind.Keyword, firstKind("package"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("open"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("class"))
        assertEquals(SyntaxTokenKind.Type, firstKind("Wrapper"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("fileprivate"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("nonisolated"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("weak"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("lazy"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("convenience"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("required"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("init"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("consuming"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("borrowing"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("deinit"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("subscript"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("get"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("set"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("precedencegroup"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("associativity"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("left"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("higherThan"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("infix"))
        assertEquals(SyntaxTokenKind.Keyword, firstKind("operator"))

        assertEquals(SyntaxTokenKind.Number, firstKind("0x1.fp2"))
        assertEquals(SyntaxTokenKind.Number, firstKind("0xAp-3"))
        assertEquals(SyntaxTokenKind.Number, firstKind("0xFF_00"))
        assertEquals(SyntaxTokenKind.Number, firstKind("0b1010_0101"))
        assertEquals(SyntaxTokenKind.Number, firstKind("0o755"))
        assertEquals(SyntaxTokenKind.Number, firstKind("1_000_000"))
        assertEquals(SyntaxTokenKind.Number, firstKind("1.5e-3"))

        assertEquals(SyntaxTokenKind.Constant, firstKind("true"))
        assertEquals(SyntaxTokenKind.Constant, firstKind("false"))
        assertEquals(SyntaxTokenKind.Constant, firstKind("nil"))
        assertEquals(SyntaxTokenKind.Constant, firstKind("\$0"))
        assertEquals(SyntaxTokenKind.Plain, firstKind("\$value"))
        assertEquals(SyntaxTokenKind.Plain, firstKind("`class`"))
        assertEquals(SyntaxTokenKind.Plain, firstKind("`default`"))
        assertEquals(SyntaxTokenKind.Plain, firstKind("`init`"))

        assertEquals(SyntaxTokenKind.Operator, firstKind("..."))
        assertEquals(SyntaxTokenKind.Operator, firstKind("..<"))
        assertEquals(SyntaxTokenKind.Operator, firstKind("->"))
        assertEquals(SyntaxTokenKind.Operator, firstKind("??"))
        assertEquals(SyntaxTokenKind.Operator, firstKind("|>"))
    }

    @Test
    fun handlesExtendedRawStringsNestedInterpolationsAndEscapes() {
        val code = """
            let a = "hello \(name) \n \"world\""
            let b = "nested \("inner \(1 + 2)") tail"
            let c = #"raw \n \(notInterp) \#n \#(actualInterp) end"#
            let d = ##"two hashes \#(literal) \#"still" \##(real + 1) \##n"##
            let e = ###"quoted "#" inside"###
            let f = #""${'"'}
                multi \(stillLiteral)
                \#(interpolated + { ${'$'}0 }())
                ""${'"'}#
            let g = ##""${'"'}
                \#""${'"'}not closing
                \##(ok)
                ""${'"'}##
        """.trimIndent()

        val tokens = assertValidSnippetHasNoInvalidTokens(SwiftSyntaxLexer, code, "swift-strings")
        assertEquals(SyntaxTokenKind.Constant, tokens.first { it.slice(code) == "\\n" }.kind)
        assertEquals(SyntaxTokenKind.Constant, tokens.first { it.slice(code) == "\\#n" }.kind)
        assertEquals(SyntaxTokenKind.Constant, tokens.first { it.slice(code) == "\\##n" }.kind)
        assertEquals(SyntaxTokenKind.Plain, tokens.first { it.slice(code) == "actualInterp" }.kind)
        assertEquals(SyntaxTokenKind.Plain, tokens.first { it.slice(code) == "real" }.kind)
        assertEquals(SyntaxTokenKind.Plain, tokens.first { it.slice(code) == "interpolated" }.kind)
        assertEquals(SyntaxTokenKind.Plain, tokens.first { it.slice(code) == "ok" }.kind)
        // Verify `\#(literal)` inside `##"..."##` stayed String text, not Plain/Punctuation.
        assertEquals(SyntaxTokenKind.String, tokens.first { it.slice(code).contains("notInterp") }.kind)
        assertEquals(SyntaxTokenKind.String, tokens.first { it.slice(code).contains("literal") }.kind)
        assertEquals(SyntaxTokenKind.String, tokens.first { it.slice(code).contains("stillLiteral") }.kind)
    }

    @Test
    fun disambiguatesBareAndExtendedRegexLiteralsFromDivisionAndComments() {
        val code = """
            let r1 = /\d+[a-z]+/
            let r2 = /[a/b]+\/end/
            let r3 = #/foo / bar/#
            let r4 = ##/a /# b/##
            let r5 = #/
                \d+ # multiline extended regex
                [a-z]+
            /#
            let div1 = a / b / c
            let div2 = (a + b) / 2
            let div3 = arr[0] / 3
            let notLeadingWs = a / 2 / 1
            if /ok/.wholeMatch(in: s) != nil {}
            let list = [/a/, /b/]
            // line comment
            /* block comment */
        """.trimIndent()

        val tokens = assertValidSnippetHasNoInvalidTokens(SwiftSyntaxLexer, code, "swift-regex")
        assertEquals(SyntaxTokenKind.String, tokens.first { it.slice(code) == "/\\d+[a-z]+/" }.kind)
        assertEquals(SyntaxTokenKind.String, tokens.first { it.slice(code) == "/[a/b]+\\/end/" }.kind)
        assertEquals(SyntaxTokenKind.String, tokens.first { it.slice(code) == "#/foo / bar/#" }.kind)
        assertEquals(SyntaxTokenKind.String, tokens.first { it.slice(code) == "##/a /# b/##" }.kind)
        assertTrue(tokens.any { it.slice(code).startsWith("#/\n") && it.slice(code).endsWith("/#") && it.kind == SyntaxTokenKind.String })
        assertEquals(SyntaxTokenKind.String, tokens.first { it.slice(code) == "/ok/" }.kind)
        assertEquals(SyntaxTokenKind.String, tokens.first { it.slice(code) == "/a/" }.kind)
        assertEquals(SyntaxTokenKind.String, tokens.first { it.slice(code) == "/b/" }.kind)

        val div1Pos = code.indexOf("let div1")
        assertEquals(SyntaxTokenKind.Operator, tokens.first { it.slice(code) == "/" && it.startIndex > div1Pos }.kind)
        val div2Pos = code.indexOf("let div2")
        assertEquals(SyntaxTokenKind.Operator, tokens.first { it.slice(code) == "/" && it.startIndex > div2Pos }.kind)
        val div3Pos = code.indexOf("let div3")
        assertEquals(SyntaxTokenKind.Operator, tokens.first { it.slice(code) == "/" && it.startIndex > div3Pos }.kind)
    }

    @Test
    fun handlesShebangExtendedRegexEscapesBareRegexEdgeCasesAndSingleLineInterpRecovery() {
        val shebangCode = "#!/usr/bin/env swift\nlet x = 1\n"
        val shebangTokens = assertValidSnippetHasNoInvalidTokens(SwiftSyntaxLexer, shebangCode, "swift-shebang")
        assertEquals(SyntaxTokenKind.Comment, shebangTokens.first { it.slice(shebangCode) == "#!/usr/bin/env swift" }.kind)
        assertEquals(SyntaxTokenKind.Keyword, shebangTokens.first { it.slice(shebangCode) == "let" }.kind)

        val extRegexCode = """
            let r1 = #/a\/#b/#; let s = "ok"
            let r2 = #/a\\/#; let x = 1
            let r3 = #/
              a\/#b
              # comment /#
            /#; let ok = true
        """.trimIndent()
        val extTokens = assertValidSnippetHasNoInvalidTokens(SwiftSyntaxLexer, extRegexCode, "swift-ext-regex-escapes")
        assertEquals(SyntaxTokenKind.String, extTokens.first { it.slice(extRegexCode) == "#/a\\/#b/#" }.kind)
        assertEquals(SyntaxTokenKind.String, extTokens.first { it.slice(extRegexCode) == "ok" }.kind)
        assertEquals(SyntaxTokenKind.String, extTokens.first { it.slice(extRegexCode) == "#/a\\\\/#" }.kind)
        assertEquals(SyntaxTokenKind.Number, extTokens.first { it.slice(extRegexCode) == "1" }.kind)
        assertTrue(extTokens.any { it.slice(extRegexCode).contains("# comment /#") && it.kind == SyntaxTokenKind.String })
        assertEquals(SyntaxTokenKind.Constant, extTokens.first { it.slice(extRegexCode) == "true" }.kind)

        val bareEdgeCode = """
            let r = a!/b!/2
            let r1 = xs.reduce(64, /); let r2 = ys.reduce(64, /)
            let ops: [(Int, Int) -> Int] = [(+), (/), (/)]
            let trailingWs = a / b / c
            let prefixBang = !/ok/.isEmpty
            let trailSpace = /abc /
        """.trimIndent()
        val bareTokens = assertValidSnippetHasNoInvalidTokens(SwiftSyntaxLexer, bareEdgeCode, "swift-bare-regex-se0354")
        val line1 = bareEdgeCode.indexOf("let r =")
        assertEquals(SyntaxTokenKind.Operator, bareTokens.first { it.slice(bareEdgeCode) == "/" && it.startIndex > line1 }.kind)
        val line2 = bareEdgeCode.indexOf("let r1 =")
        assertEquals(SyntaxTokenKind.Operator, bareTokens.first { it.slice(bareEdgeCode) == "/" && it.startIndex > line2 }.kind)
        assertEquals(SyntaxTokenKind.Keyword, bareTokens.first { it.slice(bareEdgeCode) == "let" && it.startIndex > line2 + 10 }.kind)
        val line3 = bareEdgeCode.indexOf("let ops:")
        assertEquals(SyntaxTokenKind.Operator, bareTokens.first { it.slice(bareEdgeCode) == "/" && it.startIndex > line3 }.kind)
        assertEquals(SyntaxTokenKind.String, bareTokens.first { it.slice(bareEdgeCode) == "/ok/" }.kind)
        val trailSpacePos = bareEdgeCode.indexOf("let trailSpace =")
        assertEquals(SyntaxTokenKind.Operator, bareTokens.first { it.slice(bareEdgeCode) == "/" && it.startIndex > trailSpacePos }.kind)

        val unclosedInterpCode = "foo(\"unclosed \\(x\n) + \"real string\"\n\"unclosed2 \\(y\n" +
            "a".repeat(600) + "\nlet after = 1"
        val interpTokens = assertLosslessInvariants(SwiftSyntaxLexer, unclosedInterpCode, "swift-unclosed-interp-nextline")
        assertEquals(SyntaxTokenKind.Operator, interpTokens.first { it.slice(unclosedInterpCode) == "+" }.kind)
        assertEquals(SyntaxTokenKind.String, interpTokens.first { it.slice(unclosedInterpCode) == "real string" }.kind)
        assertEquals(SyntaxTokenKind.Keyword, interpTokens.first { it.slice(unclosedInterpCode) == "let" }.kind)
        assertEquals(SyntaxTokenKind.Number, interpTokens.last { it.slice(unclosedInterpCode) == "1" }.kind)
    }

    @Test
    fun distinguishesContextualKeywordsFromShadowedIdentifiers() {
        val code = """
            let actor = 1
            let async = "no"
            let await = true
            let some = 2
            let any = 3
            let package = 4
            let macro = 5
            let get = 6
            let set = 7
            let consume = 8
            let copy = 9
            func f() async {
                let x = await g()
                let y = consume x
                let z: some Equatable = copy y
                _ = obj.default
                _ = Type.self
            }
            private(set) var prop: Int = 0
            func pack<each T>(_ item: repeat each T) {}
        """.trimIndent()

        val tokens = assertValidSnippetHasNoInvalidTokens(SwiftSyntaxLexer, code, "swift-contextual")
        assertEquals(SyntaxTokenKind.Plain, tokens.first { it.slice(code) == "actor" }.kind)
        assertEquals(SyntaxTokenKind.Plain, tokens.first { it.slice(code) == "async" }.kind)
        assertEquals(SyntaxTokenKind.Plain, tokens.first { it.slice(code) == "await" }.kind)
        assertEquals(SyntaxTokenKind.Plain, tokens.first { it.slice(code) == "some" }.kind)
        assertEquals(SyntaxTokenKind.Plain, tokens.first { it.slice(code) == "any" }.kind)
        assertEquals(SyntaxTokenKind.Plain, tokens.first { it.slice(code) == "package" }.kind)
        assertEquals(SyntaxTokenKind.Plain, tokens.first { it.slice(code) == "macro" }.kind)
        assertEquals(SyntaxTokenKind.Plain, tokens.first { it.slice(code) == "get" }.kind)
        assertEquals(SyntaxTokenKind.Plain, tokens.first { it.slice(code) == "set" }.kind)
        assertEquals(SyntaxTokenKind.Plain, tokens.first { it.slice(code) == "consume" }.kind)
        assertEquals(SyntaxTokenKind.Plain, tokens.first { it.slice(code) == "copy" }.kind)

        val fnStart = code.indexOf("func f()")
        assertEquals(SyntaxTokenKind.Keyword, tokens.first { it.slice(code) == "async" && it.startIndex > fnStart }.kind)
        assertEquals(SyntaxTokenKind.Keyword, tokens.first { it.slice(code) == "await" && it.startIndex > fnStart }.kind)
        assertEquals(SyntaxTokenKind.Keyword, tokens.first { it.slice(code) == "consume" && it.startIndex > fnStart }.kind)
        assertEquals(SyntaxTokenKind.Keyword, tokens.first { it.slice(code) == "some" && it.startIndex > fnStart }.kind)
        assertEquals(SyntaxTokenKind.Keyword, tokens.first { it.slice(code) == "copy" && it.startIndex > fnStart }.kind)
        assertEquals(SyntaxTokenKind.Property, tokens.first { it.slice(code) == "default" }.kind)
        assertEquals(SyntaxTokenKind.Keyword, tokens.first { it.slice(code) == "self" }.kind)
        assertEquals(SyntaxTokenKind.Keyword, tokens.first { it.slice(code) == "set" && it.startIndex > fnStart }.kind)
        assertEquals(SyntaxTokenKind.Keyword, tokens.first { it.slice(code) == "each" && it.startIndex > fnStart }.kind)
    }

    @Test
    fun recoversFromUnterminatedStringsCommentsAndHandlesBomCrlfUnicodeAndSurrogates() {
        val loneHigh = 0xD800.toChar()
        val loneLow = 0xDC00.toChar()
        val recovery = "\uFEFFlet s = \"unclosed \\(x\r\nlet next = 42\rlet café🎉 = \"hi $loneHigh$loneLow\"\n/* /* unclosed"
        val tokens = assertLosslessInvariants(SwiftSyntaxLexer, recovery, "swift-recovery-unicode")
        assertEquals(SyntaxTokenKind.Keyword, tokens.first { it.slice(recovery) == "let" && it.startIndex > recovery.indexOf("42") - 15 }.kind)
        assertEquals(SyntaxTokenKind.Number, tokens.first { it.slice(recovery) == "42" }.kind)
        assertEquals(SyntaxTokenKind.Comment, tokens.last().kind)
    }

    @Test
    fun prefixTruncationFuzzAndLinearPerformance() {
        val sample = """
            @MainActor
            actor Box<T: Sendable> {
                let raw = #"a \#(1 + 2) \#n"#
                let re = /[a/b]+/
                /* outer /* inner */ end */
            }
        """.trimIndent()
        assertPrefixTruncationSafety(SwiftSyntaxLexer, sample)
        assertMalformedAndFuzzSafety(SwiftSyntaxLexer, seed = 0x53574946L, iterations = 60)

        val unclosedStrings = "let s = \"unclosed \\(x\n".repeat(1_500)
        val unclosedExtStrings = "let s = ###\"unclosed \\###(x\n".repeat(1_000)
        val unclosedNestedComments = "/* ".repeat(5_000) + "body"
        val unclosedInterps = "\"\\(".repeat(500) + "x"
        val pathologicalRegex1 = "= " + "/ [ / ] ".repeat(2_000)
        val pathologicalRegex2 = "= " + "/ [ ".repeat(2_000)
        val pathologicalRegexSingleClose = "/[".repeat(5_000) + "]"
        val unclosedExtRegex = "###/".repeat(1_500) + "abc"
        val repeatedDiv = "let x = a" + " / b".repeat(4_000)

        assertLinearPerformance(
            lexer = SwiftSyntaxLexer,
            pathologicalInputs = listOf(
                "unclosed-strings" to unclosedStrings,
                "unclosed-ext-strings" to unclosedExtStrings,
                "unclosed-nested-comments" to unclosedNestedComments,
                "unclosed-interps" to unclosedInterps,
                "pathological-regex-brackets" to pathologicalRegex1,
                "pathological-regex-unclosed-brackets" to pathologicalRegex2,
                "pathological-regex-single-close-bracket" to pathologicalRegexSingleClose,
                "unclosed-ext-regex" to unclosedExtRegex,
                "repeated-division" to repeatedDiv,
            ),
        )
    }

    @Test
    fun matchesDualOracleFixture() {
        assertMatchesOracleFixture(SwiftOracleFixtures.actorsRegexStringsAndMacros)
    }

    @Test
    fun coloursProtocolAccessorRequirementsAsKeywords() {
        val code = "protocol Shape {\n    var area: Double { get }\n    var name: String { get set }\n}\n"
        val tokens = assertValidSnippetHasNoInvalidTokens(SwiftSyntaxLexer, code, "swift-protocol-accessors")
        assertEquals(2, tokens.count { it.slice(code) == "get" && it.kind == SyntaxTokenKind.Keyword })
        assertEquals(1, tokens.count { it.slice(code) == "set" && it.kind == SyntaxTokenKind.Keyword })
    }

    @Test
    fun coloursEveryFormOfAccessorRequirement() {
        val declarations = listOf(
            "var a: Int { get }",
            "var a: [String: (Int) -> Int]? { get set }",
            "var a: Int { get async throws }",
            "var a: Int { get async }",
            "var a: Int { mutating get }",
            "var a: Int { get nonmutating set }",
            "static var a: Int {\n        get\n        set\n    }",
            "subscript(i: Int) -> Int { get set }",
        )
        val words = setOf("get", "set", "async", "throws", "mutating", "nonmutating")
        for (declaration in declarations) {
            val code = "protocol P {\n    var first: Int { get }\n    $declaration\n}\n"
            val tokens = assertValidSnippetHasNoInvalidTokens(SwiftSyntaxLexer, code, "swift-accessor-forms")
            for (token in tokens.filter { it.slice(code) in words }) {
                assertEquals(SyntaxTokenKind.Keyword, token.kind, "${token.slice(code)} in $declaration")
            }
        }
    }

    @Test
    fun keepsVariablesNamedGetPlain() {
        val snippets = listOf(
            "let values = [1].map { get }",
            "var values: [Int] = [1].map { get }",
            "var values: [Int]\nitems.forEach { get }",
            "func f() -> Int { get }",
            "run(1, { get })",
            "if ready { get }",
            "while ready { get }",
            "do { get }",
        )
        for (snippet in snippets) {
            val code = "let get = 1\n$snippet\n"
            val tokens = assertValidSnippetHasNoInvalidTokens(SwiftSyntaxLexer, code, "swift-get-variable")
            assertEquals(SyntaxTokenKind.Plain, tokens.last { it.slice(code) == "get" }.kind, snippet)
        }
    }

    @Test
    fun coloursNamesOfClassMembers() {
        val code = """
            final class Theme {
                class var accent: Color { .blue }
                class func make() -> Theme { Theme() }
            }
        """.trimIndent()
        val tokens = assertValidSnippetHasNoInvalidTokens(SwiftSyntaxLexer, code, "swift-class-members")
        assertEquals(SyntaxTokenKind.Type, tokens.first { it.slice(code) == "Theme" }.kind)
        assertEquals(SyntaxTokenKind.Plain, tokens.first { it.slice(code) == "accent" }.kind)
        assertEquals(SyntaxTokenKind.Function, tokens.first { it.slice(code) == "make" }.kind)
    }

    @Test
    fun coloursWeakAndUnownedInACaptureList() {
        val code = """
            loader.load { [weak self, unowned store] result in
                self?.show(result, from: store)
            }
        """.trimIndent()
        val tokens = assertValidSnippetHasNoInvalidTokens(SwiftSyntaxLexer, code, "swift-capture-list")
        for (name in listOf("weak", "unowned")) {
            assertEquals(SyntaxTokenKind.Keyword, tokens.first { it.slice(code) == name }.kind, name)
        }
    }

    @Test
    fun readsWeakAsALabelInAParameterList() {
        val code = """
            func configure(_ count: Int, weak value: AnyObject, unowned other: AnyObject) {}
            let load = { [count = max(1, 2), weak view] in view?.show(count) }
        """.trimIndent()
        val tokens = assertValidSnippetHasNoInvalidTokens(SwiftSyntaxLexer, code, "swift-weak-label")
        val kinds = tokens.filter { it.slice(code) == "weak" || it.slice(code) == "unowned" }.map { it.kind }
        assertEquals(listOf(SyntaxTokenKind.Plain, SyntaxTokenKind.Plain, SyntaxTokenKind.Keyword), kinds)
    }

    @Test
    fun coloursIndirectBeforeAnEnumCase() {
        val code = """
            enum Expr {
                case number(Int)
                indirect case add(Expr, Expr)
            }
        """.trimIndent()
        val tokens = assertValidSnippetHasNoInvalidTokens(SwiftSyntaxLexer, code, "swift-indirect-case")
        assertEquals(SyntaxTokenKind.Keyword, tokens.first { it.slice(code) == "indirect" }.kind)
    }

    @Test
    fun coloursAMethodWithTheNameOpen() {
        val code = """
            open class Door {
                open(set) var isOpen = false
                func open() { isOpen = true }
                func toggle() { open() }
            }
        """.trimIndent()
        val tokens = assertValidSnippetHasNoInvalidTokens(SwiftSyntaxLexer, code, "swift-open-method")
        val kinds = tokens.filter { it.slice(code) == "open" }.map { it.kind }
        assertEquals(
            listOf(SyntaxTokenKind.Keyword, SyntaxTokenKind.Keyword, SyntaxTokenKind.Function, SyntaxTokenKind.Function),
            kinds,
        )
    }
}
