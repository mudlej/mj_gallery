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
internal data class AppearanceRoleColors(val navigation: Int, val selectedIndicator: Int, val surface: Int)

internal fun navigationRoleColors(primary: Int, lowest: Int, high: Int, surface: Int, dark: Boolean): AppearanceRoleColors {
    val navigation = if (dark) high else lowest
    val alpha = Math.round((if (dark) 0.18f else 0.11f) * 255) / 255f
    fun mix(shift: Int) = Math.round(((primary shr shift) and 0xff) * alpha + ((navigation shr shift) and 0xff) * (1 - alpha))
    return AppearanceRoleColors(navigation, (0xff shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0), surface)
}

internal val NAMED_APPEARANCE_ROLES = mapOf(
    "Violet/Light" to AppearanceRoleColors(0xffffffff.toInt(), 0xffeeecf3.toInt(), 0xfffdf7ff.toInt()),
    "Violet/Dark" to AppearanceRoleColors(0xff2b292f.toInt(), 0xff494454.toInt(), 0xff141218.toInt()),
    "Indigo/Light" to AppearanceRoleColors(0xffffffff.toInt(), 0xffecedf3.toInt(), 0xfffbf8ff.toInt()),
    "Indigo/Dark" to AppearanceRoleColors(0xff29292f.toInt(), 0xff434555.toInt(), 0xff121318.toInt()),
    "Blue/Light" to AppearanceRoleColors(0xffffffff.toInt(), 0xffeaedf3.toInt(), 0xfff9f9ff.toInt()),
    "Blue/Dark" to AppearanceRoleColors(0xff282a2f.toInt(), 0xff404655.toInt(), 0xff111318.toInt()),
    "Ocean/Light" to AppearanceRoleColors(0xffffffff.toInt(), 0xffe3eef0.toInt(), 0xfff5fafb.toInt()),
    "Ocean/Dark" to AppearanceRoleColors(0xff252b2c.toInt(), 0xff36494d.toInt(), 0xff0e1415.toInt()),
    "Teal/Light" to AppearanceRoleColors(0xffffffff.toInt(), 0xffe3efed.toInt(), 0xfff4fbf8.toInt()),
    "Teal/Dark" to AppearanceRoleColors(0xff252b2a.toInt(), 0xff364a46.toInt(), 0xff0e1513.toInt()),
    "Forest/Light" to AppearanceRoleColors(0xffffffff.toInt(), 0xffeaeee8.toInt(), 0xfff8faf0.toInt()),
    "Forest/Dark" to AppearanceRoleColors(0xff282b24.toInt(), 0xff3f4938.toInt(), 0xff11140f.toInt()),
    "Lime/Light" to AppearanceRoleColors(0xffffffff.toInt(), 0xffedeee6.toInt(), 0xfffbfaed.toInt()),
    "Lime/Dark" to AppearanceRoleColors(0xff2a2b22.toInt(), 0xff454832.toInt(), 0xff13140d.toInt()),
    "Amber/Light" to AppearanceRoleColors(0xffffffff.toInt(), 0xfff1ede4.toInt(), 0xfffff8f3.toInt()),
    "Amber/Dark" to AppearanceRoleColors(0xff2f2921.toInt(), 0xff52442f.toInt(), 0xff17130b.toInt()),
    "Orange/Light" to AppearanceRoleColors(0xffffffff.toInt(), 0xfff2ece6.toInt(), 0xfffff8f5.toInt()),
    "Orange/Dark" to AppearanceRoleColors(0xff312822.toInt(), 0xff564233.toInt(), 0xff19120c.toInt()),
    "Red/Light" to AppearanceRoleColors(0xffffffff.toInt(), 0xfff3ebea.toInt(), 0xfffff8f7.toInt()),
    "Red/Dark" to AppearanceRoleColors(0xff322826.toInt(), 0xff57413e.toInt(), 0xff1a1110.toInt()),
    "Rose/Light" to AppearanceRoleColors(0xffffffff.toInt(), 0xfff2ebee.toInt(), 0xfffff8f8.toInt()),
    "Rose/Dark" to AppearanceRoleColors(0xff31282a.toInt(), 0xff564147.toInt(), 0xff191113.toInt()),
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
