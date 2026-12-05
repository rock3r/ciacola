package dev.sebastiano.ciacola.studio.warmup

import dev.bnorm.storyboard.easel.Animatic
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.document.DeckDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class PresentationWarmUpKeysTest {
    private val document: DeckDocument = createLoadedTestDeckStore().document
    private val themeName: String = document.defaultTheme ?: document.themes.keys.first()
    private val sceneCount = document.slides.count { !it.skipped }

    private fun keys(doc: DeckDocument, theme: String? = themeName): List<Any?> {
        val key = presentationWarmUpSceneKey(doc, theme)
        return (0 until sceneCount).map(key)
    }

    @Test
    fun `the same document gives the same keys`() {
        assertEquals(keys(document), keys(document.copy()))
    }

    @Test
    fun `editing the active theme changes every key, so the whole deck is warmed again`() {
        val edited = document.copy(
            themes = document.themes.mapValues { (name, spec) ->
                if (name == themeName) spec.copy(colors = spec.colors + ("background" to "#184E68")) else spec
            },
        )
        val before = keys(document)
        val after = keys(edited)
        assertTrue(before.indices.all { before[it] != after[it] }, "every scene key changes after a theme edit")

        val controller = PresentationWarmUpController()
        val plan = { doc: DeckDocument ->
            PresentationWarmUpPlanner.plan(states(), sceneKey = presentationWarmUpSceneKey(doc, themeName))
        }
        val first = plan(document)
        controller.schedule(first)
        first.forEach { controller.completeUnit(it, 1L) }
        assertEquals(first.size, controller.schedule(plan(edited)).queued, "a theme edit re-warms every unit")
    }

    @Test
    fun `editing another theme changes no key`() {
        val other = document.themes.keys.firstOrNull { it != themeName } ?: return
        val edited = document.copy(
            themes = document.themes.mapValues { (name, spec) ->
                if (name == other) spec.copy(colors = spec.colors + ("background" to "#184E68")) else spec
            },
        )
        assertEquals(keys(document), keys(edited))
    }

    @Test
    fun `switching theme changes every key`() {
        val other = document.themes.keys.firstOrNull { it != themeName } ?: return
        val before = keys(document)
        val after = keys(document, other)
        assertTrue(before.indices.all { before[it] != after[it] })
    }

    @Test
    fun `editing one slide changes only that slide's key`() {
        val visible = document.slides.filterNot { it.skipped }
        val target = visible[1]
        val edited = document.copy(
            slides = document.slides.map { if (it.id == target.id) it.copy(title = "${it.title} edited") else it },
        )
        val before = keys(document)
        val after = keys(edited)
        val changed = before.indices.filter { before[it] != after[it] }
        assertEquals(listOf(1), changed)
    }

    @Test
    fun `points stop before the next point once a hold starts, and go on from there`() = runBlocking {
        val seeks = mutableListOf<Float>()
        var frames = 0
        var allowed = 2
        val fractions = listOf(0f, 0.25f, 0.5f, 0.75f)
        val stoppedAt = drawWarmUpPoints(
            fractions = fractions,
            framesPerPoint = 2,
            canContinue = { allowed-- > 0 },
            seek = { seeks += it },
            awaitFrame = { frames++ },
        )
        assertEquals(2, stoppedAt, "the hold stops the unit before its third point")
        assertEquals(listOf(0f, 0.25f), seeks, "only the points before the hold are drawn")
        assertEquals(4, frames)

        seeks.clear()
        val finishedAt = drawWarmUpPoints(
            fractions = fractions,
            framesPerPoint = 1,
            canContinue = { true },
            seek = { seeks += it },
            awaitFrame = {},
            firstPoint = stoppedAt,
        )
        assertEquals(fractions.size, finishedAt)
        assertEquals(listOf(0.5f, 0.75f), seeks, "the unit goes on from where the hold stopped it")
    }

    @Test
    fun `input activity holds while a button is down and for the settle time after any input`() {
        val settle = 400_000_000L
        val activity = InputActivity(settleNanos = settle)
        assertFalse(activity.isActive(1_000_000_000L), "no input yet")

        activity.onInput(1_000_000_000L)
        assertTrue(activity.isActive(1_000_000_000L + settle - 1))
        assertFalse(activity.isActive(1_000_000_000L + settle))

        activity.onButtonPressed(2_000_000_000L)
        assertTrue(activity.isActive(2_000_000_000L + 10 * settle), "a held button keeps the hold")
        activity.onButtonReleased(9_000_000_000L)
        assertTrue(activity.isActive(9_000_000_000L + settle - 1))
        assertFalse(activity.isActive(9_000_000_000L + settle))
    }

    private fun states(): List<Animatic.StateDescriptor> =
        (0 until sceneCount).map { Animatic.StateDescriptor(it, it, 0, isBoundaryStart = false, isBoundaryEnd = false) }

    @Test
    fun `keys differ between scenes`() {
        val all = keys(document)
        assertNotEquals(all[0], all[1])
    }
}
