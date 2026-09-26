package com.mudlej.mjgallery.media

import coil3.memory.MemoryCache

internal const val PREVIEW_COVER_MEMORY_SHARE = 0.4
private const val PREVIEW_COVER_KEY_LIMIT = 4_096

internal class PreviewCoverKeys {
    private val keys = object : LinkedHashMap<String, Unit>(256, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?) = size > PREVIEW_COVER_KEY_LIMIT
    }

    @Synchronized fun add(key: String) { keys[key] = Unit }
    @Synchronized operator fun contains(key: String): Boolean = keys.containsKey(key)
}

internal class PrioritizedPreviewMemoryCache(
    private val others: MemoryCache,
    private val coverKeys: PreviewCoverKeys,
) : MemoryCache {
    private val covers = MemoryCache.Builder().maxSizeBytes(coverBudget(others.maxSize)).build()

    override val size: Long get() = covers.size + others.size
    override var maxSize: Long
        get() = others.maxSize
        set(value) {
            others.maxSize = value
            covers.maxSize = coverBudget(value)
            others.trimToSize((value - covers.size).coerceAtLeast(0))
        }
    override val initialMaxSize: Long get() = others.initialMaxSize
    override val keys: Set<MemoryCache.Key> get() = covers.keys + others.keys

    override fun get(key: MemoryCache.Key): MemoryCache.Value? = covers[key] ?: others[key]

    override fun set(key: MemoryCache.Key, value: MemoryCache.Value) {
        if (key.key in coverKeys) {
            others.remove(key)
            covers[key] = value
        } else {
            covers.remove(key)
            others[key] = value
        }
        others.trimToSize((maxSize - covers.size).coerceAtLeast(0))
    }

    override fun remove(key: MemoryCache.Key): Boolean = covers.remove(key) or others.remove(key)

    override fun trimToSize(size: Long) {
        others.trimToSize((size - covers.size).coerceAtLeast(0))
        if (this.size > size) covers.trimToSize(size.coerceAtLeast(0))
    }

    override fun clear() {
        covers.clear()
        others.clear()
    }

    private fun coverBudget(total: Long) = (total * PREVIEW_COVER_MEMORY_SHARE).toLong()
}
