package com.mudlej.mjgallery.benchmark

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertTrue

internal class TimelineJumpSampler(
    private val context: Context,
    private val device: UiDevice,
) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val contract = TimelinePerformanceContract

    fun awaitColumnCount(): Int {
        val deadline = SystemClock.elapsedRealtime() + contract.INDEX_TIMEOUT_MILLIS
        while (SystemClock.elapsedRealtime() < deadline) {
            val columns = visibleCorpusTiles().groupingBy { it.bounds.top }.eachCount().values.maxOrNull() ?: 0
            if (columns in 2..10) return columns
            SystemClock.sleep(contract.POLL_INTERVAL_MILLIS)
        }
        throw AssertionError("Timeline did not expose a complete corpus row")
    }

    fun measureJump(
        scenario: JumpScenario,
        columns: Int,
        manifest: TimelineCorpusManifest,
    ): TimelinePerformanceSample {
        val startNanos = performProgressAction(scenario.progress)
        var firstCorrectMillis: Int? = null
        var twoRowsCorrectMillis: Int? = null
        var wrongThumbnailCount = 0
        var identityMismatchCount = 0
        var observedMinOrdinal = -1
        var observedMaxOrdinal = -1
        val deadlineNanos = startNanos + contract.SAMPLE_TIMEOUT_MILLIS * contract.NANOS_PER_MILLI
        while (SystemClock.elapsedRealtimeNanos() < deadlineNanos) {
            val visibleTiles = visibleCorpusTiles()
            if (visibleTiles.isNotEmpty()) {
                observedMinOrdinal = visibleTiles.minOf(VisibleCorpusTile::ordinal)
                observedMaxOrdinal = visibleTiles.maxOf(VisibleCorpusTile::ordinal)
                val screenshot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                try {
                    val evaluated = visibleTiles.map { evaluateTile(it, screenshot, manifest) }
                    identityMismatchCount += evaluated.count { !it.frameAligned }
                    wrongThumbnailCount += evaluated.count { it.wrong }
                    val targets = evaluated.filter { it.tile.ordinal in scenario.expectedOrdinals }
                    val elapsedMillis = elapsedMillisSince(startNanos)
                    if (firstCorrectMillis == null && targets.any { it.correct }) firstCorrectMillis = elapsedMillis
                    val completeRows = targets.groupBy { it.tile.bounds.top }.values
                        .count { row -> row.size == columns && row.all { it.correct } }
                    if (completeRows >= 2) {
                        twoRowsCorrectMillis = elapsedMillis
                        break
                    }
                } finally {
                    screenshot.recycle()
                }
            }
            SystemClock.sleep(contract.POLL_INTERVAL_MILLIS)
        }
        return TimelinePerformanceSample(
            name = scenario.name,
            firstCorrectMillis = firstCorrectMillis ?: (contract.SAMPLE_TIMEOUT_MILLIS + 1).toInt(),
            twoRowsCorrectMillis = twoRowsCorrectMillis ?: (contract.SAMPLE_TIMEOUT_MILLIS + 1).toInt(),
            wrongThumbnailCount = wrongThumbnailCount,
            identityMismatchCount = identityMismatchCount,
            expectedMinOrdinal = scenario.expectedOrdinals.first,
            expectedMaxOrdinal = scenario.expectedOrdinals.last,
            observedMinOrdinal = observedMinOrdinal,
            observedMaxOrdinal = observedMaxOrdinal,
        )
    }

    fun waitForScrubber(timeoutMillis: Long): AccessibilityNodeInfo? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (SystemClock.elapsedRealtime() < deadline) {
            val root = instrumentation.uiAutomation.rootInActiveWindow
            if (root != null) {
                try {
                    findByDescription(root, contract.SCRUBBER_DESCRIPTION)?.let { return it }
                } finally {
                    root.recycle()
                }
            }
            SystemClock.sleep(contract.POLL_INTERVAL_MILLIS)
        }
        return null
    }

    private fun evaluateTile(
        tile: VisibleCorpusTile,
        screenshot: Bitmap,
        manifest: TimelineCorpusManifest,
    ): EvaluatedTile {
        val markerInset = (contract.IDENTITY_MARKER_CENTER_DP * context.resources.displayMetrics.density).roundToInt()
        val markerX = (tile.bounds.left + markerInset).coerceIn(0, screenshot.width - 1)
        val markerY = (tile.bounds.top + markerInset).coerceIn(0, screenshot.height - 1)
        val marker = screenshot.getPixel(markerX, markerY) and 0x00ffffff
        if (colorDistance(marker, manifest.identityColorsByOrdinal[tile.ordinal]) > contract.COLOR_TOLERANCE) {
            return EvaluatedTile(tile, frameAligned = false, correct = false, wrong = false)
        }
        val primaryX = (tile.bounds.left + tile.bounds.width() / 4).coerceIn(0, screenshot.width - 1)
        val secondaryX = (tile.bounds.left + tile.bounds.width() * 3 / 4).coerceIn(0, screenshot.width - 1)
        val y = tile.bounds.centerY().coerceIn(0, screenshot.height - 1)
        val sampledPrimary = screenshot.getPixel(primaryX, y) and 0x00ffffff
        val sampledSecondary = screenshot.getPixel(secondaryX, y) and 0x00ffffff
        if (colorDistance(sampledPrimary, manifest.primaryColorsByOrdinal[tile.ordinal]) <= contract.COLOR_TOLERANCE &&
            colorDistance(sampledSecondary, manifest.secondaryColorsByOrdinal[tile.ordinal]) <= contract.COLOR_TOLERANCE
        ) return EvaluatedTile(tile, frameAligned = true, correct = true, wrong = false)
        val primaryToken = fingerprintToken(sampledPrimary)
        val secondaryToken = fingerprintToken(sampledSecondary)
        val observedOrdinal = if (primaryToken != null && secondaryToken != null) {
            primaryToken * TimelineMediaStoreCorpus.COLOR_TOKEN_COUNT + secondaryToken
        } else {
            -1
        }
        return EvaluatedTile(
            tile,
            frameAligned = true,
            correct = false,
            wrong = observedOrdinal in 0 until TimelineMediaStoreCorpus.CORPUS_SIZE,
        )
    }

    private fun fingerprintToken(color: Int): Int? {
        val red = ((Color.red(color) - contract.COLOR_BASE).toFloat() / contract.RED_COLOR_STEP).roundToInt().coerceIn(0, 3)
        val green = ((Color.green(color) - contract.COLOR_BASE).toFloat() / contract.GREEN_BLUE_COLOR_STEP)
            .roundToInt().coerceIn(0, 15)
        val blue = ((Color.blue(color) - contract.COLOR_BASE).toFloat() / contract.GREEN_BLUE_COLOR_STEP)
            .roundToInt().coerceIn(0, 15)
        val token = (red shl 8) or (green shl 4) or blue
        return token.takeIf {
            colorDistance(color, TimelineMediaStoreCorpus.fingerprintColor(token)) <= contract.COLOR_TOLERANCE
        }
    }

    private fun visibleCorpusTiles(): List<VisibleCorpusTile> {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return emptyList()
        val tiles = ArrayList<VisibleCorpusTile>()
        try {
            collectCorpusTiles(root, tiles)
        } finally {
            root.recycle()
        }
        return tiles.filter { !it.bounds.isEmpty }.distinctBy {
            listOf(it.ordinal, it.bounds.left, it.bounds.top, it.bounds.right, it.bounds.bottom)
        }
    }

    private fun collectCorpusTiles(node: AccessibilityNodeInfo, destination: MutableList<VisibleCorpusTile>) {
        val ordinal = node.contentDescription?.toString()?.let(contract.FILE_PATTERN::find)
            ?.groupValues?.get(1)?.toIntOrNull()
        if (ordinal != null && node.isVisibleToUser) {
            val bounds = Rect().also(node::getBoundsInScreen)
            val displayBounds = Rect(0, 0, device.displayWidth, device.displayHeight)
            if (displayBounds.contains(bounds) && !bounds.isEmpty && abs(bounds.width() - bounds.height()) <= 1) {
                destination += VisibleCorpusTile(ordinal, bounds)
            }
        }
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            try {
                collectCorpusTiles(child, destination)
            } finally {
                child.recycle()
            }
        }
    }

    private fun performProgressAction(progress: Float): Long {
        val scrubber = waitForScrubber(contract.SCRUBBER_TIMEOUT_MILLIS)
            ?: throw AssertionError("Timeline scrubber disappeared before a measured jump")
        try {
            val arguments = Bundle().apply {
                putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, progress)
            }
            val startNanos = SystemClock.elapsedRealtimeNanos()
            assertTrue("Timeline scrubber rejected progress $progress", scrubber.performAction(
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
                arguments,
            ))
            return startNanos
        } finally {
            scrubber.recycle()
        }
    }

    private fun findByDescription(node: AccessibilityNodeInfo, description: String): AccessibilityNodeInfo? {
        if (node.contentDescription?.toString() == description) return AccessibilityNodeInfo.obtain(node)
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            try {
                findByDescription(child, description)?.let { return it }
            } finally {
                child.recycle()
            }
        }
        return null
    }

    private fun elapsedMillisSince(startNanos: Long): Int = (
        (SystemClock.elapsedRealtimeNanos() - startNanos + contract.NANOS_PER_MILLI - 1L) /
            contract.NANOS_PER_MILLI
        ).toInt()

    private fun colorDistance(first: Int, second: Int): Int = maxOf(
        abs(Color.red(first) - Color.red(second)),
        abs(Color.green(first) - Color.green(second)),
        abs(Color.blue(first) - Color.blue(second)),
    )
}
