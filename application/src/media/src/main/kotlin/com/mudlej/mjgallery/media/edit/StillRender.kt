package com.mudlej.mjgallery.media.edit

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import com.mudlej.mjgallery.media.privacy.ImageContainer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class StillProgress(private val output: StillOutput, private val report: (Int?) -> Unit) {
    private var last = -1

    private val renderShare: Int get() = when (output) {
        StillOutput.JPEG -> 60
        StillOutput.PNG, StillOutput.WEBP_LOSSY, StillOutput.WEBP_LOSSLESS -> 20
    }

    fun tiles(done: Int, total: Int) = emit(renderShare * done / total)

    fun encoded() = emit(renderShare + (100 - renderShare) * 9 / 10)

    private fun emit(percent: Int) {
        if (percent == last) return
        last = percent
        report(percent)
    }
}

internal class StillRender(
    private val resolver: ContentResolver,
    private val bandPixels: (available: Long, outputPixels: Long, output: StillOutput, decoder: Long, container: ImageContainer) -> Long =
        StillTilePlanner::bandPixels,
) {
    suspend fun render(uri: Uri, format: StillFormat, recipe: EditRecipe, output: StillOutput, available: Long,
        admit: (required: Long, outputPixels: Long) -> Unit, progress: StillProgress, encode: (Bitmap) -> Unit): PixelSize {
        val header = StillHeaders.read(ImageDecoder.createSource(resolver, uri))
        val crop = recipe.crop
        if (crop.left < 0 || crop.top < 0 || crop.right > header.width || crop.bottom > header.height || crop.width <= 0 || crop.height <= 0) {
            throw Refusal(EditFailure.SOURCE_CHANGED)
        }
        val size = EditGeometry.displaySize(crop.width, crop.height, recipe.orientation)
        val outputPixels = size.width.toLong() * size.height
        val container = format.container
        val sourcePixels = header.width.toLong() * header.height
        val policy = RegionTiles.policy(container)
        var regions = policy?.let { RegionTiles.open(resolver, uri, container, header, it) }
        var whole: WholeTiles? = null
        try {
            if (regions != null && !regions.matchesWholeDecode(ImageDecoder.createSource(resolver, uri))) {
                regions.close()
                regions = null
            }
            currentCoroutineContext().ensureActive()
            val read = if (regions != null) {
                val decoder = StillTilePlanner.decoderMemory(container, format.lossless, sourcePixels)
                StillSourceRead.Bands(bandPixels(available, outputPixels, output, decoder, container), decoder)
            } else StillSourceRead.Whole(sourcePixels, crop.isFull(header.width, header.height) && recipe.orientation.isIdentity)
            admit(stillExportMemory(outputPixels, output, read), outputPixels)
            val source: StillTiles = regions ?: WholeTiles(StillDecoder.decode(resolver, uri) { width, height ->
                if (width != header.width || height != header.height) throw Refusal(EditFailure.SOURCE_CHANGED)
            }).also { whole = it }
            val bands = if (read is StillSourceRead.Bands) {
                StillTilePlanner.bands(crop, source.width, source.height, source.layout, read.bandPixels, checkNotNull(policy).margin)
            } else listOf(crop)
            val out = paint(source, bands, recipe, size, progress)
            if (out !== whole?.bitmap) {
                regions?.close()
                whole?.close()
                regions = null
                whole = null
            }
            try {
                StillDecoder.relabel(out, source.colorSpace)
                currentCoroutineContext().ensureActive()
                encode(out)
                progress.encoded()
            } finally {
                out.recycle()
            }
            return size
        } finally {
            regions?.close()
            whole?.close()
        }
    }

    private suspend fun paint(source: StillTiles, bands: List<EditCrop>, recipe: EditRecipe, size: PixelSize, progress: StillProgress): Bitmap {
        val crop = recipe.crop
        val orientation = recipe.orientation
        val tables = ToneColorTables.of(recipe.tone).takeUnless { it.isIdentity }
        val whole = (source as? WholeTiles)?.takeIf { crop.isFull(source.width, source.height) && orientation.isIdentity }
        if (whole != null && tables == null) return whole.bitmap
        val parts = bands.map { StillTilePlanner.chunks(it) }
        val total = parts.sumOf { it.size }
        val largest = parts.maxOf { list -> list.maxOf { it.width * it.height } }
        val pixels = IntArray(largest)
        val turned = if (orientation.isIdentity) null else IntArray(largest)
        var out: Bitmap? = whole?.bitmap
        var done = 0
        try {
            bands.forEachIndexed { index, band ->
                currentCoroutineContext().ensureActive()
                source.region(band).use { region ->
                    val target = out ?: Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888, region.alpha, StillDecoder.srgb())
                        .also {
                            it.isPremultiplied = region.premultiplied
                            out = it
                        }
                    for (part in parts[index]) {
                        currentCoroutineContext().ensureActive()
                        region.read(part, pixels)
                        val width = part.width
                        if (tables != null) parallelRows(part.height, width) { from, to -> tables.apply(pixels, from * width, (to - from) * width) }
                        val local = EditCrop(part.left - crop.left, part.top - crop.top, part.right - crop.left, part.bottom - crop.top)
                        if (turned == null) target.setPixels(pixels, 0, width, local.left, local.top, width, part.height)
                        else {
                            EditGeometry.orientInto(pixels, width, part.height, orientation, turned)
                            val placed = EditGeometry.toDisplay(local, crop.width, crop.height, orientation)
                            target.setPixels(turned, 0, placed.width, placed.left, placed.top, placed.width, placed.height)
                        }
                        progress.tiles(++done, total)
                    }
                }
            }
            return checkNotNull(out)
        } catch (failure: Throwable) {
            if (whole == null) out?.recycle()
            throw failure
        }
    }
}
