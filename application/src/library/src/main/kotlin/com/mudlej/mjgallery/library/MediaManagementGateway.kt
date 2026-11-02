package com.mudlej.mjgallery.library

import android.content.Context
import android.os.Build
import android.provider.MediaStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

fun interface MediaManagementGateway {
    fun requiresGrant(): Boolean
}

@Singleton
class AndroidMediaManagementGateway @Inject constructor(
    @ApplicationContext private val context: Context,
) : MediaManagementGateway {
    override fun requiresGrant(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !MediaStore.canManageMedia(context)
}
