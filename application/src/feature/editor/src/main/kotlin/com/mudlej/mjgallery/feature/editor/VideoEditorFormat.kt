package com.mudlej.mjgallery.feature.editor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import com.mudlej.mjgallery.design.ltrIsolated
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.util.Locale

internal class TrimTimeFormat(locale: Locale) {
    private val one = digits(locale, 1)
    private val two = digits(locale, 2)
    private val three = digits(locale, 3)
    private val separator = DecimalFormatSymbols.getInstance(locale).decimalSeparator

    fun format(ms: Long): String {
        val value = ms.coerceAtLeast(0)
        val hours = value / 3_600_000
        val minutes = value / 60_000 % 60
        val seconds = value / 1_000 % 60
        val millis = value % 1_000
        val clock = if (hours > 0) "${one.format(hours)}:${two.format(minutes)}" else one.format(minutes)
        return "$clock:${two.format(seconds)}$separator${three.format(millis)}"
    }

    private fun digits(locale: Locale, minimum: Int) = NumberFormat.getIntegerInstance(locale).apply {
        isGroupingUsed = false
        minimumIntegerDigits = minimum
    }
}

@Composable
internal fun rememberTrimTimeFormat(): TrimTimeFormat {
    val locale = LocalConfiguration.current.locales[0]
    return remember(locale) { TrimTimeFormat(locale) }
}

@Composable
internal fun percentText(value: Int): String =
    ltrIsolated(NumberFormat.getPercentInstance(LocalConfiguration.current.locales[0]).format(value / 100.0))
