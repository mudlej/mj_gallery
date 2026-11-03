package com.mudlej.mjgallery;

import android.app.Activity;
import android.content.Intent;
import android.content.ClipData;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Process;
import android.widget.TextView;
import java.io.InputStream;
import java.util.Collections;
import java.util.List;

public final class ShareTestReceiverActivity extends Activity {
    @Override @SuppressWarnings("deprecation")
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        String report;
        try {
            Intent intent = getIntent();
            List<Uri> items = Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())
                ? intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                : Collections.singletonList(intent.getParcelableExtra(Intent.EXTRA_STREAM));
            ClipData clip = intent.getClipData();
            check(items != null && clip != null && items.size() == clip.getItemCount());
            check((intent.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0);
            check((intent.getFlags() & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == 0);
            for (int i = 0; i < items.size(); i++) {
                Uri uri = items.get(i);
                check(uri != null && uri.equals(clip.getItemAt(i).getUri()) && "content".equals(uri.getScheme()));
                check(checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    == PackageManager.PERMISSION_DENIED);
                try (InputStream stream = getContentResolver().openInputStream(uri)) { check(stream != null && stream.read() >= 0); }
            }
            report = "Received " + items.size() + " " + intent.getType() + " read-only";
            for (Uri uri : items) report += "\n" + uri.toString();
        } catch (Exception failure) {
            report = "Share failed: " + failure.getClass().getSimpleName() + ": " + failure.getMessage();
        }
        TextView text = new TextView(this);
        text.setText(report);
        text.setContentDescription(report);
        text.setTextSize(20);
        setContentView(text);
    }
    private static void check(boolean condition) { if (!condition) throw new IllegalStateException("Share contract failed"); }
}
