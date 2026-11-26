-dontwarn javax.lang.model.element.Modifier

-keep class androidx.tracing.** { *; }
-keep class arrow.core.** { *; }
-keep class kotlin.** { *; }
-keep class kotlinx.coroutines.** { *; }

-keep class com.mudlej.mjgallery.MjGalleryApplication {
    public *;
}
-keep class com.mudlej.mjgallery.MainActivity {
    public *;
}
-keep class com.mudlej.mjgallery.domain.diagnostics.DiagnosticId { public *; }
-keep class com.mudlej.mjgallery.domain.diagnostics.DiagnosticId$Companion { public *; }
-keep class com.mudlej.mjgallery.domain.media.MediaKey { public *; }
-keep class com.mudlej.mjgallery.domain.media.MediaKey$Companion { public *; }
-keep class com.mudlej.mjgallery.domain.media.MediaKind { public *; }
-keep class com.mudlej.mjgallery.domain.navigation.RootDestination { public *; }

-dontwarn android.hardware.fingerprint.**
