package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.sim.SvgPolyline

/** `physics` block checks for a `particles` node, called from [DeckParticlesValidation]. */
internal object DeckPhysicsValidation {
    fun validate(physics: ParticlePhysics, slide: SlideSpec, addr: String, issues: MutableList<DocumentIssue>) {
        if (physics.ground !in PhysicsGroundModes.ALL) {
            issues += loadError("PHYSICS_UNKNOWN_GROUND", addr, "Unknown ground '${physics.ground}'; expected one of ${PhysicsGroundModes.ALL}.")
        }
        if (physics.iterations !in 1..50) issues += loadError("PHYSICS_BAD_RANGE", addr, "iterations must be in 1..50, got ${physics.iterations}.")
        nonNegative(physics.groundFriction, "groundFriction", addr, issues)
        fraction(physics.groundBounce, "groundBounce", addr, issues)
        fraction(physics.particleBounce, "particleBounce", addr, issues)
        fraction(physics.particleFriction, "particleFriction", addr, issues)
        val ids = hashSetOf<String>()
        val textTargets = hashMapOf<String, String>()
        for ((i, body) in physics.bodies.withIndex()) {
            val bAddr = "$addr/bodies[$i]"
            if (!ids.add(body.id)) issues += loadError("PHYSICS_DUPLICATE_BODY", bAddr, "Duplicate body id '${body.id}'.")
            validateBody(body, slide, bAddr, issues)
            body.text?.let { text ->
                textTargets.put(text, body.id)?.let { other ->
                    issues += lintWarning("PHYSICS_TEXT_TWICE", bAddr, "Text node '$text' is already split into bodies by '$other'.")
                }
            }
        }
        for ((i, b) in physics.bodies.withIndex()) {
            val parent = b.attachTo ?: continue
            val bAddr = "$addr/bodies[$i]"
            val target = physics.bodies.firstOrNull { it.id == parent }
            when {
                target == null -> issues += loadError("PHYSICS_UNKNOWN_BODY", bAddr, "'attachTo' references unknown body '$parent'.")
                parent == b.id || target.attachTo != null -> issues += lintWarning(
                    "PHYSICS_ATTACH_IGNORED",
                    bAddr,
                    "A body can only be attached to a body that is not attached itself, so this 'attachTo' does nothing.",
                )
            }
        }
        // Constraints may only join bodies; constraint ids share [ids] just to stay unique.
        val bodyIds = physics.bodies.mapTo(hashSetOf()) { it.id }
        for ((i, c) in physics.constraints.withIndex()) {
            val cAddr = "$addr/constraints[$i]"
            c.id?.let { id -> if (!ids.add(id)) issues += loadError("PHYSICS_DUPLICATE_BODY", cAddr, "Constraint id '$id' is already used by a body or constraint.") }
            if (c.kind != "pin" && c.kind != "distance") {
                issues += loadError("PHYSICS_UNKNOWN_CONSTRAINT", cAddr, "Unknown constraint '${c.kind}'; expected pin or distance.")
            }
            if (c.body !in bodyIds) issues += loadError("PHYSICS_UNKNOWN_BODY", cAddr, "Constraint references unknown body '${c.body}'.")
            c.to?.let { if (it !in bodyIds) issues += loadError("PHYSICS_UNKNOWN_BODY", cAddr, "Constraint references unknown body '$it'.") }
            if (c.kind == "distance" && c.to == null && c.toAnchor == null) {
                issues += loadError("PHYSICS_MISSING_ANCHOR", cAddr, "A distance constraint needs 'to' or a fixed 'toAnchor'.")
            }
            val textBodies = physics.bodies.filter { it.shape == PhysicsBodyShapes.TEXT }.map { it.id }.toSet()
            if (c.body in textBodies || c.to in textBodies) {
                issues += lintWarning("PHYSICS_CONSTRAINT_ON_TEXT", cAddr, "Constraints on a text body only hold its first piece.")
            }
        }
    }

