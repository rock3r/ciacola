package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticleEmitterSpec
import dev.sebastiano.ciacola.document.ParticleFieldSpec
import dev.sebastiano.ciacola.document.ParticleGravity
import dev.sebastiano.ciacola.document.ParticlePhysics
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.PhysicsGroundModes
import dev.sebastiano.ciacola.inspector.design.FlatCollapsibleSection
import dev.sebastiano.ciacola.inspector.design.humanizeTokenKey
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.sim.SimClock
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.formatSteppedFloatLabel
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorSecondaryTextColor
import org.jetbrains.jewel.ui.component.Checkbox
import org.jetbrains.jewel.ui.component.Dropdown
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text

/**
 * Rewrites the selected particles node's payload with [transform], as one undo step (or as part of
 * the active slider gesture). Simulation settings belong to the whole slide, not to a beat: a beat
 * changes what the system does through `sim` builds, so these edits always write the base node.
 */
internal fun DocumentElementInspectorController.editParticles(
    label: String,
    useActiveGesture: Boolean = false,
    transform: (ParticlesPayload) -> ParticlesPayload,
): Boolean {
    val slideId = activeSlide()?.id ?: return false
    val nodeId = selectedNodeId ?: return false
    return applyMutation(label, useActiveGesture) { doc ->
        DocumentThemeResolver.updateNodeInSlide(doc, slideId, nodeId) { node ->
            val particles = node.particles ?: return@updateNodeInSlide node
            node.copy(particles = transform(particles))
        }
    }
}

/** Replaces emitter [index] of the payload with [transform] applied to it. */
internal fun ParticlesPayload.withEmitter(index: Int, transform: (ParticleEmitterSpec) -> ParticleEmitterSpec): ParticlesPayload =
    if (index !in emitters.indices) this else copy(emitters = emitters.mapIndexed { i, e -> if (i == index) transform(e) else e })

/** Replaces field [index] of the payload with [transform] applied to it. */
internal fun ParticlesPayload.withField(index: Int, transform: (ParticleFieldSpec) -> ParticleFieldSpec): ParticlesPayload =
    if (index !in fields.indices) this else copy(fields = fields.mapIndexed { i, f -> if (i == index) transform(f) else f })

/**
 * The `particles` inspector: system settings (seed, budget, lifespan, gravity, drag, pre-roll and the
 * still point), one emitter and one field at a time, and the physics world. Edits apply to the
 * whole slide; the stage re-simulates from the start with the new settings.
 */
