package dev.sebastiano.ciacola.presenter

/** Where the slides and the presenter view go when presenting starts. */
data class PresentScreenPlan(
    val slides: DisplayScreenInfo,
    /** The screen for the presenter view, or `null` with a single screen (only the slides show). */
    val presenter: DisplayScreenInfo?,
)

/** Remembers which screens show the slides and the presenter view, for each set of connected screens. */
interface PresentScreenMemory {
    fun slidesScreenIdFor(layoutKey: String): String?
    fun rememberSlidesScreen(layoutKey: String, screenId: String)

    fun presenterScreenIdFor(layoutKey: String): String? = null
    fun rememberPresenterScreen(layoutKey: String, screenId: String) {}
}

/** A [PresentScreenMemory] that lives only as long as the app. */
class InMemoryPresentScreenMemory(
    initial: Map<String, String> = emptyMap(),
    initialPresenter: Map<String, String> = emptyMap(),
) : PresentScreenMemory {
    private val choices = initial.toMutableMap()
    private val presenterChoices = initialPresenter.toMutableMap()

    val snapshot: Map<String, String> get() = choices.toMap()
    val presenterSnapshot: Map<String, String> get() = presenterChoices.toMap()

    override fun slidesScreenIdFor(layoutKey: String): String? = choices[layoutKey]

    override fun rememberSlidesScreen(layoutKey: String, screenId: String) {
        choices[layoutKey] = screenId
    }

    override fun presenterScreenIdFor(layoutKey: String): String? = presenterChoices[layoutKey]

    override fun rememberPresenterScreen(layoutKey: String, screenId: String) {
        presenterChoices[layoutKey] = screenId
    }
}

/**
 * Chooses the screens for presenting. It is pure: it reads only the screens it is given and the
 * remembered choice, so it can be tested with fake screen layouts.
 *
 * - One screen: the slides go full screen there, and there is no presenter view.
 * - Two or more screens: the remembered slides screen for this set of screens wins when it is
 *   still connected. Otherwise the slides go on an external screen. The remembered presenter
 *   screen wins when it is still connected and is not the slides screen. Otherwise the presenter
 *   view goes on the built-in screen. When no screen is known to be built in, the primary screen
 *   (the one with the menu bar, usually the laptop) keeps the presenter view.
 */
object PresentScreenPlanner {
    /** Identifies a set of connected screens, independent of their order. */
    fun layoutKey(screens: List<DisplayScreenInfo>): String =
        screens.map { it.id }.sorted().joinToString(separator = ",")

    fun plan(
        screens: List<DisplayScreenInfo>,
        rememberedSlidesScreenId: String? = null,
        rememberedPresenterScreenId: String? = null,
    ): PresentScreenPlan? {
        if (screens.isEmpty()) return null
        if (screens.size == 1) return PresentScreenPlan(slides = screens.single(), presenter = null)

        val slides = screens.firstOrNull { it.id == rememberedSlidesScreenId } ?: defaultSlidesScreen(screens)
        val others = screens.filter { it.id != slides.id }
        val presenter = others.firstOrNull { it.id == rememberedPresenterScreenId }
            ?: others.firstOrNull { it.isBuiltIn == true }
            ?: others.firstOrNull { it.isPrimary }
            ?: others.first()
        return PresentScreenPlan(slides = slides, presenter = presenter)
    }

    fun plan(screens: List<DisplayScreenInfo>, memory: PresentScreenMemory): PresentScreenPlan? {
        val key = layoutKey(screens)
        return plan(screens, memory.slidesScreenIdFor(key), memory.presenterScreenIdFor(key))
    }

    private fun defaultSlidesScreen(screens: List<DisplayScreenInfo>): DisplayScreenInfo {
        val externals = screens.filter { it.isBuiltIn != true }.ifEmpty { screens }
        return externals.firstOrNull { !it.isPrimary && it.isBuiltIn == false }
            ?: externals.firstOrNull { !it.isPrimary }
            ?: externals.firstOrNull { it.isBuiltIn == false }
            ?: externals.first()
    }
}
