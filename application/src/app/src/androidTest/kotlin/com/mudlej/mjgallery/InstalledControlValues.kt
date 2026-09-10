package com.mudlej.mjgallery

import android.graphics.Color
import android.graphics.Rect
import android.view.View
import com.mudlej.mjgallery.preferences.AppLocale

internal const val DEBUG_PACKAGE = "com.mudlej.mjgallery.debug"
internal const val CONTROL_TIMEOUT_MILLIS = 10_000L
internal const val EXPORT_TIMEOUT_MILLIS = 30_000L
internal const val BASE_DENSITY_DPI = 160
internal const val CONFIGURATION_DIMENSION_TOLERANCE_DP = 2
internal const val CONFIGURATION_HEIGHT_TOLERANCE_DP = 26
internal const val CONFIGURATION_POLL_INTERVAL_MILLIS = 100L
internal const val ROW_TOLERANCE_PX = 12
internal const val PREFERRED_TOUCH_TARGET_DP = 48f
internal const val TOUCH_TARGET_TOLERANCE_PX = 2f
internal const val MIN_RENDERED_CONTRAST = 4.5
internal const val MIN_RENDERED_FOREGROUND_PIXELS = 8
internal const val ANIMATED_PIXEL_DELTA = 4
internal const val MIN_ANIMATED_CHANGED_PIXELS = 20
internal const val MAX_ATOMIC_ROUTE_CHANGED_PIXELS = 2_000
internal const val APPEARANCE_PROBE_INSET_PX = 5
internal const val APPEARANCE_PROBE_RADIUS_PX = 2
internal const val APPEARANCE_CAPTURE_ATTEMPTS = 40
internal const val APPEARANCE_CAPTURE_INTERVAL_MILLIS = 100L
internal const val ROLE_COLOR_TOLERANCE = 10
internal const val APP_BAR_COLOR_TOLERANCE = 32
internal const val CHROME_MATCH_TOLERANCE = 2
internal val VIOLET_LIGHT_SURFACE_CONTAINER = 0xfff2ecf4.toInt()
internal val VIOLET_LIGHT_SECONDARY_CONTAINER = 0xffe8def8.toInt()
internal const val TALKBACK_SERVICE = "com.google.android.marvin.talkback/.TalkBackService"
internal const val SWITCH_ACCESS_SERVICE =
    "com.google.android.accessibility.switchaccess/com.android.switchaccess.SwitchAccessService"
internal const val EXPECTED_ACCESSIBILITY_SERVICE_ARGUMENT = "mjExpectedAccessibilityService"
internal const val EXPECTED_ENABLED_ACCESSIBILITY_SERVICES_ARGUMENT =
    "mjExpectedEnabledAccessibilityServices"
internal const val EXPECTED_BOUND_ACCESSIBILITY_SERVICES_ARGUMENT =
    "mjExpectedBoundAccessibilityServices"
internal const val NO_ACCESSIBILITY_COMPONENTS_ARGUMENT = "@none"

internal val ANIMATION_KEYS =
    listOf("window_animation_scale", "transition_animation_scale", "animator_duration_scale")
internal val ROOTS = listOf("Timeline", "Albums", "Folders", "Memories", "Trash")
internal val ARABIC_ROOTS = listOf("زمنيا", "الألبومات", "المجلدات", "الذكريات", "المهملات")
internal val LOCALE_LABELS = mapOf(
    "English" to listOf("English"),
    "Arabic" to listOf("العربية"),
)
internal val THEME_LABELS = mapOf(
    "Light" to listOf("Light", "فاتح"),
    "Dark" to listOf("Dark", "داكن"),
)
internal val NAMED_PALETTE_LABELS =
    listOf("Violet", "Indigo", "Blue", "Ocean", "Teal", "Forest", "Lime", "Amber", "Orange", "Red", "Rose")
