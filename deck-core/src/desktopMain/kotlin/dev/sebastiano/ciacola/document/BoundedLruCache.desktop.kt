package dev.sebastiano.ciacola.document

internal actual fun <K : Any, V : Any> newAccessOrderedLruMap(maxEntries: Int): MutableMap<K, V> =
    object : java.util.LinkedHashMap<K, V>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > maxEntries
    }
