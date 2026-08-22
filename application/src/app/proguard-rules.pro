-dontwarn javax.lang.model.element.Modifier

-keep class androidx.tracing.** { *; }
-keep class arrow.core.** { *; }
-keep class kotlin.** { *; }
-keep class kotlinx.coroutines.** { *; }

-keepclassmembers class com.mudlej.mjgallery.MjGalleryApplication {
    public *;
}
-keepclassmembers class com.mudlej.mjgallery.MainActivity {
    public *;
}
-keepclassmembers class com.mudlej.mjgallery.diagnostics.** {
    public *;
}
-keepclassmembers class com.mudlej.mjgallery.domain.** {
    public *;
}