internal val ALL_PALETTE_LABELS = listOf("Dynamic") + NAMED_PALETTE_LABELS
internal val ALL_PALETTE_LABELS_ARABIC = listOf(
    "ديناميكية",
    "بنفسجي",
    "نيلي",
    "أزرق",
    "محيطي",
    "فيروزي",
    "غابي",
    "ليموني",
    "كهرماني",
    "برتقالي",
    "أحمر",
    "وردي",
)
internal val PALETTE_LABELS = mapOf(
    "Dynamic" to listOf("Dynamic", "ديناميكية"),
    "Violet" to listOf("Violet", "بنفسجي"),
    "Indigo" to listOf("Indigo", "نيلي"),
    "Blue" to listOf("Blue", "أزرق"),
    "Ocean" to listOf("Ocean", "محيطي"),
    "Teal" to listOf("Teal", "فيروزي"),
    "Forest" to listOf("Forest", "غابي"),
    "Lime" to listOf("Lime", "ليموني"),
    "Amber" to listOf("Amber", "كهرماني"),
    "Orange" to listOf("Orange", "برتقالي"),
    "Red" to listOf("Red", "أحمر"),
    "Rose" to listOf("Rose", "وردي"),
)
internal val REMOVED_APPEARANCE_LABELS_ENGLISH = listOf(
    "MJ pinned",
    "Pinned color",
    "Choose a stable color that is used in both bright and dim themes.",
    "Navigation surface",
    "Live",
    "Frosted",
    "Live effects automatically use the geometrically identical frosted surface when contrast or performance requires it.",
)
internal val REMOVED_APPEARANCE_LABELS_ARABIC = listOf(
    "مثبتة لمعرض إم جي",
    "اللون المثبت",
    "اختر لونا ثابتا يستخدم في السمتين الفاتحة والداكنة.",
    "سطح التنقل",
    "حي",
    "مصنفر",
    "تستخدم التأثيرات الحية تلقائيا السطح المصنفر المطابق هندسيا عندما يتطلب التباين أو الأداء ذلك.",
)
internal const val PERMISSION_TITLE = "Photo and video access needed"
internal const val PERMISSION_MESSAGE = "Choose which photos and videos MJ Gallery may show."
internal const val PERMISSION_ACTION = "Change photo and video access"
internal val FAKE_EMPTY_BODIES = listOf(
    "No accessible media",
    "Your selected set is empty",
    "No milestones today",
    "Trash is empty",
)
internal val ROOT_FINAL_STATES = mapOf(
    "Timeline" to listOf(PERMISSION_TITLE, "No accessible media"),
    "Albums" to listOf(PERMISSION_TITLE, "No accessible media", "Your selected set is empty"),
    "Folders" to listOf(PERMISSION_TITLE, "No accessible media", "Your selected set is empty"),
    "Memories" to listOf(PERMISSION_TITLE, "No milestones today"),
    "Trash" to listOf(PERMISSION_TITLE, "Trash is empty"),
)
internal val INCLUDED_EXPORT_ROWS = listOf(
    "Human-readable export manifest",
    "Structured, redacted diagnostic events",
    "Sanitized process-exit evidence",
    "Unresolved operation phases",
    "Allowlisted device, app, and build facts",
    "Included and excluded category declaration",
)
internal val EXCLUDED_EXPORT_ROWS = listOf(
    "Media bytes",
    "Thumbnails and previews",
    "Filenames",
    "File paths",
    "Content URIs",
    "Captions",
    "Search text",
    "User-entered text",
    "Media metadata values",
    "Exception messages",
    "Clipboard content",
    "Share targets",
    "Raw system traces",
    "Raw MediaKey material",
    "Raw HMAC key material",
)

internal data class DisplayMatrixCell(
    val label: String,
    val orientation: Int,
    val densityDpi: Int,
    val expectedWidthDp: Int,
    val expectedHeightDp: Int,
)

internal data class DisplayConfigurationSnapshot(
    val orientation: Int,
    val densityDpi: Int,
    val widthDp: Int,
    val heightDp: Int,
    val expectedWidthDp: Int,
    val expectedHeightDp: Int,
)

internal data class LanguageControl(
    val optionLabel: String,
    val roots: List<String>,
    val navigationDescription: String,
    val layoutDirection: Int,
)

