package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.library.MediaManagementGateway
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class MediaManagementViewModelTest {
    @Test fun `cancelled settings remains gated and permits only an explicit new request`() {
        val model = MediaManagementViewModel(MediaManagementGateway { true })
        assertTrue(model.state.value.required)
        assertTrue(model.beginRequest())
        assertFalse(model.beginRequest())
        model.refresh()
        assertTrue(model.state.value.required)
        assertFalse(model.state.value.openingSettings)
        assertTrue(model.beginRequest())
    }

    @Test fun `grant revocation and recreation use current platform authority`() {
        var required = true
        val gateway = MediaManagementGateway { required }
        val model = MediaManagementViewModel(gateway)
        model.beginRequest()
        required = false
        model.refresh()
        assertFalse(model.state.value.required)
        assertFalse(model.beginRequest())
        required = true
        model.refresh()
        assertTrue(model.state.value.required)
        assertTrue(MediaManagementViewModel(gateway).state.value.required)
    }

    @Test fun `unavailable settings stays gated with a retryable action`() {
        val model = MediaManagementViewModel(MediaManagementGateway { true })
        model.beginRequest()
        model.launchFailed()
        assertTrue(model.state.value.required)
        assertTrue(model.state.value.settingsUnavailable)
        assertFalse(model.state.value.openingSettings)
        assertTrue(model.beginRequest())
        assertFalse(model.state.value.settingsUnavailable)
    }
}