@Composable
internal fun DocumentParticlesSection(controller: DocumentElementInspectorController, node: NodeSpec) {
    val particles = node.particles ?: return
    val defaults = ParticlesPayload()

    @Composable
    fun slider(
        key: String,
        label: String,
        value: Double,
        range: ClosedFloatingPointRange<Float>,
        step: Float,
        default: Double? = null,
        onSet: (Double, ParticlesPayload) -> ParticlesPayload,
    ) = DocumentSliderControl(
        label = label,
        value = value.toFloat(),
        valueRange = range,
        valueLabel = formatSteppedFloatLabel(value.toFloat(), step),
        tagPrefix = "particles-$key",
        controller = controller,
        step = step,
        formatValue = { formatSteppedFloatLabel(it, step) },
        onChanged = { v, inTx -> controller.editParticles("Edit particles $label", inTx) { onSet(v.toDouble(), it) } },
        onReset = default?.let { d -> fun() { controller.editParticles("Reset particles $label") { onSet(d, it) } } },
        onApplyAll = null,
        modified = default != null && value != default,
    )

    FlatCollapsibleSection(title = "Particles", testTag = "ciacola-doc-particles-section") {
        Text(
            "Simulation settings apply to the whole slide; use sim animations to change them on a build step.",
            style = inspectorBodyStyle(),
            color = inspectorSecondaryTextColor(),
            modifier = Modifier.padding(start = 9.dp, bottom = 4.dp).testTag("ciacola-particles-slide-note"),
        )
        Row(
            modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("Seed ${particles.seed}", style = inspectorBodyStyle(), modifier = Modifier.weight(1f).padding(start = 9.dp))
            OutlinedButton(
                enabled = LocalInspectorEnabled.current,
                onClick = { controller.editParticles("Reseed particles") { it.copy(seed = it.seed + 1) } },
                modifier = Modifier.testTag("ciacola-particles-reseed"),
            ) { Text("Reseed", style = inspectorBodyStyle()) }
        }
        slider("maxParticles", "Max particles", particles.maxParticles.toDouble(), 100f..10_000f, 100f, defaults.maxParticles.toDouble()) { v, p ->
            p.copy(maxParticles = v.toInt())
        }
        slider("lifespanMs", "Lifespan ms", particles.lifespanMs.toDouble(), 50f..20_000f, 50f, defaults.lifespanMs.toDouble()) { v, p ->
            p.copy(lifespanMs = v.toInt())
        }
        val gravity = particles.gravity ?: ParticleGravity()
        slider("gravity", "Gravity", gravity.strength, 0f..3000f, 10f, 0.0) { v, p ->
            p.copy(gravity = (p.gravity ?: ParticleGravity()).copy(strength = v))
        }
        slider("gravityDirection", "Gravity dir", gravity.direction, -180f..180f, 1f, 90.0) { v, p ->
            p.copy(gravity = (p.gravity ?: ParticleGravity()).copy(direction = v))
        }
        slider("drag", "Drag", particles.drag, 0f..5f, 0.05f, 0.0) { v, p -> p.copy(drag = v) }
        slider("preRollMs", "Pre-roll ms", particles.preRollMs.toDouble(), 0f..10_000f, 50f, 0.0) { v, p ->
            p.copy(preRollMs = v.toInt())
        }
        val beatMs = particles.beatMs ?: SimClock.DEFAULT_BEAT_MS.toInt()
        slider("stillMs", "Still ms", (particles.stillMs ?: SimClock.DEFAULT_STILL_MS.toInt()).toDouble(), 0f..beatMs.toFloat(), 50f, SimClock.DEFAULT_STILL_MS) { v, p ->
            p.copy(stillMs = v.toInt())
        }

        if (particles.emitters.isNotEmpty()) {
            var selected by remember(node.id) { mutableIntStateOf(0) }
            val index = selected.coerceIn(0, particles.emitters.lastIndex)
            val emitter = particles.emitters[index]
            PickerRow("Emitter", "emitter", particles.emitters.map { it.id }, index) { selected = it }
            slider("emitter-rate", "Rate", emitter.rate, 0f..5000f, 10f, 0.0) { v, p -> p.withEmitter(index) { it.copy(rate = v) } }
            slider("emitter-speed", "Speed", emitter.speed, 0f..2000f, 5f, 100.0) { v, p -> p.withEmitter(index) { it.copy(speed = v) } }
            slider("emitter-direction", "Direction", emitter.direction, -180f..180f, 1f, -90.0) { v, p ->
                p.withEmitter(index) { it.copy(direction = v) }
            }
            slider("emitter-spread", "Spread", emitter.spread, 0f..360f, 1f, 0.0) { v, p -> p.withEmitter(index) { it.copy(spread = v) } }
            slider("emitter-size", "Size", emitter.size, 1f..120f, 0.5f) { v, p -> p.withEmitter(index) { it.copy(size = v) } }
            CheckRow("On at start", "emitter-active", emitter.active) { on ->
                controller.editParticles("Toggle emitter ${emitter.id}") { p -> p.withEmitter(index) { it.copy(active = on) } }
            }
        }

        if (particles.fields.isNotEmpty()) {
            var selected by remember(node.id) { mutableIntStateOf(0) }
            val index = selected.coerceIn(0, particles.fields.lastIndex)
            val field = particles.fields[index]
            PickerRow("Field", "field", particles.fields.map { "${it.id} (${humanizeTokenKey(it.kind)})" }, index) { selected = it }
            slider("field-strength", "Strength", field.strength, 0f..2f, 0.01f, 1.0) { v, p -> p.withField(index) { it.copy(strength = v) } }
            field.force?.let { force ->
                slider("field-force", "Force", force, 0f..2000f, 1f) { v, p -> p.withField(index) { it.copy(force = v) } }
            }
        }

        val physics = particles.physics
        if (physics != null) {
            ChoiceRow("Ground", "ground", PhysicsGroundModes.ALL.toList(), physics.ground) { mode ->
                controller.editParticles("Set physics ground") { p -> p.copy(physics = p.physics?.copy(ground = mode)) }
            }
            slider("iterations", "Iterations", physics.iterations.toDouble(), 1f..50f, 1f, ParticlePhysics().iterations.toDouble()) { v, p ->
                p.copy(physics = p.physics?.copy(iterations = v.toInt()))
            }
            CheckRow("Particles collide", "particlesCollide", physics.particlesCollide) { on ->
                controller.editParticles("Toggle particle collisions") { p -> p.copy(physics = p.physics?.copy(particlesCollide = on)) }
            }
            if (physics.particlesCollide) {
                slider("particleBounce", "Particle bounce", physics.particleBounce, 0f..1f, 0.01f, 0.3) { v, p ->
                    p.copy(physics = p.physics?.copy(particleBounce = v))
                }
            }
            Text(
                "${physics.bodies.size} bodies, ${physics.constraints.size} constraints",
                style = inspectorBodyStyle(),
                color = inspectorSecondaryTextColor(),
                modifier = Modifier.padding(start = 9.dp).testTag("ciacola-particles-physics-summary"),
            )
        }
    }
}

@Composable
private fun PickerRow(label: String, tag: String, choices: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight).padding(start = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(label, style = inspectorBodyStyle(), color = inspectorSecondaryTextColor(), modifier = Modifier.width(72.dp))
        Dropdown(
            enabled = LocalInspectorEnabled.current,
            modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).testTag("ciacola-particles-$tag"),
            menuContent = {
                choices.forEachIndexed { i, choice ->
                    selectableItem(selected = i == selected, onClick = { onSelect(i) }) { Text(choice, style = inspectorBodyStyle()) }
                }
            },
        ) { Text(choices.getOrElse(selected) { "" }, style = inspectorBodyStyle()) }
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
        modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight).padding(start = 9.dp).testTag("ciacola-particles-$tag"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Checkbox(checked = checked, onCheckedChange = onChange, modifier = Modifier.semantics { contentDescription = label })
        Text(label, style = inspectorBodyStyle())
    }
}
