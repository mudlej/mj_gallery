package com.mudlej.mjgallery.media.edit.session

import java.util.TreeMap

class HistoryLine<T>(private val limit: Int) {
    private val entries = TreeMap<Int, T>()

    val first: Int? get() = entries.firstKeyOrNull()
    val last: Int? get() = entries.lastKeyOrNull()
    val size: Int get() = entries.size
    val values: Collection<T> get() = entries.values

    operator fun get(position: Int): T? = entries[position]

    fun contains(position: Int) = entries.containsKey(position)

    fun entries(): List<Pair<Int, T>> = entries.map { it.key to it.value }

    fun append(position: Int, value: T): Boolean {
        if (position < 0 || entries.isNotEmpty() && !entries.containsKey(position - 1)) return false
        entries.tailMap(position, true).clear()
        entries.headMap(position - limit, false).clear()
        entries[position] = value
        return true
    }

    private fun TreeMap<Int, T>.firstKeyOrNull(): Int? = if (isEmpty()) null else firstKey()
    private fun TreeMap<Int, T>.lastKeyOrNull(): Int? = if (isEmpty()) null else lastKey()
}
