package com.mudlej.mjgallery.feature.browse

import android.icu.text.NumberFormat
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mudlej.mjgallery.design.MessageLength
import com.mudlej.mjgallery.design.show
import com.mudlej.mjgallery.library.DateCorrections
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class DateCorrectionsViewModel @Inject constructor(private val corrections: DateCorrections) : ViewModel() {
    val pending = corrections.pending
    internal var answered = 0

    fun refresh() = corrections.applyNow()
}

@Composable
fun DateCorrectionsPrompt(model: DateCorrectionsViewModel, snackbar: SnackbarHostState) {
    val pending by model.pending.collectAsStateWithLifecycle()
    val locale = LocalConfiguration.current.locales[0]
    val label = stringResource(R.string.browse_dates_refresh)
    val message = pluralStringResource(
        R.plurals.browse_dates_found, pending, NumberFormat.getIntegerInstance(locale).format(pending),
    )
    LaunchedEffect(pending, message, label) {
        if (pending <= 0) model.answered = 0
        if (pending <= 0 || pending == model.answered) return@LaunchedEffect
        val result = snackbar.show(message, MessageLength.LONG, label, withDismissAction = true)
        model.answered = pending
        if (result == SnackbarResult.ActionPerformed) model.refresh()
    }
}
