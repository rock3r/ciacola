package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.sim.SimClock
import dev.sebastiano.ciacola.sim.SvgPolyline

/** `particles` node and `sim` build checks for [DeckDocumentCodec.validate]. */
internal object DeckParticlesValidation {
    fun validatePayload(particles: ParticlesPayload, slide: SlideSpec, addr: String, issues: MutableList<DocumentIssue>) {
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
        } else if (particles.preRollMs > ParticlesDefaults.MAX_PRE_ROLL_MS) {
            issues += lintWarning(
                "PARTICLES_PRE_ROLL_CLAMPED",
                addr,
                "preRollMs ${particles.preRollMs} is over the ${ParticlesDefaults.MAX_PRE_ROLL_MS} ms pre-warm limit; " +
                    "the system appears ${ParticlesDefaults.MAX_PRE_ROLL_MS} ms warm.",
            )
        }
        particles.beatMs?.let { if (it <= 0) issues += loadError("PARTICLES_BAD_RANGE", addr, "beatMs must be > 0, got $it.") }
        particles.stillMs?.let { if (it < 0) issues += loadError("PARTICLES_BAD_RANGE", addr, "stillMs must be >= 0, got $it.") }
        validateLook(particles.look, "$addr/look", issues)
        // A physics-only system (rigid bodies, no particles) still shows its bodies.
        if (particles.emitters.isEmpty() && particles.physics?.bodies.isNullOrEmpty()) {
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
        particles.physics?.let { DeckPhysicsValidation.validate(it, slide, "$addr/physics", issues) }
        val fieldIds = hashSetOf<String>()
        for ((i, field) in particles.fields.withIndex()) {
            val fAddr = "$addr/fields[$i]"
            if (!fieldIds.add(field.id)) {
                issues += loadError("PARTICLES_DUPLICATE_FIELD", fAddr, "Duplicate field id '${field.id}'.")
            }
            validateField(field, particles, slide, fAddr, issues)
        }
    }

    private fun validateField(
        f: ParticleFieldSpec,
        particles: ParticlesPayload,
        slide: SlideSpec,
        addr: String,
        issues: MutableList<DocumentIssue>,
    ) {
        if (f.kind !in ParticleFieldKinds.ALL) {
            issues += loadError("PARTICLES_UNKNOWN_FIELD", addr, "Unknown field kind '${f.kind}'; expected one of ${ParticleFieldKinds.ALL}.")
            return
        }
        for (id in f.affects.orEmpty()) {
            if (particles.emitters.none { it.id == id }) {
                issues += loadError("PARTICLES_UNKNOWN_EMITTER", addr, "Field affects unknown emitter '$id'.")
            }
        }
        f.falloff?.let {
            if (!(it.radius > 0.0)) issues += loadError("PARTICLES_BAD_RANGE", addr, "falloff radius must be > 0, got ${it.radius}.")
            // The falloff shape is evaluated as a fraction of the radius, so only its range is checked.
            DeckValidationHelpers.validateTimingFields(null, null, it.curve, "$addr/falloff/curve", issues)
        }
        fun nonNegative(value: Double?, name: String) {
            if (value != null && value < 0.0) issues += loadError("PARTICLES_BAD_RANGE", addr, "$name must be >= 0, got $value.")
        }
        nonNegative(f.drag, "drag")
        nonNegative(f.minSpeed, "minSpeed")
        nonNegative(f.maxSpeed, "maxSpeed")
        nonNegative(f.radius, "radius")
        nonNegative(f.captureMargin, "captureMargin")
        nonNegative(f.flowMargin, "flowMargin")
        nonNegative(f.damping, "damping")
        f.scale?.let { if (!(it > 0.0)) issues += loadError("PARTICLES_BAD_RANGE", addr, "scale must be > 0, got $it.") }
        f.spacing?.let { if (!(it > 0.0)) issues += loadError("PARTICLES_BAD_RANGE", addr, "spacing must be > 0, got $it.") }
        f.flowVariance?.let { checkFraction(it, "flowVariance", addr, issues) }
        if (f.minSpeed != null && f.maxSpeed != null && f.minSpeed > f.maxSpeed) {
            issues += loadError("PARTICLES_BAD_RANGE", addr, "minSpeed ${f.minSpeed} is above maxSpeed ${f.maxSpeed}.")
        }
        when (f.kind) {
            ParticleFieldKinds.PATH -> {
                val path = f.path
                if (path.isNullOrBlank()) {
                    issues += loadError("PARTICLES_MISSING_FIELD_SOURCE", addr, "A 'path' field needs 'path'.")
                } else if (SvgPolyline.flatten(path) == null) {
                    issues += loadError("PARTICLES_BAD_PATH", addr, "Field path '$path' has no drawable points.")
                }
            }
            ParticleFieldKinds.GOAL -> {
                val target = f.target
                if (target == null && f.points.isNullOrEmpty()) {
                    issues += loadError("PARTICLES_MISSING_FIELD_SOURCE", addr, "A 'goal' field needs a text 'target' or 'points'.")
                } else if (target != null) {
                    val node = SegmentStaggerOrdering.flattenSlideNodes(slide.nodes).firstOrNull { it.node.id == target }?.node
                    when {
                        node == null -> issues += loadError("PARTICLES_UNKNOWN_GOAL", addr, "Goal targets unknown node '$target'.")
                        node.text == null -> issues += loadError("PARTICLES_UNKNOWN_GOAL", addr, "Goal target '$target' is not a text node.")
                        node.frame?.x == null || node.frame.y == null -> issues += lintWarning(
                            "PARTICLES_GOAL_UNPLACED",
                            addr,
                            "Goal target '$target' has no explicit frame x/y, so its letters are placed at the slide origin.",
                        )
                    }
                }
            }
        }
        val ignored = ignoredFieldAttributes(f)
        if (ignored.isNotEmpty()) {
            issues += lintWarning("PARTICLES_FIELD_ATTRIBUTE_IGNORED", addr, "A '${f.kind}' field ignores ${ignored.joinToString()}.")
        }
    }

