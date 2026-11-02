package com.mudlej.mjgallery.integration

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import arrow.core.Either
import com.mudlej.mjgallery.MainActivity
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

internal data class DecodedNode(
    val description: String,
    val text: String,
    val state: String,
    val bounds: Rect,
    val scrollable: Boolean,
)

internal class DecodedPhotoInteractionFixture(
    private val corpus: DecodedPhotoCorpusFixture,
    private val evidence: DecodedPhotoEvidenceFixture,
) : AutoCloseable {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val mediaManagementGrant = com.mudlej.mjgallery.MediaManagementTestGrant()
    private val automation = instrumentation.uiAutomation
    private val context = instrumentation.targetContext
    private val previousFlags = automation.serviceInfo.flags
    private var scenario: ActivityScenario<MainActivity>? = null
    private var store: PreferenceStore? = null
    private var originalPreferences: AppPreferences? = null
    private var downTime: Long? = null
    private var pointerX = 0f
    private var pointerY = 0f
    var density = 1f
        private set
    var rtl = false
        private set
    private var locale = Locale.US
    var handleDescription = ""
        private set
    var settingsDescription = ""
        private set
    var yearDescription = ""
        private set
    var monthDescription = ""
        private set
    var dayDescription = ""
        private set
    var dismissWheelsDescription = ""
        private set
    private var thumbColor = 0

    fun preparePreferencesAndPermissions() {
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
        }
        val permissions = if (Build.VERSION.SDK_INT >= 33) {
            listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        permissions.forEach { permission ->
            if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                automation.grantRuntimePermission(context.packageName, permission)
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use { bootstrap ->
            bootstrap.onActivity { store = it.preferenceStore }
            originalPreferences = runBlocking {
                withTimeout(TIMEOUT) {
                    val loaded = requireNotNull(store).state.first { it !is PreferenceLoadState.Loading }
                    check(loaded is PreferenceLoadState.Ready) { "Preference setup failed: $loaded" }
                    loaded.preferences
                }
            }
        }
        runBlocking {
            withTimeout(TIMEOUT) {
                val preferences = requireNotNull(store)
                check(preferences.updateNavigation(RootDestination.TIMELINE, emptyList()) is Either.Right)
                TimelineGridProfile.entries.forEach { profile ->
                    check(preferences.updateTimelineGridColumns(profile, TimelineGridColumnChoice.THREE) is Either.Right)
                }
            }
        }
    }

    fun launch() {
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        })
        requireNotNull(scenario).onActivity { activity ->
            val resources = activity.resources
            density = resources.displayMetrics.density
            rtl = resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
            locale = resources.configuration.locales[0]
            handleDescription = resources.getString(com.mudlej.mjgallery.feature.browse.R.string.browse_timeline_scroll_handle)
            yearDescription = resources.getString(com.mudlej.mjgallery.feature.browse.R.string.browse_timeline_scroll_mode_year)
            monthDescription = resources.getString(com.mudlej.mjgallery.feature.browse.R.string.browse_timeline_scroll_mode_month)
            dayDescription = resources.getString(com.mudlej.mjgallery.feature.browse.R.string.browse_timeline_scroll_mode_day)
            dismissWheelsDescription = resources.getString(
                com.mudlej.mjgallery.feature.browse.R.string.browse_timeline_dismiss_date_wheels,
            )
            settingsDescription = resources.getString(com.mudlej.mjgallery.design.R.string.design_settings)
        }
    }

    fun finishInputAndStopActivity() {
        val failures = mutableListOf<Throwable>()
        fun cleanup(block: () -> Unit) {
            try {
                block()
            } catch (failure: Throwable) {
                failures += failure
            }
        }
        cleanup { if (downTime != null) pointer(MotionEvent.ACTION_UP) }
        cleanup {
            scenario?.close()
            scenario = null
        }
        if (failures.isNotEmpty()) throw AssertionError("Decoded input/activity cleanup failed").also { combined ->
            failures.forEach(combined::addSuppressed)
        }
    }

    fun assertActivityAlive() {
        requireNotNull(scenario).onActivity {
            assertTrue("MainActivity must remain alive", !it.isFinishing && !it.isDestroyed)
        }
    }

    fun nodes(): List<DecodedNode> {
        automation.clearCache()
        val root = automation.rootInActiveWindow ?: return emptyList()
        return buildList {
            fun visit(info: AccessibilityNodeInfo) {
                if (info.isVisibleToUser) add(DecodedNode(
                    info.contentDescription?.toString().orEmpty(),
                    info.text?.toString().orEmpty(),
                    info.stateDescription?.toString().orEmpty(),
                    Rect().also(info::getBoundsInScreen),
                    info.isScrollable,
                ))
                repeat(info.childCount) { info.getChild(it)?.let(::visit) }
            }
            visit(root)
        }
    }

    fun node(description: String): DecodedNode = nodes().single { it.description == description }

    fun grid(tree: List<DecodedNode>): DecodedNode =
        tree.filter { it.scrollable }.maxBy { it.bounds.width() * it.bounds.height() }

    fun visiblePhotos(tree: List<DecodedNode>): List<Pair<DecodedPhoto, DecodedNode>> = tree.mapNotNull { node ->
        corpus.photos.firstOrNull { node.description.contains(it.name) }?.let { it to node }
    }.filter { !it.second.bounds.isEmpty }.distinctBy { it.first.name }
        .sortedWith(compareBy({ it.second.bounds.top }, { if (rtl) -it.second.bounds.right else it.second.bounds.left }))

    fun setNewest() {
        fun visit(info: AccessibilityNodeInfo): Boolean {
            if (info.contentDescription?.toString() == handleDescription) return info.performAction(
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
                Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 0f) },
            )
            repeat(info.childCount) { info.getChild(it)?.let { child -> if (visit(child)) return true } }
            return false
        }
        automation.clearCache()
        assertTrue("Newest accessibility action was rejected", visit(requireNotNull(automation.rootInActiveWindow)))
    }

    fun awaitMode(description: String) = await("Active date wheel must be $description") {
        nodes().any { it.state == description }
    }

    fun pinWheels(wheelDescription: String): Rect {
        val handle = node(handleDescription).bounds
        val startX = if (rtl) handle.left + 8 * density else handle.right - 8 * density
        val startY = thumbBounds().exactCenterY()
        pointer(MotionEvent.ACTION_DOWN, startX, startY)
        await("Handle press shows all date wheels") { nodes().any { it.description == wheelDescription } }
        val wheel = node(wheelDescription).bounds
        pointer(MotionEvent.ACTION_MOVE, wheel.exactCenterX(), wheel.exactCenterY())
        await("Entering a visible wheel hides the handle and pins the panel") {
            nodes().none { it.description == handleDescription } &&
                nodes().any { it.description == dismissWheelsDescription }
        }
        return wheel
    }

    fun beginWheelGesture(wheelDescription: String): Rect = node(wheelDescription).bounds.also { wheel ->
        pointer(MotionEvent.ACTION_DOWN, wheel.exactCenterX(), wheel.exactCenterY())
    }

    fun moveWheelStops(wheel: Rect, stops: Int) {
        pointer(MotionEvent.ACTION_MOVE, wheel.exactCenterX(), wheel.exactCenterY() - stops * 24 * density)
    }

    fun dismissWheels() {
        val close = node(dismissWheelsDescription).bounds
        pointer(MotionEvent.ACTION_DOWN, close.exactCenterX(), close.exactCenterY())
        pointer(MotionEvent.ACTION_UP)
        await("Explicit close restores the Timeline handle") {
            nodes().any { it.description == handleDescription } &&
                nodes().none { it.description == dismissWheelsDescription }
        }
    }

    fun dateLabel(date: LocalDate, skeleton: String): String = SimpleDateFormat(
        android.text.format.DateFormat.getBestDateTimePattern(locale, skeleton),
        locale,
    ).format(Date.from(date.atStartOfDay(ZoneId.systemDefault()).toInstant()))

    fun wheelRows(description: String): Map<String, Float> {
        val tree = nodes()
        val wheel = tree.single { it.description == description }.bounds
        val rows = tree.filter { it.text.isNotEmpty() && wheel.contains(it.bounds) }.sortedBy { it.bounds.top }
        assertEquals("A wheel date must have one moving representation", rows.size, rows.map { it.text }.distinct().size)
        return rows.associate { it.text to it.bounds.exactCenterY() - wheel.top }
    }

    fun assertRollOrder(rows: Map<String, Float>, expected: List<String>) {
        assertEquals("Newest labels must be above older labels: $rows", expected, rows.keys.toList())
    }

    fun awaitDecoded(date: LocalDate?, stage: String, held: Boolean = false, excludedNames: Set<String> = emptySet()) {
        var stableSince: Long? = null
        var lastGeometry: List<Pair<String, Rect>>? = null
        var diagnostic = "No matching visible photos"
        await("$stage must show the expected decoded JPEG colors (not placeholders)", { diagnostic }) {
            if (held) check(downTime != null) { "$stage was reached only after finger-up" }
            val before = nodes()
            val visible = visiblePhotos(before)
            val wheels = before.filter { it.description in listOf(yearDescription, monthDescription, dayDescription) }
            val dateMatches = date == null || (
                visible.firstOrNull()?.first?.name == corpus.photos.first { it.date == date }.name &&
                    (!held || (
                        before.singleOrNull {
                            it.description == dateLabel(date, "MMM d yyyy") &&
                                it.state in listOf(yearDescription, monthDescription, dayDescription)
                        } != null &&
                            wheels.singleOrNull { it.description == yearDescription }?.state == dateLabel(date, "y") &&
                            wheels.singleOrNull { it.description == monthDescription }?.state == dateLabel(date, "MMM") &&
                            wheels.singleOrNull { it.description == dayDescription }?.state == dateLabel(date, "d")
                        ))
                )
            val gridBounds = before.filter { it.scrollable }.maxByOrNull { it.bounds.width() * it.bounds.height() }?.bounds
            val eligible = visible.filter { (photo, node) ->
                val bounds = node.bounds
                (date == null || photo.date == date) && photo.name !in excludedNames &&
                    bounds.width() > 48 * density && abs(bounds.width() - bounds.height()) <= 2 &&
                    gridBounds?.contains(bounds) == true && wheels.none { Rect.intersects(it.bounds, bounds) }
            }.take(3)
            if (!dateMatches || eligible.size < 2) {
                stableSince = null
                diagnostic = "dateMatches=$dateMatches; eligible=${eligible.map { it.first.name }}; visible=$visible; wheels=$wheels"
                return@await false
            }
            val bitmap = requireNotNull(automation.takeScreenshot())
            try {
                val after = nodes()
                val geometry = visible.map { it.first.name to it.second.bounds }
                val sameFrameBounds = geometry == visiblePhotos(after).map { it.first.name to it.second.bounds } &&
                    wheels == after.filter { it.description in listOf(yearDescription, monthDescription, dayDescription) }
                val mismatches = eligible.flatMap { (photo, node) -> pixelMismatches(bitmap, photo, node.bounds) }
                diagnostic = "sameFrameBounds=$sameFrameBounds; mismatches=$mismatches"
                if (!sameFrameBounds || mismatches.isNotEmpty() || geometry != lastGeometry) stableSince = null
                lastGeometry = geometry
                if (!sameFrameBounds || mismatches.isNotEmpty()) return@await false
                val now = SystemClock.uptimeMillis()
                if (stableSince == null) stableSince = now
                if (now - requireNotNull(stableSince) < 200) return@await false
                evidence.save(
                    stage,
                    bitmap,
                    before,
                    pointerState(),
                    eligible.joinToString("\n") { (photo, node) ->
                        "${photo.name} bounds=${node.bounds} primary=${hex(photo.primary)} secondary=${hex(photo.secondary)}; " +
                            "100/100 interior pixels matched within $COLOR_TOLERANCE/channel"
                    },
                )
                true
            } finally {
                bitmap.recycle()
            }
        }
    }

    fun thumbBounds(): Rect {
        val bitmap = requireNotNull(automation.takeScreenshot())
        try {
            return requireNotNull(thumbBounds(bitmap, node(handleDescription).bounds)) { "No contiguous 44dp thumb fill" }
        } finally {
            bitmap.recycle()
        }
    }

    fun establishThumbColor(handle: Rect, startY: Float) {
        await("Newest thumb has a stable, measurable fill") {
            val bitmap = requireNotNull(automation.takeScreenshot())
            try {
                thumbColor = bitmap.getPixel(thumbSampleX(handle), startY.roundToInt())
                thumbBounds(bitmap, handle)?.top?.let { abs(it - handle.top) <= 2 } == true
            } finally {
                bitmap.recycle()
            }
        }
    }

    fun pointer(action: Int, x: Float = pointerX, y: Float = pointerY) {
        if (action == MotionEvent.ACTION_DOWN) {
            check(downTime == null)
            downTime = SystemClock.uptimeMillis()
        }
        if (action == MotionEvent.ACTION_MOVE) SystemClock.sleep(16)
        val event = MotionEvent.obtain(requireNotNull(downTime), SystemClock.uptimeMillis(), action, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            assertTrue("Input rejected: action=$action x=$x y=$y", automation.injectInputEvent(event, true))
            pointerX = x
            pointerY = y
        } finally {
            event.recycle()
            if (action == MotionEvent.ACTION_UP) downTime = null
        }
    }

    fun pointerPosition(): Pair<Float, Float> = pointerX to pointerY

    fun await(message: String, diagnostic: () -> String = { "" }, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + TIMEOUT
        do {
            if (condition()) return
            SystemClock.sleep(32)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("$message; ${diagnostic()}; nodes=${nodes()}")
    }

    fun captureFailure() {
        val bitmap = requireNotNull(automation.takeScreenshot())
        try {
            evidence.save("failure", bitmap, nodes(), pointerState(),
                "Diagnostic capture only, not passing decoded evidence")
        } finally {
            bitmap.recycle()
        }
    }

    override fun close() {
        val failures = mutableListOf<Throwable>()
        fun cleanup(block: () -> Unit) {
            try {
                block()
            } catch (failure: Throwable) {
                failures += failure
            }
        }
        cleanup(::finishInputAndStopActivity)
        cleanup {
            val original = originalPreferences
            val preferences = store
            if (original != null && preferences != null) runBlocking {
                withTimeout(TIMEOUT) {
                    check(preferences.updateNavigation(original.selectedRoot, original.secondaryRoutes) is Either.Right)
                    TimelineGridProfile.entries.forEach { profile ->
                        check(preferences.updateTimelineGridColumns(profile, original.timelineGridColumns(profile)) is Either.Right)
                    }
                }
            }
        }
        cleanup { automation.serviceInfo = automation.serviceInfo.apply { flags = previousFlags } }
        cleanup { mediaManagementGrant.close() }
        if (failures.isNotEmpty()) throw AssertionError("Decoded interaction fixture cleanup failed").also { combined ->
            failures.forEach(combined::addSuppressed)
        }
    }

    private fun pixelMismatches(bitmap: Bitmap, photo: DecodedPhoto, bounds: Rect): List<String> = buildList {
        for (row in 0..1) for (column in 0..1) {
            val expected = if (row == column) photo.primary else photo.secondary
            val x = (bounds.left + bounds.width() * if (column == 0) 0.3f else 0.7f).roundToInt()
            val y = (bounds.top + bounds.height() * if (row == 0) 0.3f else 0.7f).roundToInt()
            for (dy in -2..2) for (dx in -2..2) {
                val actual = bitmap.getPixel(x + dx, y + dy)
                if (abs(Color.red(actual) - Color.red(expected)) > COLOR_TOLERANCE ||
                    abs(Color.green(actual) - Color.green(expected)) > COLOR_TOLERANCE ||
                    abs(Color.blue(actual) - Color.blue(expected)) > COLOR_TOLERANCE
                ) add("${photo.name}@${x + dx},${y + dy}: expected=${hex(expected)}, actual=${hex(actual)}")
            }
        }
    }

    private fun thumbSampleX(handle: Rect): Int = if (rtl) handle.left + (4 * density).roundToInt()
        else handle.right - (4 * density).roundToInt()

    private fun thumbBounds(bitmap: Bitmap, handle: Rect): Rect? {
        val rows = (handle.top until handle.bottom).filter { bitmap.getPixel(thumbSampleX(handle), it) == thumbColor }
        if (rows.isEmpty() || abs(rows.size - 44 * density) > 3 || rows.last() - rows.first() + 1 != rows.size) return null
        return Rect(handle.left, rows.first(), handle.right, rows.last() + 1)
    }

    private fun pointerState(): String = "pointerDown=$downTime x=$pointerX y=$pointerY"
    private fun hex(color: Int): String = String.format(Locale.US, "#%06x", color and 0xffffff)

    private companion object {
        const val TIMEOUT = 30_000L
        const val COLOR_TOLERANCE = 12
    }
}
