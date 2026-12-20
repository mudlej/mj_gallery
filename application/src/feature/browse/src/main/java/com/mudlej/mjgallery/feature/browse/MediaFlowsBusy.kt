package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun mediaFlowsBusy(
    details: MediaDetailsViewModel,
    pinGuard: PinGuardViewModel,
    mutations: MediaMutationViewModel,
    hiding: MediaHideViewModel,
    favorites: MediaFavoriteViewModel,
): Boolean {
    val detailsState by details.state.collectAsStateWithLifecycle()
    val asking by pinGuard.asking.collectAsStateWithLifecycle()
    val mutationState by mutations.state.collectAsStateWithLifecycle()
    val mutationCompletion by mutations.completion.collectAsStateWithLifecycle()
    val mutationConsent by mutations.consent.collectAsStateWithLifecycle()
    val hideWorking by hiding.working.collectAsStateWithLifecycle()
    val favoriteConsent by favorites.consent.collectAsStateWithLifecycle()
    return detailsState is MediaDetailsState.Shown ||
        asking != null ||
        mutationState !is MediaMutationState.Idle ||
        mutationCompletion != null ||
        mutationConsent != null ||
        hideWorking ||
        favoriteConsent != null
}
