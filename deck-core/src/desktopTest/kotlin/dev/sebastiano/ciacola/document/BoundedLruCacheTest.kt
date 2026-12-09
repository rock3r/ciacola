package dev.sebastiano.ciacola.document

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

class BoundedLruCacheTest {

    /** A value whose `hashCode` counts its calls, standing in for a deep [NodeSpec]. */
    private class CountingValue(val payload: String, val hashCalls: AtomicInteger) {
        override fun hashCode(): Int {
            hashCalls.incrementAndGet()
            return payload.hashCode()
        }

        override fun equals(other: Any?): Boolean = other is CountingValue && payload == other.payload
    }

    @Test
    fun getReturnsWhatPutStoredAndPutReplacesTheValue() {
        val cache = BoundedLruCache<String, Int>(maxEntries = 4)
        assertNull(cache.get("a"))
        cache.put("a", 1)
        cache.put("b", 2)
        assertEquals(1, cache.get("a"))
        assertEquals(2, cache.get("b"))
        cache.put("a", 10)
        assertEquals(10, cache.get("a"))
        assertEquals(2, cache.size)
        cache.clear()
        assertEquals(0, cache.size)
        assertNull(cache.get("a"))
    }

    @Test
    fun evictsTheLeastRecentlyUsedEntryAndCountsReadsAsUse() {
        val cache = BoundedLruCache<String, Int>(maxEntries = 3)
        cache.put("a", 1)
        cache.put("b", 2)
        cache.put("c", 3)
        // Reading "a" makes "b" the least recently used entry.
        assertEquals(1, cache.get("a"))
        cache.put("d", 4)
        assertNull(cache.get("b"))
        assertEquals(listOf("c", "a", "d"), cache.keysInAccessOrderForTesting())
        // Replacing a value is a use too.
        cache.put("c", 30)
        cache.put("e", 5)
        assertNull(cache.get("a"))
        assertEquals(listOf("d", "c", "e"), cache.keysInAccessOrderForTesting())
        assertEquals(3, cache.size)
    }

    @Test
    fun rejectsANonPositiveBound() {
        assertFailsWith<IllegalArgumentException> { BoundedLruCache<String, Int>(maxEntries = 0) }
    }

    @Test
    fun structuralKeyHashesItsValueOnceThroughLookupsAndEvictions() {
        val calls = AtomicInteger()
        val cache = BoundedLruCache<StructuralIntKey<CountingValue>, Int>(maxEntries = 2)
        val first = StructuralIntKey(CountingValue("first", calls), 0)
        assertEquals(1, calls.get(), "The key hashes its value when it is created")

        cache.put(first, 1)
        repeat(100) { assertEquals(1, cache.get(first)) }
        // Two more keys evict `first`, which hashes it again in the backing map.
        cache.put(StructuralIntKey(CountingValue("second", calls), 0), 2)
        cache.put(StructuralIntKey(CountingValue("third", calls), 0), 3)
        assertNull(cache.get(first))
        first.hashCode()

        assertEquals(3, calls.get(), "Each value is hashed once, at key creation, never again")
    }

    @Test
    fun structuralKeysMatchEqualValuesAtTheSameIndexOnly() {
        val calls = AtomicInteger()
        val a = StructuralIntKey(CountingValue("node", calls), 1)
        val sameValueOtherInstance = StructuralIntKey(CountingValue("node", calls), 1)
        val otherIndex = StructuralIntKey(CountingValue("node", calls), 2)
        val otherValue = StructuralIntKey(CountingValue("other", calls), 1)
        assertEquals(a, sameValueOtherInstance)
        assertEquals(a.hashCode(), sameValueOtherInstance.hashCode())
        assertNotEquals(a, otherIndex)
        assertNotEquals(a, otherValue)
        // A precomputed hash is used as given.
        assertEquals(31 * 7 + 1, StructuralIntKey(CountingValue("node", calls), 1, valueHash = 7).hashCode())
    }

    @Test
    fun staysBoundedAndConsistentUnderConcurrentUse() {
        val cache = BoundedLruCache<Int, Int>(maxEntries = 64)
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val failures = AtomicInteger()
        repeat(8) { worker ->
            pool.execute {
                start.await()
                repeat(20_000) { i ->
                    val key = (i * 31 + worker) % 200
                    cache.put(key, key * 2)
                    val read = cache.get(key)
                    if (read != null && read != key * 2) failures.incrementAndGet()
                }
            }
        }
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS))
        assertEquals(0, failures.get())
        assertTrue(cache.size <= 64, "size ${cache.size} exceeds the bound")
    }

    @Test
    fun aReloadedNodeResolvesFromTheStructuralCacheWithoutANewRoundTrip() {
        JsonMergePatch.clearCachesForTesting()
        val node = NodeSpec(
            id = "big",
            specimen = SpecimenPayload(
                ref = "demo.big",
                params = mapOf(
                    "points" to buildJsonArray { repeat(500) { add(kotlinx.serialization.json.JsonPrimitive(it)) } },
                    "nested" to buildJsonObject { repeat(50) { putJsonObject("k$it") { put("v", it) } } },
                ),
            ),
            builds = listOf(Build.Change(beat = 1, set = buildJsonObject { put("opacity", 0.5) })),
        )
        val resolved = JsonMergePatch.resolveNodeAtBeat(node, 1)
        assertEquals(0.5, resolved.opacity)
        val roundTrips = JsonMergePatch.cacheStatsForTesting().jsonRoundTrips

        // A reload decodes the file again: equal content, new objects.
        val reloaded = JsonMergePatch.strictJson.decodeFromJsonElement(
            NodeSpec.serializer(),
            JsonMergePatch.strictJson.encodeToJsonElement(NodeSpec.serializer(), node),
        )
        assertTrue(reloaded !== node && reloaded == node)
        repeat(3) { assertEquals(resolved, JsonMergePatch.resolveNodeAtBeat(reloaded, 1)) }
        assertEquals(roundTrips, JsonMergePatch.cacheStatsForTesting().jsonRoundTrips)
    }
}