internal val ENGLISH_CONTROL = LanguageControl("English", ROOTS, "Main destinations", View.LAYOUT_DIRECTION_LTR)
internal val ARABIC_CONTROL = LanguageControl("العربية", ARABIC_ROOTS, "الوجهات الرئيسية", View.LAYOUT_DIRECTION_RTL)

internal data class PlatformLocaleControl(
    val tags: String,
    val locale: AppLocale,
    val roots: List<String>?,
    val navigationDescription: String?,
)

internal data class AppearancePixels(
    val navigation: Int,
    val statusBar: Int,
    val appBar: Int,
    val selectedIndicator: Int,
    val geometry: AppearanceGeometry,
)

internal data class AppearanceGeometry(val navigation: Rect, val rootItems: Map<String, Rect>)
internal data class AppearanceRoleColors(val surfaceContainer: Int, val secondaryContainer: Int)

internal val NAMED_APPEARANCE_ROLES = mapOf(
    "Violet/Light" to AppearanceRoleColors(0xfff2ecf4.toInt(), 0xffe8def8.toInt()),
    "Violet/Dark" to AppearanceRoleColors(0xff211f24.toInt(), 0xff4a4458.toInt()),
    "Indigo/Light" to AppearanceRoleColors(0xffefedf4.toInt(), 0xffe0e1f9.toInt()),
    "Indigo/Dark" to AppearanceRoleColors(0xff1f1f25.toInt(), 0xff434659.toInt()),
    "Blue/Light" to AppearanceRoleColors(0xffededf4.toInt(), 0xffdbe2f9.toInt()),
    "Blue/Dark" to AppearanceRoleColors(0xff1e1f25.toInt(), 0xff3f4759.toInt()),
    "Ocean/Light" to AppearanceRoleColors(0xffe9eff0.toInt(), 0xffcde7ec.toInt()),
    "Ocean/Dark" to AppearanceRoleColors(0xff1b2122.toInt(), 0xff334b4f.toInt()),
    "Teal/Light" to AppearanceRoleColors(0xffe9efec.toInt(), 0xffcde8e1.toInt()),
    "Teal/Dark" to AppearanceRoleColors(0xff1a211f.toInt(), 0xff334b47.toInt()),
    "Forest/Light" to AppearanceRoleColors(0xffedefe5.toInt(), 0xffd8e7cb.toInt()),
    "Forest/Dark" to AppearanceRoleColors(0xff1d211a.toInt(), 0xff3e4a35.toInt()),
    "Lime/Light" to AppearanceRoleColors(0xfff0eee2.toInt(), 0xffe2e5c2.toInt()),
    "Lime/Dark" to AppearanceRoleColors(0xff1f2018.toInt(), 0xff45492f.toInt()),
    "Amber/Light" to AppearanceRoleColors(0xfff8ecdf.toInt(), 0xfff8dfbb.toInt()),
    "Amber/Dark" to AppearanceRoleColors(0xff241f17.toInt(), 0xff54442a.toInt()),
    "Orange/Light" to AppearanceRoleColors(0xfffbebe1.toInt(), 0xffffdcc3.toInt()),
    "Orange/Dark" to AppearanceRoleColors(0xff261e18.toInt(), 0xff5a422e.toInt()),
    "Red/Light" to AppearanceRoleColors(0xfffceae7.toInt(), 0xffffdad5.toInt()),
    "Red/Dark" to AppearanceRoleColors(0xff271d1c.toInt(), 0xff5d3f3b.toInt()),
    "Rose/Light" to AppearanceRoleColors(0xfffaeaed.toInt(), 0xffffd9e2.toInt()),
    "Rose/Dark" to AppearanceRoleColors(0xff261d20.toInt(), 0xff5a3f47.toInt()),
)

internal class RenderedColorBucket {
    var count = 0
        private set
    private var red = 0
    private var green = 0
    private var blue = 0

    fun add(color: Int) {
        count += 1
        red += Color.red(color)
        green += Color.green(color)
        blue += Color.blue(color)
    }

    fun averageColor(): Int = Color.rgb(red / count, green / count, blue / count)
}

internal enum class MediaPermissionState { REVOKED, FULL, SELECTED }
