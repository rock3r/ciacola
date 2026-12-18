package dev.sebastiano.ciacola.document

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SkslMetalReservedNamesTest {

    private fun found(sksl: String) = SkslMetalReservedNames.findDeclared(sksl).map { Triple(it.word, it.line, it.kind) }

    @Test
    fun flagsALocalVariable() {
        val sksl = """
            half4 main(float2 p) {
                float thread = p.x;
                return half4(thread);
            }
        """.trimIndent()
        assertEquals(listOf(Triple("thread", 2, SkslDeclarationKind.LocalVariable)), found(sksl))
    }

    @Test
    fun flagsAParameter() {
        val sksl = "float stripe(float device, float w) { return device * w; }\nhalf4 main(float2 p) { return half4(stripe(p.x, 2.0)); }"
        assertEquals(listOf(Triple("device", 1, SkslDeclarationKind.Parameter)), found(sksl))
    }

    @Test
    fun flagsAStructFieldIncludingADeclaratorList() {
        val sksl = """
            struct Ray {
                float2 origin;
                float constant, and;
            };
            half4 main(float2 p) { Ray r; r.origin = p; return half4(r.origin, 0, 1); }
        """.trimIndent()
        assertEquals(
            listOf(
                Triple("constant", 3, SkslDeclarationKind.StructField),
                Triple("and", 3, SkslDeclarationKind.StructField),
            ),
            found(sksl),
        )
    }

    @Test
    fun flagsLocalsInADeclaratorListAndALoopAndAnArray() {
        val sksl = """
            half4 main(float2 p) {
                float a = max(p.x, p.y), kernel = 1.0;
                for (int new = 0; new < 2; new++) { a += 1.0; }
                float NAN[2];
                float[2] or;
                return half4(a);
            }
        """.trimIndent()
        assertEquals(
            listOf(
                Triple("kernel", 2, SkslDeclarationKind.LocalVariable),
                Triple("new", 3, SkslDeclarationKind.LocalVariable),
                Triple("NAN", 4, SkslDeclarationKind.LocalVariable),
                Triple("or", 5, SkslDeclarationKind.LocalVariable),
            ),
            found(sksl),
        )
    }

    @Test
    fun ignoresCommentsAndStringLikeText() {
        val sksl = """
            // thread: the old name of this value
            /* device
               constant */
            #define thread 1
            half4 main(float2 p) {
                float x = p.x; // float thread = 1.0;
                /* float device = 2.0; */
                return half4(x);
            }
            const float label = "float thread = 1.0;";
        """.trimIndent()
        assertEquals(emptyList(), found(sksl))
    }

    @Test
    fun ignoresLongerNamesThatContainAReservedWord() {
        val sksl = """
            struct S { float threads; float deviceColor; };
            float myThread(float constantValue) { float threadgroups = constantValue; return threadgroups; }
            half4 main(float2 p) { float Thread = myThread(p.x); return half4(Thread); }
        """.trimIndent()
        assertEquals(emptyList(), found(sksl))
    }

    @Test
    fun ignoresNamesThatSkiaRenamesBeforeMetal() {
        // Skia renames functions, globals, uniforms and struct types, so these compile on Metal.
        val sksl = """
            uniform float thread;
            const float device = 0.5;
            struct constant { float x; };
            float kernel(float x) { return x * device; }
            half4 main(float2 p) { return half4(kernel(p.x) + thread); }
        """.trimIndent()
        assertEquals(emptyList(), found(sksl))
    }

    @Test
    fun ignoresUsesThatAreNotDeclarations() {
        // Not valid SkSL, but a use of a word must never count as a declaration.
        val sksl = "half4 main(float2 p) { float x = 1.0; x = thread; return half4(thread, x); }"
        assertEquals(emptyList(), found(sksl))
    }

    @Test
    fun deckCheckWarnsOnTheSpecimenNodeAndNamesTheWord() {
        val specimens = deckSpecimens {
            specimen("user.glow", label = "Glow") {
                sksl("half4 main(float2 p) {\n  float thread = p.x;\n  return half4(thread);\n}")
                content { Box(Modifier.fillMaxSize()) }
            }
            specimen("user.clean", label = "Clean") {
                sksl("half4 main(float2 p) { float threads = p.x; return half4(threads); }")
                content { Box(Modifier.fillMaxSize()) }
            }
        }
        val document = DeckDocument(
            id = "metal-words",
            title = "Metal words",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    nodes = listOf(
                        NodeSpec(id = "glow", frame = FrameSpec(0.0, 0.0, 400.0, 240.0), specimen = SpecimenPayload("user.glow")),
                        NodeSpec(id = "clean", frame = FrameSpec(400.0, 0.0, 400.0, 240.0), specimen = SpecimenPayload("user.clean")),
                    ),
                ),
            ),
        )

        val issues = DeckDocumentCodec.validate(document, specimens).filter { it.code == DeckShaderValidation.METAL_RESERVED_NAME }

        assertEquals(1, issues.size, "Expected one warning, got $issues")
        val issue = issues.single()
        assertEquals(IssueSeverity.LintWarning, issue.severity)
        assertEquals("s1/glow", issue.address)
        assertTrue("'thread'" in issue.message && "line 2" in issue.message && "'threadValue'" in issue.message, issue.message)
        assertFalse("p.x" in issue.message, "The message must not quote shader source: ${issue.message}")
    }
}
