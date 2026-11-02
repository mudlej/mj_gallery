package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.ViewModel
import com.mudlej.mjgallery.library.MediaManagementGateway
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class MediaManagementState(
    val required: Boolean,
    val openingSettings: Boolean = false,
    val settingsUnavailable: Boolean = false,
)

@HiltViewModel
class MediaManagementViewModel @Inject constructor(
    private val gateway: MediaManagementGateway,
) : ViewModel() {
    private val mutableState = MutableStateFlow(MediaManagementState(gateway.requiresGrant()))
    val state = mutableState.asStateFlow()

    fun refresh() { mutableState.value = MediaManagementState(gateway.requiresGrant()) }

    internal fun beginRequest(): Boolean {
        if (!state.value.required || state.value.openingSettings) return false
        mutableState.value = state.value.copy(openingSettings = true, settingsUnavailable = false)
        return true
    }

    internal fun launchFailed() {
        mutableState.value = state.value.copy(openingSettings = false, settingsUnavailable = true)
    }
}
