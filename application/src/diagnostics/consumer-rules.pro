# Used by the release-control test APK.
-keep interface com.mudlej.mjgallery.diagnostics.DiagnosticSink {
    public *;
}
-keep interface com.mudlej.mjgallery.diagnostics.DiagnosticStore {
    public *;
}
-keep interface com.mudlej.mjgallery.diagnostics.DiagnosticCapability {
    public *;
}
-keep interface com.mudlej.mjgallery.diagnostics.DiagnosticEvent {
    public *;
}
-keep class com.mudlej.mjgallery.diagnostics.DiagnosticEvent$ExternalFailure {
    public *;
}
-keep class com.mudlej.mjgallery.diagnostics.DiagnosticComponent {
    public *;
}
-keep class com.mudlej.mjgallery.diagnostics.DiagnosticExternalFailureCode {
    public *;
}
-keep class com.mudlej.mjgallery.diagnostics.DiagnosticSeverity {
    public *;
}
-keep class com.mudlej.mjgallery.diagnostics.DiagnosticExport {
    public *;
}
-keep interface com.mudlej.mjgallery.diagnostics.DiagnosticExportRequest
-keep class com.mudlej.mjgallery.diagnostics.DiagnosticExportHandle {
    public *;
}
-keep class com.mudlej.mjgallery.diagnostics.DiagnosticShareRequest {
    public *;
}
-keep class com.mudlej.mjgallery.diagnostics.DiagnosticShareRequestFactory {
    public *;
}