    /** Attributes set on [f] that its kind does not read. */
    private fun ignoredFieldAttributes(f: ParticleFieldSpec): List<String> {
        val used = when (f.kind) {
            ParticleFieldKinds.DIRECTION -> setOf("direction", "force", "rotationalForce")
            ParticleFieldKinds.DRAG -> setOf("drag")
            ParticleFieldKinds.SPEED -> setOf("minSpeed", "maxSpeed")
            ParticleFieldKinds.TURBULENCE -> setOf("force", "scale", "evolution")
            ParticleFieldKinds.ATTRACTOR -> setOf("at", "force")
            ParticleFieldKinds.VORTEX -> setOf("at", "radius", "spiral", "centripetal", "angular", "clockwise")
            ParticleFieldKinds.PATH -> setOf("path", "capture", "flow", "captureMargin", "flowMargin", "flowVariance", "damping")
            ParticleFieldKinds.GOAL -> setOf("force", "damping", "target", "points", "spacing")
            else -> return emptyList()
        }
        val set = listOfNotNull(
            "at".takeIf { f.at != null }, "direction".takeIf { f.direction != null }, "force".takeIf { f.force != null },
            "rotationalForce".takeIf { f.rotationalForce != null }, "drag".takeIf { f.drag != null },
            "minSpeed".takeIf { f.minSpeed != null }, "maxSpeed".takeIf { f.maxSpeed != null },
            "scale".takeIf { f.scale != null }, "evolution".takeIf { f.evolution != null },
            "radius".takeIf { f.radius != null }, "spiral".takeIf { f.spiral != null },
            "centripetal".takeIf { f.centripetal != null }, "angular".takeIf { f.angular != null },
            "clockwise".takeIf { f.clockwise != null }, "path".takeIf { f.path != null },
            "capture".takeIf { f.capture != null }, "flow".takeIf { f.flow != null },
            "captureMargin".takeIf { f.captureMargin != null }, "flowMargin".takeIf { f.flowMargin != null },
            "flowVariance".takeIf { f.flowVariance != null }, "damping".takeIf { f.damping != null },
            "target".takeIf { f.target != null }, "points".takeIf { f.points != null },
            "spacing".takeIf { f.spacing != null },
        )
        return set.filter { it !in used }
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
    fun validateSimBuild(node: NodeSpec, build: Build.Sim, addr: String, issues: MutableList<DocumentIssue>, slide: SlideSpec? = null) {
        val particles = node.particles
        if (particles == null) {
            issues += lintError("SIM_ON_NON_DYNAMIC_NODE", addr, "Sim builds only apply to particles nodes.")
            return
        }
        build.delayMs?.let { if (it < 0) issues += loadError("SIM_BAD_RANGE", addr, "delayMs must be >= 0, got $it.") }
        val needsEmitter = build.action == SimAction.Start || build.action == SimAction.Stop || build.action == SimAction.Burst
        val target = build.target
        if (build.action == SimAction.Release) {
            val bodies = particles.physics?.bodies.orEmpty()
            val breaksConstraint = target != null && particles.physics?.constraints.orEmpty().any { it.id == target }
            if (target != null && !breaksConstraint && bodies.none { it.id == target }) {
                issues += loadError("SIM_UNKNOWN_TARGET", addr, "Sim build releases unknown body or constraint '$target'.")
            } else if (!breaksConstraint && bodies.none { it.held }) {
                issues += lintWarning("SIM_NOTHING_HELD", addr, "'release' only lets go of held bodies, and this system has none.")
            }
            build.staggerMs?.let { if (it < 0) issues += loadError("SIM_BAD_RANGE", addr, "staggerMs must be >= 0, got $it.") }
            checkReleaseConflicts(node, build, addr, issues)
        } else if (build.staggerMs != null) {
            issues += lintWarning("SIM_STAGGER_IGNORED", addr, "'staggerMs' only applies to 'release' sim builds.")
        }
        if (build.action == SimAction.Strength) {
            if (target == null) {
                issues += loadError("SIM_MISSING_TARGET", addr, "A 'strength' sim build needs a 'target' field.")
            } else if (particles.fields.none { it.id == target }) {
                issues += loadError("SIM_UNKNOWN_TARGET", addr, "Sim build targets unknown field '$target'.")
            }
            if (build.value == null) issues += loadError("SIM_BAD_RANGE", addr, "A 'strength' sim build needs a 'value'.")
            build.tweenMs?.let { if (it < 0) issues += loadError("SIM_BAD_RANGE", addr, "tweenMs must be >= 0, got $it.") }
            // The tween length is tweenMs even for a spring, so only the curve's own range is checked.
            DeckValidationHelpers.validateTimingFields(null, null, build.ease, "$addr/ease", issues)
        } else if (build.value != null || build.tweenMs != null || build.ease != null) {
            issues += lintWarning("SIM_TWEEN_IGNORED", addr, "'value', 'tweenMs' and 'ease' only apply to 'strength' sim builds.")
        }
        if (build.action == SimAction.Strength || build.action == SimAction.Release) {
            Unit
        } else if (needsEmitter) {
            if (target == null) {
                issues += loadError("SIM_MISSING_TARGET", addr, "A '${build.action.serialName}' sim build needs a 'target' emitter.")
            } else if (particles.emitters.none { it.id == target }) {
                issues += loadError("SIM_UNKNOWN_TARGET", addr, "Sim build targets unknown emitter '$target'.")
            }
        } else if (target != null) {
            issues += lintWarning("SIM_TARGET_IGNORED", addr, "'target' is ignored by a '${build.action.serialName}' sim build.")
        }
        checkOutlastsStill(particles, build, slide, addr, issues)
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

    /** Warns when an earlier `release` build on the node already lets go of the same bodies. */
    private fun checkReleaseConflicts(node: NodeSpec, build: Build.Sim, addr: String, issues: MutableList<DocumentIssue>) {
        val index = node.builds.indexOfFirst { it === build }
        val earlier = node.builds.take(index.coerceAtLeast(0)).filterIsInstance<Build.Sim>().filter { it.action == SimAction.Release }
        // A release without a target lets go of every held body, never a constraint.
        val constraintIds = node.particles?.physics?.constraints.orEmpty().mapNotNull { it.id }.toSet()
        fun overlaps(a: String?, b: String?) = a == b || (a == null && b !in constraintIds) || (b == null && a !in constraintIds)
        val clash = earlier.firstOrNull { overlaps(it.target, build.target) } ?: return
        val what = clash.target?.let { "'$it'" } ?: "every body"
        issues += lintWarning(
            "SIM_RELEASE_CONFLICT",
            addr,
            "A release on beat ${clash.beat} already lets go of $what; a body is only released once, so this release does nothing for it.",
        )
    }

    /**
     * Warns when a build's tween or staggered release is still running at the canonical still point
     * of its beat, or a delayed build has not happened by then, so stills, PDF and jumps miss it.
     */
    private fun checkOutlastsStill(particles: ParticlesPayload, build: Build.Sim, slide: SlideSpec?, addr: String, issues: MutableList<DocumentIssue>) {
        val stillMs = particles.stillMs ?: SimClock.DEFAULT_STILL_MS.toInt()
        val delay = (build.delayMs ?: 0).coerceAtLeast(0)
        val runMs = when (build.action) {
            SimAction.Strength -> (build.tweenMs ?: 0).coerceAtLeast(0)
            SimAction.Release -> {
                val stagger = (build.staggerMs ?: 0).coerceAtLeast(0)
                if (stagger == 0) 0 else stagger * (releasedPieces(particles, build.target, slide) - 1).coerceAtLeast(0)
            }
            else -> 0
        }
        if (delay + runMs > stillMs) {
            val message = if (runMs > 0) {
                "This build runs until ${delay + runMs} ms into its beat, past the still point (stillMs $stillMs), so stills show it half done."
            } else {
                "This build happens ${delay} ms into its beat, after the still point (stillMs $stillMs), so stills show the beat before it."
            }
            issues += lintWarning("SIM_OUTLASTS_STILL", addr, message)
        }
    }

    /** Roughly how many bodies a release lets go of: text bodies count their pieces from the text value. */
    private fun releasedPieces(particles: ParticlesPayload, target: String?, slide: SlideSpec?): Int {
        fun piecesOf(body: PhysicsBodySpec): Int {
            if (body.shape != PhysicsBodyShapes.TEXT) return 1
            val value = body.text?.let { id -> slide?.let { findNode(it.nodes, id) } }?.text?.value?.plainText ?: return 1
            return when (body.by) {
                "line" -> value.lines().count { it.isNotBlank() }
                "word" -> value.split(Regex("\\s+")).count { it.isNotEmpty() }
                else -> value.count { !it.isWhitespace() }
            }
        }
        return particles.physics?.bodies.orEmpty().filter { (target == null || it.id == target) && it.held }.map(::piecesOf).sum()
    }

    private fun findNode(nodes: List<NodeSpec>, id: String): NodeSpec? {
        for (n in nodes) {
            if (n.id == id) return n
            findNode(n.children, id)?.let { return it }
        }
        return null
    }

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
