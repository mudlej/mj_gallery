package com.mudlej.mjgallery.preferences

import kotlinx.coroutines.flow.first

const val HIDDEN_ENTRY_TAP_COUNT = 10

private const val HIDE_TIP_SHOWINGS_WITHOUT_OPT_OUT = 2

data class HideTip(val offersOptOut: Boolean)

fun AppPreferences.nextHideTip(): HideTip? =
    if (!hideTipEnabled) null else HideTip(offersOptOut = hideTipShown >= HIDE_TIP_SHOWINGS_WITHOUT_OPT_OUT)

suspend fun PreferenceStore.nextHideTip(): HideTip? =
    (state.first { it !is PreferenceLoadState.Loading } as? PreferenceLoadState.Ready)?.preferences?.nextHideTip()
