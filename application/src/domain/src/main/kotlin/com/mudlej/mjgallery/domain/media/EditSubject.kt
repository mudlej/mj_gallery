package com.mudlej.mjgallery.domain.media

sealed interface EditSubject {
    val kind: MediaKind
    val displayName: String
    val mimeType: String

    data class Library(val tile: MediaTile) : EditSubject {
        override val kind: MediaKind get() = tile.key.kind
        override val displayName: String get() = tile.displayName
        override val mimeType: String get() = tile.mimeType
    }

    data class Imported(
        val path: String,
        override val displayName: String,
        override val kind: MediaKind,
        override val mimeType: String,
        val size: Long,
        val modifiedMillis: Long,
        val capturedAtMillis: Long? = null,
    ) : EditSubject
}

val EditSubject.libraryTile: MediaTile? get() = (this as? EditSubject.Library)?.tile
