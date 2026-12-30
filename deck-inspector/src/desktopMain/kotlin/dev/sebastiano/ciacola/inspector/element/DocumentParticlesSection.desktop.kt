package dev.sebastiano.ciacola.inspector.element

import androidx.compose.runtime.mutableStateOf
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticleEmitterSpec
import dev.sebastiano.ciacola.document.ParticleFieldSpec
import dev.sebastiano.ciacola.document.ParticleGravity
import dev.sebastiano.ciacola.document.ParticlePhysics
import dev.sebastiano.ciacola.document.ParticlesDefaults
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.PhysicsGroundModes
import dev.sebastiano.ciacola.inspector.design.humanizeTokenKey
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.sim.SimClock
import dev.sebastiano.ciacola.ui.InspectorNumberField
import dev.sebastiano.ciacola.ui.InspectorRowDefaults
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.InspectorNumberFormat
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorSecondaryTextColor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.jetbrains.jewel.ui.component.CheckboxRow
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text

/**
 * Rewrites the payload of the particles node [target] with [transform], as one undo step (or as part
 * of the active slider gesture). [target] is the node the section shows, which is not always the
 * primary selection: that one can be absent on this build. Simulation settings belong to the whole slide, not to a beat: a beat
 * changes what the system does through `sim` builds, so these edits write the base node. A `change` in the
 * deck file can still set some of them. On a later build the edit then goes to every build, so that it also
 * shows there. On the first build it leaves the later builds alone, as every edit there does.
 */
internal fun DocumentElementInspectorController.editParticles(
    label: String,
    useActiveGesture: Boolean = false,
    target: NodeEditTarget?,
    transform: (ParticlesPayload) -> ParticlesPayload,
): Boolean {
    if (target == null || target.nodeIds.isEmpty()) return false
    return applyMutation(label, useActiveGesture) { doc ->
        val slide = doc.slides.firstOrNull { it.id == target.slideId }
        val onlyBeat = 0.takeIf { target.beat == 0 }
        target.nodeIds.fold(doc) { acc, id ->
            val anchorBeats = slide?.let { JsonMergePatch.referencedNodeAnchorBeats(it, id) }.orEmpty()
            DocumentThemeResolver.updateNodeInSlide(acc, target.slideId, id) { node ->
                val particles = node.particles ?: return@updateNodeInSlide node
                if (node.hasChangeOf("particles", onlyBeat)) {
                    editPayloadOnBuilds(node, "particles", onlyBeat, anchorBeats, { particlesJson(it.particles) }) { particlesJson(it.particles?.let(transform)) }
                } else {
                    node.copy(particles = transform(particles))
                }
            }
        }
    }
}

private fun particlesJson(particles: ParticlesPayload?): JsonObject? =
    particles?.let { Json.encodeToJsonElement(ParticlesPayload.serializer(), it).jsonObject }

/** Replaces the emitter [id] of the payload with [transform] applied to it. */
internal fun ParticlesPayload.withEmitter(id: String, transform: (ParticleEmitterSpec) -> ParticleEmitterSpec): ParticlesPayload =
    copy(emitters = emitters.map { if (it.id == id) transform(it) else it })

/** Replaces the field [id] of the payload with [transform] applied to it. */
internal fun ParticlesPayload.withField(id: String, transform: (ParticleFieldSpec) -> ParticleFieldSpec): ParticlesPayload =
    copy(fields = fields.map { if (it.id == id) transform(it) else it })

/**
 * The `particles` inspector: system settings (seed, budget, lifespan, gravity, drag, pre-warm and the
 * still point), one emitter and one field at a time, and the physics world. Edits apply to the
 * whole slide; the stage re-simulates from the start with the new settings. Seed, emitters and fields
 * belong to one system, so with several selected it edits the first one, and a note says so.
 */
