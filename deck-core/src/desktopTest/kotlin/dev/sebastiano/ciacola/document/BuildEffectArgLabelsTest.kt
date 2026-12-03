package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The inspector shows each effect argument's label, so built-in arguments need readable ones (#301). */
class BuildEffectArgLabelsTest {

    @Test
    fun `every built-in effect argument has a sentence-case label, not its raw name`() {
        val args = BuildEffectRegistry.Standard.all.flatMap { decl -> decl.args.map { decl.id to it } }
        assertTrue(args.isNotEmpty())
        for ((effectId, spec) in args) {
            assertTrue(spec.label != spec.name, "$effectId.${spec.name} shows its raw name as the label")
            assertTrue(spec.label.first().isUpperCase(), "$effectId.${spec.name} label '${spec.label}' is not sentence case")
        }
    }

    @Test
    fun `move in and fade move label their arguments Bounce and Distance`() {
        assertEquals("Bounce", BuildEffectRegistry.Standard.find("moveIn")!!.args.single { it.name == "bounce" }.label)
        assertEquals("Distance", BuildEffectRegistry.Standard.find("fadeMove")!!.args.single { it.name == "distance" }.label)
    }
}
