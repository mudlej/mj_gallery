package com.mudlej.mjgallery.domain.diagnostics

import arrow.core.Either
import arrow.core.left
import arrow.core.right

private const val MAX_OPAQUE_ID_LENGTH = 64
private val OPAQUE_ID_PATTERN = Regex("[A-Za-z0-9_-]+")

enum class OpaqueIdentifierFailure {
    EMPTY,
    TOO_LONG,
    INVALID_CHARACTER,
}

@JvmInline
value class DiagnosticId private constructor(val value: String) {
    companion object {
        fun create(value: String): Either<OpaqueIdentifierFailure, DiagnosticId> =
            validateOpaqueIdentifier(value).map(::DiagnosticId)
    }
}

@JvmInline
value class OperationId private constructor(val value: String) {
    companion object {
        fun create(value: String): Either<OpaqueIdentifierFailure, OperationId> =
            validateOpaqueIdentifier(value).map(::OperationId)
    }
}

private fun validateOpaqueIdentifier(value: String): Either<OpaqueIdentifierFailure, String> = when {
    value.isEmpty() -> OpaqueIdentifierFailure.EMPTY.left()
    value.length > MAX_OPAQUE_ID_LENGTH -> OpaqueIdentifierFailure.TOO_LONG.left()
    !OPAQUE_ID_PATTERN.matches(value) -> OpaqueIdentifierFailure.INVALID_CHARACTER.left()
    else -> value.right()
}
