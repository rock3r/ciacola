package dev.sebastiano.ciacola.core.fonts.pairing

import dev.sebastiano.ciacola.core.fonts.FontSubStyle
import kotlin.math.abs
import kotlin.math.roundToInt

/** Writes short, slide-focused reasons for a suggested font. At most [MAX_REASONS] per choice. */
internal object PairingRationale {
    private const val MAX_REASONS = 3

    fun forChoice(
        role: FontRole,
        font: PairingCandidate,
        kit: Map<FontRole, PairingCandidate>,
        register: PairingRegister,
    ): List<String> {
        val reasons = ArrayList<String>()
        harmonyReason(role, font, kit)?.let(reasons::add)
        contrastReason(role, font, kit)?.let(reasons::add)
        when (role) {
            FontRole.Display -> Unit
            FontRole.Body -> reasons += "Open lowercase and real italics stay readable from the back of the room."
            FontRole.Code -> reasons += "Monospaced in ${font.weightCount} weights, so code lines up on screen."
        }
        if (font.isVariable) reasons += "Variable font: every weight comes from one file."
        when {
            register == PairingRegister.Familiar && font.overuse >= 0.5f -> reasons += "A familiar face that audiences read without effort."
            register != PairingRegister.Familiar && font.overuse < 0.5f -> reasons += "Seen less often than the usual defaults."
        }
        return reasons.take(MAX_REASONS)
    }

    private fun harmonyReason(role: FontRole, font: PairingCandidate, kit: Map<FontRole, PairingCandidate>): String? {
        val own = font.metrics.xHeightRatio ?: return null
        val closest = kit.entries
            .filter { it.key != role && it.value.key != font.key }
            .mapNotNull { (otherRole, other) -> other.metrics.xHeightRatio?.let { Triple(otherRole, other, abs(it - own)) } }
            .minByOrNull { it.third }
            ?: return null
        val (otherRole, other, difference) = closest
        if (difference > 0.04f) return null
        val percent = (difference / own * 100f).roundToInt()
        val match = if (percent == 0) "matches" else "is within $percent% of"
        return "Its x-height $match ${other.family} (${otherRole.label}), so mixed sizes sit well together."
    }

    private fun contrastReason(role: FontRole, font: PairingCandidate, kit: Map<FontRole, PairingCandidate>): String? {
        val partnerRole = when (role) {
            FontRole.Display -> FontRole.Body
            FontRole.Body -> FontRole.Display
            FontRole.Code -> return null
        }
        val partner = kit[partnerRole] ?: return null
        if (partner.key == font.key) return "Same family as the ${partnerRole.label}: one voice, two jobs."
        val ownStyle = font.metrics.subStyle
        val partnerStyle = partner.metrics.subStyle
        if (ownStyle != null && partnerStyle != null && ownStyle != partnerStyle) {
            return "A ${ownStyle.label} ${role.label} against a ${partnerStyle.label} ${partnerRole.label} gives clear contrast."
        }
        return if (FontPairingEngine.styleDistance(font, partner) >= 0.3f) {
            "Different width and stroke from ${partner.family} keep titles and text apart."
        } else {
            null
        }
    }

    private val FontRole.label: String
        get() = name.lowercase()

    private val FontSubStyle.label: String
        get() = when (this) {
            FontSubStyle.Sans -> "sans-serif"
            FontSubStyle.Serif -> "serif"
            FontSubStyle.Slab -> "slab-serif"
            FontSubStyle.Mono -> "monospaced"
            FontSubStyle.Script -> "script"
            FontSubStyle.Decorative -> "decorative"
            FontSubStyle.Symbol -> "symbol"
        }
}
