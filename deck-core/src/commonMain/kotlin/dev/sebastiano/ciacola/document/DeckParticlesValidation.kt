package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.sim.SvgPolyline

/** `particles` node and `sim` build checks for [DeckDocumentCodec.validate]. */
internal object DeckParticlesValidation {
    fun validatePayload(particles: ParticlesPayload, addr: String, issues: MutableList<DocumentIssue>) {
        if (particles.maxParticles < 1) {
            issues += loadError("PARTICLES_BAD_RANGE", addr, "maxParticles must be >= 1, got ${particles.maxParticles}.")
        } else if (particles.maxParticles > ParticlesDefaults.PARTICLE_BUDGET) {
            issues += lintWarning(
                "PARTICLES_CAP_EXCEEDED",
                addr,
                "maxParticles ${particles.maxParticles} is over the ${ParticlesDefaults.PARTICLE_BUDGET} particle budget " +
                    "measured to hold 60 fps; it may drop frames.",
            )
        }
        if (particles.lifespanMs <= 0) {
            issues += loadError("PARTICLES_BAD_RANGE", addr, "lifespanMs must be > 0, got ${particles.lifespanMs}.")
        }
        checkFraction(particles.lifespanVariance, "lifespanVariance", addr, issues)
        if (particles.drag < 0.0) issues += loadError("PARTICLES_BAD_RANGE", addr, "drag must be >= 0, got ${particles.drag}.")
        if (!(particles.mass > 0.0)) issues += loadError("PARTICLES_BAD_RANGE", addr, "mass must be > 0, got ${particles.mass}.")
        if (particles.preRollMs < 0) {
            issues += loadError("PARTICLES_BAD_RANGE", addr, "preRollMs must be >= 0, got ${particles.preRollMs}.")
        }
        particles.beatMs?.let { if (it <= 0) issues += loadError("PARTICLES_BAD_RANGE", addr, "beatMs must be > 0, got $it.") }
        particles.stillMs?.let { if (it < 0) issues += loadError("PARTICLES_BAD_RANGE", addr, "stillMs must be >= 0, got $it.") }
        validateLook(particles.look, "$addr/look", issues)
        if (particles.emitters.isEmpty()) {
            issues += lintWarning("PARTICLES_NO_EMITTERS", addr, "Particle system has no emitters, so it never shows anything.")
        }
        val seen = hashSetOf<String>()
        for ((i, emitter) in particles.emitters.withIndex()) {
            val eAddr = "$addr/emitters[$i]"
            if (!seen.add(emitter.id)) {
                issues += loadError("PARTICLES_DUPLICATE_EMITTER", eAddr, "Duplicate emitter id '${emitter.id}'.")
            }
            validateEmitter(emitter, eAddr, issues)
        }
    }

    private fun validateEmitter(e: ParticleEmitterSpec, addr: String, issues: MutableList<DocumentIssue>) {
        when (e.shape) {
            ParticleEmitterShapes.POINT -> Unit
            ParticleEmitterShapes.LINE -> if (e.to == null) {
                issues += loadError("PARTICLES_MISSING_EMITTER_SOURCE", addr, "A 'line' emitter needs 'to'.")
            }
            ParticleEmitterShapes.RECT, ParticleEmitterShapes.ELLIPSE -> {
                val w = e.w
                val h = e.h
                if (w == null || h == null) {
                    issues += loadError("PARTICLES_MISSING_EMITTER_SOURCE", addr, "A '${e.shape}' emitter needs 'w' and 'h'.")
                } else if (w < 0.0 || h < 0.0) {
                    issues += loadError("PARTICLES_BAD_RANGE", addr, "Emitter w and h must be >= 0.")
                }
            }
            ParticleEmitterShapes.PATH -> {
                val path = e.path
                if (path.isNullOrBlank()) {
                    issues += loadError("PARTICLES_MISSING_EMITTER_SOURCE", addr, "A 'path' emitter needs 'path'.")
                } else if (SvgPolyline.flatten(path) == null) {
                    issues += loadError("PARTICLES_BAD_PATH", addr, "Emitter path '$path' has no drawable points.")
                }
            }
            else -> issues += loadError(
                "PARTICLES_UNKNOWN_EMITTER_SHAPE",
                addr,
                "Unknown emitter shape '${e.shape}'; expected one of ${ParticleEmitterShapes.ALL}.",
            )
        }
        if (e.rate < 0.0) issues += loadError("PARTICLES_BAD_RANGE", addr, "rate must be >= 0, got ${e.rate}.")
        if (e.speed < 0.0) issues += loadError("PARTICLES_BAD_RANGE", addr, "speed must be >= 0, got ${e.speed}.")
        if (e.spread !in 0.0..360.0) issues += loadError("PARTICLES_BAD_RANGE", addr, "spread must be in 0..360, got ${e.spread}.")
        if (e.size < 0.0) issues += loadError("PARTICLES_BAD_RANGE", addr, "size must be >= 0, got ${e.size}.")
        e.lifespanMs?.let { if (it <= 0) issues += loadError("PARTICLES_BAD_RANGE", addr, "lifespanMs must be > 0, got $it.") }
        checkFraction(e.speedVariance, "speedVariance", addr, issues)
        checkFraction(e.sizeVariance, "sizeVariance", addr, issues)
        for (color in e.colors) {
            if (color.isBlank()) issues += loadError("PARTICLES_BAD_COLOR", addr, "Emitter colours must not be blank.")
        }
    }

