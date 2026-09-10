package com.mudlej.mjgallery.integration

import android.graphics.Bitmap
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File

internal class DecodedPhotoEvidenceFixture(prefix: String) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val directory = File(
        requireNotNull(instrumentation.targetContext.getExternalFilesDir(null)),
        "timeline-decoded-interaction/$prefix",
    ).also { check(it.isDirectory || it.mkdirs()) }

    init {
        File(directory, "corpus.txt").writeText("")
        File(directory, "cleanup.txt").writeText("Cleanup has not run.\n")
    }

    fun writeCorpus(photos: List<DecodedPhoto>) {
        File(directory, "corpus.txt").writeText(photos.joinToString("\n"))
    }

    fun writeCleanup(photos: List<DecodedPhoto>, failure: Throwable?) {
        File(directory, "cleanup.txt").writeText(
            "Cleanup attempted only this run's ${photos.size} inserted URIs, with pending/trash-inclusive absence queries.\n" +
                "cleanupFailure=$failure\n" + photos.joinToString("\n") { it.uri.toString() },
        )
    }

    fun save(stage: String, bitmap: Bitmap, tree: List<DecodedNode>, pointer: String, oracle: String) {
        File(directory, "$stage.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        File(directory, "$stage.txt").writeText("$pointer\n$oracle\n" + tree.joinToString("\n"))
        instrumentation.sendStatus(0, Bundle().apply {
            putString("stream", "Decoded Timeline evidence: ${File(directory, stage)}.{png,txt}\n")
        })
    }
}