@Composable
internal fun DocumentParticlesSection(controller: DocumentElementInspectorController, node: NodeSpec, targets: List<EditTarget>) {
    val particles = node.particles ?: return
    val defaults = ParticlesPayload()
    // The number fields write here, not to whatever is selected when a typed edit is saved.
    // Only this node: the section shows one system. The settings are those of the whole slide.
    val target = controller.nodeEditTarget(listOf(node.id))

    @Composable
    fun number(
        key: String,
        label: String,
        value: Double,
        range: ClosedFloatingPointRange<Float>,
        step: Float,
        default: Double? = null,
        format: InspectorNumberFormat = InspectorNumberFormat.forStep(step.toDouble()),
        // The emitter or field the row shows: a typed number stays with it when the row shows another one.
        part: String? = null,
        onSet: (Double, ParticlesPayload) -> ParticlesPayload,
    ) = DocumentNumberControl(
        label = label,
        value = value,
        range = range.start.toDouble()..range.endInclusive.toDouble(),
        format = format,
        step = step.toDouble(),
        tagPrefix = "particles-$key",
        controller = controller,
        onChanged = { v, inTx -> controller.editParticles("Edit particles $label", inTx, target) { onSet(v, it) } },
        onReset = default?.let { d -> fun() { controller.editParticles("Reset particles $label", target = target) { onSet(d, it) } } },
        editTarget = if (part == null) target else target to part,
        modified = default != null && value != default,
    )

    InspectorSection(title = "Particles", testTag = "ciacola-doc-particles-section") {
        Text(
            "Simulation settings apply to the whole slide; use sim animations to change them on a Build Step.",
            style = inspectorBodyStyle(),
            color = inspectorSecondaryTextColor(),
            modifier = Modifier.padding(start = InspectorRowDefaults.LabelInset, bottom = 4.dp).testTag("ciacola-particles-slide-note"),
        )
        if (targets.count { it.resolved.particles != null } > 1) {
            Text(
                "Only the first selected particle system changes.",
                style = inspectorBodyStyle(),
                color = inspectorSecondaryTextColor(),
                modifier = Modifier.padding(start = InspectorRowDefaults.LabelInset, bottom = 4.dp).testTag("ciacola-particles-first-only-note"),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("Seed ${particles.seed}", style = inspectorBodyStyle(), modifier = Modifier.weight(1f).padding(start = InspectorRowDefaults.LabelInset))
            OutlinedButton(
                enabled = LocalInspectorEnabled.current,
                onClick = { controller.editParticles("Reseed particles", target = target) { it.copy(seed = it.seed + 1) } },
                modifier = Modifier.testTag("ciacola-particles-reseed"),
            ) { Text("Reseed", style = inspectorBodyStyle()) }
        }
        number("maxParticles", "Max particles", particles.maxParticles.toDouble(), 100f..10_000f, 100f, defaults.maxParticles.toDouble(), InspectorNumberFormat.Count) { v, p ->
            p.copy(maxParticles = v.toInt())
        }
        number("lifespanMs", "Lifespan", particles.lifespanMs.toDouble(), 50f..20_000f, 50f, defaults.lifespanMs.toDouble(), InspectorNumberFormat.Duration) { v, p ->
            p.copy(lifespanMs = v.toInt())
        }
        val gravity = particles.gravity ?: ParticleGravity()
        number("gravity", "Gravity", gravity.strength, 0f..3000f, 10f, 0.0) { v, p ->
            p.copy(gravity = (p.gravity ?: ParticleGravity()).copy(strength = v))
        }
        number("gravityDirection", "Gravity angle", gravity.direction, -180f..180f, 1f, 90.0, InspectorNumberFormat.Angle) { v, p ->
            p.copy(gravity = (p.gravity ?: ParticleGravity()).copy(direction = v))
        }
        number("drag", "Drag", particles.drag, 0f..5f, 0.05f, 0.0) { v, p -> p.copy(drag = v) }
        // Pre-warm: how far the simulation has already run when the node appears (0 = appears empty).
        InspectorNumberField(
            value = particles.preRollMs.coerceIn(0, ParticlesDefaults.MAX_PRE_ROLL_MS),
            onValueChange = { v, inGesture -> controller.editParticles("Edit particles pre-warm", inGesture, target) { it.copy(preRollMs = v) } },
            editTarget = target,
            tag = "ciacola-particles-preRollMs",
            label = "Pre-warm",
            step = 100,
            range = 0..ParticlesDefaults.MAX_PRE_ROLL_MS,
            format = InspectorNumberFormat.Duration,
            enabled = LocalInspectorEnabled.current,
            onBeginGesture = { controller.beginGesture("Edit particles pre-warm") },
            onCommitGesture = { controller.commitGesture() },
        )
        val beatMs = particles.beatMs ?: SimClock.DEFAULT_BEAT_MS.toInt()
        number("stillMs", "Still", (particles.stillMs ?: SimClock.DEFAULT_STILL_MS.toInt()).toDouble(), 0f..beatMs.toFloat(), 50f, SimClock.DEFAULT_STILL_MS, InspectorNumberFormat.Duration) { v, p ->
            p.copy(stillMs = v.toInt())
        }

        if (particles.emitters.isNotEmpty()) {
            // By id: a reload can add or remove emitters before the one shown.
            var selected by remember(node.id) { mutableStateOf(particles.emitters.first().id) }
            val index = particles.emitters.indexOfFirst { it.id == selected }.coerceAtLeast(0)
            val emitter = particles.emitters[index]
            PickerRow("Emitter", "emitter", particles.emitters.map { InspectorDisplayNames.humanizeIdentifier(it.id) }, index) { selected = particles.emitters[it].id }
            number("emitter-rate", "Rate", emitter.rate, 0f..5000f, 10f, 0.0, part = emitter.id) { v, p -> p.withEmitter(emitter.id) { it.copy(rate = v) } }
            number("emitter-speed", "Speed", emitter.speed, 0f..2000f, 5f, 100.0, part = emitter.id) { v, p -> p.withEmitter(emitter.id) { it.copy(speed = v) } }
            number("emitter-direction", "Direction", emitter.direction, -180f..180f, 1f, -90.0, InspectorNumberFormat.Angle, part = emitter.id) { v, p ->
                p.withEmitter(emitter.id) { it.copy(direction = v) }
            }
            number("emitter-spread", "Spread", emitter.spread, 0f..360f, 1f, 0.0, InspectorNumberFormat.Angle, part = emitter.id) { v, p -> p.withEmitter(emitter.id) { it.copy(spread = v) } }
            number("emitter-size", "Size", emitter.size, 1f..120f, 0.5f, format = InspectorNumberFormat.Length, part = emitter.id) { v, p -> p.withEmitter(emitter.id) { it.copy(size = v) } }
            CheckRow("On at start", "emitter-active", emitter.active) { on ->
                controller.editParticles("Toggle emitter ${InspectorDisplayNames.humanizeIdentifier(emitter.id)}", target = target) { p -> p.withEmitter(emitter.id) { it.copy(active = on) } }
            }
        }

        if (particles.fields.isNotEmpty()) {
            var selected by remember(node.id) { mutableStateOf(particles.fields.first().id) }
            val index = particles.fields.indexOfFirst { it.id == selected }.coerceAtLeast(0)
            val field = particles.fields[index]
            PickerRow("Field", "field", particles.fields.map { "${InspectorDisplayNames.humanizeIdentifier(it.id)} (${humanizeTokenKey(it.kind)})" }, index) { selected = particles.fields[it].id }
            number("field-strength", "Strength", field.strength, 0f..2f, 0.01f, 1.0, part = field.id) { v, p -> p.withField(field.id) { it.copy(strength = v) } }
            field.force?.let { force ->
                // Below zero the force points the other way (an attractor repels), and an attractor's
                // force is small (2 by default), so its decimals show.
                number("field-force", "Force", force, -2000f..2000f, 1f, format = InspectorNumberFormat.plain(2), part = field.id) { v, p -> p.withField(field.id) { it.copy(force = v) } }
            }
        }

        val physics = particles.physics
        if (physics != null) {
            ChoiceRow("Ground", "ground", PhysicsGroundModes.ALL.toList(), physics.ground) { mode ->
                controller.editParticles("Set physics ground", target = target) { p -> p.copy(physics = p.physics?.copy(ground = mode)) }
            }
            number("iterations", "Iterations", physics.iterations.toDouble(), 1f..50f, 1f, ParticlePhysics().iterations.toDouble(), InspectorNumberFormat.Count) { v, p ->
                p.copy(physics = p.physics?.copy(iterations = v.toInt()))
            }
            CheckRow("Particles collide", "particlesCollide", physics.particlesCollide) { on ->
                controller.editParticles("Toggle particle collisions", target = target) { p -> p.copy(physics = p.physics?.copy(particlesCollide = on)) }
            }
            if (physics.particlesCollide) {
                number("particleBounce", "Particle bounce", physics.particleBounce, 0f..1f, 0.01f, 0.3) { v, p ->
                    p.copy(physics = p.physics?.copy(particleBounce = v))
                }
            }
            Text(
                "${physics.bodies.size} bodies, ${physics.constraints.size} constraints",
                style = inspectorBodyStyle(),
                color = inspectorSecondaryTextColor(),
                modifier = Modifier.padding(start = InspectorRowDefaults.LabelInset).testTag("ciacola-particles-physics-summary"),
            )
        }
    }
}

@Composable
private fun PickerRow(label: String, tag: String, choices: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    InspectorLabeledRow(label) {
        InspectorMenuComboBox(
            labelContent = { Text(choices.getOrElse(selected) { "" }, style = inspectorBodyStyle()) },
            enabled = LocalInspectorEnabled.current,
            modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).testTag("ciacola-particles-$tag"),
            content = {
                choices.forEachIndexed { i, choice ->
                    selectableItem(selected = i == selected, onClick = { onSelect(i) }) { Text(choice, style = inspectorBodyStyle()) }
                }
            },
        )
    }
}

@Composable
private fun ChoiceRow(label: String, tag: String, choices: List<String>, current: String, onSelect: (String) -> Unit) {
    val names = choices.map { humanizeTokenKey(it) }
    PickerRow(label, tag, names, choices.indexOf(current).coerceAtLeast(0)) { onSelect(choices[it]) }
}

@Composable
private fun CheckRow(label: String, tag: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight).padding(start = InspectorRowDefaults.LabelInset).testTag("ciacola-particles-$tag"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        CheckboxRow(text = label, checked = checked, onCheckedChange = onChange, textStyle = inspectorBodyStyle(), enabled = LocalInspectorEnabled.current)
    }
}
