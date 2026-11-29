package dev.sebastiano.ciacola.sim

/**
 * Struct-of-arrays storage for up to [capacity] live particles.
 *
 * Positions are in the particle node's local pixels, velocities in pixels per second, ages and
 * lifespans in seconds, rotations in degrees and spins in degrees per second. Particles stay in
 * spawn order (dead ones are compacted out without reordering), so overlapping particles never
 * swap their draw order.
 */
class ParticleStore(val capacity: Int) {
    var count: Int = 0
        internal set

    val x: FloatArray = FloatArray(capacity)
    val y: FloatArray = FloatArray(capacity)
    val vx: FloatArray = FloatArray(capacity)
    val vy: FloatArray = FloatArray(capacity)
    val age: FloatArray = FloatArray(capacity)
    val life: FloatArray = FloatArray(capacity)
    val rotation: FloatArray = FloatArray(capacity)
    val spin: FloatArray = FloatArray(capacity)
    val size: FloatArray = FloatArray(capacity)

    /** Index of the emitter that spawned each particle. */
    val emitter: IntArray = IntArray(capacity)

    /** Spawn serial within its emitter; with [emitter] it identifies the particle. */
    val serial: IntArray = IntArray(capacity)

    /** Base ARGB colour picked at spawn. */
    val color: IntArray = IntArray(capacity)

    /** Normalised age (`0..1`) of particle [i]. */
    fun lifeProgress(i: Int): Float {
        val l = life[i]
        return if (l <= 0f) 1f else (age[i] / l).coerceIn(0f, 1f)
    }

    /** Appends a particle and returns its index, or `-1` when the store is full. */
    internal fun add(): Int {
        if (count >= capacity) return -1
        return count++
    }

    /** Removes particles whose age reached their lifespan, keeping the others in order. */
    internal fun compactDead() {
        var write = 0
        for (read in 0 until count) {
            if (age[read] >= life[read]) continue
            if (write != read) moveParticle(read, write)
            write++
        }
        count = write
    }

    private fun moveParticle(from: Int, to: Int) {
        x[to] = x[from]
        y[to] = y[from]
        vx[to] = vx[from]
        vy[to] = vy[from]
        age[to] = age[from]
        life[to] = life[from]
        rotation[to] = rotation[from]
        spin[to] = spin[from]
        size[to] = size[from]
        emitter[to] = emitter[from]
        serial[to] = serial[from]
        color[to] = color[from]
    }

    /** Replaces this store's particles with [other]'s (which must fit in [capacity]). */
    internal fun copyFrom(other: ParticleStore) {
        val n = other.count
        require(n <= capacity) { "Cannot copy $n particles into a store of $capacity" }
        other.x.copyInto(x, 0, 0, n)
        other.y.copyInto(y, 0, 0, n)
        other.vx.copyInto(vx, 0, 0, n)
        other.vy.copyInto(vy, 0, 0, n)
        other.age.copyInto(age, 0, 0, n)
        other.life.copyInto(life, 0, 0, n)
        other.rotation.copyInto(rotation, 0, 0, n)
        other.spin.copyInto(spin, 0, 0, n)
        other.size.copyInto(size, 0, 0, n)
        other.emitter.copyInto(emitter, 0, 0, n)
        other.serial.copyInto(serial, 0, 0, n)
        other.color.copyInto(color, 0, 0, n)
        count = n
    }

    /** A tightly sized copy, used for checkpoints. */
    internal fun compactCopy(): ParticleStore = ParticleStore(count).also { it.copyFrom(this) }

    /** Approximate heap size of this store's arrays, in bytes. */
    val byteSize: Long get() = capacity.toLong() * FIELDS * 4L

    /** Order-sensitive hash of every particle's state, for determinism checks. */
    fun contentHash(): Long {
        var h = 1125899906842597L
        for (i in 0 until count) {
            h = 31 * h + x[i].toRawBits()
            h = 31 * h + y[i].toRawBits()
            h = 31 * h + vx[i].toRawBits()
            h = 31 * h + vy[i].toRawBits()
            h = 31 * h + age[i].toRawBits()
            h = 31 * h + rotation[i].toRawBits()
            h = 31 * h + emitter[i]
            h = 31 * h + serial[i]
        }
        return 31 * h + count
    }

    private companion object {
        const val FIELDS = 12
    }
}
