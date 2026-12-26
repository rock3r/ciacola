package dev.sebastiano.ciacola.document

/**
 * What the enter, exit and emphasis builds of a loupe can do. They move only its lens and never the slide
 * content that the loupe wraps, so most effects have nothing to work on: a lens can fade, and a glass lens can
 * also rise out of the slide and sink back.
 */
object LoupeBuilds {
    private const val DISSOLVE: String = "dissolve"

    /** The emphasis effects that change what a loupe draws. The others only move, turn, scale or tint a node. */
    val EMPHASIS_EFFECTS: Set<String> = setOf(EmphasisPresetDeclarations.BLUR_FOCUS)

    /**
     * Whether a loupe really plays [effectId], so that Studio offers it. [isGlass] is the mode of the loupe
     * while the build plays ([isGlassDuring]). A deck can use other effects: the lens then fades.
     */
    fun plays(effectId: String, isGlass: Boolean): Boolean =
        effectId == DISSOLVE || effectId in EMPHASIS_EFFECTS || (isGlass && effectId in LoupeGlass.GLASS_EFFECTS)

    /**
     * Whether [node] is drawn as a glass loupe while the builds of [beat] play. A change of the mode shows only
     * when its beat has ended, so the beat before decides. On beat 0 the changes are the resting state of the slide.
     */
    fun isGlassDuring(node: NodeSpec, beat: Int): Boolean {
        // A change that does not decode is a load error with its own message.
        val shown = runCatching { JsonMergePatch.resolveNodeAtBeat(node, (beat - 1).coerceAtLeast(0)) }.getOrDefault(node)
        return shown.loupe?.isGlass == true
    }
}
