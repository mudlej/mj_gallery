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
    "A readable summary of the report",
    "Error and warning records, with personal details removed",
    "Why the app closed, if it crashed",
    "Steps of unfinished actions, such as a move that was interrupted",
    "Device model, Android version, and app version",
    "This list of what is and isn’t included",
)
internal val EXCLUDED_EXPORT_ROWS = listOf(
    "Your photos and videos",
    "Thumbnails and previews",
    "File names",
    "Folder names and file paths",
    "Addresses of your media on the device",
    "Captions",
    "What you searched for",
    "Text you typed",
    "Photo details such as location, date, and camera",
    "The text of error messages",
    "Clipboard contents",
    "Apps and people you share with",
    "Unfiltered system logs",
    "Internal identifiers of your media",
    "The app’s internal security keys",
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

internal fun navigationRoleColors(primary: Int, high: Int, surface: Int): AppearanceRoleColors =
    AppearanceRoleColors(high, primary, surface)

internal val NAMED_APPEARANCE_ROLES = mapOf(
    "Violet/Light" to AppearanceRoleColors(0xffefdbff.toInt(), 0xff6935d9.toInt(), 0xfffdf3ff.toInt()),
    "Violet/Dark" to AppearanceRoleColors(0xff2b1344.toInt(), 0xffb99fff.toInt(), 0xff16052a.toInt()),
    "Indigo/Light" to AppearanceRoleColors(0xffe3dfff.toInt(), 0xff2647e5.toInt(), 0xfff9f5ff.toInt()),
    "Indigo/Dark" to AppearanceRoleColors(0xff1c184b.toInt(), 0xff9aa8ff.toInt(), 0xff0b082f.toInt()),
    "Blue/Light" to AppearanceRoleColors(0xffdde1ff.toInt(), 0xff0058ba.toInt(), 0xfff7f5ff.toInt()),
    "Blue/Dark" to AppearanceRoleColors(0xff0d1b4c.toInt(), 0xff84adff.toInt(), 0xff020a2f.toInt()),
    "Ocean/Light" to AppearanceRoleColors(0xffb2ebff.toInt(), 0xff006571.toInt(), 0xffeaf9ff.toInt()),
    "Ocean/Dark" to AppearanceRoleColors(0xff00232c.toInt(), 0xff8ceeff.toInt(), 0xff001016.toInt()),
    "Teal/Light" to AppearanceRoleColors(0xffa2f0ed.toInt(), 0xff00675c.toInt(), 0xffd3fffc.toInt()),
    "Teal/Dark" to AppearanceRoleColors(0xff002423.toInt(), 0xffb5fff0.toInt(), 0xff001110.toInt()),
    "Forest/Light" to AppearanceRoleColors(0xffe3f6aa.toInt(), 0xff2a7300.toInt(), 0xfffaffe3.toInt()),
    "Forest/Dark" to AppearanceRoleColors(0xff192300.toInt(), 0xff9afe69.toInt(), 0xff0a1000.toInt()),
    "Lime/Light" to AppearanceRoleColors(0xfffbf09a.toInt(), 0xff5d6b00.toInt(), 0xfffffbff.toInt()),
    "Lime/Dark" to AppearanceRoleColors(0xff242000.toInt(), 0xffddf92f.toInt(), 0xff110e00.toInt()),
    "Amber/Light" to AppearanceRoleColors(0xffffdf91.toInt(), 0xff7a5500.toInt(), 0xfffff5e6.toInt()),
    "Amber/Dark" to AppearanceRoleColors(0xff291e00.toInt(), 0xffffc55e.toInt(), 0xff140d00.toInt()),
    "Orange/Light" to AppearanceRoleColors(0xffffddbb.toInt(), 0xff8c4a00.toInt(), 0xfffff5ed.toInt()),
    "Orange/Dark" to AppearanceRoleColors(0xff311a00.toInt(), 0xffff9f4b.toInt(), 0xff190b00.toInt()),
    "Red/Light" to AppearanceRoleColors(0xffffdadc.toInt(), 0xffae271e.toInt(), 0xfffff4f4.toInt()),
    "Red/Dark" to AppearanceRoleColors(0xff3f0d17.toInt(), 0xffff8e80.toInt(), 0xff240208.toInt()),
    "Rose/Light" to AppearanceRoleColors(0xffffd8eb.toInt(), 0xffad1c60.toInt(), 0xfffff4f7.toInt()),
    "Rose/Dark" to AppearanceRoleColors(0xff3b0d2d.toInt(), 0xffff88b2.toInt(), 0xff210218.toInt()),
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
