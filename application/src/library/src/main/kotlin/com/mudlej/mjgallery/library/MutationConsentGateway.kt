package com.mudlej.mjgallery.library

import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.provider.MediaStore
import arrow.core.Either
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

interface MutationConsentGateway {
    suspend fun create(action: MutationAction, uris: List<String>): Either<MutationFailure, IntentSender>
}

class AndroidMutationConsentGateway @Inject constructor(
    @ApplicationContext private val context: Context,
) : MutationConsentGateway {
    override suspend fun create(action: MutationAction, uris: List<String>): Either<MutationFailure, IntentSender> {
        require(uris.isNotEmpty() && uris.size <= 2_000)
        return try {
            val parsed = uris.map(Uri::parse)
            val pending = when (action) {
                MutationAction.TRASH -> MediaStore.createTrashRequest(context.contentResolver, parsed, true)
                MutationAction.RESTORE -> MediaStore.createTrashRequest(context.contentResolver, parsed, false)
                MutationAction.PERMANENT_DELETE -> MediaStore.createDeleteRequest(context.contentResolver, parsed)
            }
            Either.Right(pending.intentSender)
        } catch (_: SecurityException) {
            Either.Left(MutationFailure.UNAVAILABLE)
        } catch (_: IllegalArgumentException) {
            Either.Left(MutationFailure.SOURCE_CHANGED)
        }
    }
}
