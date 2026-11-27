package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PicturePlaceMeasurement {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = StillFixtures(context)
    private val core = StillEditCore(context)

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    private fun log(text: String) = Log.i("PICTUREPLACE", "API${Build.VERSION.SDK_INT} $text")

    @Test fun aTwelveMegapixelPhotoPlacedOnATwelveMegapixelPhoto() = runBlocking {
        val under = fixtures.write("under.jpg", 4000, 3000, fixtures.photo(4000, 3000, 5), Bitmap.CompressFormat.JPEG, 92)
        val picked = fixtures.write("picked.jpg", 4000, 3000, fixtures.photo(4000, 3000, 9), Bitmap.CompressFormat.JPEG, 92)
        val import = AndroidPictureImport(context)
        val items = HashMap<ContentHash, ByteArray>()
        core.open(fixtures.uri(under), null, 2048, 2048).value().use { preview ->
            preview.useContents { items[it] }
            val plain = EditRecipe(EditCrop(0, 0, 4000, 3000))
            preview.render(plain)
            for (round in 1..3) {
                val start = SystemClock.elapsedRealtime()
                val stored = import.read(fixtures.uri(picked), PicturePolicy.TOTAL_PIXELS).fold({ throw AssertionError(it) }, { it })
                val read = SystemClock.elapsedRealtime()
                val hash = ContentHash(java.security.MessageDigest.getInstance("SHA-256").digest(stored.bytes).joinToString("") { "%02x".format(it) })
                items[hash] = stored.bytes
                val recipe = plain.copy(marks = listOf(PictureMark(round.toLong(), hash, ImageRect(1400f, 1050f, 2600f, 1950f), stored.size)))
                preview.render(recipe)
                val shown = SystemClock.elapsedRealtime()
                preview.render(recipe.copy(marks = listOf(recipe.marks.single().let { it as PictureMark }.copy(frame = ImageRect(1500f, 1050f, 2700f, 1950f)))))
                val moved = SystemClock.elapsedRealtime()
                log("round $round: stored ${stored.size.width} x ${stored.size.height} in ${stored.bytes.size} bytes; read and encode ${read - start} ms, " +
                    "first preview ${shown - read} ms, chosen to shown ${shown - start} ms, a move after that ${moved - shown} ms")
                assertTrue(stored.bytes.size <= PicturePolicy.MAX_BYTES)
                if (round == 3) {
                    val before = SystemClock.elapsedRealtime()
                    core.discard(core.export(fixtures.uri(under), null, plain.copy(tone = ToneColor(contrast = 1))).value().file)
                    val without = SystemClock.elapsedRealtime()
                    core.discard(core.export(fixtures.uri(under), null, recipe.copy(tone = ToneColor(contrast = 1)), contents = { items[it] }).value().file)
                    log("export without the picture ${without - before} ms, with it ${SystemClock.elapsedRealtime() - without} ms")
                }
            }
        }
    }
}
