package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CurvePresetCatalogTest {

    @Test
    fun everyBezierPresetHasExactlyOneEntry() {
        val ids = CurvePresetCatalog.entries.map { it.id }
        assertEquals(ids.size, ids.toSet().size, "Duplicate catalog ids")
        val bezierIds = ids.filter { it != CurvePresetCatalog.SPRING_ID }.toSet()
        assertEquals(CurveEvaluator.PRESET_BEZIERS.keys, bezierIds)
    }

    @Test
    fun namesAreUniqueAndReadable() {
        val names = CurvePresetCatalog.entries.map { it.name }
        assertEquals(names.size, names.toSet().size, "Duplicate catalog names")
        for (name in names) {
            assertTrue(!name.contains('.') && !name.contains("keynote"), "Raw id in name: $name")
        }
    }

    @Test
    fun everyCurveAnEffectCanDefaultToIsListed() {
        val defaults = buildList {
            for (decl in BuildEffectRegistry.Standard.all + MotionPresetDeclarations.all) {
                decl.defaultCurve?.let(::add)
                val enter = Build.Enter(beat = 1, effect = decl.id)
                val exit = Build.Exit(beat = 1, effect = decl.id)
                add(SegmentPlanner.defaultBuildEffectDisplayCurve(decl.id, enter))
                add(SegmentPlanner.defaultBuildEffectDisplayCurve(decl.id, exit))
            }
            for (type in TransitionType.entries) add(SegmentPlanner.defaultTransitionCurve(type))
            add(Curve.EaseInOut)
            add(Curve.Linear)
        }
        for (curve in defaults) {
            assertNotNull(CurvePresetCatalog.entryFor(curve), "No catalog entry for default curve $curve")
        }
    }

    @Test
    fun entryForMatchesPresetsAndSpringsButNotBeziers() {
        assertEquals("Fade and move: leave", CurvePresetCatalog.entryFor(Curve.Preset("keynote.fadeMoveExit"))?.name)
        assertEquals(CurvePresetCatalog.SPRING_ID, CurvePresetCatalog.entryFor(Curve.Spring(0.5, 900.0))?.id)
        assertNull(CurvePresetCatalog.entryFor(Curve.Bezier(0.1, 0.2, 0.3, 0.4)))
        assertEquals(CurvePresetCatalog.CUSTOM_NAME, CurvePresetCatalog.nameFor(Curve.Preset("not-a-preset")))
    }
}
