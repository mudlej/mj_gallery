package com.mudlej.mjgallery.releasecontrol;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public final class ReleaseShareReceiverActivity extends Activity {
    private static final int MAX_UNCOMPRESSED_BYTES = 8 * 1024 * 1024;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String result;
        try {
            inspectGrantedExport();
            result = ReleaseControlContract.PASS_TEXT;
        } catch (Throwable failure) {
            String detail = failure.getMessage();
            if (detail == null) {
                detail = failure.getClass().getSimpleName();
            } else {
                detail = detail.replace('\n', ' ');
                if (detail.length() > 240) {
                    detail = detail.substring(0, 240);
                }
            }
            result = ReleaseControlContract.FAILURE_PREFIX + detail;
        }

        TextView resultView = new TextView(this);
        resultView.setText(result);
        resultView.setContentDescription(result);
        resultView.setGravity(Gravity.CENTER);
        resultView.setTextSize(18f);
        setContentView(resultView);
    }

    @SuppressWarnings("deprecation")
    private void inspectGrantedExport() throws Exception {
        require(Intent.ACTION_SEND.equals(getIntent().getAction()), "unexpected action");
        require("application/zip".equals(getIntent().getType()), "unexpected MIME type");
        require(
                (getIntent().getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0,
                "read grant flag missing"
        );

        Uri streamUri = getIntent().getParcelableExtra(Intent.EXTRA_STREAM);
        require(streamUri != null, "stream URI missing");
        ClipData clipData = getIntent().getClipData();
        Uri clipUri = clipData != null && clipData.getItemCount() == 1
                ? clipData.getItemAt(0).getUri()
                : null;
        require(streamUri.equals(clipUri), "ClipData and stream URI differ");
        require("content".equals(streamUri.getScheme()), "stream is not a content URI");
        require(
                "com.mudlej.mjgallery.diagnostics".equals(streamUri.getAuthority()),
                "unexpected provider authority"
        );

        Map<String, String> entries = new LinkedHashMap<>();
        try (InputStream raw = getContentResolver().openInputStream(streamUri)) {
            require(raw != null, "provider returned no stream");
            try (ZipInputStream zip = new ZipInputStream(raw, StandardCharsets.UTF_8)) {
                int totalBytes = 0;
                ZipEntry entry;
                byte[] buffer = new byte[8 * 1024];
                while ((entry = zip.getNextEntry()) != null) {
                    require(!entry.isDirectory(), "directory ZIP entry");
                    require(ReleaseControlContract.EXPECTED_ENTRIES.contains(entry.getName()), "unexpected ZIP entry " + entry.getName());
                    require(!entries.containsKey(entry.getName()), "duplicate ZIP entry " + entry.getName());

                    ByteArrayOutputStream output = new ByteArrayOutputStream();
                    int count;
                    while ((count = zip.read(buffer)) >= 0) {
                        totalBytes += count;
                        require(totalBytes <= MAX_UNCOMPRESSED_BYTES, "uncompressed ZIP exceeds bound");
                        output.write(buffer, 0, count);
                    }
                    entries.put(entry.getName(), strictUtf8(output.toByteArray()));
                    zip.closeEntry();
                }
            }
        }

        require(
                entries.keySet().equals(ReleaseControlContract.EXPECTED_ENTRIES),
                "ZIP schema mismatch: " + entries.keySet()
        );
        StringBuilder completeText = new StringBuilder();
        for (String value : entries.values()) {
            completeText.append(value).append('\n');
        }
        for (String fragment : ReleaseControlContract.HOSTILE_MEDIA_FRAGMENTS) {
            require(completeText.indexOf(fragment) < 0, "raw hostile MediaKey fragment leaked");
        }
        require(
                entries.get("manifest.txt").startsWith("MJ Gallery local diagnostic export\nschema: 1\n"),
                "manifest schema mismatch"
        );
        String events = entries.get("events.ndjson");
        require(events.contains("\"code\":\"external_failure\""), "production diagnostic event missing");
        require(events.contains("\"component\":\"export\""), "allowlisted component missing");
        require(events.contains("\"failure_code\":\"malformed_external_data\""), "allowlisted failure missing");
        require(events.contains("\"media_token\":\""), "raw media identity was not tokenized");
        require(events.contains("\"media_token_epoch\":"), "media token epoch missing");
        require(entries.get("facts.json").contains("\"build_type\":\"release\""), "export was not composed by the release sink");

        String review = entries.get("review.txt");
        require(
                review.contains("Included ZIP categories:") && review.contains("Excluded sensitive categories:"),
                "review declaration headings missing"
        );
        for (String category : ReleaseControlContract.EXPECTED_EXCLUDED_CATEGORIES) {
            require(review.contains("- " + category + ":"), "excluded category missing: " + category);
        }
    }

    private static String strictUtf8(byte[] bytes) throws Exception {
        return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString();
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }
}