    private fun validateBody(b: PhysicsBodySpec, slide: SlideSpec, addr: String, issues: MutableList<DocumentIssue>) {
        when (b.shape) {
            PhysicsBodyShapes.BOX -> {
                if (b.w == null || b.h == null) issues += loadError("PHYSICS_MISSING_SHAPE", addr, "A 'box' body needs 'w' and 'h'.")
            }
            PhysicsBodyShapes.CIRCLE -> if (b.radius == null) issues += loadError("PHYSICS_MISSING_SHAPE", addr, "A 'circle' body needs 'radius'.")
            PhysicsBodyShapes.POLYGON -> if ((b.points?.size ?: 0) < 3) {
                issues += loadError("PHYSICS_MISSING_SHAPE", addr, "A 'polygon' body needs at least three 'points'.")
            } else if (!isConvex(b.points!!)) {
                issues += loadError("PHYSICS_CONCAVE_POLYGON", addr, "Polygon bodies must be convex; split concave outlines into several bodies.")
            }
            PhysicsBodyShapes.PATH -> {
                val path = b.path
                if (path.isNullOrBlank() || SvgPolyline.flatten(path) == null) {
                    issues += loadError("PHYSICS_MISSING_SHAPE", addr, "A 'path' body needs a drawable SVG 'path'.")
                }
                if (b.dynamic) issues += lintWarning("PHYSICS_PATH_STATIC", addr, "Path bodies are always static.")
            }
            PhysicsBodyShapes.TEXT -> {
                val target = b.text
                val node = target?.let { id -> flatten(slide.nodes).firstOrNull { it.id == id } }
                when {
                    target == null -> issues += loadError("PHYSICS_MISSING_SHAPE", addr, "A 'text' body needs 'text', a text node id.")
                    node == null || node.text == null -> issues += loadError("PHYSICS_UNKNOWN_TEXT", addr, "'$target' is not a text node on this slide.")
                    node.frame?.x == null || node.frame.y == null -> issues += lintWarning(
                        "PHYSICS_TEXT_UNPLACED",
                        addr,
                        "Text node '$target' has no explicit frame x/y, so its pieces start at the slide origin.",
                    )
                    node.opacity > 0.0 -> issues += lintWarning(
                        "PHYSICS_TEXT_VISIBLE",
                        addr,
                        "Text node '$target' is drawn by the physics system; give it \"opacity\": 0 so it is not drawn twice.",
                    )
                }
                if (b.by != null && b.by !in setOf("character", "word", "line")) {
                    issues += loadError("PHYSICS_BAD_RANGE", addr, "'by' must be character, word or line, got '${b.by}'.")
                }
            }
            PhysicsBodyShapes.NODE -> {
                val target = b.node
                val node = target?.let { id -> flatten(slide.nodes).firstOrNull { it.id == id } }
                when {
                    target == null -> issues += loadError("PHYSICS_MISSING_SHAPE", addr, "A 'node' body needs 'node', a node id.")
                    node == null -> issues += loadError("PHYSICS_UNKNOWN_BODY", addr, "'$target' is not a node on this slide.")
                    node.frame?.let { it.x != null && it.y != null && it.w != null && it.h != null } != true -> issues += loadError(
                        "PHYSICS_MISSING_SHAPE",
                        addr,
                        "Node '$target' needs an explicit frame x, y, w and h to become a body.",
                    )
                }
            }
            else -> issues += loadError("PHYSICS_UNKNOWN_SHAPE", addr, "Unknown body shape '${b.shape}'; expected one of ${PhysicsBodyShapes.ALL}.")
        }
        if (!(b.density > 0.0)) issues += loadError("PHYSICS_BAD_RANGE", addr, "density must be > 0, got ${b.density}.")
        nonNegative(b.friction, "friction", addr, issues)
        fraction(b.bounce, "bounce", addr, issues)
        nonNegative(b.linearDamping, "linearDamping", addr, issues)
        nonNegative(b.angularDamping, "angularDamping", addr, issues)
        nonNegative(b.velocityVariance, "velocityVariance", addr, issues)
        nonNegative(b.spinVariance, "spinVariance", addr, issues)
        b.maxSpeed?.let { nonNegative(it, "maxSpeed", addr, issues) }
        for (g in listOfNotNull(b.group) + b.collidesWith.orEmpty()) {
            if (g !in 1..31) issues += loadError("PHYSICS_BAD_RANGE", addr, "Collision groups are 1..31, got $g.")
        }
        b.onCollision?.let { e ->
            if (e.collisions.orEmpty().any { it < 0 }) issues += loadError("PHYSICS_BAD_RANGE", addr, "Collision numbers start at 0.")
            e.opacity?.let { fraction(it, "onCollision.opacity", addr, issues) }
            e.fadeMs?.let { if (it < 0) issues += loadError("PHYSICS_BAD_RANGE", addr, "onCollision.fadeMs must be >= 0, got $it.") }
            if (e.colors?.isEmpty() == true) issues += loadError("PARTICLES_BAD_COLOR", addr, "onCollision.colors needs at least one colour.")
            if ((listOfNotNull(e.color, e.thenColor) + e.colors.orEmpty()).any { it.isBlank() }) {
                issues += loadError("PARTICLES_BAD_COLOR", addr, "Collision colours must not be blank.")
            }
            if (e.thenColor != null && e.fadeMs == null) {
                issues += lintWarning("PHYSICS_THEN_COLOR_IGNORED", addr, "'thenColor' is what a change fades to, so it needs 'fadeMs'.")
            }
        }
        if (b.fill?.isBlank() == true) issues += loadError("PARTICLES_BAD_COLOR", addr, "A body's 'fill' must not be blank.")
        if (b.held && !b.dynamic) issues += lintWarning("PHYSICS_HELD_STATIC", addr, "A static body is never released, so 'held' does nothing.")
        b.crop?.let { crop ->
            if (b.shape != PhysicsBodyShapes.TEXT) {
                issues += lintWarning("PHYSICS_CROP_IGNORED", addr, "'crop' only trims the pieces of a 'text' body.")
            }
            if (crop.w?.let { it > 0.0 } == false || crop.h?.let { it > 0.0 } == false) {
                issues += loadError("PHYSICS_BAD_RANGE", addr, "crop 'w' and 'h' must be > 0.")
            }
        }
    }

