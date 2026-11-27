package com.mudlej.mjgallery.integration

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.AppToggle
import com.mudlej.mjgallery.preferences.LastViewedMediaState

internal fun AppPreferences.rootSwipesEnabled(selecting: Boolean, searchActive: Boolean): Boolean =
    !selecting && !searchActive && isOn(AppToggle.ROOT_SWIPE)

internal fun AppPreferences.lastViewedLabelKey(state: LastViewedMediaState): MediaKey? =
    if (isOn(AppToggle.LAST_VIEWED_LABEL)) (state as? LastViewedMediaState.Ready)?.key else null
