package dev.sebastiano.ciacola.presenter

import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PresentScreenPlannerTest {

    private fun screen(id: String, x: Int, isPrimary: Boolean = false, isBuiltIn: Boolean? = null) =
        DisplayScreenInfo(
            id = id,
            label = id,
            bounds = Rectangle(x, 0, 1920, 1080),
            isPrimary = isPrimary,
            isBuiltIn = isBuiltIn,
        )

    private val laptop = screen("laptop", 0, isPrimary = true, isBuiltIn = true)
    private val projector = screen("projector", 1920, isBuiltIn = false)
    private val monitorA = screen("monitor-a", 0, isPrimary = true)
    private val monitorB = screen("monitor-b", 1920)

    @Test
    fun noScreensGivesNoPlan() {
        assertNull(PresentScreenPlanner.plan(emptyList()))
    }

    @Test
    fun oneScreenShowsOnlyTheSlides() {
        val plan = PresentScreenPlanner.plan(listOf(laptop))!!

        assertEquals(laptop, plan.slides)
        assertNull(plan.presenter)
    }

    @Test
    fun oneScreenIgnoresARememberedChoice() {
        val plan = PresentScreenPlanner.plan(listOf(laptop), rememberedSlidesScreenId = "projector")!!

        assertEquals(laptop, plan.slides)
        assertNull(plan.presenter)
    }

    @Test
    fun laptopPlusExternalPutsSlidesOnTheExternalAndPresenterOnTheLaptop() {
        val plan = PresentScreenPlanner.plan(listOf(laptop, projector))!!

        assertEquals(projector, plan.slides)
        assertEquals(laptop, plan.presenter)
    }

    @Test
    fun laptopPlusExternalDoesNotDependOnScreenOrder() {
        val plan = PresentScreenPlanner.plan(listOf(projector, laptop))!!

        assertEquals(projector, plan.slides)
        assertEquals(laptop, plan.presenter)
    }

    @Test
    fun builtInScreenKeepsThePresenterEvenWhenTheExternalIsPrimary() {
        val laptopSecondary = laptop.copy(isPrimary = false)
        val projectorPrimary = projector.copy(isPrimary = true)

        val plan = PresentScreenPlanner.plan(listOf(projectorPrimary, laptopSecondary))!!

        assertEquals(projectorPrimary, plan.slides)
        assertEquals(laptopSecondary, plan.presenter)
    }

    @Test
    fun unknownBuiltInScreenFallsBackToThePrimaryForThePresenter() {
        val plan = PresentScreenPlanner.plan(listOf(monitorB, monitorA))!!

        assertEquals(monitorB, plan.slides)
        assertEquals(monitorA, plan.presenter)
    }

    @Test
    fun twoExternalsPutSlidesOnTheNonPrimaryScreen() {
        val externalA = monitorA.copy(isBuiltIn = false)
        val externalB = monitorB.copy(isBuiltIn = false)

        val plan = PresentScreenPlanner.plan(listOf(externalA, externalB))!!

        assertEquals(externalB, plan.slides)
        assertEquals(externalA, plan.presenter)
    }

    @Test
    fun rememberedChoiceWinsForTheSameScreens() {
        val memory = InMemoryPresentScreenMemory()
        val screens = listOf(laptop, projector)
        memory.rememberSlidesScreen(PresentScreenPlanner.layoutKey(screens), laptop.id)

        val plan = PresentScreenPlanner.plan(screens, memory)!!

        assertEquals(laptop, plan.slides)
        assertEquals(projector, plan.presenter)
    }

    @Test
    fun rememberedChoiceDoesNotApplyAfterTheScreensChange() {
        val memory = InMemoryPresentScreenMemory()
        memory.rememberSlidesScreen(PresentScreenPlanner.layoutKey(listOf(laptop, projector)), laptop.id)
        val otherVenue = screen("venue-projector", 1920, isBuiltIn = false)

        val plan = PresentScreenPlanner.plan(listOf(laptop, otherVenue), memory)!!

        assertEquals(otherVenue, plan.slides)
        assertEquals(laptop, plan.presenter)
    }

    @Test
    fun rememberedChoiceComesBackWhenTheSameScreensReconnect() {
        val memory = InMemoryPresentScreenMemory()
        val venue = listOf(laptop, projector)
        memory.rememberSlidesScreen(PresentScreenPlanner.layoutKey(venue), laptop.id)

        assertEquals(laptop, PresentScreenPlanner.plan(listOf(laptop), memory)!!.slides)
        // Reconnected in a different order: the same set of screens.
        assertEquals(laptop, PresentScreenPlanner.plan(listOf(projector, laptop), memory)!!.slides)
    }

    @Test
    fun rememberedScreenThatIsGoneFallsBackToTheDefault() {
        val plan = PresentScreenPlanner.plan(listOf(laptop, projector), rememberedSlidesScreenId = "unplugged")!!

        assertEquals(projector, plan.slides)
        assertEquals(laptop, plan.presenter)
    }

    @Test
    fun threeScreensPutThePresenterOnTheBuiltInScreen() {
        val second = screen("second", 3840, isBuiltIn = false)

        val plan = PresentScreenPlanner.plan(listOf(laptop, projector, second))!!

        assertEquals(projector, plan.slides)
        assertEquals(laptop, plan.presenter)
    }

    @Test
    fun layoutKeyIgnoresScreenOrder() {
        assertEquals(
            PresentScreenPlanner.layoutKey(listOf(laptop, projector)),
            PresentScreenPlanner.layoutKey(listOf(projector, laptop)),
        )
    }

    @Test
    fun rememberedPresenterScreenWinsForTheSameScreens() {
        val second = screen("second", 3840, isBuiltIn = false)
        val screens = listOf(laptop, projector, second)
        val memory = InMemoryPresentScreenMemory()
        memory.rememberPresenterScreen(PresentScreenPlanner.layoutKey(screens), second.id)

        val plan = PresentScreenPlanner.plan(screens, memory)!!

        assertEquals(projector, plan.slides)
        assertEquals(second, plan.presenter)
    }

    @Test
    fun rememberedPresenterScreenThatShowsTheSlidesFallsBackToTheDefault() {
        val plan = PresentScreenPlanner.plan(
            listOf(laptop, projector),
            rememberedSlidesScreenId = projector.id,
            rememberedPresenterScreenId = projector.id,
        )!!

        assertEquals(projector, plan.slides)
        assertEquals(laptop, plan.presenter)
    }

    @Test
    fun rememberedPresenterScreenThatIsGoneFallsBackToTheDefault() {
        val plan = PresentScreenPlanner.plan(listOf(laptop, projector), rememberedPresenterScreenId = "unplugged")!!

        assertEquals(projector, plan.slides)
        assertEquals(laptop, plan.presenter)
    }

    @Test
    fun rememberedPresenterScreenDoesNotApplyAfterTheScreensChange() {
        val second = screen("second", 3840, isBuiltIn = false)
        val memory = InMemoryPresentScreenMemory()
        memory.rememberPresenterScreen(PresentScreenPlanner.layoutKey(listOf(laptop, projector, second)), second.id)
        val otherVenue = screen("venue-projector", 1920, isBuiltIn = false)

        val plan = PresentScreenPlanner.plan(listOf(laptop, otherVenue, second), memory)!!

        assertEquals(laptop, plan.presenter)
    }
}
