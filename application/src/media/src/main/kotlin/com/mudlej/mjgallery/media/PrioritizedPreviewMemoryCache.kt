package com.mudlej.mjgallery.media

import coil3.Image
import coil3.memory.MemoryCache

internal const val PREVIEW_COVER_MEMORY_SHARE = 0.4
private const val PREVIEW_COVER_KEY_LIMIT = 4_096
private const val PREVIEW_RENDITION_SOURCE_LIMIT = 4_096
internal const val PREVIEW_KEY_PREFIX = "mj-preview-v1|"
internal const val PREVIEW_VERSION_MARKER = "|webp-v1-api"

internal class PreviewCoverKeys {
    private val keys = object : LinkedHashMap<String, Unit>(256, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?) = size > PREVIEW_COVER_KEY_LIMIT
    }

    @Synchronized fun add(key: String) { keys[key] = Unit }
    @Synchronized operator fun contains(key: String): Boolean = keys.containsKey(key)
}

internal class PreviewRenditionIndex {
    private val entries = object : LinkedHashMap<String, LinkedHashSet<Int>>(128, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LinkedHashSet<Int>>?) =
            size > PREVIEW_RENDITION_SOURCE_LIMIT
    }

    @Synchronized fun sizes(stem: String): List<Int> = entries[stem]?.toList().orEmpty()

    fun record(key: String) {
        if (!key.startsWith(PREVIEW_KEY_PREFIX)) return
        val version = key.indexOf(PREVIEW_VERSION_MARKER).takeIf { it > 0 } ?: return
        val sizeStart = key.lastIndexOf('|', version - 1) + 1
        val size = key.substring(sizeStart, version).toIntOrNull() ?: return
        record(key.substring(0, sizeStart) + key.substring(version), size)
    }

    @Synchronized private fun record(stem: String, size: Int) {
        val sizes = entries.getOrPut(stem) { linkedSetOf() }
        if (size in sizes) return
        if (sizes.size == 8) sizes.remove(sizes.first())
        sizes.add(size)
    }

    @Synchronized fun forget(stem: String, size: Int) {
        entries[stem]?.let { if (it.remove(size) && it.isEmpty()) entries.remove(stem) }
    }

    @Synchronized fun clear() = entries.clear()
}

internal fun MemoryCache.renditions(prefix: String, suffix: String): List<Pair<Int, Image>> {
    val index = (this as? PrioritizedPreviewMemoryCache)?.renditions ?: return emptyList()
    val stem = prefix + suffix
    return index.sizes(stem).mapNotNull { size ->
        this[MemoryCache.Key(prefix + size + suffix)]?.let { size to it.image } ?: run { index.forget(stem, size); null }
    }
}

internal class PrioritizedPreviewMemoryCache(
    private val others: MemoryCache,
    private val coverKeys: PreviewCoverKeys,
) : MemoryCache {
    private val covers = MemoryCache.Builder().maxSizeBytes(coverBudget(others.maxSize)).build()
    val renditions = PreviewRenditionIndex()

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
        renditions.record(key.key)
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
        renditions.clear()
    }

    private fun coverBudget(total: Long) = (total * PREVIEW_COVER_MEMORY_SHARE).toLong()
}