    private fun validateLook(look: ParticleLook, addr: String, issues: MutableList<DocumentIssue>) {
        if (look.kind !in ParticleLookKinds.ALL) {
            issues += loadError("PARTICLES_UNKNOWN_LOOK", addr, "Unknown particle look '${look.kind}'; expected one of ${ParticleLookKinds.ALL}.")
        }
        if (look.kind == ParticleLookKinds.GLYPH && look.glyphs.isNullOrEmpty()) {
            issues += loadError("PARTICLES_MISSING_GLYPHS", addr, "A 'glyph' look needs 'glyphs'.")
        }
        if (look.kind == ParticleLookKinds.SHAPE) {
            val path = look.path
            if (path.isNullOrBlank() || SvgPolyline.flatten(path) == null) {
                issues += loadError("PARTICLES_BAD_PATH", addr, "A 'shape' look needs a drawable SVG 'path'.")
            }
        }
        if (look.blend !in ParticleBlendModes.ALL) {
            issues += loadError("PARTICLES_UNKNOWN_BLEND", addr, "Unknown blend '${look.blend}'; expected one of ${ParticleBlendModes.ALL}.")
        }
        look.color?.let { stops ->
            if (stops.isEmpty()) issues += loadError("PARTICLES_BAD_COLOR", addr, "Colour over life needs at least one stop.")
            for (stop in stops) {
                if (stop.at !in 0.0..1.0) issues += loadError("PARTICLES_BAD_RANGE", addr, "Colour stop 'at' must be in 0..1, got ${stop.at}.")
            }
        }
    }

    /** Checks a `sim` build against its node: it must target a particle system and a declared emitter. */
    fun validateSimBuild(node: NodeSpec, build: Build.Sim, addr: String, issues: MutableList<DocumentIssue>) {
        val particles = node.particles
        if (particles == null) {
            issues += lintError("SIM_ON_NON_DYNAMIC_NODE", addr, "Sim builds only apply to particles nodes.")
            return
        }
        build.delayMs?.let { if (it < 0) issues += loadError("SIM_BAD_RANGE", addr, "delayMs must be >= 0, got $it.") }
        val needsEmitter = build.action == SimAction.Start || build.action == SimAction.Stop || build.action == SimAction.Burst
        val target = build.target
        if (needsEmitter) {
            if (target == null) {
                issues += loadError("SIM_MISSING_TARGET", addr, "A '${build.action.serialName}' sim build needs a 'target' emitter.")
            } else if (particles.emitters.none { it.id == target }) {
                issues += loadError("SIM_UNKNOWN_TARGET", addr, "Sim build targets unknown emitter '$target'.")
            }
        } else if (target != null) {
            issues += lintWarning("SIM_TARGET_IGNORED", addr, "'target' is ignored by a '${build.action.serialName}' sim build.")
        }
        val count = build.count
        if (build.action == SimAction.Burst) {
            if (count == null || count <= 0) {
                issues += loadError("SIM_BAD_RANGE", addr, "A 'burst' sim build needs a 'count' > 0.")
            } else if (count > particles.maxParticles) {
                issues += lintWarning(
                    "PARTICLES_CAP_EXCEEDED",
                    addr,
                    "Burst of $count exceeds maxParticles ${particles.maxParticles}; the extra particles are dropped.",
                )
            }
        } else if (count != null) {
            issues += lintWarning("SIM_COUNT_IGNORED", addr, "'count' is ignored by a '${build.action.serialName}' sim build.")
        }
    }

    private val SimAction.serialName: String get() = name.lowercase()

    private fun checkFraction(value: Double, name: String, addr: String, issues: MutableList<DocumentIssue>) {
        if (value !in 0.0..1.0) issues += loadError("PARTICLES_BAD_RANGE", addr, "$name must be in 0..1, got $value.")
    }

    private fun loadError(code: String, address: String, message: String) =
        DocumentIssue(IssueSeverity.LoadError, code, address, message)

    private fun lintError(code: String, address: String, message: String) =
        DocumentIssue(IssueSeverity.LintError, code, address, message)

    private fun lintWarning(code: String, address: String, message: String) =
        DocumentIssue(IssueSeverity.LintWarning, code, address, message)
}
