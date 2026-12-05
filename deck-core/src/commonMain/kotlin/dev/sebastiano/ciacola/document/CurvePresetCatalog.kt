package dev.sebastiano.ciacola.document

/**
 * The one list of named curves that Studio offers. It covers every key of
 * [CurveEvaluator.PRESET_BEZIERS], plus the spring.
 *
 * Every preset that a deck or an effect default can name appears here once, with a name that says
 * what the curve does. Studio's curve pickers read this list, so a build that uses an
 * effect-specific curve (for example the exit curve of Fade and move) always finds its curve in the
 * picker, selected. A hand-edited bezier has no entry: pickers show it as `Custom`.
 */
object CurvePresetCatalog {
    enum class Group(val title: String) {
        General("General easing"),
        Keynote("Keynote effect curves"),
    }

    data class Entry(
        val id: String,
        val group: Group,
        val name: String,
        val description: String,
    ) {
        val curve: Curve get() = if (id == SPRING_ID) DefaultSpring else Curve.Preset(id)
    }

    /** Pseudo-id of the spring entry, which is not a bezier preset. */
    const val SPRING_ID: String = "spring"

    /** Name that pickers show for a hand-edited bezier. */
    const val CUSTOM_NAME: String = "Custom"

    val DefaultSpring: Curve.Spring = Curve.Spring(damping = 0.72, stiffness = 380.0)

    val entries: List<Entry> = listOf(
        Entry("fastOutSlowIn", Group.General, "Standard", "Quick start, long gentle stop"),
        Entry("easeInOut", Group.General, "Ease in-out", "Starts and ends gently"),
        Entry("easeOut", Group.General, "Ease out", "Starts fast, slows to a stop"),
        Entry("easeIn", Group.General, "Ease in", "Starts slowly, ends fast"),
        Entry("ease", Group.General, "Ease", "Quick start, soft stop"),
        Entry("linear", Group.General, "Linear", "Constant speed"),
        Entry(SPRING_ID, Group.General, "Spring", "Physical spring; its settle time sets the duration"),
        Entry("easeInOutCubic", Group.General, "Ease in-out, strong", "Steeper S-curve"),
        Entry("easeOutCubic", Group.General, "Ease out, strong", "Very fast start, long glide"),
        Entry("easeInCubic", Group.General, "Ease in, strong", "Very slow start, sharp finish"),
        Entry("keynote.magicMove", Group.Keynote, "Magic Move", "Keynote's Magic Move motion"),
        Entry("keynote.pop", Group.Keynote, "Pop: overshoot", "Overshoots, then settles"),
        Entry("keynote.moveInBounce", Group.Keynote, "Move in: bounce", "Overshoots the end, then settles"),
        Entry("keynote.moveIn", Group.Keynote, "Move in: glide to rest", "Fast entry that settles"),
        Entry("keynote.moveOut", Group.Keynote, "Move out: speed up", "Starts slowly and leaves fast"),
        Entry("keynote.moveOutAccel", Group.Keynote, "Move out: accelerate away", "Leaves faster and faster"),
        Entry("keynote.moveOutDecel", Group.Keynote, "Move out: smooth", "Gentle start and stop"),
        Entry("keynote.fadeMovePos", Group.Keynote, "Fade and move: arrive", "Motion as it enters"),
        Entry("keynote.fadeMoveAlpha", Group.Keynote, "Fade and move: fade", "Opacity as it fades"),
        Entry("keynote.fadeMoveExit", Group.Keynote, "Fade and move: leave", "Motion as it exits, speeding up"),
        Entry("keynote.fadeMoveInPosition", Group.Keynote, "Fade and move in: arrive", "Gentle arrival"),
        Entry("keynote.fadeMoveInAlpha", Group.Keynote, "Fade and move in: fade", "Opacity as it arrives"),
        Entry("keynote.fadeMoveOut", Group.Keynote, "Fade and move out: leave", "Speeds up as it leaves"),
        Entry("keynote.zoom", Group.Keynote, "Zoom: soft landing", "Fast start, soft landing"),
        Entry("keynote.zoomBigExit", Group.Keynote, "Zoom out: grow away", "Slow start, then grows away"),
        Entry("keynote.lineDraw", Group.Keynote, "Line draw", "Even S-curve for drawn strokes"),
        Entry("keynote.wipe", Group.Keynote, "Wipe", "Quick start, soft stop"),
        Entry("keynote.fromDarkness", Group.Keynote, "From darkness", "Quick start, soft stop"),
        Entry("keynote.push", Group.Keynote, "Push transition", "Even S-curve"),
        Entry("keynote.slide", Group.Keynote, "Slide transition", "Fast start, soft stop"),
        Entry("keynote.reveal", Group.Keynote, "Reveal transition", "Slow start, fast finish"),
        Entry("keynote.easeInOut", Group.Keynote, "Keynote ease in-out", "Keynote's ease in-out"),
        Entry("keynote.easeOut", Group.Keynote, "Keynote ease out", "Keynote's ease out"),
        Entry("keynote.easeIn", Group.Keynote, "Keynote ease in", "Keynote's ease in"),
        Entry("keynote.none", Group.Keynote, "Keynote linear", "Keynote's constant speed"),
    )

    private val byId: Map<String, Entry> = entries.associateBy { it.id }

    fun find(id: String): Entry? = byId[id]

    /** The entry for [curve]: a preset by its id, any spring as Spring, `null` for a bezier. */
    fun entryFor(curve: Curve?): Entry? = when (curve) {
        is Curve.Preset -> byId[curve.name]
        is Curve.Spring -> byId[SPRING_ID]
        is Curve.Bezier, null -> null
    }

    /** The picker name of [curve]: its entry's name, or [CUSTOM_NAME] for a bezier or unknown id. */
    fun nameFor(curve: Curve): String = entryFor(curve)?.name ?: CUSTOM_NAME
}
