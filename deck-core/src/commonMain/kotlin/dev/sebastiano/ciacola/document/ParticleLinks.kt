package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * This node without what its particles take from an element that [isGone]. Particles name elements in
 * two places: the `target` of a goal field, and the `text` or `node` of a physics body.
 *
 * - A goal field that also has `points` keeps them and loses its `target`. Any other goal field goes.
 * - A physics body goes. So do the constraints on it, and the `attachTo` of the bodies fixed to it.
 * - The `strength` and `release` builds of a field, body or constraint that goes, go too.
 *
 * The rest of the element stays, even when nothing is left to draw. A change build is cleaned in the
 * same way, but a field or body that had another source before that step keeps that source, and a body
 * that had another shape before that step stays as it was.
 */
internal fun NodeSpec.withoutParticleLinksTo(isGone: (String) -> Boolean): NodeSpec {
    val payload = particles ?: return this
    val json = JsonMergePatch.strictJson
    val authored = json.encodeToJsonElement(ParticlesPayload.serializer(), payload).jsonObject
    val cleaned = cleanedParticles(authored, NO_PARTICLES, NO_PARTICLES, isGone)

    // Validation looks up the target of a sim build in the node itself, never in a change build.
    val goneFields = authored.fieldIds() - cleaned.fieldIds()
    val goneParts = authored.bodyIds() + authored.constraintIds() - cleaned.bodyIds() - cleaned.constraintIds()

    val cleanedBuilds = builds.toMutableList()
    var authoredState = authored
    var cleanedState = cleaned
    for (index in builds.indices.sortedBy { builds[it].beat }) {
        val change = builds[index] as? Build.Change ?: continue
        val patch = change.set[PARTICLES] as? JsonObject ?: continue
        val kept = cleanedParticles(patch, authoredState, cleanedState, isGone)
        authoredState = JsonMergePatch.apply(authoredState, patch).jsonObject
        cleanedState = JsonMergePatch.apply(cleanedState, kept).jsonObject
        if (kept != patch) {
            cleanedBuilds[index] = change.copy(
                set = JsonObject(if (kept.isEmpty()) change.set - PARTICLES else change.set + (PARTICLES to kept)),
            )
        }
    }
    cleanedBuilds.removeAll { build ->
        build is Build.Sim && when (build.action) {
            SimAction.Strength -> build.target in goneFields
            SimAction.Release -> build.target in goneParts
            else -> false
        }
    }
    if (cleaned == authored && cleanedBuilds == builds) return this
    return copy(
        particles = if (cleaned == authored) payload else json.decodeFromJsonElement(ParticlesPayload.serializer(), cleaned),
        builds = cleanedBuilds,
    )
}

private const val PARTICLES = "particles"
private const val FIELDS = "fields"
private const val PHYSICS = "physics"
private const val BODIES = "bodies"
private const val CONSTRAINTS = "constraints"
private val NO_PARTICLES = JsonObject(emptyMap())

/**
 * [patch], a `particles` object or a merge patch on one, without the links to what [isGone]. A patch
 * replaces a whole list, so the states before it tell what it changes: [authoredBefore] as the author
 * made it, and [cleanedBefore] without the links. A list that ends up as it was before is left out.
 */
