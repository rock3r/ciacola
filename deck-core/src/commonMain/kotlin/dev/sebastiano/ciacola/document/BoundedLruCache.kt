package dev.sebastiano.ciacola.document

/**
 * Returns a map that iterates in access order and drops its least recently used entry as soon as
 * it holds more than [maxEntries] entries. Every read of an entry counts as an access.
 */
internal expect fun <K : Any, V : Any> newAccessOrderedLruMap(maxEntries: Int): MutableMap<K, V>

/**
 * A thread-safe, size-bounded, least-recently-used cache.
 *
 * A hit costs one hash lookup and a miss with eviction costs one insert, because the backing map
 * keeps the access order itself. Keys must hash cheaply (see [StructuralIntKey]): every lookup and
 * every eviction hashes a key, and all of them run under one lock.
 */
internal class BoundedLruCache<K : Any, V : Any>(val maxEntries: Int) {
    private val lock = Any()
    private val entries: MutableMap<K, V> = newAccessOrderedLruMap(maxEntries)

    init {
        require(maxEntries > 0) { "maxEntries must be positive, was $maxEntries" }
    }

    val size: Int get() = withDocumentLock(lock) { entries.size }

    fun get(key: K): V? = withDocumentLock(lock) { entries[key] }

    fun put(key: K, value: V) {
        withDocumentLock(lock) { entries[key] = value }
    }

    fun clear() {
        withDocumentLock(lock) { entries.clear() }
    }

    /** The keys from least to most recently used. For tests. */
    internal fun keysInAccessOrderForTesting(): List<K> = withDocumentLock(lock) { entries.keys.toList() }
}

/**
 * A cache key that compares [value] by structure, paired with an [index] (a beat or a build index).
 *
 * [value] is usually a whole [NodeSpec] or [SlideSpec]. Their generated `hashCode` walks every
 * field, including large JSON payloads, so the key computes it once, when it is created, and keeps
 * it. Equality compares the cheap parts first and the value only when the hashes already match.
 */
internal class StructuralIntKey<T : Any>(
    val value: T,
    val index: Int,
    valueHash: Int = value.hashCode(),
) {
    private val hash: Int = 31 * valueHash + index

    override fun hashCode(): Int = hash

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is StructuralIntKey<*>) return false
        return hash == other.hash && index == other.index && (value === other.value || value == other.value)
    }

    override fun toString(): String = "StructuralIntKey(index=$index, hash=$hash)"
}
