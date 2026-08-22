package com.mudlej.mjgallery.releasecontrol;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

final class ReleaseControlContract {
    static final String RECEIVER_LABEL = "MJ Gallery Stage Zero Share Control";
    static final String PASS_TEXT = "STAGE_ZERO_SHARE_GRANT_OK";
    static final String FAILURE_PREFIX = "STAGE_ZERO_SHARE_GRANT_FAILED:";
    static final String HOSTILE_MEDIA_VOLUME =
            "../../sdcard/DCIM/private-caption\ncontent://hostile/secret?token=raw-user-text";

    static final Set<String> HOSTILE_MEDIA_FRAGMENTS = immutableSet(
            "../../sdcard/DCIM",
            "private-caption",
            "content://hostile/secret",
            "raw-user-text"
    );
    static final Set<String> EXPECTED_ENTRIES = immutableSet(
            "manifest.txt",
            "events.ndjson",
            "process-exits.ndjson",
            "unresolved.ndjson",
            "facts.json",
            "review.txt"
    );
    static final Set<String> EXPECTED_EXCLUDED_CATEGORIES = immutableSet(
            "MEDIA_BYTES",
            "THUMBNAILS_AND_PREVIEWS",
            "FILENAMES",
            "FILE_PATHS",
            "CONTENT_URIS",
            "CAPTIONS",
            "SEARCH_TEXT",
            "USER_ENTERED_TEXT",
            "MEDIA_METADATA_VALUES",
            "EXCEPTION_MESSAGES",
            "CLIPBOARD_CONTENT",
            "SHARE_TARGETS",
            "RAW_SYSTEM_TRACES",
            "RAW_MEDIA_KEYS",
            "RAW_HMAC_KEY_MATERIAL"
    );

    private ReleaseControlContract() {
    }

    private static Set<String> immutableSet(String... entries) {
        return Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(entries)));
    }
}