    private fun isConvex(points: List<Vec2>): Boolean {
        var sign = 0
        for (i in points.indices) {
            val a = points[i]
            val b = points[(i + 1) % points.size]
            val c = points[(i + 2) % points.size]
            val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
            if (cross == 0.0) continue
            val s = if (cross > 0) 1 else -1
            if (sign == 0) sign = s else if (s != sign) return false
        }
        return true
    }

    private fun flatten(nodes: List<NodeSpec>): List<NodeSpec> = nodes.flatMap { listOf(it) + flatten(it.children) }

    private fun nonNegative(value: Double, name: String, addr: String, issues: MutableList<DocumentIssue>) {
        if (value < 0.0) issues += loadError("PHYSICS_BAD_RANGE", addr, "$name must be >= 0, got $value.")
    }

    private fun fraction(value: Double, name: String, addr: String, issues: MutableList<DocumentIssue>) {
        if (value !in 0.0..1.0) issues += loadError("PHYSICS_BAD_RANGE", addr, "$name must be in 0..1, got $value.")
    }

    private fun loadError(code: String, address: String, message: String) =
        DocumentIssue(IssueSeverity.LoadError, code, address, message)

    private fun lintWarning(code: String, address: String, message: String) =
        DocumentIssue(IssueSeverity.LintWarning, code, address, message)
}
