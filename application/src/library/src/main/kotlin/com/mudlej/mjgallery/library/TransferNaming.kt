package com.mudlej.mjgallery.library

import java.io.IOException

internal fun numberedTransferName(name: String, number: Int): String {
    require(number >= 0)
    if (number == 0) return name
    val dot = transferExtensionIndex(name)
    return "${name.substring(0, dot)} ($number)${name.substring(dot)}"
}

internal fun transferNamePrefix(name: String): String =
    name.substring(0, transferExtensionIndex(name)).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"

internal fun availableTransferName(original: String, taken: Set<String>, existsOnDisk: (String) -> Boolean): String {
    val names = taken.mapTo(HashSet(), ::transferNameCase)
    for (suffix in 0..9999) {
        val name = numberedTransferName(original, suffix)
        if (transferNameCase(name) !in names && !existsOnDisk(name)) return name
    }
    throw IOException("No unused filename")
}

private fun transferExtensionIndex(name: String) = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length

private fun transferNameCase(name: String) = buildString(name.length) {
    for (character in name) append(if (character in 'A'..'Z') character + 32 else character)
}