private fun cleanedParticles(
    patch: JsonObject,
    authoredBefore: JsonObject,
    cleanedBefore: JsonObject,
    isGone: (String) -> Boolean,
): JsonObject {
    val result = LinkedHashMap<String, JsonElement>(patch)
    patch.list(FIELDS)?.let { fields ->
        val before = cleanedBefore.list(FIELDS)
        val beforeById = before.byId()
        result.putCleaned(FIELDS, fields, before) { cleanedField(it, beforeById[it.id("id")], isGone) }
    }
    val physics = patch[PHYSICS] as? JsonObject ?: return JsonObject(result)

    val cleanedPhysics = LinkedHashMap<String, JsonElement>(physics)
    val physicsBefore = cleanedBefore[PHYSICS] as? JsonObject
    var goneBodies = authoredBefore.bodyIds() - cleanedBefore.bodyIds()
    physics.list(BODIES)?.let { bodies ->
        val before = physicsBefore?.list(BODIES)
        val beforeById = before.byId()
        val gone = bodies.filterIsInstance<JsonObject>().filter { cleanedBody(it, beforeById[it.id("id")], isGone) == null }
        goneBodies = gone.mapNotNullTo(HashSet()) { it.id("id") }
        cleanedPhysics.putCleaned(BODIES, bodies, before) { body ->
            cleanedBody(body, beforeById[body.id("id")], isGone)?.let { if (it.id("attachTo") in goneBodies) JsonObject(it - "attachTo") else it }
        }
    }
    physics.list(CONSTRAINTS)?.let { constraints ->
        // Without its `to`, a constraint would tie the body to a fixed point, so it goes as a whole.
        cleanedPhysics.putCleaned(CONSTRAINTS, constraints, physicsBefore?.list(CONSTRAINTS)) { constraint ->
            constraint.takeUnless { it.id("body") in goneBodies || it.id("to") in goneBodies }
        }
    }
    when {
        cleanedPhysics == physics -> Unit
        cleanedPhysics.isEmpty() -> result.remove(PHYSICS)
        else -> result[PHYSICS] = JsonObject(cleanedPhysics)
    }
    return JsonObject(result)
}

/** Puts [list] under [key] with [clean] applied to its objects. When that changes it back to [before], removes [key]. */
private fun MutableMap<String, JsonElement>.putCleaned(key: String, list: JsonArray, before: JsonArray?, clean: (JsonObject) -> JsonObject?) {
    val kept = list.mapNotNull { if (it is JsonObject) clean(it) else it }
    when {
        kept == list.toList() -> Unit
        kept == before.orEmpty().toList() -> remove(key)
        else -> put(key, JsonArray(kept))
    }
}

/** [field] without a target that [isGone], or `null` when that leaves a goal without a source. [before] is the field before this step. */
private fun cleanedField(field: JsonObject, before: JsonObject?, isGone: (String) -> Boolean): JsonObject? {
    if (field.id("target")?.let(isGone) != true) return field
    val kept = JsonObject(field - "target")
    // Only a goal reads its target, and it needs one only without points.
    if (field.id("kind") != ParticleFieldKinds.GOAL || !field.list("points").isNullOrEmpty()) return kept
    val source = before?.takeIf { it.id("kind") == ParticleFieldKinds.GOAL }.orEmpty().filterKeys { it == "target" || it == "points" }
    return if (source.isEmpty()) null else JsonObject(kept + source)
}

/**
 * [body] without an element that [isGone], or `null` when the body is made from it and is new on this
 * step. [before] is the body before this step. A body that was there stays as it was: constraints from
 * the steps before can still name it.
 */
private fun cleanedBody(body: JsonObject, before: JsonObject?, isGone: (String) -> Boolean): JsonObject? {
    val gone = setOf("text", "node").filterTo(HashSet()) { body.id(it)?.let(isGone) == true }
    if (gone.isEmpty()) return body
    val kept = JsonObject(body - gone)
    val source = when (body.id("shape")) {
        PhysicsBodyShapes.TEXT -> "text"
        PhysicsBodyShapes.NODE -> "node"
        else -> return kept
    }
    if (source !in gone) return kept
    if (before == null) return null
    val earlier = before.takeIf { it.id("shape") == body.id("shape") }?.id(source)
    if (earlier != null) return JsonObject(kept + (source to JsonPrimitive(earlier)))
    // The body it was fixed to can be gone from the list of this step, so that link is the one of this step.
    return JsonObject(before - "attachTo" + body.filterKeys { it == "attachTo" })
}

private fun JsonObject.id(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.list(key: String): JsonArray? = this[key] as? JsonArray

private fun JsonArray?.byId(): Map<String?, JsonObject> = orEmpty().filterIsInstance<JsonObject>().associateBy { it.id("id") }

private fun JsonArray?.ids(): Set<String> = byId().keys.filterNotNullTo(HashSet())

private fun JsonObject.fieldIds(): Set<String> = list(FIELDS).ids()

private fun JsonObject.bodyIds(): Set<String> = (this[PHYSICS] as? JsonObject)?.list(BODIES).ids()

private fun JsonObject.constraintIds(): Set<String> = (this[PHYSICS] as? JsonObject)?.list(CONSTRAINTS).ids()
